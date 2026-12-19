package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import sdlc.Main;
import sdlc.cli.Options;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;

// An option a command does not read is refused before anything runs; the table of options agrees with the usage text both ways.
final class OptionsTests {
    private OptionsTests() {}

    private static final String RULES = "stack: java-maven\njira:\n  projectKeys: [PROJ]\ngates:\n  lld: off\n";
    private static final String TASK = "{\"story\": \"PROJ-9\", \"task\": \"PROJ-9/T1\"}\n";
    private static final String STATE = "{\"story\": \"PROJ-9\", \"tasks\": {\"PROJ-9/T1\": {\"id\": \"T1\", \"title\": \"Refunds\", \"scope\": [\"src/**\"], \"status\": \"started\"}}}\n";
    private static final Pattern OPTION = Pattern.compile("--[a-z][a-z-]*");

    private static int code;
    private static String out = "";
    private static String err = "";

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-options").toRealPath();
        try {
            Files.createDirectories(repo.resolve(".agent"));
            Files.writeString(repo.resolve(".agent/sdlc.yml"), RULES);
            Proc.run(repo, "git", "init", "-q", "-b", "feature/PROJ-9-refunds");
            Files.writeString(repo.resolve("README.md"), "x\n");
            Proc.run(repo, "git", "add", "-A");
            Proc.run(repo, "git", "-c", "user.name=t", "-c", "user.email=t@x", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "chore(PROJ-1): start");
            refusedBeforeRunning(repo);
            sentences();
            ownAnswers(repo);
            hooksAsBefore(repo);
            usageAgrees(repo);
            callers();
        } finally {
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
        }
    }

    // `task finish --help` closed the active task: the option was never read.
    private static void refusedBeforeRunning(Path repo) throws IOException {
        Path current = repo.resolve(".sdlc/current.json"), state = repo.resolve(".sdlc/PROJ-9/state.json");
        sdlc.util.Fs.makeParent(state);
        Files.writeString(current, TASK);
        Files.writeString(state, STATE);
        main(repo, "task", "finish", "--help");
        check("options: `task finish --help` closes no task, with one line and exit 3", code == 3 && out.isEmpty() && err.lines().count() == 1
                && err.strip().equals("--help is not an option of `task finish`, so nothing ran. It takes no options.")
                && Files.readString(current).equals(TASK) && Files.readString(state).equals(STATE));
        main(repo, "task", "finish", "-h");
        check("options: `task finish -h` closes no task, with one line and exit 3", code == 3 && out.isEmpty() && err.lines().count() == 1
                && err.strip().equals("`-h` is not an option of `task finish`, so nothing ran. Options are written with two plain dashes. It takes no options.")
                && Files.readString(current).equals(TASK) && Files.readString(state).equals(STATE));
        main(repo, "check", "--mandate", "X", "--base", "main", "--no-run", "-require-approval");
        check("options: check with -require-approval after a flag runs nothing and names --require-approval", code == 3 && out.isEmpty() && err.lines().count() == 1
                && err.strip().equals("`-require-approval` is not read, so nothing ran. Options are written with two plain dashes: --require-approval."));
        for (String dash : List.of("\u2013", "\u2014", "\u2212", "\u2014\u2014")) {
            main(repo, "check", "--mandate", "X", "--base", "main", "--no-run", dash + "require-approval");
            check("options: check with " + dash + "require-approval pasted from a page runs nothing and says the dash is not a plain one", code == 3 && out.isEmpty()
                    && err.lines().count() == 1 && err.strip().equals("`" + dash + "require-approval` is not read, so nothing ran: its dash is not a plain one"
                    + " (a page or a chat may have changed it). Options are written with two plain dashes: --require-approval."));
        }
        main(repo, "mandate", "list", "-a\nb");
        check("options: a word with a line break in it is refused on one line", code == 3 && err.lines().count() == 1 && err.startsWith("`-a?b` is not an option of `mandate list`"));
        main(repo, "check", "--mandate", "X", "--require-aproval");
        check("options: a misspelt --require-approval is refused with exit 3, naming the right spelling", code == 3 && out.isEmpty()
                && err.startsWith("--require-aproval is not an option of `check`, so nothing ran. Its options: --base, ") && err.contains(", --require-approval, "));
        main(repo, "status", "--bogus");
        check("options: status with an option it does not read says it takes none", code == 3 && out.isEmpty()
                && err.strip().equals("--bogus is not an option of `status`, so nothing ran. It takes no options."));
        main(repo, "catalog", "scan", "--wirte");
        check("options: a misspelt --write saves nothing and names --write", code == 3 && out.isEmpty() && err.strip().endsWith("Its options: --write.")
                && !Files.exists(repo.resolve("docs/agent/catalog-edges.json")));
        main(repo, "task", "finish");
        check("options: task finish without an option still closes the task", code == 0 && Files.readString(current).contains("\"task\": \"\""));
        Files.delete(current);
    }

    private static void sentences() {
        check("options: `selftest --bogus` is refused before a test runs, naming --quick and --kit-texts",
                refusal("selftest", "--bogus").equals("--bogus is not an option of `selftest`, so nothing ran. Its options: --quick, --kit-texts."));
        check("options: selftest --quick and --kit-texts pass", refusal("selftest", "--kit-texts", "--quick").isEmpty());
        check("options: --base=main is refused with the value as a word of its own",
                refusal("check", "--base=main").equals("--base=main is not read. Write the value as a word of its own: --base main"));
        check("options: --quick=1 is refused: a flag takes no value",
                refusal("selftest", "--quick=1").equals("--quick=1 is not read: --quick takes no value. Write --quick alone."));
        check("options: --bogus=1 names the option it is not", refusal("status", "--bogus=1").startsWith("--bogus is not an option of `status`"));
        check("options: a word after a flag is refused, as the story of retro --comment would be lost",
                refusal("retro", "--comment", "PROJ-9").equals("--comment takes no value, so `PROJ-9` after it is not read. Put `PROJ-9` before --comment, or leave it out."));
        check("options: retro STORY --comment passes", refusal("retro", "PROJ-9", "--comment").isEmpty());
        check("options: the other name of retro reads its options", refusal("mistakes", "--comment").isEmpty()
                && refusal("mistakes", "--x").startsWith("--x is not an option of `retro`"));
        check("options: the hidden --selftest-runner of the self tests cannot be given on the command line",
                refusal("check", "--selftest-runner").startsWith("--selftest-runner is not an option of `check`"));
        check("options: a value that starts with one dash is a value", refusal("check", "--since", "-1", "--max", "3").isEmpty());
        check("options: an option may take a value that looks like a sub-command", refusal("check-pr", "--title", "fix(PROJ-9): start", "--story", "PROJ-9").isEmpty());
        dashes();
    }

    // An option written with one dash, or with a dash a page or a chat put in place of the two, is refused; a value or a number that starts with one is not.
    private static void dashes() {
        check("options: -x after a flag of another form is refused for its dash, not as a value of the flag",
                refusal("retro", "PROJ-9", "--comment", "-x").equals("`-x` is not an option of `retro`, so nothing ran. Options are written with two plain dashes. Its options: --comment."));
        check("options: an en dash before a name check does not read lists check's options", refusal("check", "\u2013bogus").startsWith(
                "`\u2013bogus` is not an option of `check`, so nothing ran: its dash is not a plain one (a page or a chat may have changed it)."
                + " Options are written with two plain dashes. Its options: --base, "));
        check("options: a figure dash, a horizontal bar and a hyphen before an en dash are refused as well", refusal("status", "\u2012x").startsWith("`\u2012x` is not an option")
                && refusal("status", "\u2015x").startsWith("`\u2015x` is not an option") && refusal("selftest", "-\u2013quick").endsWith("two plain dashes: --quick."));
        check("options: -name=value names the option with two plain dashes", refusal("check", "-base=main").equals("`-base=main` is not read, so nothing ran. Options are written with two plain dashes: --base."));
        check("options: a bare dash, a number and a dash before no letter are not refused", refusal("status", "-").isEmpty() && refusal("status", "-1").isEmpty()
                && refusal("status", "-0.5").isEmpty() && refusal("status", "\u2014").isEmpty() && refusal("status", "\u2013 note").isEmpty() && refusal("status", "-.x").isEmpty());
        check("options: the value of an option may start with a dash of any kind", refusal("check", "--max", "-0.5", "--since", "-x").isEmpty()
                && refusal("jira", "comment", "PROJ-9", "--text", "-fix").isEmpty() && refusal("jira", "comment", "PROJ-9", "--text", "\u2014 note").isEmpty()
                && refusal("jira", "link", "PROJ-9", "https://x", "--title", "\u2014 note").isEmpty() && refusal("check-pr", "--title", "-x", "--story", "PROJ-9").isEmpty());
        check("options: a form the table does not name takes a word with one dash as before", refusal("setup", "-h").isEmpty() && refusal("task", "-h").isEmpty()
                && refusal("hook", "pre-tool-use", "-x").isEmpty() && refusal("git-hook", "pre-commit", "\u2014x").isEmpty());
    }

    // check-pr --pr-report and --landed keep their own sentences, and a form the table does not name keeps its usage line.
    private static void ownAnswers(Path repo) {
        main(repo, "check", "--pr-report", "--base", "main");
        check("options: check --pr-report --base keeps the report's own sentence", code == 3 && err.contains("--base does not go with --pr-report"));
        main(repo, "check", "--landed", "--runs", "2");
        check("options: check --landed --runs keeps the landed check's own sentence", code == 3 && err.contains("--runs does not go with --landed"));
        main(repo, "check", "--pr-report", "yes");
        check("options: a word after check's --pr-report keeps the report's own sentence", code == 3 && err.lines().count() == 1
                && err.strip().equals("--pr-report takes no value, not 'yes'"));
        main(repo, "check", "--strict-review", "x");
        check("options: a word after check's --strict-review keeps check's own sentence", code == 3 && err.lines().count() == 1
                && err.strip().equals("--strict-review takes no value and may be given once."));
        main(repo, "qa", "--bogus");
        check("options: a form the table does not name keeps its own usage line", code == 3 && err.lines().count() == 1 && err.startsWith("usage: ")
                && err.contains("qa record [<STORY>] --file <report>"));
        main(repo, "review", "check", "PROJ-9/T1", "--bogus");
        check("options: review with a word it does not know keeps its usage line", code == 3 && err.startsWith("usage: ") && err.contains("review record"));
    }

    // The hosts and git write these calls: an option the tool does not know changes nothing there, as before.
    private static void hooksAsBefore(Path repo) {
        check("options: hook and git-hook are not in the table", Options.form(new String[] {"hook", "pre-tool-use"}) == null
                && Options.form(new String[] {"git-hook", "pre-commit"}) == null && Options.form(new String[] {"hook"}) == null);
        String read = "{\"tool_name\":\"Read\",\"tool_input\":{\"file_path\":\"README.md\"},\"cwd\":\"" + repo.toString().replace("\\", "\\\\") + "\"}";
        String edit = "{\"tool_name\":\"Edit\",\"tool_input\":{\"file_path\":\"src/A.java\"},\"cwd\":\"" + repo.toString().replace("\\", "\\\\") + "\"}";
        withInput(repo, read, "hook", "pre-tool-use", "--for", "claude");
        String allowed = code + out + err;
        withInput(repo, read, "hook", "pre-tool-use", "--for", "claude", "--bogus");
        check("options: the guard lets a read through the same with an odd option", allowed.equals(code + out + err) && !out.contains("\"deny\""));
        withInput(repo, edit, "hook", "pre-tool-use", "--for", "claude");
        String denied = code + out + err;
        withInput(repo, edit, "hook", "pre-tool-use", "--for", "claude", "--bogus");
        check("options: the guard refuses an edit with no task the same with an odd option", denied.equals(code + out + err) && out.contains("\"deny\""));
        withInput(repo, read, "hook", "pre-tool-use", "--for", "claude", "-x", "\u2014y");
        check("options: the guard lets a read through the same with a word of one dash or a pasted dash", allowed.equals(code + out + err));
        withInput(repo, edit, "hook", "pre-tool-use", "--for", "claude", "-x", "\u2013y");
        check("options: the guard refuses an edit with no task the same with a word of one dash or a pasted dash", denied.equals(code + out + err));
        main(repo, "hook", "session-start", "--for", "claude");
        String start = code + out + err;
        main(repo, "hook", "session-start", "--odd", "--for", "claude");
        check("options: hook session-start answers the same with an odd option", start.equals(code + out + err));
        main(repo, "git-hook", "pre-commit");
        String commit = code + out + err;
        main(repo, "git-hook", "pre-commit", "--odd");
        check("options: git-hook pre-commit answers the same with an odd word", commit.equals(code + out + err) && code == 0);
        main(repo, "git-hook", "pre-commit", "-h", "\u2014x");
        check("options: git-hook pre-commit answers the same with a word of one dash or a pasted dash", commit.equals(code + out + err) && code == 0);
        main(repo, "hook", "session-start", "-h", "\u2013for", "claude");
        String dashed = code + out + err;
        main(repo, "hook", "session-start", "--for", "copilot");
        check("options: hook session-start reads a word of one dash or a pasted dash as before, as no option", dashed.equals(code + out + err));
    }

    // Each option the usage text names is read by its form, and each option of the table is in the usage text under its form.
    private static void usageAgrees(Path repo) {
        main(repo, "no-such-command");
        Map<String, Set<String>> named = named(err);
        List<String> unread = new ArrayList<>(), unnamed = new ArrayList<>();
        int count = 0;
        for (var e : named.entrySet()) {
            for (String option : e.getValue()) {
                count++;
                if (!Options.of(e.getKey()).containsKey(option)) unread.add(e.getKey() + " " + option);
            }
        }
        for (String form : Options.forms()) {
            for (String option : Options.of(form).keySet()) {
                if (!named.getOrDefault(form, Set.of()).contains(option)) unnamed.add(form + " " + option);
            }
        }
        check("options: every option of the usage text is read by its command" + (unread.isEmpty() ? "" : " (not read: " + unread + ")"),
                code == 3 && count > 40 && unread.isEmpty());
        check("options: every option the tool reads is in the usage text" + (unnamed.isEmpty() ? "" : " (not named: " + unnamed + ")"), unnamed.isEmpty());
    }

    // The options of each form, as the usage names them: a piece between "|" belongs to the form its words start with, else to the one before.
    private static Map<String, Set<String>> named(String usage) {
        Map<String, Set<String>> named = new LinkedHashMap<>();
        String form = null;
        for (String line : usage.lines().toList()) {
            for (String piece : line.split("\\|")) {
                String[] words = piece.strip().split("\\s+");
                String found = words[0].isEmpty() ? null : Options.form(words);
                if (found != null) form = found;
                Matcher m = OPTION.matcher(piece);
                while (m.find()) {
                    if (form != null) named.computeIfAbsent(form, k -> new LinkedHashSet<>()).add(m.group());
                }
            }
        }
        return named;
    }

    // The calls the kit's own scripts, workflows, hooks and agent texts make.
    private static void callers() {
        List<String[]> calls = List.of(
                new String[] {"selftest", "--kit-texts"}, new String[] {"selftest", "--kit-texts", "--quick"},
                new String[] {"check", "--pr-report", "--reports", "/reports", "--out", "/out/report.md", "--pull", "/host/pull.json", "--reviews", "/host/reviews.json",
                        "--events", "/host/events.json", "--commits", "/host/commits.json"},
                new String[] {"check", "--landed", "--records", "records/", "--since", "abc123", "--max", "5", "--out", "landed.md"},
                new String[] {"check", "--mandate", "fix-search", "--base", "main", "--no-run", "--require-approval", "--require-evidence"},
                new String[] {"check", "--base", "HEAD", "--acceptance", "../review-tests", "--review-plan", "plan.json", "--strict-review", "--parallel", "--runs", "2", "--timeout", "60"},
                new String[] {"check", "--base", "HEAD", "--standalone"}, new String[] {"check", "--stop-hook"}, new String[] {"check", "--since", "30d", "--max", "5", "--no-lines"},
                new String[] {"check-pr", "--title", "feat(PAY-1): x", "--story", "PAY-1"},
                new String[] {"docs", "publish", "PAY-1", "lld", "--file", ".sdlc/PAY-1/drafts/lld.md"},
                new String[] {"tasks", "create", "PAY-1", "--create-anyway"}, new String[] {"stories", "create", "PAY-10", "--create-anyway"},
                new String[] {"review", "record", "PAY-1/T1", "--file", ".sdlc/PAY-1/inbox/review.md"}, new String[] {"qa", "record", "PAY-1", "--file", "qa.md"},
                new String[] {"jira", "get", "PAY-1", "--comments", "20"}, new String[] {"jira", "search", "project = PAY", "--max", "5"},
                new String[] {"jira", "comment", "PAY-1", "--file", "c.md"}, new String[] {"jira", "comment", "PAY-1", "--text", "done"},
                new String[] {"jira", "link", "PAY-1", "https://x", "--title", "PR"}, new String[] {"ci", "wait", "--pr", "7"}, new String[] {"retro", "PAY-1", "--comment"},
                new String[] {"catalog", "scan", "--write"}, new String[] {"catalog", "cochange", "PAY-10", "PAY-42", "--min", "2"},
                new String[] {"catalog", "import-traces", "--file", "deps.json"}, new String[] {"mindmap", "--file", "td.md", "--out", "picture.png"},
                new String[] {"upgrade", "--from", "../kit", "--version", "r4", "--check"}, new String[] {"tests", "lock", "PAY-1", "--paths", "a/**,b/**"},
                new String[] {"holdout", "status", "PAY-1", "--build", "3"}, new String[] {"eval", "score", "--runs", "r1,r2"},
                new String[] {"confluence", "get", "123", "--storage"}, new String[] {"hook", "stop", "--for", "codex"}, new String[] {"git-hook", "commit-msg", ".git/COMMIT_EDITMSG"});
        List<String> refused = new ArrayList<>();
        for (String[] call : calls) {
            if (!refusal(call).isEmpty()) refused.add(String.join(" ", call));
        }
        check("options: every call of the kit's own scripts, workflows and agent texts passes" + (refused.isEmpty() ? "" : " (refused: " + refused + ")"), refused.isEmpty());
    }

    private static String refusal(String... words) {
        try {
            Options.check(words);
            return "";
        } catch (UsageException e) {
            return e.getMessage();
        }
    }

    private static void main(Path repo, String... args) {
        withInput(repo, "", args);
    }

    private static void withInput(Path repo, String stdin, String... args) {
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

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }
}
