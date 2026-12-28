package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sdlc.core.AgentRun;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.guard.Decision;
import sdlc.util.Proc;
import sdlc.workflow.Gates;
import sdlc.workflow.Verify;

// What an agent reads of a build. A pass: the counts of the test tool. A failure: the log, or its end; nothing reads which test failed.
final class BuildLogTests {
    private BuildLogTests() {}

    private static final String NODE_PASS = "ℹ tests 300\nℹ suites 0\nℹ pass 300\nℹ fail 0\nℹ cancelled 0\nℹ skipped 2\nℹ todo 0\n";
    // Maven names a cause in one line that ends like its own boilerplate
    private static final String MAVEN = """
            [INFO] b .................................................. FAILURE [  0.008 s]
            [ERROR] Failed to execute goal on project b: Could not resolve dependencies for project x:b:jar:1: no such artifact -> [Help 1]
            [ERROR]\s
            [ERROR] To see the full stack trace of the errors, re-run Maven with the -e switch.
            [ERROR] [Help 1] http://cwiki.apache.org/confluence/display/MAVEN/DependencyResolutionException
            """;

    static void run() throws IOException {
        var env = Trusted.env;
        Map<String, String> person = AgentRun.useEnv(Map.of("CLAUDECODE", "1"));
        Trusted.env = name -> null;
        try {
            TestRepo.run(repos -> all(repos.temp("sdlc-buildlog")));
        } finally {
            Trusted.env = env;
            AgentRun.useEnv(person);
        }
    }

    private record Ran(int code, String screen) {
        List<String> lines() {
            return screen.lines().toList();
        }

        boolean has(String... parts) {
            for (String part : parts) if (!screen.contains(part)) return false;
            return true;
        }

        // What stands between the line that names the command and the line that names the file.
        List<String> shown() {
            List<String> lines = lines();
            for (int i = lines.size() - 1; i > 0; i--) if (lines.get(i).startsWith("[sdlc] all it printed: ")) return lines.subList(1, i);
            return List.of();
        }
    }

    private static void all(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "develop");
        write(repo, ".gitignore", ".sdlc/\n");
        write(repo, "src/label.js", "exports.label = () => 1;\n");
        TestRepo.commit(repo, "Start");
        Ctx.init(repo);

