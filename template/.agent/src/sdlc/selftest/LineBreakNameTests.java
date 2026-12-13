package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import sdlc.cli.Hooks;
import sdlc.cli.Setup;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.guard.Decision;
import sdlc.mandate.Mandate;
import sdlc.util.Glob;
import sdlc.util.Proc;
import sdlc.workflow.Checks;
import sdlc.workflow.TestLocks;

// A line break in a file name (LF, CR, NEL, U+2028, U+2029) ended what ** takes, while * took it: .github/** did not take
// .github/workflows/e<LF>vil.yml. The globs now take it as * does, and the guard, check-pr, config apply and tests lock refuse
// such a name by name, in one line of printable signs, before any rule that reads names by lines meets it.
final class LineBreakNameTests {
    private LineBreakNameTests() {}

    private static final PrintStream NOTE = System.out;
    private static final Map<String, String> BREAKS = breaks();
    private static final String YML = "stack: java-maven\njira:\n  projectKeys: [PROJ]\ntools: [claude]\n";
    static final String AGENT = "---\nname: reviewer\ndescription: 'Reviews.'\ntools: ['read']\n---\nReview.\n";
    private static final String PROMPT = "---\nname: ship-it\ndescription: 'Ships.'\nagent: reviewer\nargument-hint: 'KEY'\n---\nShip.\n";

