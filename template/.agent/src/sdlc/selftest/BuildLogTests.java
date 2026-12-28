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

        // 1000 lines: the first 20 and the last 150 are shown. Between them 31 mention an error: the first and the last ten are shown.
        List<String> log = new ArrayList<>();
        for (int i = 1; i <= 1000; i++) log.add(i == 3 ? "cannot reach the database" : i >= 100 && i < 130 ? "[ERROR] e" + i : i == 850 ? "2 tests FAILED" : i == 900 ? "Error: late" : "row " + i);
        List<String> expected = new ArrayList<>(List.of("[sdlc] the first 20 lines:"));
        for (int i = 1; i <= 20; i++) expected.add(i + ": " + log.get(i - 1));
        expected.add("[sdlc] lines in the part left out that mention an error (the first and the last 10 of 31):");
        for (int i = 100; i < 110; i++) expected.add(i + ": [ERROR] e" + i);
        for (int i = 121; i < 130; i++) expected.add(i + ": [ERROR] e" + i);
        expected.add("850: 2 tests FAILED");
        expected.add("[sdlc] older lines are not shown. The end of the log:");
        expected.addAll(log.subList(850, 1000));
        Ran longer = verify(repo, String.join("\n", log) + "\n", 1);
        check("agent, a long failure: the start, the lines left out that mention an error, and the end: " + longer.screen(), longer.shown().equals(expected));
        Ran quiet = verify(repo, numbered("row ", 201), 1);
        check("agent, a long failure with no error left out: the start and the end only: " + quiet.screen().substring(0, 200),
                quiet.shown().size() == 172 && quiet.shown().get(0).equals("[sdlc] the first 20 lines:") && quiet.shown().get(20).equals("20: row 19")
                        && quiet.shown().get(21).equals("[sdlc] older lines are not shown. The end of the log:") && quiet.shown().get(22).equals("row 51") && quiet.shown().get(171).equals("row 200"));

        Ran wide = verify(repo, "a".repeat(400) + "b".repeat(1_000_000) + " REAL CAUSE: no space left\n" + "c".repeat(500) + "\n", 1);
        check("agent, a very long line: its start and its end, with a sign that it is cut: " + wide.shown(), wide.shown().equals(List.of(
                "a".repeat(350) + " [sdlc: line cut] " + "b".repeat(124) + " REAL CAUSE: no space left", "c".repeat(500))));
        Ran returns = verify(repo, "compiling\rerror: module pay not found\r\ndone 100%\r\n\u001B[31mred\u001B[0m\n\nlast", 1);
        check("agent: a carriage return ends a line, with or without a line feed, and colours are gone: " + returns.shown(),
                !returns.screen().contains("\r") // lines() would split on one itself
                && returns.shown().equals(List.of("compiling", "error: module pay not found", "done 100%", "red", "", "last")));
        Ran silent = verify(repo, "", 127);
        check("agent, a build that prints nothing: " + silent.screen(), silent.code() == 127 && silent.has("the command printed nothing", "VERIFY FAILED (exit 127)"));

        // a command that fails is shown to an agent up to about 10,000 characters, and more is cut out of the middle
        String rest = " " + "x".repeat(400);
        List<String> big = new ArrayList<>();
        for (int i = 1; i <= 300; i++) big.add((i == 3 ? "error: first" : i == 200 ? "fatal: within the last 150" : "row " + i) + rest);
        Ran capped = verify(repo, String.join("\n", big) + "\n", 1);
        List<String> shown = capped.shown();
        int head = shown.indexOf("[sdlc] older lines are not shown. The end of the log:");
        int tail = shown.size() - head - 1;
        check("agent, a failure of long lines: the whole screen fits: " + capped.screen().length(), capped.screen().length() <= 9_500);
        check("agent, a failure of long lines: the start of the end gives way, never the last lines: " + tail,
                head >= 0 && tail >= 3 && tail < 150 && shown.subList(head + 1, shown.size()).equals(big.subList(300 - tail, 300)));
        check("agent, a failure of long lines: the lines that mention an error stay, also those the end gave up, each one shorter: " + shown.subList(0, Math.max(0, head)),
                head == 23 && shown.get(3).startsWith("3: error: first xx") && shown.get(22).startsWith("200: fatal: within the last 150 xx") && shown.get(3).contains(" [sdlc: line cut] ")
                        && shown.get(3).length() == 203 && shown.stream().filter(line -> line.contains("error: first")).count() == 1);
        List<String> widest = new ArrayList<>();
        for (int i = 1; i <= 300; i++) widest.add((i > 20 && i <= 60 ? "error " : "row ") + i + rest);
        Ran full = verify(repo, String.join("\n", widest) + "\n", 1);
        check("agent, long lines at the start, in the errors and at the end: it still fits, with the last line: " + full.screen().length(),
                full.screen().length() <= 9_500 && full.has("\n1: row 1 x", "60: error 60 x", "\n" + widest.get(299) + "\n"));
        Ran twenty = verify(repo, numbered("q".repeat(490), 20), 1);
        check("agent, 20 very long lines: each shown once, cut, and nothing said to be left out: " + twenty.shown().size(),
                twenty.shown().size() == 21 && !twenty.has("older lines") && twenty.screen().length() <= 9_500);
        Ran few = verify(repo, numbered("y".repeat(480), 100), 1);
        check("agent, few lines that are very long: cut as a long log is: " + few.screen().length(), few.screen().length() <= 9_500
                && few.shown().get(0).equals("[sdlc] the first 20 lines:") && few.has("y".repeat(480) + "99\n") && !few.has("y".repeat(480) + "0\n"));

        // the numbers are those `grep -n` and `sed -n` count in the file: a carriage return alone ends no line there
        Ran bars = verify(repo, numbered("row ", 20) + "5%\r50%\r100%\r\nerror: before\r\ndone\rerror: within a line\r\n" + numbered("row ", 300), 1);
        check("agent, a long failure of a build with progress bars: the numbers are those of the file: " + bars.shown().subList(20, 24),
                bars.shown().subList(22, 24).equals(List.of("22: error: before", "23: error: within a line")) && numbersHold(repo, bars, 22));
        write(repo, ".sdlc/build.txt", numbered("built ", 40) + "no line feed at the end");
        write(repo, ".sdlc/mutants.txt", " and more\nerror: mutant 1\n" + numbered("row ", 300));
        Ctx.cfg = config(printing(".sdlc/build.txt"), "type .sdlc\\build.txt",
                "  mutation: '" + (Proc.WINDOWS ? "type .sdlc\\mutants.txt & exit /b 2" : printing(".sdlc/mutants.txt") + "; exit 2") + "'\n");
        Ran later = ran();
        check("agent, a later command of the run: its numbers count from the start of the file: " + later.screen().substring(0, Math.min(600, later.screen().length())),
                later.has("\n42: error: mutant 1\n") && numbersHold(repo, later, 1));

        write(repo, ".sdlc/build.txt", NODE_PASS);
        Ctx.cfg = config(printing(".sdlc/build.txt"), "type .sdlc\\build.txt", "  mutation: 'echo mutant survived in label.js&& exit 2'\n");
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
        // another run that is still going: git waits for input that does not come
        Process other = new ProcessBuilder("git", "hash-object", "--stdin").directory(repo.toFile()).start();
        long alive = other.pid();
        String running = ".sdlc/logs/verify-20000101-000000-000-" + alive + ".log", ended = ".sdlc/logs/verify-20000101-000000-001-999999999.log";
        write(repo, running, "still running\n");
        write(repo, ended, "ended\n");
        try {
            for (int i = 0; i < 6; i++) verify(repo, "run " + i + "\n", 0);
            check("agent: the file of a run that is still going stays, that of an ended one goes: " + logs(repo),
                    logs(repo).size() == 6 && logs(repo).contains(running) && !logs(repo).contains(ended));
        } finally {
            other.getOutputStream().close(); // the end of its input ends it
            other.onExit().join();
        }
        Files.deleteIfExists(repo.resolve(running));

        Ran cut = verify(repo, "error: early\n" + ("z".repeat(999) + "\n").repeat(22_000), 1);
        check("agent, a log over 20 MB: the screen says that its numbers are from before the cut",
                cut.has("the first 20 lines (numbered as before the log was cut to its last 20 MB):\n1: error: early\n"));
        String block = ("z".repeat(999) + "\n").repeat(22_000);
        for (int status : new int[] {1, 0}) {
            Ran huge = verify(repo, block + "ℹ tests 7\nℹ pass 7\nTHE END\n", status);
            long size = Files.size(repo.resolve(log(repo)));
            String kept = read(repo);
            check("agent, a log over 20 MB, status " + status + ": it is read whole first: " + huge.screen().lines().findFirst().orElse(""),
                    status == 0 ? huge.has("tests 7, pass 7") : huge.has("THE END", "older lines are not shown"));
            check("agent, a log over 20 MB, status " + status + ": then its last 20 MB stay, and the first line says so: " + size,
                    size > 20 << 20 && size < (20 << 20) + 200 && kept.startsWith("[sdlc] only the last 20 MB of ") && kept.endsWith("\nTHE END\n"));
        }
        if (!Proc.WINDOWS) {
            // no sleep here: each turn starts git, which takes a moment
            Ctx.cfg = config("echo early; i=0; while [ $i -lt 2000 ]; do for f in .sdlc/logs/verify-*.log; do read -r line < \"$f\" && [ \"$line\" = early ] && exit 0; done; git version > /dev/null; i=$((i+1)); done; exit 1", "exit 0", "");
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

    // Each numbered line on the screen is in that line of the file, counted by line feeds as `sed -n` counts.
    private static boolean numbersHold(Path repo, Ran ran, int atLeast) throws IOException {
        String[] file = new String(Files.readAllBytes(repo.resolve(log(repo))), StandardCharsets.UTF_8).split("\n", -1);
        int seen = 0;
        for (String line : ran.lines()) {
            int colon = line.indexOf(": ");
            if (colon < 1 || !line.substring(0, colon).chars().allMatch(Character::isDigit)) continue;
            int number = Integer.parseInt(line.substring(0, colon));
            if (number > file.length || !file[number - 1].contains(line.substring(colon + 2))) return false;
            seen++;
        }
        return seen >= atLeast;
    }

    private static String numbered(String text, int count) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) out.append(text).append(i).append('\n');
        return out.toString();
    }

    private static Config config(String command, String windows, String more) {
        return Config.parse("stack: node\nworkflow:\n  enabled: false\nbuild:\n  verify: '" + command + "'\n  verifyWindows: '" + windows + "'\n" + more);
    }

    // The words of a shell that print a file as it is: a PATH may hold git and no cat.
    private static String printing(String file) {
        return "git cat-file blob $(git hash-object -w --no-filters " + file + ")";
    }

    // A verify whose build prints the text and ends with the status.
    private static Ran verify(Path repo, String printed, int status) throws IOException {
        write(repo, ".sdlc/build.txt", printed);
        Ctx.cfg = config(printing(".sdlc/build.txt") + "; exit " + status, "type .sdlc\\build.txt & exit /b " + status, "");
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
