package sdlc.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import sdlc.core.BranchRule;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Locks;
import sdlc.guard.FileRules;
import sdlc.util.Glob;
import sdlc.util.Proc;
import sdlc.util.SafeOut;
import sdlc.workflow.Checks;
import sdlc.workflow.Gates;
import sdlc.workflow.Verify;

public final class GitHooks {
    private GitHooks() {}

    public static int run(String hook, String[] args, String stdin) throws IOException {
        return switch (hook) {
            case "pre-commit" -> preCommit();
            case "commit-msg" -> commitMsg(Path.of(args[0]));
            case "pre-push" -> prePush(stdin);
            default -> 0;
        };
    }

    // core.hooksPath names the kit's folder however it is written: .githooks, ./.githooks/ or the folder's full path.
    static boolean active() {
        String value = Proc.run(Ctx.root, "git", "config", "--path", "core.hooksPath").out().strip();
        if (value.isEmpty()) return false;
        Path want = Ctx.root.resolve(".githooks");
        try {
            Path got = Ctx.root.resolve(value);
            try {
                return Files.isSameFile(want, got);
            } catch (IOException e) {
                return want.normalize().equals(got.normalize());
            }
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
    }

    static int preCommit() throws IOException {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String branch = Git.branch();
        if (Ctx.cfg.isProtectedBranch(branch)) errors.add("You are on protected branch '" + branch + "'. " + (!BranchRule.compiles() ? BranchRule.broken()
                : "Commit on a branch of its own: git switch -c feature/<KEY>-short-name for a story, chore/<KEY>-short-name for other work (such as adding the kit)"));
        else if (!branch.isEmpty() && !BranchRule.ok(branch)) errors.add(BranchRule.problem(branch));
        Map<String, List<String>> added = Git.addedLines(Git.patch("--cached"));
        for (String s : Checks.secrets(added)) errors.add("Possible secret: " + s + "  (false positive? add the comment guard:allow-secret on that line)");
        for (String s : Checks.disabledTests(added)) errors.add("Disabled or focused test: " + s + "  (fix the test; do not switch it off)");
        List<String> staged = staged("ACMR");
        int maxKb = Ctx.cfg.num("guard.maxFileKb", 1024);
        List<String> guardrails = new ArrayList<>();
        FileRules files = Gates.guard(null).files;
        Predicate<String> protectedPath = Glob.matching(Ctx.cfg.list("paths.protected"));
        for (String f : staged) {
            String shown = SafeOut.oneLine(f);
            if (SafeOut.breaksLine(f)) errors.add("File name with a line break or a control character (shown as ?): " + shown + " (give it a name of printable characters)");
            Path p = file(f);
            if (p != null && Files.isRegularFile(p) && Files.size(p) > maxKb * 1024L) errors.add("File too large (> " + maxKb + " KB): " + shown);
            if (files.isCredential(f)) errors.add("Credential file staged: " + shown);
            if (f.startsWith(".sdlc/")) errors.add("Local state staged: " + shown + " (add .sdlc/ to .gitignore)");
            if (protectedPath.test(f)) guardrails.add(f);
        }
        if (!guardrails.isEmpty()) warnings.add(guardrails.size() + " guardrail file(s) changed; a tech lead reviews them (CODEOWNERS)");
        List<String> deleted = staged("D");
        for (String b : stagedLockProblems(staged, deleted)) {
            errors.add("Locked acceptance test " + SafeOut.oneLine(b) + ". The code must pass it as QE locked it; if the test is wrong, QE changes it and runs tests lock again.");
        }
        if (Checks.testsMissing(staged)) warnings.add("Main code changed without a test change in this commit.");
        String quick = Ctx.WINDOWS ? Ctx.cfg.str("build.preCommitWindows", Ctx.cfg.str("build.preCommit")) : Ctx.cfg.str("build.preCommit");
        if (errors.isEmpty() && !quick.isBlank()) {
            System.out.println("[sdlc] running: " + quick);
            if (Proc.shell(Ctx.root, quick) != 0) errors.add("Pre-commit command failed: " + quick);
        }
        return report("pre-commit", errors, warnings);
    }

    // A name Windows does not take as a path (a control character in it) is refused by name above.
    private static Path file(String rel) {
        try {
            return Ctx.root.resolve(rel);
        } catch (java.nio.file.InvalidPathException e) {
            return null;
        }
    }

    // --no-renames: git mv of a locked test is its deletion plus an addition. -z: a name as git holds it, not quoted.
    public static List<String> staged(String filter) {
        return Git.names("diff", "--cached", "--name-only", "-z", "--no-renames", "--diff-filter=" + filter);
    }

    public static List<String> stagedLockProblems(List<String> staged, List<String> deleted) {
        Locks.Snapshot locks = Locks.current(Ctx.root);
        List<String> out = new ArrayList<>(locks.damaged());
        if (locks.entries().isEmpty()) return out;
        Set<String> added = new HashSet<>(staged), gone = new HashSet<>(deleted);
        // Read the index, never the working tree. Keep diagnostics in lock order.
        List<String> tests = locks.entries().keySet().stream().filter(p -> added.contains(p) && !gone.contains(p)).toList();
        Map<String, String> hashes = new HashMap<>();
        Git.readFiles(Ctx.root, "", tests, (path, text) -> {
            if (text != null) hashes.put(path, Locks.hashText(text));
        });
        for (Locks.Entry e : locks.entries().values()) {
            String what = e.path() + " (" + e.story() + ")";
            if (gone.contains(e.path())) out.add(what + ": deleted");
            else if (added.contains(e.path())) {
                String hash = hashes.get(e.path());
                if (hash == null) out.add(what + ": unreadable");
                else if (!hash.equals(e.hash())) out.add(what + ": changed");
            }
        }
        return out;
    }

    static int commitMsg(Path file) throws IOException {
        String first = Files.readString(file).lines().filter(l -> !l.startsWith("#")).findFirst().orElse("").trim();
        if (first.startsWith("Merge ") || first.startsWith("Revert \"") || first.startsWith("fixup! ") || first.startsWith("squash! ")) return 0;
        List<String> errors = new ArrayList<>();
        String key = Ctx.cfg.projectKeys().isEmpty() ? "PROJ" : Ctx.cfg.projectKeys().get(0);
        String pattern = Ctx.cfg.str("git.commitPattern", ".*");
        String example = "feat(" + key + "-123): add refund endpoint";
        String broken = Checks.commitRuleBroken();
        if (broken != null) {
            errors.add(broken);
        } else if (!first.matches(pattern)) {
            errors.add("Commit subject '" + first + "' " + (example.matches(pattern) ? "must look like:  " + example : "must match git.commitPattern " + pattern));
        } else if (!Ctx.cfg.keyPattern().matcher(first).find()) {
            errors.add("Commit subject must name an issue of project(s) " + Ctx.cfg.projectKeys());
        }
        return report("commit-msg", errors, List.of());
    }

    static int prePush(String stdin) {
        List<String> errors = new ArrayList<>();
        boolean pushesBranch = false;
        for (String line : stdin.lines().toList()) {
            String[] f = line.trim().split("\\s+");
            if (f.length < 4) continue;
            String remoteRef = f[2];
            if (remoteRef.startsWith("refs/tags/")) {
                errors.add("Pushing tags is the release manager's job: " + remoteRef);
                continue;
            }
            String branch = remoteRef.replaceFirst("^refs/heads/", "");
            if (f[1].matches("0+")) errors.add("Deleting remote branch '" + branch + "' is not allowed from here.");
            else if (Ctx.cfg.isProtectedBranch(branch)) errors.add("Direct push to protected branch '" + branch + "'. Open a pull request.");
            else if (!BranchRule.ok(branch)) errors.add(BranchRule.problem(branch));
            else pushesBranch = true;
        }
        if (errors.isEmpty() && pushesBranch) {
            Checks.Result r = Checks.prPolicy(null, false);
            errors.addAll(r.fails());
            if (errors.isEmpty() && !Verify.current()) {
                System.out.println("[sdlc] the build was not verified for these files; running it now");
                if (Verify.run() != 0) errors.add("The build failed. Fix it before pushing.");
            }
        }
        return report("pre-push", errors, List.of());
    }

    private static int report(String hook, List<String> errors, List<String> warnings) {
        for (String w : warnings) System.out.println("[sdlc " + hook + "] WARNING " + w);
        for (String e : errors) System.err.println("[sdlc " + hook + "] BLOCKED " + e);
        if (!errors.isEmpty()) System.err.println("[sdlc " + hook + "] Rules: .agent/sdlc.yml");
        return errors.isEmpty() ? 0 : 1;
    }
}
