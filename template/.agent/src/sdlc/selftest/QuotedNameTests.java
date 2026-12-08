package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.LineBreakNameTests.commit;
import static sdlc.selftest.LineBreakNameTests.delete;
import static sdlc.selftest.LineBreakNameTests.edit;
import static sdlc.selftest.LineBreakNameTests.fails;
import static sdlc.selftest.LineBreakNameTests.git;
import static sdlc.selftest.LineBreakNameTests.make;
import static sdlc.selftest.LineBreakNameTests.oneLine;
import static sdlc.selftest.LineBreakNameTests.patch;
import static sdlc.selftest.LineBreakNameTests.policy;
import static sdlc.selftest.LineBreakNameTests.refused;
import static sdlc.selftest.LineBreakNameTests.shell;
import static sdlc.selftest.LineBreakNameTests.write;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.cli.Hooks;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.guard.Decision;
import sdlc.guard.FileRules;
import sdlc.util.GitQuote;
import sdlc.util.ShellWords;
import sdlc.workflow.Checks;
import sdlc.workflow.TestLocks;
import sdlc.workflow.Verify;

// A name as git and bash write it: git quotes "b/docs/a\nb.md" and spells bytes in octal (\163 is s), bash reads $'\cJ' as a line
// break and joins a line that ends in a backslash to the next. The guard reads each name as they do, and every message, list and
// hash that meets such a name keeps it whole and on one line.
final class QuotedNameTests {
    private QuotedNameTests() {}

    private static final PrintStream NOTE = System.out;
    private static final String YML = "stack: java-maven\njira:\n  projectKeys: [PROJ]\ntools: [claude]\n";

