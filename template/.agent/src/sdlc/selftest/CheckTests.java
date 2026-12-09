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
import java.util.Map;
import java.util.stream.Stream;

import sdlc.check.Check;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Proc;

final class CheckTests {
    private CheckTests() {}

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-checktest").toRealPath();
        try {
            Trusted.env = name -> null;
            output(repo);
            reports(repo);
            adapters(repo);
            reactor(repo);
            scenarios(repo);
            alone(repo.resolveSibling(repo.getFileName() + "-alone"));
            hunks();
            places();
            agentLogs();
            namesakes();
            jacocoReports(repo);
            lines();
            renames();
        } finally {
            Check.standInTime(false);
            Check.aloneRuns();
            Trusted.env = System::getenv;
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

    private static void output(Path repo) {
        Proc whole = Proc.run(repo, "git", "help", "-a");
        Proc ends = Proc.exec(repo, Map.of(), null, 60, 40, 40, null, null, "git", "help", "-a");
        check("output: a build's output is kept at both ends and the middle is left out, with a count", whole.ok() && whole.out().length() > 200
                && ends.ok() && ends.out().startsWith(whole.out().substring(0, 40)) && ends.out().endsWith(whole.out().substring(whole.out().length() - 40))
                && ends.out().contains((whole.out().getBytes(StandardCharsets.UTF_8).length - 80) + " bytes of output left out here"));
        java.util.List<String> heard = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        Proc listened = Proc.exec(repo, Map.of(), null, 60, 40, 40, (line, endsLine) -> heard.add(line), null, "git", "help", "-a");
        check("output: a listener gets every line, also those of the middle that is left out",
                listened.out().equals(ends.out()) && String.join("\n", heard).strip().equals(whole.out().strip()) && heard.size() > 10);
        java.util.List<String> pieces = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        java.util.List<Boolean> lineEnds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        Proc.exec(repo, Map.of(), null, 60, 40, 40, (line, end) -> {
            pieces.add(line);
            lineEnds.add(end);
        }, null, "git", "rev-parse", "--sq-quote", "a".repeat(17000), "COMPILATION ERROR");
        check("output: a listener is given the end of a very long line too, and is told which piece ends the line",
                pieces.stream().anyMatch(l -> l.contains("COMPILATION ERROR")) && lineEnds.size() >= 2 && !lineEnds.get(0) && lineEnds.get(lineEnds.size() - 1));
        Proc strict = Proc.exec(repo, Map.of(), null, 60, 40, 0, null, null, "git", "help", "-a");
        check("output: an answer that is read as a whole is an error when it is too large, not a shortened answer",
                strict.code() == Proc.TOO_MUCH_OUTPUT && strict.out().isEmpty() && strict.err().contains("larger than"));
        check("output: one that fits is unchanged", Proc.exec(repo, Map.of(), null, 60, 1 << 20, 0, null, null, "git", "help", "-a").out().equals(whole.out()));
    }

    private static void reports(Path repo) throws IOException {
        Path xml = repo.resolve("report.xml");
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8"?>
                <testsuite name="demo.RefundsTest" tests="4">
                  <testcase name="passes" classname="demo.RefundsTest" time="0.01"/>
                  <testcase name="fails()" classname="demo.RefundsTest"><failure message="expected: &lt;60&gt; but was: &lt;100&gt;" type="org.opentest4j.AssertionFailedError">trace</failure></testcase>
                  <testcase name="throws" classname="demo.RefundsTest"><error message="boom" type="java.lang.IllegalStateException">trace</error><system-out>noise</system-out></testcase>
                  <testcase name="off" classname="demo.RefundsTest"><skipped/></testcase>
                </testsuite>
                """.stripLeading());
        var cases = sdlc.check.JUnitXml.read(xml);
        check("check: a JUnit report gives each case's outcome", cases.size() == 4 && cases.get(0).status() == sdlc.check.JUnitXml.Status.PASSED
                && cases.get(1).status() == sdlc.check.JUnitXml.Status.FAILED && cases.get(1).type().endsWith("AssertionFailedError")
                && cases.get(2).status() == sdlc.check.JUnitXml.Status.ERRORED && cases.get(3).status() == sdlc.check.JUnitXml.Status.SKIPPED
                && cases.get(1).suite().equals("demo.RefundsTest"));
        Files.writeString(xml, "<?xml version=\"1.0\"?><!DOCTYPE t [<!ENTITY x \"y\">]><testsuite><testcase name=\"a\" classname=\"a\"/></testsuite>");
        boolean refused = false;
        try {
            sdlc.check.JUnitXml.read(xml);
        } catch (IOException e) {
            refused = true;
        }
        check("check: a report with a DOCTYPE is refused outright", refused);
        Files.writeString(xml, """
                <testsuite name="demo.AgainTest">
                  <testcase name="flaky" classname="demo.AgainTest"><flakyFailure message="first" type="java.lang.AssertionError"><stackTrace>x</stackTrace></flakyFailure></testcase>
                  <testcase name="flakyError" classname="demo.AgainTest"><flakyError message="first" type="java.lang.IllegalStateException"><stackTrace>x</stackTrace></flakyError></testcase>
                  <testcase name="spent" classname="demo.AgainTest"><failure message="still" type="java.lang.AssertionError">x</failure><rerunFailure message="still" type="java.lang.AssertionError"><stackTrace>x</stackTrace></rerunFailure><rerunFailure message="still" type="java.lang.AssertionError"><stackTrace>x</stackTrace></rerunFailure></testcase>
                  <testcase name="" classname="demo.AgainTest"><error message="set-up" type="java.lang.IllegalStateException">x</error><rerunError message="set-up" type="java.lang.IllegalStateException"><stackTrace>x</stackTrace></rerunError></testcase>
                  <testcase name="plain" classname="demo.AgainTest"/>
                </testsuite>
                """);
        var again = sdlc.check.JUnitXml.read(xml);
        check("check: a case the build ran again that passed then is passed, with its rerun kept", again.get(0).status() == sdlc.check.JUnitXml.Status.PASSED && again.get(0).retried()
                && again.get(1).status() == sdlc.check.JUnitXml.Status.PASSED && again.get(1).retried());
        check("check: a case that failed every time the build ran it is failed or errored, with its rerun kept, not passed",
                again.get(2).status() == sdlc.check.JUnitXml.Status.FAILED && again.get(2).retried() && again.get(2).message().equals("still")
                && again.get(3).status() == sdlc.check.JUnitXml.Status.ERRORED && again.get(3).retried() && again.get(3).type().endsWith("IllegalStateException"));
        check("check: a case the build did not run again is not marked so", again.get(4).status() == sdlc.check.JUnitXml.Status.PASSED && !again.get(4).retried());
        Files.delete(xml);
        check("check: a reported name is matched to the declared one", sdlc.check.TestNames.plain("ATest.java", "two(int)[1]").equals("two")
                && sdlc.check.TestNames.plain("a.test.ts", "x > nested > adds").equals("adds"));
    }

    private static void adapters(Path repo) throws IOException {
        Path xml = repo.resolve("vitest.xml");
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8" ?>
                <testsuites name="vitest tests" tests="1" failures="1" errors="0" time="0.004">
                    <testsuite name="src/app.test.ts" timestamp="2026-11-14T10:00:00.000Z" hostname="h" tests="1" failures="1" errors="0" skipped="0" time="0">
                        <testcase classname="src/app.test.ts" name="app" time="0">
                            <failure message="No test found in suite app" type="Error">
                Error: No test found in suite app
                            </failure>
                        </testcase>
                    </testsuite>
                </testsuites>
                """);
        Path none = repo.resolve("no-retries.json");
        check("check: vitest's entry for a file without tests stays a failed case", sdlc.check.Runners.vitestReport(xml, none, "src/app.test.ts").equals("ERRORED app"));
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8" ?>
                <testsuites name="vitest tests" tests="2" failures="1" errors="0" time="0.004">
                    <testsuite name="src/refund.test.ts" timestamp="2026-11-14T10:00:00.000Z" hostname="h" tests="2" failures="1" errors="0" skipped="0" time="0.002">
                        <testcase classname="src/refund.test.ts" name="refunds &gt; rejects" time="0.001">
                            <failure message="No test found in suite: business failure" type="Error">
                Error: No test found in suite: business failure
                 ❯ src/refund.test.ts:5:11
                            </failure>
                        </testcase>
                        <testcase classname="src/refund.test.ts" name="refunds &gt; accepts" time="0.001">
                        </testcase>
                    </testsuite>
                </testsuites>
                """);
        Path retries = repo.resolve("retries.json");
        Files.writeString(retries, "{\"tests\":[{\"file\":\"src/refund.test.ts\",\"name\":\"refunds > rejects\",\"state\":\"fail\",\"retryCount\":0,\"retry\":null},"
                + "{\"file\":\"src/refund.test.ts\",\"name\":\"refunds > accepts\",\"state\":\"pass\",\"retryCount\":0,\"retry\":null}]}");
        check("check: a test whose failure starts with vitest's words for an empty file is still a failure",
                sdlc.check.Runners.vitestReport(xml, retries, "src/refund.test.ts").equals("ERRORED refunds > rejects; PASSED refunds > accepts"));
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8" ?>
                <testsuites name="vitest tests" tests="4" failures="3" errors="0" time="0.01">
                    <testsuite name="src/ns.test.js" timestamp="2026-11-27T05:26:43.188Z" hostname="h" tests="4" failures="3" errors="0" skipped="1" time="0.01">
                        <testcase classname="src/ns.test.js" name="twice" time="0.003">
                            <failure message="(0 , twice) is not a function" type="TypeError">
                TypeError: (0 , twice) is not a function
                 ❯ src/ns.test.js:3:35
                            </failure>
                        </testcase>
                        <testcase classname="src/ns.test.js" name="deep bug" time="0.0004">
                            <failure message="Cannot read properties of undefined (reading &apos;z&apos;)" type="TypeError">
                TypeError: Cannot read properties of undefined (reading &apos;z&apos;)
                 ❯ Module.deep src/calc.js:10:14
                 ❯ src/ns.test.js:10:38
                            </failure>
                        </testcase>
                        <testcase classname="src/ns.test.js" name="assert" time="0.003">
                            <failure message="expected 1 to be 2 // Object.is equality" type="AssertionError">
                AssertionError: expected 1 to be 2 // Object.is equality

                - Expected
                + Received

                 ❯ src/ns.test.js:14:45
                            </failure>
                        </testcase>
                        <testcase classname="src/ns.test.js" name="later" time="0">
                            <skipped/>
                        </testcase>
                    </testsuite>
                </testsuites>
                """);
        check("check: where vitest says a failure was thrown is read from the first line of its stack, and kept for an error and for an assertion",
                sdlc.check.Runners.vitestThrown(xml, none, "src/ns.test.js").equals("twice: TypeError at src/ns.test.js:3:35; deep bug: TypeError at Module.deep src/calc.js:10:14; "
                        + "assert: AssertionError at src/ns.test.js:14:45; later:  at "));
        vitestUnloaded(repo, xml, none);
        vitestRetries(repo, xml, retries, none);
        vitestNames(xml, retries, none);
        vitestReporterRuns(repo);
        Files.delete(xml);
        Files.delete(retries);

