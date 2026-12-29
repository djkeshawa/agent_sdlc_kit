package sdlc.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import sdlc.core.AgentRun;
import sdlc.core.BranchRule;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Locks;
import sdlc.core.UsageException;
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
            case "pre-commit" -> {
                int code = preCommit();
                if (code == 0 && alone()) verifyCommit();
                yield code;
            }
            case "commit-msg" -> {
                int code = commitMsg(Path.of(args[0]));
                if (code == 0 && alone()) listCommit();
                yield code;
            }
            case "pre-push" -> prePush(stdin);
            default -> 0;
        };
    }

    // An agent's commit without the workflow. QuickStart calls the checks themselves, not the steps below.
    private static boolean alone() {
        return !Ctx.cfg.workflow() && AgentRun.marker() != null;
    }

    // Verifies what an agent commits, so that it need not run verify itself. It never refuses the commit: the push does.
    private static void verifyCommit() {
        int seconds = Ctx.cfg.num("build.commitVerifySeconds", 60);
        if (Ctx.cfg.verifyCommand().isBlank() || seconds < 1) return;
        List<String> files = staged("ACMRD");
        if (!files.isEmpty() && files.stream().allMatch(Glob.matching(Ctx.cfg.list("paths.doc")))) {
            System.out.println("[sdlc] documents only: no verify for this commit.");
        } else if (Verify.current()) {
            Verify.passed(" before, on these files");
        } else {
            Verify.atCommit(seconds);
        }
    }

    // One line in place of a git status after the commit.
    private static void listCommit() {
        List<String> files = staged("ACMRD"), left = Verify.leftOut();
        System.out.println("[sdlc] committing " + files.size() + (files.size() == 1 ? " file" : " files") + (files.isEmpty() ? "" : ": " + some(files))
                + "; " + (left.isEmpty() ? "nothing left out" : "left out: " + some(left)));
    }

    // core.hooksPath names the kit's folder however it is written: .githooks, ./.githooks/ or the folder's full path.
    static boolean active() {
        String value = Proc.run(Ctx.root, "git", "config", "--path", "core.hooksPath").out().strip();
        if (value.isEmpty()) return false;
        Path got = file(value), want = Ctx.root.resolve(".githooks");
        if (got == null) return false;
        try {
            return Files.isSameFile(want, got);
        } catch (IOException e) {
            return want.normalize().equals(got.normalize());
        }
    }

    static int preCommit() throws IOException {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String branch = Git.branch();
        if (Ctx.cfg.isProtectedBranch(branch)) errors.add("You are on protected branch '" + branch + "'. " + (!BranchRule.compiles() ? BranchRule.broken()
                : !Ctx.cfg.workflow() ? "Commit on a branch of its own: " + Ctx.cfg.ownBranch("")
                : "Commit on a branch of its own: git switch -c feature/<KEY>-short-name for a story, chore/<KEY>-short-name for other work (such as adding the kit)"));
        else if (!branch.isEmpty() && !BranchRule.ok(branch)) errors.add(BranchRule.problem(branch));
        Map<String, List<String>> added = Git.addedLines(Git.patch("--cached"));
        for (String s : Checks.secrets(added)) errors.add("Possible secret: " + s + "  (false positive? add the comment guard:allow-secret on that line)");
        for (String s : Checks.disabledTests(added)) errors.add("Disabled or focused test: " + Checks.shown(s) + "  (fix the test; do not switch it off)");
        Git.Changes index = Git.stagedChanges();
        List<String> staged = index == null ? staged("ACMR") : index.edited();
        int maxKb = Ctx.cfg.num("guard.maxFileKb", 1024);
        int guardrails = 0;
        FileRules files = Gates.guard(null).files;
        Predicate<String> protectedPath = Glob.matching(Ctx.cfg.list("paths.protected"));
        for (String f : staged) {
            String shown = SafeOut.oneLine(f);
            if (SafeOut.breaksLine(f)) errors.add("File name with a line break or a control character (shown as ?): " + shown + " (give it a name of printable characters)");
            Path p = file(f);
            if (p != null && Files.isRegularFile(p) && Files.size(p) > maxKb * 1024L && !f.equals(".agent/src.zip")) errors.add("File too large (> " + maxKb + " KB): " + shown);
            if (files.isCredential(f)) errors.add("Credential file staged: " + shown);
            if (f.startsWith(".sdlc/")) errors.add("Local state staged: " + shown + " (add .sdlc/ to .gitignore)");
            if (protectedPath.test(f)) guardrails++;
        }
        if (guardrails > 0) warnings.add(guardrails + " guardrail file(s) changed; a tech lead reviews them (CODEOWNERS)");
        List<String> deleted = index == null ? staged("D") : index.deleted();
        for (String b : stagedLockProblems(staged, deleted)) {
            errors.add("Locked acceptance test " + SafeOut.oneLine(b) + ". The code must pass it as QE locked it; if the test is wrong, QE changes it and runs tests lock again.");
        }
        if (!Ctx.cfg.workflow() && AgentRun.marker() != null) warnings.addAll(tellThePerson(staged, deleted, added));
        warnings.addAll(sdlc.lesson.Reminder.atCommit(java.util.stream.Stream.concat(staged.stream(), deleted.stream()).toList()));
        if (Checks.testsMissing(staged)) warnings.add("Main code changed without a test change in this commit.");
        String quick = Ctx.WINDOWS ? Ctx.cfg.str("build.preCommitWindows", Ctx.cfg.str("build.preCommit")) : Ctx.cfg.str("build.preCommit");
        if (errors.isEmpty() && !quick.isBlank()) {
            System.out.println("[sdlc] running: " + quick);
            if (Proc.shell(Ctx.root, quick) != 0) errors.add("Pre-commit command failed: " + quick);
        }
        return report("pre-commit", errors, warnings);
    }

    // Without the workflow an agent's commit that deletes a test file or switches a test off names it, so that the person hears of it.
    private static List<String> tellThePerson(List<String> staged, List<String> deleted, Map<String, List<String>> added) {
        List<String> extensions = Ctx.cfg.list("tests.codeExtensions"), tests = Ctx.cfg.list("paths.test"), found = new ArrayList<>();
        for (String f : deleted) {
            String name = f.substring(f.lastIndexOf('/') + 1);
            if (extensions.contains(name.substring(name.lastIndexOf('.') + 1)) && sdlc.check.Integrity.testFile(f, tests)
                    && staged.stream().noneMatch(s -> s.equals(name) || s.endsWith("/" + name))) found.add("deletes " + SafeOut.oneLine(f)); // else moved
        }
        for (String hit : Checks.disabledTests(added)) found.add("switches a test off in " + SafeOut.oneLine(hit.substring(0, Math.max(0, hit.indexOf(": ")))));
        return found.isEmpty() ? List.of() : List.of("Tell the person: this commit " + String.join(", ", found.stream().distinct().toList()) + ". Say why.");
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
        Git.readFiles(Ctx.root, "", tests, (path, text) -> hashes.put(path, text == null ? null : Locks.hashText(text)));
        for (Locks.Entry e : locks.entries().values()) {
            if (gone.contains(e.path())) e.check("", out);
            else if (added.contains(e.path())) e.check(hashes.get(e.path()), out);
        }
        return out;
    }

    static int commitMsg(Path file) throws IOException {
        int code = subject(file);
        return code != 0 ? code : report("commit-msg", CommitRecord.write(file), List.of());
    }

    private static int subject(Path file) throws IOException {
        // a message in another encoding than UTF-8 is git's to judge, and must not stop here
        String first = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).lines().filter(l -> !l.startsWith("#")).findFirst().orElse("").trim();
        if (first.startsWith("Merge ") || first.startsWith("Revert \"") || first.startsWith("fixup! ") || first.startsWith("squash! ")) return 0;
        List<String> errors = new ArrayList<>();
        String pattern = Ctx.cfg.str("git.commitPattern", ".*");
        String broken = Checks.commitRuleBroken();
        if (broken != null) errors.add(broken);
        else if (!first.matches(pattern)) {
            List<String> keys = Ctx.cfg.projectKeys();
            String example = "feat(" + (keys.isEmpty() ? "PROJ" : keys.get(0)) + "-123): add refund endpoint";
            errors.add("Commit subject '" + first + "' " + (example.matches(pattern) ? "must look like:  " + example : "must match git.commitPattern " + pattern));
        } else if (Ctx.cfg.workflow() && !Ctx.cfg.keyPattern().matcher(first).find()) {
            errors.add("Commit subject must name an issue of project(s) " + Ctx.cfg.projectKeys());
        }
        String elsewhere = errors.isEmpty() ? sdlc.sister.WhereElse.atCommit(first, () -> staged("M")) : "";
        if (!elsewhere.isEmpty()) System.out.println("[sdlc commit-msg] " + elsewhere);
        return report("commit-msg", errors, List.of());
    }

    static int prePush(String stdin) {
        List<String> errors = new ArrayList<>();
        Set<String> commits = new LinkedHashSet<>();
        for (String line : stdin.lines().toList()) {
            String[] f = line.trim().split("\\s+");
            if (f.length < 4) continue;
            String remoteRef = f[2];
            if (remoteRef.startsWith("refs/tags/")) {
                errors.add("Pushing tags is the release manager's job: " + remoteRef);
                continue;
            }
            String branch = remoteRef.startsWith("refs/heads/") ? remoteRef.substring("refs/heads/".length()) : remoteRef;
            if (f[1].matches("0+")) errors.add("Deleting remote branch '" + branch + "' is not allowed from here.");
            else if (Ctx.cfg.isProtectedBranch(branch)) errors.add("Direct push to protected branch '" + branch + "'. Open a pull request.");
            else if (!BranchRule.ok(branch)) errors.add(BranchRule.problem(branch));
            else commits.add(f[1]);
        }
        if (errors.isEmpty() && !commits.isEmpty()) {
            errors.addAll(Checks.prFailures(null, false));
            if (errors.isEmpty() && !Verify.current()) {
                System.out.println("[sdlc] the build was not verified for these files; running it now");
                if (Verify.run() != 0) errors.add("The build failed. Fix it before pushing.");
            }
            // verify builds the work tree: that says nothing of a commit without a file the build read.
            for (String commit : errors.isEmpty() ? commits : Set.<String>of()) {
                String problem = notBuilt(commit);
                if (problem != null) errors.add(problem);
            }
        }
        return report("pre-push", errors, List.of());
    }

    // Why the build says nothing of a commit; null where it read that commit's files.
    private static String notBuilt(String commit) {
        String id = "commit " + commit.substring(0, Math.min(9, commit.length()));
        Verify.NotIn left;
        try {
            left = Verify.notIn(commit);
        } catch (UsageException e) {
            return "It is not known whether the build read the files of " + id + ": " + SafeOut.oneLine(e.getMessage()) + ". Repair that, then push again.";
        }
        if (!left.changed().isEmpty() && !commit.equals(Git.head()))
            return "The build ran on the files that are checked out, not on " + id + ", which differs in " + some(left.changed())
                    + ". Switch to its branch (or check the commit out), run verify there and push it from there.";
        List<String> all = new ArrayList<>(left.changed());
        all.addAll(left.untracked());
        if (all.isEmpty()) return null;
        return "The build read files that are not in " + id + " as they are on disk: " + some(all) + ". Commit them, or put them aside (git stash -u) and run verify, then push again."
                + (left.untracked().isEmpty() ? "" : " If a file git does not track, such as " + SafeOut.oneLine(left.untracked().get(0))
                + ", does not belong in git, name it in .gitignore (or verify.ignore).");
    }

    private static String some(List<String> files) {
        return SafeOut.oneLine(String.join(", ", files.subList(0, Math.min(5, files.size())))) + (files.size() > 5 ? " and " + (files.size() - 5) + " more" : "");
    }

    private static int report(String hook, List<String> errors, List<String> warnings) {
        for (String w : warnings) System.out.println("[sdlc " + hook + "] WARNING " + w);
        for (String e : errors) System.err.println("[sdlc " + hook + "] BLOCKED " + e);
        if (!errors.isEmpty()) System.err.println("[sdlc " + hook + "] Rules: .agent/sdlc.yml");
        return errors.isEmpty() ? 0 : 1;
    }
}
