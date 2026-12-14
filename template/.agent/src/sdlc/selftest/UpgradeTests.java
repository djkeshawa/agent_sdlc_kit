package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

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

    private static Result upgrade(Path kit, boolean check) throws IOException {
        PRINTED.reset();
        int code;
        String refusal = null;
        try {
            code = Upgrade.run(kit.toString(), "r2", check);
        } catch (UsageException e) {
            code = 3;
            refusal = e.getMessage();
        }
        return new Result(code, refusal, PRINTED.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"));
    }

    private static Map<String, String> tree(Path repo) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.walk(repo)) {
            for (Path p : s.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).toList()) {
                String rel = repo.relativize(p).toString().replace('\\', '/');
                if (!rel.startsWith(".git/")) out.put(rel, new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1) + (Files.isExecutable(p) ? " x" : ""));
            }
        }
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
