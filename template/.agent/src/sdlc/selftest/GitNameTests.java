package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.Main;
import sdlc.cli.GitHooks;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Trusted;
import sdlc.core.Work;
import sdlc.util.Digests;
import sdlc.util.GitQuote;
import sdlc.util.Proc;
import sdlc.workflow.Loops;
import sdlc.workflow.Verify;

// The git hooks, the stop hook and analyse read their name lists from git without -z: git quoted a name that is not plain ASCII
// ("Gr\303\266\303\237e.java"), so no rule matched it, and a locked test or a credential file named Größe passed the pre-commit hook.
// They read the lists with -z now, each name as git holds its bytes.
final class GitNameTests {
    private GitNameTests() {}

    private static final String GROSSE = "Größe";
    private static final String TEST = "src/test/java/demo/" + GROSSE + ".java";

    static void run() throws IOException {
        split();
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-fingerprint-order");
            fingerprint(repo);
            batches(repo);
            sparse(repos.temp("sdlc-fingerprint-sparse"));
        });
        try {
            Path.of(TEST);
        } catch (InvalidPathException e) { // Java writes names in ASCII where LANG is empty, so no file can be named Größe
            System.out.println("  (git names: Java here makes no path of a name with " + GROSSE.replaceAll("[^ -~]", "?") + ", in "
                    + System.getProperty("sun.jnu.encoding", "?") + ", so the hooks' reading of such names is not checked)");
            return;
        }
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-git-names");
            write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\n");
            write(repo, ".gitignore", ".sdlc/\n");
            write(repo, "src/main/java/demo/A.java", "class A {}\n");
            write(repo, "src/test/java/demo/ATest.java", "class ATest {}\n");
            write(repo, TEST, "class T {}\n");
            write(repo, "docs/test-locks/PROJ-9.json", "{\"story\": \"PROJ-9\", \"files\": {\"" + TEST + "\": \"" + "0".repeat(64) + "\"}}\n");
            git(repo, "init", "-q", "-b", "develop");
            commit(repo, "chore(PROJ-1): the base");
            git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
            git(repo, "switch", "-q", "-c", "feature/PROJ-1-names");
            Ctx.init(repo);
            Trusted.env = Map.<String, String>of()::get;
            preCommit(repo);
            dirty(repo);
            copy(repo);
            unstagedRename(repo);
            branch(repo);
            review(repo);
            analyse(repo);
        });
    }

    private static void split() {
        check("git names: -z output is split at each NUL, the last name with or without one", GitQuote.names(bytes("a\0b c\0")).equals(List.of("a", "b c"))
                && GitQuote.names(bytes("a\0b")).equals(List.of("a", "b")) && GitQuote.names(new byte[0]).isEmpty());
        check("git names: a name keeps its quote, backslash, LF, CR and tab, none read as quoting", GitQuote.names(bytes("\"q\\n\0a\nb\0c\rd\te\0")).equals(List.of("\"q\\n", "a\nb", "c\rd\te")));
        check("git names: UTF-8 is read as UTF-8, once", GitQuote.names((GROSSE + "\0").getBytes(StandardCharsets.UTF_8)).equals(List.of(GROSSE)));
        check("git names: a byte that is no UTF-8 is a control character, so the name breaks a line",
                GitQuote.names(new byte[] {'g', (byte) 0xff, 'h', 0}).equals(List.of("g\u009fh")) && sdlc.util.SafeOut.breaksLine("g\u009fh"));
        check("git names: a real U+FFFD and a malformed byte next to it remain distinct",
                GitQuote.name(new byte[] {(byte) 0xef, (byte) 0xbf, (byte) 0xbd, (byte) 0xff}).equals("\uFFFD\u009f"));
    }

    private static void fingerprint(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        Ctx.init(repo);
        check("verify: the empty file list still has its final newline", Verify.fingerprint().equals(Digests.sha256("\n")));
        write(repo, "z.java", "last");
        write(repo, "a.java", "first");
        git(repo, "add", "-f", "--", "z.java", "a.java");
        Proc hashes = Proc.run(repo, "git", "hash-object", "a.java", "z.java");
        check("verify: fingerprints keep the sorted names together followed by their hashes",
                hashes.ok() && Verify.fingerprint().equals(Digests.sha256("a.java\nz.java\n" + hashes.out())));
    }

    private static void sparse(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        Ctx.init(repo);
        for (String file : List.of("a", "b", "c", "d", "gone", "new")) write(repo, file, file);
        git(repo, "add", "-f", "--", "a", "b", "c", "d", "gone");
        git(repo, "update-index", "--skip-worktree", "a", "b", "c", "d");
        for (String file : List.of("a", "b", "c", "gone")) Files.delete(repo.resolve(file));
        // d is still on disk despite skip-worktree. gone was deleted normally. new is untracked.
        String hashes = Proc.run(repo, "git", "hash-object", "d", "new").out();
        String expected = Digests.sha256("a\nb\nc\nd\nnew\n" + "unreadable\n".repeat(3) + hashes);
        List<List<String>> commands = new ArrayList<>();
        int limit = Proc.maxOutput;
        try {
            Proc.watch(commands::add);
            check("verify: missing sparse files keep their marks and a present file still gets its hash",
                    expected.equals(Verify.fingerprint()));
            check("verify: consecutive sparse omissions need no extra hash request",
                    commands.stream().filter(c -> c.contains("hash-object")).count() == 1);
            Proc.maxOutput = Proc.raw(repo, null, 120, "git", "ls-files", "-z", "-s").out().length;
            check("verify: a combined listing over the output limit still gives the same fingerprint",
                    expected.equals(Verify.fingerprint()));
        } finally {
            Proc.maxOutput = limit;
            Proc.watch(null);
        }
        // The sparse paths can also be separated by files still present in the checkout.
        for (String file : List.of("e", "f", "z")) write(repo, file, file);
        git(repo, "add", "-f", "--", "e", "f", "z");
        git(repo, "update-index", "--skip-worktree", "e", "z");
        for (String file : List.of("e", "z")) Files.delete(repo.resolve(file));
        String d = Proc.run(repo, "git", "hash-object", "d").out();
        String rest = Proc.run(repo, "git", "hash-object", "f", "new").out();
        String sparse = Digests.sha256("a\nb\nc\nd\ne\nf\nnew\nz\n" + "unreadable\n".repeat(3) + d + "unreadable\n" + rest + "unreadable\n");
        commands.clear();
        Proc.watch(commands::add);
        try {
            check("verify: scattered sparse omissions preserve the exact positions of all file hashes and markers",
                    sparse.equals(Verify.fingerprint()));
            check("verify: scattered sparse omissions need no extra hash request",
                    commands.stream().filter(c -> c.contains("hash-object")).count() == 1);
            if (TestRepo.linksMade(repo, "a broken link among sparse files")) {
                TestRepo.link(repo, "ee", "missing");
                check("verify: a real Git failure among sparse gaps leaves every later hash in order",
                        Verify.fingerprint().equals(Digests.sha256("a\nb\nc\nd\ne\nee\nf\nnew\nz\n"
                                + "unreadable\n".repeat(3) + d + "unreadable\n".repeat(2) + rest + "unreadable\n")));
                Files.delete(repo.resolve("ee"));
            }
            write(repo, "e", "restored");
            check("verify: a sparse file restored on disk invalidates the earlier result", !sparse.equals(Verify.fingerprint()));
            git(repo, "update-index", "--skip-worktree", "f");
            for (String file : List.of("d", "e", "f", "new")) Files.delete(repo.resolve(file));
            commands.clear();
            check("verify: a fully sparse checkout marks every file without starting hash-object",
                    Verify.fingerprint().equals(Digests.sha256("a\nb\nc\nd\ne\nf\nz\n" + "unreadable\n".repeat(7)))
                            && commands.stream().noneMatch(c -> c.contains("hash-object")));
        } finally {
            Proc.watch(null);
        }
    }

    private static void batches(Path repo) throws IOException {
        check("git names: a batch omits names a line of input cannot represent exactly",
                Git.prefetch(List.of(":a.java", ":a.java\r", ":z.java\n", ":z.java\0")).equals(Map.of(":a.java", "first")));
        if (!Ctx.WINDOWS) {
            write(repo, "a.java\r", "different");
            git(repo, "add", "-f", "--", "a.java\r");
            Map<String, String> staged = new LinkedHashMap<>();
            Git.readFiles(repo, "", List.of("a.java", "a.java\r"), staged::put);
            check("git names: staged files that differ only by a trailing CR are read separately",
                    staged.equals(Map.of("a.java", "first", "a.java\r", "different")));
        }
        Map<String, String> want = new LinkedHashMap<>();
        want.put("big", "x".repeat(1000));
        for (int i = 0; i < 8; i++) want.put("small" + i, "x");
        for (var file : want.entrySet()) write(repo, file.getKey(), file.getValue());
        git(repo, "add", "-f", "--", "big", "small*");
        int limit = Proc.maxOutput;
        List<List<String>> commands = new ArrayList<>();
        Map<String, String> read = new LinkedHashMap<>();
        try {
            Proc.maxOutput = 1024;
            Proc.watch(commands::add);
            Git.readFiles(repo, "", List.copyOf(want.keySet()), read::put);
        } finally {
            Proc.maxOutput = limit;
            Proc.watch(null);
        }
        check("git names: one large staged file leaves the smaller files in a single batch",
                read.equals(want) && commands.size() <= 4);
    }

    private static void preCommit(Path repo) throws IOException {
        git(repo, "rm", "-q", "--", TEST);
        check("git names: the hook lists a deleted test named " + GROSSE + " by its name", GitHooks.staged("D").equals(List.of(TEST)));
        String said = hook(repo);
        check("git names: pre-commit refuses the deletion of a locked test named " + GROSSE, code == 1
                && said.contains("[sdlc pre-commit] BLOCKED Locked acceptance test " + TEST + " (PROJ-9): deleted."));
        reset(repo);

        write(repo, GROSSE + ".key", "k\n");
        write(repo, "secrets/" + GROSSE + ".txt", "x\n");
        write(repo, ".sdlc/" + GROSSE, "x\n");
        git(repo, "add", "-f", "--", GROSSE + ".key", "secrets/" + GROSSE + ".txt", ".sdlc/" + GROSSE);
        said = hook(repo);
        check("git names: pre-commit refuses credential files named " + GROSSE, code == 1 && said.contains("BLOCKED Credential file staged: " + GROSSE + ".key\n")
                && said.contains("BLOCKED Credential file staged: secrets/" + GROSSE + ".txt\n"));
        check("git names: pre-commit refuses local state named " + GROSSE, said.contains("BLOCKED Local state staged: .sdlc/" + GROSSE + " (add .sdlc/ to .gitignore)"));
        reset(repo);

        if (!Ctx.WINDOWS) {
            String locked = "src/test/java/demo/L\tX.java";
            write(repo, "secrets/k\te.txt", "x\n");
            write(repo, ".sdlc/s\tt", "x\n");
            write(repo, locked, "class L {}\n");
            write(repo, "docs/test-locks/PROJ-8.json", "{\"story\": \"PROJ-8\", \"files\": {\"src/test/java/demo/L\\tX.java\": \"" + "0".repeat(64) + "\"}}\n");
            git(repo, "add", "-f", "--", "secrets/k\te.txt", ".sdlc/s\tt", locked, "docs/test-locks/PROJ-8.json");
            said = hook(repo);
            check("git names: pre-commit names a credential file, local state and a locked test with a tab in their name as one line, the tab as ?", code == 1
                    && said.contains("BLOCKED Credential file staged: secrets/k?e.txt\n") && said.contains("BLOCKED Local state staged: .sdlc/s?t (add")
                    && said.contains("BLOCKED Locked acceptance test src/test/java/demo/L?X.java (PROJ-8): changed.") && printable(said));
            reset(repo);
        }

        List<String> made = odd(repo);
        git(repo, "add", "-A");
        check("git names: the hook lists each staged name as git holds it (" + made.size() + " names)", sorted(GitHooks.staged("ACMR")).equals(sorted(made)));
        said = hook(repo);
        List<String> refused = new ArrayList<>();
        for (String n : made) {
            boolean blocked = said.contains("BLOCKED File name with a line break or a control character (shown as ?): " + sdlc.util.SafeOut.oneLine(n) + " (give it");
            boolean bad = n.matches("(?s).*[\n\r\t\u009f\uFFFD].*");
            if (blocked) refused.add(n);
            check("git names: pre-commit " + (bad ? "refuses" : "takes") + " the name " + sdlc.util.SafeOut.oneLine(n), blocked == bad);
        }
        check("git names: pre-commit says each refusal on one line of printable signs", code == (refused.isEmpty() ? 0 : 1)
                && said.lines().allMatch(l -> l.startsWith("[sdlc pre-commit] ")) && printable(said));
        reset(repo);
    }

    private static void dirty(Path repo) throws IOException {
        List<String> made = odd(repo);
        git(repo, "mv", "src/main/java/demo/A.java", "src/main/java/demo/" + GROSSE + ".java");
        List<String> want = new ArrayList<>(made);
        want.add("src/main/java/demo/" + GROSSE + ".java");
        List<String> got = Git.dirtyFiles();
        check("git names: the uncommitted files are listed as git holds their names, a rename by its new name only", sorted(got).equals(sorted(want)));
        reset(repo);
    }

    // With status.renames=copies git lists a copy as C, the new name and then the old: the old one is no entry of its own.
    private static void copy(Path repo) throws IOException {
        String a = "src/main/java/demo/A.java", b = "src/main/java/demo/" + GROSSE + ".java";
        git(repo, "config", "status.renames", "copies");
        try {
            Files.copy(repo.resolve(a), repo.resolve(b));
            write(repo, a, "class A {}\nclass Z {}\n");
            git(repo, "add", "-A");
            check("git names: git lists the copy as C, with both names", Git.names("status", "--porcelain", "-z").equals(List.of("M  " + a, "C  " + b, a)));
            check("git names: the uncommitted files are listed with a copy by its new name, and not the old name as a file of its own",
                    sorted(Git.dirtyFiles()).equals(sorted(List.of(a, b))));
        } finally {
            git(repo, "config", "--unset", "status.renames");
            reset(repo);
        }
    }

    // A rename in the work tree of a file added with -N is " R", the new name and then the old, in the second column.
    private static void unstagedRename(Path repo) throws IOException {
        String a = "src/main/java/demo/A.java", b = "src/main/java/demo/" + GROSSE + ".java";
        Files.move(repo.resolve(a), repo.resolve(b));
        git(repo, "add", "-N", "--", b);
        check("git names: git lists a rename in the work tree as R in the second column, with both names", Git.names("status", "--porcelain", "-z").equals(List.of(" R " + b, a)));
        check("git names: the uncommitted files list a rename in the work tree by its new name only", Git.dirtyFiles().equals(List.of(b)));
        reset(repo);
    }

    // review record refuses a dirty work tree and names its files: a name with a line break is shown on one line.
    private static void review(Path repo) throws IOException {
        if (!LineBreakNameTests.make(repo, "docs/a\nb.md")) return;
        Work.setCurrent("PROJ-1", "PROJ-2");
        Map<String, Object> state = Work.state("PROJ-1");
        state.put("tasks", new LinkedHashMap<>(Map.of("PROJ-2", new LinkedHashMap<String, Object>())));
        Work.save("PROJ-1", state);
        Path report = Ctx.work("review.md");
        Files.writeString(report, "VERDICT: APPROVE\nREVIEWED_COMMIT: " + Git.head() + "\n");
        TestOutput review = TestOutput.merged(() -> Loops.recordReview("PROJ-2", report));
        String said = review.out();
        check("git names: review record names an uncommitted file with a line break on one line, as ?", review.code() == 1 && said.contains("uncommitted changes [docs/a?b.md]") && printable(said));
        reset(repo);
    }

    private static boolean printable(String said) {
        return said.lines().allMatch(l -> l.codePoints().allMatch(c -> c >= 0x20 && c != 0x7f && (c < 0x80 || c > 0x9f)));
    }

    private static void branch(Path repo) throws IOException {
        write(repo, "src/main/java/demo/" + GROSSE + ".java", "class G {}\n");
        commit(repo, "feat(PROJ-1): " + GROSSE);
        check("git names: the branch's committed files are listed by their names", Git.dirtyFiles().isEmpty()
                && List.copyOf(Git.branchFiles()).equals(List.of("src/main/java/demo/" + GROSSE + ".java")));
        String out = TestOutput.stdout(() -> Main.run(new String[] {"hook", "stop", "--for", "claude"}, "{}", repo));
        check("git names: the stop hook sees code committed as " + GROSSE + ".java and asks for a build", out.contains("\"decision\":\"block\""));
    }

    private static void analyse(Path repo) throws IOException {
        boolean lf = LineBreakNameTests.make(repo, "docs/a\nb.md");
        if (lf) commit(repo, "docs(PROJ-1): odd"); // where the file system takes no such name, git has nothing to commit
        TestOutput.stdout(() -> Main.run(new String[] {"analyse"}, "", repo));
        String facts = Files.readString(Ctx.work("analysis", "facts.md"));
        check("git names: analyse counts files named " + GROSSE + " by their extension and folder", facts.contains("- By extension: java=4, (none)=1\n"));
        check("git names: analyse leaves a name with a line break out of its facts", lf && facts.contains("- Tracked files: 5\n") && facts.contains("- By top-level folder: src=4, (root)=1\n")
                || !lf && facts.contains("- Tracked files: 5\n"));
    }

    // Names with LF, CR, tab, U+FFFD, a byte that is no UTF-8, a leading quote, UTF-8 and plain ASCII; those the file system takes.
    private static List<String> odd(Path repo) {
        List<String> made = new ArrayList<>();
        for (String n : List.of("docs/a\nb.md", "docs/c\rd.md", "docs/e\tf.md", "docs/r\uFFFDs.md", "\"q.md", "docs/" + GROSSE + ".md", "docs/plain.md")) if (LineBreakNameTests.make(repo, n)) made.add(n);
        if (!Ctx.WINDOWS && sh(repo, "mkdir -p docs && printf 'x\\n' > \"$(printf 'docs/g\\377h.md')\"")) made.add("docs/g\u009fh.md");
        return made;
    }

    private static int code;

    private static String hook(Path repo) {
        TestOutput hook = TestOutput.merged(() -> Main.run(new String[] {"git-hook", "pre-commit"}, "", repo));
        code = hook.code();
        return hook.out();
    }

    private static void reset(Path repo) {
        git(repo, "reset", "-q", "--hard");
        git(repo, "clean", "-q", "-f", "-d", "-x");
    }

    private static List<String> sorted(List<String> names) {
        return names.stream().sorted().toList();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static boolean sh(Path dir, String script) {
        return Proc.run(dir, "sh", "-c", script).ok();
    }
}