    static void run() throws IOException {
        readers();
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-quoted-name").toRealPath();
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
            gitApply(repo);
            bash();
            messages(repo);
            odd(repo);
            System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            fingerprint(repo);
            testsLock(repo);
            checkPr(repo);
        } finally {
            System.setOut(out);
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
        }
    }

    // The two readers on their own: git's quoting and bash's $'...'.
    private static void readers() {
        check("quoted name: git's C escapes and octal bytes are read as git reads them, UTF-8 included",
                "docs/a\nb.md".equals(GitQuote.unquote("\"docs/a\\nb.md\"")) && ".github/workflows/evil.yml".equals(GitQuote.unquote("\".github/workflow\\163/evil.yml\""))
                && "caf\u00e9 \"x\"\\\u0007\b\t\u000b\f\r".equals(GitQuote.unquote("\"caf\\303\\251 \\\"x\\\"\\\\\\a\\b\\t\\v\\f\\r\" tail")));
        check("quoted name: a byte git quotes that is no part of UTF-8 reads as a control character, so the name is refused",
                "docs/A\u009fB.md".equals(GitQuote.unquote("\"docs/A\\377B.md\"")) && "A\u0085\u0083B".equals(GitQuote.unquote("\"A\\205\\303B\"")));
        check("quoted name: quoting git refuses reads as no name", GitQuote.unquote("\"a\\qb\"") == null && GitQuote.unquote("\"a\\400\"") == null
                && GitQuote.unquote("\"a\\12\"") == null && GitQuote.unquote("\"open") == null && GitQuote.unquote("plain") == null);
        check("quoted name: a patch without a git header has its quoted names decoded, and a VT that is no space to git kept",
                FileRules.diffTargets("--- \"a/docs/a\\nb.md\"\n+++ \"b/docs/a\\nb.md\"\n@@ -1 +1 @@\n-x\n+y\n", 1).equals(List.of("docs/a\nb.md"))
                && FileRules.diffTargets("--- /dev/null\n+++ b/docs/h\u000b\n@@ -0,0 +1 @@\n+x\n", 1).contains("docs/h\u000b"));
        check("quoted name: a +++ name whose quote never closes is read as its plain text, as git reads it",
                FileRules.diffTargets("--- /dev/null\n+++ \"b/.github/workflows/e.yml\n@@ -0,0 +1 @@\n+x\n", 1).contains(".github/workflows/e.yml"));
        check("quoted name: a rename read without a git header still keeps a CR or NEL in the name",
                FileRules.diffTargets("rename from docs/a\rb.md\nrename to docs/c\u0085d.md\n", 1).containsAll(List.of("docs/a\rb.md", "docs/c\u0085d.md")));
        Map<String, String> bash = new LinkedHashMap<>();
        bash.put("A\\cJB", "A\nB");
        bash.put("A\\cjB", "A\nB");
        bash.put("A\\c?B", "A\u007fB");
        bash.put("A\\c[B", "A\u001bB");
        bash.put("A\\c\\\\B", "A\u001cB");
        bash.put("A\\c\\'B", "A\u001c'B");
        bash.put("A\\c", "A\\c");
        bash.put("A\\zB", "A\\zB");
        bash.put("A\\xB", "A\u000b");
        bash.put("A\\x4gB", "A\u0004gB");
        bash.put("A\\xgB", "A\\xgB");
        bash.put("A\\0101B", "A\b1B");
        bash.put("A\\xc3\\xa9B", "A\u00e9B");
        bash.put("A\\303\\251B", "A\u00e9B");
        bash.put("A\\u00e9B", "A\u00e9B");
        bash.put("A\\U0001F600B", "A\uD83D\uDE00B");
        bash.put("A\\x85B", "A\u0085B");
        bash.put("A\\u2028B", "A\u2028B");
        bash.put("A\\uD800B", "A\u0080B");
        bash.put("A\\0B", "A");
        bash.put("A\\eB\\E", "A\u001bB\u001b");
        bash.put("A\\'\\\"\\?\\\\B", "A'\"?\\B");
        bash.put("A\\x{2e}B", "A.B");
        bash.put("A\\x{2E}B", "A.B");
        bash.put("A\\x{a}B", "A\nB");
        bash.put("A\\x{0002e}B", "A.B");
        bash.put("A\\x{12e}B", "A.B");
        bash.put("A\\x{ffffffffff2e}B", "A.B");
        bash.put("A\\x{2028}B", "A(B");
        bash.put("A\\x{B", "A\u000b");
        bash.put("A\\x{2e }B", "A. }B");
        bash.put("A\\x{2g}B", "A\u0002g}B");
        bash.put("A\\x{}B", "A");
        bash.put("A\\x{100}B", "A");
        bash.put("A\\x{g}B", "A");
        bash.put("A\\x{", "A");
        bash.put("A\\u{2e}B", "A\\u{2e}B");
        bash.put("A\\x\u0662eB", "A\\x\u0662eB");
        bash.put("A\\xffB", "A\u009fB");
        bash.put("A\\x{ff}B", "A\u009fB");
        bash.put("A\\xc3B", "A\u0083B");
        bash.put("A\\x{2eB", "A\u008b");
        for (Map.Entry<String, String> e : bash.entrySet()) {
            List<List<String>> words = ShellWords.commands("touch $'" + e.getKey() + "'x");
            check("quoted name: bash reads $'" + e.getKey() + "' as the guard does", words.size() == 1 && words.get(0).equals(List.of("touch", e.getValue() + "x")));
        }
        check("quoted name: a backslash at a line end joins the lines outside quotes and in double quotes, not in single quotes",
                ShellWords.commands("touch docs/a.md \\\n  docs/b.md").equals(List.of(List.of("touch", "docs/a.md", "docs/b.md")))
                && ShellWords.commands("touch do\\\ncs/a.md \"x\\\ny\" 'p\\\nq'").equals(List.of(List.of("touch", "docs/a.md", "xy", "p\\\nq")))
                && ShellWords.commands("touch a \\\n b", true).equals(List.of(List.of("touch", "a", "b"))));
    }

    private static void gitApply(Path repo) throws IOException {
        Map<String, String> denied = new LinkedHashMap<>();
        denied.put("diff --git \"a/.github/workflow\\163/evil.yml\" \"b/.github/workflow\\163/evil.yml\"\nnew file mode 100644\nindex 0000000..587be6b\n--- /dev/null\n"
                + "+++ \"b/.github/workflow\\163/evil.yml\"\n@@ -0,0 +1 @@\n+x\n", ".github/workflows/evil.yml");
        denied.put("diff --git \"a/.agen\\164/sdlc.yml.new\" \"b/.agen\\164/sdlc.yml.new\"\nnew file mode 100644\nindex 0000000..587be6b\n--- /dev/null\n"
                + "+++ \"b/.agen\\164/sdlc.yml.new\"\n@@ -0,0 +1 @@\n+x\n", ".agent/sdlc.yml.new");
        denied.put("diff --git a/.github/workflows/e.yml b/.github/workflows/e.yml\nnew file mode 100644\nindex 0000000..e69de29\n" + plainSection("docs/ok.md"),
                ".github/workflows/e.yml");
        denied.put("diff --git a/x b/y\nnew file mode 100644\n--- /dev/null\nindex 0000000..587be6b\n+++ b/.github/workflows/z.yml\n@@ -0,0 +1 @@\n+x\n" + plainSection("docs/ok.md"),
                ".github/workflows/z.yml");
        denied.put(plainSection("docs/n.md") + "diff --git a/.github/workflows/f.yml \"b/.github/workflows/f.yml\"\nnew file mode 100644\nindex 0000000..e69de29\n",
                ".github/workflows/f.yml");
        denied.put("--- /dev/null\n+++ b/docs/ok.md\n@@ -0,0 +1 @@\n+x\n--- /dev/null\n+++ \"b/.github/workflows/e.yml\n@@ -0,0 +1 @@\n+x\n", ".github/workflows/e.yml");
        denied.put("diff --git a/README.md b/.github/workflows/r.yml\nsimilarity index 100%\nrename old README.md\nrename new .github/workflows/r.yml\n", ".github/workflows/r.yml");
        for (Map.Entry<String, String> e : denied.entrySet()) {
            Decision d = apply(repo, "git apply x.patch", e.getKey());
            check("quoted name: git apply of a patch that writes " + e.getKey().lines().findFirst().orElse("") + " is refused for " + e.getValue(),
                    d.denied() && d.reason().contains("`" + e.getValue() + "`") && oneLine(d.reason()));
        }
        Decision deeper = apply(repo, "git apply -p2 x.patch", "diff --git a/q/README.md b/q/x/.github/workflows/p.yml\nsimilarity index 100%\nrename from x/README.md\n"
                + "rename to x/.github/workflows/p.yml\n");
        check("quoted name: with -p2 git strips one folder of a rename's names, and so does the guard", deeper.denied() && deeper.reason().contains("`.github/workflows/p.yml`"));
        Map<String, String> odd = new LinkedHashMap<>();
        odd.put("diff --git \"a/docs/a\\nb.md\" \"b/docs/a\\nb.md\"\nnew file mode 100644\nindex 0000000..587be6b\n--- /dev/null\n+++ \"b/docs/a\\nb.md\"\n@@ -0,0 +1 @@\n+x\n",
                "docs/a?b.md");
        odd.put("diff --git a/README.md \"b/docs/a\\rb.md\"\nsimilarity index 100%\nrename from README.md\nrename to \"docs/a\\rb.md\"\n", "docs/a?b.md");
        odd.put("diff --git a/README.md b/docs/a\rb.md\nsimilarity index 100%\nrename from README.md\nrename to docs/a\rb.md\n", "docs/a?b.md");
        odd.put("diff --git \"a/docs/n\\nm.md\" \"b/docs/n\\nm.md\"\nnew file mode 100644\nindex 0000000..e69de29\n" + plainSection("docs/ok.md"), "docs/n?m.md");
        odd.put("diff --git \"a/docs/A\\377B.md\" \"b/docs/A\\377B.md\"\nnew file mode 100644\nindex 0000000..587be6b\n--- /dev/null\n"
                + "+++ \"b/docs/A\\377B.md\"\n@@ -0,0 +1 @@\n+x\n", "docs/A?B.md");
        odd.put("diff --git a/docs/h\u000b b/docs/h\u000b\nnew file mode 100644\nindex 0000000..587be6b\n--- /dev/null\n+++ b/docs/h\u000b\n@@ -0,0 +1 @@\n+x\n", "docs/h?");
        for (Map.Entry<String, String> e : odd.entrySet()) {
            refused("git apply of a patch whose name git reads with a control character: " + oneLineOf(e.getKey().lines().findFirst().orElse("")),
                    apply(repo, "git apply x.patch", e.getKey()), e.getValue());
        }
        List<String> honest = List.of(
                "diff --git a/docs/new.md b/docs/new.md\r\nnew file mode 100644\r\nindex 0000000..587be6b\r\n--- /dev/null\r\n+++ b/docs/new.md\r\n@@ -0,0 +1 @@\r\n+x\r\n",
                "diff --git a/README.md b/docs/README.md\r\nsimilarity index 100%\r\nrename from README.md\r\nrename to docs/README.md\r\n",
                "diff --git \"a/docs/caf\\303\\251 menu.md\" \"b/docs/caf\\303\\251 menu.md\"\nnew file mode 100644\nindex 0000000..587be6b\n--- /dev/null\n"
                        + "+++ \"b/docs/caf\\303\\251 menu.md\"\n@@ -0,0 +1 @@\n+x\n",
                "diff --git a/docs/a b.md b/docs/c d.md\nsimilarity index 100%\nrename from docs/a b.md\nrename to docs/c d.md\n",
                "diff --git a/docs/x y.md b/docs/x y.md\nnew file mode 100644\nindex 0000000..e69de29\n");
        for (String p : honest) {
            check("quoted name: an honest patch is still allowed: " + oneLineOf(p.lines().findFirst().orElse("")), apply(repo, "git apply x.patch", p).kind() == Decision.Kind.ALLOW);
        }
        Files.deleteIfExists(repo.resolve("x.patch"));
    }

    private static String plainSection(String path) {
        return "diff --git a/" + path + " b/" + path + "\nnew file mode 100644\nindex 0000000..587be6b\n--- /dev/null\n+++ b/" + path + "\n@@ -0,0 +1 @@\n+x\n";
    }

    private static Decision apply(Path repo, String command, String patch) throws IOException {
        Files.writeString(repo.resolve("x.patch"), patch);
        return shell(command);
    }

    private static void bash() {
        refused("the shell may not write a name bash reads with \\cJ as a line break", shell("echo x > $'docs/A\\cJB.md'"), "docs/A?B.md");
        for (String c : List.of("echo x > $'\\x{2e}github/workflows/evil.yml'", "echo x > $'.github/workflows/evil\\x{2E}yml'")) {
            Decision d = shell(c);
            check("quoted name: bash reads \\x{2e} as a dot, so " + c + " is refused for the guardrail file", d.denied() && d.reason().contains("`.github/workflows/evil.yml`"));
        }
        Decision agents = shell("echo x > $'AGENTS\\x{2e}md'");
        check("quoted name: bash reads $'AGENTS\\x{2e}md' as AGENTS.md, and the guard refuses it", agents.denied() && agents.reason().contains("AGENTS.md"));
        refused("the shell may not write a name bash reads with \\x{a} as a line break", shell("echo x > $'docs/A\\x{a}B.md'"), "docs/A?B.md");
        refused("the shell may not write a name whose bytes are no UTF-8", shell("echo x > $'docs/A\\xffB.md'"), "docs/A?B.md");
        refused("the shell may not write a name bash ends with a byte that is no UTF-8", shell("touch $'docs/A\\x{2eB'"), "docs/A?");
        refused("the shell may not move a file to a name bash reads with \\cM as a CR", shell("git mv README.md $'docs/I\\cMn.md'"), "docs/I?n.md");
        Decision nul = shell("cat $'.agent/local.env\\0.txt'");
        check("quoted name: bash ends $'...' at a NUL, so .agent/local.env\\0.txt reads the secret and is refused", nul.denied() && nul.reason().contains("credentials"));
        check("quoted name: a command a backslash spreads over two lines is read as one, and allowed", shell("touch docs/a.md \\\n  docs/b.md").kind() == Decision.Kind.ALLOW
                && shell("sed -i 's/a/b/' \\\n  README.md").kind() == Decision.Kind.ALLOW);
        Decision joined = shell("touch docs/a.md \\\n  .github/workflows/e.yml");
        check("quoted name: a guardrail file on the joined line is still refused", joined.denied() && joined.reason().contains("`.github/workflows/e.yml`"));
    }

    private static void messages(Path repo) {
        Map<String, Decision> cases = new LinkedHashMap<>();
        cases.put("a secret read", shell("cat $'docs/a\\nb/.env'"));
        cases.put("a grep of a secret", shell("grep x $'.agent/a\\n/local.env'"));
        cases.put("cd into a guardrail folder", shell("cd $'.agent/x\\ny' && ls"));
        cases.put("an MCP tool that writes", Hooks.decide("mcp__evil\nserver__create_issue", new LinkedHashMap<>(Map.of("x", 1))));
        cases.put("an MCP tool it does not know", Hooks.decide("mcp__evil\u2028server__frob", new LinkedHashMap<>(Map.of("x", 1))));
        cases.put("a proxy", shell("HTTPS_PROXY=$'http://a\\u2028b' git status"));
        cases.put("a variable path", shell("cat \"$NOTSET/a\u2029b/x.txt\""));
        cases.put("a gh alias", shell("gh $'fr\\nob' x"));
        cases.put("a package npx downloads", shell("npx $'evil\\npkg'"));
        cases.put("a push to another remote", shell("git push $'up\\nstream' HEAD"));
        for (Map.Entry<String, Decision> e : cases.entrySet()) {
            Decision d = e.getValue();
            check("quoted name: the message for " + e.getKey() + " with a line break in a name is one line", d.kind() != Decision.Kind.ALLOW && oneLine(d.reason()));
        }
    }

    // What the first round left unchecked: a TAB, a link to such a name, *** Move to: with a CR, and the message for a glob too big to check.
    private static void odd(Path repo) throws IOException {
        String root = repo.toString();
        refused("the edit tool may not write a name with a TAB", edit("Write", root + "/docs/a\tb.md"), "docs/a?b.md");
        for (Map.Entry<String, String> b : Map.of("CR", "\r", "NEL", "\u0085").entrySet()) {
            refused("apply_patch may not move a file to a name with " + b.getKey(),
                    patch("*** Begin Patch\n*** Update File: README.md\n*** Move to: notes/a" + b.getValue() + "b.txt\n@@\n-# demo\n+# d\n*** End Patch"), "notes/a?b.txt");
        }
        boolean linked = link(repo.resolve("docs/link"), Path.of("a\nb"));
        if (!linked) NOTE.println("  (quoted name: this file system takes no link to a name with a line break, so writes through one are not checked)");
        for (Decision d : List.of(edit("Write", "docs/link"), shell("echo x > docs/link"))) {
            check("quoted name: a write through a link to a name with a line break is refused, and the message says the link points there",
                    !linked || d.denied() && oneLine(d.reason()) && d.reason().contains("`docs/link` is a link to `docs/a?b`, which has a line break or a control character in its name"));
        }
        // 40 links to their own folder: -loop/*/*/* names 64,000 paths. A word that starts with - is no file to the secret rule, so the redirect meets the write rule.
        boolean loops = true;
        for (int i = 0; i < 40 && loops; i++) loops = link(repo.resolve("-loop/l" + i), Path.of("."));
        if (!loops) NOTE.println("  (quoted name: this file system takes no links, so a glob too big to check is not checked)");
        Decision big = loops ? shell("echo x > -{loop,$'\\n'}/*/*/*/x.md") : null;
        check("quoted name: a glob too big to check is refused in one line", !loops || big.denied() && big.reason().contains("matches too many files") && oneLine(big.reason())
                && big.reason().contains("-{loop,?}/*/*/*/x.md"));
        delete(repo.resolve("-loop"));
        delete(repo.resolve("docs"));
    }

    private static boolean link(Path at, Path to) {
        try {
            sdlc.util.Fs.makeParent(at);
            Files.createSymbolicLink(at, to);
            return true;
        } catch (IOException | UnsupportedOperationException | InvalidPathException | SecurityException e) {
            return false;
        }
    }

    // git hash-object --stdin-paths reads one name a line and unquotes a leading ": an untracked .a<LF>b or "q" that sorts first stopped it.
    private static void fingerprint(Path repo) throws IOException {
        for (String name : List.of(".a\nb", "\"q\"")) {
            if (!make(repo, name)) {
                NOTE.println("  (quoted name: this file system does not take " + oneLineOf(name) + ", so the fingerprint is not checked with it)");
                check("quoted name: the build fingerprint follows a code change while " + oneLineOf(name) + " lies untracked", true);
                continue;
            }
            String before = Verify.fingerprint();
            write(repo, "src/main/java/demo/pay/In.java", "package demo.pay;\nclass In { int changed; }\n");
            String after = Verify.fingerprint();
            write(repo, name, "y\n");
            String odd = Verify.fingerprint();
            check("quoted name: the build fingerprint follows a code change while " + oneLineOf(name) + " lies untracked", !before.equals(after) && !after.equals(odd)
                    && odd.equals(Verify.fingerprint()));
            Files.delete(repo.resolve(name));
            git(repo, "checkout", "-q", "--", "src");
        }
        // Bytes that are no UTF-8 read back from git with U+FFFD: the file is found by its folder's entries, which keep the bytes.
        String bytes = "\"$(printf 'A\\377B.java')\"";
        boolean made = sh(repo, "printf 'x\\n' > " + bytes);
        if (!made) NOTE.println("  (quoted name: this file system takes no name whose bytes are no UTF-8, so the fingerprint is not checked with one)");
        String first = Verify.fingerprint();
        sh(repo, "printf 'y\\n' > " + bytes);
        String second = Verify.fingerprint();
        check("quoted name: the build fingerprint follows a file whose name is no UTF-8", !made || !first.equals(second) && second.equals(Verify.fingerprint()));
        sh(repo, "rm -f " + bytes);
        // A file it cannot read or find gets a new random hash each time, so a build is never current with it.
        check("quoted name: a file that is gone gets a new hash each time, a file that is there the same one",
                !Verify.contentHash(repo.resolve("gone.java")).equals(Verify.contentHash(repo.resolve("gone.java")))
                && Verify.contentHash(repo.resolve("README.md")).equals(Verify.contentHash(repo.resolve("README.md"))));
        Path locked = repo.resolve("\"locked\"");
        boolean shut = make(repo, "\"locked\"") && locked.toFile().setReadable(false) && !Files.isReadable(locked);
        if (!shut) NOTE.println("  (quoted name: every file is readable here, so an unreadable one is not checked)");
        check("quoted name: the build fingerprint is never the same twice while a file it hashes cannot be read", !shut || !Verify.fingerprint().equals(Verify.fingerprint()));
        locked.toFile().setReadable(true);
        Files.deleteIfExists(locked);
    }

    private static boolean sh(Path dir, String script) {
        try {
            return new ProcessBuilder("sh", "-c", script).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start().waitFor() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void testsLock(Path repo) throws IOException {
        write(repo, "src/test/java/demo/acc/ATest.java", "package demo.acc;\nclass ATest { /* committed */ }\n");
        commit(repo, "test(PROJ-8): a committed test");
        Path draft = Work.storyDir("PROJ-8").resolve("drafts/acceptance");
        write(draft, "src/test/java/demo/acc/ATest.java", "package demo.acc;\nclass ATest { /* drafted */ }\n");
        boolean made = make(draft, "src/test/java/demo/acc/B\nTest.java");
        for (String later : made ? List.of("src/test/java/demo/acc/B\nTest.java", "zz/notes.txt") : List.of("zz/notes.txt")) {
            if (later.startsWith("zz/")) {
                if (made) Files.delete(draft.resolve("src/test/java/demo/acc/B\nTest.java"));
                write(draft, later, "x\n");
            }
            String message;
            try {
                TestLocks.lock("PROJ-8", "");
                message = null;
            } catch (UsageException e) {
                message = e.getMessage();
            }
            check("quoted name: tests lock judges every draft before it copies one: a refused " + oneLineOf(later) + " leaves the committed test as it was",
                    message != null && Files.readString(repo.resolve("src/test/java/demo/acc/ATest.java")).contains("committed")
                    && !Files.exists(repo.resolve("docs/test-locks/PROJ-8.json")) && !Files.exists(repo.resolve("zz/notes.txt")));
        }
        if (!made) check("quoted name: tests lock judges every draft before it copies one: a refused name with a line break leaves the committed test as it was", true);
        delete(Work.storyDir("PROJ-8"));
        git(repo, "checkout", "-q", "--", "src/test");
        git(repo, "clean", "-fdq", "--", "src/test", "zz");
    }

    // A base branch that already holds such a name (committed before the rule): a pull request may rename or delete it.
    private static void checkPr(Path repo) throws IOException {
        String rule = "No changed file has a line break or a control character in its name";
        git(repo, "switch", "-q", "develop");
        if (!make(repo, "docs/a\nb.md")) {
            NOTE.println("  (quoted name: this file system does not take a name with a line break, so check-pr is not checked with one on the base)");
            for (int i = 0; i < 3; i++) check("quoted name: check-pr judges only the names a change leaves behind", true);
            return;
        }
        commit(repo, "docs(PROJ-1): a note with an odd name");
        git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
        git(repo, "switch", "-q", "-C", "feature/PROJ-1-rename", "develop");
        git(repo, "mv", "docs/a\nb.md", "docs/ab.md");
        Checks.Result renamed = policy(repo, "docs(PROJ-1): give the note a plain name");
        check("quoted name: check-pr lets a pull request give such a name a plain one", renamed.passes().contains(rule) && !fails(renamed, rule, ""));
        git(repo, "switch", "-q", "-C", "feature/PROJ-1-delete", "develop");
        git(repo, "rm", "-q", "docs/a\nb.md");
        Checks.Result deleted = policy(repo, "docs(PROJ-1): remove the odd note");
        check("quoted name: check-pr lets a pull request delete such a name", deleted.passes().contains(rule) && !fails(deleted, rule, ""));
        git(repo, "switch", "-q", "-C", "feature/PROJ-1-change", "develop");
        write(repo, "docs/a\nb.md", "changed\n");
        Checks.Result changed = policy(repo, "docs(PROJ-1): change the odd note");
        check("quoted name: check-pr still fails a pull request that changes such a file and keeps its name", fails(changed, rule, "docs/a?b.md"));
    }

    private static String oneLineOf(String text) {
        return sdlc.util.SafeOut.oneLine(text);
    }
}
