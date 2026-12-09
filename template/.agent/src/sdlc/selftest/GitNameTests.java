package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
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
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Trusted;
import sdlc.core.Work;
import sdlc.util.GitQuote;
import sdlc.util.Proc;
import sdlc.workflow.Loops;

// The git hooks, the stop hook and analyse read their name lists from git without -z: git quoted a name that is not plain ASCII
// ("Gr\303\266\303\237e.java"), so no rule matched it, and a locked test or a credential file named Größe passed the pre-commit hook.
// They read the lists with -z now, each name as git holds its bytes.
final class GitNameTests {
    private GitNameTests() {}

    private static final String GROSSE = "Größe";
    private static final String TEST = "src/test/java/demo/" + GROSSE + ".java";

    static void run() throws IOException {
        split();
        try {
            Path.of(TEST);
        } catch (InvalidPathException e) { // Java writes names in ASCII where LANG is empty, so no file can be named Größe
            System.out.println("  (git names: Java here makes no path of a name with " + GROSSE.replaceAll("[^ -~]", "?") + ", in "
                    + System.getProperty("sun.jnu.encoding", "?") + ", so the hooks' reading of such names is not checked)");
            return;
        }
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-git-names").toRealPath();
        try {
            LineBreakNameTests.write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\n");
            LineBreakNameTests.write(repo, ".gitignore", ".sdlc/\n");
            LineBreakNameTests.write(repo, "src/main/java/demo/A.java", "class A {}\n");
            LineBreakNameTests.write(repo, "src/test/java/demo/ATest.java", "class ATest {}\n");
            LineBreakNameTests.write(repo, TEST, "class T {}\n");
            LineBreakNameTests.write(repo, "docs/test-locks/PROJ-9.json", "{\"story\": \"PROJ-9\", \"files\": {\"" + TEST + "\": \"" + "0".repeat(64) + "\"}}\n");
            LineBreakNameTests.git(repo, "init", "-q", "-b", "develop");
            LineBreakNameTests.commit(repo, "chore(PROJ-1): the base");
            LineBreakNameTests.git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
            LineBreakNameTests.git(repo, "switch", "-q", "-c", "feature/PROJ-1-names");
            Ctx.init(repo);
            Trusted.env = Map.<String, String>of()::get;
            preCommit(repo);
            dirty(repo);
            copy(repo);
            unstagedRename(repo);
            branch(repo);
            review(repo);
            analyse(repo);
        } finally {
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            LineBreakNameTests.delete(repo);
        }
    }

    private static void split() {
        check("git names: -z output is split at each NUL, the last name with or without one", GitQuote.names(bytes("a\0b c\0")).equals(List.of("a", "b c"))
                && GitQuote.names(bytes("a\0b")).equals(List.of("a", "b")) && GitQuote.names(new byte[0]).isEmpty());
        check("git names: a name keeps its quote, backslash, LF, CR and tab, none read as quoting", GitQuote.names(bytes("\"q\\n\0a\nb\0c\rd\te\0")).equals(List.of("\"q\\n", "a\nb", "c\rd\te")));
        check("git names: UTF-8 is read as UTF-8, once", GitQuote.names((GROSSE + "\0").getBytes(StandardCharsets.UTF_8)).equals(List.of(GROSSE)));
        check("git names: a byte that is no UTF-8 is a control character, so the name breaks a line",
                GitQuote.names(new byte[] {'g', (byte) 0xff, 'h', 0}).equals(List.of("g\u009fh")) && sdlc.util.SafeOut.breaksLine("g\u009fh"));
    }

    private static void preCommit(Path repo) throws IOException {
        LineBreakNameTests.git(repo, "rm", "-q", "--", TEST);
        check("git names: the hook lists a deleted test named " + GROSSE + " by its name", GitHooks.staged("D").equals(List.of(TEST)));
        String said = hook(repo);
        check("git names: pre-commit refuses the deletion of a locked test named " + GROSSE, code == 1
                && said.contains("[sdlc pre-commit] BLOCKED Locked acceptance test " + TEST + " (PROJ-9): deleted."));
        reset(repo);

        LineBreakNameTests.write(repo, GROSSE + ".key", "k\n");
        LineBreakNameTests.write(repo, "secrets/" + GROSSE + ".txt", "x\n");
        LineBreakNameTests.write(repo, ".sdlc/" + GROSSE, "x\n");
        LineBreakNameTests.git(repo, "add", "-f", "--", GROSSE + ".key", "secrets/" + GROSSE + ".txt", ".sdlc/" + GROSSE);
        said = hook(repo);
        check("git names: pre-commit refuses credential files named " + GROSSE, code == 1 && said.contains("BLOCKED Credential file staged: " + GROSSE + ".key\n")
                && said.contains("BLOCKED Credential file staged: secrets/" + GROSSE + ".txt\n"));
        check("git names: pre-commit refuses local state named " + GROSSE, said.contains("BLOCKED Local state staged: .sdlc/" + GROSSE + " (add .sdlc/ to .gitignore)"));
        reset(repo);

        if (!Ctx.WINDOWS) {
            String locked = "src/test/java/demo/L\tX.java";
            LineBreakNameTests.write(repo, "secrets/k\te.txt", "x\n");
            LineBreakNameTests.write(repo, ".sdlc/s\tt", "x\n");
            LineBreakNameTests.write(repo, locked, "class L {}\n");
            LineBreakNameTests.write(repo, "docs/test-locks/PROJ-8.json", "{\"story\": \"PROJ-8\", \"files\": {\"src/test/java/demo/L\\tX.java\": \"" + "0".repeat(64) + "\"}}\n");
            LineBreakNameTests.git(repo, "add", "-f", "--", "secrets/k\te.txt", ".sdlc/s\tt", locked, "docs/test-locks/PROJ-8.json");
            said = hook(repo);
            check("git names: pre-commit names a credential file, local state and a locked test with a tab in their name as one line, the tab as ?", code == 1
                    && said.contains("BLOCKED Credential file staged: secrets/k?e.txt\n") && said.contains("BLOCKED Local state staged: .sdlc/s?t (add")
                    && said.contains("BLOCKED Locked acceptance test src/test/java/demo/L?X.java (PROJ-8): changed.") && printable(said));
            reset(repo);
        }

        List<String> made = odd(repo);
        LineBreakNameTests.git(repo, "add", "-A");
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
        LineBreakNameTests.git(repo, "mv", "src/main/java/demo/A.java", "src/main/java/demo/" + GROSSE + ".java");
        List<String> want = new ArrayList<>(made);
        want.add("src/main/java/demo/" + GROSSE + ".java");
        List<String> got = Git.dirtyFiles();
        check("git names: the uncommitted files are listed as git holds their names, a rename by its new name only", sorted(got).equals(sorted(want)));
        reset(repo);
    }