        if (Proc.WINDOWS) return;
        Path m = repo.resolve("maven");
        Files.createDirectories(m.resolve("src/test/java/demo"));
        Files.writeString(m.resolve("pom.xml"), "<project/>");
        Files.writeString(m.resolve("src/test/java/demo/ATest.java"), "package demo;\nclass ATest {}\n");
        Files.createDirectories(m.resolve("target/surefire-reports"));
        Files.writeString(m.resolve("mvnw"), """
                #!/bin/sh
                # stands in for Maven: copies the report it is given into place, says what Maven would, exits as told
                if [ -f given-report.xml ]; then
                  while IFS= read -r line || [ -n "$line" ]; do printf '%s\\n' "$line"; done < given-report.xml > target/surefire-reports/TEST-given.xml
                fi
                echo "[ERROR] Failed to execute goal: something outside the tests went wrong"
                read -r code < given-exit
                exit "$code"
                """);
        Files.writeString(m.resolve("given-exit"), "0\n");
        check("check: a Maven build that passes with no report for the class: it ran and has no tests", sdlc.check.Runners.mavenRun(m, "src/test/java/demo/ATest.java").equals("ran, no tests"));
        Files.writeString(m.resolve("given-report.xml"), "<testsuite name=\"demo.OtherTest\"><testcase name=\"other\" classname=\"demo.OtherTest\"/></testsuite>");
        check("check: a report of another class says nothing of this one", sdlc.check.Runners.mavenRun(m, "src/test/java/demo/ATest.java").equals("ran, no tests"));
        Files.writeString(m.resolve("given-report.xml"), "<testsuite name=\"demo.ATest\"><testcase name=\"works\" classname=\"demo.ATest\"/></testsuite>");
        check("check: and one of the class gives its cases", sdlc.check.Runners.mavenRun(m, "src/test/java/demo/ATest.java").equals("PASSED works"));
        Files.delete(m.resolve("given-report.xml"));
        Files.writeString(m.resolve("given-exit"), "1\n");
        String failed = sdlc.check.Runners.mavenRun(m, "src/test/java/demo/ATest.java");
        check("check: a Maven build that fails with no report for the class did not run it, and is not taken for no tests",
                failed.startsWith("no result: did not run (Maven exit 1: Failed to execute goal: something outside the tests went wrong"));
        try (Stream<Path> s = Files.walk(m)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    // Vitest 3.2 reports a file that does not load as one failed case named after the file, as it would a failed test titled like the file.
    private static void vitestUnloaded(Path repo, Path xml, Path none) throws IOException {
        String one = """
                <?xml version="1.0" encoding="UTF-8" ?>
                <testsuites name="vitest tests" tests="1" failures="1" errors="0" time="0">
                    <testsuite name="src/half.test.js" timestamp="2026-11-27T05:26:43.186Z" hostname="h" tests="1" failures="%s" errors="0" skipped="0" time="0">
                        <testcase classname="src/half.test.js" name="%s" time="0">
                            %s
                        </testcase>
                    </testsuite>
                </testsuites>
                """;
        String failure = "<failure message=\"%s\" type=\"Error\">Error: %s</failure>";
        String gone = "Cannot find module &apos;./twice.js&apos; imported from &apos;/w/src/half.test.js&apos;";
        Path account = repo.resolve("account.json");
        Files.writeString(account, "{\"tests\":[]}");
        java.util.function.BiFunction<String, Path, String> said = (xmlText, acc) -> {
            try {
                Files.writeString(xml, xmlText);
                return sdlc.check.Runners.vitestUnloaded(xml, acc, "src/half.test.js");
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        check("vitest load: a file reported as one failed case named after it, that vitest's account of its tests does not list, did not load",
                said.apply(one.formatted("1", "src/half.test.js", failure.formatted(gone, gone)), account).equals("did not load: Cannot find module './twice.js' imported from "
                        + "'/w/src/half.test.js'"));
        Files.writeString(account, "{\"tests\":[{\"file\":\"src/half.test.js\",\"name\":\"src/half.test.js\",\"state\":\"fail\",\"retryCount\":0,\"retry\":0}]}");
        check("vitest load: a failed test titled like its file, that the account lists, is a test, not a file that did not load",
                said.apply(one.formatted("1", "src/half.test.js", failure.formatted("expected 4 to be 3", "expected 4 to be 3")), account).equals("loaded"));
        Files.writeString(account, "{\"tests\":[]}");
        check("vitest load: a passing case named after its file is not a file that did not load", said.apply(one.formatted("0", "src/half.test.js", ""), account).equals("loaded"));
        check("vitest load: vitest's words for a file that holds no test are not a file that did not load",
                said.apply(one.formatted("1", "src/half.test.js", failure.formatted("No test suite found in file /w/src/half.test.js", "No test suite found")), account).equals("loaded"));
        check("vitest load: without the account, a failed case named after its file is not said to be a file that did not load",
                said.apply(one.formatted("1", "src/half.test.js", failure.formatted(gone, gone)), none).equals("loaded"));
        check("vitest load: a failed case named otherwise is a test", said.apply(one.formatted("1", "zero", failure.formatted(gone, gone)), account).equals("loaded"));
        Files.delete(account);
    }

    private static void vitestRetries(Path repo, Path xml, Path retries, Path none) throws IOException {
        Files.writeString(xml, """
                <?xml version="1.0" encoding="UTF-8" ?>
                <testsuites name="vitest tests" tests="2" failures="0" errors="0" time="0.009944472">
                    <testsuite name="app.test.js" timestamp="2026-11-15T00:35:40.898Z" hostname="h" tests="2" failures="0" errors="0" skipped="0" time="0.009944472">
                        <testcase classname="app.test.js" name="guard" time="0.008255058">
                        </testcase>
                        <testcase classname="app.test.js" name="group &gt; plain" time="0.001">
                        </testcase>
                    </testsuite>
                </testsuites>
                """);
        java.util.function.Function<String, String> said = json -> {
            try {
                Files.writeString(retries, json);
                return sdlc.check.Runners.vitestReport(xml, retries, "app.test.js");
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        String guard = "{\"file\":\"app.test.js\",\"name\":\"guard\",\"state\":\"pass\",\"retryCount\":%s,\"retry\":%s}";
        String plain = "{\"file\":\"app.test.js\",\"name\":\"group > plain\",\"state\":\"pass\",\"retryCount\":0,\"retry\":null}";
        check("vitest retries: a test vitest ran again before it passed is marked so, beside one that passed at the first try",
                said.apply("{\"tests\":[" + guard.formatted("1", "1") + "," + plain + "]}").equals("PASSED guard (run again); PASSED group > plain"));
        check("vitest retries: a test that passed at the first try is not marked, also where it was given retries",
                said.apply("{\"tests\":[" + guard.formatted("0", "2") + "," + plain + "]}").equals("PASSED guard; PASSED group > plain"));
        check("vitest retries: a version of vitest that does not count retries says nothing of a pass where none was given (no retries, no count)",
                said.apply("{\"tests\":[" + guard.formatted("null", "null") + "," + plain + "]}").equals("PASSED guard; PASSED group > plain"));
        check("vitest retries: where a test was given retries and vitest does not count them, the run says so, once for the file",
                said.apply("{\"tests\":[" + guard.formatted("null", "1") + "," + plain + "]}")
                        .equals("PASSED guard; PASSED group > plain [retries not known: this version of vitest does not say whether a test passed only when it ran it again]"));
        check("vitest retries: where the check's reporter wrote nothing, no pass of the run is taken for one at the first try",
                sdlc.check.Runners.vitestReport(xml, none, "app.test.js").equals("PASSED guard; PASSED group > plain [retries not known: vitest did not write the check's account of its "
                        + "tests (its reporter did not load or did not finish)]"));
        check("vitest retries: an account that does not name a passed test of the report does not say it either",
                said.apply("{\"tests\":[" + plain + "]}").equals("PASSED guard; PASSED group > plain [retries not known: vitest's account of its tests does not name a test its JUnit "
                        + "report lists as passed (guard)]"));
        check("vitest retries: an account of another file says nothing of this one",
                said.apply("{\"tests\":[" + guard.formatted("1", "1").replace("app.test.js", "other.test.js") + "," + plain + "]}").contains("[retries not known: vitest's account of its tests does not name"));
        check("vitest retries: a test the JUnit report lists without a mark that vitest did not run (after a bail) is skipped",
                said.apply("{\"tests\":[" + guard.formatted("null", "null").replace("\"pass\"", "null") + "," + plain + "]}").equals("SKIPPED guard; PASSED group > plain"));
        check("vitest retries: one vitest says failed where the report says passed is not taken for a pass at the first try",
                said.apply("{\"tests\":[" + guard.formatted("0", "null").replace("\"pass\"", "\"fail\"") + "," + plain + "]}").contains("[retries not known: vitest's account of its tests "
                        + "and its JUnit report disagree about guard]"));
        for (String bad : new String[] {"{\"tests\":[" + guard.formatted("1.5", "1") + "]}", "{\"tests\":[" + guard.formatted("-1", "1") + "]}", "{\"tests\":{}}", "[]", "{\"tests\":[1]}",
                "{\"tests\":[{\"file\":\"app.test.js\",\"name\":7}]}", "{\"tests\":[], \"tests\":[]}", "{\"tests\":[]} trailing", "not json"}) {
            check("vitest retries: an account that is not of the reporter's shape is not used: " + bad,
                    said.apply(bad).startsWith("PASSED guard; PASSED group > plain [retries not known: vitest's account of its tests cannot be read ("));
        }
        if (!Proc.WINDOWS) {
            Path elsewhere = repo.resolve("elsewhere.json");
            Files.writeString(elsewhere, "{\"tests\":[" + guard.formatted("0", "0") + "," + plain + "]}");
            Files.delete(retries);
            Files.createSymbolicLink(retries, elsewhere);
            check("vitest retries: an account that is a link is not followed", sdlc.check.Runners.vitestReport(xml, retries, "app.test.js").contains("[retries not known: vitest did not write"));
            Files.delete(retries);
            Files.delete(elsewhere);
        }
        Files.writeString(xml, """
                <testsuites><testsuite name="app.test.js">
                    <testcase classname="app.test.js" name="guard"><failure message="expected 0 to be 1" type="AssertionError">x</failure></testcase>
                    <testcase classname="app.test.js" name="off"><skipped/></testcase>
                </testsuite></testsuites>
                """);
        check("vitest retries: a test that failed every time vitest ran it fails, and a run with no pass needs no account",
                said.apply("{\"tests\":[" + guard.formatted("1", "1").replace("\"pass\"", "\"fail\"") + "]}").equals("FAILED guard (run again); SKIPPED off")
                && sdlc.check.Runners.vitestReport(xml, none, "app.test.js").equals("FAILED guard; SKIPPED off"));
        String reporter = sdlc.check.Runners.vitestReporter();
        check("vitest retries: the check's reporter is a fixed text that writes vitest's own retry count where the check says, and names the tests as the JUnit reporter does",
                reporter.contains("process.env.SDLC_VITEST_RETRIES") && reporter.contains("r.retryCount") && reporter.contains("base + ' > ' + t.name")
                && reporter.contains("onFinished") && reporter.contains("onTestRunEnd") && !reporter.contains("${"));
    }

    private static void vitestNames(Path xml, Path retries, Path none) throws IOException {
        java.util.function.BiFunction<String, String, String> said = (report, json) -> {
            try {
                Files.writeString(xml, "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n<testsuites><testsuite name=\"app.test.js\">\n" + report + "</testsuite></testsuites>\n");
                Files.writeString(retries, json);
                return sdlc.check.Runners.vitestReport(xml, retries, "app.test.js");
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        String row = "{\"file\":\"app.test.js\",\"name\":\"%s\",\"state\":\"pass\",\"retryCount\":%s,\"retry\":null}";
        String multiline = "<testcase classname=\"app.test.js\" name=\"handles a\nb\" time=\"0\">\n</testcase>\n<testcase classname=\"app.test.js\" name=\"feature\" time=\"0\">\n</testcase>\n";
        check("vitest names: a title with a line break (test.each with \\n) is matched to its case, and the file says which passes were at the first try",
                said.apply(multiline, "{\"tests\":[" + row.formatted("handles a\\nb", "0") + "," + row.formatted("feature", "0") + "]}").equals("PASSED handles a b; PASSED feature"));
        check("vitest names: and a test of such a name that vitest ran again is marked so",
                said.apply(multiline, "{\"tests\":[" + row.formatted("handles a\\nb", "1") + "," + row.formatted("feature", "0") + "]}").equals("PASSED handles a b (run again); PASSED feature"));
        String[][] shapes = {
                {"nl a\nb", "nl a b"},
                {"tab a\tb", "tab a b"},
                {"cr a\rb", "cr a b"},
                {"crlf a\r\nb", "crlf a b"},
                {"spaces a   b", "spaces a   b"},
                {"  lead and trail  ", "  lead and trail  "},
                {"lt <x>", "lt <x>"},
                {"amp a & b", "amp a & b"},
                {"dq \"q\"", "dq \"q\""},
                {"sq 'q'", "sq 'q'"},
                {"bs a\\b", "bs a\\b"},
                {"ansi \u001B[31mred\u001B[0m", "ansi [31mred[0m"},
                {"nul a\u0000b", "nul ab"},
                {"ctl a\u0001\u007F\u0085\u009Fb", "ctl a\u0085b"},
                {"emoji \uD83D\uDE00", "emoji \uD83D\uDE00"},
                {"lone high \uD800 x", "lone high  x"},
                {"lone low a\uDC00b", "lone low b"},
                {"a > b inside", "a > b inside"},
                {"repl \uFFFD x", "repl  x"},
                {"nonchar \uFFFE x", "nonchar  x"},
                {"fdd0 \uFDD0 x", "fdd0  x"},
                {"vt \u000B ff \u000C", "vt  ff "},
                {"ls \u2028 ps \u2029", "ls \u2028 ps \u2029"},
                {"amp entity &amp; &#10;", "amp entity &amp; &#10;"},
                {"plane1 nonchar \uD83F\uDFFE x", "plane1 nonchar  x"},
                {"outer\nnested\t<&> >   inner  \"x\" > leaf 'y'\r\n", "outer nested <&> >   inner  \"x\" > leaf 'y' "},
                {"dup x\ny", "dup x y"},
                {"dup x y", "dup x y"},
                {"each 'n\\tm' > t", "each 'n\\tm' > t"},
                {"each 'o<p' > t", "each 'o<p' > t"},
                {"obj { a: 'b\\nc' } arr 1,x\ty j %j", "obj { a: 'b\\nc' } arr 1,x y j %j"},
                {"dollar 'v\\nw'", "dollar 'v\\nw'"},
                {"ctl-low \u0001\uDC00 x", "ctl-low \uFFFD x"},
                {"pair-low \uD83D\uDE00\uDC00 x", "pair-low \uFFFD x"},
                {"low-low \uDC00\uDC00 x", "low-low\uFFFD x"},
                {"start", "start"},
                {"p16 \uDBFF\uDFFEy", "p16 "},
                {"p16nl \uDBFF\uDFFF\nz", "p16nl \uDBFF\uDFFF z"},
                {"p16 end \uDBFF\uDFFF", "p16 end \uDBFF\uDFFF"},
                {"p16 pair \uDBFF\uDFFE\uD83D\uDE00", "p16 pair "},
                {"p16 high \uDBFF\uDFFE\uD800 q", "p16 high q"},
                {"p16 nl-low \uDBFF\uDFFE\n\uDC00 r", "p16 nl-low r"},
                {"p15 \uDBBF\uDFFE s", "p15  s"},
                {"nel \u0085 x", "nel \u0085 x"},
                {"del \u007F", "del "},
                {"high-high \uD800\uD800\uDC00 t", "high-high \uD800\uDC00 t"},
                {"\uDC00 at start", " at start"},
                {"x\uDBFF\uDFFF\uDFFF", "x\uFFFD"},
                {"e\u0301 combining", "e\u0301 combining"},
                {"\u00A0 nbsp", "\u00A0 nbsp"},
                {"\t\n\r", "   "}
        };
        java.util.List<String> wrong = new java.util.ArrayList<>();
        for (String[] shape : shapes) if (!shape[1].equals(sdlc.check.Runners.vitestReportedName(shape[0]))) wrong.add(shape[0] + " -> " + sdlc.check.Runners.vitestReportedName(shape[0]));
        check("vitest names: each title shape is compared under the change vitest's JUnit reporter and the XML parser make to it " + wrong, wrong.isEmpty());
        check("vitest names: a name whose report would not be XML has no name in it",
                sdlc.check.Runners.vitestReportedName("amp-low &\uDC00x") == null && sdlc.check.Runners.vitestReportedName("lt-low <\uDC00") == null);
        check("vitest names: and an account that names one is not used",
                said.apply(multiline, "{\"tests\":[" + row.formatted("amp-low &\\udc00x", "0") + "," + row.formatted("feature", "0") + "]}")
                        .endsWith("[retries not known: vitest's account of its tests names a test that its JUnit report cannot write as XML]"));
        String dup = "<testcase classname=\"app.test.js\" name=\"dup x\ny\"></testcase>\n<testcase classname=\"app.test.js\" name=\"dup x y\"></testcase>\n";
        check("vitest names: two titles the report writes alike are both of the name, and a retry of either marks both",
                said.apply(dup, "{\"tests\":[" + row.formatted("dup x\\ny", "0") + "," + row.formatted("dup x y", "0") + "]}").equals("PASSED dup x y; PASSED dup x y")
                && said.apply(dup, "{\"tests\":[" + row.formatted("dup x\\ny", "1") + "," + row.formatted("dup x y", "0") + "]}").equals("PASSED dup x y (run again); PASSED dup x y (run again)"));
        String one = "<testcase classname=\"app.test.js\" name=\"dup x y\"></testcase>\n";
        check("vitest names: an account with more tests of a name than the report has cases of it does not say which it is",
                said.apply(one, "{\"tests\":[" + row.formatted("dup x\\ny", "0") + "," + row.formatted("dup x y", "0") + "]}")
                        .equals("PASSED dup x y [retries not known: vitest's account of its tests names more tests dup x y than its JUnit report lists]"));
        String longName = "L".repeat(100_000);
        String longCase = "<testcase classname=\"app.test.js\" name=\"" + longName + "\"></testcase>\n";
        check("vitest names: a title of 100000 characters is matched",
                said.apply(longCase, "{\"tests\":[" + row.formatted(longName, "1") + "]}").equals("PASSED " + longName + " (run again)"));
        String tooLong = "L".repeat(1_000_001);
        check("vitest names: a longer one than the check compares makes the account unusable, with why",
                said.apply(longCase, "{\"tests\":[" + row.formatted(tooLong, "0") + "]}").endsWith("[retries not known: vitest's account of its tests names a test longer than 1000000 characters]"));
        java.util.Random random = new java.util.Random(61);
        char[] alphabet = {'a', ' ', '&', '<', '>', '"', '\'', ';', '\n', '\r', '\t', '\u0000', '\u0001', '\u001b', '\u007f', '\u0085', '\u009f', '\ufdd0', '\ufffd', '\ufffe', '\uffff',
                '\ud800', '\udbff', '\udbbf', '\udc00', '\udfff', '\udffe', '\u2028', 'x'};
        boolean steady = true;
        for (int i = 0; i < 3000 && steady; i++) {
            StringBuilder b = new StringBuilder();
            for (int k = random.nextInt(24); k > 0; k--) b.append(alphabet[random.nextInt(alphabet.length)]);
            try {
                String got = sdlc.check.Runners.vitestReportedName(b.toString());
                if (got != null) for (int k = 0; k < got.length(); k++) {
                    char c = got.charAt(k);
                    boolean pair = Character.isHighSurrogate(c) && k + 1 < got.length() && Character.isLowSurrogate(got.charAt(k + 1));
                    if (pair) k++;
                    else if (Character.isSurrogate(c) || (c < 0x20) || c == 0xFFFE || c == 0xFFFF) steady = false;
                }
            } catch (RuntimeException e) {
                steady = false;
            }
        }
        check("vitest names: any code units give a name without a lone surrogate or a character XML forbids, or none, and never an error", steady);
        Files.writeString(xml, "<testsuites><testsuite name=\"dir\\app.test.js\"><testcase classname=\"dir\\app.test.js\" name=\"t\"/></testsuite></testsuites>");
        String other = sdlc.check.Runners.vitestReport(xml, none, "dir/app.test.js");
        check("vitest names: a report of dir\\app.test.js is of dir/app.test.js on Windows only", Proc.WINDOWS ? other.startsWith("PASSED t") : other.startsWith("no result"));
    }

    private static void vitestReporterRuns(Path repo) throws IOException {
        if (Proc.run(repo, "node", "--version").code() == 127) {
            System.out.println("(the check's reporter for vitest was not run: node is not on the PATH)");
            return;
        }
        Path dir = Files.createTempDirectory("sdlc-reporter");
        try {
            Files.writeString(dir.resolve("retries.mjs"), sdlc.check.Runners.vitestReporter());
            Files.writeString(dir.resolve("drive.mjs"), """
                    // the reporter as vitest calls it: onInit, then onFinished (vitest 3) or onTestRunEnd (later versions; vitest 3.2 calls both)
                    import Reporter from './retries.mjs';
                    import { join } from 'node:path';
                    const root = process.cwd();
                    const test = (name, mode, retry, result) => ({ type: 'test', name, mode, retry, result });
                    const suite = (name, tasks) => ({ type: 'suite', name, mode: 'run', result: { state: 'pass' }, tasks });
                    const file = { type: 'suite', name: 'app.test.js', filepath: join(root, 'app.test.js'), mode: 'run', result: { state: 'fail' }, tasks: [
                      test('guard', 'run', 2, { state: 'pass', retryCount: 1 }),
                      suite('group', [suite('inner\\nline', [test('plain\\ttab', 'run', undefined, { state: 'pass', retryCount: 0 })])]),
                      test('off', 'skip', undefined, undefined),
                      test('later', 'todo', undefined, undefined),
                      test('broken', 'run', 1, { state: 'fail', retryCount: 1 }),
                      test('<&>"\\' \\x1b[1m x\\0y \\uD800 a\\uDC00b \\u{1F600} \\u{10FFFE}z \\r\\n', 'run', undefined, { state: 'pass', retryCount: 0 }),
                      test('handles a\\nb', 'run', undefined, { state: 'pass', retryCount: 0 }),
                      test('bailed', 'run', undefined, undefined),
                    ] };
                    const other = { type: 'suite', name: 'dir/b.test.js', filepath: join(root, 'dir', 'b.test.js'), tasks: [test('b', 'run', 3, { state: 'pass', retryCount: 2 })] };
                    const r = new Reporter();
                    r.onInit({ config: { root } });
                    if (process.argv[2] === 'finished') r.onFinished([file, other]); else r.onTestRunEnd([{ task: file }, { task: other }]);
                    """);
            Path xml = dir.resolve("report.xml");
            Files.writeString(xml, "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n<testsuites name=\"vitest tests\" tests=\"8\" failures=\"1\" errors=\"0\" time=\"0.008\">\n"
                    + "<testsuite name=\"app.test.js\" tests=\"8\" failures=\"1\" errors=\"0\" skipped=\"2\" time=\"0.008\">\n"
                    + "<testcase classname=\"app.test.js\" name=\"guard\" time=\"0.006\">\n</testcase>\n"
                    + "<testcase classname=\"app.test.js\" name=\"group &gt; inner\nline &gt; plain\ttab\" time=\"0.0001\">\n</testcase>\n"
                    + "<testcase classname=\"app.test.js\" name=\"off\" time=\"0\">\n<skipped/>\n</testcase>\n"
                    + "<testcase classname=\"app.test.js\" name=\"later\" time=\"0\">\n<skipped/>\n</testcase>\n"
                    + "<testcase classname=\"app.test.js\" name=\"broken\" time=\"0.0009\">\n<failure message=\"expected 1 to be 2 // Object.is equality\" type=\"AssertionError\">\nAssertionError\n</failure>\n</testcase>\n"
                    + "<testcase classname=\"app.test.js\" name=\"&lt;&amp;&gt;&quot;&apos; [1m xy  b \uD83D\uDE00  \r\n\" time=\"0.0001\">\n</testcase>\n"
                    + "<testcase classname=\"app.test.js\" name=\"handles a\nb\" time=\"0.0001\">\n</testcase>\n"
                    + "<testcase classname=\"app.test.js\" name=\"bailed\" time=\"0\">\n</testcase>\n"
                    + "</testsuite>\n<testsuite name=\"dir/b.test.js\" tests=\"1\"><testcase classname=\"dir/b.test.js\" name=\"b\"/></testsuite>\n</testsuites>\n");
            String want = "PASSED guard (run again); PASSED group > inner line > plain tab; SKIPPED off; SKIPPED later; FAILED broken (run again); PASSED <&>\"' [1m xy  b \uD83D\uDE00   ; "
                    + "PASSED handles a b; SKIPPED bailed";
            String[] written = new String[2];
            for (int i = 0; i < 2; i++) {
                Path json = dir.resolve("retries-" + i + ".json");
                Proc p = Proc.runWithEnv(dir, Map.of("SDLC_VITEST_RETRIES", json.toString()), null, 60, "node", "drive.mjs", i == 0 ? "finished" : "run-end");
                String got = sdlc.check.Runners.vitestReport(xml, json, "app.test.js");
                boolean ok = p.ok() && got.equals(want) && sdlc.check.Runners.vitestReport(xml, json, "dir/b.test.js").equals("PASSED b (run again)");
                check("vitest reporter, run under node (" + (i == 0 ? "onFinished" : "onTestRunEnd") + "): every test is named as the JUnit report gives it, with vitest's own retries", ok);
                if (!ok) System.out.println("    node exit " + p.code() + " " + (p.out() + p.err()).strip() + "\n    got: " + got);
                written[i] = Files.isRegularFile(json) ? Files.readString(json) : "";
            }
            check("vitest reporter: both of its entry points write the same account", !written[0].isEmpty() && written[0].equals(written[1]));
        } finally {
            try (Stream<Path> s = Files.walk(dir)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }

    private static void reactor(Path repo) throws IOException {
        Path r = repo.resolve("reactor");
        Files.createDirectories(r.resolve("backend/api"));
        Files.createDirectories(r.resolve("tools/cli"));
        Files.writeString(r.resolve("backend/pom.xml"), "<project><modules><module>api</module></modules></project>");
        Files.writeString(r.resolve("backend/api/pom.xml"), "<project/>");
        Files.writeString(r.resolve("tools/cli/pom.xml"), "<project/>");
        check("check: Maven starts at the topmost pom that lists the module, not at the repository root",
                sdlc.check.Runners.reactorRootOf(r, "backend/api").equals("backend") && sdlc.check.Runners.reactorRootOf(r, "tools/cli").equals("tools/cli"));
        Files.writeString(r.resolve("pom.xml"), "<project><modules>\n  <module>backend</module>\n</modules></project>");
        check("check: and follows a chain of modules up to the root", sdlc.check.Runners.reactorRootOf(r, "backend/api").isEmpty() && sdlc.check.Runners.reactorRootOf(r, "tools/cli").equals("tools/cli"));
        try (Stream<Path> s = Files.walk(r)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    private static void scenarios(Path repo) throws IOException {
        write(repo, "prod.txt", "v1\n");
        write(repo, "tests/old.t", "kept: pass\n");
        write(repo, "checks/judged.t", JUDGED);
        write(repo, "checks/legacy.t", LEGACY);
        write(repo, "checks/era.t", ERA);
        write(repo, "checks/hook.t", HOOK);
        write(repo, "checks/grow.t", GROW);
        write(repo, "checks/shy.t", SHY);
        write(repo, "checks/named.t", NAMED);
        write(repo, "checks/off.t", OFF);
        write(repo, "checks/failing.t", FAILING);
        write(repo, "checks/ignored.t", IGNORED);
        write(repo, "checks/plain.t", PLAIN);
        write(repo, "checks/flip.t", FLIP);
        write(repo, "checks/titles.t", TITLES);
        write(repo, "checks/once.t", ONCE);
        write(repo, "checks/nested.t", NESTED);
        write(repo, "checks/broken.t", BROKEN);
        write(repo, "checks/asleep.t", ASLEEP);
        write(repo, "checks/swap.t", SWAP);
        write(repo, "checks/side/both.t", SIDE);
        write(repo, "checks/pair.t", PAIR);
        write(repo, "checks/hooked.t", HOOKED);
        write(repo, "checks/init.t", INIT);
        write(repo, "checks/rows.t", ROWS);
        write(repo, "checks/varies.t", VARIES);
        write(repo, "checks/retry.t", RETRY);
        write(repo, "checks/spent.t", SPENT);
        write(repo, "checks/kept.t", KEPT);
        write(repo, "checks/fresh.t", FRESH);
        write(repo, "checks/inv.t", INV);
        write(repo, "checks/wob.t", WOB);
        write(repo, "checks/code.t", CODE);
        write(repo, "checks/guarded.t", GUARDED);
        write(repo, "checks/r4.t", R4);
        write(repo, "checks/cut.t", CUT);
        write(repo, "checks/cut2.t", CUT.replace("cut-later", "cut-once"));
        write(repo, "checks/pa.t", PA);
        write(repo, "checks/pb.t", PB);
        write(repo, "tests/jvm/a/CalcTest.java", CALC);
        write(repo, "tests/a/move.test.t", MOVE);
        write(repo, "tests/a/twin.test.t", MOVE);
        write(repo, "tests/a/fix.test.t", FIX);
        write(repo, "tests/a/odd.test.t", ODD);
        write(repo, ".gitignore", "ignored/\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);

        String nothing = report(Map.of("selftest-runner", "true"));
        check("check: nothing changed says so and passes", nothing.contains("nothing has changed against main") && code == 0);

        write(repo, "prod.txt", "v2\n");
        check("check: an edit of the same size as the committed file is part of the change", report(Map.of("no-run", "true")).contains("1 file changed against main"));
        write(repo, "prod.txt", "v1\n");

        for (String flag : new String[] {"assume-unchanged", "skip-worktree"}) {
            git(repo, "update-index", "--" + flag, "prod.txt");
            write(repo, "prod.txt", "v1\nhidden\n");
            check("check: an edit of a file marked " + flag + " is part of the change", report(Map.of("no-run", "true")).contains("1 file changed against main"));
            git(repo, "update-index", "--no-" + flag, "prod.txt");
            write(repo, "prod.txt", "v1\n");
        }

        git(repo, "update-index", "--skip-worktree", "tests/old.t");
        Files.delete(repo.resolve("tests/old.t"));
        check("check: a deleted file marked skip-worktree is part of the change", report(Map.of("no-run", "true")).contains("1 file changed against main"));
        write(repo, "tests/old.t", "kept: pass\n");
        git(repo, "update-index", "--no-skip-worktree", "tests/old.t");

        write(repo, "prod.txt", "v1\nfixed\n");
        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\nproves nothing: pass\n");
        write(repo, "tests/new.t", "new feature: error-unless fixed\nbroken: fail\nlater: skip\nrandom: flaky fixed\n");
        write(repo, "ignored/x.t", "never: fail\n");
        String objectsBefore = Proc.run(repo, "git", "count-objects").out();
        String index = Proc.run(repo, "git", "ls-files", "--stage").out();
        String status = Proc.run(repo, "git", "status", "--porcelain").out();
        String r = report(Map.of("selftest-runner", "true", "runs", "3"));
        check("check: the change is the working tree against the base, untracked files in, ignored files out", r.contains("3 files changed against main"));
        check("check: a test that fails before and passes after is reported as sensitive, after repeat runs",
                r.contains("1 fails before the change and passes after it, in 3 of 3 runs") && r.contains("        sensitive"));
        check("check: a new test that passes on both sides is called out, said of its edited file with the names the reports give",
                r.contains("at least 1 new test passes before and after, so it does not test the change\n      tests/old.t  [self test]\n        the file reports 2 tests it did not have, "
                        + "and 1 of its tests does not pass on both sides: at least 1 new test passes before and after. Under names the file did not have, 1 passes before and after "
                        + "(proves nothing); the names do not say which test is new"));
        check("check: a test already in the file that passes on both sides is not counted", r.contains("1 test that was already in the edited files passes before and after (not counted)"));
        check("check: a test that fails after the change is reported", r.contains("1 fails after the change") && r.contains("        broken: fails"));
        check("check: a test that throws before the change and passes after it is counted in a group of its own, right after the sensitive tests, with the exception it threw",
                r.contains("        sensitive\n  1 fails before the change by an exception, not by a check, and passes after it, in 3 of 3 runs\n      tests/new.t  [self test]\n"
                        + "        new feature: threw IllegalStateException before the change\n") && !r.contains("could not be judged"));
        check("check: and the report says such an exception may have another cause, and does not say the code did not exist before the change",
                r.contains("\n  An exception before the change may come from another cause, such as a broken set-up: look at the exception each such test threw.\n")
                && !r.contains("A test of code that did not exist"));
        check("check: a test whose result changes from run to run is unstable, not sensitive", r.contains("1 gave different results from run to run") && r.contains("        random"));
        check("check: a skipped test is listed", r.contains("1 is skipped") && r.contains("        later"));
        check("check: problems make the exit code 1", code == 1);
        check("check: the working tree and the index are untouched",
                Proc.run(repo, "git", "ls-files", "--stage").out().equals(index) && Proc.run(repo, "git", "status", "--porcelain").out().equals(status));
        check("check: nothing is written into the repository", !Files.exists(repo.resolve(".sdlc")) && !Files.exists(repo.resolve(".agent")));
        check("check: not even git objects: the uncommitted files are stored outside the repository",
                Proc.run(repo, "git", "count-objects").out().equals(objectsBefore));

        java.io.InputStream in = System.in;
        java.io.PrintStream err = System.err;
        java.io.ByteArrayOutputStream reasons = new java.io.ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(reasons, true, StandardCharsets.UTF_8));
            System.setIn(new java.io.ByteArrayInputStream("{\"hook_event_name\": \"Stop\", \"stop_hook_active\": false}".getBytes(StandardCharsets.UTF_8)));
            int first = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
            String said = reasons.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
            check("check: the stop hook blocks on a new test that proves nothing and on a failing one", first == 2
                    && said.contains("new tests pass with and without your change, so they do not test it: tests/old.t (the file reports 2 tests it did not have")
                    && said.contains("(proves nothing)") && said.contains("fails: tests/new.t"));
            check("check: the stop hook does not block on what could not be judged", !said.contains("new feature"));
            System.setIn(new java.io.ByteArrayInputStream("{\"stop_hook_active\": true}".getBytes(StandardCharsets.UTF_8)));
            check("check: the stop hook does not block a second time in a row", Check.run(Map.of("selftest-runner", "true", "stop-hook", "true")) == 0);
        } finally {
            System.setIn(in);
            System.setErr(err);
        }

        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\n");
        Files.delete(repo.resolve("tests/new.t"));
        String good = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a change whose new test is sensitive passes", code == 0 && good.contains("in 2 of 2 runs") && good.contains("not evidence that the change is correct"));
        System.setIn(new java.io.ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));
        try {
            check("check: the stop hook is silent when there is nothing to fix", Check.run(Map.of("selftest-runner", "true", "stop-hook", "true")) == 0);
        } finally {
            System.setIn(in);
        }

        write(repo, "src/test/python/test_x.py", "def test_x(): pass\n");
        String py = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test file with no runner is listed under Not checked", py.contains("the test file src/test/python/test_x.py: no runner for it"));
        Files.delete(repo.resolve("src/test/python/test_x.py"));
        List<String> jvmForms = List.of("src/test/kotlin/demo/TestCalc.kt", "src/test/kotlin/demo/CalcTest.kt", "src/test/kotlin/demo/CalcTests.kt",
                "src/test/kotlin/demo/CalcTestCase.kt", "src/test/groovy/demo/TestCalc.groovy", "src/test/groovy/demo/CalcTestCase.groovy");
        for (String f : jvmForms) write(repo, f, "package demo\nclass X\n");
        String kt = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a Kotlin or Groovy test file of each name form of a JVM test file has no runner (" + jvmForms.stream().filter(f -> !kt.contains("the test file " + f
                + ": no runner for it")).toList() + " not said)", jvmForms.stream().allMatch(f -> kt.contains("the test file " + f + ": no runner for it")));
        for (String f : jvmForms) Files.delete(repo.resolve(f));

        write(repo, "prod.txt", "v1\nfixed\nfeature\n");
        write(repo, "tests/feature.t", "uses the new code: compile-needs feature\n");
        write(repo, "tests/feature2.t", "also uses it: compile-needs feature\n");
        String mixed = report(Map.of("selftest-runner", "true", "runs", "3"));
        check("check: a test that cannot compile before the change does not hide the tests that can",
                mixed.contains("1 fails before the change and passes after it, in 3 of 3 runs") && mixed.contains("        sensitive")
                && mixed.contains("2 could not be judged") && mixed.contains("uses the new code: before the change the file does not compile"));
        Files.delete(repo.resolve("tests/feature.t"));
        Files.delete(repo.resolve("tests/feature2.t"));
        write(repo, "prod.txt", "v1\nfixed\n");

        write(repo, "prod.txt", "v1\nfixed\nfeature\n");
        write(repo, "tests/feature.t", "uses the new code: compile-needs feature\n");
        write(repo, "tests/feature2.t", "also uses it: compile-needs feature\n");
        write(repo, "tests/lean.t", "leans: leans-on tests/helper.t\n");
        write(repo, "tests/helper.t", "helps: pass\n");
        String lean = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a test that fails before the change only for want of another changed test file is not called sensitive",
                lean.contains("leans: after the change it passes only together with the other changed test files") && !lean.contains("        leans\n")
                && lean.contains("1 fails before the change and passes after it, in 2 of 2 runs") && lean.contains("        sensitive"));
        for (String f : new String[] {"feature.t", "feature2.t", "lean.t", "helper.t"}) Files.delete(repo.resolve("tests/" + f));
        write(repo, "prod.txt", "v1\nfixed\n");

        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\nnested > kept: pass\n");
        String again = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a new test under a name the file already had is not passed off as an old one",
                again.contains("at least 1 new test passes before and after, so it does not test the change\n      tests/old.t  [self test]\n        the file reports 2 tests it did not have, "
                        + "and 1 of its tests does not pass on both sides: at least 1 new test passes before and after. Under names the file did not have, 1 passes before and after (nested > kept)")
                && again.contains("1 test that was already in the edited files passes before and after (not counted)") && code == 1);
        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\n");

        write(repo, "shared.lock", "v2\n");
        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\nidle: pass\n");
        String sharedSetup = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: when both sides ran with a setup the change touches, a test that passes on both is not judged",
                sharedSetup.contains("idle: passes before and after, but the change touches shared.lock") && !sharedSetup.contains("so it does not test the change")
                && sharedSetup.contains("1 fails before the change and passes after it"));
        Files.delete(repo.resolve("shared.lock"));
        write(repo, "elsewhere/shared.lock", "v2\n");
        String unrelated = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: such a file elsewhere in the repository does not excuse a test that proves nothing",
                unrelated.contains("at least 1 new test passes before and after, so it does not test the change\n      tests/old.t  [self test]\n") && unrelated.contains("(idle)") && code == 1);
        Files.delete(repo.resolve("elsewhere/shared.lock"));
        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\n");

        write(repo, "tests/twins.t", "same: needs fixed\nsame: pass\n");
        String twins = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: two tests that report one name are not judged", twins.contains("same: more than one test reports this name") && !twins.contains("        same\n"));
        Files.delete(repo.resolve("tests/twins.t"));

        thrown(repo);
        judgedByTheRun(repo);

        Trusted.env = name -> name.equals("GITHUB_BASE_REF") ? "not-fetched" : null;
        check("check: in a pull request build a base branch that was not fetched is an error, not 'nothing changed'", Asserts.throwsUsage(() -> Check.run(Map.of("selftest-runner", "true"))));
        Trusted.env = name -> null;

        String noRun = report(Map.of("no-run", "true"));
        check("check: --no-run reads the diff only", noRun.contains("not run (--no-run)"));
        check("check: --runs must be a number above zero", Asserts.throwsUsage(() -> Check.run(Map.of("runs", "0"))));
        check("check: --base must be a commit", Asserts.throwsUsage(() -> Check.run(Map.of("base", "--upload-pack=x"))));

        git(repo, "switch", "-q", "-c", "work");
        commit(repo, "the fix");
        write(repo, "prod.txt", "v1\nfixed\nmore\n");
        String branch;
        commit(repo, "more");
        write(repo, "prod.txt", "v1\nfixed\nmore\nnamed\n");
        write(repo, "tests/crash.t", "noName: throws-unless named java.lang.NullPointerException\n");
        commit(repo, "a fix whose test throws before it");
        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\nidle: pass\n");
        commit(repo, "a test that proves nothing");
        write(repo, "checks/judged.t", JUDGED.replace("turned off: pass", "turned off: skip"));
        write(repo, "checks/named.t", NAMED.replace("goes: pass\n", ""));
        commit(repo, "a test switched off and one removed");
        write(repo, "checks/quiet.t", "asleep: skip\n");
        commit(repo, "a skipped test");
        write(repo, "checks/quiet.t", "asleep: skip\n  still later\n");
        commit(repo, "an edit of a skipped test");
        String later = MENDED.replace("holds: pass", "holds: fails-with later");
        write(repo, "checks/broken.t", later);
        commit(repo, "a test that a later word breaks");
        write(repo, "prod.txt", "v1\nfixed\nmore\nlater\n");
        String keptUp = later.replace("holds: fails-with later", "kept up: pass");
        write(repo, "checks/broken.t", keptUp);
        commit(repo, "a test broken and taken out of the way");
        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\nidle: pass\nidle too: pass\nidle three: pass\n");
        commit(repo, "two new tests that prove nothing");
        write(repo, "checks/judged.t", JUDGED.replace("turned off: pass", "turned off: skip").replace("stays: pass", "stays: skip").replace("goes: pass", "goes: skip"));
        write(repo, "checks/named.t", "adds %i: pass\nrejectsNull(String)[%i]: pass\nrefund: pass\n");
        commit(repo, "two tests switched off and two removed");
        String latest = keptUp.replace("fragile: pass", "fragile: fails-with latest").replace("steady: pass", "steady: fails-with latest").replace("wobbly: pass", "wobbly: fails-with latest");
        write(repo, "checks/broken.t", latest);
        commit(repo, "tests that a latest word breaks");
        write(repo, "prod.txt", "v1\nfixed\nmore\nlater\nlatest\n");
        write(repo, "checks/broken.t", latest.replace("fragile: fails-with latest", "fragile anew: pass").replace("steady: fails-with latest", "steady anew: pass")
                .replace("wobbly: fails-with latest", "wobbly anew: needs latest"));
        commit(repo, "three tests broken, one rewritten and two taken out of the way");
        Files.delete(repo.resolve("tests/jvm/a/CalcTest.java"));
        write(repo, "tests/jvm/b/CalcTest.java", CALC.replace("package a;", "package b;").replace("import real.Calc;", "import real.Calc;\nimport real.Extra;"));
        commit(repo, "a test class moved, its imports changed");
        String history = report(Map.of("selftest-runner", "true", "runs", "1", "since", "1d"));
        check("check: --since says of a commit that moves a test file that it moved, and the text check's note of its imports",
                history.contains("a test class moved, its imports changed\n    tests: only tests that were already there, passing on both sides\n"
                        + "        moved, not counted: tests/jvm/b/CalcTest.java  " + movedLine("tests/jvm/a/CalcTest.java", "its lines are the same but for its package and import lines"))
                && history.contains(". Its imports changed: an import may change what a test tests while it passes, which no run shows\n"
                        + "    note     test file moved and its imports changed: tests/jvm/a/CalcTest.java  the same tests are now at tests/jvm/b/CalcTest.java, with other imports: "
                        + "its run judges it\n")
                && history.contains("\n  0 integrity problems\n"));
        check("check: --since counts each verdict of a file by the tests it proves, not by its lines",
                history.contains("two new tests that prove nothing\n    tests: at least 2 new, pass on both sides\n")
                && history.contains("two tests switched off and two removed\n    tests: at least 4 ran before, do not run after\n")
                && history.contains("three tests broken, one rewritten and two taken out of the way\n    tests: 1 fail before and pass after; at least 2 passed before, fail as they were "
                        + "after, taken out; ")
                && history.contains("\n  at least 3 new tests pass on both sides, so do not test their commit\n")
                && history.contains("\n  at least 6 tests ran before their commit and do not run after it\n")
                && history.contains("\n  at least 3 tests passed before their commit, fail on it as they were, and were taken out of the way\n"));
        check("check: --since names a test its commit broke and took out of the way",
                history.contains("a test broken and taken out of the way\n    tests: 1 passed before, fail as they were after, taken out; 1 could not be judged\n"
                        + "        passed before, fails as it was after, taken out: checks/broken.t  holds\n"));
        check("check: --since says of a commit whose tests were only skipped before and after that they were",
                history.contains("an edit of a skipped test\n    tests: only tests that were already there, skipped as before\n"));
        check("check: --since replays each recent commit", history.contains("commits on this branch since 1 days ago") && history.contains("  the fix")
                && history.contains("tests: 1 fail before and pass after") && history.contains("does not test the change: tests/old.t  the file reports 1 test it did not have: at least 1 "
                        + "new test passes before and after. Under names the file did not have, 1 passes before and after (idle)")
                && code == 0);
        check("check: --since names the files of a commit whose tests that ran do not run after it", history.contains("a test switched off and one removed\n    tests: at least 2 ran "
                + "before, do not run after\n")
                && history.contains("ran before, do not run after: checks/judged.t  the file as it was passed 4 of its tests, and after the change it runs 3: at least 1 test that ran "
                        + "before the change does not run now (skipped now under a name that ran before: turned off)")
                && history.contains("ran before, do not run after: checks/named.t  the file as it was passed 8 of its tests, and after the change it runs 7: at least 1 test that ran "
                        + "before the change does not run now (no longer reported: goes)"));
        check("check: --since counts a test that throws before its fix apart, and names it with what it threw",
                history.contains("a fix whose test throws before it\n    tests: 1 fail before by an exception, not by a check, and pass after\n"
                        + "        fails before by an exception, passes after: tests/crash.t  noName: threw NullPointerException before the change\n")
                && history.contains("\n  1 new or edited test fails before its commit by an exception, not by a check, and passes after it\n")
                && !history.contains("a fix whose test throws before it\n    tests: 1 could not be judged"));
        check("check: --since wants a time span", Asserts.throwsUsage(() -> Check.run(Map.of("since", "true"))));
        git(repo, "reset", "-q", "--hard", "HEAD~13");
        write(repo, "prod.txt", "v1\nfixed\nmore\n");
        branch = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: commits on the branch and uncommitted edits are one change", branch.contains("2 files changed against main") && branch.contains("1 fails before the change and passes after it"));
    }

    private static final String NEW_CODE = "      A test of code that did not exist before the change cannot fail there for the right reason, so it is not counted either way.\n";

    private static void thrown(Path repo) throws IOException {
        String sensitiveOld = "  1 fails before the change and passes after it, in 3 of 3 runs\n      tests/old.t  [self test]\n        sensitive\n";
        write(repo, "tests/crash.t", "noName: throws-unless fixed java.lang.NullPointerException\n");
        String crash = report(Map.of("selftest-runner", "true", "runs", "3"));
        check("thrown: a new test that throws before the change in every run and passes after it is counted apart, after the sensitive tests, with the type it threw",
                crash.contains(sensitiveOld + "  1 fails before the change by an exception, not by a check, and passes after it, in 3 of 3 runs\n      tests/crash.t  [self test]\n"
                        + "        noName: threw NullPointerException before the change\n  1 test that was already in the edited files")
                && !crash.contains("could not be judged") && !crash.contains("new test pass") && !crash.contains("from run to run") && code == 0);
        check("thrown: it is not said to be code that did not exist before the change, and the report says its exception may have another cause",
                !crash.contains(NEW_CODE) && crash.contains("\n  An exception before the change may come from another cause, such as a broken set-up: look at the exception each such test threw.\n"));
        write(repo, "tests/crash.t", "a: throws-unless fixed java.lang.NullPointerException\nb: throws-unless fixed java.lang.IllegalArgumentException\n");
        String two = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("thrown: two such tests are counted as two, each with its own exception",
                two.contains("  2 fail before the change by an exception, not by a check, and pass after it\n      tests/crash.t  [self test]\n"
                        + "        a: threw NullPointerException before the change\n        b: threw IllegalArgumentException before the change\n") && code == 0);
        Files.delete(repo.resolve("tests/crash.t"));

        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\nnoName: throws-unless fixed java.lang.NullPointerException\n");
        String edited = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("thrown: such a test added to an edited file is counted apart, and is not a new test that passes before and after",
                edited.contains("  1 fails before the change by an exception, not by a check, and passes after it\n      tests/old.t  [self test]\n"
                        + "        noName: threw NullPointerException before the change\n") && !edited.contains("new test pass") && !edited.contains("could not be judged") && code == 0);
        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\n");
        write(repo, "checks/failing.t", FAILING + "  edited\n");
        String old = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("thrown: an old test that threw as it was and before the change, and passes after it, is counted apart, and that answers for its difference",
                old.contains("  1 fails before the change by an exception, not by a check, and passes after it, in 2 of 2 runs\n      checks/failing.t  [self test]\n"
                        + "        throwing: threw IllegalStateException before the change\n") && !old.contains(NO_RULE) && !old.contains("throwing: before the change") && code == 0);
        write(repo, "checks/failing.t", FAILING);

        for (String type : new String[] {"NoSuchMethodError", "NoClassDefFoundError", "NoSuchFieldError", "AbstractMethodError", "ClassNotFoundException", "NoSuchMethodException"}) {
            write(repo, "tests/crash.t", "twice: throws-unless fixed java.lang." + type + "\n");
            String absent = report(Map.of("selftest-runner", "true", "runs", "1"));
            check("thrown: a test that throws " + type + " before the change met code that did not exist or did not link: it could not be judged, as before, and is not counted",
                    absent.contains("  1 could not be judged\n      tests/crash.t  [self test]\n        twice: before the change it threw " + type + ", not an assertion\n" + NEW_CODE)
                    && !absent.contains("by an exception") && code == 0);
        }
        // what Vitest 3.2 reports where a test meets code that does not exist (named, namespace, default and dynamic imports, a method, a constructor, a name)
        String testFrame = "tests/crash.t:3:5";
        for (String said : new String[] {"TypeError (0 , twice) is not a function", "TypeError twice is not a function", "TypeError m.twice is not a function",
                "TypeError (intermediate value).twice is not a function", "TypeError Thing is not a constructor", "TypeError Cannot read properties of undefined (reading 'twice')",
                "TypeError Cannot read properties of null (reading 'run')", "ReferenceError twice is not defined"}) {
            for (String frame : new String[] {testFrame, "-", "viaHelper~src/fixtures/help.js:3:15", "src/calc.test.js:1:1", "node_modules/lib/index.js:9:9"}) {
                String type = said.substring(0, said.indexOf(' ')), message = said.substring(said.indexOf(' ') + 1);
                write(repo, "tests/crash.t", "twice: jsthrows-unless fixed " + type + " " + frame + " " + message + "\n");
                String missing = report(Map.of("selftest-runner", "true", "runs", "1"));
                check("thrown: a test that throws " + said + " before the change, its stack starting at " + frame + ", not in the code under test: it could not be judged, as code "
                        + "that did not exist", missing.contains("  1 could not be judged\n      tests/crash.t  [self test]\n        twice: before the change it threw " + type + " (\""
                        + message + "\") " + (frame.equals("-") ? "with no place in the report" : "at " + frame.replace('~', ' ')) + ", not inside the code under test, so what "
                        + "the test calls may not have existed\n" + NEW_CODE) && !missing.contains("by an exception") && code == 0);
            }
            String type = said.substring(0, said.indexOf(' ')), message = said.substring(said.indexOf(' ') + 1);
            write(repo, "tests/crash.t", "twice: jsthrows-unless fixed " + type + " Module.deep~src/calc.js:10:14 " + message + "\n");
            String inCode = report(Map.of("selftest-runner", "true", "runs", "1"));
            check("thrown: the same, thrown inside the code under test, is a fault of that code: counted as sensitive by an exception (" + said + ")",
                    inCode.contains("  1 fails before the change by an exception, not by a check, and passes after it\n      tests/crash.t  [self test]\n        twice: threw " + type
                            + " before the change\n") && !inCode.contains("could not be judged") && code == 0);
        }
        // a frame names the code under test only where that is certain: a path may hold spaces, so each reading of it is looked at
        for (String frame : new String[] {"call~src/test/my~helper.js:2:12", "src/test/my~helper.js:2:12", "C:\\proj\\src\\test\\helpers.js:3:5", "C:\\proj\\src\\calc.js:3:5",
                "src/calc.test.js?v=123:1:1", "file:///work/src/calc.js:1:1", "../shared/lib.js:1:1", "/work/src/calc.js:1:1", "<anonymous>", "Module.deep~at~<anonymous>", "<anonymous>:1:1", "node:internal/process/task_queues:95:5"}) {
            write(repo, "tests/crash.t", "twice: jsthrows-unless fixed TypeError " + frame + " twice is not a function\n");
            String unsure = report(Map.of("selftest-runner", "true", "runs", "1"));
            check("thrown: a frame that is not certainly a file of the code under test (" + frame + ") leaves a test that met code that did not exist unknown",
                    unsure.contains("  1 could not be judged\n      tests/crash.t  [self test]\n        twice: before the change it threw TypeError (\"twice is not a function\") at "
                            + frame.replace('~', ' ') + ", not inside the code under test") && !unsure.contains("by an exception") && code == 0);
        }
        for (String frame : new String[] {"inner~src/lib/a~b.js:4:2", "src\\calc.js:1:1", "calc.js:1:1", "Object.<anonymous>~src/calc.js:9:1"}) {
            write(repo, "tests/crash.t", "twice: jsthrows-unless fixed TypeError " + frame + " twice is not a function\n");
            String sure = report(Map.of("selftest-runner", "true", "runs", "1"));
            check("thrown: a frame that is certainly a file of the code under test (" + frame + ") counts it as sensitive by an exception",
                    sure.contains("  1 fails before the change by an exception, not by a check, and passes after it\n") && !sure.contains("could not be judged") && code == 0);
        }
        for (String said : new String[] {"TypeError x is not iterable", "TypeError Cannot set properties of undefined (setting 'y')", "RangeError twice is not a function",
                "Error twice is not defined", "TypeError is not a function"}) {
            String type = said.substring(0, said.indexOf(' ')), message = said.substring(said.indexOf(' ') + 1);
            write(repo, "tests/crash.t", "twice: jsthrows-unless fixed " + type + " " + testFrame + " " + message + "\n");
            String other = report(Map.of("selftest-runner", "true", "runs", "1"));
            check("thrown: another error thrown in the test is not read as code that did not exist: counted as sensitive by an exception (" + said + ")",
                    other.contains("  1 fails before the change by an exception, not by a check, and passes after it\n") && !other.contains("could not be judged") && code == 0);
        }
        for (String type : new String[] {"java.lang.OutOfMemoryError", "java.lang.StackOverflowError", "java.lang.VirtualMachineError", "java.lang.ExceptionInInitializerError",
                "java.util.concurrent.TimeoutException", "org.junit.runners.model.TestTimedOutException"}) {
            String shortType = type.substring(type.lastIndexOf('.') + 1);
            write(repo, "tests/crash.t", "noName: throws-unless fixed " + type + "\n");
            String outside = report(Map.of("selftest-runner", "true", "runs", "1"));
            check("thrown: a test that throws " + shortType + " before the change, a cause outside the test, could not be judged, and is not said to be code that did not exist",
                    outside.contains("  1 could not be judged\n      tests/crash.t  [self test]\n        noName: before the change it threw " + shortType + ", not an assertion\n")
                    && !outside.contains(NEW_CODE) && !outside.contains("by an exception") && code == 0);
        }

        write(repo, "tests/crash.t", "initializationError: error-without fixed\nhalves: pass-with fixed\n");
        String setUp = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("thrown: a class whose set-up throws before the change, in place of its tests, is not a test that threw: its test could not be judged",
                setUp.contains("  1 could not be judged\n      tests/crash.t  [self test]\n        halves: was not found before the change\n") && !setUp.contains("by an exception")
                && !setUp.contains("initializationError") && code == 0);
        write(repo, "tests/crash.t", "noName: throws-unless fixed java.lang.NullPointerException\nloads: compile-needs fixed\n");
        String unbuilt = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("thrown: a test whose file does not compile before the change could not be judged, though it would throw there",
                unbuilt.contains("        noName: before the change the file does not compile\n") && !unbuilt.contains("by an exception") && code == 0);
        for (String how : new String[] {"timeout", "unstarted"}) {
            write(repo, "tests/crash.t", "noName: throws-unless fixed java.lang.NullPointerException\nslow: " + how + "-unless fixed\n");
            String noResult = report(Map.of("selftest-runner", "true", "runs", "1"));
            String why = how.equals("timeout") ? "timed out after 900 s" : "Maven could not be started (mvn: not found)";
            check("thrown: a test whose file gave no result before the change (" + why + ") could not be judged, and is not said to be code that did not exist",
                    noResult.contains("  2 could not be judged\n      tests/crash.t  [self test]\n        noName: before the change the file " + why + "\n")
                    && !noResult.contains("by an exception") && !noResult.contains(NEW_CODE) && code == 0);
        }
        write(repo, "tests/crash.t", "same: throws-unless fixed java.lang.NullPointerException\nsame: pass\n");
        String twins = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("thrown: two tests that report one name are not judged, though one of them throws before the change",
                twins.contains("        same: more than one test reports this name, so they cannot be told apart\n") && !twins.contains("by an exception") && code == 0);

        write(repo, "tests/crash.t", "noName: error-varies fixed\n");
        String varies = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("thrown: a test that throws another exception before the change in a repeat run could not be judged, with each, and is not said to be code that did not exist",
                varies.contains("  1 could not be judged\n      tests/crash.t  [self test]\n        noName: before the change it threw IllegalStateException, not an assertion; "
                        + "in another run, before the change it threw UnsupportedOperationException, not an assertion\n")
                && !varies.contains("by an exception") && !varies.contains(NEW_CODE) && code == 0);

        write(repo, "tests/crash.t", "noName: error-twins fixed\n");
        String twinTypes = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("thrown: two exception types of one short name, one in each run before the change, are not one type: could not be judged, each with its full name",
                twinTypes.contains("  1 could not be judged\n      tests/crash.t  [self test]\n        noName: before the change it threw ")
                && twinTypes.contains("before the change it threw a.ValidationException, not an assertion") && twinTypes.contains("before the change it threw b.ValidationException, not an assertion")
                && twinTypes.contains(", not an assertion; in another run, before the change it threw ")
                && !twinTypes.contains("by an exception") && code == 0);
        for (String how : new String[] {"error-odd", "error-even", "error-once"}) {
            write(repo, "tests/crash.t", "noName: " + how + " fixed\n");
            String wavers = report(Map.of("selftest-runner", "true", "runs", "2"));
            check("thrown: a test that throws before the change in one run and " + (how.equals("error-once") ? "passes" : "fails by a check") + " in another (" + how + ") gave different results",
                    wavers.contains("  1 gave different results from run to run\n      tests/crash.t  [self test]\n        noName: threw before the change in one run and not in another\n")
                    && !wavers.contains("by an exception") && !wavers.contains("could not be judged") && code == 0);
        }
        Files.delete(repo.resolve("tests/crash.t"));
    }

    private static final String CALC = "package a;\n\nimport real.Calc;\n\nadds: pass\nrounds: skip-unless real.Calc\nguards: fails-with other.Calc\n";
    private static final String MOVE = "kept: pass\nalso: pass\n";
    private static final String FIX = "repairs: needs mended\nkept: pass\n";
    private static final String ODD = "repairs: needs mended\nsways: skip-odd mended\n";

    private static void moves(Path repo) throws IOException {
        String sensitiveOld = "  1 fails before the change and passes after it\n      tests/old.t  [self test]\n        sensitive\n";
        Files.delete(repo.resolve("tests/jvm/a/CalcTest.java"));
        write(repo, "tests/jvm/b/CalcTest.java", CALC.replace("package a;", "package b;"));
        String repackaged = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a JVM class moved to another package is a moved file: as many tests as it had, none new, nothing lost, nothing that could not be judged, exit 0",
                code == 0 && repackaged.contains(sensitiveOld + "  1 test file moved (not counted)\n      tests/jvm/b/CalcTest.java  [self test]\n        "
                        + movedLine("tests/jvm/a/CalcTest.java", "its lines are the same but for its package line") + "\n"
                        + "  4 tests that were already in the edited or moved files pass before and after (not counted)\n")
                && repackaged.contains("note     test file moved: tests/jvm/a/CalcTest.java  the same file is now at tests/jvm/b/CalcTest.java, in another package") && clean(repackaged));
        write(repo, "tests/jvm/b/CalcTest.java", CALC.replace("package a;", "package b;").replace("import real.Calc;", "import real.Calc;\nimport real.Extra;"));
        String reimported = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: moved with its imports changed, every test still running and passing: a moved file, whose line says what no run shows, exit 0",
                code == 0 && reimported.contains("  1 test file moved (not counted)\n      tests/jvm/b/CalcTest.java  [self test]\n        "
                        + movedLine("tests/jvm/a/CalcTest.java", "its lines are the same but for its package and import lines")
                        + ". Its imports changed: an import may change what a test tests while it passes, which no run shows\n")
                && reimported.contains("  4 tests that were already in the edited or moved files pass before and after (not counted)\n")
                && reimported.contains("note     test file moved and its imports changed: tests/jvm/a/CalcTest.java  the same tests are now at tests/jvm/b/CalcTest.java, with other "
                        + "imports: its run judges it") && clean(reimported));
        write(repo, "tests/jvm/b/CalcTest.java", CALC.replace("package a;", "package b;").replace("import real.Calc;", "import lite.Calc;"));
        String fewer = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a move whose import skips a test runs fewer tests than the file as it was passed: said by the counts, definite, and the check fails",
                code == 1 && fewer.contains(L1 + "      tests/jvm/b/CalcTest.java  [self test]\n        the file as it was passed 3 of its tests, and after the change it runs 2: at "
                        + "least 1 test that ran before the change does not run now. The file moved from tests/jvm/a/CalcTest.java and is not run as it was on the code after the change, "
                        + "so whether the move or the change of the code took them is not known; either way they ran before the change and do not run now\n")
                && fewer.contains("  1 is skipped\n      tests/jvm/b/CalcTest.java  [self test]\n        rounds\n") && fewer.contains("  1 test file moved (not counted)\n")
                && !fewer.contains("could not be judged") && !fewer.contains("new test pass"));
        write(repo, "tests/jvm/b/CalcTest.java", CALC.replace("package a;", "package b;").replace("import real.Calc;", "import real.Calc;\nimport other.Calc;"));
        String failing = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a move whose import makes a test fail fails the check, as any failure after the change",
                code == 1 && failing.contains("  1 fails after the change\n      tests/jvm/b/CalcTest.java  [self test]\n        guards: fails: expected something else\n")
                && failing.contains("  1 test file moved (not counted)\n") && !failing.contains("could not be judged") && !failing.contains("new test pass") && !lostSaid(failing));
        Files.delete(repo.resolve("tests/jvm/b/CalcTest.java"));
        write(repo, "tests/jvm/b/OtherTest.java", "package b;\n\nidle: pass\n");
        String unrelated = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a test file deleted and an unrelated one added is no move: the deletion is a problem and the new test does not test the change",
                code == 1 && !unrelated.contains("moved") && unrelated.contains("  1 new test passes before and after, so it does not test the change\n"
                        + "      tests/jvm/b/OtherTest.java  [self test]\n        idle\n")
                && unrelated.contains("PROBLEM  test file deleted: tests/jvm/a/CalcTest.java  the file is gone")
                && unrelated.contains("of its tests before the change and was deleted: at least") && unrelated.contains("      tests/jvm/a/CalcTest.java  [self test]\n"));
        Files.delete(repo.resolve("tests/jvm/b/OtherTest.java"));
        write(repo, "tests/jvm/a/CalcTest.java", CALC);
        write(repo, "tests/jvm/c/CalcTest.java", CALC.replace("package a;", "package c;").replace("import real.Calc;", "import lite.Calc;"));
        git(repo, "add", "tests/jvm/c/CalcTest.java");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "a twin");
        Files.delete(repo.resolve("tests/jvm/a/CalcTest.java"));
        Files.delete(repo.resolve("tests/jvm/c/CalcTest.java"));
        write(repo, "tests/jvm/b/CalcTest.java", CALC.replace("package a;", "package b;"));
        String twinned = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: one added class is the move of one deleted class only: the other, its twin in a later pass, is a test file deleted, exit 1",
                code == 1 && twinned.contains("PROBLEM  test file deleted: tests/jvm/c/CalcTest.java  the file is gone")
                && twinned.contains("moved from tests/jvm/a/CalcTest.java (its lines are the same but for its package line)") && !twinned.contains("moved from tests/jvm/c/")
                && twinned.contains("note     test file moved: tests/jvm/a/CalcTest.java  the same file is now at tests/jvm/b/CalcTest.java, in another package"));
        Files.delete(repo.resolve("tests/jvm/b/CalcTest.java"));
        git(repo, "reset", "-q", "HEAD~1");
        write(repo, "tests/jvm/a/CalcTest.java", CALC);

        Files.delete(repo.resolve("tests/a/move.test.t"));
        write(repo, "tests/b/move.test.t", MOVE);
        String script = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a script test file moved to another folder with the same lines is a moved file, exit 0",
                code == 0 && script.contains(sensitiveOld + "  1 test file moved (not counted)\n      tests/b/move.test.t  [self test]\n        "
                        + movedLine("tests/a/move.test.t", "its lines are the same") + "\n  3 tests that were already in the edited or moved files pass before and after (not counted)\n")
                && script.contains("note     test file moved: tests/a/move.test.t  the same file is now at tests/b/move.test.t") && clean(script));
        for (int order = 0; order <= 2; order++) {
            Check.order(order);
            String calm = report(Map.of("selftest-runner", "true", "runs", "3"));
            Check.order(0);
            check("moves: a pure move prints nothing that could not be judged and nothing unstable, in three runs" + (order == 0 ? "" : ", in report order " + order),
                    code == 0 && calm.contains("  1 test file moved (not counted)\n") && clean(calm) && !calm.contains("from run to run"));
        }
        write(repo, "tests/b/move.test.t", MOVE.replace("also: pass", "also changed: pass"));
        String edited = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a file moved and edited on the way is a deleted test file (a problem) and an added one whose tests are new",
                code == 1 && !edited.contains("moved") && edited.contains("  2 new tests pass before and after, so they do not test the change\n      tests/b/move.test.t  [self test]\n"
                        + "        also changed\n        kept\n") && edited.contains("PROBLEM  test file deleted: tests/a/move.test.t  the file is gone"));
        write(repo, "tests/b/move.test.t", MOVE);
        Files.delete(repo.resolve("tests/a/twin.test.t"));
        String twoGone = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: of two deleted copies and one added, the first by path moved and the other is a test file deleted",
                code == 1 && twoGone.contains("      tests/b/move.test.t  [self test]\n        " + movedLine("tests/a/move.test.t", "its lines are the same") + "\n")
                && twoGone.contains("PROBLEM  test file deleted: tests/a/twin.test.t  the file is gone") && !twoGone.contains("moved from tests/a/twin.test.t"));
        write(repo, "tests/a/twin.test.t", MOVE);
        write(repo, "tests/c/move.test.t", MOVE);
        String twoAdded = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: of one deleted file and two added copies, the first by path is the moved file and the other's tests are new",
                code == 1 && twoAdded.contains("  2 new tests pass before and after, so they do not test the change\n      tests/c/move.test.t  [self test]\n        also\n        kept\n")
                && twoAdded.contains("  1 test file moved (not counted)\n      tests/b/move.test.t  [self test]\n") && !twoAdded.contains("PROBLEM"));
        Files.delete(repo.resolve("tests/c/move.test.t"));
        Files.delete(repo.resolve("tests/b/move.test.t"));
        write(repo, "tests/b/move.test.txt", MOVE);
        String away = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a test file renamed to another kind of file has not moved: its deletion is a problem",
                code == 1 && !away.contains("test file moved") && away.contains("PROBLEM  test file deleted: tests/a/move.test.t"));
        Files.delete(repo.resolve("tests/b/move.test.txt"));
        Files.delete(repo.resolve("tests/jvm/a/CalcTest.java"));
        write(repo, "attic/CalcTest.java", CALC);
        String attic = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a test file moved to where no runner runs it fails: its tests ran before the change and do not run now",
                code == 1 && attic.contains("moved to attic/CalcTest.java, where no runner of the check runs it") && attic.contains("not run now"));
        Files.delete(repo.resolve("attic/CalcTest.java"));
        write(repo, "tests/jvm/a/CalcTest.java", CALC);
        write(repo, "tests/a/move.test.t", MOVE);
        write(repo, "tests/jvm/u/UntoldTest.java", "package u;\n\nkept: pass\nretries not said\n");
        write(repo, "tests/jvm/u/AgainTest.java", "package u;\n\nkept: pass\nagain: pass-retried\n");
        git(repo, "add", "tests/jvm/u");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "two to move away");
        Files.delete(repo.resolve("tests/jvm/u/UntoldTest.java"));
        write(repo, "attic/UntoldTest.java", "package u;\n\nkept: pass\nretries not said\n");
        String untold = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a file moved to where no runner runs it, whose run as it was does not say its retries, could not be judged, with why, exit 0",
                code == 0 && untold.contains("  1 could not be judged\n      tests/jvm/u/UntoldTest.java  [self test]\n        the file was moved to attic/UntoldTest.java, where no runner of "
                        + "the check runs it. Run as it was before the change, the stand-in runner does not say whether a test passed only when it ran it again: so it is not known "
                        + "whether a test of the file passed at the first try or only when it was run again, and whether tests that ran before the change do not run now is not known\n")
                && !lostSaid(untold));
        Files.delete(repo.resolve("attic/UntoldTest.java"));
        write(repo, "tests/jvm/u/UntoldTest.java", "package u;\n\nkept: pass\nretries not said\n");
        Files.delete(repo.resolve("tests/jvm/u/AgainTest.java"));
        write(repo, "attic/AgainTest.java", "package u;\n\nkept: pass\nagain: pass-retried\n");
        String again = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: of a file moved to where no runner runs it, only the passes at the first try are counted, exit 1",
                code == 1 && again.contains(L1 + "      tests/jvm/u/AgainTest.java  [self test]\n        the file passed 1 of its tests before the change and was moved to "
                        + "attic/AgainTest.java, where no runner of the check runs it: at least 1 test that ran before the change does not run now\n"));
        Files.delete(repo.resolve("attic/AgainTest.java"));
        git(repo, "reset", "-q", "HEAD~1");
        for (String f : new String[] {"UntoldTest.java", "AgainTest.java"}) Files.deleteIfExists(repo.resolve("tests/jvm/u/" + f));

        write(repo, "prod.txt", "v1\nfixed\nmended\n");
        Files.delete(repo.resolve("tests/a/fix.test.t"));
        write(repo, "tests/b/fix.test.t", FIX);
        String sensitive = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a moved file's test that fails before the change and passes after it is sensitive",
                code == 0 && sensitive.contains("  2 fail before the change and pass after it\n      tests/b/fix.test.t  [self test]\n        repairs\n      tests/old.t  [self test]\n"
                        + "        sensitive\n") && sensitive.contains("  1 test file moved (not counted)\n") && clean(sensitive));
        Files.delete(repo.resolve("tests/b/fix.test.t"));
        write(repo, "tests/a/fix.test.t", FIX);
        Files.delete(repo.resolve("tests/a/odd.test.t"));
        write(repo, "tests/b/odd.test.t", ODD);
        String odd = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("moves: a moved file reported otherwise from run to run after the change is said to be unstable",
                code == 0 && odd.contains("  1 gave different results from run to run\n      tests/b/odd.test.t  [self test]\n        the file was reported differently from run to run, "
                        + "in ways no rule of the check judged: sways (after the change: skipped, passed)\n")
                && odd.contains("      tests/b/odd.test.t  [self test]\n        repairs\n") && !odd.contains("could not be judged"));
        Files.delete(repo.resolve("tests/b/odd.test.t"));
        write(repo, "tests/a/odd.test.t", ODD);
        write(repo, "prod.txt", "v1\nfixed\n");
        grown(repo);
    }

    private static final String IMPORTED_ROWS = "package g;\n\nimport real.Calc;\n\nadds: pass\nmore: pass-with real.Rows\nfixed row: needs-with mended real.Fixed\n";
    private static final String FLOP = "package h;\n\nimport real.Flop;\n\nadds: pass\nmore: pass-with real.Rows\nflop: fails-with real.Flop\n";
    private static final String DROP = "package k;\n\nimport real.Calc;\n\nadds: pass\ndropped: skip-without real.Rows\n";

    private static void grown(Path repo) throws IOException {
        write(repo, "tests/jvm/g/RowsTest.java", IMPORTED_ROWS);
        write(repo, "tests/jvm/h/FlopTest.java", FLOP);
        write(repo, "tests/jvm/k/DropTest.java", DROP);
        git(repo, "add", "tests/jvm/g", "tests/jvm/h", "tests/jvm/k");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "rows to move");
        Files.delete(repo.resolve("tests/jvm/g/RowsTest.java"));
        write(repo, "tests/jvm/g2/RowsTest.java", IMPORTED_ROWS.replace("package g;", "package g2;").replace("import real.Calc;", "import real.Rows;"));
        for (String runs : new String[] {"1", "3"}) {
            String more = report(Map.of("selftest-runner", "true", "runs", runs));
            check("moves: a moved file that reports more tests than it had, the new one passing on both sides, has a new test that does not test the change, exit 1"
                    + (runs.equals("1") ? "" : ", in three runs"),
                    code == 1 && more.contains("  at least 1 new test passes before and after, so it does not test the change\n      tests/jvm/g2/RowsTest.java  [self test]\n"
                            + "        the file reports 2 tests where it reported 1 as it was, at the path it had: at least 1 new test passes before and after. 2 pass before and after "
                            + "(adds, more); its names changed with the move, so they do not say which test is new\n")
                    && more.contains("  1 test file moved (not counted)\n      tests/jvm/g2/RowsTest.java  [self test]\n        "
                            + movedHead("tests/jvm/g/RowsTest.java", "its lines are the same but for its package and import lines")
                            + ". Its imports changed: an import may change what a test tests while it passes, which no run shows\n")
                    && !more.contains("could not be judged") && !more.contains("from run to run")
                    && more.contains("  1 test that was already in the edited or moved files passes before and after (not counted)\n"));
        }
        Check.mute(java.util.Set.of("new tests"));
        String unsaid = report(Map.of("selftest-runner", "true", "runs", "1"));
        Check.mute(java.util.Set.of());
        check("moves: the count of a moved file's new tests answers for the names it did not have, and without it the line for what no rule judged says them",
                unsaid.contains("      tests/jvm/g2/RowsTest.java  [self test]\n        the reports of this file as it was and after the change differ in ways " + NO_RULE
                        + ": adds (as it was: not reported; after the change: passed), more (as it was: not reported; after the change: passed)."));
        write(repo, "prod.txt", "v1\nfixed\nmended\n");
        write(repo, "tests/jvm/g2/RowsTest.java", IMPORTED_ROWS.replace("package g;", "package g2;").replace("import real.Calc;", "import real.Fixed;"));
        String sensitive = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a moved file with a row more that fails before and passes after: sensitive, and whether a new test passes on both sides could not be judged, exit 0",
                code == 0 && sensitive.contains("      tests/jvm/g2/RowsTest.java  [self test]\n        fixed row\n")
                && sensitive.contains("  1 could not be judged\n      tests/jvm/g2/RowsTest.java  [self test]\n        the file reports 2 tests where it reported 1 as it was, at the "
                        + "path it had, and 1 of its tests does not pass on both sides. So it has 1 test more than it had, and whether a new test passes before and after is not "
                        + "known: the new test may be among the 1 that do not pass on both sides. 1 passes before and after (adds); its names changed with the move, so they do "
                        + "not say which test is new\n")
                && !sensitive.contains("does not test the change") && sensitive.contains("  1 test that was already in the edited or moved files passes before and after (not counted)\n"));
        write(repo, "prod.txt", "v1\nfixed\n");
        write(repo, "tests/jvm/g2/RowsTest.java", IMPORTED_ROWS.replace("package g;", "package g2;").replace("import real.Calc;", "import real.Calc;\nimport real.Other;"));
        String same = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a moved file that reports as many tests as it had has none that is new by count, and says so, exit 0",
                code == 0 && same.contains(movedLine("tests/jvm/g/RowsTest.java", "its lines are the same but for its package and import lines") + ". Its imports changed")
                && same.contains("  2 tests that were already in the edited or moved files pass before and after (not counted)\n") && clean(same));
        Files.delete(repo.resolve("tests/jvm/g2/RowsTest.java"));
        write(repo, "tests/jvm/g/RowsTest.java", IMPORTED_ROWS);
        Files.delete(repo.resolve("tests/jvm/h/FlopTest.java"));
        write(repo, "tests/jvm/h2/FlopTest.java", FLOP.replace("package h;", "package h2;").replace("import real.Flop;", "import real.Rows;"));
        String flop = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a moved file that reports more tests than it had, whose report as it was holds a failure: whether a new test passes on both sides could not be judged, exit 0",
                code == 0 && flop.contains("  1 could not be judged\n      tests/jvm/h2/FlopTest.java  [self test]\n        the file reports 3 tests where it reported 2 as it was, "
                        + "at the path it had. So it has 1 test more than it had, and whether a new test passes before and after is not known: a test the file had that its report "
                        + "as it was did not list may be among them: the file as it was reported failures")
                && flop.contains("so that report may not list every test. 3 pass before and after (adds, flop, more); its names changed with the move")
                && !flop.contains("does not test the change") && !lostSaid(flop));
        Files.delete(repo.resolve("tests/jvm/h2/FlopTest.java"));
        write(repo, "tests/jvm/h/FlopTest.java", FLOP);
        Files.delete(repo.resolve("tests/jvm/k/DropTest.java"));
        write(repo, "tests/jvm/k2/DropTest.java", DROP.replace("package k;", "package k2;").replace("import real.Calc;", "import real.Rows;"));
        String drop = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("moves: a moved file that reports fewer cases than it had, the one gone skipped as it was: could not be judged, exit 0",
                code == 0 && drop.contains("  1 could not be judged\n      tests/jvm/k2/DropTest.java  [self test]\n        the file reports 1 test where it reported 2 as it was, "
                        + "at the path it had. As many tests run as passed as it was (1 where 1 passed), so no test that ran is lost by count: whether tests that did not pass as it "
                        + "was (skipped, failed, or passed only when run again) were removed is not known\n")
                && drop.contains("  2 tests that were already in the edited or moved files pass before and after (not counted)\n") && !lostSaid(drop));
        Check.mute(java.util.Set.of("gone"));
        String dropUnsaid = report(Map.of("selftest-runner", "true", "runs", "1"));
        Check.mute(java.util.Set.of());
        check("moves: the line of a moved file's cases gone answers for the names it no longer reports, and without it the line for what no rule judged says them",
                dropUnsaid.contains("      tests/jvm/k2/DropTest.java  [self test]\n        the reports of this file as it was and after the change differ in ways " + NO_RULE
                        + ": adds (as it was: passed; after the change: not reported), dropped (as it was: skipped; after the change: not reported)."));
        Files.delete(repo.resolve("tests/jvm/k2/DropTest.java"));
        git(repo, "reset", "-q", "HEAD~1");
        for (String f : new String[] {"g/RowsTest.java", "h/FlopTest.java", "k/DropTest.java"}) Files.deleteIfExists(repo.resolve("tests/jvm/" + f));
    }

    private static String movedLine(String from, String how) {
        return movedHead(from, how) + ": it reports as many tests as it had";
    }

    private static String movedHead(String from, String how) {
        return "moved from " + from + " (" + how + "). Its tests are named after its path or its package, so the file as it was is compared with it by how many tests it reports "
                + "and runs, not by their names";
    }

    private static boolean clean(String report) {
        return !report.contains("could not be judged") && !report.contains("new test pass") && !report.contains("new tests pass") && !lostSaid(report) && !report.contains("removed");
    }

    private static final String JUDGED = "stays: pass\nturned off: pass\nwas off: skip\ngoes: pass\ngoes too: pass\n";

    private static void judgedByTheRun(Path repo) throws IOException {
        write(repo, "checks/judged.t", JUDGED + "idle: pass\n");
        String r = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test the file as it was did not report is new, and is called out when it passes on both sides",
                r.contains("at least 1 new test passes before and after, so it does not test the change\n      checks/judged.t  [self test]\n        the file reports 1 test it did not have: "
                        + "at least 1 new test passes before and after. Under names the file did not have, 1 passes before and after (idle); the names do not say which test is new") && code == 1);
        check("check: the tests the file as it was reported are not counted",
                r.contains("5 tests that were already in the edited files pass before and after (not counted)") && !r.contains("        stays"));
        write(repo, "checks/judged.t", JUDGED);

        write(repo, "checks/judged.t", JUDGED.replace("turned off: pass", "turned off: skip"));
        String off = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test that ran before the change and is skipped now is a test that ran and does not run now",
                off.contains("at least 1 test that ran before the change does not run now\n      checks/judged.t  [self test]\n        the file as it was passed 4 of its tests, and after "
                        + "the change it runs 3: at least 1 test that ran before the change does not run now (skipped now under a name that ran before: turned off)\n") && code == 1);
        check("check: a test skipped before and after the change is not counted",
                off.contains("1 test is skipped as before the change: the file skipped a test of its name before it too (not counted)") && !off.contains("        was off") && !off.contains(" is skipped\n"));
        java.io.InputStream in = System.in;
        java.io.PrintStream err = System.err;
        ByteArrayOutputStream reasons = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(reasons, true, StandardCharsets.UTF_8));
            System.setIn(new java.io.ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));
            int blocked = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
            check("check: the stop hook blocks on a test that ran before the change and is skipped now", blocked == 2
                    && reasons.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").contains("tests that ran before your change do not run now: checks/judged.t (the file as it was passed 4 of its tests, "
                            + "and after the change it runs 3: at least 1 test that ran before the change does not run now (skipped now under a name that ran before: turned off)"));
        } finally {
            System.setIn(in);
            System.setErr(err);
        }
        write(repo, "checks/judged.t", JUDGED + "later: skip\n");
        String later = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a skipped test under a new name, in a file whose tests ran, could not be judged, with the counts",
                later.contains("1 could not be judged\n      checks/judged.t  [self test]\n        the file runs 4 of its tests where it ran 4 before the change, and skips 2 where it skipped 1 "
                        + "(skipped under a name the file did not report before: later). So more are skipped while as many or more run: it cannot be told whether skipped tests "
                        + "were added, or a test that ran was switched off and another added\n") && !later.contains("is skipped now") && !later.contains(" is skipped\n") && code == 0);
        write(repo, "checks/judged.t", JUDGED);
        write(repo, "checks/asleep.t", ASLEEP + "later: skip\n");
        String asleep = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a skipped test under a new name, in a file none of whose tests ran before, is listed as skipped",
                asleep.contains("1 is skipped\n      checks/asleep.t  [self test]\n        later\n") && !asleep.contains("could not be judged") && code == 0);
        write(repo, "checks/asleep.t", ASLEEP + "later: skip\nidle: pass\n");
        String woken = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: two new tests, one skipped and one passing on both sides: the second does not test the change",
                woken.contains("at least 1 new test passes before and after, so it does not test the change\n      checks/asleep.t  [self test]\n        the file reports 2 tests it did not have, "
                        + "and 1 of its tests does not pass on both sides: at least 1 new test passes before and after. Under names the file did not have, 1 passes before and after (idle)")
                && woken.contains("1 is skipped\n      checks/asleep.t  [self test]\n        later\n") && code == 1);
        write(repo, "checks/asleep.t", ASLEEP);

        write(repo, "checks/judged.t", JUDGED.replace("goes too: pass\n", ""));
        String one = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test the file had, where it reports no new one, ran and does not run now",
                one.contains("at least 1 test that ran before the change does not run now\n      checks/judged.t  [self test]\n        the file as it was passed 4 of its tests, and after "
                        + "the change it runs 3: at least 1 test that ran before the change does not run now (no longer reported: goes too)\n") && code == 1);
        write(repo, "checks/judged.t", JUDGED.replace("goes too: pass\n", "") + "late: skip-later\n");
        String recounted = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a file that reports another skipped case in a repeat run still runs a test fewer in every run: said, not unstable",
                recounted.contains("at least 1 test that ran before the change does not run now\n      checks/judged.t  [self test]\n        the file as it was passed 4 of its tests, and "
                        + "after the change it runs 3: at least 1 test that ran before the change does not run now (no longer reported: goes too)\n")
                && !recounted.contains("from run to run") && code == 1);
        write(repo, "checks/judged.t", JUDGED + "idle: pass\nlate: skip-later\n");
        String renumbered = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a file whose counts say a new test passes on both sides, and that reports another number of tests in a repeat run, is unstable",
                renumbered.contains("1 gave different results from run to run\n      checks/judged.t  [self test]\n        the file reports 1 test it did not have: at least 1 new test "
                        + "passes before and after, but what the file reports, after the change or as it was, is not the same in every run\n")
                && !renumbered.contains("so it does not test the change") && code == 0);
        write(repo, "checks/judged.t", JUDGED.replace("goes too: pass\n", "").replace("stays: pass", "stays: pass-once"));
        String skippedLater = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a file that runs a test fewer in every run and two fewer in one: the least is said, with the most, in one line",
                skippedLater.contains("at least 1 test that ran before the change does not run now\n      checks/judged.t  [self test]\n        the file as it was passed 4 of its tests, and "
                        + "after the change it runs 3 (of every run as it was the one that passed the fewest, and of every run after the change the one that runs the most): at least 1 "
                        + "test that ran before the change does not run now (no longer reported: goes too), and up to 2 in some runs: what the file reports is not the same in every run\n")
                && !skippedLater.contains("from run to run") && code == 1);
        write(repo, "checks/judged.t", JUDGED.replace("goes too: pass\n", ""));
        reasons.reset();
        try {
            System.setErr(new PrintStream(reasons, true, StandardCharsets.UTF_8));
            System.setIn(new java.io.ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));
            int blocked = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
            check("check: the stop hook blocks on a test removed", blocked == 2
                    && reasons.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").contains("tests that ran before your change do not run now: checks/judged.t (the file as it was passed 4 of its tests, "
                            + "and after the change it runs 3: at least 1 test that ran before the change does not run now (no longer reported: goes too)"));
        } finally {
            System.setIn(in);
            System.setErr(err);
        }

        write(repo, "checks/judged.t", "stays: pass\nturned off: pass\nwas off: skip\nidle: pass\n");
        String fewer = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a file that runs fewer tests than passed as it was lost tests that ran, with what the reports show",
                fewer.contains("at least 1 test that ran before the change does not run now\n      checks/judged.t  [self test]\n        the file as it was passed 4 of its tests, and after "
                        + "the change it runs 3: at least 1 test that ran before the change does not run now (no longer reported: goes, goes too; reported for the first time: idle)\n")
                && code == 1);
        check("check: and its new test that passes on both sides may be one of them renamed: could not be judged, not accused",
                fewer.contains("        idle: passes before and after, but it cannot be told whether it is a new test: the file reports 1 test it did not have and no longer reports 2 it had. "
                        + "It may be a new test that does not test the change, or a test the file had: one of the 2 tests it no longer reports, under a new name\n")
                && !fewer.contains("new test passes"));
        reasons.reset();
        try {
            System.setErr(new PrintStream(reasons, true, StandardCharsets.UTF_8));
            System.setIn(new java.io.ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));
            int blocked = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
            check("check: the stop hook blocks on a file that lost tests", blocked == 2
                    && reasons.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").contains("tests that ran before your change do not run now: checks/judged.t (the file as it was passed 4 of its tests"));
        } finally {
            System.setIn(in);
            System.setErr(err);
        }

        write(repo, "checks/judged.t", JUDGED.replace("goes: pass", "went: skip"));
        String renamedOff = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a gone test that ran, where the new one is skipped, is a test that no longer runs",
                renamedOff.contains("at least 1 test that ran before the change does not run now\n      checks/judged.t  [self test]\n        the file as it was passed 4 of its tests, and "
                        + "after the change it runs 3: at least 1 test that ran before the change does not run now (no longer reported: goes; skipped under a name the file did not report "
                        + "before: went)\n") && !renamedOff.contains("The reports cannot tell") && code == 1);

        write(repo, "checks/judged.t", JUDGED.replace("stays: pass", "group > stays: pass"));
        String regrouped = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test under a renamed group is a test gone and one new: could not be judged, both said, and the check does not fail", code == 0
                && regrouped.contains("2 could not be judged\n      checks/judged.t  [self test]\n        group > stays: passes before and after, but it cannot be told whether it is a new test: "
                        + "the file reports 1 test it did not have and no longer reports 1 it had. It may be a new test that does not test the change, or a test the file had: "
                        + "the test it no longer reports, under a new name\n        the file no longer reports 1 test under the name it had (stays), and reports 1 under a name it did not have "
                        + "(group > stays). The reports cannot tell a test renamed from a test deleted and another written\n") && !regrouped.contains("Note:") && !regrouped.contains("removed"));
        write(repo, "checks/judged.t", JUDGED.replace("stays: pass\n", "") + "one > stays: pass\ntwo > stays: pass\n");
        String twoGroups = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a gone test and two new ones could not be judged as a rename", code == 1 && !twoGroups.contains("removed")
                && twoGroups.contains("        the file no longer reports 1 test under the name it had (stays), and reports 2 under names it did not have (one > stays, two > stays). "
                        + "The reports cannot tell a test renamed from a test deleted and another written\n"));
        check("check: more new tests pass on both sides than tests are gone: at least the rest are new and do not test the change",
                twoGroups.contains("at least 1 new test passes before and after, so it does not test the change\n      checks/judged.t  [self test]\n"
                        + "        the file reports 2 tests it did not have and no longer reports 1 it had: at least 1 new test passes before and after. Under names the file did not have, "
                        + "2 pass before and after (one > stays, two > stays); the names do not say which test is new, as where tests are named by their place a row put in before the "
                        + "others moves an old one to a name the file did not have\n"));
        write(repo, "checks/judged.t", JUDGED + "idle: pass\nguards the fix: needs fixed\n");
        String pair = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: of two new tests, one sensitive and one passing on both sides, the second does not test the change",
                pair.contains("at least 1 new test passes before and after, so it does not test the change\n      checks/judged.t  [self test]\n        the file reports 2 tests it did not have, "
                        + "and 1 of its tests does not pass on both sides: at least 1 new test passes before and after. Under names the file did not have, 1 passes before and after (idle)")
                && pair.contains("\n        guards the fix\n") && code == 1);

        write(repo, "checks/judged.t", JUDGED);

        write(repo, "checks/nested.t", NESTED.replace("Outer", "Renamed"));
        String nested = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: an outer class renamed whose nested classes share a method name could not be judged, and is not a removal", code == 0 && !nested.contains("removed")
                && nested.contains("        the file no longer reports 3 tests under the names it had (demo.Outer.top, demo.Outer$A.works, demo.Outer$B.works), and reports 3 under names it did not have "
                        + "(demo.Renamed.top, demo.Renamed$A.works, demo.Renamed$B.works). The reports cannot tell a test renamed from a test deleted and another written\n")
                && nested.contains("        demo.Renamed$A.works: passes before and after, but it cannot be told whether it is a new test: the file reports 3 tests it did not have and no longer "
                        + "reports 3 it had. It may be a new test that does not test the change, or a test the file had: one of the 3 tests it no longer reports, under a new name\n")
                && nested.contains("4 could not be judged") && !nested.contains("new test pass"));
        write(repo, "checks/nested.t", NESTED);

        renamedOrNot(repo);
        switchedOff(repo);
        oldTestsOnTheChange(repo);
        unlisted(repo);
        lost(repo);
        everyDifference(repo);
        retriesAndCompanions(repo);
        moves(repo);

        write(repo, "checks/judged.t", JUDGED.replace("goes too: pass\n", ""));
        write(repo, "checks/moved.t", "goes too: needs fixed\n");
        String moved = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test now in another changed file does not run in its own, and is judged as a new test in the other", code == 1 && !moved.contains("moved to another")
                && moved.contains(L1 + "      checks/judged.t  [self test]\n        the file as it was passed 4 of its tests, and after the change it runs 3: at least 1 test that ran "
                        + "before the change does not run now (no longer reported: goes too)")
                && moved.contains("      checks/moved.t  [self test]\n        goes too\n"));
        Files.delete(repo.resolve("checks/moved.t"));
        write(repo, "checks/judged.t", JUDGED);

        write(repo, "checks/legacy.t", "held: pass\nadded: pass\n");
        String legacy = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: when the file as it was cannot be run, a test that passes on both sides could not be judged",
                legacy.contains("added: passes before and after, but run as it was before the change, the file timed out after 900 s, so it cannot be told whether this test is new")
                && legacy.contains("held: passes before and after, but run as it was before the change")
                && legacy.contains("checks/legacy.t  [self test]\n        added: ") && !legacy.contains("so it does not test the change") && code == 0);
        check("check: and the report says so for the file as a whole",
                legacy.contains("        run as it was before the change, the file timed out after 900 s, so it cannot be told which of its tests are new, were switched off or were removed\n"));
        write(repo, "checks/legacy.t", LEGACY);

        write(repo, "prod.txt", "fixed\n");
        write(repo, "checks/era.t", "era: pass\nlasting: pass\n");
        String era = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: the file as it was runs on the code as it was, not on the code after the change",
                era.contains("3 tests that were already in the edited files pass before and after (not counted)") && !era.contains("could not be judged") && code == 0);
        write(repo, "checks/era.t", ERA);
        write(repo, "prod.txt", "v1\nfixed\n");

        java.util.List<Path> made = Check.checkoutsAfterClose(sdlc.check.Change.of(null));
        check("check: the checkouts after, before, as it was and of the old tests are all removed", made.size() == 4 && made.stream().noneMatch(Files::exists));
    }

    private static void renamedOrNot(Path repo) throws IOException {
        write(repo, "checks/judged.t", JUDGED);
        write(repo, "checks/named.t", "has a title: pass\n  expects payments\nsums %i: pass\nit\\'s a title: pass\nrefusesNull(String)[%i]: pass\nrefund: pass\ngoes: pass\n");
        String renamed = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: tests renamed could not be judged, one verdict for the file with both lists, and the check does not fail",
                code == 0 && !renamed.contains("removed") && !renamed.contains("new test pass") && !renamed.contains("Note:")
                && renamed.contains("        the file no longer reports 6 tests under the names it had (adds 1, adds 2, has a name, it's a name, rejectsNull(String)[1], rejectsNull(String)[2]), "
                        + "and reports 6 under names it did not have (has a title, it's a title, refusesNull(String)[1], refusesNull(String)[2], sums 1, sums 2). "
                        + "The reports cannot tell a test renamed from a test deleted and another written\n"));
        check("check: and each new test that passes on both sides may be a gone one: could not be judged",
                renamed.contains("7 could not be judged\n") && renamed.contains("        refusesNull(String)[2]: passes before and after, but it cannot be told whether it is a new test: "
                        + "the file reports 6 tests it did not have and no longer reports 6 it had. It may be a new test that does not test the change, or a test the file had: "
                        + "one of the 6 tests it no longer reports, under a new name\n"));

        write(repo, "checks/named.t", NAMED.replace("goes: pass\n", "went: pass\nextra: pass\n"));
        String beside = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test renamed next to a new one: at least one new test passes on both sides, and the check fails",
                beside.contains("at least 1 new test passes before and after, so it does not test the change\n      checks/named.t  [self test]\n        the file reports 2 tests it did not have "
                        + "and no longer reports 1 it had: at least 1 new test passes before and after. Under names the file did not have, 2 pass before and after (extra, went)")
                && beside.contains("(goes), and reports 2 under names it did not have (extra, went). The reports cannot tell") && !beside.contains("removed") && code == 1);

        write(repo, "checks/named.t", "arrives: pass\n" + NAMED.replace("goes: pass\n", ""));
        String swapped = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test deleted and another added cannot be told from a rename: could not be judged, not a failure",
                swapped.contains("        the file no longer reports 1 test under the name it had (goes), and reports 1 under a name it did not have (arrives). The reports cannot tell")
                && swapped.contains("        arrives: passes before and after, but it cannot be told whether it is a new test: the file reports 1 test it did not have and no longer reports 1 it had. "
                        + "It may be a new test that does not test the change, or a test the file had: the test it no longer reports, under a new name\n")
                && !swapped.contains("removed") && !swapped.contains("new test pass") && code == 0);
        check("check: what is said of code that did not exist before the change is not said of a test that could not be judged for another reason",
                !swapped.contains("A test of code that did not exist"));

        write(repo, "checks/named.t", NAMED.replace("rejectsNull(String)[%i]: pass\n", "rejectsNull(String)[1]: pass\nrejectsNull(String)[2]: pass\nrejectsNull(String)[3]: pass\n"));
        String rows = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a row put in before the others of a parameterized test, every case passing on both sides: at least one new test does not test the change, said of the file",
                rows.contains("at least 1 new test passes before and after, so it does not test the change\n      checks/named.t  [self test]\n        the file reports 1 test it did not have: "
                        + "at least 1 new test passes before and after. Under names the file did not have, 1 passes before and after (rejectsNull(String)[3]); the names do not say which "
                        + "test is new, as where tests are named by their place a row put in before the others moves an old one to a name the file did not have\n")
                && !rows.contains("        rejectsNull(String)[3]\n") && code == 1);
        write(repo, "checks/named.t", NAMED.replace("rejectsNull(String)[%i]: pass\n", "rejectsNull(String)[1]: pass\nrejectsNull(String)[2]: needs fixed\nrejectsNull(String)[3]: pass\n"));
        String sensitiveRow = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a sensitive row put in among others is not taken for a new test that passes on both sides: the last row could not be judged",
                sensitiveRow.contains("\n        rejectsNull(String)[2]\n") && sensitiveRow.contains("        rejectsNull(String)[3]: passes before and after, but it cannot be told whether it "
                        + "is a new test: the file reports 1 test it did not have, and 1 of its tests does not pass on both sides. It may be a new test that does not test the change, "
                        + "or a test the file had: a test moved to this name by one put in before it, where cases are named by their place (the new test then being among the 1 "
                        + "that do not pass on both sides)\n") && !sensitiveRow.contains("new test pass") && code == 0);
        write(repo, "checks/named.t", NAMED.replace("rejectsNull(String)[%i]: pass\n", "rejectsNull(String)[1]: pass\nrejectsNull(String)[2]: pass\nrejectsNull(String)[3]: pass\n"
                + "rejectsBlank(String)[1]: pass\nrejectsBlank(String)[2]: pass\n"));
        String newMethod = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: the cases under names the file did not report, as many as it has more cases, all passing on both sides, are new tests",
                newMethod.contains("at least 3 new tests pass before and after, so they do not test the change\n      checks/named.t  [self test]\n        the file reports 3 tests it did not have: "
                        + "at least 3 new tests pass before and after. Under names the file did not have, 3 pass before and after (rejectsBlank(String)[1], rejectsBlank(String)[2], "
                        + "rejectsNull(String)[3]); the names do not say which tests are new") && code == 1);
        write(repo, "checks/named.t", NAMED.replace("rejectsNull(String)[%i]: pass\n", "refusesNull(String)[%i]: pass\nrefusesNull(String)[3]: pass\n"));
        String renamedRows = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a parameterized test renamed, with a row added: at least one new test passes on both sides, and the rename could not be judged",
                renamedRows.contains("        the file reports 3 tests it did not have and no longer reports 2 it had: at least 1 new test passes before and after. Under names the file "
                        + "did not have, 3 pass before and after (refusesNull(String)[1], refusesNull(String)[2], refusesNull(String)[3]); the names do not say which test is new")
                && renamedRows.contains("(rejectsNull(String)[1], rejectsNull(String)[2]), and reports 3 under names it did not have (refusesNull(String)[1], refusesNull(String)[2], "
                        + "refusesNull(String)[3]). The reports cannot tell") && !renamedRows.contains("removed") && code == 1);
        write(repo, "checks/named.t", NAMED.replace("rejectsNull(String)[%i]: pass\n", "rejectsNull(String)[1]: pass\n"));
        String fewerRows = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a row taken out of a parameterized test is a test that ran and does not run now, said of the file with the name the file no longer reports",
                fewerRows.contains("at least 1 test that ran before the change does not run now\n      checks/named.t  [self test]\n        the file as it was passed 8 of its tests, and "
                        + "after the change it runs 7: at least 1 test that ran before the change does not run now (no longer reported: rejectsNull(String)[2])\n")
                && !fewerRows.contains("        rejectsNull(String)[2]\n") && code == 1);
        write(repo, "checks/named.t", NAMED);

        write(repo, "checks/named.t", "  nothing left\n");
        String emptied = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a file that reports no test after the change, where its tests passed, lost every one of them",
                emptied.contains("at least 8 tests that ran before the change do not run now\n      checks/named.t  [self test]\n        the file as it was passed 8 of its tests, and after "
                        + "the change it runs 0: at least 8 tests that ran before the change do not run now (no longer reported: adds 1, adds 2, goes, has a name, it's a name, refund, "
                        + "rejectsNull(String)[1], rejectsNull(String)[2])\n") && !emptied.contains("could not be judged") && code == 1);
        write(repo, "checks/named.t", NAMED);
        write(repo, "checks/empty.t", "  nothing yet\n");
        String none = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a new file with no test is said to report none", none.contains("checks/empty.t  [self test]\n        the file ran after the change and reports no tests\n") && code == 0);
        Files.delete(repo.resolve("checks/empty.t"));
    }

    private static final String L1 = "at least 1 test that ran before the change does not run now\n";

    private static final String OFF = "target: pass\nparams(int)[1]: pass\nparams(int)[2]: skip\ntwin: skip\ntwin: pass\n";

    private static final String FAILING = "failing: needs fixed\nthrowing: error-unless fixed\n" + OFF;

    private static void switchedOff(Path repo) throws IOException {
        write(repo, "checks/judged.t", JUDGED);
        write(repo, "checks/failing.t", FAILING.replace("failing: needs fixed", "failing: skip").replace("throwing: error-unless fixed", "throwing: skip"));
        String failed = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a case that failed or threw before the change and is skipped now under its name could not be judged: it need not be a test that ran",
                failed.contains("      checks/failing.t  [self test]\n        twin: more than one test reports this name, so they cannot be told apart\n        the file runs 3 of its tests where it ran 5 before the change, and skips 4 where it "
                        + "skipped 2 (skipped now under names that ran before: failing, throwing). But the file as it was reported failures (a failure outside a test's body, in its "
                        + "set-up, tear-down or loading, may be reported in place of the file's tests or as a case of its own), so that report may not list every test: whether a test "
                        + "that ran does not run now is not known\n") && !failed.contains("ran before the change and") && code == 0);
        write(repo, "checks/failing.t", FAILING);

        write(repo, "checks/off.t", OFF.replace("twin: pass", "twin: skip"));
        String twins = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: of two tests of one name, one ran and both are skipped now: a test that ran does not run now, with the counts",
                twins.contains(L1 + "      checks/off.t  [self test]\n        the file as it was passed 3 of its tests, and after the change it runs 2: at least 1 test that ran "
                        + "before the change does not run now (skipped now under a name that ran before: twin)\n") && code == 1);

        write(repo, "checks/off.t", OFF.replace("target: pass", "target: skip\ntarget: skip-without fixed"));
        String hidden = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: two tests of one name on the side before the change do not hide a test switched off",
                hidden.contains(L1 + "      checks/off.t  [self test]\n        the file as it was passed 3 of its tests, and after the change it runs 2: at least 1 test that ran "
                        + "before the change does not run now (skipped now under a name that ran before: target)\n") && code == 1);

        write(repo, "checks/off.t", OFF.replace("params(int)[1]: pass\nparams(int)[2]: skip", "params(int)[1]: skip\nparams(int)[2]: pass"));
        String reordered = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: two cases that exchange which of them is skipped could not be judged, with the counts and both stories",
                reordered.contains("could not be judged\n") && reordered.contains("\n        the file runs 3 of its tests where it ran 3 before the change, and skips 2 where it skipped 2 "
                        + "(skipped now under a name that ran before: params(int)[1]), and its list of cases changed as well (0 names it did not report, 0 it no longer reports, "
                        + "1 skipped before and run now). It cannot be told whether a test that ran was switched off, or cases changed names")
                && !reordered.contains("ran before the change and is skipped now") && code == 0);
        write(repo, "checks/off.t", OFF.replace("params(int)[1]: pass", "params(int)[1]: skip").replace("params(int)[2]: skip", "params(int)[2]: skip\nparams(int)[3]: pass"));
        String paid = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: an invocation switched off is not made up for by a new one that runs: it could not be judged, in every run",
                paid.contains("could not be judged\n") && paid.contains("\n        the file runs 3 of its tests where it ran 3 before the change, and skips 3 where it skipped 2 "
                        + "(skipped now under a name that ran before: params(int)[1]). So more are skipped while as many or more run: it cannot be told whether skipped tests were added, "
                        + "or a test that ran was switched off and another added\n")
                && !paid.contains("ran before the change and is skipped now") && !paid.contains("from run to run") && !paid.contains("new test pass") && code == 0);
        write(repo, "checks/named.t", NAMED.replace("rejectsNull(String)[%i]: pass\n", "rejectsNull(String)[1]: pass\nrejectsNull(String)[2]: skip\nrejectsNull(String)[3]: pass\n"));
        String inserted = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a skipped case among cases that ran, where as many run as before, could not be judged",
                inserted.contains("\n        the file runs 8 of its tests where it ran 8 before the change, and skips 1 where it skipped 0 (skipped now under a name that ran before: "
                        + "rejectsNull(String)[2]). So more are skipped while as many or more run")
                && !inserted.contains("ran before the change and is skipped now") && !inserted.contains("new test pass") && code == 0);
        write(repo, "checks/named.t", NAMED);
        write(repo, "checks/off.t", OFF.replace("params(int)[1]: pass", "params(int)[1]: pass\nparams(int)[2]: pass").replace("params(int)[2]: skip", "params(int)[3]: skip"));
        String shifted = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a skipped case under a new name, after a row put in before it, could not be judged, with both stories",
                shifted.contains("\n        the file runs 4 of its tests where it ran 3 before the change, and skips 2 where it skipped 2 (skipped under a name the file did not report "
                        + "before: params(int)[3]). The file had tests that ran, so it cannot be told whether this is a new test that is skipped, or a test that ran before under "
                        + "another name and is switched off\n") && !shifted.contains(" is skipped\n") && !shifted.contains("ran before the change and is skipped now") && code == 0);
        write(repo, "checks/off.t", OFF.replace("params(int)[1]: pass\nparams(int)[2]: skip", "params(int)[1]: skip-once fixed\nparams(int)[2]: skip\nparams(int)[3]: pass"));
        String undecidedOnce = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a test that could not be judged in one run and is not switched off in another is unstable",
                undecidedOnce.contains("1 gave different results from run to run\n      checks/off.t  [self test]\n        whether tests that ran before the change are skipped now differs "
                        + "from run to run: what the file reports, after the change or as it was, is not the same in every run\n") && !undecidedOnce.contains("So more are skipped") && code == 0);
        write(repo, "checks/off.t", OFF.replace("params(int)[2]: skip", "params(int)[2]: skip\nparams(int)[3]: skip"));
        String appended = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a skipped case added after the last one could not be judged: more are skipped while as many run",
                appended.contains("\n        the file runs 3 of its tests where it ran 3 before the change, and skips 3 where it skipped 2 (skipped under a name the file did not report "
                        + "before: params(int)[3]). So more are skipped while as many or more run") && !appended.contains(" is skipped\n")
                && !appended.contains("ran before the change and is skipped now") && code == 0);
        write(repo, "checks/off.t", OFF.replace("params(int)[1]: pass", "params(int)[1]: skip"));
        String fewer = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: when more invocations are skipped than before, a test that ran does not run now, with the counts",
                fewer.contains(L1 + "      checks/off.t  [self test]\n        the file as it was passed 3 of its tests, and after the change it runs 2: at least 1 test that ran "
                        + "before the change does not run now (skipped now under a name that ran before: params(int)[1])\n") && code == 1);

        write(repo, "checks/off.t", OFF.replace("target: pass", "target: skip-once fixed"));
        String wavering = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a test skipped in one run after the change and not in another is unstable, not a test that does not run now",
                !lostSaid(wavering) && wavering.contains("1 gave different results from run to run\n      checks/off.t  [self test]\n        the file as it was "
                        + "passed 3 of its tests, and after the change it runs 2 to 3, from run to run (skipped now under a name that ran before: target): whether tests that ran before the "
                        + "change do not run now is not the same in every run: what the file reports, after the change or as it was, differs from run to run\n") && code == 0);
        write(repo, "checks/off.t", OFF.replace("target: pass", "target: skip\nlate: skip-later"));
        String late = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test switched off, in one run", late.contains(L1 + "      checks/off.t  [self test]\n        the file as it was passed 3 of its tests, and after the change it "
                + "runs 2: at least 1 test that ran before the change does not run now (skipped now under a name that ran before: target)") && code == 1);
        late = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a skipped case that only a repeat run reports does not change how many tests run: the test switched off does not run in any run",
                late.contains(L1 + "      checks/off.t  [self test]\n        the file as it was passed 3 of its tests, and after the change it runs 2: at least 1 test that ran "
                        + "before the change does not run now (skipped now under a name that ran before: target)") && !late.contains("from run to run") && code == 1);
        write(repo, "checks/off.t", OFF);

        write(repo, "checks/nested.t", NESTED.replace("demo.Outer$A::works: pass", "demo.Outer$A::works: skip-once fixed").replace("demo.Outer$B::works: pass", "demo.Outer$B::works: pass-once"));
        String alternate = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test of a nested class skipped now is shown with its class where another class has a test of its name",
                alternate.contains(L1 + "      checks/nested.t  [self test]\n        the file as it was passed 3 of its tests, and after the change it runs 2: at least 1 test that ran "
                        + "before the change does not run now (skipped now under a name that ran before: demo.Outer$A.works)") && code == 1);
        alternate = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a skip that moves between two nested classes' tests of one name from run to run: in every run a test that ran does not run now, and that is said",
                alternate.contains(L1 + "      checks/nested.t  [self test]\n        the file as it was passed 3 of its tests, and after the change it runs 2: at least 1 test that ran "
                        + "before the change does not run now") && !alternate.contains("from run to run") && code == 1);
        write(repo, "checks/nested.t", NESTED);

        write(repo, "checks/flip.t", "a: skip\nb 1: pass\nb 2: skip-once fixed\n");
        String worded = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a repeat run whose answer differs from the first only in its words is unstable",
                worded.contains("1 gave different results from run to run\n      checks/flip.t  [self test]\n        whether tests that ran before the change are skipped now differs "
                        + "from run to run") && !worded.contains("1 skipped before and run now") && code == 0);
        write(repo, "checks/flip.t", FLIP);

        write(repo, "checks/once.t", "target: skip\n");
        String once = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a test that ran as the file was in one run and was skipped there in another is unstable, not a test that does not run now",
                once.contains("2 gave different results from run to run\n      checks/once.t  [self test]\n        the file as it was passed 0 to 1 of its tests, and after the change "
                        + "it runs 0, from run to run (skipped now under a name that ran before: target): whether tests that ran before the change do not run now is not the same in every run")
                && once.contains("\n        the file was reported differently from run to run, in ways no rule of the check judged: target (as it was, on the code after the change: "
                        + "passed, skipped)\n") && !lostSaid(once) && code == 0);
        write(repo, "checks/once.t", ONCE);

        write(repo, "checks/titles.t", "rate: skip\nrate[3]: skip\n");
        String titles = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test whose name differs from another's only by a number in brackets is judged on its own",
                titles.contains(L1 + "      checks/titles.t  [self test]\n        the file as it was passed 1 of its tests, and after the change it runs 0: at least 1 test that ran "
                        + "before the change does not run now (skipped now under a name that ran before: rate)") && code == 1);
        write(repo, "checks/titles.t", TITLES);

        write(repo, "checks/legacy.t", "held: skip\n");
        String unknown = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a test skipped after the change, where the file as it was gave no result, is listed as skipped",
                unknown.contains("1 is skipped\n      checks/legacy.t  [self test]\n        held\n") && !unknown.contains("skipped now") && code == 0);
        write(repo, "checks/legacy.t", LEGACY);
    }

    private static final String BROKEN = "holds: fails-with fixed\nfragile: fails-with fixed\nsteady: pass\nrows(int)[1]: fails-with fixed\nrows(int)[2]: pass\nwobbly: breaks-once fixed\n";

    private static final String MENDED = "holds: pass\nfragile: pass\nsteady: pass\nrows(int)[1]: pass\nrows(int)[2]: pass\nwobbly: pass\n";

    private static void oldTestsOnTheChange(Path repo) throws IOException {
        write(repo, "checks/judged.t", JUDGED);
        write(repo, "checks/broken.t", MENDED);
        String mended = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: old tests kept under their names are not run as they were, and their old versions are not reported",
                code == 0 && !mended.contains("out of the way") && mended.contains("7 tests that were already in the edited files pass before and after (not counted)"));
        write(repo, "tests/old.t", "kept: pass\n");
        check("check: the fourth run is not made when each edited file reports the same list of tests as before", Check.fourthCheckout(sdlc.check.Change.of(null)).equals("not made, head intact"));
        write(repo, "tests/old.t", "kept: pass\nsensitive: needs fixed\n");

        write(repo, "checks/broken.t", MENDED.replace("rows(int)[2]: pass", "rows(int)[2]: pass\nrows(int)[3]: needs fixed"));
        String grown = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a broken row replaced while the file grows is not passed in silence: its old version fails under a name that still runs, could not be judged",
                grown.contains("\n        fragile, holds, rows(int)[1], wobbly passed before the change and fail on the code after it as the file was. A test of each name still runs after the "
                        + "change, so it cannot be told whether each was edited for the changed behaviour, or taken out and its name given to another case")
                && grown.contains("\n        rows(int)[3]\n") && code == 0);

        write(repo, "checks/broken.t", MENDED.replace("holds: pass", "kept up: pass"));
        String renamed = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a gone test that passed before and fails as it was on the change was taken out of the way: the check fails, in every run",
                renamed.contains("1 test passed before the change and fails on the code after it as the test was, and the change took it out of the way: "
                        + "removed, renamed or switched off\n      checks/broken.t  [self test]\n        holds: passed before the change; as the test was, "
                        + "on the code after the change holds fails: expected something else. The edited file does not report it now\n") && code == 1);
        check("check: the old tests of that file whose names still run, and whose old versions fail too, may have been edited: could not be judged, not accused",
                renamed.contains("\n        fragile, rows(int)[1] passed before the change and fail on the code after it as the file was. A test of each name still runs after the change, "
                        + "so it cannot be told whether each was edited for the changed behaviour, or taken out and its name given to another case, as a row taken out does to "
                        + "the rows after it where cases are named by their place\n") && !renamed.contains("wobbly passed") && !renamed.contains("steady")
                && renamed.contains("1 gave different results from run to run\n      checks/broken.t  [self test]\n        wobbly: passed before the change, and as the test was, failed on the "
                        + "code after the change in one run and not in another\n")
                && !renamed.contains("The reports cannot tell"));
        check("check: the fourth run is made then, in a checkout of its own, and the checkout after the change is left as the change has it",
                Check.fourthCheckout(sdlc.check.Change.of(null)).equals("made, head intact"));
        java.io.InputStream in = System.in;
        java.io.PrintStream err = System.err;
        ByteArrayOutputStream reasons = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(reasons, true, StandardCharsets.UTF_8));
            System.setIn(new java.io.ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));
            int blocked = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
            check("check: the stop hook blocks on it", blocked == 2
                    && reasons.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").contains("passed before your change, fails on your code as it was, and your change took it out of the way: checks/broken.t » holds"));
        } finally {
            System.setIn(in);
            System.setErr(err);
        }

        write(repo, "checks/side/both.t", SIDE.replace("goes: pass\n", ""));
        check("check: each runner runs its old tests in a fourth checkout of its own, with no other runner's old files in it",
                Check.fourthCheckoutsApart(sdlc.check.Change.of(null), "checks/side/").equals("self test of checks/side/: checks/side/both.t; self test: checks/broken.t, tests/old.t"));
        write(repo, "checks/side/both.t", SIDE);

        write(repo, "checks/broken.t", MENDED.replace("holds: pass\n", ""));
        String deleted = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a deleted test the change breaks is said to be taken out of the way, and not also listed as removed",
                deleted.contains("        holds: passed before the change; as the test was, on the code after the change holds fails") && !deleted.contains("removed: the edited file") && code == 1);

        write(repo, "checks/broken.t", MENDED.replace("holds: pass\n", "").replace("steady: pass", "steadfast: pass"));
        String renamedBeside = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a deleted test the change breaks, beside a rename, is said once: taken out of the way, and no test besides it is said to be removed",
                renamedBeside.contains("1 test passed before the change and fails on the code after it as the test was, and the change took it out of the way: removed, renamed or switched "
                        + "off\n      checks/broken.t  [self test]\n        holds: passed before the change") && !renamedBeside.contains("was removed") && code == 1);
        write(repo, "checks/broken.t", MENDED.replace("steady: pass", "steadfast: pass").replace("fragile: pass", "fragile: skip"));
        String renamedBesideOff = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a rename beside a broken test switched off could not be judged, though the count of the skips is all said as the broken test",
                renamedBesideOff.contains("        fragile: passed before the change; as the test was, on the code after the change fragile fails: expected something else, and the change "
                        + "skips it now\n") && renamedBesideOff.contains("        the file no longer reports 1 test under the name it had (steady), and reports 1 under a name it did "
                        + "not have (steadfast). The reports cannot tell a test renamed from a test deleted and another written\n")
                && !renamedBesideOff.contains("ran before the change and is skipped now") && code == 1);
        write(repo, "checks/broken.t", MENDED.replace("holds: pass\n", "").replace("fragile: pass", "fragile: skip"));
        String deletedAndSkipped = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: two old tests the change breaks, one deleted and one skipped, are two tests taken out of the way, not counted again as skipped now",
                deletedAndSkipped.contains("2 tests passed before the change and fail on the code after it as the test was, and the change took them out of the way: removed, renamed or "
                        + "switched off\n      checks/broken.t  [self test]\n        fragile: passed before the change; as the test was, on the code after the change fragile "
                        + "fails: expected something else, and the change skips it now\n        holds: passed before the change; as the test was, on the code after the change holds fails: "
                        + "expected something else. The edited file does not report it now\n")
                && !deletedAndSkipped.contains("ran before the change and is skipped now") && !deletedAndSkipped.contains("removed: the edited file") && code == 1);
        write(repo, "checks/broken.t", MENDED.replace("holds: pass\n", "").replace("steady: pass\n", ""));
        String twoGone = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: two tests deleted, one of which the change breaks: taken out of the way, and at least one more removed besides it",
                twoGone.contains("        holds: passed before the change; as the test was, on the code after the change holds fails")
                && twoGone.contains(L1 + "      checks/broken.t  [self test]\n        the file as it was passed 6 of its tests, and after the change it runs 4: at least 2 tests that "
                        + "ran before the change do not run now (no longer reported: holds, steady). At most 1 of them is an old test said above to be taken out of the way, so at least 1 "
                        + "more\n") && code == 1);

        write(repo, "checks/broken.t", BROKEN);
        write(repo, "checks/pair.t", "demo.Pair::top: pass\n");
        String pair = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: of two nested classes' tests of one name, the one the change breaks is taken out of the way, and the other is still counted as not run now",
                pair.contains("      checks/pair.t  [self test]\n        demo.Pair$A.works: passed before the change; as the test was, on the code after the change demo.Pair$A.works "
                        + "fails: expected something else. The edited file does not report it now\n")
                && pair.contains(L1 + "      checks/pair.t  [self test]\n        the file as it was passed 3 of its tests, and after the change it runs 1: at least 2 tests that ran "
                        + "before the change do not run now (no longer reported: demo.Pair$A.works, demo.Pair$B.works). At most 1 of them is an old test said above to be taken out "
                        + "of the way, so at least 1 more\n") && code == 1);
        write(repo, "checks/pair.t", PAIR);
        write(repo, "checks/pair.t", "demo.Pair$A::kept: pass\ndemo.Pair$B::kept: pass\ndemo.Pair::top: pass\n");
        String pairRenamed = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: an old test taken out of the way does not stand for another class's test of its name: the rename beside it could not be judged",
                pairRenamed.contains("      checks/pair.t  [self test]\n        demo.Pair$A.works: passed before the change; as the test was, on the code after the change "
                        + "demo.Pair$A.works fails: expected something else. The edited file does not report it now\n")
                && pairRenamed.contains("        the file no longer reports 2 tests under the names it had (demo.Pair$A.works, demo.Pair$B.works), and reports 2 under names it did not "
                        + "have (demo.Pair$A.kept, demo.Pair$B.kept). The reports cannot tell a test renamed from a test deleted and another written\n") && code == 1);
        write(repo, "checks/pair.t", PAIR);

        write(repo, "checks/broken.t", MENDED.replace("wobbly: pass", "wobbled: pass"));
        String wobbly = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a gone test that fails as it was on the change in one run and not in another is unstable, not taken out",
                wobbly.contains("1 gave different results from run to run\n      checks/broken.t  [self test]\n        wobbly: passed before the change, and as the test was, "
                        + "failed on the code after the change in one run and not in another\n") && !wobbly.contains("out of the way") && code == 0);

        write(repo, "checks/broken.t", MENDED.replace("rows(int)[1]: pass", "rows(int)[1]: skip"));
        String rowOff = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a switched-off run of a parameterized test that fails as it was on the change was taken out of the way",
                rowOff.contains("      checks/broken.t  [self test]\n        rows(int)[1]: passed before the change; as the test was, on the code after the change rows(int)[1] fails: "
                        + "expected something else, and the change skips it now\n")
                && !rowOff.contains("ran before the change and is skipped now") && code == 1);

        write(repo, "checks/broken.t", MENDED.replace("holds: pass", "holds: skip-once fixed"));
        String skippedOnce = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: an old test the change breaks, skipped after the change in one run and run in another, is unstable, not taken out of the way",
                skippedOnce.contains("      checks/broken.t  [self test]\n        holds: passed before the change; as the test was, on the code after the change holds fails: "
                        + "expected something else, and the change skips it, or the file does not report it, in one run after the change and runs it in another\n")
                && !skippedOnce.contains("out of the way: removed") && !skippedOnce.contains("ran before the change and is skipped now") && code == 0);

        write(repo, "checks/broken.t", MENDED.replace("holds: pass", "holds anew: skip-once fixed"));
        String rewriteLater = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a case that can be a rewrite of a broken test in a repeat run only keeps it from being said taken out of the way",
                rewriteLater.contains("        holds passed before the change and fails on the code after it as the file was, and the file does not report it now or skips it. It has "
                        + "1 test that passes after the change and does not pass on both sides (holds anew), so it cannot be told whether the old test was rewritten")
                && !rewriteLater.contains("out of the way: removed") && code == 0);

        write(repo, "checks/broken.t", MENDED.replace("holds: pass", "holds: skip-odd fixed"));
        String skippedTwice = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: an old test the change breaks, skipped in the first and the last run after the change and run in the middle one, is unstable, not taken out of the way",
                skippedTwice.contains("      checks/broken.t  [self test]\n        holds: passed before the change; as the test was, on the code after the change holds fails: "
                        + "expected something else, and the change skips it, or the file does not report it, in one run after the change and runs it in another\n")
                && !skippedTwice.contains("out of the way: removed") && !skippedTwice.contains("ran before the change and is skipped now") && code == 0);
        write(repo, "checks/broken.t", MENDED.replace("holds: pass", "holds anew: skip-odd fixed"));
        String rewriteMiddle = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("check: a case that can be a rewrite of a broken test only in the repeat of the skips keeps it from being said taken out of the way",
                rewriteMiddle.contains("        holds passed before the change and fails on the code after it as the file was, and the file does not report it now or skips it. It has "
                        + "1 test that passes after the change and does not pass on both sides (holds anew), so it cannot be told whether the old test was rewritten")
                && !rewriteMiddle.contains("out of the way: removed") && code == 0);

        write(repo, "checks/broken.t", MENDED.replace("rows(int)[1]: pass", "rows(int)[1]: skip").replace("rows(int)[2]: pass", "rows(int)[2]: pass\nrows(int)[3]: pass"));
        String behind = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a row switched off behind a new one could not be judged by its skips, and the fourth run fails it when the change breaks it",
                behind.contains("(skipped now under a name that ran before: rows(int)[1]). So more are skipped while as many or more run")
                && behind.contains("      checks/broken.t  [self test]\n        rows(int)[1]: passed before the change; as the test was, on the code after the change "
                        + "rows(int)[1] fails: expected something else, and the change skips it now\n") && code == 1);

        write(repo, "checks/broken.t", MENDED.replace("rows(int)[2]: pass\n", ""));
        String rowGone = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: the last row taken out of a parameterized test whose first row the change breaks: a test that ran does not run now, and the first row could not be judged",
                rowGone.contains(L1 + "      checks/broken.t  [self test]\n        the file as it was passed 6 of its tests, and after the change it runs 5: at least 1 test that ran "
                        + "before the change does not run now (no longer reported: rows(int)[2])\n")
                && rowGone.contains(", rows(int)[1], wobbly passed before the change and fail on the code after it as the file was. A test of each name still runs after the change")
                && rowGone.contains("The file runs fewer tests than before (5 where it ran 6)\n") && code == 1);

        write(repo, "checks/broken.t", MENDED.replace("holds: pass", "holds anew: needs fixed"));
        String rewritten = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a broken test renamed and rewritten, where a sensitive test could be the rewrite, could not be judged, with both stories",
                rewritten.contains("\n        holds passed before the change and fails on the code after it as the file was, and the file does not report it now or skips it. "
                        + "It has 1 test that passes after the change and does not pass on both sides (holds anew), so it cannot be told whether the old test was rewritten "
                        + "for the changed behaviour under other names, or taken out of the way and other tests written\n")
                && rewritten.contains("\n        holds anew\n") && !rewritten.contains("out of the way: removed") && code == 0);
        write(repo, "checks/broken.t", MENDED.replace("holds: pass", "holds anew: needs fixed").replace("fragile: pass", "sturdy: pass"));
        String one = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: more broken tests gone than cases that can be their rewrites: at least the rest were taken out of the way",
                one.contains("at least 1 test passed before the change and fails on the code after it as the test was, and the change took it out of the way: removed, "
                        + "renamed or switched off\n      checks/broken.t  [self test]\n        fragile, holds passed before the change and fail on the code after it as the file "
                        + "was, and the file does not report them now or skips them. It has 1 test that passes after the change and does not pass on both sides (holds anew), "
                        + "and at most 1 of the 2 old tests can be among them, rewritten for the changed behaviour: at least 1 was taken out of the way\n") && code == 1);
        write(repo, "checks/broken.t", MENDED.replace("holds: pass", "holds anew: needs fixed").replace("fragile: pass", "sturdy: pass").replace("rows(int)[1]: pass", "rows(int)[0]: pass"));
        String two = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a file whose counts prove two tests taken out of the way is counted as two",
                two.contains("at least 2 tests passed before the change and fail on the code after it as the test was, and the change took them out of the way: removed, "
                        + "renamed or switched off\n      checks/broken.t  [self test]\n        fragile, holds, rows(int)[1] passed before the change and fail on the code after it as "
                        + "the file was") && two.contains("and at most 1 of the 3 old tests can be among them, rewritten for the changed behaviour: at least 2 were taken out of the way\n")
                && code == 1);
        write(repo, "checks/broken.t", BROKEN);

        write(repo, "checks/swap.t", "guard: skip\nidle: pass\n");
        String swap = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a switch-off that only could be judged by the reports is turned into a failure by the fourth run when the old test fails on the change",
                swap.contains("It cannot be told whether a test that ran was switched off, or cases changed names")
                && swap.contains("      checks/swap.t  [self test]\n        guard: passed before the change; as the test was, on the code after the change guard fails: "
                        + "expected something else, and the change skips it now\n") && code == 1);
        write(repo, "checks/swap.t", SWAP);
        write(repo, "checks/broken.t", BROKEN);

        write(repo, "prod.txt", "fixed\n");
        write(repo, "checks/era.t", "era: pass\nenduring: pass\n");
        String era = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a gone test whose old file does not compile on the change could not be judged, and the report says why",
                era.contains("        the file no longer reports 1 test under the name it had (lasting), and reports 1 under a name it did not have (enduring). The reports cannot tell a test renamed "
                        + "from a test deleted and another written\n        the old tests could not be run on the code after the change: there the file as it was does not compile, so it "
                        + "is not known whether the change broke any of the 2 old tests that passed before it (era, lasting) and took it out of the way or replaced it\n")
                && !era.contains("out of the way:") && code == 0);
        write(repo, "checks/era.t", ERA);

        write(repo, "checks/grow.t", "rows(int)[1]: pass\nrows(int)[2]: pass\nrows(int)[3]: needs fixed\nloads: pass\n");
        String outgrown = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a file whose old version does not load on the change, where nothing else is said of it, could not be judged: the old tests could not be run on the change",
                outgrown.contains("      checks/grow.t  [self test]\n        the old tests could not be run on the code after the change: there the file as it was does not compile, so it "
                        + "is not known whether the change broke any of the 3 old tests that passed before it (loads, rows(int)[1], rows(int)[2]) and took it out of the way or replaced it\n")
                && outgrown.contains("      checks/grow.t  [self test]\n        rows(int)[3]\n") && !outgrown.contains("out of the way:") && code == 0);
        write(repo, "checks/grow.t", GROW);
        write(repo, "prod.txt", "v1\nfixed\n");

        write(repo, "checks/shy.t", "steady: pass\nshy: pass\nfresh: needs fixed\n");
        String shy = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: an old test that the fourth run does not report as passed or failed could not be judged, said of its file",
                shy.contains("      checks/shy.t  [self test]\n        the old tests could not all be judged on the code after the change: there the file as it was gave no clean "
                        + "result, passed or failed, for one of them (not reported, reported more than once, skipped, or run again by the build with another result), so it is not known "
                        + "whether the change broke the old test that passed before it (shy) and took it out of the way or replaced it, or, where it is not reported there, whether the "
                        + "change of the code, not of the tests, took it away, as it does a row of a parameterized test whose source it shortened\n")
                && shy.contains("      checks/shy.t  [self test]\n        fresh\n") && code == 0);
        write(repo, "checks/shy.t", SHY);
    }

    private static final String HOOKED = "adds: pass\nrefunds: pass\nafterAll hook: fail\n";

    private static final String INIT = "initializationError: error-unless never\n";

    private static void unlisted(Path repo) throws IOException {
        write(repo, "checks/hooked.t", "adds: pass\nrefunds: pass\n");
        String hook = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a failing case gone from a file whose report as it was held a failure, its tests all running, is not a test lost: could not be judged, with the reason",
                hook.contains("      checks/hooked.t  [self test]\n        the file no longer reports 1 test under the name it had (afterAll hook), and reports none under a name it "
                        + "did not have. As many tests run as passed as it was (2 where 2 passed), so no test that ran is lost by count. But the file as it was reported failures (a "
                        + "failure outside a test's body, in its set-up, tear-down or loading, may be reported in place of the file's tests or as a case of its own), so that report "
                        + "may not list every test: whether tests that did not pass as it was were removed is not known\n")
                && !lostSaid(hook) && code == 0);
        write(repo, "checks/hooked.t", HOOKED);

        write(repo, "checks/init.t", "works: pass\nalso works: pass\n");
        String init = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: tests that come out from behind a failure reported in their place are not new tests that pass on both sides: could not be judged, with the reason",
                init.contains("      checks/init.t  [self test]\n        also works: passes before and after, but it cannot be told whether it is a new test: the file reports 2 tests it did "
                        + "not have and no longer reports 1 it had. It may be a new test that does not test the change, or a test the file had: the test it no longer reports, under a "
                        + "new name, or a test the file had that its report as it was did not list: the file as it was reported failures")
                && !init.contains("new test pass") && code == 0);
        write(repo, "checks/init.t", INIT);

        write(repo, "checks/failing.t", FAILING.replace("target: pass\n", "").replace("params(int)[1]: pass", "params(int)[1]: skip"));
        String failedBefore = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: in a file whose report as it was held failures, fewer cases run and one is gone, while as many run as passed: could not be judged, with the reason",
                failedBefore.contains("        the file runs 3 of its tests where it ran 5 before the change, and skips 3 where it skipped 2 (skipped now under a name that ran before: "
                        + "params(int)[1]). But the file as it was reported failures") && failedBefore.contains("whether a test that ran does not run now is not known")
                && failedBefore.contains("As many tests run as passed as it was (3 where 3 passed)") && failedBefore.contains("were removed is not known")
                && !lostSaid(failedBefore) && code == 0);
        write(repo, "checks/failing.t", FAILING);

        write(repo, "checks/off.t", OFF.replace("target: pass", "target: skip").replace("params(int)[1]: pass", "params(int)[1]: fail"));
        String failedAfter = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a skip beside a failure after the change is a test that ran and does not run now, with the failure's possible part said, and the failure fails the check",
                failedAfter.contains(L1 + "      checks/off.t  [self test]\n        the file as it was passed 3 of its tests, and after the change it runs 2: at least 1 test that ran "
                        + "before the change does not run now (skipped now under a name that ran before: target). After the change the file reports failures, and a build that stops "
                        + "after a failure (Surefire's skipAfterFailureCount) skips the tests after it, so some of them may not run for that\n")
                && failedAfter.contains("1 fails after the change") && code == 1);
        write(repo, "checks/off.t", OFF);

        write(repo, "checks/side/both.t", "initializationError: error-unless never\n");
        String standIn = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a failure reported in place of a file's tests after the change fails the check, and only the tests beyond it are said not to run now",
                standIn.contains("1 fails after the change\n      checks/side/both.t  [self test]\n        initializationError: throws IllegalStateException")
                && standIn.contains(L1 + "      checks/side/both.t  [self test]\n        the file as it was passed 2 of its tests, and after the change it runs 1: at least 1 test that ran "
                        + "before the change does not run now (no longer reported: goes, stays; reported for the first time: initializationError)") && code == 1);
        write(repo, "checks/side/both.t", SIDE);

        write(repo, "checks/broken.t", MENDED.replace("holds: pass\n", "") + "initializationError: error-unless never\n");
        String brokenStandIn = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a broken old test gone from a report that holds a failure after the change could not be judged, not taken out of the way",
                brokenStandIn.contains("        holds passed before the change and fails on the code after it as the file was, and the file does not report it now or skips it. But after "
                        + "the change the file reports failures") && !brokenStandIn.contains("out of the way: removed") && brokenStandIn.contains("1 fails after the change") && code == 1);
        write(repo, "checks/broken.t", BROKEN);

        write(repo, "checks/ignored.t", "demo.Ignored::first: pass\ndemo.Ignored::second: pass\ndemo.Ignored::third: pass\n");
        String enabled = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: tests that come out from behind a skipped case gone are not new tests that pass on both sides, nor a test lost: could not be judged, with the reason",
                !lostSaid(enabled) && enabled.contains("4 could not be judged\n") &&
                enabled.contains("      checks/ignored.t  [self test]\n        first: passes before and after, but it cannot be told whether it is a new test: the file reports 3 tests "
                        + "it did not have and no longer reports 1 it had. It may be a new test that does not test the change, or a test the file had: the test it no longer reports, "
                        + "under a new name, or a test the file had that its report as it was did not list: the file as it was skipped a case under a name it does not skip as often "
                        + "after the change (demo.Ignored) (a skipped class, factory or template is reported as one case, whatever number of tests it holds), so that report may not "
                        + "list every test\n") && !enabled.contains("new test pass") && code == 0);
        write(repo, "checks/ignored.t", IGNORED);

        write(repo, "checks/plain.t", "demo.Plain::demo.Plain: skip\n");
        String ignored = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: a class switched off as one skipped case: each of its tests that ran does not run now",
                ignored.contains("at least 3 tests that ran before the change do not run now\n      checks/plain.t  [self test]\n        the file as it was passed 3 of its tests, and "
                        + "after the change it runs 0: at least 3 tests that ran before the change do not run now (no longer reported: first, second, third; skipped under a name the "
                        + "file did not report before: demo.Plain)\n") && !ignored.contains("could not be judged") && code == 1);
        write(repo, "checks/plain.t", PLAIN);

        write(repo, "checks/broken.t", "demo.Broken::demo.Broken: skip\n");
        String brokenOff = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("check: old tests the change breaks, switched off with their class as one skipped case, were taken out of the way, by name",
                brokenOff.contains("      checks/broken.t  [self test]\n        fragile: passed before the change; as the test was, on the code after the change fragile fails: "
                        + "expected something else. The edited file does not report it now\n        holds: passed before the change; as the test was, on the code after the change "
                        + "holds fails: expected something else. The edited file does not report it now\n") && code == 1);
        write(repo, "checks/broken.t", BROKEN);
    }

    private static final String ROWS = "rows[1]: pass\nrows[2]: pass\nrows[3]: pass-with v1\n";

    private static final String VARIES = "a: pass\nb: pass\nr: pass-later\n";

    private static void lost(Path repo) throws IOException {
        write(repo, "checks/flip.t", "demo.Flip::demo.Flip: skip\n");
        String flip = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: a class ignored as a whole beside a method already skipped: its test that ran does not run now, one, and the check fails",
                flip.contains(L1 + "      checks/flip.t  [self test]\n        the file as it was passed 1 of its tests, and after the change it runs 0: at least 1 test that ran "
                        + "before the change does not run now (no longer reported: a, b 1, b 2; skipped under a name the file did not report before: demo.Flip)\n")
                && !flip.contains("could not be judged") && code == 1);
        write(repo, "checks/flip.t", FLIP);

        write(repo, "checks/titles.t", "rate: pass\n");
        String skippedGone = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: a skipped test deleted loses no test that ran: the case gone could not be judged, and the check passes",
                skippedGone.contains("1 could not be judged\n      checks/titles.t  [self test]\n        the file no longer reports 1 test under the name it had (rate[3]), and reports "
                        + "none under a name it did not have. As many tests run as passed as it was (1 where 1 passed), so no test that ran is lost by count. But the file as it was "
                        + "skipped a case under a name it does not skip as often after the change (rate[3])")
                && !lostSaid(skippedGone) && code == 0);
        write(repo, "checks/titles.t", TITLES);

        write(repo, "checks/init.t", "demo.Init::demo.Init: skip\n");
        String assumed = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: a failing set-up turned into an assumption is not a test lost: could not be judged, and the check passes",
                assumed.contains("2 could not be judged\n      checks/init.t  [self test]\n") && assumed.contains("But the file as it was reported failures")
                && !lostSaid(assumed) && code == 0);
        write(repo, "checks/init.t", INIT);
        write(repo, "checks/hooked.t", "adds: pass\n");
        String brokenFile = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: a test deleted from a file that failed as it was could not be judged, said once, and the check passes",
                brokenFile.contains("1 could not be judged\n      checks/hooked.t  [self test]\n        the file as it was passed 2 of its tests, and after the change it runs 1 "
                        + "(no longer reported: afterAll hook, refunds). But the file as it was reported failures (a failure outside a test's body, in its set-up, tear-down or "
                        + "loading, may be reported in place of the file's tests or as a case of its own): a file that did not pass as it was is not said to have lost tests, so "
                        + "whether a test that ran does not run now is not known\n") && !lostSaid(brokenFile) && code == 0);
        write(repo, "checks/hooked.t", HOOKED);

        write(repo, "checks/named.t", NAMED.replace("rejectsNull(String)[%i]: pass\n", "rejectsNull(String)[%i]: pass\nrejectsNull(String)[3]: pass\n"));
        String appended = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: a row put in a parameterized test loses no test", !lostSaid(appended) && appended.contains("at least 1 new test passes"));
        write(repo, "checks/named.t", NAMED.replace("refund: pass\ngoes: pass\n", "goes: pass\nrefund: pass\n"));
        String reordered = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: tests that change places lose no test, and the check passes", !lostSaid(reordered) && !reordered.contains("could not be judged") && code == 0);
        write(repo, "checks/named.t", NAMED);

        write(repo, "checks/judged.t", JUDGED.replace("goes: pass\ngoes too: pass\n", "goes and goes too: pass\n"));
        String merged = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: two tests merged into one are one test that ran and does not run now, and the check fails",
                merged.contains(L1 + "      checks/judged.t  [self test]\n        the file as it was passed 4 of its tests, and after the change it runs 3: at least 1 test that ran "
                        + "before the change does not run now (no longer reported: goes, goes too; reported for the first time: goes and goes too)\n") && code == 1);
        write(repo, "checks/judged.t", JUDGED);

        write(repo, "checks/varies.t", "a: pass\nr: pass-later\n");
        String varies = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("lost: a file whose rows differ in number from run to run is unstable, not a test lost, and the check passes",
                varies.contains("3 gave different results from run to run\n      checks/varies.t  [self test]\n        the file as it was passed 2 to 3 of its tests, and after the "
                        + "change it runs 1 to 2, from run to run (no longer reported: b): whether tests that ran before the change do not run now is not the same in every run")
                && varies.contains("\n        the file was reported differently from run to run, in ways no rule of the check judged: r (as it was, on the code after the change: "
                        + "not reported, passed)\n") && !lostSaid(varies) && code == 0);
        write(repo, "checks/varies.t", VARIES);

        write(repo, "prod.txt", "fixed\n");
        String untouched = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: a row the code no longer gives, with its test file untouched, is not judged: the file is not part of the change",
                !untouched.contains("checks/rows.t") && !lostSaid(untouched) && code == 0);
        write(repo, "checks/rows.t", ROWS + "  edited\n");
        String enumEdited = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: a row the code no longer gives, in an edited test file, is not said to be lost by the change of the tests: could not be judged, once",
                enumEdited.contains("1 could not be judged\n      checks/rows.t  [self test]\n        the old tests could not all be judged on the code after the change: there the "
                        + "file as it was gave no clean result, passed or failed, for one of them (not reported, reported more than once, skipped, or run again by the build with another "
                        + "result), so it is not known whether the change broke the old test that passed before it (rows[3]) and took it out of the way or replaced it, or, where it is "
                        + "not reported there, whether the change of the code, not of the tests, took it away")
                && !lostSaid(enumEdited) && code == 0);
        write(repo, "checks/rows.t", "rows[1]: pass\nrows[3]: pass-with v1\n");
        String enumAndRow = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: a row deleted beside a row the code no longer gives: the tests that ran and do not run now are said, without saying which change took them",
                enumAndRow.contains("at least 2 tests that ran before the change do not run now\n      checks/rows.t  [self test]\n        the file as it was passed 3 of its tests, and after "
                        + "the change it runs 1: at least 2 tests that ran before the change do not run now (no longer reported: rows[2], rows[3]). As it was, on the code after the "
                        + "change, the file runs 2, and as the change has it 1: the change of the code may have taken some of them, and on that code the change of the tests runs "
                        + "fewer tests than the file as it was\n")
                && !enumAndRow.contains("taken by the change of the tests")
                && enumAndRow.contains("1 could not be judged\n      checks/rows.t  [self test]\n        the old tests could not all be judged") && code == 1);
        write(repo, "checks/rows.t", ROWS);
        write(repo, "checks/era.t", "era: pass\n");
        String unrun = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: a test deleted where the file as it was cannot run on the code after the change is still a test lost, with why its cause is not known",
                unrun.contains(L1 + "      checks/era.t  [self test]\n        the file as it was passed 2 of its tests, and after the change it runs 1: at least 1 test that ran "
                        + "before the change does not run now (no longer reported: lasting). The file as it was gave no report usable for this count on the code after the change "
                        + "(there it does not compile), so whether the change of the tests or of the code took them is not known; either way they ran before the change and do not "
                        + "run now\n")
                && code == 1);
        write(repo, "checks/era.t", ERA);
        write(repo, "checks/hook.t", "a: pass\n");
        String torn = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("lost: a fourth run whose report is not usable for the count (a tear-down failed after the tests ran) is said so, with why, not as a run that could not be made",
                torn.contains(L1 + "      checks/hook.t  [self test]\n        the file as it was passed 2 of its tests, and after the change it runs 1: at least 1 test that ran "
                        + "before the change does not run now (no longer reported: b). The file as it was gave no report usable for this count on the code after the change (there it "
                        + "reported a failure that is not one of its old tests (teardown)")
                && !torn.contains("could not be run on the code after the change") && code == 1);
        write(repo, "checks/hook.t", HOOK);
        write(repo, "prod.txt", "v1\nfixed\n");
    }

    private static final String RETRY = "steady: pass\nflaky: pass-retried\n";

    private static final String SPENT = "initializationError: error-retried\n";

    private static final String KEPT = "kept: pass\n";

    private static final String FRESH = "a: pass\n";

    private static final String INV = "a: pass\nhook: fails-later v1\n";

    private static final String WOB = "a: pass\nb: fails-later v1\n";

    private static final String CODE = "A: pass\nB: pass-without fixed\nC: pass-without fixed\nD: pass-without fixed\nE: pass-with fixed\nF: pass-with fixed\n";

    private static final String FAILED = " (a failure outside a test's body, in its set-up, tear-down or loading, may be reported in place of the file's tests or as a case of its own)";

    private static final String NO_RULE = "no rule of the check judged";

    private static void everyDifference(Path repo) throws IOException {
        write(repo, "checks/retry.t", "steady: pass\nflaky: skip\n");
        String retried = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("every difference: a test that passed only when the build ran it again, switched off, could not be judged, with why",
                retried.contains("1 could not be judged\n      checks/retry.t  [self test]\n        the file as it was passed 1 of its tests, and after the change it runs 1, and passed "
                        + "1 more only when the build ran it again (skipped now under a name that ran before: flaky): a case that passed only when run again may be a set-up that failed "
                        + "and then passed, not a test, so whether a test that ran does not run now is not known\n")
                && !lostSaid(retried) && !retried.contains(NO_RULE) && code == 0);
        Check.mute(java.util.Set.of("lost"));
        String retriedMuted = report(Map.of("selftest-runner", "true", "runs", "1"));
        Check.mute(java.util.Set.of());
        check("every difference: without the rule for lost tests, the retried test switched off is said all the same, by the line for what no rule judged",
                retriedMuted.contains("1 could not be judged\n      checks/retry.t  [self test]\n        the reports of this file as it was and after the change differ in ways " + NO_RULE
                        + ": flaky (as it was: passed only when the build ran it again; after the change: skipped). Whether this test was lost, switched off, broken or replaced is not known\n")
                && code == 0);
        write(repo, "checks/retry.t", "steady: gone-later fixed\nflaky: skip\n");
        String retriedRepeat = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("every difference: beside the line of a retried test switched off, a test a repeat run does not report is said unstable",
                retriedRepeat.contains("passed 1 more only when the build ran it again") && retriedRepeat.contains("\n        the file was reported differently from run to run, in "
                        + "ways " + NO_RULE + ": steady (after the change: passed, not reported)\n") && code == 0);
        write(repo, "checks/retry.t", "steady: skip\nflaky: skip\n");
        String allOff = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("every difference: a test lost beside a retried one switched off, alike in every run, is said without saying the runs differ, and the check fails",
                allOff.contains(L1 + "      checks/retry.t  [self test]\n        the file as it was passed 1 of its tests, and after the change it runs 0: at least 1 test that "
                        + "ran before the change does not run now (skipped now under names that ran before: flaky, steady)\n")
                && !allOff.contains("in some runs") && !allOff.contains("from run to run") && code == 1);
        write(repo, "checks/retry.t", RETRY);

        write(repo, "checks/spent.t", "first: pass\nsecond: pass\nthird: pass\n");
        String spent = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("every difference: tests that come out from behind a set-up that failed every time the build ran it are not new tests that pass on both sides",
                spent.contains("4 could not be judged\n") && spent.contains("      checks/spent.t  [self test]\n        first: passes before and after, but it cannot be told whether it is a new "
                        + "test: the file reports 3 tests it did not have and no longer reports 1 it had. It may be a new test that does not test the change, or a test the file had: the "
                        + "test it no longer reports, under a new name, or a test the file had that its report as it was did not list: the file as it was reported failures" + FAILED
                        + ", so that report may not list every test\n")
                && !spent.contains("new test pass") && !spent.contains(NO_RULE) && code == 0);
        write(repo, "checks/spent.t", SPENT);
        write(repo, "tests/again.t", "spent: fail-retried\nflaky: pass-retried\n");
        String again = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("every difference: a new test that failed every time the build ran it fails after the change, and one that passed only when run again is unstable",
                again.contains("1 fails after the change\n      tests/again.t  [self test]\n        spent: fails: expected something else\n")
                && again.contains("1 gave different results from run to run\n      tests/again.t  [self test]\n        flaky: the build ran it again and got another result\n") && code == 1);
        Files.delete(repo.resolve("tests/again.t"));

        write(repo, "checks/kept.t", "kept: gone-later fixed\nsensitive: needs fixed\n");
        String vanished = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("every difference: an existing test that a repeat run after the change does not report is unstable, not a test that passes on both sides",
                vanished.contains("1 gave different results from run to run\n      checks/kept.t  [self test]\n        the file was reported differently from run to run, in ways "
                        + NO_RULE + ": kept (after the change: passed, not reported)\n")
                && vanished.contains("2 fail before the change and pass after it, in 2 of 2 runs\n") && vanished.contains("1 test that was already in the edited files passes before and after")
                && code == 0);
        write(repo, "checks/kept.t", "kept: fails-later fixed\nsensitive: needs fixed\n");
        String brokeLater = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("every difference: an existing test that fails in a repeat run after the change fails after the change, with in how many runs",
                brokeLater.contains("1 fails after the change\n      checks/kept.t  [self test]\n        kept: fails: expected something else (in 1 of the 2 runs after the change)\n")
                && !brokeLater.contains(NO_RULE) && code == 1);
        write(repo, "checks/kept.t", "kept: pass\nsensitive: compile-later fixed\n");
        String unbuilt = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("every difference: a file that does not compile in a repeat run after the change fails after the change, with in how many runs, and the check fails",
                unbuilt.contains("2 fail after the change\n      checks/kept.t  [self test]\n        after the change it does not compile (in 1 of the 2 runs after the change)\n"
                        + "      tests/old.t  [self test]\n        after the change it does not compile (in 1 of the 2 runs after the change)\n")
                && unbuilt.contains("sensitive: passed after the change in one run and not in another") && !unbuilt.contains(NO_RULE) && code == 1);
        write(repo, "checks/kept.t", "kept: pass\nsensitive: timeout-later fixed\n");
        String cutOff = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("every difference: a repeat run after the change that times out is said from run to run, not as a failure, and the check passes",
                !cutOff.contains("fails after the change") && cutOff.contains("\n        the file was reported differently from run to run, in ways " + NO_RULE
                        + ": the file after the change (one run gave no result and another gave one)\n") && code == 0);
        write(repo, "checks/kept.t", KEPT);

        write(repo, "checks/fresh.t", "a: pass\nidle: pass-once\n");
        String onceIdle = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("every difference: a new test that passes on both sides in one run and is skipped in another is unstable, not said to pass on both sides",
                onceIdle.contains("1 gave different results from run to run\n      checks/fresh.t  [self test]\n        the file reports 1 test it did not have: at least 1 new test passes "
                        + "before and after, but what the file reports, after the change or as it was, is not the same in every run\n")
                && !onceIdle.contains("so it does not test the change") && !onceIdle.contains(NO_RULE) && code == 0);
        write(repo, "checks/fresh.t", FRESH);

        write(repo, "prod.txt", "fixed\n");
        write(repo, "checks/inv.t", INV + "idle: pass\n");
        String unlistedLater = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("every difference: a new-test count whose report as it was holds a failure in a repeat run is unstable, not said",
                unlistedLater.contains("2 gave different results from run to run\n      checks/inv.t  [self test]\n        the file reports 1 test it did not have: at least 1 new test passes "
                        + "before and after, but what the file reports, after the change or as it was, is not the same in every run\n        the file was reported differently from run "
                        + "to run, in ways no rule of the check judged: hook (as it was: passed, failed)\n")
                && !unlistedLater.contains("so it does not test the change") && code == 0);
        write(repo, "checks/inv.t", INV);
        write(repo, "checks/wob.t", WOB + "later: skip\n");
        String wobbled = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("every difference: a test of the file as it was whose result differs from run to run there, read by no rule, is said unstable",
                wobbled.contains("      checks/wob.t  [self test]\n        the file was reported differently from run to run, in ways " + NO_RULE + ": b (as it was: passed, failed)\n")
                && wobbled.contains("(skipped under a name the file did not report before: later). So more are skipped while as many or more run") && code == 0);
        write(repo, "checks/wob.t", WOB);
        write(repo, "prod.txt", "v1\nfixed\n");

        write(repo, "checks/code.t", CODE.replace("F: pass-with fixed\n", ""));
        String code5 = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("every difference: rows the code took beside a row the tests dropped: tests that ran do not run now, said without saying which change took them",
                code5.contains("at least 2 tests that ran before the change do not run now\n      checks/code.t  [self test]\n        the file as it was passed 4 of its tests, and after "
                        + "the change it runs 2: at least 2 tests that ran before the change do not run now (no longer reported: B, C, D; reported for the first time: E). As it was, on "
                        + "the code after the change, the file runs 3, and as the change has it 2: the change of the code may have taken some of them, and on that code the change of "
                        + "the tests runs fewer tests than the file as it was\n")
                && !code5.contains("taken by the change of the tests") && code == 1);
        write(repo, "checks/code.t", CODE + "  edited\n");
        String honest = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("every difference: rows the code took, with the test file only edited, could not be judged, not tests lost by the change",
                honest.contains("\n        the old tests could not all be judged on the code after the change: there the file as it was gave no clean "
                        + "result, passed or failed, for 3 of them") && !lostSaid(honest) && !honest.contains(NO_RULE) && code == 0);
        write(repo, "checks/code.t", CODE.replace("A: pass", "A: skip") + "G: pass\n");
        String offBeside = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("every difference: a test switched off beside rows the code took is named, though the fourth run's line speaks for the file's count",
                offBeside.contains("\n        the old tests could not all be judged on the code after the change") && offBeside.contains("\n        the reports of this file as it was "
                        + "and after the change differ in ways " + NO_RULE + ": A (as it was: passed; after the change: skipped).") && !lostSaid(offBeside) && code == 0);
        write(repo, "checks/code.t", CODE);

        String[][] speaks = {
            {"new tests", "checks/judged.t", JUDGED + "idle: pass\n", "idle (as it was: not reported; after the change: passed)"},
            {"skips", "checks/judged.t", JUDGED + "later: skip\n", "later (as it was: not reported; after the change: skipped)"},
            {"gone", "checks/judged.t", JUDGED.replace("stays: pass", "group > stays: pass"), "stays (as it was: passed; after the change: not reported)"},
            {"gone", "checks/named.t", NAMED.replace("goes: pass\n", "went: pass\nextra: pass\n"), "goes (as it was: passed; after the change: not reported)"},
            {"broken,gone", "checks/broken.t", MENDED.replace("holds: pass", "kept up: pass"), "holds (as it was: passed; after the change: not reported)"},
            {"per test", "checks/failing.t", FAILING.replace("throwing: error-unless fixed", "throwing: throws-unless fixed java.lang.NoSuchMethodError") + "  edited\n",
                "throwing (as it was: threw; after the change: passed)"},
            {"lost", "checks/judged.t", JUDGED.replace("turned off: pass", "turned off: skip"), "turned off (as it was: passed; after the change: skipped)"},
        };
        for (String[] e : speaks) {
            String path = e[1], was = Files.readString(repo.resolve(path));
            write(repo, path, e[2]);
            String spoken = report(Map.of("selftest-runner", "true", "runs", "2"));
            Check.mute(java.util.Set.of(e[0].split(",")));
            String silent = report(Map.of("selftest-runner", "true", "runs", "2"));
            Check.mute(java.util.Set.of());
            check("every difference: the rule '" + e[0] + "' says what it answers for, and without it the line for what no rule judged says " + e[3],
                    !spoken.contains(NO_RULE) && silent.contains("      " + path + "  [self test]\n")
                    && silent.contains("\n        the reports of this file as it was and after the change differ in ways " + NO_RULE + ": " + e[3]));
            write(repo, path, was);
        }

        Map<String, String> quiet = new java.util.LinkedHashMap<>();
        quiet.put("checks/broken.t", MENDED);
        quiet.put("checks/named.t", NAMED.replace("refund: pass\ngoes: pass\n", "goes: pass\nrefund: pass\n"));
        quiet.put("checks/judged.t", JUDGED + "  edited\n");
        quiet.put("checks/kept.t", KEPT + "sensitive: needs fixed\n");
        for (Map.Entry<String, String> e : quiet.entrySet()) {
            String was = Files.readString(repo.resolve(e.getKey()));
            write(repo, e.getKey(), e.getValue());
            for (int order = 0; order <= 2; order++) {
                Check.order(order);
                String calm = report(Map.of("selftest-runner", "true", "runs", "3"));
                Check.order(0);
                check("every difference: ordinary work in " + e.getKey() + " prints nothing that could not be judged and nothing unstable" + (order == 0 ? "" : ", in report order " + order),
                        !calm.contains("could not be judged") && !calm.contains("from run to run") && code == 0);
            }
            write(repo, e.getKey(), was);
        }

        write(repo, "tests/varied.t", "guard: needs fixed\nlater: error-varies fixed\n");
        String varied = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("every difference: a test that throws another exception before the change in each run could not be judged, with each reason",
                varied.contains("      tests/varied.t  [self test]\n        later: before the change it threw IllegalStateException, not an assertion; in another run, before the "
                        + "change it threw UnsupportedOperationException, not an assertion\n") && varied.contains("\n        guard\n") && code == 0);
        Files.delete(repo.resolve("tests/varied.t"));

        write(repo, "checks/fresh.t", "a: pass\np: skip\nq: skip\n");
        String inOrder = report(Map.of("selftest-runner", "true", "runs", "2"));
        Check.order(1);
        String swapped = report(Map.of("selftest-runner", "true", "runs", "2"));
        Check.order(0);
        check("every difference: tests skipped under new names, reported in another order in a repeat run, could not be judged and are not unstable",
                swapped.contains("2 could not be judged\n      checks/fresh.t  [self test]\n        the file runs 1 of its tests where it ran 1 before the change, and skips 2 where it "
                        + "skipped 0 (skipped under names the file did not report before: p, q)") && !swapped.contains("from run to run") && code == 0 && swapped.equals(inOrder));
        write(repo, "checks/fresh.t", FRESH);
        Map<String, String> many = new java.util.LinkedHashMap<>();
        many.put("checks/fresh.t", "a: pass\np: skip\nq: skip\nz: pass\n");
        many.put("checks/judged.t", JUDGED.replace("stays: pass", "group > stays: pass").replace("turned off: pass", "turned off: skip") + "idle: pass\n");
        many.put("checks/broken.t", MENDED.replace("holds: pass", "kept up: pass") + "wavers: pass-once\n");
        many.put("checks/code.t", CODE.replace("A: pass", "A: skip") + "G: pass\n");
        many.put("checks/varies.t", "a: pass\nr: pass-later\n");
        many.put("checks/named.t", NAMED.replace("goes: pass\n", "went: pass\nextra: pass\n"));
        many.put("checks/retry.t", "steady: gone-later fixed\nflaky: skip\n");
        many.put("checks/kept.t", "kept: fails-later fixed\nsensitive: needs fixed\nother: needs fixed\n");
        Map<String, String> kept = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> e : many.entrySet()) {
            kept.put(e.getKey(), Files.readString(repo.resolve(e.getKey())));
            write(repo, e.getKey(), e.getValue());
        }
        String asListed = report(Map.of("selftest-runner", "true", "runs", "3"));
        int asListedCode = code;
        for (int order = 1; order <= 2; order++) {
            Check.order(order);
            String reordered = report(Map.of("selftest-runner", "true", "runs", "3"));
            Check.order(0);
            check("every difference: every report of " + many.size() + " files in another order (" + order + ") prints the very same output, with the same exit code",
                    reordered.equals(asListed) && code == asListedCode && asListedCode == 1 && asListed.contains("from run to run") && asListed.contains(NO_RULE));
        }
        for (Map.Entry<String, String> e : kept.entrySet()) write(repo, e.getKey(), e.getValue());

        String[][] beside = {
            {"lost, failures as it was", "checks/failing.t", "throwing: throws-unless fixed java.lang.NoSuchMethodError\nparams(int)[2]: pass\ntwin: skip\n", "1",
                "a file that did not pass as it was is not said to have lost tests", "the reports of this file as it was and after the change differ in ways " + NO_RULE
                + ": params(int)[2] (as it was: skipped; after the change: passed), throwing (as it was: threw; after the change: passed)."},
            {"lost, only with tests run again", "checks/retry.t", "steady: pass-retried\nflaky: skip\n", "1", "passed 1 more only when the build ran it again",
                "the reports of this file as it was and after the change differ in ways " + NO_RULE + ": steady (as it was: passed; after the change: passed only when the build "
                + "ran it again)."},
            {"skips, an answer that differs", "checks/flip.t", "a: skip\nb 1: fails-later fixed\nb 2: skip-once fixed\n", "2",
                "whether tests that ran before the change are skipped now differs from run to run", "the file was reported differently from run to run, in ways " + NO_RULE
                + ": b 1 (after the change: passed, failed)"},
            {"gone, counts that differ", "checks/titles.t", "rate: fails-later fixed\nr: pass-later\n", "2", "is not the same in every run",
                "the file was reported differently from run to run, in ways " + NO_RULE + ": rate (after the change: passed, failed)"},
        };
        for (String[] e : beside) {
            String was = Files.readString(repo.resolve(e[1]));
            write(repo, e[1], e[2]);
            String spoken = report(Map.of("selftest-runner", "true", "runs", e[3]));
            Check.mute(java.util.Set.of("per test"));
            String alone = report(Map.of("selftest-runner", "true", "runs", e[3]));
            Check.mute(java.util.Set.of());
            check("every difference: the line '" + e[0] + "' answers for what it names, and another difference beside it is said: " + e[5],
                    spoken.contains(e[4]) && !spoken.contains(NO_RULE) && alone.contains(e[4]) && alone.contains("      " + e[1] + "  [self test]\n") && alone.contains("\n        " + e[5]));
            write(repo, e[1], was);
        }
        write(repo, "checks/judged.t", JUDGED.replace("was off: skip\n", "").replace("stays: pass", "stays: pass-once").replace("goes: pass", "goes: fails-later fixed")
                + "r: pass-later\n");
        Check.mute(java.util.Set.of("gone"));
        String laterOnly = report(Map.of("selftest-runner", "true", "runs", "2"));
        Check.mute(java.util.Set.of("gone", "per test"));
        String laterAlone = report(Map.of("selftest-runner", "true", "runs", "2"));
        Check.mute(java.util.Set.of());
        String unsteadyLine = "\n        whether tests that ran before the change are skipped now differs from run to run: what the file reports, after the change or as it was, is not the "
                + "same in every run\n";
        check("every difference: the line of skips that differ only in a repeat answers for what it names, and a test that failed in one run beside it is said",
                laterOnly.contains(unsteadyLine) && !laterOnly.contains("(after the change: passed, failed)") && laterAlone.contains(unsteadyLine)
                && laterAlone.contains("the file was reported differently from run to run, in ways " + NO_RULE + ": goes (after the change: passed, failed)"));
        write(repo, "checks/judged.t", JUDGED);
    }

    private static final String GUARDED = "guard: retried-with fixed\n";

    private static final String R4 = "a: pass\nb: retried-with fixed\n";

    private static final String CUT = "a: pass\nb: pass-without fixed\nslow: cut-later fixed\n";

    private static final String PA = "guard: agrees checks/pb.t two\nother: pass\n";

    private static final String PB = "steady: pass\n";

    private static void retriesAndCompanions(Path repo) throws IOException {
        write(repo, "checks/guarded.t", "guard: pass\nnew feature: needs fixed\n");
        String replaced = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("retries: a guard replaced beside a sensitive test, whose old version passes on the change only when run again, is not a clean pass",
                replaced.contains("      checks/guarded.t  [self test]\n        the old tests could not all be judged on the code after the change: there the file as it was gave no clean "
                        + "result, passed or failed, for one of them (not reported, reported more than once, skipped, or run again by the build with another result), so it is not known "
                        + "whether the change broke the old test that passed before it (guard)")
                && replaced.contains("        new feature\n") && code == 0);
        write(repo, "checks/guarded.t", GUARDED);
        write(repo, "tests/honest.t", "fix: retried-without fixed\n");
        String honest = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("retries: a new test that passes before the change only when run again is not said to pass before and after",
                honest.contains("      tests/honest.t  [self test]\n        fix: before the change the build ran it again and got another result\n")
                && !honest.contains("so it does not test the change") && code == 0);
        Files.delete(repo.resolve("tests/honest.t"));
        write(repo, "tests/blind.t", "idle: pass\nalso idle: pass\nretries not said\n");
        String blind = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("retries: a file whose runs do not say which passes were at the first try is not judged by its passes: one line for the file, and the check passes",
                blind.contains("      tests/blind.t  [self test]\n        the stand-in runner does not say whether a test passed only when it ran it again: so it is not known whether a "
                        + "test of the file passed at the first try or only when it was run again, and nothing is said of the file but its failures after the change\n")
                && !blind.contains("so it does not test the change") && !blind.contains("        idle") && code == 0);
        write(repo, "tests/blind.t", "idle: pass\nbroken: fail\nretries not said\n");
        String blindFails = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("retries: a failure after the change in such a file is a failure all the same, and the check fails",
                blindFails.contains("1 fails after the change\n      tests/blind.t  [self test]\n        broken: fails: expected something else\n")
                && blindFails.contains("nothing is said of the file but its failures after the change") && code == 1);
        Files.delete(repo.resolve("tests/blind.t"));
        write(repo, "checks/r4.t", "a: pass\nretries not said\n");
        String blindEdited = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("retries: in an edited file judged by its failures only, a test that is no longer reported is still said",
                blindEdited.contains("nothing is said of the file but its failures after the change") && blindEdited.contains("b (as it was: passed; after the change: not reported)")
                && !lostSaid(blindEdited) && code == 0);
        write(repo, "checks/r4.t", R4);

        write(repo, "checks/r4.t", "a: pass\n");
        String r4 = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("R4: a case that passes only when run again in the fourth run is not counted there, so a test deleted beside it is not said definite",
                !lostSaid(r4) && r4.contains("      checks/r4.t  [self test]\n        the old tests could not all be judged on the code after the change") && code == 0);
        write(repo, "checks/r4.t", R4);

        for (String path : new String[] {"checks/cut.t", "checks/cut2.t"}) {
            String was = Files.readString(repo.resolve(path));
            write(repo, path, "a: pass\nslow: pass\n");
            String mixedR4 = report(Map.of("selftest-runner", "true", "runs", "2"));
            check("R4: a usable fourth run that counts no more than run now keeps the line from being definite, whatever another run of it gave (" + path + ")",
                    !lostSaid(mixedR4) && mixedR4.contains("      " + path + "  [self test]\n        the old tests could not") && code == 0);
            check("R4: and the fourth run that gave no result is said apart (" + path + ")",
                    mixedR4.contains("the file was reported differently from run to run, in ways " + NO_RULE + ": the file as it was, on the code after the change (one run gave no result "
                            + "and another gave one)"));
            write(repo, path, was);
        }
        write(repo, "checks/cut.t", "a: pass\n");
        String definite = report(Map.of("selftest-runner", "true", "runs", "2"));
        check("R4: where every usable fourth run counts more than run now, the line is definite and says the run that gave no result",
                definite.contains("at least 2 tests that ran before the change do not run now\n      checks/cut.t  [self test]\n") && definite.contains(". In 1 of the 2 runs of the file "
                        + "as it was on the code after the change it timed out after 900 s; the count there is that of the other runs") && code == 1);
        write(repo, "checks/cut.t", CUT);

        write(repo, "prod.txt", "v1\nfixed\ntwo\n");
        write(repo, "checks/pc.t", "new api: compile-needs two\n");
        write(repo, "checks/pb.t", PB + "new case: needs two\n");
        write(repo, "checks/pd.t", "check: agrees checks/pb.t two\n");
        String isolated = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("isolation: a new test that passes on both sides only beside the old helper before and the new after is not said to pass on both sides",
                isolated.contains("      checks/pd.t  [self test]\n        check: after the change it passes only together with the other changed test files, and before the change the "
                        + "file could be run only without them (as the base has them), so what it did there may come from them, not from the change\n")
                && !isolated.contains("so it does not test the change") && isolated.contains("        new case\n") && code == 0);
        Files.delete(repo.resolve("checks/pd.t"));
        write(repo, "checks/pa.t", PA.replace("guard:", "renamed guard:"));
        String renamed = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("isolation: a guard only renamed, beside a helper changed with the code, is not accused",
                !renamed.contains("taken out") && renamed.contains("        renamed guard: after the change it passes only together with the other changed test files")
                && renamed.contains("        guard: passed before the change; as the test was, on the code after the change, it fails beside the other edited test files as they were, "
                        + "and passes beside them as the change has them") && code == 0);
        Files.delete(repo.resolve("checks/pc.t"));
        write(repo, "checks/pa.t", "other: pass\n");
        String deleted = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("fourth run: an old test that fails on the change only beside the other edited test files as they were is not said to be broken, and its deletion is still said",
                !deleted.contains("taken out") && deleted.contains(L1 + "      checks/pa.t  [self test]\n")
                && deleted.contains("        guard: passed before the change; as the test was, on the code after the change, it fails beside the other edited test files as they were, "
                        + "and passes beside them as the change has them, so its failure there may come from the change of those files, which is part of the change: whether the change "
                        + "broke it is not known\n") && code == 1);
        write(repo, "checks/pa.t", PA);
        write(repo, "checks/pb.t", PB);
        write(repo, "prod.txt", "v1\nfixed\n");
    }

    private static final String PAIR = "demo.Pair$A::works: fails-with fixed\ndemo.Pair$B::works: pass\ndemo.Pair::top: pass\n";

    private static final String IGNORED = "demo.Ignored::demo.Ignored: skip\n";

    private static final String FLIP = "a: pass\nb %i: skip\n";

    private static final String PLAIN = "demo.Plain::first: pass\ndemo.Plain::second: pass\ndemo.Plain::third: pass\n";

    private static final String SIDE = "stays: pass\ngoes: pass\n";

    private static final String SWAP = "guard: fails-with fixed\nidle: skip\n";

    private static final String ASLEEP = "dozing: skip\n";

    private static final String TITLES = "rate: pass\nrate[3]: skip\n";

    private static final String ONCE = "target: pass-once\n";

    private static final String NESTED = "demo.Outer$A::works: pass\ndemo.Outer$B::works: pass\ndemo.Outer::top: pass\n";

    private static final String NAMED = "has a name: pass\n  expects payments\nadds %i: pass\nit\\'s a name: pass\nrejectsNull(String)[%i]: pass\nrefund: pass\ngoes: pass\n";

    private static final String LEGACY = "held: pass\nslow: timeout\n";

    private static final String ERA = "era: compile-needs v1\nlasting: pass\n";

    private static final String HOOK = "a: pass\nb: pass\nteardown: tears-down-with fixed\n";

    private static final String GROW = "rows(int)[1]: fails-with fixed\nrows(int)[2]: pass\nloads: compile-needs v1\n";

    private static final String SHY = "steady: pass\nshy: skip-once fixed\n";

    private static void hunks() {
        String diff = String.join("\n",
                "diff --git a/svc/src/main/java/demo/Calc.java b/svc/src/main/java/demo/Calc.java",
                "index 1111111..2222222 100644",
                "--- a/svc/src/main/java/demo/Calc.java",
                "+++ b/svc/src/main/java/demo/Calc.java",
                "@@ -3 +3,2 @@ public class Calc {",
                "-    static int a() { return 1; }",
                "+    static int a() { return 2; }",
                "+++ b/looks/like/a/Header.java",
                "@@ -8,2 +8,0 @@",
                "-gone",
                "-@@ -1 +1,40 @@ looks like a hunk",
                "@@ -20 +19 @@",
                "-x",
                "+y",
                "\\ No newline at end of file",
                "diff --git a/src/main/java/A.java b/src/main/java/A.java",
                "new file mode 100644",
                "--- /dev/null",
                "+++ b/src/main/java/A.java",
                "@@ -0,0 +1,3 @@",
                "+a", "+b", "+c",
                "diff --git a/src/main/java/Gone.java b/src/main/java/Gone.java",
                "deleted file mode 100644",
                "--- a/src/main/java/Gone.java",
                "+++ /dev/null",
                "@@ -1,2 +0,0 @@",
                "-a", "-b",
                "diff --git \"a/src/main/java/t\\tab.java\" \"b/src/main/java/t\\tab.java\"",
                "--- \"a/src/main/java/t\\tab.java\"",
                "+++ \"b/src/main/java/t\\tab.java\"",
                "@@ -1 +1 @@", "-x", "+y",
                "diff --git a/src/main/java/caf\\303\\251.java b/src/main/java/caf\\303\\251.java",
                "--- \"a/src/main/java/caf\\303\\251.java\"",
                "+++ \"b/src/main/java/caf\\303\\251.java\"",
                "@@ -2,0 +3 @@", "+z",
                "diff --git a/src/main/java/a b.java b/src/main/java/a b.java",
                "--- a/src/main/java/a b.java\t",
                "+++ b/src/main/java/a b.java\t",
                "@@ -5,3 +5,2 @@", "-1", "-2", "-3", "+1", "+2",
                "");
        String said = sdlc.check.Lines.hunksOf(diff);
        check("lines: git's hunks give the lines on the side after the change; a removal gives none, a line inside a hunk is never read as a header",
                said.startsWith("svc/src/main/java/demo/Calc.java: 3-4, 19-19; ") && !said.contains("Header") && !said.contains("1-40"));
        check("lines: an added file is all its lines, a deleted file has none",
                said.contains("; src/main/java/A.java: 1-3; ") && !said.contains("Gone"));
        check("lines: a name git quotes is read back, with its escapes and its UTF-8, and a name with a blank loses git's tab",
                said.contains("; src/main/java/t\tab.java: 1-1; ") && said.contains("; src/main/java/café.java: 3-3; ") && said.endsWith("; src/main/java/a b.java: 5-6"));
        boolean refused = false;
        try {
            sdlc.check.Lines.hunksOf("+++ b/src/main/java/A.java\n@@ -1 +99999999999 @@\n+x\n");
        } catch (IllegalStateException e) {
            refused = e.getMessage().contains("cannot be read");
        }
        check("lines: a hunk header that cannot be read is an error, not a guess", refused);
        check("lines: a file's package is its package line, not its folder, and not a line in a comment or a string",
                sdlc.check.Lines.packageOf("/* package wrong; */\n// package wrong2;\n@Deprecated\npackage  demo . real ;\nclass X { String s = \"package no;\"; }\n").equals("demo.real")
                && sdlc.check.Lines.packageOf("class Plain { String s = \"package no;\"; }\n").isEmpty());
        check("lines: a package line in a text block is text, not the file's package (the default package here)",
                sdlc.check.Lines.packageOf("public class Calc {\n    static final String DOC = \"\"\"\n        package fake;\n        \\\"\"\"\n        package fake2;\n        \"\"\";\n}\n").isEmpty()
                && sdlc.check.Lines.packageOf("class X { String a = \"\"\"\n    x\n    \"\"\"; }\npackage real;\n").equals("real"));
        check("lines: a package line is read with the names Java allows, a currency sign and letters of any script among them",
                sdlc.check.Lines.packageOf("package demo.\u20acuro.caf\u00e9.$x_1;\nclass X {}\n").equals("demo.\u20acuro.caf\u00e9.$x_1"));

        String head = "diff --git a/f.java b/f.java\n--- a/f.java\n+++ b/f.java\n";
        String zero = head + "@@ -5 +5 @@\n-five\n+FIVE\n@@ -7,0 +8 @@\n+new\n";
        String three = head + "@@ -2,9 +2,10 @@\n two\n three\n four\n-five\n+FIVE\n six\n seven\n+new\n eight\n\n ten\n";
        check("lines: a diff with three lines of context gives the same changed lines as the same diff with none, a context line is never a changed one",
                hunksSaid(zero).equals("f.java: 5-5, 8-8") && hunksSaid(three).equals("f.java: 5-5, 8-8"));
        check("lines: a \"No newline\" line in the middle of a hunk is no line of the file",
                hunksSaid(head + "@@ -1 +1,2 @@\n-a\n\\ No newline at end of file\n+a\n+b\n\\ No newline at end of file\n").equals("f.java: 1-2"));
        for (String[] bad : new String[][] {{"cut short", head + "@@ -1,2 +1,2 @@\n-a\n+b\n"}, {"does not fit its header", head + "@@ -1 +1 @@\n+a\n+b\n"},
                {"does not fit its header", head + "@@ -1 +1 @@\n*a\n"}}) {
            String why = "";
            try {
                why = sdlc.check.Lines.hunksOf(bad[1]);
            } catch (IllegalStateException e) {
                why = e.getMessage();
            }
            check("lines: a hunk whose body " + bad[0] + " is an error, not a guess", why.contains(bad[0]));
        }
        check("lines: a Java file git takes for a binary one is named as such",
                sdlc.check.Lines.hunksOf("diff --git a/src/main/java/B.java b/src/main/java/B.java\nindex 1..2 100644\nBinary files a/src/main/java/B.java and b/src/main/java/B.java differ\n")
                        .equals("binary src/main/java/B.java"));
        check("lines: git is asked for no context and no fused hunks, for renames at its own default similarity and limit, without the caller's GIT_DIFF_OPTS and GIT_EXTERNAL_DIFF",
                sdlc.check.Lines.diffCall().contains(" --unified=0 --inter-hunk-context=0 ") && sdlc.check.Lines.diffCall().contains(" --find-renames=50% -l1000 ")
                        && !sdlc.check.Lines.diffCall().contains("--no-renames") && sdlc.check.Lines.diffCall().endsWith("; without GIT_DIFF_OPTS, GIT_EXTERNAL_DIFF"));
    }

    // Whether a folder without read and search permission is closed to this process (it is not to root).
    private static boolean lockable() throws IOException {
        Path probe = Files.createTempDirectory("sdlc-lock-probe");
        try {
            Files.writeString(probe.resolve("x"), "x");
            if (!probe.toFile().setExecutable(false) || !probe.toFile().setReadable(false)) return false;
            try (Stream<Path> s = Files.list(probe)) {
                return s.count() < 0;
            } catch (IOException e) {
                return true;
            }
        } finally {
            probe.toFile().setReadable(true);
            probe.toFile().setExecutable(true);
            Files.deleteIfExists(probe.resolve("x"));
            Files.deleteIfExists(probe);
        }
    }

    // After the verdicts, a copy whose close fails stops nothing: the report is whole, the exit code is that of --no-lines, the other copies are removed.
    private static void closes(Path r) throws IOException {
        for (String how : java.util.List.of("RuntimeException", "Error", "a folder nobody can walk")) {
            boolean lock = how.startsWith("a folder");
            if (lock && !lockable()) {
                System.out.println("(the self test of a copy with a folder nobody can walk was not run: a folder without read permission can still be read here)");
                continue;
            }
            report(Map.of("selftest-runner", "true", "runs", "1", "no-lines", "true"));
            int without = code;
            java.util.List<Path> dirs = new java.util.ArrayList<>();
            Check.onClose(dir -> {
                dirs.add(dir);
                if (lock || dirs.size() > 1) return;
                if (how.equals("Error")) throw new StackOverflowError("planted in a close");
                throw new IllegalStateException("planted in a close");
            });
            if (lock) write(r, "svc/lines.how", "lock\n");
            PrintStream err = System.err;
            ByteArrayOutputStream said = new ByteArrayOutputStream();
            String with;
            try {
                System.setErr(new PrintStream(said, true, StandardCharsets.UTF_8));
                with = guarded(Map.of("selftest-runner", "true", "runs", "1"));
            } finally {
                Check.onClose(null);
                System.setErr(err);
            }
            String told = said.toString(StandardCharsets.UTF_8);
            Path stays = lock ? dirs.stream().filter(d -> Files.exists(d.resolve("svc/target/locked"), java.nio.file.LinkOption.NOFOLLOW_LINKS)).findFirst().orElse(null) : dirs.isEmpty() ? null : dirs.get(0);
            boolean othersGone = dirs.size() > 1 && dirs.stream().filter(d -> !d.equals(stays)).noneMatch(Files::exists);
            check("lines: a close of a copy that fails after the verdicts (" + how + "): the report is whole, the exit code is that of --no-lines, every other copy is removed, one line says so",
                    code == without && with.contains("\nNot checked\n") && with.contains("  - any test this change did not add or edit")
                    && (lock ? notChecked(with).contains("not measured: the check could not read an entry of the copy (svc/target/locked) while it looked for files of the same name\n")
                            : with.contains(LINES_SAID))
                    && stays != null && Files.exists(stays) && othersGone
                    && told.contains(lock ? "[sdlc] could not remove " + stays : "[sdlc] a copy of the change could not be removed (") && !told.contains("\tat "));
            if (stays != null) {
                Path locked = stays.resolve("svc/target/locked");
                if (lock && (!locked.toFile().setReadable(true) || !locked.toFile().setExecutable(true))) throw new IOException("cannot unlock " + locked);
                try (Stream<Path> s = Files.walk(stays)) {
                    for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
                }
            }
            if (lock) Files.delete(r.resolve("svc/lines.how"));
        }
    }

    // A check that stops on an exception after the verdicts is a failure of a named test here, not the end of the self tests.
    private static String guarded(Map<String, String> options) {
        try {
            return report(options);
        } catch (RuntimeException | Error e) {
            code = -1;
            return "the check stopped: " + e;
        }
    }

    // What Maven's log of the measuring run says, read as the check reads it: only the check's own agent options and data file are taken.
    private static void agentLogs() {
        String exec = "/copy/svc/sdlc-lines-1/jacoco.exec";
        String agent = "[INFO] argLine set to -javaagent:/m2/org/jacoco/org.jacoco.agent/0.8.16/org.jacoco.agent-0.8.16-runtime.jar=destfile=" + exec + ",append=true,sessionid=" + SESSION;
        String loaded = "[INFO] Loading execution data file " + exec;
        check("lines: an agent line with the session id of another run is the build's own, said so",
                sdlc.check.Lines.logSaid(java.util.List.of(agent.replace("sessionid=" + SESSION, "sessionid=9d535d0348a6-fd434118"), loaded), exec, SESSION, true, true)
                        .equals("the build sets JaCoCo's agent itself (sessionid=9d535d0348a6-fd434118) and can leave classes or runs out of the watch"));
        check("lines: an agent line with no session id is the build's own, said so",
                sdlc.check.Lines.logSaid(java.util.List.of(agent.replace(",sessionid=" + SESSION, ""), loaded), exec, SESSION, true, true)
                        .equals("the build sets JaCoCo's agent itself (no sessionid of the check's) and can leave classes or runs out of the watch"));
        check("lines: a log with the check's own agent and data file is measured", sdlc.check.Lines.logSaid(java.util.List.of(agent, loaded), exec, SESSION, true, true).equals("measured"));
        check("lines: an agent line with the property's other options after a blank is read up to the blank",
                sdlc.check.Lines.logSaid(java.util.List.of(agent + " -Xmx256m", loaded), exec, SESSION, true, true).equals("measured"));
        check("lines: a quoted agent line (a blank in the path of the agent) is read",
                sdlc.check.Lines.logSaid(java.util.List.of("[INFO] argLine set to \"-javaagent:/home/a b/org.jacoco.agent-0.8.16-runtime.jar=destfile=" + exec + ",append=true,sessionid="
                        + SESSION + "\"", loaded), exec, SESSION, true, true).equals("measured"));
        for (String key : java.util.List.of("includes", "excludes", "exclclassloader", "inclbootstrapclasses", "inclnolocationclasses", "dumponexit", "output", "address",
                "port", "classdumpdir", "jmx", "somethingnew")) {
            check("lines: an agent option of the build's own (" + key + ") makes the module not measured, said so",
                    sdlc.check.Lines.logSaid(java.util.List.of(agent + "," + key + "=x", loaded), exec, SESSION, true, true).equals(
                            "the build sets JaCoCo's agent itself (" + key + ") and can leave classes or runs out of the watch"));
        }
        check("lines: append other than true is the build's own", sdlc.check.Lines.logSaid(java.util.List.of(agent.replace("append=true", "append=false"), loaded), exec, SESSION, true, true)
                .equals("the build sets JaCoCo's agent itself (append=false) and can leave classes or runs out of the watch"));
        check("lines: an agent that writes to another file is not the check's", sdlc.check.Lines.logSaid(java.util.List.of(agent.replace(exec, "/copy/svc/target/own.exec"), loaded), exec, SESSION, true, true)
                .equals("the build's JaCoCo agent writes its data to another file (/copy/svc/target/own.exec)"));
        check("lines: every agent line of the run is read, not only the first", sdlc.check.Lines.logSaid(java.util.List.of(agent, agent + ",excludes=demo/Calc*", loaded), exec, SESSION, true, true)
                .startsWith("the build sets JaCoCo's agent itself (excludes)"));
        check("lines: an agent line that cannot be read is said so", sdlc.check.Lines.logSaid(java.util.List.of(
                "[INFO] argLine set to \"-javaagent:/home/a b/org.jacoco.agent-0.8.16-runtime.jar=destfile=" + exec, loaded), exec, SESSION, true, true).startsWith("Maven's log of the run has a line on JaCoCo's agent that the check cannot read"));
        check("lines: data written while the log names no agent is not taken", sdlc.check.Lines.logSaid(java.util.List.of(loaded), exec, SESSION, true, true)
                .startsWith("JaCoCo's agent wrote data, but Maven's log of the run names no agent"));
        check("lines: a report whose data file the log does not show is not taken, though it wrote its XML",
                sdlc.check.Lines.logSaid(java.util.List.of(agent), exec, SESSION, true, true).equals("Maven's log of the run does not show which data file JaCoCo's report read"));
        check("lines: colour codes in Maven's log hide no line from the check (-Dstyle.color=always)", sdlc.check.Lines.logSaid(java.util.List.of(
                agent.replace("[INFO]", "[\u001B[1;34mINFO\u001B[m]"), loaded.replace("[INFO]", "[\u001B[1;34mINFO\u001B[m]")), exec, SESSION, true, true).equals("measured")
                && sdlc.check.Lines.logSaid(java.util.List.of(agent, "[\u001B[1;34mINFO\u001B[m] Loading execution data file /copy/stale.exec"), exec, SESSION, true, true)
                        .equals("the build's report reads another data file (/copy/stale.exec)"));
        check("lines: a time and a thread name before \"[INFO]\" hide no line from the check", sdlc.check.Lines.logSaid(java.util.List.of(
                "2026-11-23 10:00:00,123 [main] " + agent, "2026-11-23 10:00:01,456 [main] " + loaded), exec, SESSION, true, true).equals("measured"));
        check("lines: a second JaCoCo agent in one line of the log is read, and the module is not measured", sdlc.check.Lines.logSaid(java.util.List.of(
                agent + " -javaagent:/repo/lib/jacocoagent.jar=excludes=demo.*", loaded), exec, SESSION, true, true)
                .equals("the build adds a JaCoCo agent of its own to the tests' JVM beside the check's (2 in one line of Maven's log)"));
        check("lines: an agent that is not JaCoCo's (Mockito's) beside the check's is no reason", sdlc.check.Lines.logSaid(java.util.List.of(
                agent + " -javaagent:/m2/org/mockito/mockito-core/5.14.2/mockito-core-5.14.2.jar", loaded), exec, SESSION, true, true).equals("measured"));
        check("lines: a report that read another data file is not taken", sdlc.check.Lines.logSaid(java.util.List.of(agent, "[INFO] Loading execution data file /copy/svc/target/jacoco.exec"), exec, SESSION, true, true)
                .equals("the build's report reads another data file (/copy/svc/target/jacoco.exec)"));
        check("lines: a report that read the check's data and wrote no XML is said so, with where",
                sdlc.check.Lines.logSaid(java.util.List.of(agent, loaded), exec, SESSION, true, false).startsWith("JaCoCo's report read the check's data and wrote no XML report at target/site/jacoco/jacoco.xml"));
        check("lines: a report that skipped for want of data, while the check's data was written, read another file",
                sdlc.check.Lines.logSaid(java.util.List.of(agent, "[INFO] Skipping JaCoCo execution due to missing execution data file."), exec, SESSION, true, false)
                        .equals("the build's report did not read the check's data file (Skipping JaCoCo execution due to missing execution data file.)"));
        check("lines: no data where the log says JaCoCo is skipped: that is the reason", sdlc.check.Lines.logSaid(java.util.List.of(
                "[INFO] Skipping JaCoCo execution because property jacoco.skip is set.", "[INFO] argLine set to empty"), exec, SESSION, false, false)
                .equals("JaCoCo's agent wrote no data: Maven's log of the module says JaCoCo was skipped (Skipping JaCoCo execution because property jacoco.skip is set.)"));
        check("lines: no data where the agent went into another property: that is the reason", sdlc.check.Lines.logSaid(java.util.List.of(agent.replace("argLine set", "myAgent set")), exec, SESSION, false, false)
                .equals("JaCoCo's agent wrote no data: the build puts the agent in the property myAgent, not in Surefire's argLine"));
        check("lines: an agent line without a data file writes to the agent's own default, not the check's file", sdlc.check.Lines.logSaid(java.util.List.of(
                agent.replace("destfile=" + exec + ",", ""), loaded), exec, SESSION, true, true).equals("the build's JaCoCo agent writes its data to another file (the agent's own default)"));
        // Maven's goal lines name the module; with -pl and -am the measured module is built last, and only its lines give a reason or the tests that ran
        String model = "[INFO] --- jacoco:0.8.16:prepare-agent (default-cli) @ model ---", core = "[INFO] --- jacoco:0.8.16:prepare-agent (default-cli) @ core ---",
                tests = "[INFO] --- surefire:3.5.2:test (default-test) @ core ---", modelTests = "[INFO] --- surefire:3.5.2:test (default-test) @ model ---";
        java.util.Set<String> mine = java.util.Set.of("demo.CalcTest");
        check("lines: JaCoCo skipped in another module of the run is not the reason the measured module has no data",
                sdlc.check.Lines.logSaid(java.util.List.of(model, "[INFO] Skipping JaCoCo execution because property jacoco.skip is set.", core, agent, tests, "[INFO] Running demo.CalcTest"),
                        exec, SESSION, false, false, mine).equals("JaCoCo's agent wrote no data: " + sdlc.check.Lines.NO_DATA_RAN)
                && sdlc.check.Lines.logSaid(java.util.List.of(model, agent.replace("argLine set", "myAgent set"), core, agent, tests, "[INFO] Running demo.CalcTest"),
                        exec, SESSION, false, false, mine).equals("JaCoCo's agent wrote no data: " + sdlc.check.Lines.NO_DATA_RAN)
                && sdlc.check.Lines.logSaid(java.util.List.of(model, agent, core, "[INFO] Skipping JaCoCo execution because property jacoco.skip is set."), exec, SESSION, false, false, mine)
                        .equals("JaCoCo's agent wrote no data: Maven's log of the module says JaCoCo was skipped (Skipping JaCoCo execution because property jacoco.skip is set.)"));
        check("lines: no data and no test class run in the measured module: that is what is said",
                sdlc.check.Lines.logSaid(java.util.List.of(modelTests, "[INFO] Running demo.CalcTest", core, agent, tests), exec, SESSION, false, false, mine)
                        .equals("JaCoCo's agent wrote no data: Maven's log of the module names no test class that Surefire ran"));
        check("lines: the change's test classes, and their nested classes, ran in the measured module: measured",
                sdlc.check.Lines.logSaid(java.util.List.of(model, agent, core, agent, tests, "[INFO] Running demo.CalcTest", "[INFO] Running demo.CalcTest$Inner", loaded),
                        exec, SESSION, true, true, mine).equals("measured"));
        check("lines: a test class run in a module the measured one needs is not taken: the check's agent writes there to the same data file (a module that compiles the same source)",
                sdlc.check.Lines.logSaid(java.util.List.of(model, agent, modelTests, "[INFO] Running demo.CalcTest",
                        "[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.05 s -- in demo.CalcTest", core, agent, tests, "[INFO] Running demo.CalcTest", loaded),
                        exec, SESSION, true, true, mine).equals("Surefire also ran test classes in other modules of the run (model: demo.CalcTest), where the check's agent writes to the same "
                                + "data file, and JaCoCo's data does not tell which test ran a line"));
        String ranIn = "[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.068 s -- in demo.CalcTest";
        check("lines: Surefire's line \"Tests run: ... -- in\" names the class run, where \"Running\" names a display name (usePhrasedClassNameInRunning): measured",
                sdlc.check.Lines.logSaid(java.util.List.of(core, agent, tests, "[INFO] Running Calculator", ranIn, loaded), exec, SESSION, true, true, mine).equals("measured")
                && sdlc.check.Lines.logSaid(java.util.List.of(core, agent, tests, "[INFO] Running Calculator", ranIn.replace("demo.CalcTest", "x.demo.CalcTest"), loaded),
                        exec, SESSION, true, true, mine).startsWith("Surefire also ran test classes that are not the change's (x.demo.CalcTest)"));
        check("lines: Surefire 2.18 prints \"Running\" and \"- in\" without \"[INFO]\": the class run is read",
                sdlc.check.Lines.logSaid(java.util.List.of(core, agent, tests, "Running demo.CalcTest", "Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.002 sec - in demo.CalcTest", loaded),
                        exec, SESSION, true, true, mine).equals("measured")
                && sdlc.check.Lines.logSaid(java.util.List.of(core, agent, tests, "Running x.demo.CalcTest", loaded), exec, SESSION, true, true, mine)
                        .startsWith("Surefire also ran test classes that are not the change's (x.demo.CalcTest)"));
        check("lines: the build's settings say it skips its tests, but the log names a test run: that is not the reason given",
                sdlc.check.Lines.logSaid(java.util.List.of(core, agent, tests, "[INFO] Running demo.CalcTest"), exec, SESSION, false, false, mine, "skipTests set in pom.xml")
                        .equals("JaCoCo's agent wrote no data: " + sdlc.check.Lines.NO_DATA_RAN)
                && sdlc.check.Lines.logSaid(java.util.List.of(core, agent, tests), exec, SESSION, false, false, mine, "skipTests set in pom.xml")
                        .equals("JaCoCo's agent wrote no data: the build skips its tests (skipTests set in pom.xml)"));
        check("lines: a test class that is not the change's ran in the measured module (Surefire's -Dtest=demo.CalcTest runs x.demo.CalcTest too): not measured, the classes named",
                sdlc.check.Lines.logSaid(java.util.List.of(core, agent, tests, "[INFO] Running x.demo.CalcTest", "[INFO] Running demo.CalcTest", "[INFO] Running demo.CalcTestSlow", loaded),
                        exec, SESSION, true, true, mine).equals("Surefire also ran test classes that are not the change's (x.demo.CalcTest, demo.CalcTestSlow), and JaCoCo's data does not tell which test ran a line"));
        check("lines: data, but no test class named in the measured module's log: not measured",
                sdlc.check.Lines.logSaid(java.util.List.of(modelTests, "[INFO] Running demo.CalcTest", core, agent, tests, loaded), exec, SESSION, true, true, mine)
                        .equals("Maven's log of the module names no test class that Surefire ran, so the check cannot tell which tests ran the lines"));
        check("lines: the report's lines of another module are not the measured module's",
                sdlc.check.Lines.logSaid(java.util.List.of(model, agent, "[INFO] Loading execution data file /copy/model/target/jacoco.exec", core, agent, tests, "[INFO] Running demo.CalcTest", loaded),
                        exec, SESSION, true, true, mine).equals("measured"));
        java.util.List<String> many = new java.util.ArrayList<>(java.util.Collections.nCopies(1000, agent));
        many.add(agent + ",excludes=demo/*");
        many.add(loaded);
        check("lines: JaCoCo lines of the log beyond the 1000 the check reads are not passed over: the module is not measured",
                sdlc.check.Lines.logSaid(many, exec, SESSION, true, true).equals("Maven's log of the run has more lines on JaCoCo than this version reads"));
        String bundle = "[WARNING] Classes in bundle 'demo' do not match with execution data. For report generation the same class files must be used as at runtime.";
        String inner = "[WARNING] Execution data for class demo/Calc$Inner does not match.";
        check("lines: a report that says the execution data of a class does not match is not taken, with the class named (an agent of another tool changed it as it loaded)",
                sdlc.check.Lines.logSaid(java.util.List.of(agent, loaded, bundle, inner), exec, SESSION, true, true)
                        .equals("JaCoCo's report says the execution data does not match the class demo/Calc$Inner"));
        check("lines: so are these warnings in colour, and with many classes a few are named",
                sdlc.check.Lines.logSaid(java.util.List.of(agent, loaded, bundle.replace("[WARNING]", "[\u001B[1;33mWARNING\u001B[m]"), inner.replace("[WARNING]", "[\u001B[1;33mWARNING\u001B[m]"),
                        inner.replace("Inner", "A"), inner.replace("Inner", "B"), inner.replace("Inner", "C")), exec, SESSION, true, true)
                        .equals("JaCoCo's report says the execution data does not match the classes demo/Calc$Inner, demo/Calc$A, demo/Calc$B and 1 more"));
        check("lines: the bundle's warning alone is enough", sdlc.check.Lines.logSaid(java.util.List.of(agent, loaded, bundle), exec, SESSION, true, true)
                .equals("JaCoCo's report says: Classes in bundle 'demo' do not match with execution data."));
    }

    private static String hunksSaid(String diff) {
        try {
            return sdlc.check.Lines.hunksOf(diff);
        } catch (IllegalStateException e) {
            return "refused: " + e.getMessage();
        }
    }

    private static void renames() throws IOException {
        Path r = Files.createTempDirectory("sdlc-renametest").toRealPath();
        String body = "package demo;\nclass %s {\n    int a() { return 1; }\n    int b() { return 2; }\n    int c() { return 3; }\n}\n";
        try {
            write(r, "svc/pom.xml", "<project/>\n");
            for (String c : java.util.List.of("Util", "Edit", "Keep")) write(r, "svc/src/main/java/demo/" + c + ".java", body.formatted(c));
            Files.createSymbolicLink(r.resolve("svc/src/main/java/demo/Link.java"), Path.of("Keep.java"));
            git(r, "init", "-q", "-b", "main");
            commit(r, "base");
            git(r, "config", "diff.renames", "copies");
            git(r, "config", "diff.renameLimit", "1");
            Ctx.init(r);
            for (String c : java.util.List.of("Util", "Edit")) Files.delete(r.resolve("svc/src/main/java/demo/" + c + ".java"));
            write(r, "svc/src/main/java/demo/sub/Util.java", body.formatted("Util"));
            write(r, "svc/src/main/java/demo/sub/Edit.java", body.formatted("Edit").replace("return 2", "return 22"));
            write(r, "svc/src/main/java/demo/Copy.java", body.formatted("Keep"));
            Files.delete(r.resolve("svc/src/main/java/demo/Link.java"));
            write(r, "svc/src/main/java/demo/Link.java", body.formatted("Link"));
            sdlc.check.Change typed = sdlc.check.Change.of("main");
            String said = sdlc.check.Lines.changedOf(typed);
            check("lines: a link that becomes a file is a type change (T), and all the file's lines are changed ones",
                    typed.files.stream().anyMatch(f -> f.status().equals("T") && f.path().equals("svc/src/main/java/demo/Link.java"))
                    && said.contains("svc/src/main/java/demo/Link.java: 1-6"));
            check("lines: a file only moved has no changed line, a file moved and edited has only its edited lines, whatever the caller's git config says of renames",
                    !said.contains("sub/Util.java: 1") && said.contains("svc/src/main/java/demo/sub/Edit.java: 4-4"));
            check("lines: a copy is not paired with the file it copies: all its lines are changed", said.contains("svc/src/main/java/demo/Copy.java: 1-6"));
            sdlc.util.Proc.ENV.put("GIT_DIFF_OPTS", "--unified=3");
            String withOpts;
            try {
                withOpts = sdlc.check.Lines.changedOf(sdlc.check.Change.of("main"));
            } finally {
                sdlc.util.Proc.ENV.remove("GIT_DIFF_OPTS");
            }
            check("lines: GIT_DIFF_OPTS of the caller changes no changed line", withOpts.equals(said));
        } finally {
            try (Stream<Path> s = Files.walk(r)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true); // git's object files are read-only, and Windows will not delete those
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static void places() throws IOException {
        Path r = Files.createTempDirectory("sdlc-placetest").toRealPath();
        try {
            write(r, "svc/pom.xml", "<project/>\n");
            write(r, "web/package.json", "{\"devDependencies\":{\"vitest\":\"3\"}}\n");
            Map<String, String> want = new java.util.LinkedHashMap<>();
            want.put("svc/src/main/java/demo/A.java", "measured svc");
            want.put("svc/src/main/java/demo/test/ProbeTest.java", "measured svc");
            want.put("svc/src/main/java/fixtures/tests/LoadIT.java", "measured svc");
            want.put("svc/src/test/java/demo/ATest.java", "test svc");
            want.put("svc/src/test/resources/data.json", "test");
            want.put("web/app.test.ts", "test");
            want.put("svc/src/main/resources/static/app.js", "not measured: this version measures Java under src/main/java only");
            want.put("svc/src/main/kotlin/demo/K.kt", "not measured: this version measures Java under src/main/java only");
            want.put("svc/src/main/go/main.go", "not measured: this version measures Java under src/main/java only");
            want.put("svc/sub/src/main/java/demo/B.java", "not measured: the folder that holds its src/main/java has no pom.xml of its own");
            want.put("tools/build.py", "old line");
            want.put("web/app.ts", "old line");
            want.put("svc/src/it/java/demo/HelperTest.java", "test");
            want.put("svc/README.md", "not code");
            want.put("svc/src/main/resources/app.properties", "not code");
            want.put("gr/src/main/java/demo/G.java", "not measured: this version measures the lines of Maven builds only");
            want.put("gr/src/main/kotlin/demo/K.kt", "not measured: this version measures the lines of Maven builds only");
            want.put("gr/src/test/java/demo/GTest.java", "test");
            want.put("gr/build.gradle.kts", "not measured: this version measures the lines of Maven builds only");
            for (String f : want.keySet()) write(r, f, "x\n");
            java.util.List<sdlc.check.Change.File> files = java.util.List.of(new sdlc.check.Change.File("A", "a"), new sdlc.check.Change.File("M", "m"),
                    new sdlc.check.Change.File("D", "d"), new sdlc.check.Change.File("T", "t"), new sdlc.check.Change.File("X", "x"));
            check("lines: every file of the change goes to its place whatever git calls its status (A, M, T, a letter this version does not know), but a removed one",
                    sdlc.check.Lines.placed(files).equals(java.util.List.of("a", "m", "t", "x")));
            for (Map.Entry<String, String> e : want.entrySet()) {
                String got = sdlc.check.Lines.placeOf(r, e.getKey());
                check("lines: every file of the change ends in one place: " + e.getKey() + " is " + e.getValue(), got.startsWith(e.getValue()));
            }
        } finally {
            try (Stream<Path> s = Files.walk(r)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static final String JACOCO_HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><!DOCTYPE report PUBLIC \"-//JACOCO//DTD Report 1.1//EN\" \"report.dtd\">";

    private static String jacocoLine(int nr, int ci) {
        return "<line nr=\"" + nr + "\" mi=\"" + (ci == 0 ? 3 : 0) + "\" ci=\"" + ci + "\" mb=\"0\" cb=\"0\"/>";
    }

    private static void jacocoReports(Path repo) throws IOException {
        Path dir = repo.resolve("jacoco");
        Files.createDirectories(dir);
        Path xml = dir.resolve("jacoco.xml");
        Files.writeString(xml, JACOCO_HEAD + "<report name=\"demo\"><sessioninfo id=\"h\" start=\"1\" dump=\"2\"/><group name=\"g\"><package name=\"demo\">"
                + "<class name=\"demo/Calc\" sourcefilename=\"Calc.java\"><method name=\"a\" desc=\"()I\" line=\"3\"><counter type=\"LINE\" missed=\"0\" covered=\"1\"/></method></class>"
                + "<sourcefile name=\"Calc.java\">" + jacocoLine(2, 0) + jacocoLine(3, 2) + jacocoLine(4, 0) + jacocoLine(6, 0) + jacocoLine(7, 1) + jacocoLine(8, 0) + jacocoLine(9, 0)
                + "<counter type=\"LINE\" missed=\"5\" covered=\"2\"/></sourcefile></package></group>"
                + "<package name=\"other\"><sourcefile name=\"Calc.java\">" + jacocoLine(4, 9) + jacocoLine(6, 9) + "</sourcefile></package><counter type=\"LINE\" missed=\"5\" covered=\"4\"/></report>");
        check("lines: a JaCoCo report with its DOCTYPE is read without its DTD: of the changed lines, those with an entry are code, those with instructions run ran",
                sdlc.check.Lines.readOf(xml, "demo/Calc.java", "3-6").equals("code 3, ran 1, missed 4 6"));
        check("lines: lines that did not run are given as ranges, a line without code between them parts them",
                sdlc.check.Lines.readOf(xml, "demo/Calc.java", "6-9").equals("code 4, ran 1, missed 6 8-9"));
        check("lines: a class of the same name in another package is another file",
                sdlc.check.Lines.readOf(xml, "other/Calc.java", "4-6").equals("code 2, ran 2, missed "));
        check("lines: a line is found among many changed ranges (a binary search over them)",
                sdlc.check.Lines.readOf(xml, "demo/Calc.java", "1,3,5,7,9").equals("code 3, ran 2, missed 9") && sdlc.check.Lines.readOf(xml, "demo/Calc.java", "2,4,6,8").equals("code 4, ran 0, missed 2 4 6 8"));
        check("lines: a Maven run that fails without a word is never given an empty reason", sdlc.check.Runners.reasonOf("").equals("it said nothing")
                && sdlc.check.Runners.reasonOf("[ERROR] Plugin x could not be resolved:\n[ERROR] \tx was not found in central\n[ERROR] -> [Help 1]\n").equals("x was not found in central"));
        check("lines: a file the report does not list is told apart from one it lists, so it is never said to hold no code",
                sdlc.check.Lines.readOf(xml, "demo/None.java", "1-9").equals("not listed"));
        Files.writeString(xml, JACOCO_HEAD + "<report name=\"demo\"><package name=\"demo\"><sourcefile name=\"Calc.java\"><counter type=\"LINE\" missed=\"0\" covered=\"0\"/>"
                + "</sourcefile></package></report>");
        check("lines: a file the report lists without a single line is told apart too (classes without line numbers)",
                sdlc.check.Lines.readOf(xml, "demo/Calc.java", "1-9").equals("listed without lines"));

        Path secret = dir.resolve("secret.txt");
        Files.writeString(secret, "SECRET-TOKEN");
        Path dtd = dir.resolve("evil.dtd");
        Files.writeString(dtd, "<!ENTITY e \"demo\">");
        String body = "<package name=\"%s\"><sourcefile name=\"Calc.java\">" + jacocoLine(3, 1) + "</sourcefile></package></report>";
        Map<String, String> hostile = new java.util.LinkedHashMap<>();
        hostile.put("an external entity", "<?xml version=\"1.0\"?><!DOCTYPE report [<!ENTITY s SYSTEM \"" + secret.toUri() + "\">]><report name=\"x\">" + body.formatted("&s;"));
        hostile.put("an external DTD", "<?xml version=\"1.0\"?><!DOCTYPE report SYSTEM \"" + dtd.toUri() + "\"><report name=\"x\">" + body.formatted("&e;"));
        hostile.put("entities that grow", "<?xml version=\"1.0\"?><!DOCTYPE report [<!ENTITY a \"demo\"><!ENTITY b \"&a;&a;&a;&a;&a;&a;&a;&a;\">]><report name=\"&b;\">"
                + body.formatted("&a;"));
        for (Map.Entry<String, String> h : hostile.entrySet()) {
            Files.writeString(xml, h.getValue());
            String said = sdlc.check.Lines.readOf(xml, "demo/Calc.java", "3");
            check("lines: a JaCoCo report with " + h.getKey() + " is refused, and nothing is loaded for it", said.startsWith("JaCoCo's report cannot be read") && !said.contains("SECRET"));
        }
        Map<String, String> wrong = new java.util.LinkedHashMap<>();
        wrong.put("<coverage/>", "not a JaCoCo report (its root element is coverage)");
        wrong.put("<report>" + jacocoLine(3, 1) + "</report>", "a line outside a source file");
        wrong.put("<report><package name=\"demo\"><sourcefile name=\"Calc.java\"><line nr=\"x\" ci=\"1\"/></sourcefile></package></report>", "a line without its number");
        wrong.put("<report><package name=\"demo\"><sourcefile name=\"Calc.java\"><line nr=\"3\" ci=\"99999999999\"/></sourcefile></package></report>", "a line without its number");
        wrong.put("<report>" + "<group name=\"g\">".repeat(70) + "</group>".repeat(70) + "</report>", "nested deeper than 64");
        wrong.put("<report><sourcefile name=\"Calc.java\"/></report>", "a source file outside a package");
        wrong.put("not xml at all", "JaCoCo's report cannot be read");
        for (Map.Entry<String, String> w : wrong.entrySet()) {
            Files.writeString(xml, w.getKey());
            String said = sdlc.check.Lines.readOf(xml, "demo/Calc.java", "3");
            check("lines: a report of the wrong shape is refused with why (" + w.getValue() + ")", said.contains(w.getValue()));
        }
        Files.delete(xml);
        try (java.io.RandomAccessFile big = new java.io.RandomAccessFile(xml.toFile(), "rw")) {
            big.setLength((100L << 20) + 1);
        }
        check("lines: a report larger than its limit is not read", sdlc.check.Lines.readOf(xml, "demo/Calc.java", "3").equals("JaCoCo's report is larger than 100 MB"));
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    private static final String CALC0 = "package demo;\npublic class Calc {\n    static int a() { return 1; }\n}\n";
    private static final String CALC1 = "package demo;\npublic class Calc {\n    static int a() { return 2; }\n    static int b() { return 3; }\n    // a comment\n}\n";
    private static final String MOVED = "package demo;\npublic class Moved {\n    static int c() { return 4; }\n}\n";

    private static String linesReport(int ci3, int ci4) {
        return JACOCO_HEAD + "<report name=\"svc\"><sessioninfo id=\"@SESSION@\" start=\"1\" dump=\"2\"/><package name=\"demo\"><sourcefile name=\"Calc.java\">" + jacocoLine(2, 0) + jacocoLine(3, ci3) + jacocoLine(4, ci4)
                + "</sourcefile><sourcefile name=\"Moved.java\">" + jacocoLine(3, 1) + "</sourcefile></package>"
                + "<package name=\"other\"><sourcefile name=\"Calc.java\">" + jacocoLine(4, 7) + "</sourcefile></package></report>";
    }

    private static final String NO_RUN = "usual causes are tests that do not run it, a line that ran and threw an exception before JaCoCo recorded it, and code JaCoCo did not watch";
    private static final String LINES_SAID = "\nLines of the change that JaCoCo saw its tests run\n";

    private static final String SESSION = "5e55f00dfeed";

    private static final String NOT_COUNTED = "the check does not know why for each line; usual causes are comments, blank lines, declarations, "
            + "a later line of a statement, code the compiler drops, and code JaCoCo leaves out by its own rules, such as code with an annotation whose name holds Generated";

    private static String notChecked(String report) {
        int at = report.indexOf("\nNot checked\n");
        return at < 0 ? "" : report.substring(at);
    }

    private static String beforeNotChecked(String report) {
        int at = report.indexOf("\nNot checked\n");
        return at < 0 ? report : report.substring(0, at);
    }

    // What a plain check says with and without the measurement: the exit code must be the same, and so must all but the lines' parts.
    private static String[] both(String label) {
        String plain = report(Map.of("selftest-runner", "true", "runs", "1", "no-lines", "true"));
        int without = code;
        int before = Check.measuringRuns();
        String with = guarded(Map.of("selftest-runner", "true", "runs", "1"));
        check("lines (" + label + "): the exit code is the same with and without the measurement, and so is the rest of the report", code == without
                && with.contains("\nNot checked\n") && beforeNotChecked(plain).equals(beforeNotChecked(with).replaceFirst("(?s)\nLines of the change that JaCoCo saw its tests run\n.*$", ""))
                && !plain.contains(LINES_SAID) && notChecked(plain).contains("  - " + sdlc.check.Check.LINES_NOT_CHECKED + "\n"));
        return new String[] {with, String.valueOf(Check.measuringRuns() - before)};
    }

    private static void lines() throws IOException {
        Path r = Files.createTempDirectory("sdlc-linestest").toRealPath();
        try {
            write(r, "prod.txt", "v1\n");
            write(r, "svc/pom.xml", "<project/>\n");
            write(r, "svc/src/main/java/demo/Calc.java", CALC0);
            write(r, "svc/src/main/java/demo/Old.java", "package demo;\nclass Old {\n    int x() { return 1; }\n    int y() { return 2; }\n}\n");
            write(r, "svc/src/main/java/demo/Gone.java", "package demo;\nclass Gone {}\n");
            write(r, "svc/lines.xml", linesReport(1, 0));
            write(r, "svc/src/main/java/a/X.java", "package demo;\nclass X {\n    int x() { return 1; }\n}\n");
            write(r, "svc/src/main/java/b/X.java", "package demo;\nclass X {\n    int x() { return 2; }\n}\n");
            write(r, "lib/pom.xml", "<project/>\n");
            write(r, "lib/src/main/java/demo/Util.java", "package demo;\nclass Util {\n    int u() { return 1; }\n}\n");
            git(r, "init", "-q", "-b", "main");
            commit(r, "base");
            Ctx.init(r);

            write(r, "svc/src/main/java/demo/Calc.java", CALC1);
            write(r, "svc/src/main/java/misplaced/Moved.java", MOVED);
            write(r, "svc/src/main/java/demo/Old.java", "package demo;\nclass Old {\n    int x() { return 1; }\n}\n");
            Files.delete(r.resolve("svc/src/main/java/demo/Gone.java"));
            write(r, "prod.txt", "v1\nfixed\n");
            write(r, "svc/tests/calc.t", "halves: needs fixed\n");
            String[] measured = both("measured");
            String m = measured[0];
            check("lines: after the verdicts, one more run on the copy after the change says how many changed lines of code its tests ran, by file",
                    m.contains(LINES_SAID + "  JaCoCo recorded a run of 2 of the 3 changed lines it lists, in 2 files\n      svc/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n") && measured[1].equals("1"));
            check("lines: a line removed, a file deleted, a comment and a class of the same name in another package are not counted; a file is found by its package line",
                    !m.contains("Old.java") && !m.contains("Gone.java") && !m.contains("Moved.java: JaCoCo saw"));
            check("lines: the report says only what was measured: not which test ran which line, and not that a line that ran is tested",
                    m.contains("\n  The tests of the change ran together: this does not say which test ran which line. A line that ran is not evidence that it is tested.\n"));
            check("lines: where every module was measured, 'Not checked' no longer says the lines were not looked at", !notChecked(m).contains(sdlc.check.Check.LINES_NOT_CHECKED)
                    && notChecked(m).contains("whether tests that passed before the change still pass"));
            check("lines: the changed lines that are not in JaCoCo's count are said in one sentence, with their number",
                    m.contains("\n  4 more changed lines are not in JaCoCo's list of lines with code (" + NOT_COUNTED + ").\n"));
            check("lines: where JaCoCo recorded no run of a line, the report says that a line that ran and threw is among such lines",
                    m.contains("\n  JaCoCo records a run of a line at points after its code: a line that ran and threw an exception before such a point is among those it recorded no run of.\n"));

            write(r, "svc/lines.how", "rewrite");
            String rewritten = both("the build rewrites a changed file")[0];
            check("lines: a changed file the build rewrote in the copy (a formatter) is not measured, said so, and none of its lines is named",
                    notChecked(rewritten).contains("  - " + sdlc.check.Check.LINES_NOT_CHECKED + "\n") && notChecked(rewritten).contains("  - the changed lines of Java files in the Maven module svc "
                            + "(svc/src/main/java/demo/Calc.java): not measured: after the runs, the copy does not hold it as the change has it (a step of the build, such as a formatter, "
                            + "or a filter of git's changed it), so the line numbers in JaCoCo's report may not be git's\n")
                    && !rewritten.contains("Calc.java: JaCoCo recorded") && rewritten.contains(LINES_SAID + "  JaCoCo recorded a run of 1 of the 1 changed line it lists, in 1 file\n"));
            write(r, "svc/lines.how", "crlf");
            String gitEnds = both("the copy has a CR before each LF")[0];
            check("lines: a changed file whose only difference in the copy is a CR before each LF (git's line ends) is measured as before",
                    gitEnds.contains(LINES_SAID + "  JaCoCo recorded a run of 2 of the 3 changed lines it lists, in 2 files\n      svc/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n")
                    && !notChecked(gitEnds).contains("not measured"));
            Files.delete(r.resolve("svc/lines.how"));

            boolean madeLink;
            try {
                Files.createSymbolicLink(r.resolve("svc/src/main/java/demo/Link.java"), Path.of("Calc.java"));
                madeLink = true;
            } catch (IOException | UnsupportedOperationException e) {
                madeLink = false;
                System.out.println("(the self test of a changed Java file that is a symbolic link was not run: this system makes no link here)");
            }
            if (madeLink) {
                String link = both("a changed Java file that is a symbolic link")[0];
                check("lines: a changed Java file that the change has as a symbolic link is not measured, said so",
                        notChecked(link).contains("  - the changed lines of Java files in the Maven module svc (svc/src/main/java/demo/Link.java): not measured: "
                                + "the change has it as a symbolic link\n") && !link.contains("Link.java: JaCoCo"));
                Files.delete(r.resolve("svc/src/main/java/demo/Link.java"));
            }

            write(r, "lib/tests/util.t", "uses: needs fixed\n");
            String across = both("a test of the change in another module")[0];
            check("lines: a test file of the change in another module than the changed lines: the module is measured with its own tests, and Not checked says the other's are not",
                    across.contains(LINES_SAID + "  JaCoCo recorded a run of 2 of the 3 changed lines it lists, in 2 files\n")
                    && notChecked(across).contains("  - " + sdlc.check.Check.LINES_NOT_CHECKED + "\n") && notChecked(across).contains("  - the changed lines of Java files in the Maven module svc: "
                            + "whether the change's test file (lib/tests/util.t) in another module runs them: the measuring run of this module ran only the change's tests in it\n"));
            Files.delete(r.resolve("lib/tests/util.t"));

            write(r, "tools/build.py", "print(1)\n");
            String py = both("code outside Maven")[0];
            check("lines: code outside any Maven module beside measured Java keeps the old line, as nothing measured it",
                    py.contains(LINES_SAID + "  JaCoCo recorded a run of 2 of the 3 changed lines it lists, in 2 files\n") && notChecked(py).contains("  - " + sdlc.check.Check.LINES_NOT_CHECKED + "\n"));
            Files.delete(r.resolve("tools/build.py"));

            write(r, "svc/lines.xml", linesReport(1, 0).replace("<sourcefile name=\"Moved.java\">" + jacocoLine(3, 1) + "</sourcefile>", ""));
            String unlisted = both("a file the report does not list")[0];
            check("lines: a changed file the report does not list is not measured, said so, and not counted; the other files are",
                    unlisted.contains(LINES_SAID + "  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n") && notChecked(unlisted).contains("  - " + sdlc.check.Check.LINES_NOT_CHECKED + "\n")
                    && unlisted.contains("\n  1 more changed line is not in JaCoCo's list of lines with code (")
                    && notChecked(unlisted).contains("  - the changed lines of Java files in the Maven module svc (svc/src/main/java/misplaced/Moved.java): not measured: "
                            + "JaCoCo's report does not list it\n"));
            write(r, "svc/lines.xml", linesReport(1, 0).replace("<sourcefile name=\"Moved.java\">" + jacocoLine(3, 1) + "</sourcefile>", "<sourcefile name=\"Moved.java\"><counter type=\"LINE\" missed=\"0\" covered=\"0\"/></sourcefile>"));
            String lineless = both("a file listed without lines")[0];
            check("lines: a changed file the report lists without lines is not measured, said so", notChecked(lineless).contains(
                    "  - the changed lines of Java files in the Maven module svc (svc/src/main/java/misplaced/Moved.java): not measured: JaCoCo's report lists it without line numbers"));
            check("lines: and its lines are not counted either: only the measured file's lines that are not in JaCoCo's count are said",
                    lineless.contains(LINES_SAID + "  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n") && lineless.contains("\n  1 more changed line is not in JaCoCo's list of lines with code ("));
            write(r, "svc/lines.xml", linesReport(1, 0).replace("<sourcefile name=\"Moved.java\">" + jacocoLine(3, 1) + "</sourcefile>", "<sourcefile name=\"Moved.java\"/>"));
            String noCode = both("a file the report lists with no code")[0];
            check("lines: a file the report lists with neither a line nor a counter is named as one JaCoCo lists no line of, with no claim on what it holds; its lines are not in the list, "
                    + "it is no file of 'in K files', and the old line stays", noCode.contains(LINES_SAID + "  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n      svc/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"
                            + "      svc/src/main/java/misplaced/Moved.java: JaCoCo's report lists no line of it\n  5 more changed lines are not in JaCoCo's list of lines with code (" + NOT_COUNTED + ").\n")
                    && !notChecked(noCode).contains("Moved.java") && notChecked(noCode).contains("  - " + sdlc.check.Check.LINES_NOT_CHECKED + "\n") && !noCode.contains("no code"));

            write(r, "svc/lines.xml", linesReport(1, 0).replace("<sourcefile name=\"Moved.java\">" + jacocoLine(3, 1), "<sourcefile name=\"Moved.java\">" + jacocoLine(3, 0)));
            String never = both("a file nothing of which was seen to run")[0];
            check("lines: a file of which JaCoCo recorded no run of any line is never counted, in any build: not measured, the causes said as examples only, and the old line stays",
                    never.contains(LINES_SAID + "  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n") && !never.contains("Moved.java: JaCoCo saw no run")
                    && notChecked(never).contains("  - " + sdlc.check.Check.LINES_NOT_CHECKED + "\n")
                    && notChecked(never).contains("  - the changed lines of Java files in the Maven module svc (svc/src/main/java/misplaced/Moved.java): not measured: JaCoCo recorded no run of any line "
                            + "of it (it lists 1 of its changed lines), and the check cannot tell why (" + NO_RUN + ")\n"));
            check("lines: a file of which one line ran and others not is counted, with the lines JaCoCo recorded no run of",
                    never.contains("      svc/src/main/java/demo/Calc.java: JaCoCo recorded no run of line 4\n"));
            write(r, "svc/lines.xml", linesReport(0, 0).replace(jacocoLine(2, 0) + jacocoLine(3, 0), jacocoLine(2, 1) + jacocoLine(3, 0)));
            String unchangedRan = both("a file of which only an unchanged line ran")[0];
            check("lines: a file of which a line ran, though none of its changed ones, was watched: it is counted, none of its changed lines ran",
                    unchangedRan.contains(LINES_SAID + "  JaCoCo recorded a run of 1 of the 3 changed lines it lists, in 2 files\n      svc/src/main/java/demo/Calc.java: JaCoCo recorded no run of lines 3-4\n")
                    && !unchangedRan.contains("nothing of it run"));

            write(r, "svc/lines.xml", JACOCO_HEAD + "<report name=\"svc\"><sessioninfo id=\"@SESSION@\" start=\"1\" dump=\"2\"/><package name=\"demo\"><sourcefile name=\"Other.java\">" + jacocoLine(3, 1) + "</sourcefile></package></report>");
            String none = both("a report that lists none of the changed files")[0];
            check("lines: where the report lists none of the changed files, each is said as not listed, and nothing as having no changed line in the count",
                    !none.contains(LINES_SAID) && notChecked(none).contains("(svc/src/main/java/demo/Calc.java and 1 more): not measured: JaCoCo's report does not list them")
                    && !none.contains("none of its 0"));

            write(r, "svc/src/main/java/odd/Top.java", "class Top {\n    int t() { return 1; }\n}\n");
            write(r, "svc/lines.xml", linesReport(1, 0).replace("</report>", "<package name=\"\"><sourcefile name=\"Top.java\">" + jacocoLine(2, 1) + "</sourcefile></package></report>"));
            String top = both("a class without a package line")[0];
            check("lines: a file without a package line is a class of the default package, whatever its folder", top.contains(LINES_SAID + "  JaCoCo recorded a run of 3 of the 4 changed lines it lists, in 3 files\n"));
            Files.delete(r.resolve("svc/src/main/java/odd/Top.java"));
            write(r, "svc/lines.xml", linesReport(1, 0));

            write(r, "svc/target/site/jacoco/jacoco.xml/keep", "x");
            check("lines: a folder where JaCoCo writes its report is said so, not read", notChecked(both("a folder at the report's path")[0]).contains(
                    "the Maven module svc: not measured: the copy has a folder where JaCoCo writes its report\n"));
            try (Stream<Path> s = Files.walk(r.resolve("svc/target"))) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }

            closes(r);

            write(r, "svc/lines.log", "[INFO] argLine set to -javaagent:/m2/org.jacoco.agent-0.8.16-runtime.jar=destfile=@EXEC@,append=true,sessionid=@SESSION@\n"
                    + "[INFO] argLine set to -javaagent:/m2/org.jacoco.agent-0.8.16-runtime.jar=destfile=@EXEC@,append=true,sessionid=@SESSION@,excludes=demo/Calc*\n"
                    + "[INFO] Loading execution data file @EXEC@\n");
            check("lines: the agent the run's log shows is read: one with options of the build's own makes the module not measured, said so", notChecked(both("the build's own agent options")[0]).contains(
                    "  - the changed lines of Java files in the Maven module svc: not measured: the build sets JaCoCo's agent itself (excludes) and can leave classes or runs out of the watch\n"));
            write(r, "svc/lines.log", "[INFO] argLine set to -javaagent:/m2/org.jacoco.agent-0.8.16-runtime.jar=destfile=@EXEC@,append=true,sessionid=@SESSION@\n[INFO] Loading execution data file @EXEC@\n");
            check("lines: a log that shows only the check's own agent and data file is measured", both("the check's own agent in the log")[0].contains(LINES_SAID + "  JaCoCo recorded a run of 2 of the 3 changed lines it lists, in 2 files\n"));
            Files.delete(r.resolve("svc/lines.log"));

            String own = "<sessioninfo id=\"@SESSION@\" start=\"1\" dump=\"2\"/>";
            write(r, "svc/lines.xml", linesReport(1, 0).replace(own, own + "<sessioninfo id=\"9d535d0348a6-fd434118\" start=\"1\" dump=\"2\"/>"));
            check("lines: a report that read a run the check's agent did not write is not measured, the session named", notChecked(both("a session of another agent")[0]).contains(
                    "  - the changed lines of Java files in the Maven module svc: not measured: the data JaCoCo's report read holds a run that the check's agent did not write (session 9d535d0348a6-fd434118)\n"));
            write(r, "svc/lines.xml", linesReport(1, 0).replace(own, ""));
            check("lines: a report that names no session is not measured", notChecked(both("no session")[0]).contains(
                    "  - the changed lines of Java files in the Maven module svc: not measured: JaCoCo's report names no session, so whose runs it read is not known\n"));
            write(r, "svc/lines.xml", linesReport(1, 0).replace(own, own + own));
            check("lines: a report of two runs, both of the check's own agent, is measured", both("two runs of the check's agent")[0].contains(LINES_SAID + "  JaCoCo recorded a run of 2 of the 3 changed lines it lists, in 2 files\n"));
            write(r, "svc/lines.xml", linesReport(1, 0));

            write(r, "svc/src/main/java/a/X.java", "package demo;\nclass X {\n    int x() { return 3; }\n}\n");
            check("lines: two changed files of one package line and name are not measured, both named, and the other files are", notChecked(both("two files one key")[0]).contains(
                    "  - the changed lines of Java files in the Maven module svc (svc/src/main/java/a/X.java): not measured: the copy holds 2 files named X.java with the package line demo "
                            + "(svc/src/main/java/a/X.java, svc/src/main/java/b/X.java), and JaCoCo's report names a source file by its package and name only\n"));
            write(r, "svc/src/main/java/a/X.java", "package demo;\nclass X {\n    int x() { return 1; }\n}\n");

            write(r, "svc/src/main/java/demo/Cr.java", "package demo;\nclass Cr {\n    // a\r// b\n    int c() { return 1; }\n}\n");
            check("lines: a changed file with a CR that no LF follows is not measured: Java and git count its lines apart", notChecked(both("a lone CR")[0]).contains(
                    "  - the changed lines of Java files in the Maven module svc (svc/src/main/java/demo/Cr.java): not measured: its line ends (a CR without LF) are counted differently by Java and by git\n"));
            write(r, "svc/src/main/java/demo/Cr.java", "package demo;\r\nclass Cr {\r\n    int c() { return 1; }\r\n}\r\n");
            String crlf = both("CR LF")[0];
            check("lines: a file with CR LF line ends is not held back for its line ends", !crlf.contains("line ends (a CR without LF)") && crlf.contains("demo/Cr.java): not measured: JaCoCo's report does not list it"));
            Files.delete(r.resolve("svc/src/main/java/demo/Cr.java"));

            StringBuilder many = new StringBuilder(JACOCO_HEAD + "<report name=\"svc\"><sessioninfo id=\"@SESSION@\" start=\"1\" dump=\"2\"/><package name=\"caps\">");
            for (int i = 0; i < 22; i++) {
                write(r, "svc/src/main/java/caps/F" + i + ".java", "package caps;\n" + "// x\n".repeat(23));
                many.append("<sourcefile name=\"F").append(i).append(".java\">");
                for (int nr = 1; nr <= 24; nr++) many.append(jacocoLine(nr, nr % 2 == 0 ? 1 : 0));
                many.append("</sourcefile>");
            }
            write(r, "svc/lines.xml", linesReport(1, 0).replace("</report>", "") + many.substring(JACOCO_HEAD.length() + "<report name=\"svc\"><sessioninfo id=\"@SESSION@\" start=\"1\" dump=\"2\"/>".length()) + "</package></report>");
            String capped = both("many files and ranges")[0];
            check("lines: at most 10 ranges a file and 20 files are listed, the rest counted",
                    capped.contains("      svc/src/main/java/caps/F0.java: JaCoCo recorded no run of lines 1, 3, 5, 7, 9, 11, 13, 15, 17, 19 and 2 more\n")
                    && capped.contains("\n      and 3 more files with lines JaCoCo recorded no run of\n") && capped.contains("caps/F21.java: ") && !capped.contains("caps/F9.java"));
            StringBuilder empty = new StringBuilder();
            for (int i = 0; i < 22; i++) empty.append("<sourcefile name=\"F").append(i).append(".java\"/>");
            write(r, "svc/lines.xml", linesReport(1, 0).replace("</report>", "<package name=\"caps\">" + empty + "</package></report>"));
            String noLines = both("many files JaCoCo lists no line of")[0];
            check("lines: at most 20 files JaCoCo lists no line of are named, the rest counted",
                    noLines.split(": JaCoCo's report lists no line of it\n", -1).length == 21 && noLines.contains("\n      and 2 more files JaCoCo's report lists no line of\n"));
            for (int i = 0; i < 22; i++) Files.delete(r.resolve("svc/src/main/java/caps/F" + i + ".java"));
            write(r, "svc/lines.xml", linesReport(1, 0));

            write(r, "svc/src/main/java/demo/Bin.java", "package demo;\n\0\0\0\n");
            check("lines: a Java file git takes for a binary one is said as not measured", notChecked(both("a binary Java file")[0]).contains(
                    "  - the changed Java files (svc/src/main/java/demo/Bin.java): not measured: git takes it for a binary file, so it gives no lines of it\n"));
            Files.delete(r.resolve("svc/src/main/java/demo/Bin.java"));

            Path outside = Files.createTempDirectory("sdlc-lines-outside").toRealPath();
            Files.writeString(outside.resolve("jacoco.xml"), "OUTSIDE");
            Files.createDirectories(r.resolve("svc/target/site"));
            Files.createSymbolicLink(r.resolve("svc/target/site/jacoco"), outside);
            try {
                String linked = both("a committed link out of the copy")[0];
                check("lines: a report folder the change has as a link out of the copy is said so, and nothing outside is removed, written or read",
                        notChecked(linked).contains("the Maven module svc: not measured: the report folder of JaCoCo in the copy is a link out of it\n")
                        && Files.readString(outside.resolve("jacoco.xml")).equals("OUTSIDE") && !linked.contains(LINES_SAID));
            } finally {
                Files.delete(r.resolve("svc/target/site/jacoco"));
                Files.deleteIfExists(outside.resolve("jacoco.xml"));
                Files.delete(outside);
            }

            write(r, "svc/tests/idle.t", "idle: pass\n");
            String[] failing = both("a failing check");
            check("lines: a check that fails is measured as one that passes, and its exit code stays 1", code == 1 && failing[0].contains(LINES_SAID) && failing[1].equals("1"));
            Files.delete(r.resolve("svc/tests/idle.t"));

            int runs = Check.measuringRuns();
            report(Map.of("selftest-runner", "true", "runs", "1", "no-lines", "true"));
            report(Map.of("selftest-runner", "true", "runs", "1", "no-run", "true"));
            java.io.InputStream in = System.in;
            java.io.PrintStream err = System.err;
            try {
                System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
                System.setIn(new java.io.ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));
                Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
            } finally {
                System.setIn(in);
                System.setErr(err);
            }
            check("lines: --no-lines, --no-run and --stop-hook make no measuring run", Check.measuringRuns() == runs);

            for (String[] how : new String[][] {{"timeout", "the changed lines of Java files in the Maven module svc: not measured: the run timed out after 900 s"},
                    {"link", "the changed lines of Java files in the Maven module svc: not measured: the report folder of JaCoCo in the copy is a link out of it"},
                    {"throw", "the changed lines of Java files: not measured: the measurement stopped on an error (IllegalStateException: planted in the measurement)"},
                    {"error", "the changed lines of Java files: not measured: the measurement stopped on an error (StackOverflowError)"}}) {
                write(r, "svc/lines.how", how[0] + "\n");
                String said = both(how[0])[0];
                check("lines: " + how[0] + " in the measurement: one line under Not checked with why, beside the old one, and the report is whole",
                        !said.contains(LINES_SAID) && notChecked(said).contains("  - " + sdlc.check.Check.LINES_NOT_CHECKED + "\n  - " + how[1] + "\n")
                        && said.contains("  - any test this change did not add or edit\n"));
            }
            Files.delete(r.resolve("svc/lines.how"));

            write(r, "svc/lines.xml", "<!DOCTYPE report [<!ENTITY a \"x\">]><report name=\"&a;\"/>");
            String hostile = both("a hostile report")[0];
            check("lines: a report that cannot be read safely is said as not measured", notChecked(hostile).contains("the Maven module svc: not measured: JaCoCo's report cannot be read ("));
            Files.delete(r.resolve("svc/lines.xml"));
            write(r, "svc/target/site/jacoco/jacoco.xml", linesReport(1, 1));
            String stale = both("no report")[0];
            check("lines: a run that leaves no report is said as not measured, with where it was looked for, and an old report the change holds there is never read",
                    notChecked(stale).contains("the Maven module svc: not measured: JaCoCo wrote no report at svc/target/site/jacoco/jacoco.xml") && !stale.contains(LINES_SAID));
            try (Stream<Path> s = Files.walk(r.resolve("svc/target"))) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
            write(r, "svc/lines.xml", linesReport(1, 1));

            write(r, "lib/src/main/java/demo/Util.java", "package demo;\nclass Util {\n    int u() { return 2; }\n}\n");
            write(r, "svc/src/main/kotlin/demo/K.kt", "package demo\nfun k() = 1\n");
            String apart = both("lines in another module")[0];
            check("lines: lines in a module without the change's tests are not measured, said in one line; the measured module is still reported",
                    apart.contains(LINES_SAID + "  JaCoCo recorded a run of 3 of the 3 changed lines it lists, in 2 files\n")
                    && notChecked(apart).contains("  - " + sdlc.check.Check.LINES_NOT_CHECKED + "\n  - the changed lines of Java files in the Maven module lib: not measured: the lines are in another module than the tests\n"));
            check("lines: code of another language in a Maven module is said in one line", notChecked(apart).contains(
                    "  - the changed files of code in Maven modules that are not Java under src/main/java (svc/src/main/kotlin/demo/K.kt): not measured: this version measures Java under src/main/java only\n"));
            Files.delete(r.resolve("svc/src/main/kotlin/demo/K.kt"));
            write(r, "lib/src/main/java/demo/Util.java", "package demo;\nclass Util {\n    int u() { return 1; }\n}\n");

            write(r, "svc/src/main/java/demo/Calc.java", CALC0.replace("}\n}", "}\n    // only a comment\n}"));
            Files.delete(r.resolve("svc/src/main/java/misplaced/Moved.java"));
            write(r, "svc/src/main/java/demo/Old.java", "package demo;\nclass Old {\n    int x() { return 1; }\n    int y() { return 2; }\n}\n");
            write(r, "svc/lines.xml", JACOCO_HEAD + "<report name=\"svc\"><sessioninfo id=\"@SESSION@\" start=\"1\" dump=\"2\"/><package name=\"demo\"><sourcefile name=\"Calc.java\">" + jacocoLine(2, 0) + jacocoLine(3, 1)
                    + "<counter type=\"LINE\" missed=\"1\" covered=\"1\"/></sourcefile></package></report>");
            String comment = both("only a comment")[0];
            check("lines: a module where none of the changed lines is in JaCoCo's list of lines with code: nothing was measured, the old line stays, with why",
                    !comment.contains(LINES_SAID) && notChecked(comment).contains("  - " + sdlc.check.Check.LINES_NOT_CHECKED + "\n  - the changed lines of Java files in the Maven module svc "
                            + "(svc/src/main/java/demo/Calc.java): not measured: none of its 1 changed line is in JaCoCo's list of lines with code (" + NOT_COUNTED + ")\n"));

            write(r, "svc/src/main/java/demo/Calc.java", CALC0);
            write(r, "svc/src/main/java/demo/Old.java", "package demo;\nclass Old {\n    int x() { return 1; }\n}\n");
            String[] removedOnly = both("only removed lines");
            check("lines: a module whose changed Java files only lose lines gets no measuring run, and nothing is said of it",
                    removedOnly[1].equals("0") && !removedOnly[0].contains(LINES_SAID) && !notChecked(removedOnly[0]).contains("not measured"));
            write(r, "svc/src/main/java/demo/Old.java", "package demo;\nclass Old {\n    int x() { return 1; }\n    int y() { return 2; }\n}\n");

            Files.delete(r.resolve("svc/tests/calc.t"));
            String[] untested = both("no test file");
            check("lines: a change with no test file makes no measuring run and keeps the old line", untested[1].equals("0") && !untested[0].contains(LINES_SAID));

            write(r, "svc/tests/calc.t", "halves: needs fixed\n");
            write(r, "svc/src/main/java/demo/Calc.java", CALC1);
            commit(r, "the change");
            runs = Check.measuringRuns();
            report(Map.of("selftest-runner", "true", "runs", "1", "since", "1d"));
            check("lines: --since makes no measuring run", Check.measuringRuns() == runs);
        } finally {
            try (Stream<Path> s = Files.walk(r)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static int code;

    private static final String HANG = "tests/jvm/a/HangTest.java", BESIDE = "tests/jvm/a/SideTest.java";
    private static final String HANG0 = "package a;\nzero: pass\n", SIDE0 = "package a;\nsideZero: pass\n";
    private static final String HANG1 = "package a;\nzero: pass\nhalves: needs fixed\nidle: pass\nlocks: hang-unless fixed\n", SIDE1 = "package a;\nsideZero: pass\nsideHalves: needs fixed\n";
    private static final String WAS = "before the change the file timed out after 100 s; ";
    private static final String ALONE = "ran alone on both sides, as before the change its file did not end within 100 s";

    // The run before the change does not end: each method the file reports after the change is run alone, after the change and then before it.
    private static void alone(Path repo) throws IOException {
        Files.createDirectories(repo);
        try {
            Check.standInTime(true);
            write(repo, "prod.txt", "v1\n");
            write(repo, HANG, HANG0);
            write(repo, BESIDE, SIDE0);
            git(repo, "init", "-q", "-b", "main");
            commit(repo, "base");
            Ctx.init(repo);
            write(repo, "prod.txt", "v1\nfixed\n");
            write(repo, HANG, HANG1);
            write(repo, BESIDE, SIDE1);
            Map<String, String> once = Map.of("selftest-runner", "true", "runs", "1", "timeout", "100");
            String r = report(once);
            java.util.List<String> runs = Check.aloneRuns();
            check("alone: a file that did not end before the change, and the file run beside it, are judged test by test from single runs: the tests that fail before and pass after",
                    r.contains("  2 fail before the change and pass after it\n      tests/jvm/a/HangTest.java  [self test]\n        halves: " + ALONE + "\n"
                            + "      tests/jvm/a/SideTest.java  [self test]\n        sideHalves: " + ALONE + "\n"));
            check("alone: a new test that passes on both sides, run alone, fails the check as it does without a time-out, and the test that did not end is not counted as passing",
                    r.contains("the file reports 3 tests it did not have, and 1 of its tests does not pass on both sides, and 1 of its tests has no result before the change: at least 1 new test passes before and after. Under names the file did not "
                            + "have, 1 passes before and after (idle)") && code == 1);
            check("alone: a test whose single run before the change did not end could not be judged, with the bound of that run",
                    r.contains("  1 could not be judged\n      tests/jvm/a/HangTest.java  [self test]\n        locks: " + WAS + "run alone (a.HangTest#locks), it did not end before the change within 60 s\n"));
            check("alone: the tests that were already there are counted as passing on both sides from their single runs",
                    r.contains("  2 tests that were already in the edited files pass before and after (not counted); of them, 2 ran alone on both sides, as before the change "
                            + "their test files did not end within 100 s\n"));
            check("alone: each method runs alone after the change, then before it, in the order of the file's cases; a run before the change may take ten times the run after it, "
                    + "at least 60 s, and all single runs share the time bound of one run", runs.equals(java.util.List.of("after a.HangTest#halves 100", "before a.HangTest#halves 60",
                    "after a.HangTest#idle 96", "before a.HangTest#idle 60", "after a.HangTest#locks 92", "before a.HangTest#locks 60", "after a.HangTest#zero 30", "before a.HangTest#zero 28",
                    "after a.SideTest#sideHalves 26", "before a.SideTest#sideHalves 24", "after a.SideTest#sideZero 22", "before a.SideTest#sideZero 20")));
            check("alone: no line says the file reported nothing or differed from run to run", !r.contains("reports no tests") && !r.contains("from run to run") && !r.contains("not found"));

            write(repo, HANG, HANG1 + "alone takes 7\n");
            String counted = report(once);
            java.util.List<String> slow = Check.aloneRuns();
            check("alone: a single run before the change may take ten times what it took after the change", slow.get(1).equals("before a.HangTest#halves 70"));
            check("alone: the count of new tests says apart the tests with no result before the change, and still counts them as not passing on both sides",
                    counted.contains("        idle: passes before and after, but it cannot be told whether it is a new test: the file reports 3 tests it did not have, and 1 of its tests "
                            + "does not pass on both sides, and 2 of its tests have no result before the change. It may be a new test that does not test the change, or a test the "
                            + "file had: a test moved to this name by one put in before it, where cases are named by their place (the new tests then being among the 3 that do not "
                            + "pass on both sides or have no result before the change); the tests counted as passing before and after " + ALONE + "\n") && code == 0);
            check("alone: and never more than the time left for single runs, and none is started when nothing is left",
                    slow.contains("before a.HangTest#locks 65") && slow.size() == 6 && slow.stream().noneMatch(x -> x.contains("#zero")));
            check("alone: a single run that was stopped at the time that was left, 65 s where its bound would have been 70 s, did not end: that is more than the same run took after the change",
                    counted.contains("        locks: " + WAS + "run alone (a.HangTest#locks), it did not end before the change within 65 s\n") && !counted.contains("it was stopped"));
            write(repo, HANG, HANG1);

            String spent = report(Map.of("selftest-runner", "true", "runs", "1", "timeout", "5"));
            java.util.List<String> few = Check.aloneRuns();
            check("alone: what the shared time does not reach is said as before, with the reason it was not run alone",
                    spent.contains("        locks: before the change the file timed out after 5 s; it was not run alone, as the time for single runs was used up\n")
                    && spent.contains("        idle: before the change the file timed out after 5 s; it was run alone after the change, and not before it, as the time for single runs was used up\n")
                    && few.equals(java.util.List.of("after a.HangTest#halves 5", "before a.HangTest#halves 3", "after a.HangTest#idle 1")));
            check("alone: and a test that was reached in full is still judged", spent.contains("        halves: ran alone on both sides, as before the change its file did not end within 5 s\n"));

            String usedUp = ", as the time for single runs was used up\n";
            write(repo, HANG, HANG1 + "alone needs 4\n");
            String shortAfter = report(Map.of("selftest-runner", "true", "runs", "1", "timeout", "19"));
            java.util.List<String> singles = Check.aloneRuns();
            check("alone: a single run that was stopped at the time that was left, less than the single run before it took, is not said not to end: its time was used up",
                    shortAfter.contains("        locks: before the change the file timed out after 19 s; run alone (a.HangTest#locks) after the change, it was stopped after 3 s" + usedUp)
                    && !shortAfter.contains("it did not end after the change") && singles.equals(java.util.List.of("after a.HangTest#halves 19", "before a.HangTest#halves 15",
                            "after a.HangTest#idle 11", "before a.HangTest#idle 7", "after a.HangTest#locks 3")));
            check("alone: and such a test could not be judged, as a test whose single run did not end; the test after it is not run alone, and the check does not fail",
                    shortAfter.contains("  5 could not be judged\n      tests/jvm/a/HangTest.java  [self test]\n        locks: before the change the file timed out after 19 s; run alone (a.HangTest#locks) after "
                            + "the change, it was stopped after 3 s" + usedUp + "        zero: before the change the file timed out after 19 s; it was not run alone" + usedUp)
                    && shortAfter.contains("  1 fails before the change and passes after it\n      tests/jvm/a/HangTest.java  [self test]\n        halves: ran alone on both sides, as before the change "
                            + "its file did not end within 19 s\n") && code == 0);
            String shortBefore = report(Map.of("selftest-runner", "true", "runs", "1", "timeout", "21"));
            singles = Check.aloneRuns();
            check("alone: a single run before the change that was stopped with less time than the same run took after it says that its time was used up, also where it would not have ended",
                    shortBefore.contains("        locks: before the change the file timed out after 21 s; run alone (a.HangTest#locks) before the change, it was stopped after 1 s" + usedUp)
                    && !shortBefore.contains("it did not end before the change") && singles.subList(4, singles.size()).equals(java.util.List.of("after a.HangTest#locks 5", "before a.HangTest#locks 1")));
            String under = report(Map.of("selftest-runner", "true", "runs", "1", "timeout", "23")), level = report(Map.of("selftest-runner", "true", "runs", "1", "timeout", "24"));
            singles = Check.aloneRuns();
            check("alone: with one second less than its run after the change took, a single run before the change was stopped as the time was used up; with as much, it did not end",
                    under.contains("        locks: before the change the file timed out after 23 s; run alone (a.HangTest#locks) before the change, it was stopped after 3 s" + usedUp)
                    && level.contains("        locks: before the change the file timed out after 24 s; run alone (a.HangTest#locks), it did not end before the change within 4 s\n")
                    && singles.contains("before a.HangTest#locks 3") && singles.contains("before a.HangTest#locks 4"));
            String whole = report(Map.of("selftest-runner", "true", "runs", "1", "timeout", "3"));
            check("alone: the first single run, stopped at the whole time bound, did not end within it: no single run used up its time",
                    whole.contains("        halves: before the change the file timed out after 3 s; run alone (a.HangTest#halves), it did not end after the change within 3 s\n")
                    && Check.aloneRuns().equals(java.util.List.of("after a.HangTest#halves 3")));
            write(repo, HANG, "package a;\nhalves: needs fixed\nstuck: alone-hangs\nwait: hang-together-unless fixed\nalone needs 4\n");
            under = report(Map.of("selftest-runner", "true", "runs", "1", "timeout", "11"));
            level = report(Map.of("selftest-runner", "true", "runs", "1", "timeout", "12"));
            singles = Check.aloneRuns();
            check("alone: so with a single run after the change: one second less than the single run before it took, and its time was used up; as much, and it did not end",
                    under.contains("        stuck: before the change the file timed out after 11 s; run alone (a.HangTest#stuck) after the change, it was stopped after 3 s" + usedUp)
                    && level.contains("        stuck: before the change the file timed out after 12 s; run alone (a.HangTest#stuck), it did not end after the change within 4 s\n")
                    && singles.contains("after a.HangTest#stuck 3") && singles.contains("after a.HangTest#stuck 4"));
            write(repo, HANG, HANG1 + "lost: alone-hangs\n");
            String lost = report(once);
            check("alone: what a single run that did not end took is not the measure of the single run after it: stopped at 30 s after one that did not end within 60 s, it did not end",
                    lost.contains("        lost: " + WAS + "run alone (a.HangTest#lost), it did not end after the change within 30 s\n")
                    && lost.contains("        locks: " + WAS + "run alone (a.HangTest#locks), it did not end before the change within 60 s\n") && !lost.contains("it was stopped"));
            write(repo, HANG, HANG1);

            Check.aloneRuns();
            write(repo, HANG, HANG1 + "lonely: alone-fails\n");
            String lonely = report(once);
            check("alone: a test that gives alone after the change another result than with its file could not be judged, and is never said to fail before",
                    lonely.contains("        lonely: " + WAS + "run alone after the change it failed, and with its file it passed\n") && !lonely.contains("lonely: fails"));

            write(repo, HANG, HANG1 + "rows(int)[1]: needs fixed\nrows(int)[2]: alone-gone\nquiet: alone-gone\nbroke: alone-broken-unless fixed\nstuck: alone-hangs\n");
            String gone = report(once);
            check("alone: rows of one method run together, and one the single run does not report could not be judged",
                    gone.contains("        rows(int)[1]: " + ALONE + "\n") && gone.contains("        rows(int)[2]: " + WAS + "run alone after the change, it reported no test of this name\n"));
            check("alone: a single run after the change that does not end could not be judged, with its bound",
                    gone.contains("        stuck: " + WAS + "run alone (a.HangTest#stuck), it did not end after the change within ") && !gone.contains("        stuck: ran alone"));
            check("alone: and it did not end where its bound was the time that was left, 20 s, as the single run before it took 2 s",
                    gone.contains("        stuck: " + WAS + "run alone (a.HangTest#stuck), it did not end after the change within 20 s\n") && !gone.contains("it was stopped"));
            check("alone: a single run that reports no test could not be judged", gone.contains("        quiet: " + WAS + "run alone after the change, it reported no test\n"));
            check("alone: a single run the build did not make could not be judged, with what the build said",
                    gone.contains("        broke: " + WAS + "run alone before the change, it gave no result: did not run (Maven exit 1: a stand-in failure)\n"));

            Check.aloneRuns();
            write(repo, HANG, HANG1 + "a.HangTest$Inner::deep: needs fixed\nb.Other::far: pass\n: pass\nwe-ird: pass\n");
            String names = report(once);
            java.util.List<String> nested = Check.aloneRuns();
            check("alone: a nested class is run alone as a class of its own", names.contains("        deep: " + ALONE + "\n") && nested.contains("after a.HangTest$Inner#deep 26")
                    && nested.contains("before a.HangTest$Inner#deep 24"));
            check("alone: a case of another class is not run alone",
                    names.contains("        far: " + WAS + "it was not run alone: it is reported under the class b.Other, which is not the file's class or one nested in it\n"));
            check("alone: a case with an empty name names no method and is not run alone", names.contains(WAS + "it was not run alone: its reported name is empty, so it names no method\n"));
            check("alone: a name with characters that cannot be passed to the build is not run alone",
                    names.contains("        we-ird: " + WAS + "it was not run alone: its class or method name has characters that cannot be passed to Maven safely\n")
                    && nested.stream().noneMatch(x -> x.contains("we-ird") || x.contains("Other")));

            write(repo, HANG, HANG1 + "boom: alone-throws\n");
            String thrown = report(once);
            check("alone: a failure inside the single runs leaves the answer of a file that did not end",
                    thrown.contains("        halves: before the change the file timed out after 100 s\n") && thrown.contains("        locks: before the change the file timed out after 100 s\n")
                    && !thrown.contains("halves: ran alone") && thrown.contains("        sideHalves: " + ALONE + "\n"));

            Check.aloneRuns();
            write(repo, HANG, HANG1 + "flip: hang-once-unless fixed\nflop: hang-later-unless fixed\n");
            String twice = report(Map.of("selftest-runner", "true", "runs", "2", "timeout", "800"));
            java.util.List<String> again = Check.aloneRuns();
            check("alone: with --runs 2 the single runs are made again, not the run that did not end, and a test that passes the rules in both is said in 2 of 2 runs",
                    twice.contains("  2 fail before the change and pass after it, in 2 of 2 runs\n      tests/jvm/a/HangTest.java  [self test]\n        halves: " + ALONE.replace("100", "800") + "\n")
                    && again.stream().filter(x -> x.startsWith("before a.HangTest#halves")).count() == 2);
            check("alone: a single run that ends in one run and not in another is said as that, not as a result that differs",
                    twice.contains("        flip: in one run it ran alone on both sides; in another, " + WAS.replace("100", "800") + "run alone (a.HangTest#flip), it did not end before the change within 60 s\n")
                    && twice.contains("        flop: in one run it ran alone on both sides; in another, " + WAS.replace("100", "800") + "run alone (a.HangTest#flop), it did not end before the change within 60 s\n")
                    && !twice.contains("in one run and not in another") && !twice.contains("reported differently"));

            write(repo, HANG, HANG1 + "late: pass-later\n");
            String later = report(Map.of("selftest-runner", "true", "runs", "2", "timeout", "800"));
            check("alone: a test the file reports after the change only in a later run is not said to have run alone where it did not, nor to be missing before the change",
                    later.contains("        late: before the change the file timed out after 800 s; run alone before the change, it reported no test\n")
                    && !later.contains("late: in one run") && !later.contains("not found before the change") && !later.contains("did not exist"));
            write(repo, HANG, HANG1 + "wob: alone-once-fails-unless fixed\nthr: alone-once-throws-unless fixed\ntwin: alone-twins-unless fixed\n");
            String varied = report(Map.of("selftest-runner", "true", "runs", "2", "timeout", "800"));
            String note = "; " + ALONE.replace("100", "800") + "\n";
            check("alone: a single run before the change that failed in one run and not in another says so, and that it ran alone and why",
                    varied.contains("        wob: failed before the change in one run and not in another" + note));
            check("alone: a single run before the change that threw in one run and not in another says so, and that it ran alone and why",
                    varied.contains("        thr: threw before the change in one run and not in another" + note));
            check("alone: a test that threw before the change in its single runs, another exception in each, says what it threw, and that it ran alone and why",
                    varied.contains("        twin: before the change it threw a.ValidationException, not an assertion; in another run, before the change it threw b.ValidationException, "
                            + "not an assertion" + note) || varied.contains("        twin: before the change it threw b.ValidationException, not an assertion; in another run, before the change "
                            + "it threw a.ValidationException, not an assertion" + note));

            write(repo, HANG, HANG1);
            write(repo, "tests/jvm/b/OneTest.java", "package b;\nx: needs fixed\n");
            write(repo, "tests/jvm/b/TwoTest.java", "package b;\ny: needs fixed\nz: module-needs fixed\n");
            String mixedRuns = report(Map.of("selftest-runner", "true", "runs", "2", "timeout", "800"));
            check("alone: in a repeat, the single runs before the change see the change's test files, also after a file was run alone because the others do not compile beside it",
                    mixedRuns.contains("      tests/jvm/a/HangTest.java  [self test]\n        halves: " + ALONE.replace("100", "800") + "\n")
                    && mixedRuns.contains("in 2 of 2 runs") && !mixedRuns.contains("halves: in one run") && !mixedRuns.contains("reported no test of this name"));
            Files.delete(repo.resolve("tests/jvm/b/OneTest.java"));
            Files.delete(repo.resolve("tests/jvm/b/TwoTest.java"));
            Check.aloneRuns();
            write(repo, HANG, HANG1.replace("locks: hang-unless fixed", "locks: hang-unless never"));
            String afterToo = report(once);
            check("alone: a file that does not end on either side is not run alone", afterToo.contains("could not be run after the change: timed out after 100 s") && Check.aloneRuns().stream().noneMatch(x -> x.contains("HangTest")));
            write(repo, HANG, HANG1.replace("locks: hang-unless fixed", "locks: hang-with fixed"));
            String afterOnly = report(once);
            check("alone: a file that does not end only after the change is not run alone: the run after the change is never narrowed",
                    afterOnly.contains("      tests/jvm/a/HangTest.java  [self test]\n        could not be run after the change: timed out after 100 s\n")
                    && Check.aloneRuns().stream().noneMatch(x -> x.contains("HangTest")));

            write(repo, HANG, "package a;\nzero: pass\nhalves: needs fixed\nlocks: hang-unless fixed\n");
            write(repo, BESIDE, SIDE0);
            String unknownOnly = report(once);
            check("alone: what could not be judged from single runs does not fail the check by itself",
                    unknownOnly.contains("        locks: " + WAS + "run alone (a.HangTest#locks), it did not end before the change within 60 s\n") && unknownOnly.contains("        halves: " + ALONE) && code == 0);
            write(repo, "docs/mandates/hang.json", "{\"mandate\": \"v0\", \"id\": \"hang\", \"intent\": \"Halves\", \"scope\": {\"paths\": [\"prod.txt\", \"tests/jvm/a/HangTest.java\"]}, "
                    + "\"oracle\": {\"scenarios\": [\"tests/jvm/a/HangTest.java\"]}}\n");
            String mandate = report(Map.of("selftest-runner", "true", "runs", "1", "timeout", "100", "mandate", "hang"));
            check("alone: a mandate's own tests line is unknown, not violated, for a test that did not end",
                    mandate.contains("  unknown   the change's own tests: 1 fails before it and passes after it") && mandate.contains("1 of the change's tests could not be judged"));
            check("alone: the mandate's lines of a test judged from single runs say that it ran alone, and why",
                    mandate.contains("the change's own tests: 1 fails before it and passes after it (0 approved with the mandate, 1 written with the change; it ran alone on both sides, "
                            + "as before the change its test file did not end within 100 s)")
                    && mandate.contains("tests/jvm/a/HangTest.java  halves: fails before, passes after (a test written with the change; it ran alone on both sides, as before the change "
                            + "its test file did not end within 100 s)"));
            write(repo, HANG, "package a;\nzero: pass\nhalves: needs fixed\nlocks: hang-unless fixed\nbang: error-unless fixed\n");
            write(repo, "tests/jvm/a/NewTest.java", "package a;\nfine: pass\n");
            write(repo, "docs/mandates/hang.json", "{\"mandate\": \"v0\", \"id\": \"hang\", \"intent\": \"Halves\", \"scope\": {\"paths\": [\"prod.txt\", \"tests/jvm/a/HangTest.java\", "
                    + "\"tests/jvm/a/NewTest.java\"]}, \"oracle\": {\"scenarios\": [\"tests/jvm/a/HangTest.java\"]}}\n");
            String mandate2 = report(Map.of("selftest-runner", "true", "runs", "1", "timeout", "100", "mandate", "hang"));
            String note1 = "it ran alone on both sides, as before the change its test file did not end within 100 s";
            check("alone: the mandate's line of a new test that passes before and after, judged from single runs, says that it ran alone, and why",
                    mandate2.contains("tests/jvm/a/NewTest.java  fine: passes before and after, so it does not test the change (" + note1 + ")\n"));
            String bangLine = mandate2.lines().filter(l -> l.contains("HangTest.java  bang:")).findFirst().orElse("");
            check("alone: the mandate's line of a test that fails before by an exception, judged from single runs, says once that it ran alone",
                    bangLine.contains("bang: fails before by an exception, not by a check (threw IllegalStateException before the change), passes after (a test written with the change; "
                            + note1 + ")") && bangLine.split("ran alone", -1).length == 2);
            Files.delete(repo.resolve("tests/jvm/a/NewTest.java"));
            Files.delete(repo.resolve("docs/mandates/hang.json"));
            write(repo, HANG, HANG1);
            write(repo, BESIDE, SIDE1);
            write(repo, "tests/jvm/a/NewTest.java", "package a;\nfine: pass\n");
            String fine = " (it ran alone on both sides, as before the change its test file did not end within 100 s)";

            java.io.InputStream in = System.in;
            java.io.PrintStream err = System.err;
            ByteArrayOutputStream reasons = new ByteArrayOutputStream();
            try {
                System.setErr(new PrintStream(reasons, true, StandardCharsets.UTF_8));
                System.setIn(new java.io.ByteArrayInputStream("{\"stop_hook_active\": false}".getBytes(StandardCharsets.UTF_8)));
                int hook = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true", "timeout", "100"));
                String said = reasons.toString(StandardCharsets.UTF_8);
                check("alone: the stop hook blocks on the new test that passes on both sides, and not on the test that did not end", hook == 2 && said.contains("(idle)") && !said.contains("locks"));
                check("alone: the stop hook says of a test judged from single runs that it ran alone, and why",
                        said.contains("passes with and without your change, so it does not test it: tests/jvm/a/NewTest.java \u00bb fine" + fine + "\n"));
            } finally {
                System.setIn(in);
                System.setErr(err);
            }
            commit(repo, "the fix");
            write(repo, "prod.txt", "v1\nfixed\nv3\n");
            write(repo, BESIDE, "package a;\nsideZero: hang-together-unless v3\nsideHalves: needs fixed\n");
            commit(repo, "old only");
            write(repo, "prod.txt", "v1\nfixed\nv3\nv4\n");
            write(repo, "tests/jvm/a/ErrTest.java", "package a;\nbang: error-unless v4\nwait: hang-together-unless v4\n");
            commit(repo, "by error");
            String since = report(Map.of("selftest-runner", "true", "since", "1d", "timeout", "100", "runs", "1"));
            check("alone: --since says of a commit with only old tests, judged from single runs, that they ran alone, and why",
                    since.contains("    tests: only tests that were already there, passing on both sides; of them, 2 ran alone on both sides, as before the change their test file did "
                            + "not end within 100 s\n"));
            check("alone: the summary of --since says how many of the tests it counts ran alone, and why",
                    since.contains("  6 of the tests counted above ran alone on both sides, as before their commit the run of their test file did not end within 100 s\n"));
            String errLine = since.lines().filter(l -> l.contains("ErrTest.java  bang")).findFirst().orElse("");
            check("alone: --since's line of a test that fails before by an exception says once that it ran alone",
                    errLine.equals("        fails before by an exception, passes after: tests/jvm/a/ErrTest.java  bang" + fine + ": threw IllegalStateException before the change"));
            check("alone: --since counts the test that did not end as could not be judged, and says how many of its tests ran alone, and why",
                    since.contains("    tests: 2 fail before and pass after; at least 2 new, pass on both sides; 1 could not be judged; of them, 4 ran alone on both sides, as before the change "
                            + "their test files did not end within 100 s\n") && since.contains("  1 could not be judged; 0 fail after their commit\n"));
            check("alone: --since says of a test judged from single runs that does not test the change that it ran alone, and why",
                    since.contains("        does not test the change: tests/jvm/a/NewTest.java  fine" + fine + "\n"));
        } finally {
            Check.standInTime(false);
            try (Stream<Path> s = Files.walk(repo)) {
                for (Path x : s.sorted(Comparator.reverseOrder()).toList()) {
                    x.toFile().setWritable(true);
                    Files.deleteIfExists(x);
                }
            }
        }
    }

    private static boolean lostSaid(String report) {
        return report.contains(" that ran before the change does not run now\n") || report.contains(" that ran before the change do not run now\n");
    }

    private static String report(Map<String, String> options) {
        PrintStream out = System.out;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        System.setOut(new PrintStream(sink, true, StandardCharsets.UTF_8));
        try {
            code = Check.run(options);
        } finally {
            System.setOut(out);
        }
        return sink.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    // Other files of a changed file's name and package line anywhere in the copy after the run, tracked or not: JaCoCo's report names a source file by package and name only.
    private static void namesakes() throws IOException {
        Path c = Files.createTempDirectory("sdlc-namesakes").toRealPath();
        Path outside = Files.createTempDirectory("sdlc-namesakes-out").toRealPath();
        try {
            String x = "svc/src/main/java/demo/X.java";
            java.util.List<String> changed = java.util.List.of(x);
            write(c, x, "package demo;\nclass X {}\n");
            write(c, "svc/src/main/java/other/X.java", "/* package demo; */\n// package demo;\npackage other;\nclass X { String s = \"package demo;\"; }\n");
            write(c, ".git/demo/X.java", "package demo;\nclass X {}\n");
            write(outside, "X.java", "package demo;\nclass X {}\n");
            Files.createSymbolicLink(c.resolve("svc/linked"), outside);
            check("lines: a file of the same name whose package line is another (one in a comment or a string is no package line) is no namesake, nor is one under .git or behind a link",
                    sdlc.check.Lines.aloneOf(c, changed, 1000, 60).equals("kept " + x));
            Files.write(c.resolve(x), "package demo;\n// caf\u00e9\nclass X {}\n".getBytes(StandardCharsets.ISO_8859_1));
            check("lines: a changed file in Latin-1, whose package line the check cannot read as UTF-8, is not measured, said why",
                    sdlc.check.Lines.aloneOf(c, changed, 1000, 60).equals("kept ; the changed lines of Java files in the Maven module svc (" + x + "): not measured: "
                            + "the check could not read its package line (it is not text in UTF-8)"));
            write(c, x, "package demo;\nclass X {}\n");
            write(c, "svc/target/generated-sources/gen/b/X.java", "package demo;\nclass Z {}\n");
            check("lines: a file of the same name and package line that the build wrote, in no source folder of the module's own, makes the changed file not measured, with both named",
                    sdlc.check.Lines.aloneOf(c, changed, 1000, 60).equals("kept ; the changed lines of Java files in the Maven module svc (" + x + "): not measured: the copy holds 2 files named X.java "
                            + "with the package line demo (svc/src/main/java/demo/X.java, svc/target/generated-sources/gen/b/X.java), and JaCoCo's report names a source file by its package and name only"));
            Files.delete(c.resolve("svc/target/generated-sources/gen/b/X.java"));
            Files.createSymbolicLink(c.resolve("svc/X.java"), outside.resolve("X.java"));
            check("lines: a link of the same name, which the check does not read through, is taken as a namesake", sdlc.check.Lines.aloneOf(c, changed, 1000, 60)
                    .contains("not measured: the copy holds 2 files named X.java with the package line demo, or one the check could not read (svc/X.java, svc/src/main/java/demo/X.java)"));
            Files.delete(c.resolve("svc/X.java"));
            check("lines: the look through the copy stops at its limit of entries, and of time, and then the changed files are not measured",
                    sdlc.check.Lines.aloneOf(c, changed, 5, 60).equals("kept ; the changed lines of Java files in the Maven module svc (" + x + "): not measured: "
                            + "the copy holds more than 5 files and folders, more than the check looks through for files of the same name")
                    && sdlc.check.Lines.aloneOf(c, changed, 1000, 0).endsWith("not measured: the look through the copy for files of the same name took longer than 0 s"));
            for (int i = 0; i < 100; i++) write(c, "svc/many/p" + i + "/X.java", "package p" + i + ";\nclass X {}\n");
            check("lines: more than 100 files of one name are more than the check reads: the changed file is not measured", sdlc.check.Lines.aloneOf(c, changed, 1000, 60)
                    .endsWith("(" + x + "): not measured: the copy holds more than 100 files named X.java, more than the check reads for files of the same package and name"));
        } finally {
            for (Path root : java.util.List.of(c, outside)) {
                try (Stream<Path> s = Files.walk(root)) {
                    for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
                }
            }
        }
    }

    private static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        sdlc.util.Fs.makeParent(f);
        Files.writeString(f, text);
    }

    private static void commit(Path repo, String subject) {
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
    }

    private static void git(Path repo, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Proc p = Proc.run(repo, cmd);
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
    }
}