    private static Map<String, String> breaks() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("LF", "\n");
        m.put("CR", "\r");
        m.put("NEL", "\u0085");
        m.put("U+2028", " ");
        m.put("U+2029", " ");
        return m;
    }

    static void run() throws IOException {
        matcher();
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-line-break").toRealPath();
        PrintStream out = System.out;
        try {
            write(repo, ".agent/sdlc.yml", YML);
            write(repo, "README.md", "# demo\n");
            write(repo, "src/main/java/demo/pay/In.java", "package demo.pay;\nclass In {}\n");
            write(repo, ".gitignore", ".sdlc/\n");
            git(repo, "init", "-q", "-b", "develop");
            commit(repo, "chore(PROJ-1): the base");
            git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
            git(repo, "switch", "-q", "-c", "feature/PROJ-1-names");
            Ctx.init(repo);
            Trusted.env = Map.<String, String>of()::get;
            guard(repo);
            mandate();
            System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            checkPr(repo);
            configApply(repo);
            testsLock(repo);
        } finally {
            System.setOut(out);
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
        }
    }

    // ** (.*), **/ ((?:.*/)?), a trailing /** and the tail (?:/.*)? of every glob take a line break as * ([^/]*) does.
    private static void matcher() {
        for (Map.Entry<String, String> b : BREAKS.entrySet()) {
            String x = b.getValue(), name = b.getKey();
            check("line break: a trailing /** takes a name with " + name, Glob.any(List.of(".github/**"), ".github/workflows/e" + x + "vil.yml"));
            check("line break: ** alone takes a name with " + name, Glob.any(List.of("src/**.java"), "src/a" + x + "b/C.java") && Glob.any(List.of("**"), "a" + x + "b"));
            check("line break: **/ takes a folder with " + name, Glob.any(List.of("**/src/main/**"), "m" + x + "od/src/main/A.java")
                    && Glob.any(List.of("src/**/A.java"), "src/a" + x + "b/A.java"));
            check("line break: the tail of a plain path takes what lies below it with " + name, Glob.any(List.of("src/main"), "src/main/x" + x + "y.java"));
            check("line break: * and ** agree on a name with " + name, Glob.any(List.of("src/*"), "src/a" + x + "b") && Glob.any(List.of("src/**"), "src/a" + x + "b")
                    && !Glob.any(List.of("docs/**"), "src/a" + x + "b") && !Glob.any(List.of("src/*.java"), "src/a" + x + "/b.java"));
        }
    }

    private static void guard(Path repo) throws IOException {
        String root = repo.toString();
        String lf = "\n";
        for (Map.Entry<String, String> b : BREAKS.entrySet()) {
            String x = b.getValue();
            refused("the edit tool may not write a workflow with " + b.getKey() + " in its name", edit("Write", root + "/.github/workflows/e" + x + "vil.yml"),
                    ".github/workflows/e?vil.yml");
            refused("the shell may not write a workflow with " + b.getKey() + " in its name", shell("echo x > '.github/workflows/e" + x + "vil.yml'"), ".github/workflows/e?vil.yml");
        }
        for (String rel : List.of(".agent/x" + lf + ".java", ".claude/skills/a" + lf + "b/SKILL.md", "AGENTS" + lf + ".md", ".githooks/pre" + lf + "-commit",
                ".git/hooks/pre" + lf + "-commit", "docs/test-locks/a" + lf + ".json", "notes/pl" + lf + "ain.txt")) {
            refused("the edit tool may not write " + rel.replace(lf, "<LF>"), edit("Write", root + "/" + rel), rel.replace(lf, "?"));
            refused("the edit tool may not edit " + rel.replace(lf, "<LF>") + " by a relative path", edit("Edit", rel), rel.replace(lf, "?"));
        }
        refused("a whitespace-only name with a line break is a path too", edit("Write", lf), "?");
        String wf = ".github/workflows/e" + lf + "vil.yml";
        for (String cmd : List.of("echo x > \"" + wf + "\"", "echo x > $'.github/workflows/e\\nvil.yml'", "printf x | tee '" + wf + "'", "cp README.md '" + wf + "'",
                "cp README.md $'.github/workflows/e\\nvil.yml'", "mv README.md '.claude/agents/e" + lf + "vil.md'", "echo x > '.agent/src/sdlc/util/Evil" + lf + ".java'",
                "touch '.github/instructions/e" + lf + "vil.instructions.md'", "rm $'.github/workflows/w\\n2.yml'", "mv README.md $'notes\\n.txt'",
                "git mv README.md $'READ\\nME.md'", "sed -i s/a/b/ 'src/main/java/demo/pay/In" + lf + ".java'")) {
            refused("the shell may not write, move or delete a name with a line break: " + cmd.replace(lf, "<LF>"), shell(cmd), null);
        }
        for (Map.Entry<String, String> b : Map.of("CR", "\r", "U+2028", " ").entrySet()) {
            refused("apply_patch may not add a file with " + b.getKey() + " in its name, which a reader of lines would cut short",
                    patch("*** Begin Patch\n*** Add File: notes/a" + b.getValue() + "b.txt\n+x\n*** End Patch"), "notes/a?b.txt");
        }
        check("line break: a patch with CRLF line ends that adds a plain note is still allowed",
                patch("*** Begin Patch\r\n*** Add File: notes/plain.txt\r\n+x\r\n*** End Patch\r\n").kind() == Decision.Kind.ALLOW);
        refused("an archive may not be unpacked into a drafts folder with a line break in its name", shell("tar -xf x.tar -C $'.sdlc/PROJ-1/drafts/a\\nb'"),
                ".sdlc/PROJ-1/drafts/a?b");
        Decision read = Hooks.decide("Read", new LinkedHashMap<>(Map.of("file_path", ".agent/a" + lf + "/local.env")));
        check("line break: a read of a secret with a line break in its path is refused in one line", read.denied() && oneLine(read.reason())
                && read.reason().contains("`.agent/a?/local.env`"));
        check("line break: a plain workflow is still refused as a guardrail, and a plain note is still allowed",
                edit("Write", root + "/.github/workflows/evil.yml").denied() && edit("Write", root + "/notes/plain.txt").kind() == Decision.Kind.ALLOW);

        boolean made = make(repo, "notes/a" + lf + "b.txt");
        write(repo, "notes/plain.txt", "x\n");
        if (made) refused("rm of a folder's glob that takes a file with a line break", shell("rm notes/*"), "notes/a?b.txt");
        else check("line break: rm of a folder's glob that takes a file with a line break", true);
        delete(repo.resolve("notes"));

        Map<String, Object> state = Work.state("PROJ-1");
        Map<String, Object> t = Work.taskState(state, "PROJ-2");
        t.put("id", "T1");
        t.put("status", "started");
        t.put("scope", List.of("src/main/java/demo/pay/**", "src/test/java/demo/pay/**", "scripts/**"));
        Work.save("PROJ-1", state);
        Work.setCurrent("PROJ-1", "PROJ-2");
        refused("with a task, the edit tool may not write a name with a line break inside its scope", edit("Write", root + "/src/main/java/demo/pay/In" + lf + ".java"),
                "src/main/java/demo/pay/In?.java");
        refused("with a task, the edit tool may not write a workflow with a line break", edit("Write", root + "/" + wf), ".github/workflows/e?vil.yml");
        refused("with a task, the shell may not write code with a line break outside its scope", shell("echo x > $'src/main/java/demo/other/Out\\n.java'"),
                "src/main/java/demo/other/Out?.java");
        refused("with a task, the shell may not move a workflow to a name with a line break", shell("mv .github/workflows/w.yml $'.github/workflows/w\\n.yml'"),
                ".github/workflows/w?.yml");
        check("line break: with a task, a plain file in its scope is still allowed", edit("Write", root + "/src/main/java/demo/pay/In.java").kind() == Decision.Kind.ALLOW);

        String script = "scripts/r" + lf + "un.sh";
        boolean committed = make(repo, script) && Proc.run(repo, "git", "add", "--", script).ok();
        if (committed) {
            commit(repo, "chore(PROJ-1): a script");
            write(repo, script, "echo changed\n");
        } else {
            NOTE.println("  (line break: this file system or git does not take a name with a line break, so the run of one is not checked)");
        }
        Decision run = shell("sh '" + script + "'");
        check("line break: a script with a line break in its name, changed inside the task scope, is not run unasked",
                !committed || run.kind() == Decision.Kind.ASK && run.reason().contains("line break") && oneLine(run.reason()));
        Files.writeString(Ctx.work("current.json"), "{}");
        git(repo, "reset", "-q", "--hard");
        git(repo, "clean", "-fdq");
    }

    private static void mandate() {
        String json = "{\"mandate\": \"v0\", \"id\": \"m1\", \"intent\": \"A small change\", \"mustStayTrue\": [],"
                + " \"scope\": {\"paths\": [\"src/**\", \".github/**\"]}, \"oracle\": {\"scenarios\": [\"src/test/java/A.java#a\"], \"locked\": {}}}";
        Mandate m = Mandate.parse("m1", json);
        for (Map.Entry<String, String> b : BREAKS.entrySet()) {
            check("line break: a mandate's scope never takes a name with " + b.getKey() + " (it is shown outside, as ?)",
                    m.inScope("src/main/java/B.java") && !m.inScope("src/main/java/B" + b.getValue() + ".java") && !m.inScope(".github/workflows/e" + b.getValue() + "vil.yml"));
        }
    }

    private static void checkPr(Path repo) throws IOException {
        String lf = "\n";
        branch(repo, "feature/PROJ-3-main");
        boolean made = make(repo, "src/main/java/demo/C" + lf + ".java") && make(repo, ".github/workflows/e" + lf + "vil.yml");
        Checks.Result main = made ? policy(repo, "feat(PROJ-3): main code with a line break") : null;
        check("line break: check-pr fails a changed file with a line break in its name, named on one line", !made || fails(main, "Changed files have a line break or a control character in their name",
                "src/main/java/demo/C?.java") && fails(main, "Changed files have a line break or a control character in their name", ".github/workflows/e?vil.yml"));
        check("line break: check-pr finds main code with a line break in its name that comes without a test", !made || fails(main, "Main code changes come without test changes", ""));

        branch(repo, "feature/PROJ-1-scope");
        made = make(repo, "src/main/java/demo/other/Out" + lf + ".java");
        write(repo, "src/test/java/demo/pay/InTest.java", "package demo.pay;\nclass InTest {}\n");
        Map<String, Object> state = Work.state("PROJ-1");
        Map<String, Object> t = Work.taskState(state, "PROJ-2");
        t.put("status", "started");
        t.put("scope", List.of("src/main/java/demo/pay/**", "src/test/java/demo/pay/**"));
        Work.save("PROJ-1", state);
        Work.setCurrent("PROJ-1", "PROJ-2");
        Checks.Result scope = made ? policy(repo, "feat(PROJ-1): code outside the scope") : null;
        check("line break: check-pr finds code with a line break in its name outside the task's scope", !made || fails(scope, "Changed code is outside the allowed paths of PROJ-1's tasks",
                "src/main/java/demo/other/Out?.java") && fails(scope, "Changed files have a line break or a control character in their name", "src/main/java/demo/other/Out?.java"));
        Files.writeString(Ctx.work("current.json"), "{}");

        branch(repo, "feature/PROJ-6-off");
        made = make(repo, "src/test/java/demo/Cart" + lf + "Test.java");
        if (made) write(repo, "src/test/java/demo/Cart" + lf + "Test.java", "package demo;\nclass CartTest {\n  @org.junit.jupiter.api.Disabled\n  @org.junit.jupiter.api.Test void totals() {}\n}\n");
        Checks.Result off = made ? policy(repo, "test(PROJ-6): a test switched off") : null;
        check("line break: check-pr finds a test switched off in a file with a line break in its name", !made || fails(off, "A test is switched off or focused on the added test lines", "")
                && fails(off, "Changed files have a line break or a control character in their name", "src/test/java/demo/Cart?Test.java"));
        check("line break: every line check-pr prints is one line", !made || Stream.of(main, scope, off).filter(r -> r != null)
                .allMatch(r -> Stream.of(r.passes(), r.fails(), r.warns()).flatMap(List::stream).allMatch(LineBreakNameTests::oneLine)));

        branch(repo, "feature/PROJ-4-plain");
        write(repo, "src/main/java/demo/pay/In.java", "package demo.pay;\nclass In { int x; }\n");
        write(repo, "src/test/java/demo/pay/InTest.java", "package demo.pay;\nclass InTest {}\n");
        Checks.Result plain = policy(repo, "feat(PROJ-4): plain names");
        check("line break: check-pr still passes plain names, and says so", plain.fails().isEmpty()
                && plain.passes().contains("No changed file has a line break or a control character in its name"));
        git(repo, "switch", "-q", "feature/PROJ-1-names");
    }

    private static void configApply(Path repo) throws IOException {
        for (Map.Entry<String, String> b : BREAKS.entrySet()) {
            applyRefused(repo, "an agent file with " + b.getKey() + " in its name", ".github/agents/rev" + b.getValue() + "iewer.agent.md", AGENT, ".claude/agents/reviewer.md",
                    ".github/agents/rev?iewer.agent.md");
        }
        applyRefused(repo, "a prompt file with a line break in its name", ".github/prompts/ship\nit.prompt.md", PROMPT, ".claude/commands/ship-it.md",
                ".github/prompts/ship?it.prompt.md");
        applyRefused(repo, "a skill folder with a line break in its name", ".github/skills/a\nb/SKILL.md", "---\nname: ab\n---\nSkill.\n", ".claude/skills/a\nb/SKILL.md",
                ".github/skills/a?b ");
    }

    static void applyRefused(Path repo, String what, String rel, String text, String target, String shown) throws IOException {
        if (!make(repo, rel)) {
            NOTE.println("  (line break: this file system does not take " + what + ", so config apply is not checked with it)");
            check("line break: config apply refuses " + what + ", and writes nothing", true);
            return;
        }
        write(repo, rel, text);
        Map<String, String> before = tree(repo);
        String message;
        try {
            Setup.configApply();
            message = null;
        } catch (UsageException e) {
            message = e.getMessage();
        }
        boolean same = tree(repo).equals(before);
        delete(repo.resolve(rel.substring(0, rel.indexOf('/', ".github/".length()))));
        check("line break: config apply refuses " + what + ", and writes nothing", message != null && oneLine(message) && message.contains("line break")
                && message.startsWith(shown) && same && !Files.exists(repo.resolve(target), LinkOption.NOFOLLOW_LINKS));
    }

    private static void testsLock(Path repo) throws IOException {
        String odd = "src/test/java/demo/acc/B\nTest.java";
        write(repo, "src/test/java/demo/acc/ATest.java", "package demo.acc;\nclass ATest {}\n");
        if (!make(repo, odd)) {
            NOTE.println("  (line break: this file system does not take a test with a line break in its name, so tests lock is not checked with it)");
            check("line break: tests lock --paths refuses a test with a line break in its name, and locks nothing", true);
            check("line break: tests lock --paths refuses a test with a line break named alone", true);
            check("line break: tests lock refuses a drafted test with a line break in its name", true);
            return;
        }
        for (String[] c : List.of(new String[] {"--paths over its folder", "src/test/java/demo/acc/**"}, new String[] {"--paths that names it alone", odd})) {
            String message;
            try {
                TestLocks.lock("PROJ-7", c[1]);
                message = null;
            } catch (UsageException e) {
                message = e.getMessage();
            }
            check("line break: tests lock " + c[0] + " refuses a test with a line break in its name, and locks nothing", message != null && oneLine(message)
                    && message.startsWith("src/test/java/demo/acc/B?Test.java has a line break") && !Files.exists(repo.resolve("docs/test-locks/PROJ-7.json")));
        }
        Files.delete(repo.resolve(odd));
        Path draft = Work.storyDir("PROJ-8").resolve("drafts/acceptance");
        write(draft, "src/test/java/demo/acc/C\nTest.java", "package demo.acc;\nclass CTest {}\n");
        String message;
        try {
            TestLocks.lock("PROJ-8", "");
            message = null;
        } catch (UsageException e) {
            message = e.getMessage();
        }
        check("line break: tests lock refuses a drafted test with a line break in its name, and locks nothing", message != null && oneLine(message)
                && message.startsWith("src/test/java/demo/acc/C?Test.java has a line break") && !Files.exists(repo.resolve("docs/test-locks/PROJ-8.json"))
                && !Files.exists(repo.resolve("src/test/java/demo/acc/C\nTest.java")));
    }

    static Decision edit(String tool, String path) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("file_path", path);
        args.put("content", "x");
        return Hooks.decide(tool, args);
    }

    static Decision patch(String input) {
        return Hooks.decide("apply_patch", new LinkedHashMap<>(Map.of("input", input)));
    }

    static Decision shell(String command) {
        return Hooks.decide("Bash", new LinkedHashMap<>(Map.of("command", command)));
    }

    // Refused by its name, in one line that shows the name with ? for the break.
    static void refused(String what, Decision d, String shown) {
        check("line break: " + what, d.denied() && d.reason().contains("line break or a control character in its name") && oneLine(d.reason())
                && (shown == null || d.reason().contains(shown + "`")));
    }

    static boolean oneLine(String text) {
        return text.codePoints().noneMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029);
    }

    static Checks.Result policy(Path repo, String subject) {
        commit(repo, subject);
        return Checks.prPolicy(null, false);
    }

    static boolean fails(Checks.Result r, String rule, String name) {
        return r.fails().stream().anyMatch(f -> f.startsWith(rule) && f.contains(name));
    }

    private static void branch(Path repo, String name) {
        git(repo, "switch", "-q", "-C", name, "refs/remotes/origin/develop");
    }

    // A file of that name, where the file system takes it: Windows refuses a control character in a name.
    static boolean make(Path repo, String rel) {
        try {
            write(repo, rel, "x\n");
            return true;
        } catch (IOException | InvalidPathException e) {
            return false;
        }
    }

    private static Map<String, String> tree(Path repo) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.walk(repo)) {
            for (Path p : s.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).toList()) {
                String rel = repo.relativize(p).toString().replace('\\', '/');
                if (!rel.startsWith(".git/") && !rel.startsWith(".sdlc/")) out.put(rel, new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1));
            }
        }
        return out;
    }

    static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        sdlc.util.Fs.makeParent(f);
        Files.writeString(f, text);
    }

    static void commit(Path repo, String subject) {
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
    }

    static void git(Path repo, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Proc p = Proc.run(repo, cmd);
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
    }

    static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }
}