    // With status.renames=copies git lists a copy as C, the new name and then the old: the old one is no entry of its own.
    private static void copy(Path repo) throws IOException {
        String a = "src/main/java/demo/A.java", b = "src/main/java/demo/" + GROSSE + ".java";
        LineBreakNameTests.git(repo, "config", "status.renames", "copies");
        try {
            Files.copy(repo.resolve(a), repo.resolve(b));
            LineBreakNameTests.write(repo, a, "class A {}\nclass Z {}\n");
            LineBreakNameTests.git(repo, "add", "-A");
            check("git names: git lists the copy as C, with both names", Git.names("status", "--porcelain", "-z").equals(List.of("M  " + a, "C  " + b, a)));
            check("git names: the uncommitted files are listed with a copy by its new name, and not the old name as a file of its own",
                    sorted(Git.dirtyFiles()).equals(sorted(List.of(a, b))));
        } finally {
            LineBreakNameTests.git(repo, "config", "--unset", "status.renames");
            reset(repo);
        }
    }

    // A rename in the work tree of a file added with -N is " R", the new name and then the old, in the second column.
    private static void unstagedRename(Path repo) throws IOException {
        String a = "src/main/java/demo/A.java", b = "src/main/java/demo/" + GROSSE + ".java";
        Files.move(repo.resolve(a), repo.resolve(b));
        LineBreakNameTests.git(repo, "add", "-N", "--", b);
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
        PrintStream so = System.out, se = System.err;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        PrintStream both = new PrintStream(o, true, StandardCharsets.UTF_8);
        System.setOut(both);
        System.setErr(both);
        int got;
        try {
            got = Loops.recordReview("PROJ-2", report);
        } finally {
            System.setOut(so);
            System.setErr(se);
        }
        String said = o.toString(StandardCharsets.UTF_8);
        check("git names: review record names an uncommitted file with a line break on one line, as ?", got == 1 && said.contains("uncommitted changes [docs/a?b.md]") && printable(said));
        reset(repo);
    }

    private static boolean printable(String said) {
        return said.lines().allMatch(l -> l.codePoints().allMatch(c -> c >= 0x20 && c != 0x7f && (c < 0x80 || c > 0x9f)));
    }

    private static void branch(Path repo) throws IOException {
        LineBreakNameTests.write(repo, "src/main/java/demo/" + GROSSE + ".java", "class G {}\n");
        LineBreakNameTests.commit(repo, "feat(PROJ-1): " + GROSSE);
        check("git names: the branch's committed files are listed by their names", Git.dirtyFiles().isEmpty()
                && List.copyOf(Git.branchFiles()).equals(List.of("src/main/java/demo/" + GROSSE + ".java")));
        PrintStream so = System.out;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        System.setOut(new PrintStream(o, true, StandardCharsets.UTF_8));
        try {
            Main.run(new String[] {"hook", "stop", "--for", "claude"}, "{}", repo);
        } finally {
            System.setOut(so);
        }
        check("git names: the stop hook sees code committed as " + GROSSE + ".java and asks for a build", o.toString(StandardCharsets.UTF_8).contains("\"decision\":\"block\""));
    }

    private static void analyse(Path repo) throws IOException {
        boolean lf = LineBreakNameTests.make(repo, "docs/a\nb.md");
        if (lf) LineBreakNameTests.commit(repo, "docs(PROJ-1): odd"); // where the file system takes no such name, git has nothing to commit
        PrintStream so = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            Main.run(new String[] {"analyse"}, "", repo);
        } finally {
            System.setOut(so);
        }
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
        PrintStream so = System.out, se = System.err;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        PrintStream both = new PrintStream(o, true, StandardCharsets.UTF_8);
        System.setOut(both);
        System.setErr(both);
        try {
            code = Main.run(new String[] {"git-hook", "pre-commit"}, "", repo);
        } finally {
            System.setOut(so);
            System.setErr(se);
        }
        return o.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static void reset(Path repo) {
        LineBreakNameTests.git(repo, "reset", "-q", "--hard");
        LineBreakNameTests.git(repo, "clean", "-q", "-f", "-d", "-x");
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