        passes(repo);
        failures(repo);
        files(repo);
        takenBack(repo);
    }

    private static void passes(Path repo) throws IOException {
        Ran pass = verify(repo, numbered("✔ label ", 300) + NODE_PASS, 0);
        check("agent, pass: three lines, with the result, the counts of the tool and where the rest is: " + pass.screen(),
                pass.code() == 0 && pass.lines().size() == 3 && pass.has("VERIFY PASSED", log(repo), "tests 300, pass 300, fail 0, skipped 2") && !pass.has("label 17"));
        check("agent, pass: the file holds all the build printed", read(repo).contains("✔ label 17\n") && read(repo).contains("ℹ tests 300"));
        Ran colours = verify(repo, "\n \u001B[2mTest Files \u001B[22m 1 passed\n \u001B[2m     Tests \u001B[22m \u001B[1m\u001B[32m40 passed\u001B[39m\u001B[22m\u001B[90m (40)\u001B[39m\n", 0);
        check("agent, pass: the colours of a tool are not part of its count: " + colours.screen(), colours.has("Tests  40 passed (40)") && !colours.has("\u001B"));
    }

    private static void failures(Path repo) throws IOException {
        Ran maven = verify(repo, MAVEN, 3);
        check("agent, failure: a short log as it is, the exit status of the build: " + maven.screen(), maven.code() == 3 && maven.shown().equals(MAVEN.lines().toList()));
        check("agent, failure: the file and then the failure are the last lines read: " + maven.screen(),
                maven.lines().subList(maven.lines().size() - 2, maven.lines().size()).equals(List.of("[sdlc] all it printed: " + log(repo),
                        "[sdlc] VERIFY FAILED (exit 3). Fix the failures above.")));
        Ran whole = verify(repo, numbered("row ", 200), 1);
        check("agent, failure: 200 lines are shown whole", whole.shown().size() == 200 && whole.shown().get(0).equals("row 0") && !whole.has("not shown"));

        // 1000 lines: 850 are left out of the end. Of those, 32 mention an error: the first and the last ten of them are shown.
        List<String> log = new ArrayList<>();
        for (int i = 1; i <= 1000; i++) log.add(i == 3 ? "cannot reach the database" : i >= 100 && i < 130 ? "[ERROR] e" + i : i == 850 ? "2 tests FAILED" : i == 900 ? "Error: late" : "row " + i);
        List<String> expected = new ArrayList<>(List.of("[sdlc] lines in the part left out that mention an error (the first and the last 10 of 32):", "3: cannot reach the database"));
        for (int i = 100; i < 109; i++) expected.add(i + ": [ERROR] e" + i);
        for (int i = 121; i < 130; i++) expected.add(i + ": [ERROR] e" + i);
        expected.add("850: 2 tests FAILED");
        expected.add("[sdlc] the last 150 lines:");
        expected.addAll(log.subList(850, 1000));
        expected.add("[sdlc] 830 of 1000 lines are not shown.");
        Ran longer = verify(repo, String.join("\n", log) + "\n", 1);
        check("agent, a long failure: the end, before it the lines left out that mention an error, and how much is not shown: " + longer.screen(), longer.shown().equals(expected));
        Ran quiet = verify(repo, numbered("row ", 201), 1);
        check("agent, a long failure with no error left out: the end only: " + quiet.screen().substring(0, 200),
                quiet.shown().size() == 152 && quiet.shown().get(0).equals("[sdlc] the last 150 lines:") && quiet.shown().get(151).equals("[sdlc] 51 of 201 lines are not shown."));

        Ran wide = verify(repo, "a".repeat(400) + "b".repeat(1_000_000) + " REAL CAUSE: no space left\n" + "c".repeat(500) + "\n", 1);
        check("agent, a very long line: its start and its end, with a sign that it is cut: " + wide.shown(), wide.shown().equals(List.of(
                "a".repeat(350) + " [sdlc: line cut] " + "b".repeat(124) + " REAL CAUSE: no space left", "c".repeat(500))));
        Ran returns = verify(repo, "compiling\rerror: module pay not found\r\ndone 100%\r\n\u001B[31mred\u001B[0m\n\nlast", 1);
        check("agent: a carriage return ends a line, with or without a line feed, and colours are gone: " + returns.shown(),
                !returns.screen().contains("\r") // lines() would split on one itself
                && returns.shown().equals(List.of("compiling", "error: module pay not found", "done 100%", "red", "", "last")));
        Ran silent = verify(repo, "", 127);
        check("agent, a build that prints nothing: " + silent.screen(), silent.code() == 127 && silent.has("the command printed nothing", "VERIFY FAILED (exit 127)"));

        write(repo, ".sdlc/build.txt", NODE_PASS);
        Ctx.cfg = config("cat .sdlc/build.txt", "type .sdlc\\build.txt", "  mutation: 'echo mutant survived in label.js&& exit 2'\n");
        Ran mutant = ran();
        check("agent, mutation tests fail: their lines, after the count of the tests: " + mutant.screen(),
                mutant.code() == 1 && mutant.has("tests 300", "mutant survived in label.js", "mutants no test kills", "all it printed: " + log(repo)) && !mutant.has("ℹ suites"));
    }

    private static void files(Path repo) throws IOException {
        String first = log(repo);
        verify(repo, "one\n", 0);
        String second = log(repo);
        check("agent: each run writes a file of its own: " + first + " " + second, !first.equals(second) && read(repo).equals("one\n")
                && second.matches("\\.sdlc/logs/verify-\\d{8}-\\d{6}-\\d{3}-\\d+\\.log") && Files.isRegularFile(repo.resolve(first)));
        for (int i = 0; i < 6; i++) verify(repo, "run " + i + "\n", 0);
        check("agent: the files of the newest five runs stay: " + logs(repo), logs(repo).size() == 5 && !logs(repo).contains(second) && logs(repo).get(4).equals(log(repo)));
        if (!Proc.WINDOWS) {
            Ctx.cfg = config("echo early; for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do grep -qs early .sdlc/logs/verify-*.log && exit 0; sleep 0.5; done; exit 1", "exit 0", "");
            for (String old : logs(repo)) Files.delete(repo.resolve(old));
            check("agent: the file is written while the build runs, so a run that is broken off leaves it", ran().code() == 0);
            Ctx.cfg = config("echo first && echo second > /dev/stderr && echo last >&2", "exit 0", "");
            Ran both = ran();
            check("agent: a script that opens /dev/stderr does not empty the file, and both streams are in it in their order: " + read(repo),
                    both.code() == 0 && read(repo).equals("first\nsecond\nlast\n"));
        }
        check("agent: it reads the file and does not change it",
                Gates.guard(null).shell.check("cat " + log(repo)).kind() == Decision.Kind.ALLOW && Gates.guard(null).files.checkEdit(List.of(log(repo))).denied()
                        && Gates.guard(null).shell.check("echo ok > " + log(repo)).kind() != Decision.Kind.ALLOW);

        for (String old : logs(repo)) Files.delete(repo.resolve(old));
        AgentRun.useEnv(Map.of("CLAUDECODE", "1", "CI", "true"));
        Ctx.cfg = config("exit 0", "exit 0", "");
        Ran ci = ran();
        check("agent in CI: no file, the screen as for a person: " + ci.screen(), ci.code() == 0 && !ci.has("all it prints") && logs(repo).isEmpty());
        AgentRun.useEnv(Map.of("CLAUDECODE", "1", "CI", "false"));
        check("agent, CI=false is no CI", ran().has("all it prints") && logs(repo).size() == 1);
        for (String old : logs(repo)) Files.delete(repo.resolve(old));
        AgentRun.useEnv(Map.of());
        Ran person = ran();
        check("a person: no file, and the screen as before: " + person.screen(), person.code() == 0 && !person.has("all it prints") && logs(repo).isEmpty());
        AgentRun.useEnv(Map.of("CLAUDECODE", "1"));

        Path folder = repo.resolve(".sdlc/logs");
        sdlc.util.Fs.removeTree(folder);
        write(repo, ".sdlc/logs", "not a folder\n");
        Ran blocked = ran();
        check("agent, where no file can be made: the build prints as before: " + blocked.screen(), blocked.code() == 0 && !blocked.has("all it prints"));
        Files.delete(folder);
    }

    private static void takenBack(Path repo) throws IOException {
        for (String settings : List.of("workflow:\n  enabled: false\n", "")) {
            String mode = settings.isEmpty() ? "with the workflow" : "no workflow";
            Config pass = Config.parse("stack: node\n" + settings + "build:\n  verify: exit 0\n  verifyWindows: exit 0\n");
            Config fail = Config.parse("stack: node\n" + settings + "build:\n  verify: exit 1\n  verifyWindows: exit 1\n");
            Ctx.cfg = pass;
            ran();
            write(repo, "src/label.js", "exports.label = () => 2;\n");
            Ctx.cfg = fail;
            ran();
            write(repo, "src/label.js", "exports.label = () => 1;\n");
            check(mode + ": a failure on other files leaves the pass of these", Verify.current());
            ran();
            check(mode + ": a failure on the same files takes their pass back", !Verify.current() && Verify.last().isEmpty());
            Ctx.cfg = pass;
            ran();
            check(mode + ": and the next pass gives it again", Verify.current());
        }
    }

    private static String numbered(String text, int count) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) out.append(text).append(i).append('\n');
        return out.toString();
    }

    private static Config config(String command, String windows, String more) {
        return Config.parse("stack: node\nworkflow:\n  enabled: false\nbuild:\n  verify: '" + command + "'\n  verifyWindows: '" + windows + "'\n" + more);
    }

    // A verify whose build prints the text and ends with the status.
    private static Ran verify(Path repo, String printed, int status) throws IOException {
        write(repo, ".sdlc/build.txt", printed);
        Ctx.cfg = config("cat .sdlc/build.txt; exit " + status, "type .sdlc\\build.txt & exit /b " + status, "");
        return ran();
    }

    private static Ran ran() {
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        PrintStream out = System.out, err = System.err, both = new PrintStream(said, true, StandardCharsets.UTF_8);
        System.setOut(both);
        System.setErr(both);
        int code;
        try {
            code = Verify.run();
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
        return new Ran(code, said.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"));
    }

    // The files of the runs, the oldest first.
    private static List<String> logs(Path repo) throws IOException {
        Path folder = repo.resolve(".sdlc/logs");
        if (!Files.isDirectory(folder)) return List.of();
        try (var all = Files.list(folder)) {
            return all.map(path -> String.valueOf(path.getFileName())).filter(name -> name.startsWith("verify-")).sorted().map(name -> ".sdlc/logs/" + name).toList();
        }
    }

    private static String log(Path repo) throws IOException {
        List<String> all = logs(repo);
        return all.isEmpty() ? ".sdlc/logs/none" : all.get(all.size() - 1);
    }

    private static String read(Path repo) throws IOException {
        Path file = repo.resolve(log(repo));
        if (!Files.isRegularFile(file)) return "";
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
