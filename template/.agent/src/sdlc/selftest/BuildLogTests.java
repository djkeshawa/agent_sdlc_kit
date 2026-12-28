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
import java.util.Map;

import sdlc.core.AgentRun;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.guard.Decision;
import sdlc.util.Proc;
import sdlc.workflow.Gates;
import sdlc.workflow.Verify;

// What an agent reads of a build. The logs below are cut from real runs of each tool.
final class BuildLogTests {
    private BuildLogTests() {}

    private static final String LOG = ".sdlc/logs/verify.log";

    private static final String NODE_PASS = "ℹ tests 300\nℹ suites 0\nℹ pass 300\nℹ fail 0\nℹ cancelled 0\nℹ skipped 2\nℹ todo 0\n";
    private static final String NODE_FAIL = """
            ▶ labels
              ✖ prints the price (2.371538ms)
              ✖ throws (0.184591ms)
            ✖ labels (3.873828ms)
            ℹ tests 302
            ℹ pass 300
            ℹ fail 2

            ✖ failing tests:

            test at b.test.js:4:3
            ✖ prints the price (2.371538ms)
              AssertionError [ERR_ASSERTION]: Expected values to be strictly equal:

              'EUR 3' !== 'EUR 4'

                  at TestContext.<anonymous> (/p/b.test.js:4:41)
                  at Test.runInAsyncScope (node:async_hooks:226:14)
                  at Test.run (node:internal/test_runner/test:1397:25)
                  at Test.start (node:internal/test_runner/test:1257:17) {
                code: 'ERR_ASSERTION',
                actual: 'EUR 3',
                expected: 'EUR 4'
              }
            """;
    private static final String VITEST_FAIL = """
             ❯ b.test.js (2 tests | 1 failed) 15ms

            ⎯⎯⎯⎯⎯⎯⎯ Failed Tests 1 ⎯⎯⎯⎯⎯⎯⎯

             FAIL  b.test.js > labels > prints the price
            AssertionError: expected { price: 3 } to deeply equal { price: 4 }

            \u001B[32m- Expected\u001B[39m
            \u001B[31m+ Received\u001B[39m

              {
            -   "price": 4,
            +   "price": 3,
              }

             ❯ b.test.js:2:91

            ⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯⎯[1/1]⎯

             Test Files  1 failed | 1 passed (2)
                  Tests  1 failed | 40 passed (41)
            """;
    private static final String MAVEN_FAIL = """
            [INFO] Running demo.PriceTest
            [ERROR] Tests run: 2, Failures: 1, Errors: 1, Skipped: 0, Time elapsed: 0.104 s <<< FAILURE! -- in demo.PriceTest
            [ERROR] demo.PriceTest.cents -- Time elapsed: 0.046 s <<< FAILURE!
            org.opentest4j.AssertionFailedError: expected: <EUR 3.50> but was: <EUR 3>
            \tat org.junit.jupiter.api.AssertionFailureBuilder.build(AssertionFailureBuilder.java:151)
            \tat org.junit.jupiter.api.AssertionFailureBuilder.buildAndThrow(AssertionFailureBuilder.java:132)
            \tat org.junit.jupiter.api.Assertions.assertEquals(Assertions.java:1145)
            \tat demo.PriceTest.cents(PriceTest.java:5)
            \tat java.base/java.lang.reflect.Method.invoke(Method.java:580)

            [ERROR] demo.PriceTest.missing -- Time elapsed: 0.006 s <<< ERROR!
            java.lang.NullPointerException: Cannot invoke "String.length()" because "s" is null
            \tat demo.PriceTest.missing(PriceTest.java:6)

            [INFO] Results:
            [ERROR] Failures:\s
            [ERROR]   PriceTest.cents:5 expected: <EUR 3.50> but was: <EUR 3>
            [ERROR] Errors:\s
            [ERROR]   PriceTest.missing:6 NullPointer Cannot invoke "String.length()" because "s" is null
            [ERROR] Tests run: 3, Failures: 1, Errors: 1, Skipped: 0
            [INFO] BUILD FAILURE
            [ERROR] Failed to execute goal org.apache.maven.plugins:maven-surefire-plugin:3.5.2:test (default-test) on project demo: There are test failures.
            [ERROR]\s
            [ERROR] -> [Help 1]
            [ERROR] To see the full stack trace of the errors, re-run Maven with the -e switch.
            """;
    private static final String GRADLE_FAIL = """
            > Task :test FAILED

            PriceTest > cents() FAILED
                org.opentest4j.AssertionFailedError at PriceTest.java:5

            3 tests completed, 1 failed

            FAILURE: Build failed with an exception.

            * What went wrong:
            Execution failed for task ':test'.
            > There were failing tests. See the report at: file:///p/build/reports/tests/test/index.html

            * Try:
            > Run with --scan to get full insights.

            BUILD FAILED in 12s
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
        long lines() {
            return screen.lines().count();
        }

        boolean has(String... parts) {
            for (String part : parts) if (!screen.contains(part)) return false;
            return true;
        }
    }

    private static void all(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "develop");
        write(repo, ".gitignore", ".sdlc/\n");
        write(repo, "src/label.js", "exports.label = () => 1;\n");
        TestRepo.commit(repo, "Start");
        Ctx.init(repo);

        Ran pass = verify(repo, numbered("✔ label ", 300) + NODE_PASS, 0);
        check("agent, pass: at most five lines, with the result, the counts of the tool and where the rest is: " + pass.screen(),
                pass.code() == 0 && pass.lines() <= 5 && pass.has("VERIFY PASSED", LOG, "tests 300, pass 300, fail 0, skipped 2") && !pass.has("label 17"));
        check("agent, pass: the file holds all the build printed", log(repo).contains("✔ label 17\n") && log(repo).contains("ℹ tests 300"));
        Ran colours = verify(repo, "\n \u001B[2mTest Files \u001B[22m 1 passed\n \u001B[2m     Tests \u001B[22m \u001B[1m\u001B[32m40 passed\u001B[39m\u001B[22m\u001B[90m (40)\u001B[39m\n", 0);
        check("agent, pass: the colours of a tool are not part of its count: " + colours.screen(), colours.has("Tests  40 passed (40)") && !colours.has("\u001B") && !log(repo).contains("label 17"));

        Ran maven = verify(repo, numbered("[INFO] Downloading ", 100_000) + MAVEN_FAIL, 3);
        check("agent, failure: the exit status is the build's", maven.code() == 3 && maven.has("VERIFY FAILED (exit 3)", LOG));
        check("agent, Maven: each failed test with its message and its own line, without the frames of the framework: " + maven.screen(), maven.has(
                "expected: <EUR 3.50> but was: <EUR 3>", "at demo.PriceTest.cents(PriceTest.java:5)", "because \"s\" is null", "PriceTest.missing:6",
                "Tests run: 3, Failures: 1, Errors: 1") && !maven.has("AssertionFailureBuilder") && !maven.has("-> [Help"));
        check("agent, a log of 100,000 lines: little of it, and how much is left out: " + maven.lines(),
                maven.lines() < 60 && maven.has("of 100025 lines are not shown") && !maven.has("Downloading 500\n") && log(repo).lines().count() > 100_000);

        Ran node = verify(repo, numbered("✔ label ", 200) + NODE_FAIL, 1);
        check("agent, node --test: the details of a failed test, not only its name: " + node.screen(),
                node.has("test at b.test.js:4:3", "'EUR 3' !== 'EUR 4'", "at TestContext.<anonymous> (/p/b.test.js:4:41)", "actual: 'EUR 3'", "throws", "fail 2")
                        && !node.has("node:internal") && !node.has("label 17") && node.lines() < 50);
        Ran vitest = verify(repo, numbered(" ✓ label ", 200) + VITEST_FAIL, 1);
        check("agent, Vitest: the failed test with both values, without colours: " + vitest.screen(),
                vitest.has("FAIL  b.test.js > labels > prints the price", "+   \"price\": 3,", "-   \"price\": 4,", "b.test.js:2:91", "1 failed | 40 passed")
                        && !vitest.has("\u001B") && vitest.lines() < 45);
        Ran gradle = verify(repo, numbered("> Task :part", 200) + GRADLE_FAIL, 1);
        check("agent, Gradle: the failed test, the count and what went wrong: " + gradle.screen(), gradle.has("PriceTest > cents() FAILED",
                "AssertionFailedError at PriceTest.java:5", "3 tests completed, 1 failed", "Execution failed for task ':test'.") && gradle.lines() < 40);

        Ran unknown = verify(repo, "starting\nthe check\nerror: the database refused the connection\n" + numbered("row ", 500), 1);
        check("agent, a tool not known: an error at the top of a long log is shown, with its line, and the end: " + unknown.screen(),
                unknown.has("3: error: the database refused the connection", "row 499", "of 503 lines are not shown") && !unknown.has("row 100\n") && unknown.lines() < 75);
        Ran early = verify(repo, "> app@1.0 build\n> tsc\n\nsh: 1: tsc: not found\n", 127);
        check("agent, a build that stops before its tests: a short log is shown whole: " + early.screen(), early.code() == 127 && early.has("> tsc", "sh: 1: tsc: not found") && !early.has("not shown"));
        Ran silent = verify(repo, "", 1);
        check("agent, a build that prints nothing: " + silent.screen(), silent.has("the command printed nothing", "VERIFY FAILED (exit 1)"));

        write(repo, ".sdlc/build.txt", NODE_PASS);
        Ctx.cfg = config("cat .sdlc/build.txt", "type .sdlc\\build.txt", "  mutation: 'echo mutant survived in label.js&& exit 2'\n");
        Ran mutant = ran();
        check("agent, mutation tests fail: their lines, after the count of the tests: " + mutant.screen(),
                mutant.code() == 1 && mutant.has("tests 300", "mutant survived in label.js", "mutants no test kills") && !mutant.has("ℹ suites"));
        if (!Proc.WINDOWS) {
            Ctx.cfg = config("echo early; for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do grep -q early " + LOG + " && exit 0; sleep 0.5; done; exit 1", "exit 0", "");
            check("agent: the file is written while the build runs, so a run that is broken off leaves it", ran().code() == 0);
            Ctx.cfg = config("echo first && echo second > /dev/stderr && echo last >&2", "exit 0", "");
            Ran both = ran();
            check("agent: a script that opens /dev/stderr does not empty the file, and both streams are in it in their order: " + log(repo),
                    both.code() == 0 && log(repo).equals("first\nsecond\nlast\n"));
        }
        check("agent: it reads the file and does not change it",
                Gates.guard(null).shell.check("cat " + LOG).kind() == Decision.Kind.ALLOW && Gates.guard(null).files.checkEdit(java.util.List.of(LOG)).denied()
                        && Gates.guard(null).shell.check("echo ok > " + LOG).kind() != Decision.Kind.ALLOW);

        Files.deleteIfExists(repo.resolve(LOG));
        write(repo, LOG + "/kept", "x\n");
        Ctx.cfg = config("exit 0", "exit 0", "");
        Ran blocked = ran();
        check("agent, where no file can be made: the build prints as before: " + blocked.screen(), blocked.code() == 0 && !blocked.has("all it prints"));
        Files.delete(repo.resolve(LOG + "/kept"));
        Files.delete(repo.resolve(LOG));

        AgentRun.useEnv(Map.of());
        Ran person = ran();
        check("a person: no file, and the screen as before: " + person.screen(), person.code() == 0 && !person.has("all it prints") && !Files.exists(repo.resolve(LOG)));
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

    private static String log(Path repo) throws IOException {
        if (!Files.isRegularFile(repo.resolve(LOG))) return "";
        return new String(Files.readAllBytes(repo.resolve(LOG)), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
