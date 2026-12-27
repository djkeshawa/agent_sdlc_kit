package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.commitStaged;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.Main;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Json;

// sdlc lesson: a check is kept only when the fix proves it, and the kit speaks only when a change repeats the mistake.
final class LessonTests {
    private LessonTests() {}

    private static final String FILE = "docs/agent/proven-lessons.md";
    private static final String RATES = "src/main/java/shop/Rates.java", TAX = "src/main/java/shop/Tax.java", BONUS = "src/main/java/shop/Bonus.java";
    private static final String LISTENER = "src/main/java/shop/Listener.java", OLD = "src/main/java/shop/Old.java";
    private static final String SAY = "Make a rate from text, never from a double.", SAVE = "Save first, then acknowledge.";
    private static final String TOLD = "This edit repeats a mistake that this team already corrected.";

    private static int code;
    private static String out = "";

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = shop(repos.temp("sdlc-lessons"));
            proves(repo);
            reads(repo);
            holes(repo);
            without(repo);
            refuses(repo);
            keeps(repo);
            speaks(repo);
            loses(repo);
            onlyInforms(lessons(repos.temp("sdlc-lesson-informs")));
            counts(lessons(repos.temp("sdlc-lesson-counts")));
            names(lessons(repos.temp("sdlc-lesson-names")));
            endsInTime(lessons(repos.temp("sdlc-lesson-time")));
            everywhere(lessons(repos.temp("sdlc-lesson-ci")));
            damaged(lessons(repos.temp("sdlc-lesson-damaged")));
            proof(lessons(repos.temp("sdlc-lesson-proof")), repos.temp("sdlc-lesson-shallow"));
            squashed(repos.temp("sdlc-lesson-squash"));
            hides(repos);
            namesOnly(repos);
            limits(lessons(repos.temp("sdlc-lesson-limits")), repos.temp("sdlc-lesson-elsewhere"));
        });
    }

    private static String rates(String rate) {
        return "package shop;\n\nclass Rates {\n    BigDecimal discount(BigDecimal total) {\n        BigDecimal rate = " + rate + ";\n        return total.multiply(rate);\n    }\n}\n";
    }

    // A shop whose last commit mends one of two rates that are made from a double.
    private static Path shop(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        write(repo, ".agent/sdlc.yml", "stack: java-maven\n");
        write(repo, ".gitignore", ".sdlc/\n");
        write(repo, RATES, rates("new BigDecimal(0.15)"));
        write(repo, TAX, "package shop;\n\nclass Tax {\n    // new BigDecimal(0.1) in a comment\n    BigDecimal of(BigDecimal total) {\n        return total.multiply(new BigDecimal(\n                0.08)); // tax\n    }\n}\n");
        commit(repo, "Discount and tax");
        write(repo, RATES, rates("new BigDecimal(\"0.15\")"));
        commit(repo, "Fix the discount");
        return repo;
    }

    // git on Windows may write a file with other line ends.
    private static String read(Path repo, String path) throws IOException {
        return Files.readString(repo.resolve(path)).replace("\r\n", "\n");
    }

    private static void sdlc(Path repo, String stdin, String... args) {
        TestOutput ran = TestOutput.merged(() -> Main.run(args, stdin, repo));
        code = ran.code();
        out = ran.out().replace("\r\n", "\n");
    }

    private static void learn(Path repo, String... args) {
        String[] all = new String[args.length + 2];
        all[0] = "lesson";
        all[1] = "learn";
        System.arraycopy(args, 0, all, 2, args.length);
        sdlc(repo, "", all);
    }

    private static boolean finds(Path repo, String find) {
        learn(repo, "HEAD", "--find", find);
        return code == 0 && out.startsWith("Proven: ");
    }

    private static void proves(Path repo) {
        learn(repo, "HEAD", "--find", "new BigDecimal($NUMBER)");
        check("lesson: a check that finds the mistake before the fix and not after it is proven, with the lines of the fix that show it",
                code == 0 && out.contains("Proven: the check finds the mistake before ") && out.contains("  -BigDecimal rate = new BigDecimal(0.15);\n  +BigDecimal rate = new BigDecimal(\"0.15\");\n"));
        check("lesson: the same mistake still in the code is named, whatever its layout, and a comment is not", out.contains("1 place like it") && out.contains(TAX + ":6  new BigDecimal( 0.08)"));
        check("lesson: without --say nothing is saved, and the command says how to keep it", out.contains("Not saved yet.") && out.contains("--say") && !Files.exists(repo.resolve(FILE)));
        learn(repo, "HEAD", "--find", "new BigDecimal($X)");
        check("lesson: a check that also finds the corrected code is not proven, and names the place", code == 1 && out.startsWith("Not proven") && out.contains(RATES + ":5  new BigDecimal(\"0.15\")"));
        learn(repo, "HEAD", "--find", "total.multiply(rate)");
        check("lesson: a check that finds the same before and after the fix is not proven", code == 1 && out.contains("finds the same places before and after") && out.contains(RATES + ":6  total.multiply(rate)"));
        learn(repo, "HEAD", "--find", "BigDecimal.valueOf($NUMBER)");
        check("lesson: a check that finds nothing before the fix is not proven", code == 1 && out.contains("finds nothing in the code before the fix"));
        learn(repo, "HEAD", "--find", "new BigDecimal($NUMBER)", "--files", "*.java");
        check("lesson: a glob without a folder is for every folder", code == 0 && out.contains("It watches **/*.java."));
        learn(repo, "HEAD", "--find", "new BigDecimal($NUMBER)", "--files", "docs/**");
        check("lesson: a check for files that the fix does not change is not proven", code == 1 && out.contains("changes no file of docs/**"));
    }

    private static void reads(Path repo) throws IOException {
        write(repo, BONUS, "package shop;\n\nclass Bonus {\n    java.math.BigDecimal of() { return new java.math.BigDecimal(0.02); }\n    String s = \"new BigDecimal(0.3)\";\n    boolean same(Object x) { return x == null; }\n}\n");
        learn(repo, "HEAD", "--find", "new BigDecimal($NUMBER)");
        check("lesson: a type with its package in front is the same type, and code inside a string is no code", out.contains("2 places like it") && out.contains(BONUS + ":4  new java.math.BigDecimal(0.02)") && !out.contains(BONUS + ":5"));
        Files.delete(repo.resolve(BONUS));
        write(repo, "app/list.ts", "const ITEM = /^,+|,+$/g;\nconst url = 'https://x'; // a ,+$/ in a comment\n");
        write(repo, "app/application.yml", "spring:\n  kafka:\n    consumer:\n      auto-offset-reset: latest # was earliest\n      group-id: shop\n");
        commit(repo, "List and Kafka");
        write(repo, "app/list.ts", "const ITEM = withoutCommas;\nconst url = \"https://x\"; // a ,+$/ in a comment\n");
        write(repo, "app/application.yml", "spring:\n  kafka:\n    consumer:\n      auto-offset-reset: earliest\n      group-id: shop\n");
        commit(repo, "Fix the list and the offset");
        check("lesson: a regular expression of TypeScript is one text with a hole", finds(repo, "/...,+$/g"));
        check("lesson: a setting of a YAML file is found, and its comment is not", finds(repo, "auto-offset-reset: latest"));
        check("lesson: a hole does not run over the end of a line where lines end statements", !finds(repo, "auto-offset-reset: ... group-id") && out.contains("finds nothing"));
        check("lesson: the quotes of a text do not matter", !finds(repo, "url = \"https://x\"") && out.contains("same places before and after"));
    }

    private static void holes(Path repo) throws IOException {
        write(repo, BONUS, "class Bonus {\n    void a() {\n        try { pay(); } catch (IOException | RuntimeException e) { }\n        log.info(\"card \" + card.number(), card);\n        sum = sum.plus(one);\n        clear(\"TMP_ROOT\");\n        send(a, b); flush();\n    }\n}\n");
        commit(repo, "Bonus");
        write(repo, BONUS, "class Bonus {\n    void a() {\n        try { pay(); } catch (IOException | RuntimeException e) { throw e; }\n        log.info(\"card\");\n        sum.inc();\n        clearAll();\n        send(b); flush();\n    }\n}\n");
        commit(repo, "Fix the bonus");
        check("lesson: a hole stands for one expression, and empty brackets for nothing", finds(repo, "catch ($T $E) { }"));
        check("lesson: ... stands for any arguments", finds(repo, "log.info(..., card)"));
        check("lesson: ... beside a comma also stands for no argument at all", finds(repo, "log.info(..., $STRING + $X, ..., card, ...)") && !finds(repo, "log.info(..., $NUMBER, ...)"));
        check("lesson: the same name twice is the same code twice", finds(repo, "$A = $A.plus($B)") && !finds(repo, "$A = $B.plus($B)"));
        check("lesson: ... inside a text stands for any text", finds(repo, "clear(\"TMP_...\")") && !finds(repo, "clear(\"LOG_...\")"));
        check("lesson: ... does not run over a semicolon outside brackets", !finds(repo, "send(a, ... flush()"));
        check("lesson: ... inside { } stands for whole statements", !finds(repo, "class Bonus { ... }") && out.contains("also finds what the fix itself wrote"));
        for (String body : List.of("ack.done(); log(o); store.save(o);", "ack.done(); if (o.ok()) { log(o); store.save(o); }", "ack.done(); run(() -> { store.save(o); });")) {
            write(repo, BONUS, "class Bonus {\n    void a(Order o) { " + body + " }\n}\n");
            commit(repo, "Listen");
            write(repo, BONUS, "class Bonus {\n    void a(Order o) { store.save(o); ack.done(); }\n    void b(Order o) { store.save(o); }\n}\n");
            commit(repo, "Fix the listener");
            check("lesson: ... after a statement runs over the next ones and into their blocks, and not out of its own block: " + body, finds(repo, "$ACK.done(); ... $STORE.save($X);"));
        }
        write(repo, "app/listen.ts", "export function on(o) {\n  ack.done();\n  log(o);\n  store.save(o);\n}\n");
        commit(repo, "Listen in TypeScript");
        write(repo, "app/listen.ts", "export function on(o) {\n  store.save(o);\n  ack.done();\n}\n");
        commit(repo, "Fix the listener in TypeScript");
        check("lesson: the same where lines end statements", finds(repo, "$ACK.done(); ... $STORE.save($X);"));
        long start = System.nanoTime();
        finds(repo, "f(" + "$A, ... , ".repeat(12) + "none, Bonus)");
        write(repo, "src/main/java/shop/Long.java", "class Long { Object o = f(" + "a(b, c), ".repeat(3000) + "none); int Bonus; }\n");
        finds(repo, "f(" + "..., ".repeat(12) + "Bonus)");
        Files.delete(repo.resolve("src/main/java/shop/Long.java"));
        check("lesson: a check with many holes ends in seconds on a long line", System.nanoTime() - start < 20_000_000_000L);
    }

    private static void without(Path repo) throws IOException {
        write(repo, "src/main/java/shop/Orders.java", "class Orders {\n    @KafkaListener(topics = \"orders\")\n    void on(Order o) { }\n}\n");
        write(repo, "app/e2e/a.spec.ts", "import { open } from './app';\n\ntest('a', async () => {\n  open();\n  expect(await new Screenshot(page).bytes()).toEqual([]);\n});\n");
        commit(repo, "Orders");
        write(repo, "src/main/java/shop/Orders.java", "class Orders {\n    @KafkaListener(topics = \"orders\", errorHandler = \"dead\")\n    void on(Order o) { }\n}\n");
        write(repo, "app/e2e/a.spec.ts", "import { open } from './app';\n\ntest('a', async () => {\n  open();\n  await fontsReady(page);\n  expect(await new Screenshot(page).bytes()).toEqual([]);\n});\n");
        commit(repo, "Fix the listener and the test");
        learn(repo, "HEAD", "--find", "@KafkaListener(...)", "--without", "errorHandler");
        check("lesson: --without is looked for in the code found where that has a ...", code == 0 && out.contains("  -@KafkaListener(topics = \"orders\")\n  +@KafkaListener(topics = \"orders\", errorHandler = \"dead\")\n"));
        check("lesson: a check that only ever found the place of its fix is asked whether it is too narrow", out.contains("So far it has found only this one place."));
        learn(repo, "HEAD", "--find", "Screenshot", "--without", "fontsReady");
        check("lesson: --without is looked for in the whole file where the code found has no ..., and the kept lines show both", code == 0 && out.contains("+await fontsReady(page);") && out.contains("Screenshot"));
        learn(repo, "HEAD", "--find", "@KafkaListener(...)", "--without", "groupId");
        check("lesson: a --without that the fix does not add proves nothing, and the answer says where it is looked for", code == 1 && out.startsWith("Not proven") && out.contains("else anywhere in the file"));
        write(repo, "src/main/java/shop/Probe.java", "class Probe {\n    boolean alive(int pid) { return kill(pid, 0); }\n}\n");
        commit(repo, "Probe");
        write(repo, "src/main/java/shop/Probe.java", "class Probe {\n    boolean alive(int pid) { return Process.alive(pid); }\n}\n");
        write(repo, "src/main/java/shop/Process.java", "class Process {\n    static boolean alive(int pid) { return windows() ? open(pid) : kill(pid, 0); }\n}\n");
        commit(repo, "Fix the probe");
        learn(repo, "HEAD", "--find", "kill($X, 0)");
        check("lesson: where the fix moved the code into one file that does it right, the answer names --except", code == 1 && out.contains("add: --except src/main/java/shop/Process.java"));
        learn(repo, "HEAD", "--find", "kill($X, 0)", "--except", "src/main/java/shop/Process.java");
        check("lesson: --except leaves that file out, and the rest is proven", code == 0 && out.contains("Probe.java:2  kill(pid, 0)") && out.contains(", except src/main/java/shop/Process.java."));
        git(repo, "reset", "-q", "--hard", "HEAD~2");
        String fix = sdlc.core.Git.commitId("HEAD").substring(0, 12);
        write(repo, "app/e2e/a.spec.ts", "import { open } from './app';\n\ntest('a', async () => {\n  open();\n  expect(await new Screenshot(page).bytes()).toEqual([]);\n});\n");
        commit(repo, "Do not wait");
        learn(repo, fix, "--find", "Screenshot", "--without", "fontsReady");
        check("lesson: where the code of --without is taken away again, the code today shows the mistake", code == 0 && out.contains("1 place like it"));
        write(repo, "docs/ci.md", "It's (not closed\n");
        write(repo, "src/main/java/shop/Orders.java", "class Orders {\n    boolean open(String s) { return s.startsWith(\"${{\"); }\n}\n");
        commit(repo, "Expressions");
        write(repo, "docs/ci.md", "Closed\n");
        write(repo, "src/main/java/shop/Orders.java", "class Orders {\n    boolean open(String s) { return s.contains(\"${{\"); }\n}\n");
        commit(repo, "Fix the expressions");
        check("lesson: a bracket inside a text is no bracket", finds(repo, "$X.startsWith(\"${{\")"));
        learn(repo, "HEAD", "--find", "$X.endsWith(\"${{\")");
        check("lesson: brackets are judged in the language of the check, not in the prose that the fix also changed", code == 1 && out.contains("finds nothing in the code before the fix"));
    }

    private static void refuses(Path repo) {
        for (String[] bad : new String[][] {{"$X.$Y($Z)", "names no word"}, {"foo(bar", "brackets"}, {"foo(bar]", "brackets"}, {"foo(...) ...", "says nothing"}, {"x".repeat(301), "at most 300"}}) {
            learn(repo, "HEAD", "--find", bad[0], "--files", "**/*.java");
            check("lesson: the check " + bad[0].substring(0, Math.min(12, bad[0].length())) + " is refused, and says why", code == 3 && out.contains(bad[1]) && out.lines().count() == 1);
        }
        learn(repo, "HEAD", "--without", "a()");
        check("lesson: without --find one line says what to write", code == 3 && out.contains("write the code of the mistake: lesson learn HEAD --find '<code>'") && out.lines().count() == 1);
        learn(repo, "HEAD", "--find");
        check("lesson: --find with no value is refused", code == 3 && out.contains("--find needs a value"));
        learn(repo, "nope", "--find", "a()");
        check("lesson: what is no commit is refused", code == 3 && out.contains("nope is not a commit"));
        sdlc(repo, "", "lesson", "lern");
        check("lesson: an unknown word prints one line of usage", code == 3 && out.startsWith("usage: ") && out.lines().count() == 1);
    }

    private static void keeps(Path repo) throws IOException {
        sdlc(repo, "", "lesson", "list");
        check("lesson: a list with no lesson says how to learn one", code == 0 && out.contains("No proven lesson yet"));
        git(repo, "switch", "-q", "-c", "chore/lesson");
        String fix = sdlc.core.Git.commitId("main~17").substring(0, 12);
        learn(repo, fix, "--find", "new BigDecimal($NUMBER)", "--say", SAY);
        String text = read(repo, FILE);
        check("lesson: a kept lesson holds its sentence, files, check, commit and the lines that prove it", code == 0 && text.startsWith("# Proven lessons\n") && text.endsWith("\n## " + SAY + "\n- files: `**/src/main/**/*.java`\n- find: `new BigDecimal($NUMBER)`\n- fix: `"
                + fix + "`\n```diff\n-BigDecimal rate = new BigDecimal(0.15);\n+BigDecimal rate = new BigDecimal(\"0.15\");\n```\n"));
        learn(repo, fix, "--find", "new BigDecimal($NUMBER)", "--say", SAY);
        check("lesson: the same sentence is not kept twice", code == 3 && out.contains("already") && read(repo, FILE).equals(text));
        write(repo, "app/token.yml", "token: ghp_" + "a1B2".repeat(9) + "\nretries: 0\n");
        commit(repo, "Token");
        write(repo, "app/token.yml", "retries: 0\n");
        commit(repo, "Fix the token");
        learn(repo, "HEAD", "--find", "token: $X", "--say", "Never commit a token.");
        check("lesson: lines that hold a secret are not kept", code == 1 && out.contains("Not saved: this lesson looks like it holds a password or a token") && read(repo, FILE).equals(text));
        StringBuilder many = new StringBuilder("class Many {\n");
        for (int i = 0; i < 25; i++) many.append("    Object f").append(i).append(" = old(").append(i).append(");\n");
        write(repo, "src/main/java/shop/Many.java", many + "}\n");
        commit(repo, "Many");
        write(repo, "src/main/java/shop/Many.java", many.toString().replace("old(3)", "fresh(3)") + "}\n");
        learn(repo, "--find", "old($NUMBER)", "--say", "Use fresh.");
        check("lesson: a check that finds very many places is not kept unasked", code == 1 && out.contains("24 places like it") && out.contains("--many"));
        learn(repo, "--find", "old($NUMBER)", "--say", "Use fresh.", "--many");
        check("lesson: open edits are a fix too, and --many keeps the check", code == 0 && out.contains("before your open edits") && read(repo, FILE).contains("## Use fresh.\n"));
        Files.writeString(repo.resolve(FILE), text);
        commit(repo, "Lesson");
    }

    private static String edit(Path repo, String session, String tool, String path) {
        sdlc(repo, "{\"session_id\":" + Json.quote(session) + ",\"tool_name\":\"" + tool + "\",\"tool_input\":{\"file_path\":" + Json.quote(repo.resolve(path).toString()) + "}}", "hook", "post-tool-use", "--for", "claude");
        return out;
    }

    private static void speaks(Path repo) throws IOException {
        write(repo, TAX, read(repo, TAX).replace("// tax", "// the tax"));
        check("lesson: an edit of a file that held the mistake before says nothing of it", !edit(repo, "s1", "Edit", TAX).contains(TOLD));
        write(repo, BONUS, "package shop;\n\nclass Bonus {\n    BigDecimal of() {\n        return new BigDecimal(0.02);\n    }\n}\n");
        check("lesson: a tool that only reads says nothing", !edit(repo, "s1", "Read", BONUS).contains(TOLD));
        String note = edit(repo, "s1", "Write", BONUS);
        check("lesson: an edit that repeats the mistake in another file gets the place, the sentence and how it was corrected", code == 0 && note.contains(TOLD) && note.contains(BONUS + ":5  return new BigDecimal(0.02);")
                && note.contains(SAY) && note.contains("+BigDecimal rate = new BigDecimal(\\\"0.15\\\");"));
        check("lesson: the same place is said once in a session", !edit(repo, "s1", "Edit", BONUS).contains(TOLD));
        sdlc(repo, "{\"session_id\":\"editor\",\"tool_name\":\"str_replace_editor\",\"tool_input\":{\"command\":\"insert\",\"path\":" + Json.quote(repo.resolve(BONUS).toString()) + "}}", "hook", "post-tool-use", "--for", "claude");
        check("lesson: another session hears it, also from an editor tool that names its file beside a command", out.contains(TOLD) && edit(repo, "s2", "Edit", BONUS).contains(TOLD));
        sdlc(repo, "", "check", "--no-run", "--base", "HEAD");
        check("lesson: sdlc check names a repeated mistake, only the new place, and does not fail for it", code == 0 && out.contains("REPEATED  " + BONUS + ":5") && !out.contains(TAX));
        git(repo, "add", "-A");
        sdlc(repo, "", "git-hook", "pre-commit");
        check("lesson: the commit hook names the repeat as a warning", out.contains("WARNING Repeats a corrected mistake: " + BONUS + ":5"));
        write(repo, BONUS, "package shop;\n\nclass Bonus { }\n");
        sdlc(repo, "", "check", "--no-run", "--base", "HEAD");
        check("lesson: sdlc check says that nothing is repeated", code == 0 && out.contains("1 lesson watched, none repeated"));
        git(repo, "reset", "-q", "--hard");
        git(repo, "clean", "-fdq");
        git(repo, "mv", TAX, "src/main/java/shop/Vat.java");
        sdlc(repo, "", "check", "--no-run", "--base", "HEAD");
        check("lesson: a file that only moved repeats nothing", code == 0 && out.contains("none repeated"));
        git(repo, "reset", "-q", "--hard");
        write(repo, "docs/agent/lessons.md", "- Tax.java: no doubles\n");
        String plain = edit(repo, "s3", "Edit", "docs/agent/lessons.md");
        check("lesson: an agent that writes a plain lesson hears once how to prove it", plain.contains("let the kit watch for it") && plain.contains("lesson learn <commit of the fix> --find") && !edit(repo, "s3", "Edit", "docs/agent/lessons.md").contains("watch for it"));
        Files.delete(repo.resolve("docs/agent/lessons.md"));
        write(repo, "outside.txt", "x\n");
        sdlc(repo, "{\"session_id\":\"s3\",\"tool_name\":\"Write\",\"tool_input\":{\"file_path\":\"/nowhere/Bonus.java\"}}", "hook", "post-tool-use", "--for", "claude");
        check("lesson: an edit outside the project is no error", code == 0 && !out.contains("hook error"));
        Files.delete(repo.resolve("outside.txt"));
    }

    private static void loses(Path repo) throws IOException {
        String text = read(repo, FILE);
        sdlc(repo, "", "lesson", "list");
        check("lesson: the list names each lesson with its proof and where the mistake still is", code == 0 && out.startsWith(SAY + "\n  proven by its check: new BigDecimal($NUMBER)\n") && out.contains(TAX + ":6"));
        write(repo, BONUS, "class Bonus {\n    Object o = new BigDecimal(0.02);\n}\n");
        write(repo, FILE, text.replace("find: `new BigDecimal($NUMBER)`", "find: `new BigDecimal($X)`"));
        check("lesson: a check edited so that its own lines no longer prove it says nothing", !edit(repo, "s4", "Write", BONUS).contains("repeats a mistake"));
        sdlc(repo, "", "lesson", "list");
        check("lesson: the list says that it is not proven, and exits 1", code == 1 && out.contains("NOT PROVEN: its check does not find the mistake in its own lines, or finds it in the corrected ones"));
        write(repo, FILE, text.replace("`**/src/main/**/*.java`", "`**/src/main/**/*.java`, `**/*.md`").replace("BigDecimal rate = new", "rate = new"));
        sdlc(repo, "", "lesson", "list");
        check("lesson: the file of the lessons shows the mistakes and repeats none", out.contains("proven by its check") && !out.contains(FILE + ":"));
        write(repo, FILE, text.replace("- find:", "- finds:"));
        sdlc(repo, "", "check", "--no-run", "--base", "HEAD");
        check("lesson: a section that cannot be read is named, and does not stop the check", out.contains("not used: \"" + SAY + "\"") && out.contains("`finds` is no part of a lesson"));
        write(repo, FILE, text.substring(0, text.indexOf("## ")));
        sdlc(repo, "", "check", "--no-run", "--base", "HEAD");
        check("lesson: a change that takes a lesson away says so", code == 0 && out.contains("this change removes or edits the lesson \"" + SAY + "\""));
        git(repo, "reset", "-q", "--hard");
        git(repo, "clean", "-fdq");
        Files.delete(repo.resolve(FILE));
        commit(repo, "No lessons");
        write(repo, BONUS, "class Bonus {\n    Object o = new BigDecimal(0.02);\n}\n");
        sdlc(repo, "", "check", "--no-run", "--base", "HEAD");
        check("lesson: a project without proven lessons sees no word of them", code == 0 && !out.contains("Lessons of this team") && !edit(repo, "s5", "Write", BONUS).contains("mistake"));
        write(repo, "docs/agent/lessons.md", "- Tax.java: no doubles\n");
        check("lesson: and an agent that writes a plain lesson there hears nothing of proven ones", !edit(repo, "s5", "Edit", "docs/agent/lessons.md").contains("watch for it"));
    }

    // A shop that keeps two lessons: no rate from a double, and no order acknowledged before it is saved.
    private static Path lessons(Path repo) throws IOException {
        shop(repo);
        write(repo, LISTENER, listener("Listener", "ack.acknowledge();\n        orders.save(order);"));
        commit(repo, "Listen");
        write(repo, LISTENER, listener("Listener", "orders.save(order);\n        ack.acknowledge();"));
        commit(repo, "Save first");
        git(repo, "switch", "-q", "-c", "chore/SHOP-1-lessons");
        learn(repo, "HEAD", "--find", "$ACK.acknowledge(); ... $STORE.save($X);", "--say", SAVE);
        check("lesson: the shop keeps its first lesson: " + out, code == 0);
        learn(repo, "HEAD~2", "--find", "new BigDecimal($NUMBER)", "--say", SAY);
        write(repo, OLD, listener("Old", "ack.acknowledge();\n        log.info(\"got it\");\n        orders.save(order);"));
        commit(repo, "Lessons, and an old listener");
        return repo;
    }

    private static String listener(String name, String body) {
        return "class " + name + " {\n    void on(Order order, Ack ack) {\n        " + body + "\n    }\n}\n";
    }

    private static void checkIt(Path repo) {
        sdlc(repo, "", "check", "--no-run", "--base", "HEAD");
    }

    private static void preCommit(Path repo) {
        git(repo, "add", "-A");
        sdlc(repo, "", "git-hook", "pre-commit");
    }

    private static void onlyInforms(Path repo) throws IOException {
        String lessons = read(repo, FILE), disabled = "class ATest {\n    @Disabled\n    @Test\n    void a() { }\n}\n";
        for (String file : List.of(lessons, lessons.replace("- find:", "- finds:"), "## \0\n```\n<<<<<<< HEAD\n")) {
            boolean good = file.equals(lessons);
            write(repo, FILE, file);
            write(repo, BONUS, "class Bonus {\n    Object o = new BigDecimal(0.02);\n}\n");
            checkIt(repo);
            check("lesson: a repeated mistake or a broken file of lessons leaves the check passed", code == 0 && out.contains(good ? "REPEATED  " + BONUS + ":2" : "not used: "));
            preCommit(repo);
            check("lesson: and the commit goes on", code == 0 && out.contains(good ? "WARNING Repeats a corrected mistake: " + BONUS + ":2" : "WARNING A proven lesson is not used: ") && out.indexOf('\0') < 0);
            write(repo, "src/test/java/shop/ATest.java", disabled);
            checkIt(repo);
            check("lesson: a check that failed for another reason stays failed", code == 1 && out.contains(good ? "REPEATED  " : "not used: "));
            preCommit(repo);
            check("lesson: and so does a commit", code == 1 && out.contains("Disabled or focused test"));
            write(repo, BONUS, "class Bonus { }\n");
            checkIt(repo);
            check("lesson: also where no mistake is repeated", code == 1 && !out.contains("REPEATED"));
            TestRepo.reset(repo);
        }
        Files.write(repo.resolve(FILE), new byte[] {'#', (byte) 0xff, '\n'});
        write(repo, TAX, "class Tax { }\n");
        checkIt(repo);
        check("lesson: a file of lessons that is no text is named in one line", code == 0 && out.contains("not used: " + FILE + " is not UTF-8 text"));
        TestRepo.reset(repo);
        write(repo, ".sdlc/lessons-told.json/x", "a folder in place of the file\n");
        write(repo, BONUS, "class Bonus {\n    Object o = new BigDecimal(0.02);\n}\n");
        check("lesson: an agent is told also where the kit cannot note what it said", edit(repo, "s1", "Write", BONUS).contains(SAY) && code == 0);
        Trusted.env = name -> {
            if (java.util.Arrays.stream(Thread.currentThread().getStackTrace()).anyMatch(f -> f.getClassName().equals("sdlc.lesson.Reminder"))) throw new IllegalStateException("no answer");
            return null;
        };
        checkIt(repo);
        check("lesson: whatever goes wrong with the lessons is one line, and the check keeps its result", code == 0 && out.contains("The proven lessons could not be looked at: java.lang.IllegalStateException: no answer"));
        Trusted.env = name -> null;
        Object session = new Object() {
            @Override
            public String toString() {
                throw new ArithmeticException("no session");
            }
        };
        List<String> notes = sdlc.lesson.Reminder.afterEdit(List.of(BONUS), session);
        check("lesson: the same after an edit: " + notes, notes.equals(List.of("The proven lessons could not be looked at: java.lang.ArithmeticException: no session")));
        notes = sdlc.lesson.Reminder.atCommit(java.util.Arrays.asList(BONUS, null));
        check("lesson: and at a commit: " + notes, notes.size() == 1 && notes.get(0).startsWith("The proven lessons could not be looked at: java.lang.NullPointerException"));
    }

    private static void silent(Path repo, String what, String... edited) {
        for (String path : edited) check("lesson: " + what + " repeats nothing, after the edit of " + path, !edit(repo, "quiet " + what, "Edit", path).contains(TOLD));
        checkIt(repo);
        check("lesson: " + what + " repeats nothing in the check", code == 0 && out.contains("2 lessons watched, none repeated"));
        preCommit(repo);
        check("lesson: " + what + " repeats nothing at the commit", !out.contains("Repeats a corrected mistake"));
    }

    private static void counts(Path repo) throws IOException {
        String old = read(repo, OLD), edited = old.replace("got it", "received"), invoices = "src/main/java/shop/Invoices.java";
        write(repo, OLD, edited);
        silent(repo, "an edit inside an old place", OLD);
        String second = "    void again(Bill bill, Ack a) {\n        a.acknowledge();\n        bills.save(bill);\n    }\n}\n";
        for (String both : List.of(edited.substring(0, edited.length() - 2) + second, "class Old {\n" + second.substring(0, second.length() - 2) + edited.substring(edited.indexOf('\n') + 1))) {
            write(repo, OLD, both);
            checkIt(repo);
            check("lesson: beside an edited old place only the new one is named, whichever comes first", out.contains("a.acknowledge();") && out.lines().filter(l -> l.contains("REPEATED")).count() == 1 && !out.contains("  ack.acknowledge();"));
        }
        TestRepo.reset(repo);
        write(repo, OLD, "class Old { }\n");
        write(repo, invoices, edited.replace("class Old", "class Invoices"));
        silent(repo, "old code moved out of a file that stays, and edited", invoices);
        TestRepo.reset(repo);
        git(repo, "mv", OLD, invoices);
        write(repo, invoices, edited);
        silent(repo, "a renamed file with an edit", invoices);
        TestRepo.reset(repo);
        write(repo, OLD, listener("Old", "orders.save(order);\n        ack.acknowledge();"));
        write(repo, invoices, old);
        silent(repo, "a new place while another one is mended (the limit that the guide names)", invoices);
        TestRepo.reset(repo);
        StringBuilder many = new StringBuilder("class Many {\n");
        for (int i = 0; i < 12; i++) many.append("    Object f").append(i).append(" = new BigDecimal(").append(i).append(");\n");
        write(repo, BONUS, many + "}\n");
        String note = edit(repo, "many", "Write", BONUS);
        check("lesson: many places of one edit are one note with the first five and the fix once", note.contains("and 7 more") && note.contains(BONUS + ":6") && !note.contains(BONUS + ":7") && note.indexOf(SAY) == note.lastIndexOf(SAY));
        TestRepo.reset(repo);
    }

    // The edit note, the commit hook and the check all name this place, and no other.
    private static void onlyNames(Path repo, String what, String path, int line) {
        String place = path + ":" + line + "  ";
        String note = edit(repo, "names " + what, "Edit", path);
        check("lesson: " + what + " is named after the edit", note.contains(TOLD + "\\n" + place) && note.contains("\\nLesson: ") && note.split("src/main/java/shop/\\w+\\.java:\\d", -1).length == 2);
        checkIt(repo);
        check("lesson: " + what + " is named in the check", out.contains("REPEATED  " + place) && out.split("REPEATED", -1).length == 2);
        preCommit(repo);
        check("lesson: " + what + " is named at the commit", out.contains("Repeats a corrected mistake: " + place) && out.split("Repeats a", -1).length == 2);
    }

    private static void names(Path repo) throws IOException {
        String old = "class Bonus {\n\n\n    int a;\n    int b;\n\n    Object o = new BigDecimal(0.2);\n}\n", copy = "src/main/java/shop/Copy.java";
        write(repo, BONUS, old);
        commit(repo, "Bonus");
        write(repo, BONUS, old.replace("{\n\n\n", "{\n\n    Object n = new BigDecimal(0.2);\n"));
        onlyNames(repo, "the line that was written and not the same old code below it", BONUS, 3);
        TestRepo.reset(repo);
        write(repo, BONUS, old.replace("}\n", "    Object n = new BigDecimal(0.2);\n}\n"));
        onlyNames(repo, "the line that was written and not the same old code above it", BONUS, 8);
        TestRepo.reset(repo);
        String listener = read(repo, OLD);
        write(repo, copy, listener);
        write(repo, OLD, listener.replace("got it", "received"));
        check("lesson: an edit inside an old place says nothing of it, also beside a copy", !edit(repo, "copy", "Edit", OLD).contains(TOLD));
        onlyNames(repo, "a copy and not the old code that was edited", copy, 3);
        TestRepo.reset(repo);
        git(repo, "config", "core.autocrlf", "true");
        write(repo, BONUS, old.replace("{\n\n\n", "{\n\n    Object n = new BigDecimal(0.2);\n").replace("\n", "\r\n"));
        onlyNames(repo, "the line that was written, in a file with the line ends of Windows,", BONUS, 3);
        TestRepo.reset(repo);
        write(repo, OLD, listener.replace("got it", "received").replace("\n", "\r\n"));
        silent(repo, "an edit inside an old place, with the line ends of Windows,", OLD);
        TestRepo.reset(repo);
    }

    // The limit counts work and reads no clock, so these answers do not depend on the machine.
    private static void endsInTime(Path repo) throws IOException {
        String text = read(repo, FILE), slow = "## Slow.\n- files: `**/*.java`\n- find: `f(); ... g(); ... h(); ... k()`\n```diff\n-f(); g(); h(); k();\n+x();\n```\n";
        write(repo, BONUS, "class Bonus {\n    Object o = new BigDecimal(0.02);\n    void a() { " + "f(); g(); h(); ".repeat(8000) + "}\n    int k;\n}\n");
        write(repo, FILE, text + "\n" + slow);
        String left = "1 proven lesson was not looked at: the search in this change took too long", note = edit(repo, "slow", "Write", BONUS);
        check("lesson: a search that takes too long after an edit ends with one line, and the lessons before it speak", note.contains(left) && note.contains("Lesson: " + SAY) && note.contains("You changed main code"));
        check("lesson: that line comes once in a session", !edit(repo, "slow", "Edit", BONUS).contains("took too long"));
        preCommit(repo);
        check("lesson: the same at a commit", code == 0 && out.contains("WARNING " + left) && out.contains("Repeats a corrected mistake: " + BONUS + ":2"));
        write(repo, FILE, text.replace("## " + SAVE, slow + "\n## " + SAVE));
        note = edit(repo, "slow first", "Write", BONUS);
        check("lesson: the lessons after it are left out and counted", note.contains("3 proven lessons were not looked at") && !note.contains(TOLD));
        TestRepo.reset(repo);
    }

    private static void everywhere(Path repo) throws IOException {
        String text = read(repo, FILE);
        git(repo, "update-ref", "refs/remotes/origin/main", "HEAD");
        for (String variable : new String[] {"", "SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET"}) {
            String where = variable.isEmpty() ? " on a machine" : " in CI with " + variable;
            Trusted.env = name -> name.equals(variable) ? "main" : null;
            write(repo, BONUS, "class Bonus {\n    Object o = new BigDecimal(0.02);\n}\n");
            sdlc(repo, "", "check", "--no-run");
            check("lesson: the check names a repeat" + where, code == 0 && out.contains("REPEATED  " + BONUS + ":2"));
            write(repo, FILE, text.substring(0, text.indexOf("## " + SAY)));
            sdlc(repo, "", "check", "--no-run");
            check("lesson: the lessons are those of the working files, and one that a change removes is named" + where,
                    code == 0 && !out.contains("REPEATED") && out.contains("removes or edits the lesson \"" + SAY + "\"") && out.contains("1 lesson watched"));
            TestRepo.reset(repo);
        }
        Trusted.env = name -> null;
    }

    private static void damaged(Path repo) throws IOException {
        String text = read(repo, FILE), first = text.substring(text.indexOf("## " + SAVE), text.indexOf("## " + SAY)), last = text.substring(text.indexOf("## " + SAY)), title = text.substring(0, text.indexOf("## "));
        String bad = "\"" + SAVE + "\" in " + FILE + ": ";
        Map<String, String> damage = new java.util.LinkedHashMap<>();
        damage.put(title + first.replace("`**/src/main/**/*.java`", "`{a,`") + last, bad + "the file pattern `{a,` cannot be read");
        damage.put(title + first.replace("- find:", "- except: `{a,`\n- find:") + last, bad + "the file pattern `{a,` cannot be read");
        damage.put(title + first.replaceAll("```\\n+$", "\n") + last, bad + "the ``` that closes its lines is missing");
        damage.put(title + "<<<<<<< HEAD\n" + first + "=======\n>>>>>>> other\n" + last, bad + "a merge left its markers in the file");
        damage.put(title + first.replace("- find:", "<<<<<<< HEAD\n- find: `a()`\n=======\n- find:").replace("- fix:", ">>>>>>> other\n- fix:") + last, bad + "a merge left its markers in the file");
        damage.put(title + first + "=======\n" + last, bad + "a merge left its markers in the file");
        damage.forEach((file, problem) -> {
            try {
                write(repo, FILE, file);
                write(repo, "src/main/java/shop/Main.java", "class Main {\n    Object o = new BigDecimal(0.02);\n}\n");
                String note = Json.str(Json.obj(Json.obj(Json.parse(edit(repo, problem + file.length(), "Write", "src/main/java/shop/Main.java"))).get("hookSpecificOutput")), "additionalContext");
                check("lesson: after an edit one line names the file and the damaged lesson, and the other one speaks: " + problem, note.lines().filter(l -> l.startsWith("A proven lesson is not used: " + problem)).count() == 1
                        && note.lines().filter(l -> l.contains("not used")).count() == 1 && note.contains("Lesson: " + SAY));
                check("lesson: and the other notes of the hook are there: " + problem, note.contains("You changed main code"));
                checkIt(repo);
                check("lesson: the check too: " + problem, code == 0 && out.contains("not used: " + problem) && out.contains("REPEATED  src/main/java/shop/Main.java:2"));
                preCommit(repo);
                check("lesson: and the commit: " + problem, code == 0 && out.contains("not used: " + problem) && out.contains("Repeats a corrected mistake: src/main/java/shop/Main.java:2") && out.contains("without a test change"));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            TestRepo.reset(repo);
        });
        write(repo, FILE, title + first + "<<<<<<< HEAD\n" + last + "=======\n" + last.replace(SAY, "Another one.") + ">>>>>>> other\n\n" + last.replace(SAY, "After it."));
        sdlc(repo, "", "lesson", "list");
        check("lesson: a merge of two new lessons costs those two and not the ones around them", code == 1 && out.contains(SAVE + "\n  proven") && out.contains("After it.\n  proven")
                && out.contains("NOT USED: \"" + SAY + "\"") && out.contains("NOT USED: \"Another one.\""));
        TestRepo.reset(repo);
        for (String option : List.of("--files", "--except")) {
            learn(repo, "HEAD~3", "--find", "new BigDecimal($NUMBER)", option, "{a,", "--say", "x");
            check("lesson: learn refuses a file pattern that cannot be read, given to " + option, code == 3 && out.contains("cannot be read") && out.lines().count() == 1);
        }
    }

    private static void proof(Path repo, Path shallow) throws IOException {
        String text = read(repo, FILE), id = sdlc.core.Git.commitId("HEAD~3").substring(0, 12), fix = "- fix: `" + id + "`";
        String bare = text.substring(0, text.lastIndexOf("```diff"));
        for (String[] c : new String[][] {{bare, "it does not hold the lines of a fix"}, {bare.replace(fix, "- fix: `0123456789ab`"), "it does not hold the lines of a fix"}}) {
            write(repo, FILE, c[0]);
            write(repo, BONUS, "class Bonus {\n    Object o = new BigDecimal(0.02);\n}\n");
            check("lesson: a lesson without proof says nothing to an agent: " + c[1], !edit(repo, "bare " + c[0].length(), "Write", BONUS).contains(TOLD));
            checkIt(repo);
            check("lesson: the check says that it is not proven: " + c[1], code == 0 && !out.contains("REPEATED") && out.contains("not proven, so it says nothing: \"" + SAY + "\" (" + c[1] + ")"));
            sdlc(repo, "", "lesson", "list");
            check("lesson: and so does the list: " + c[1], code == 1 && out.contains(SAY + "\n  NOT PROVEN: " + c[1]) && out.contains(SAVE + "\n  proven"));
            TestRepo.reset(repo);
        }
        write(repo, FILE, text.replace(fix, "- fix: `HEAD`"));
        sdlc(repo, "", "lesson", "list");
        check("lesson: a name that moves is no commit of a fix", code == 1 && out.contains("`fix` takes the id of a commit"));
        TestRepo.reset(repo);
        git(shallow, "clone", "-q", "--depth", "1", repo.toUri().toString(), "clone");
        Path clone = shallow.resolve("clone");
        write(clone, BONUS, "class Bonus {\n    Object o = new BigDecimal(0.02);\n}\n");
        check("lesson: in a shallow clone, which lacks the commit, the lesson speaks", edit(clone, "s1", "Write", BONUS).contains(SAY));
        sdlc(clone, "", "lesson", "list");
        check("lesson: and the list says that the commit is not there", code == 0 && out.contains(SAY + "\n  proven") && out.contains("  its commit " + id + " is not in this repository"));
        git(repo, "switch", "-q", "chore/SHOP-1-lessons");
        write(repo, TAX, "class Tax {\n    Object text = url(\"a\");\n    Object o = old(\"${{\");\n}\n");
        commit(repo, "Tax");
        write(repo, TAX, "class Tax {\n    Object text = url(\"a\");\n    Object o = fresh(\"${{\");\n}\n");
        commit(repo, "Fix the tax");
        learn(repo, "HEAD", "--find", "old(\"${{\")", "--files", "src/main/**", "--say", "Use fresh.");
        int learned = code;
        sdlc(repo, "", "lesson", "list");
        check("lesson: a pattern that names no kind of file keeps the proof of the code it was learned from", learned == 0 && code == 0 && out.contains("Use fresh.\n  proven"));
        TestRepo.reset(repo);
    }

    // The fix and its lesson are made on a branch, squashed into main, and main is cloned: the commit of the fix stays behind.
    private static void squashed(Path folder) throws IOException {
        Path team = folder.resolve("team"), clone = folder.resolve("clone");
        Files.createDirectories(team);
        shop(team);
        git(team, "switch", "-q", "-c", "chore/SHOP-2-tax");
        write(team, TAX, "class Tax {\n    Object o = new BigDecimal(\"0.08\");\n}\n");
        commit(team, "Fix the tax");
        learn(team, "HEAD", "--find", "new BigDecimal($NUMBER)", "--say", SAY);
        String fix = sdlc.core.Git.commitId("HEAD").substring(0, 12);
        commit(team, "Lesson");
        git(team, "switch", "-q", "main");
        git(team, "merge", "-q", "--squash", "chore/SHOP-2-tax");
        commitStaged(team, "Fix the tax (squashed)");
        git(folder, "clone", "-q", "--single-branch", "--branch", "main", team.toUri().toString(), "clone");
        write(clone, BONUS, "class Bonus {\n    Object o = new BigDecimal(0.02);\n}\n");
        check("lesson: after a squash merge, where the commit of the fix is gone, the lesson still speaks", edit(clone, "s1", "Write", BONUS).contains(SAY));
        checkIt(clone);
        check("lesson: also in the check", code == 0 && out.contains("REPEATED  " + BONUS + ":2") && !out.contains("not proven"));
        sdlc(clone, "", "lesson", "list");
        check("lesson: and the list says in one line that the commit is not there", code == 0 && out.contains(SAY + "\n  proven") && out.lines().filter(l -> l.startsWith("  its commit " + fix + " is not in this repository")).count() == 1);
    }

    private static final String SECRET = "q8Zk2" + "LmP0wXr9", HIDDEN = "  (not shown: looks like a password or a token)";

    private static void hides(TestRepo repos) throws IOException {
        String java = "class Client {\n    String apiToken = \"%s\";\n}\n", split = "class Client {\n    String apiToken =\n            \"%s\";\n}\n";
        for (String[] c : new String[][] {{"src/main/java/shop/Client.java", java, "String apiToken = $STRING", "2"}, {"src/main/java/shop/Client.java", split, "String apiToken = $STRING", "2"},
                {"app/application.yml", "db:\n  password: %s\n", "password: $NAME", "2"}, {"app/.env", "MODE=test\nAPI_TOKEN=%s\n", "API_TOKEN=$NAME", "2"},
                {"app/.env.production", "MODE=live\nDB_PASSWORD=%s\n", "DB_PASSWORD=$NAME", "2"}, {"app/client.py", "MODE = 1\npassword = \"%s\"\n", "password = $STRING", "2"},
                {"app/client.ts", "const db = {\n  password: \"%s\" };\n", "password: $STRING", "2"},
                {"src/test/java/shop/ClientTest.java", java.replace("apiToken", "password"), "String password = $STRING", "2"}}) {
            Path repo = shop(repos.temp("sdlc-lesson-secret"));
            String path = c[0], other = path.replace("Client", "Other").replace("app/", "web/"), at = ":" + c[3] + HIDDEN, leak = String.format(c[1], SECRET), of = " (" + path + ", " + c[1].length() + ")";
            write(repo, path, leak);
            write(repo, other, leak);
            commit(repo, "Client");
            learn(repo, "HEAD", "--find", c[2]);
            check("lesson: a check that is not proven shows no secret" + of, code == 1 && out.contains("also finds what the fix itself wrote") && out.contains(path + at) && !out.contains(SECRET));
            write(repo, path, "removed\n");
            commit(repo, "Fix the client");
            learn(repo, "HEAD", "--find", c[2]);
            String without = out;
            learn(repo, "HEAD", "--find", c[2], "--say", "Read it from the vault.");
            for (String said : List.of(without, out)) check("lesson: a fix that takes a secret away shows none and is not saved, with and without --say" + of,
                    code == 1 && said.contains(path + at) && said.contains("Not saved: this lesson looks like it holds a password or a token") && !said.contains(SECRET) && !Files.exists(repo.resolve(FILE)));

            String glob = "**/*" + path.substring(path.lastIndexOf('.')), mine = "\n## Read it from the vault.\n- files: `" + glob + "`\n- find: `" + c[2] + "`\n```diff\n-" + c[2].replace("$STRING", "\"x\"").replace("$NAME", "x") + "\n+removed\n```\n";
            git(repo, "switch", "-q", "-c", "chore/SHOP-1-lessons");
            write(repo, FILE, mine);
            commit(repo, "Lesson");
            sdlc(repo, "", "lesson", "list");
            check("lesson: the list shows no secret of the code today" + of, code == 0 && out.contains("Read it from the vault.\n  proven") && out.contains(other + at) && !out.contains(SECRET));
            write(repo, path, leak);
            String note = edit(repo, "s1", "Write", path);
            check("lesson: nor does the note after an edit" + of, note.contains(TOLD + "\\n" + path + at) && !note.contains(SECRET));
            checkIt(repo);
            check("lesson: nor the check" + of, out.contains("REPEATED  " + path + at) && !out.contains(SECRET));
            preCommit(repo);
            check("lesson: nor the commit hook" + of, out.contains("Repeats a corrected mistake: " + path + at) && !out.contains(SECRET));
            write(repo, path, "removed\n");
            write(repo, path.replace("Client", "Plain").replace("app/", "lib/"), String.format(c[1], "short"));
            check("lesson: an ordinary line is still shown" + of, edit(repo, "s2", "Write", path.replace("Client", "Plain").replace("app/", "lib/")).contains(c[1] == split ? "String apiToken =" : "short"));

            String line = c[1] == split ? String.format(java, SECRET).split("\n")[1].strip() : leak.split("\n")[1].strip(), hidden = "the lesson in line 2 of " + FILE + " looks like it holds a password or a token";
            for (String[] by : new String[][] {{"diff", mine.replace("+removed", "+" + line)}, {"find", mine.replace("find: `" + c[2] + "`", "find: `" + line + "`")}, {"say", mine.replace("vault.", "vault, not " + line)},
                    {"a section that cannot be read", mine.replace("vault.", "vault, not " + line).replace("- find:", "- finds:")}}) {
                write(repo, FILE, by[1]);
                write(repo, path, leak);
                String all = edit(repo, by[0], "Write", path);
                sdlc(repo, "", "lesson", "list");
                all += out;
                checkIt(repo);
                all += out;
                preCommit(repo);
                all += out;
                check("lesson: a secret that somebody wrote into a lesson is shown nowhere: " + by[0] + of, all.split(hidden, -1).length == 5 && !all.contains(SECRET));
            }
        }
    }

    // Code that only names a password is shown, in a place and in a lesson.
    private static void namesOnly(TestRepo repos) throws IOException {
        for (String[] c : new String[][] {{"src/main/java/shop/Login.java", "password = request.getPassword();", "password = $X.getPassword()"}, {"app/login.ts", "token: string;", "token: string"},
                {"app/login.py", "password = request.get_password()", "password = $X.get_password()"}, {"app/login.rb", "password = request.password_value", "password = $X.password_value"}}) {
            Path repo = shop(repos.temp("sdlc-lesson-names"));
            String glob = "**/*" + c[0].substring(c[0].lastIndexOf('.')), mine = "\n## Ask the session, not the request.\n- files: `" + glob + "`\n- find: `" + c[2] + "`\n```diff\n-" + c[1] + "\n+ask()\n```\n";
            git(repo, "switch", "-q", "-c", "chore/SHOP-1-lessons");
            write(repo, FILE, mine);
            commit(repo, "Lesson");
            write(repo, c[0], c[1] + "\n");
            String place = c[0] + ":1  " + c[1];
            check("lesson: a line that only names a password or a token is shown after an edit (" + c[0] + ")", edit(repo, "s1", "Write", c[0]).contains(place));
            checkIt(repo);
            check("lesson: and by the check (" + c[0] + ")", out.contains("REPEATED  " + place));
            commit(repo, "Login");
            sdlc(repo, "", "lesson", "list");
            check("lesson: and in the list (" + c[0] + ")", code == 0 && out.contains(c[0] + ":1  " + c[2].replace("$X", "request")));

            write(repo, FILE, mine.replace("the request.", "password=" + SECRET + "."));
            sdlc(repo, "", "lesson", "list");
            check("lesson: password=... in a sentence is a secret for every kind of file (" + c[0] + ")", code == 1 && out.contains("looks like it holds a password") && !out.contains(SECRET));
            write(repo, FILE, mine.replace("the request.", "the request. It was password: " + SECRET + "."));
            sdlc(repo, "", "lesson", "list");
            check("lesson: so is password: ... (" + c[0] + ")", code == 1 && out.contains("looks like it holds a password") && !out.contains(SECRET));
            write(repo, FILE, mine.replace("the request.", "the password: attackers read it."));
            sdlc(repo, "", "lesson", "list");
            check("lesson: a sentence on passwords is none (" + c[0] + ")", code == 0 && out.contains("not the password: attackers"));
        }
        Path repo = shop(repos.temp("sdlc-lesson-comment"));
        write(repo, "src/main/java/shop/Client.java", "class Client {\n    // password=" + SECRET + "\n    int a = open(1);\n}\n");
        commit(repo, "Client");
        write(repo, "src/main/java/shop/Client.java", "class Client {\n    int a = open(2);\n}\n");
        commit(repo, "Fix the client");
        for (String[] c : new String[][] {{"conf/db.json", "\"password\": \"" + SECRET + "\""}, {"conf/db.xml", "<password>" + SECRET + "</password>"}, {"app/db.py", "db.set_password(\"" + SECRET + "\")"}, {"cmd/db.go", "token := \"" + SECRET + "\""}, {"ci/db.groovy", "db.setPassword('" + SECRET + "')"}, {"ci/xml.groovy", "text '<password>" + SECRET + "</password>'"}, {"Jenkinsfile", "db.setPassword('" + SECRET + "')"}}) {
            write(repo, FILE, "\n## Open two.\n- files: `" + c[0] + "`\n- find: `open(1)`\n```diff\n-open(1)\n-" + c[1] + "\n+open(2)\n```\n");
            sdlc(repo, "", "lesson", "list");
            check("lesson: the commit check and the lessons know the same forms (" + c[0] + ")", code == 1 && out.contains("looks like it holds a password") && !out.contains(SECRET));
        }
        Files.delete(repo.resolve(FILE));
        for (String[] say : new String[][] {{}, {"--say", "Open two."}}) {
            learn(repo, java.util.stream.Stream.concat(java.util.stream.Stream.of("HEAD", "--find", "open(1)"), java.util.stream.Stream.of(say)).toArray(String[]::new));
            check("lesson: an unquoted password beside the mistake is not kept, with " + say.length + " more words", code == 1 && out.contains("Not saved: this lesson looks like it holds") && !out.contains(SECRET) && !Files.exists(repo.resolve(FILE)));
        }
    }

    private static void limits(Path repo, Path elsewhere) throws IOException {
        String text = read(repo, FILE), id = sdlc.core.Git.commitId("HEAD~3").substring(0, 12), wrong = "class Bonus {\n    Object o = new BigDecimal(0.02);\n}\n";
        learn(repo, "--find", "new BigDecimal($NUMBER)", id);
        check("lesson: a commit after the options is used", code == 0 && out.contains("before " + id));
        learn(repo, "--many", "--find", "new BigDecimal($NUMBER)", id, "--files", "**/*.java");
        check("lesson: also between them", code == 0 && out.contains("before " + id));
        learn(repo, id, "--find", "new BigDecimal($NUMBER)", "HEAD");
        check("lesson: a second commit is refused", code == 3 && out.contains("two: " + id + " and HEAD"));
        learn(repo, id, "--find", "new BigDecimal($NUMBER)", "--say", "x".repeat(301));
        check("lesson: a sentence of more than 300 signs is refused", code == 3 && out.contains("at most 300 signs"));
        write(repo, FILE, text.replace(SAY, "x".repeat(301)));
        write(repo, BONUS, wrong);
        String note = edit(repo, "long", "Write", BONUS);
        check("lesson: also in the file, and it is not shown in full", note.contains("at most 300 signs") && !note.contains(TOLD) && !note.contains("x".repeat(100)));
        for (String more : List.of(" // " + "y".repeat(2000), "\n+y".repeat(40))) {
            write(repo, FILE, text.replace("+BigDecimal rate = new BigDecimal(\"0.15\");", "+BigDecimal rate = new BigDecimal(\"0.15\");" + more));
            note = edit(repo, "diff" + more.length(), "Write", BONUS);
            check("lesson: lines longer than an agent should read make a lesson unused", note.contains("not used: \\\"" + SAY) && note.contains("more than 40 or longer than 2000 signs") && !note.contains(TOLD));
        }
        TestRepo.reset(repo);
        String wide = "class Wide { Object s = \"" + "z".repeat(3000) + "\"; Object o = old(1); }\n";
        write(repo, BONUS, wide);
        commit(repo, "Wide");
        write(repo, BONUS, wide.replace("old(", "fresh("));
        commit(repo, "Fix the wide one");
        learn(repo, "HEAD", "--find", "old($NUMBER)", "--say", "Use fresh.");
        check("lesson: lines too long to keep are not saved", code == 1 && out.contains("Not saved: the lines that show it are too long") && read(repo, FILE).equals(text));

        String big = "// " + "a".repeat((1 << 20) - wrong.length() - 4) + "\n";
        write(repo, BONUS, big + wrong);
        check("lesson: a file of 1 MB is looked at after an edit", edit(repo, "big", "Write", BONUS).contains(TOLD));
        write(repo, BONUS, "//" + big + wrong);
        check("lesson: a larger one is not", !edit(repo, "bigger", "Write", BONUS).contains(TOLD) && code == 0);
        commit(repo, "A very large file");
        write(repo, BONUS, wrong);
        check("lesson: a file that was too large before the edit is not taken for a new one", !edit(repo, "smaller", "Write", BONUS).contains(TOLD));
        commit(repo, "Smaller");
        String args = java.util.stream.IntStream.range(0, 100).mapToObj(i -> "x" + i).collect(java.util.stream.Collectors.joining(", "));
        for (int some : new int[] {4, 100}) {
            String call = "class Bonus {\n    Object o = f(" + args.substring(0, args.indexOf("x" + (some - 1))) + "y, z, y, z);\n}\n";
            write(repo, BONUS, call);
            commit(repo, "Call");
            write(repo, BONUS, "class Bonus { }\n");
            commit(repo, "No call");
            check("lesson: a place that takes too many steps to read is given up, a short one is found: " + some, finds(repo, "f(..., $A, ..., $B, ..., $A, $B)") == (some == 4));
        }

        if (!TestRepo.linksMade(repo, "lessons through a link")) return;
        Files.delete(repo.resolve(FILE));
        write(elsewhere, "lessons.md", "untouched\n");
        TestRepo.link(repo, FILE, elsewhere.resolve("lessons.md").toString());
        learn(repo, id, "--find", "new BigDecimal($NUMBER)", "--say", SAY);
        check("lesson: nothing is written through a link in place of the file", code == 3 && out.contains(FILE + " is a link") && Files.readString(elsewhere.resolve("lessons.md")).equals("untouched\n"));
        sdlc.util.Fs.removeTree(repo.resolve("docs/agent"));
        TestRepo.link(repo, "docs/agent", elsewhere.toString());
        learn(repo, id, "--find", "new BigDecimal($NUMBER)", "--say", SAY);
        check("lesson: nor through a link in place of its folder", code == 3 && out.contains("docs/agent is a link") && !Files.exists(elsewhere.resolve("proven-lessons.md")));
    }
}
