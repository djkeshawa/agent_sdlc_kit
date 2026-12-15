package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import sdlc.cli.Setup;
import sdlc.cli.Upgrade;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;

// upgrade replaces the kit's files with the kit's text. A text that only the working folder holds would be gone for good, so upgrade
// writes nothing while a file it would replace holds what the last commit does not.
final class UpgradeTests {
    private UpgradeTests() {}

    private static final String HOOK = ".githooks/pre-commit";
    private static final String RULES = "AGENTS.md";
    private static final String LLD = ".agent/templates/lld.md";
    private static final String STOPPED = " whose text here is not in the last commit, so it would be lost: ";
    private static final ByteArrayOutputStream PRINTED = new ByteArrayOutputStream();

    private record Result(int code, String refusal, String printed) {}

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        PrintStream out = System.out;
        Path kit = Files.createTempDirectory("sdlc-upgrade-kit").toRealPath();
        System.setOut(new PrintStream(PRINTED, true, StandardCharsets.UTF_8));
        try {
            Ctx.cfg = Config.parse("stack: java-maven\n");
            write(kit, ".agent/Sdlc.java", "class Sdlc {}\n");
            write(kit, HOOK, "#!/bin/sh\necho kit r2\n");
            write(kit, RULES, "# rules of the kit, r2\n");
            write(kit, LLD, "# LLD of the kit, r2\n");
            uncommitted(kit);
            record();
        } finally {
            System.setOut(out);
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(kit);
        }
    }

    // A project at kit r1, committed, with git's own settings for the self tests.
    private static Path project(boolean git) throws IOException {
        Path repo = Files.createTempDirectory("sdlc-upgrade-repo").toRealPath();
        write(repo, ".agent/Sdlc.java", "class Sdlc {}\n");
        write(repo, HOOK, "#!/bin/sh\necho kit r1\n");
        write(repo, RULES, "# rules of the kit, r1\n");
        write(repo, LLD, "# LLD of the kit, r1\n");
        if (git) {
            Proc.run(repo, "git", "init", "-q", "-b", "develop");
            // git on macOS runs its maintenance in the background after a commit, which makes and removes files below .git
            Proc.run(repo, "git", "config", "maintenance.auto", "false");
            Proc.run(repo, "git", "config", "gc.auto", "0");
            commit(repo, "kit r1");
        }
        Ctx.root = repo;
        return repo;
    }

    private static void commit(Path repo, String message) {
        Proc.run(repo, "git", "add", "-A");
        Proc.run(repo, "git", "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null",
                "commit", "-q", "-m", message);
    }

    private static void uncommitted(Path kit) throws IOException {
        Path repo = project(true);
        try {
            write(repo, RULES, "# rules of the kit, r1\n- our own rule, not committed\n");
            Map<String, String> before = tree(repo);
            Result r = upgrade(kit, false);
            check("upgrade: a kit file with an edit that is not committed stops it with exit 3, names the file, and writes nothing", r.code() == 3
                    && r.refusal().equals("Upgrade would replace 1 file(s)" + STOPPED + RULES + ". Nothing was written. Commit them, then run upgrade again.")
                    && tree(repo).equals(before) && r.printed().isEmpty());
            Result checked = upgrade(kit, true);
            check("upgrade --check: an edit that is not committed is reported as before, with exit 1 and nothing written", checked.code() == 1 && checked.refusal() == null
                    && checked.printed().contains("changed  " + RULES + "\n") && tree(repo).equals(before));
            Proc.run(repo, "git", "add", RULES);
            Result staged = upgrade(kit, false);
            check("upgrade: an edit that is staged but not committed stops it too", staged.code() == 3 && staged.refusal().contains(STOPPED + RULES + ".")
                    && tree(repo).equals(before));
            commit(repo, "our rule");
            write(repo, ".github/prompts/notes.prompt.md", "our own notes\n");
            write(kit, ".github/prompts/notes.prompt.md", "the kit's notes\n");
            Map<String, String> mixed = tree(repo);
            Result untracked = upgrade(kit, false);
            check("upgrade: a file git does not track, where the kit writes one, stops it, and only that file is named, not the committed edit",
                    untracked.code() == 3 && untracked.refusal().contains("1 file(s)" + STOPPED + ".github/prompts/notes.prompt.md.") && tree(repo).equals(mixed));
            commit(repo, "the prompt again");
            Result done = upgrade(kit, false);
            check("upgrade: a committed edit does not stop it: the kit's text is written and git still holds the edit", done.code() == 0 && done.refusal() == null
                    && read(repo, RULES).equals("# rules of the kit, r2\n") && Proc.run(repo, "git", "show", "HEAD:" + RULES).out().contains("our own rule"));
        } finally {
            Files.deleteIfExists(kit.resolve(".github/prompts/notes.prompt.md"));
            delete(repo);
        }
        Path fresh = project(false);
        try {
            Proc.run(fresh, "git", "init", "-q", "-b", "develop");
            Map<String, String> before = tree(fresh);
            Result r = upgrade(kit, false);
            check("upgrade: in a repository with no commit yet it stops and names every file it would replace", r.code() == 3
                    && r.refusal().equals("Upgrade would replace 3 file(s)" + STOPPED + LLD + ", " + HOOK + ", " + RULES + ". Nothing was written. Commit them, then run upgrade again.")
                    && tree(fresh).equals(before));
        } finally {
            delete(fresh);
        }
        Path plain = project(false);
        try {
            Map<String, String> before = tree(plain);
            Result r = upgrade(kit, false);
            check("upgrade: in a folder that is no git repository it says so, names the files, and writes nothing", r.code() == 3
                    && r.refusal().startsWith("Upgrade would replace 3 file(s) here, but git cannot read this folder as a repository (")
                    && r.refusal().endsWith("), so their present text would be lost: " + LLD + ", " + HOOK + ", " + RULES
                            + ". Nothing was written. Make it a git repository (git init), commit the files, then run upgrade again.")
                    && tree(plain).equals(before));
        } finally {
            delete(plain);
        }
        Path ends = project(true);
        try {
            write(ends, RULES, "# rules of the kit, r1\r\n");
            ends.resolve(HOOK).toFile().setExecutable(!Files.isExecutable(ends.resolve(HOOK)));
            Result r = upgrade(kit, false);
            check("upgrade: a kit file whose line ends or mode alone differ from the last commit does not stop it", r.code() == 0 && r.refusal() == null
                    && read(ends, RULES).equals("# rules of the kit, r2\n") && read(ends, HOOK).contains("kit r2"));
        } finally {
            delete(ends);
        }
    }

    // What the kit shipped is recorded in .agent/kit.version at each upgrade; at the next one a replaced text that differs from that
    // record held the team's own edit, and the tool says which and how to take lines back. It warns and goes on.
    private static void record() throws IOException {
        String agent = ".github/agents/reviewer.agent.md", prompt = ".github/prompts/plan.prompt.md", ours = ".github/prompts/ours.prompt.md";
        String how = " `git diff HEAD -- FILE` shows the lines that went, and `git restore -p --source=HEAD -- FILE` takes lines back before you commit.\n";
        Path r2 = Files.createTempDirectory("sdlc-upgrade-kit").toRealPath(), r3 = Files.createTempDirectory("sdlc-upgrade-kit").toRealPath();
        Path repo = project(true);
        try {
            for (Path kit : java.util.List.of(r2, r3)) {
                String v = kit.equals(r2) ? "r2" : "r3";
                write(kit, ".agent/Sdlc.java", "class Sdlc {}\n");
                write(kit, HOOK, "#!/bin/sh\necho kit " + v + "\n");
                write(kit, RULES, "# rules of the kit, " + v + "\n");
                write(kit, LLD, "# LLD of the kit, r2\n");
                write(kit, agent, "---\nname: reviewer\ndescription: 'Reviews.'\ntools: ['read']\n---\nReview, " + v + ".\n");
                write(kit, prompt, "---\nname: plan\n---\nPlan, " + v + ".\n");
            }
            write(r3, ours, "---\nname: ours\n---\nThe kit's own, r3.\n");
            write(repo, agent, "---\nname: reviewer\ndescription: 'Reviews.'\ntools: ['read']\n---\nReview, r1.\n");
            write(repo, prompt, "---\nname: plan\n---\nPlan, r1.\n");
            commit(repo, "kit r1 texts");
            Ctx.cfg = Config.parse("stack: java-maven\nagents:\n  reviewer:\n    model: 'GPT-5 (copilot)'\n");
            Result first = upgrade(r2, "r2", false);
            Map<String, Object> pinned = sdlc.core.Store.read(repo.resolve(".agent/kit.version"));
            check("upgrade: with no record yet it says it cannot tell the team's edits this time, names the replaced texts, and goes on", first.code() == 0
                    && first.printed().endsWith("Upgrade has no record yet of the texts the kit shipped before, so this time it cannot tell your own edits from the kit's changes in 4 replaced text(s): "
                            + LLD + ", " + agent + ", " + prompt + ", " + RULES + "." + how)
                    && first.printed().contains("changed  " + HOOK + "\n") && first.printed().contains("5 kit file(s) updated to r2. Next: "));
            check("upgrade: .agent/kit.version records the kit's texts and only those", pinned.get("version").equals("r2") && pinned.get("texts") instanceof Map<?, ?> texts
                    && texts.keySet().equals(java.util.Set.of(LLD, agent, prompt, RULES)) && texts.values().stream().allMatch(h -> String.valueOf(h).matches("[0-9a-f]{64}")));
            write(repo, RULES, "# rules of the kit, r2\n- our own rule\n");
            write(repo, LLD, "# LLD of the kit, r2\n## our own section\n");
            write(repo, prompt, read(repo, prompt).replace("\n", "\r\n"));
            write(repo, ours, "---\nname: ours\n---\nOur own prompt.\n");
            Ctx.cfg = Config.parse("stack: java-maven\nagents:\n  reviewer:\n    model: 'Claude Sonnet (copilot)'\n");
            write(repo, agent, Setup.setModel(read(repo, agent), "Claude Sonnet (copilot)"));
            commit(repo, "our edits");
            Result checked = upgrade(r3, "r3", true);
            check("upgrade --check: says nothing of the team's edits, as before", checked.code() == 1 && !checked.printed().contains("own edits"));
            Result second = upgrade(r3, "r3", false);
            String said = "Your own edits were in 3 of the replaced texts, as they differ from what the kit shipped at r2: " + LLD + ", " + ours + ", " + RULES + "." + how;
            check("upgrade: names the replaced texts that held the team's edits, not those only the kit changed, a model line from sdlc.yml or line ends",
                    second.code() == 0 && second.printed().endsWith(said) && read(repo, agent).contains("\nmodel: 'Claude Sonnet (copilot)'\n"));
            check("upgrade: every line it printed before stays word for word", second.printed().equals("changed  " + LLD + "\nchanged  " + HOOK + "\nchanged  " + agent
                    + "\nchanged  " + ours + "\nchanged  " + prompt + "\nchanged  " + RULES + "\n"
                    + "6 kit file(s) updated to r3. Next: java .agent/Sdlc.java selftest, config apply (if you use Claude Code or Codex), "
                    + "then commit on a branch; CODEOWNERS review the guardrail changes.\n" + said));
            Proc.run(repo, "git", "restore", "--source=HEAD", "--", RULES);
            commit(repo, "our rule kept");
            for (String broken : java.util.List.of("not json {", "[1, 2]", "{\"version\": \"r3\", \"texts\": \"none\"}")) {
                Files.writeString(repo.resolve(".agent/kit.version"), broken);
                Result r = upgrade(r3, "r3", false);
                check("upgrade: a .agent/kit.version that holds " + broken + " gives the sentence of no record, and the upgrade goes on", r.code() == 0
                        && r.printed().endsWith("in 1 replaced text(s): " + RULES + "." + how) && sdlc.core.Store.read(repo.resolve(".agent/kit.version")).get("texts") instanceof Map);
                Proc.run(repo, "git", "restore", "--source=HEAD", "--", RULES);
            }
            Files.writeString(repo.resolve(".agent/kit.version"), "{\"texts\": {\"AGENTS.md\": 7}}");
            Result odd = upgrade(r3, "r3", false);
            check("upgrade: a record whose hash is no text, and no version, names the file as the team's", odd.code() == 0
                    && odd.printed().endsWith("Your own edits were in 1 of the replaced texts, as they differ from what the kit shipped at the last upgrade: " + RULES + "." + how));
            Files.delete(repo.resolve(".agent/kit.version"));
            Files.createDirectories(repo.resolve(".githooks"));
            write(repo, ".agent/local.env.example", "JIRA_TOKEN=\n");
            Ctx.cfg = Config.parse("stack: java-maven\n");
            check("setup: writes no record of the kit's texts", Setup.setup(() -> 0) == 0 && !Files.exists(repo.resolve(".agent/kit.version")));
        } finally {
            delete(repo);
            delete(r2);
            delete(r3);
        }
    }

    private static Result upgrade(Path kit, boolean check) throws IOException {
        return upgrade(kit, "r2", check);
    }

    private static Result upgrade(Path kit, String version, boolean check) throws IOException {
        PRINTED.reset();
        int code;
        String refusal = null;
        try {
            code = Upgrade.run(kit.toString(), version, check);
        } catch (UsageException e) {
            code = 3;
            refusal = e.getMessage();
        }
        return new Result(code, refusal, PRINTED.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"));
    }

    private static Map<String, String> tree(Path repo) throws IOException {
        Map<String, String> out = new TreeMap<>();
        // .git is not walked: git may make and remove files there while the walk runs
        Files.walkFileTree(repo, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(Path d, java.nio.file.attribute.BasicFileAttributes a) {
                return d.equals(repo.resolve(".git")) ? java.nio.file.FileVisitResult.SKIP_SUBTREE : java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(Path p, java.nio.file.attribute.BasicFileAttributes a) throws IOException {
                if (a.isRegularFile()) {
                    out.put(repo.relativize(p).toString().replace('\\', '/'), new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1) + (Files.isExecutable(p) ? " x" : ""));
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        return out;
    }

    private static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        sdlc.util.Fs.makeParent(f);
        Files.writeString(f, text);
    }

    private static String read(Path repo, String rel) throws IOException {
        Path f = repo.resolve(rel);
        return Files.isRegularFile(f) ? Files.readString(f) : "";
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }
}
