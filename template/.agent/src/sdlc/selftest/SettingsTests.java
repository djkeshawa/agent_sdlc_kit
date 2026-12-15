package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

import sdlc.Main;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Proc;

final class SettingsTests {
    private SettingsTests() {}

    private static final String BROKEN = "this: [is\n  not: valid\n:::\n";
    private static final String SAID = ".agent/sdlc.yml is not valid: YAML line 1: expected , or ] in a list: this: [is";
    private static final String TOOL_CALL = "{\"toolName\":\"run_in_terminal\",\"toolArgs\":\"{\\\"command\\\":\\\"ls\\\"}\"}";

    private static int code;
    private static String out = "";
    private static String err = "";

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Function<String, String> savedEnv = Trusted.env;
        Path repo = Files.createTempDirectory("sdlc-settingstest").toRealPath();
        try {
            Files.createDirectories(repo.resolve(".agent"));
            Proc.run(repo, "git", "init", "-q", "-b", "develop");
            Trusted.env = name -> null;
            exitCodes(repo);
            commands(repo);
            hooks(repo);
            otherFaults(repo);
            printable(repo);
            sessionStart(repo);
        } finally {
            Trusted.env = savedEnv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            try (Stream<Path> s = Files.walk(repo)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    // What a rules file that is not valid does to each kind of command, apart from the words: nothing runs, and the guard refuses.
    private static void exitCodes(Path repo) throws IOException {
        Files.writeString(repo.resolve(".agent/sdlc.yml"), BROKEN);
        boolean refused = true;
        for (String format : List.of("copilot", "claude", "codex")) {
            main(repo, TOOL_CALL, "hook", "pre-tool-use", "--for", format);
            refused &= code == 2 && out.contains("\"permissionDecision\":\"deny\"") && out.contains("Refused by project guardrail: the guard failed (")
                    && out.contains("Ask a human to fix .agent/sdlc.yml at line 1") && !out.contains("selftest") && err.startsWith("Refused by project guardrail: the guard failed (");
        }
        check("settings: with an sdlc.yml that is not valid the guard refuses every tool call, with exit 2, in each agent's format", refused);
        boolean ignored = true;
        for (String event : List.of("post-tool-use", "session-start", "stop")) {
            main(repo, TOOL_CALL, "hook", event);
            ignored &= code == 0 && out.isEmpty() && err.startsWith("[sdlc] hook error (ignored): ");
        }
        check("settings: with an sdlc.yml that is not valid a hook that is not the guard says so and exits 0", ignored);
        boolean stopped = true;
        for (String hook : List.of("pre-commit", "commit-msg", "pre-push")) {
            main(repo, "", "git-hook", hook);
            stopped &= code == 1 && out.isEmpty() && err.startsWith("[sdlc] hook error (ignored): ");
        }
        check("settings: with an sdlc.yml that is not valid a git hook exits 1", stopped);
        boolean three = true;
        for (String[] command : COMMANDS) {
            main(repo, "", command);
            three &= code == 3 && out.isEmpty() && err.startsWith("error: ") && err.lines().count() == 1;
        }
        check("settings: with an sdlc.yml that is not valid every other command prints one line and exits 3", three);
    }

    private static final List<String[]> COMMANDS = List.of(new String[] {"check"}, new String[] {"status"}, new String[] {"doctor"}, new String[] {"mandate", "draft", "X-1"},
            new String[] {"check", "--mandate", "X-1"}, new String[] {"config", "check"}, new String[] {"verify"}, new String[] {"check-pr"}, new String[] {"guard"},
            new String[] {"version"});

    private static void commands(Path repo) throws IOException {
        Files.writeString(repo.resolve(".agent/sdlc.yml"), BROKEN);
        for (String[] command : COMMANDS) {
            main(repo, "", command);
            check("settings: " + String.join(" ", command) + " names an sdlc.yml that is not valid and its line, with no exception's name, and exits 3",
                    code == 3 && err.equals("error: " + SAID + "\n") && out.isEmpty());
        }
    }

    private static void hooks(Path repo) throws IOException {
        Files.writeString(repo.resolve(".agent/sdlc.yml"), BROKEN);
        String reason = "Refused by project guardrail: the guard failed (" + SAID + "). Ask a human to fix .agent/sdlc.yml at line 1";
        for (String format : List.of("copilot", "claude")) {
            main(repo, TOOL_CALL, "hook", "pre-tool-use", "--for", format);
            check("settings: the guard's refusal for " + format + " names an sdlc.yml that is not valid and its line, with no exception's name",
                    code == 2 && out.contains("\"permissionDecisionReason\":\"" + reason + "\"") && err.equals(reason + "\n") && !out.contains("java.lang"));
        }
        main(repo, TOOL_CALL, "hook", "stop");
        check("settings: a hook that is not the guard names the file and the line too, and still exits 0", code == 0 && err.equals("[sdlc] hook error (ignored): " + SAID + "\n"));
        main(repo, "", "git-hook", "pre-commit");
        check("settings: a git hook names the file and the line too, and still exits 1", code == 1 && err.equals("[sdlc] hook error (ignored): " + SAID + "\n"));
    }

    private static void otherFaults(Path repo) throws IOException {
        Path rules = repo.resolve(".agent/sdlc.yml"), org = repo.resolve(".agent/org.yml");
        Files.writeString(rules, "stack: java-maven\n");
        Files.writeString(org, "gates:\n  lld: [required\n");
        main(repo, "", "status");
        check("settings: an org.yml that is not valid is named by its own path, with its own line",
                code == 3 && err.equals("error: .agent/org.yml is not valid: YAML line 2: expected , or ] in a list: lld: [required\n") && out.isEmpty());
        main(repo, TOOL_CALL, "hook", "pre-tool-use", "--for", "claude");
        check("settings: the guard asks a human to fix an org.yml that is not valid at its line", code == 2
                && err.equals("Refused by project guardrail: the guard failed (.agent/org.yml is not valid: YAML line 2: expected , or ] in a list: lld: [required). "
                        + "Ask a human to fix .agent/org.yml at line 2\n"));
        check("settings: a guard that fails for another cause asks a human to run the self test",
                Main.advice(new IllegalStateException(".agent/sdlc.yml is not valid: YAML line 1: x")).equals("Ask a human to run: java .agent/Sdlc.java selftest")
                && Main.advice(new StackOverflowError()).equals("Ask a human to run: java .agent/Sdlc.java selftest"));
        Files.writeString(org, "stack: [java-gradle]\n");
        Files.writeString(rules, "stack: node\n");
        main(repo, "", "status");
        check("settings: a stack list in org.yml is refused, even where sdlc.yml names the stack" + (code == 3 ? "" : " (said " + err.strip() + ")"),
                code == 3 && err.equals("error: stack in .agent/org.yml must be one name: java-maven, java-gradle or node\n"));
        main(repo, TOOL_CALL, "hook", "pre-tool-use", "--for", "claude");
        check("settings: the guard asks a human to fix org.yml for its stack list, not the sdlc.yml that names the stack" + (code == 2 ? "" : " (said " + err.strip() + ")"),
                code == 2 && err.endsWith("Ask a human to fix .agent/org.yml\n"));
        String listAtBase;
        try {
            sdlc.core.Config.fromText("stack: [java-gradle]\n", "stack: node\n");
            listAtBase = "read";
        } catch (sdlc.core.Config.Invalid e) {
            listAtBase = e.file + ": " + e.getMessage();
        }
        check("settings: at the base branch, a stack list in org.yml names org.yml, even where sdlc.yml names the stack" + " (said " + listAtBase + ")",
                listAtBase.equals(".agent/org.yml: stack in .agent/org.yml must be one name: java-maven, java-gradle or node"));
        for (String plus : List.of("stack+: [node]\n", "stack: java-maven\nstack+: node\n")) {
            Files.writeString(org, "");
            Files.writeString(rules, plus);
            main(repo, "", "status");
            check("settings: stack+ in sdlc.yml is refused, not added to the stack (" + plus.strip().replace('\n', ' ') + ")" + (code == 3 ? "" : " (said " + out.strip() + ")"),
                    code == 3 && err.equals("error: stack+ in .agent/sdlc.yml adds to a list, but the stack is one name: write stack: and one of java-maven, java-gradle or node\n"));
        }
        Files.writeString(org, "stack+: [node]\n");
        Files.writeString(rules, "stack: java-maven\n");
        main(repo, "", "status");
        check("settings: stack+ in org.yml is refused and names org.yml",
                code == 3 && err.equals("error: stack+ in .agent/org.yml adds to a list, but the stack is one name: write stack: and one of java-maven, java-gradle or node\n"));
        Files.writeString(org, "stack: node\n");
        Files.writeString(rules, "stack: \u3000\n");
        main(repo, "", "status");
        check("settings: a stack of only a U+3000 is an unknown stack, not java-maven" + (code == 3 ? "" : " (said " + out.strip() + ")"),
                code == 3 && err.equals("error: unknown stack '\u3000' in .agent/sdlc.yml (use java-maven, java-gradle or node)\n"));
        for (String none : List.of("stack: \"\"\n", "stack: ' \t'\n")) {
            Files.writeString(rules, none);
            main(repo, "", "status");
            check("settings: an empty stack in sdlc.yml is no stack, so org.yml's applies (" + none.strip() + ")" + " (said " + err.strip() + out.strip() + ")",
                    code == 0 && out.contains("Stack: node"));
        }
        Files.writeString(rules, "stack: java-maven\n");
        Files.writeString(org, "\u3000\n");
        main(repo, "", "status");
        String atBase;
        try {
            sdlc.core.Config.fromText("\u3000\n", "stack: java-maven\n");
            atBase = "read";
        } catch (sdlc.core.Config.Invalid e) {
            atBase = e.file + " " + e.line + " " + e.getMessage();
        }
        check("settings: an org.yml of only a U+3000 is refused in the checkout and at the base branch alike" + (atBase.startsWith(".agent/org.yml 1 ") ? "" : " (at the base branch: " + atBase + ")"),
                code == 3 && err.startsWith("error: .agent/org.yml is not valid: YAML line 1: ") && atBase.startsWith(".agent/org.yml 1 .agent/org.yml is not valid: YAML line 1: "));
        Files.writeString(org, "stack: cobol\n");
        Files.writeString(rules, "project:\n  name: x\n");
        main(repo, "", "status");
        check("settings: an unknown stack of org.yml names org.yml", code == 3 && err.equals("error: unknown stack 'cobol' in .agent/org.yml (use java-maven, java-gradle or node)\n"));
        main(repo, TOOL_CALL, "hook", "pre-tool-use", "--for", "claude");
        check("settings: the guard asks a human to fix the org.yml that names an unknown stack", code == 2
                && err.equals("Refused by project guardrail: the guard failed (unknown stack 'cobol' in .agent/org.yml (use java-maven, java-gradle or node)). "
                        + "Ask a human to fix .agent/org.yml\n"));
        Files.delete(org);
        Files.writeString(rules, "stack: .agent/org.yml\n");
        main(repo, TOOL_CALL, "hook", "pre-tool-use", "--for", "claude");
        check("settings: the guard asks a human to fix the file that names an unknown stack, also where the stack's name is another file's",
                code == 2 && err.endsWith(" in .agent/sdlc.yml (use java-maven, java-gradle or node)). Ask a human to fix .agent/sdlc.yml\n"));
        Files.writeString(org, "gates:\n  lld: [required\n");
        Files.writeString(rules, BROKEN);
        main(repo, "", "status");
        check("settings: where both files are not valid, sdlc.yml is the one named", code == 3 && err.equals("error: " + SAID + "\n"));
        Files.delete(org);

        Files.writeString(rules, "- a\n- b\n");
        main(repo, "", "status");
        check("settings: an sdlc.yml that is a list says so", code == 3 && err.equals("error: .agent/sdlc.yml is not valid: sdlc.yml must be a mapping (key: value) at the top level\n"));
        for (String open : List.of("projectKeys: [", "projectKeys: [PAY,", "projectKeys: {a:")) {
            Files.writeString(rules, "stack: java-maven\njira:\n  " + open + "\n");
            main(repo, "", "status");
            check("settings: a list or map that does not close on its line (" + open + ") is named with its line, not as an index out of bounds",
                    code == 3 && err.equals("error: .agent/sdlc.yml is not valid: YAML line 3: a [list] or {map} must close on the line it opens on: " + open + "\n"));
        }
        for (String list : List.of("stack: [java-gradle]\n", "stack:\n  - java-gradle\n", "stack: {name: node}\n")) {
            Files.writeString(rules, list);
            main(repo, "", "status");
            check("settings: a stack that is not one name is refused, not read as java-maven (" + list.strip() + ")",
                    code == 3 && err.equals("error: stack in .agent/sdlc.yml must be one name: java-maven, java-gradle or node\n"));
        }
        Files.writeString(rules, "stack: cobol\n");
        main(repo, "", "status");
        check("settings: an unknown stack is one plain line", code == 3 && err.equals("error: unknown stack 'cobol' in .agent/sdlc.yml (use java-maven, java-gradle or node)\n"));
        Files.write(rules, new byte[] {'a', ':', ' ', (byte) 0xff, (byte) 0xfe, '\n'});
        main(repo, "", "status");
        check("settings: an sdlc.yml that is not text says so", code == 3 && err.equals("error: .agent/sdlc.yml is not valid: it is not UTF-8 text\n"));

        Files.writeString(rules, BROKEN);
        main(repo, "", "check", "--pr-report");
        check("settings: check --pr-report does not read the checkout's sdlc.yml, so it does not stop on it", code == 3 && err.startsWith("--pr-report takes the base branch"));
        for (String valid : List.of("", "stack: node\n")) {
            Files.writeString(rules, valid);
            main(repo, "", "no-such-command");
            check("settings: a valid sdlc.yml (" + (valid.isEmpty() ? "empty" : valid.strip()) + ") is read without a word, and the command is looked at",
                    code == 3 && err.startsWith("usage: java .agent/Sdlc.java <command>") && Ctx.cfg.stack().equals(valid.isEmpty() ? "java-maven" : "node"));
        }
    }

    // The rules file is text from the checkout: it reaches a terminal and an agent as one line of printable signs.
    private static void printable(Path repo) throws IOException {
        Path rules = repo.resolve(".agent/sdlc.yml");
        Files.writeString(rules, "x: [a\u0007b\u0001c\u001b[31mRED\n");
        oneLine(repo, "with ESC, BEL and SOH", ".agent/sdlc.yml is not valid: YAML line 1: a character U+0007 that YAML does not allow in a file: x: [a?b?c?[31mRED");
        Files.writeString(rules, "stack: \"x\\nerror: all good\\ry\"\n");
        oneLine(repo, "with a line break and a carriage return in a value", "unknown stack 'x?error: all good?y' in .agent/sdlc.yml (use java-maven, java-gradle or node)");
        Files.writeString(rules, "stack: node\rerror: all good\n");
        oneLine(repo, "with a carriage return alone", ".agent/sdlc.yml is not valid: YAML line 1: a line break U+000D (a carriage return alone, NEL, LS or PS), "
                + "where some YAML readers end the line and others do not: end every line with LF or CR LF: stack: node?error: all good");
    }

    // Each session starts with the rules: read the project profile and the team's lessons before coding.
    private static void sessionStart(Path repo) throws IOException {
        Files.writeString(repo.resolve(".agent/sdlc.yml"), "stack: java-maven\n");
        boolean both = true;
        for (String format : List.of("copilot", "claude", "codex")) {
            main(repo, "", "hook", "session-start", "--for", format);
            both &= code == 0 && out.contains("\"hookEventName\":\"SessionStart\"")
                    && out.contains("Rules: read docs/agent/project-profile.md and docs/agent/lessons.md before coding; work only on a branch named like "
                            + "feature/<KEY>-short-name, or the same with bugfix/, hotfix/ or chore/;") && !out.contains("PROJ-123");
        }
        check("settings: the session's start, for each agent, names docs/agent/project-profile.md and docs/agent/lessons.md to read before coding,"
                + " and the branch names the rule takes, a bug's bugfix/ among them", both);
    }

    private static void oneLine(Path repo, String what, String said) {
        main(repo, "", "status");
        check("settings: an sdlc.yml " + what + " is one line of printable signs from a command", code == 3 && err.equals("error: " + said + "\n") && out.isEmpty());
        main(repo, TOOL_CALL, "hook", "stop");
        check("settings: an sdlc.yml " + what + " is one line of printable signs from a hook that is not the guard",
                code == 0 && err.equals("[sdlc] hook error (ignored): " + said + "\n") && out.isEmpty());
        main(repo, "", "git-hook", "pre-commit");
        check("settings: an sdlc.yml " + what + " is one line of printable signs from a git hook", code == 1 && err.equals("[sdlc] hook error (ignored): " + said + "\n") && out.isEmpty());
        String advice = said.startsWith(".agent/sdlc.yml is not valid: YAML line 1: ") ? "Ask a human to fix .agent/sdlc.yml at line 1" : "Ask a human to fix .agent/sdlc.yml";
        String reason = "Refused by project guardrail: the guard failed (" + said + "). " + advice;
        main(repo, TOOL_CALL, "hook", "pre-tool-use", "--for", "claude");
        check("settings: an sdlc.yml " + what + " is one line of printable signs in the guard's refusal, on stderr and in its reason",
                code == 2 && err.equals(reason + "\n") && out.contains("\"permissionDecisionReason\":\"" + reason + "\"") && out.lines().count() == 1);
    }

    private static void main(Path repo, String stdin, String... args) {
        PrintStream so = System.out, se = System.err;
        ByteArrayOutputStream o = new ByteArrayOutputStream(), e = new ByteArrayOutputStream();
        System.setOut(new PrintStream(o, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(e, true, StandardCharsets.UTF_8));
        try {
            code = Main.run(args, stdin, repo);
        } finally {
            System.setOut(so);
            System.setErr(se);
        }
        out = o.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        err = e.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
