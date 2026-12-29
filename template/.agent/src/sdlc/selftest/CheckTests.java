package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.commitStaged;
import static sdlc.selftest.TestRepo.delete;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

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
import sdlc.core.Git;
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
            // no removal of these tests makes 100000 deletes: one that would has gone down a folder again, and stops there
            sdlc.util.Fs.deletesAtMost(100_000);
            long over = sdlc.util.Fs.overCap();
            output(repo);
            reports(repo);
            adapters(repo);
            reactor(repo);
            scenarios(repo);
            history(repo.resolve("history"));
            alone(repo.resolveSibling(repo.getFileName() + "-alone"));
            classFiles();
            removal(repo.resolve("removal"));
            linkedCopy(repo.resolve("linked-copy"));
            budgets(repo.resolve("budgets"));
            effective(repo.resolve("effective"));
            mavenHeirs(repo.resolve("heirs-module"));
            mavenBuild(repo.resolve("heirs-build"), repo.resolve("heirs-build-fixture"));
            abstractFiles(repo.resolve("heirs"));
            mavenAbstract(repo.resolve("heirs-maven"), repo.resolve("heirs-fixture"));
            hunks();
            places();
            agentLogs();
            namesakes();
            jacocoReports(repo);
            lines();
            renames();
            heirLines();
            check("removal: no removal of the self tests of the check made more than 100000 deletes, as a walk that goes down a folder again would", sdlc.util.Fs.overCap() == over);
        } finally {
            sdlc.util.Fs.deletesAtMost(Long.MAX_VALUE);
            Check.standInTime(false);
            Check.aloneRuns();
            Trusted.env = System::getenv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            Check.removeLeft();
            delete(repo);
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
        String payload = "0123456789".repeat(1700);
        Proc.exec(repo, Map.of(), null, 60, 40, 40, (line, end) -> {
            pieces.add(line);
            lineEnds.add(end);
        }, null, "git", "rev-parse", "--sq-quote", payload, "COMPILATION ERROR");
        check("output: a listener is given the end of a very long line too, and is told which piece ends the line",
                pieces.stream().anyMatch(l -> l.contains("COMPILATION ERROR")) && lineEnds.size() >= 2 && !lineEnds.get(0) && lineEnds.get(lineEnds.size() - 1));
        check("output: the listener sees 512 bytes of overlap across a 16 KiB boundary",
                pieces.size() == 2 && pieces.get(0).length() == 16384 && pieces.get(1).startsWith(pieces.get(0).substring(16384 - 512))
                && (pieces.get(0) + pieces.get(1).substring(512)).contains(payload));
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
                {"filtered\r\u0000\n\t<&>", "filtered  <&>"},
                {"p16 \uDBFF\uDFFE&amp;", "p16 amp;amp;"},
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
        String skipped = row.formatted("dup x\\ty", "0").replace("\"pass\"", "\"skip\"");
        String otherFile = row.formatted("dup x y", "1").replace("app.test.js", "other.test.js");
        check("vitest names: identical titles share pass and retry evidence only inside the same file",
                said.apply(dup + dup.replace("app.test.js", "other.test.js"), "{\"tests\":[" + skipped + "," + otherFile + "," + row.formatted("dup x y", "0") + "]}")
                        .equals("PASSED dup x y; PASSED dup x y"));
        check("vitest names: two reported passes with only skipped or pending entries were skipped",
                said.apply(dup, "{\"tests\":[" + skipped + "," + skipped.replace("\"skip\"", "\"todo\"") + "]}").equals("SKIPPED dup x y; SKIPPED dup x y"));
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

        List<List<String>> commands = new java.util.ArrayList<>();
        String nothing;
        Proc.watch(commands::add);
        try {
            nothing = report(Map.of("selftest-runner", "true"));
        } finally {
            Proc.watch(null);
        }
        check("check: nothing changed says so and passes", nothing.contains("nothing has changed against main") && code == 0);
        check("check: finding local main does not start git for each missing remote branch",
                commands.stream().noneMatch(cmd -> cmd.contains("rev-parse") && cmd.contains("refs/remotes/origin/master^{commit}")));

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
        String[] ids = Proc.run(repo, "git", "rev-parse", "HEAD", "HEAD^1", "HEAD^{tree}").out().strip().split("\\R");
        commands.clear();
        sdlc.check.Change last;
        Proc.watch(commands::add);
        try {
            last = sdlc.check.Change.ofCommit(ids[0]);
        } finally {
            Proc.watch(null);
        }
        check("check: a history walk reads the first parent and tree together",
                last.base.equals(ids[1]) && last.head.equals(ids[2]) && commands.stream().filter(cmd -> cmd.contains("rev-parse")).count() <= 1);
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

    private static void history(Path repo) throws IOException {
        write(repo, "settings.gradle", "includeBuild('logic')\n");
        write(repo, "logic/code", "start\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "new project");
        Ctx.initWithoutSettings(repo);
        for (int i = 0; i < 3; i++) {
            write(repo, "logic/code", "old " + i + "\n");
            commit(repo, "old " + i);
        }
        write(repo, "settings.gradle", "includeBuild('other')\n");
        commit(repo, "redirect");
        for (int i = 0; i < 3; i++) {
            write(repo, "logic/code", "new " + i + "\n");
            commit(repo, "new " + i);
        }
        List<List<String>> commands = new java.util.ArrayList<>();
        String history;
        Proc.watch(commands::add);
        try {
            history = report(Map.of("since", "1d", "no-run", "true", "max", "7"));
        } finally {
            Proc.watch(null);
        }
        String note = "build configuration changed: logic/code";
        check("history: a changed settings script invalidates the previous build discovery",
                history.lines().filter(l -> l.contains(note)).count() == 3 && history.indexOf(note) > history.indexOf("  redirect\n"));
        check("history: ordinary edits reuse the Gradle scan and the commit walk supplies the trees and parents",
                commands.stream().filter(c -> c.contains("ls-tree") && c.contains("-r")).count() <= 6 && commands.stream().noneMatch(c -> c.contains("rev-parse")));
    }

    private static final String NEW_CODE = "      A test of code that did not exist before the change cannot fail there for the right reason, so it is not counted either way.\n";

    private static final int PLAIN_CLASS = 0x0021, ABSTRACT_CLASS = 0x0421, INTERFACE = 0x0601;

    // A class file as javac writes its head: the name, the superclass, the access flags and the methods it declares ("()V", no code), with no field
    // or attribute.
    private static byte[] classBytes(String name, String sup, int flags, String... methods) throws IOException {
        String simple = name.substring(name.lastIndexOf('/') + 1);
        return classFrom(name, sup, flags, (simple.contains("$") ? simple.substring(0, simple.indexOf('$')) : simple) + ".java", methods);
    }

    // A class file whose SourceFile attribute names source (none where it is null).
    private static byte[] classFrom(String name, String sup, int flags, String source, String... methods) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        java.io.DataOutputStream d = new java.io.DataOutputStream(b);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(65);
        d.writeShort(8 + methods.length);
        d.writeByte(1);
        d.writeUTF(name);
        d.writeByte(7);
        d.writeShort(1);
        d.writeByte(1);
        d.writeUTF(sup);
        d.writeByte(7);
        d.writeShort(3);
        d.writeByte(1);
        d.writeUTF("()V");
        for (String m : methods) {
            d.writeByte(1);
            d.writeUTF(m);
        }
        d.writeByte(1);
        d.writeUTF("SourceFile");
        d.writeByte(1);
        d.writeUTF(source == null ? "" : source);
        d.writeShort(flags);
        d.writeShort(2);
        d.writeShort(4);
        d.writeShort(0);
        d.writeShort(0);
        d.writeShort(methods.length);
        for (int i = 0; i < methods.length; i++) {
            d.writeShort(0x0001);
            d.writeShort(6 + i);
            d.writeShort(5);
            d.writeShort(0);
        }
        if (source == null) d.writeShort(0);
        else {
            d.writeShort(1);
            d.writeShort(6 + methods.length);
            d.writeInt(2);
            d.writeShort(7 + methods.length);
        }
        return b.toByteArray();
    }

    // A class file with two attributes of two bytes: SourceFile, then Signature (as javac writes for a generic class), or the other way round.
    private static byte[] classSigned(String name, String source, String signature, boolean signatureFirst) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        java.io.DataOutputStream d = new java.io.DataOutputStream(b);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(65);
        d.writeShort(9);
        d.writeByte(1);
        d.writeUTF(name);
        d.writeByte(7);
        d.writeShort(1);
        d.writeByte(1);
        d.writeUTF("java/lang/Object");
        d.writeByte(7);
        d.writeShort(3);
        for (String text : new String[] {"SourceFile", source, "Signature", signature}) {
            d.writeByte(1);
            d.writeUTF(text);
        }
        d.writeShort(PLAIN_CLASS);
        d.writeShort(2);
        d.writeShort(4);
        d.writeShort(0);
        d.writeShort(0);
        d.writeShort(0);
        d.writeShort(2);
        for (int at : signatureFirst ? new int[] {7, 5} : new int[] {5, 7}) {
            d.writeShort(at);
            d.writeInt(2);
            d.writeShort(at + 1);
        }
        return b.toByteArray();
    }

    private static byte[] resource(Class<?> next, String name) throws IOException {
        try (java.io.InputStream in = next.getResourceAsStream(name)) {
            if (in == null) throw new IOException("no " + name + " beside " + next.getName());
            return in.readAllBytes();
        }
    }

    private static void classFiles() throws IOException {
        String check = sdlc.check.Runners.classFile(resource(Check.class, "Check.class"));
        check("class files: one javac wrote is read, constants of every kind it uses passed over: its name and superclass", check.startsWith("sdlc/check/Check < java/lang/Object ["));
        check("class files: an abstract class of the JDK is abstract, with its superclass",
                sdlc.check.Runners.classFile(resource(java.util.AbstractList.class, "AbstractList.class")).startsWith("java/util/AbstractList < java/util/AbstractCollection abstract ["));
        check("class files: an interface is told from an abstract class",
                sdlc.check.Runners.classFile(resource(java.util.List.class, "List.class")).startsWith("java/util/List < java/lang/Object abstract interface ["));
        byte[] whole = resource(Check.class, "Check.class");
        boolean refused = true;
        for (int n = 0; n < whole.length; n++) refused &= sdlc.check.Runners.classFile(java.util.Arrays.copyOf(whole, n)).startsWith("refused: ");
        check("class files: a class file cut short at any byte is refused, never read in part", refused);
        check("class files: one with bytes after its end is refused too", sdlc.check.Runners.classFile(java.util.Arrays.copyOf(whole, whole.length + 1)).equals("refused: it goes on after its end"));
        boolean calm = true;
        for (int i = 0; i < whole.length; i++) {
            byte[] bent = whole.clone();
            bent[i] = (byte) 0xFF;
            String said = sdlc.check.Runners.classFile(bent);
            calm &= said != null && !said.isEmpty();
        }
        check("class files: a class file with any byte bent is read or refused, without a crash", calm);
        check("class files: a file that is not a class file is refused by its first bytes",
                sdlc.check.Runners.classFile("not a class file at all".getBytes(StandardCharsets.UTF_8)).equals("refused: it is not a class file"));
        check("class files: one larger than 16 MB is refused", sdlc.check.Runners.classFile(java.util.Arrays.copyOf(whole, (16 << 20) + 1)).equals("refused: it is larger than 16 MB"));
        check("class files: the file a SourceFile attribute names is read, and only from that attribute: not from another attribute of two bytes (a Signature), "
                + "before or after it; a class file with none has none", sdlc.check.Runners.sourceFile(classSigned("demo/G", "G.java", "Ljava/lang/Object;", false)).equals("G.java")
                && sdlc.check.Runners.sourceFile(classSigned("demo/G", "G.java", "Ljava/lang/Object;", true)).equals("G.java")
                && sdlc.check.Runners.sourceFile(classFrom("demo/A", "demo/B", PLAIN_CLASS, null)).equals("none"));
        byte[] unicode = classFrom("demo/É", "demo/🌳", PLAIN_CLASS, "É.java", "ø", "ø", "z");
        check("class files: modified UTF-8 names and duplicate method names survive the pool lookup",
                sdlc.check.Runners.classFile(unicode).equals("demo/É < demo/🌳 [z, ø]") && sdlc.check.Runners.sourceFile(unicode).equals("É.java"));
        byte[] unused = classSigned("demo/G", "G.java", "unused", false);
        int offset = new String(unused, StandardCharsets.ISO_8859_1).indexOf("unused");
        unused[offset] = (byte) 0xFF;
        check("class files: reject invalid modified UTF-8 even in a constant that no lookup needs",
                sdlc.check.Runners.classFile(unused).equals("refused: it holds a text that is not modified UTF-8"));
        check("class files: the head the self tests write is read as javac's", sdlc.check.Runners.classFile(classBytes("demo/A", "demo/B", ABSTRACT_CLASS)).equals("demo/A < demo/B abstract"));
        check("class files: the names of the methods a class declares are read, not its constructor", sdlc.check.Runners.classFile(classBytes("demo/A", "demo/B", PLAIN_CLASS,
                "<init>", "check", "zero")).equals("demo/A < demo/B [check, zero]") && sdlc.check.Runners.classFile(whole).contains(" [") && sdlc.check.Runners.classFile(whole).contains(" run,"));
    }

    // The one removal of a tree: it never throws, opens a folder it cannot enter, never follows a link, stays in the tree, and says whether all is gone.
    // A node:test file left a link where its copy was: the next run links nothing and starts nothing in what the link leads to
    private static void linkedCopy(Path r) throws IOException {
        Files.createDirectories(r);
        if (Proc.WINDOWS || !TestRepo.linksMade(r, null)) return;
        if (Proc.run(r, "node", "--version").code() == 127) {
            System.out.println("  (check: node is not on the PATH, so no test leaves a link where its copy was)");
            return;
        }
        Path outside = r.resolve(".git/outside"), ran = r.resolve(".git/ran");
        String node = "{\"scripts\":{\"test\":\"node --test\"}}\n";
        git(r, "init", "-q", "-b", "main");
        write(r, ".gitignore", "node_modules\n");
        write(r, "node_modules/.keep", "");
        write(r, "package.json", node);
        write(r, "shop.js", "exports.free = (a) => a > 50;\n");
        commit(r, "first");
        git(r, "checkout", "-q", "-b", "feat");
        write(r, "shop.js", "exports.free = (a) => a >= 50;\n");
        write(r, "test/limit.test.js", "const fs = require('fs'), free = require('../shop').free, here = process.cwd();\n"
                + "require('node:test').test('at the limit', () => { fs.renameSync(here, " + sdlc.util.Json.quote(r.resolve(".git/moved").toString()) + " + process.pid); "
                + "fs.symlinkSync(" + sdlc.util.Json.quote(outside.toString()) + ", here); require('assert').equal(free(50), true); });\n");
        commit(r, "Free at the limit");
        write(outside, "package.json", node);
        write(outside, "test/limit.test.js", "require('fs').writeFileSync(" + sdlc.util.Json.quote(ran.toString()) + ", '');\n");
        Ctx.init(r);
        String said = report(Map.of());
        check("check: a test that left a link where its copy was: not judged, and nothing is linked or started in what it leads to", said.contains("1 could not be judged")
                && said.contains("no longer a folder of its own") && !Files.exists(ran) && !Files.exists(outside.resolve("node_modules"), java.nio.file.LinkOption.NOFOLLOW_LINKS));
    }

    private static void removal(Path r) throws IOException {
        if (Proc.WINDOWS) return;
        Path chain = r.resolve("chain"), bottom = chain;
        for (int i = 0; i < 40; i++) bottom = bottom.resolve("d");
        write(bottom, "f.txt", "x");
        long entries = 42, cap = 3 * entries;
        long[] deletes = {0};
        sdlc.util.Fs.deleting(p -> {
            if (++deletes[0] > cap) throw new AssertionError("more deletes than three for each entry: a folder was gone down again");
            return !sdlc.util.Fs.name(p).equals("f.txt");
        });
        boolean chained;
        long started = System.nanoTime();
        try {
            chained = sdlc.util.Fs.removeTree(chain);
        } finally {
            sdlc.util.Fs.deleting(null);
        }
        check("removal: each entry is deleted at most three times and no folder is gone down again: where the file at the bottom of a chain of 40 folders cannot be "
                + "deleted, the removal ends at once, says the tree is not gone, and leaves the chain (" + deletes[0] + " deletes)", !chained && deletes[0] > 0
                && deletes[0] <= cap && Files.isRegularFile(bottom.resolve("f.txt")) && System.nanoTime() - started < 10_000_000_000L);
        Runners_deleteTree(chain);
        Path tree = r.resolve("tree"), out = r.resolve("outside");
        write(tree, "a/b/c/deep.txt", "x");
        write(tree, "ro/file.txt", "x");
        write(tree, "readable/in/file.txt", "x");
        write(out, "kept.txt", "x");
        Files.createSymbolicLink(tree.resolve("a/out"), out);
        Files.createSymbolicLink(tree.resolve("a/b/outfile"), out.resolve("kept.txt"));
        rights(tree.resolve("ro/file.txt"), "r--r--r--");
        rights(tree.resolve("ro"), "r-xr-xr-x");
        for (String d : new String[] {"a/b/c", "a/b"}) rights(tree.resolve(d), "---------");
        rights(tree.resolve("readable"), "r--r--r--");
        rights(out, "r-xr-xr-x");
        boolean gone = sdlc.util.Fs.removeTree(tree);
        boolean outLeft = Files.isRegularFile(out.resolve("kept.txt"))
                && java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(out)).equals("r-xr-xr-x");
        rights(out, "rwxr-xr-x");
        check("removal: a tree with folders of no rights, nested, a folder that can be listed and not entered, a read-only folder and file, and links out of it is "
                + "removed whole; what the links point to "
                + "is neither removed nor changed", gone && Files.notExists(tree, java.nio.file.LinkOption.NOFOLLOW_LINKS) && outLeft);
        check("removal: a path that is not there is gone", sdlc.util.Fs.removeTree(r.resolve("never")));
        Files.createSymbolicLink(r.resolve("link"), out);
        check("removal: a link given as the tree is removed, never followed", sdlc.util.Fs.removeTree(r.resolve("link")) && Files.isRegularFile(out.resolve("kept.txt")));
        Path shut = r.resolve("shut"), inside = shut.resolve("tree");
        write(inside, "x/y.txt", "x");
        rights(shut, "r-xr-xr-x");
        boolean said, bound = !Files.isWritable(shut);
        try {
            said = sdlc.util.Fs.removeTree(inside);
        } finally {
            rights(shut, "rwxr-xr-x");
        }
        if (bound) check("removal: where the tree itself cannot be removed (its folder's parent, outside the tree, may not be changed), what it holds is removed, the parent is "
                + "left as it was, nothing is thrown, and it says so", !said && Files.isDirectory(inside) && Files.notExists(inside.resolve("x")));
        else check("removal: where the rights of a folder do not bind this process (as root), a tree in a folder without write rights is removed whole and it says so",
                said && Files.notExists(inside));
        // a folder whose owner lacks its rights, with rights of its group, that the file system will not delete: it is given its owner's rights, keeps its
        // group's, and the folder above the tree is never opened (the rights are bits on the folder, so this holds as root too)
        Path kept = r.resolve("kept"), keptTree = kept.resolve("tree"), held = keptTree.resolve("held");
        write(held, "f.txt", "x");
        rights(held, "---r-x---");
        rights(kept, "r-xr-xr-x");
        sdlc.util.Fs.deleting(p -> !p.equals(held) && !p.equals(keptTree));
        boolean keptGone;
        String heldRights, keptRights;
        try {
            keptGone = sdlc.util.Fs.removeTree(keptTree);
        } finally {
            sdlc.util.Fs.deleting(null);
            heldRights = java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(held, java.nio.file.LinkOption.NOFOLLOW_LINKS));
            keptRights = java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(kept, java.nio.file.LinkOption.NOFOLLOW_LINKS));
            rights(kept, "rwxr-xr-x");
        }
        check("removal: a folder whose owner lacks its rights is given them before it is listed and keeps the rights of the others; where it is not deleted, it is "
                + "left so, and the folder above the tree is left as it was (" + heldRights + ", " + keptRights + ")",
                !keptGone && heldRights.equals("rwxr-x---") && keptRights.equals("r-xr-xr-x") && Files.notExists(held.resolve("f.txt")));
        Path thrown = r.resolve("thrown");
        write(thrown, "a.txt", "x");
        int[] once = {0};
        sdlc.util.Fs.deleting(p -> {
            if (sdlc.util.Fs.name(p).equals("a.txt") && once[0]++ == 0) throw new java.io.UncheckedIOException(new IOException("planted"));
            return true;
        });
        boolean thrownGone;
        try {
            thrownGone = sdlc.util.Fs.removeTree(thrown);
        } finally {
            sdlc.util.Fs.deleting(null);
        }
        check("removal: a delete that throws an unchecked exception is a delete that failed: the entry is tried again, and the tree is removed",
                thrownGone && Files.notExists(thrown) && once[0] == 2);
        // a file given as the tree, whose first delete throws: it is tried again in its own place (no folder of the tree is above it)
        Path single = r.resolve("single.txt");
        Files.writeString(single, "x");
        int[] first = {0};
        sdlc.util.Fs.deleting(p -> {
            if (p.equals(single) && first[0]++ == 0) throw new java.io.UncheckedIOException(new IOException("planted"));
            return true;
        });
        boolean singleGone;
        try {
            singleGone = sdlc.util.Fs.removeTree(single);
        } finally {
            sdlc.util.Fs.deleting(null);
        }
        // a file the file system will not delete twice: the third time, after its folder is opened, it goes
        Path twice = r.resolve("twice");
        write(twice, "b.txt", "x");
        int[] refused = {0};
        sdlc.util.Fs.deleting(p -> !(sdlc.util.Fs.name(p).equals("b.txt") && refused[0]++ < 2));
        boolean twiceGone;
        try {
            twiceGone = sdlc.util.Fs.removeTree(twice);
        } finally {
            sdlc.util.Fs.deleting(null);
        }
        check("removal: a file is deleted once more in its place, and once more after its folder is opened: a file given as the tree whose first delete fails, and one "
                + "whose first two do, are removed (" + first[0] + ", " + refused[0] + ")", singleGone && Files.notExists(single) && first[0] == 2
                && twiceGone && Files.notExists(twice) && refused[0] == 3);
        write(r, "err/x.txt", "x");
        sdlc.util.Fs.deleting(p -> {
            throw new StackOverflowError("planted");
        });
        boolean threw = false, erred = true;
        try {
            erred = sdlc.util.Fs.removeTree(r.resolve("err"));
        } catch (Throwable e) {
            threw = true;
        } finally {
            sdlc.util.Fs.deleting(null);
        }
        check("removal: what the file system throws, an error too, does not leave it: it says the tree is not gone", !threw && !erred && Files.isRegularFile(r.resolve("err/x.txt")));
        check("removal: past its deadline it stops, leaves the rest and says so", !sdlc.util.Fs.removeTree(r.resolve("err"), 0, () -> 1)
                && Files.isRegularFile(r.resolve("err/x.txt")));
        Runners_deleteTree(r);
    }

    // A real process held to a budget: cut short by it, it marks the budget cut; a process that runs out of its own time does not.
    private static void budgets(Path r) throws IOException {
        if (Proc.WINDOWS) return;
        Files.createDirectories(r);
        if (Proc.run(r, "sleep", "0").code() == 127) {
            System.out.println("(the budget of a real process was not tested: sleep is not on the PATH)");
            return;
        }
        Proc.Budget tight = new Proc.Budget(System.nanoTime() + 2_000_000_000L, 1, System::nanoTime);
        Proc slept = Proc.within(tight, () -> Proc.runWithEnv(r, Map.of(), null, 60, "sleep", "30"));
        Proc.Budget loose = new Proc.Budget(System.nanoTime() + 600_000_000_000L, 1, System::nanoTime);
        Proc own = Proc.within(loose, () -> Proc.runWithEnv(r, Map.of(), null, 1, "sleep", "30"));
        check("budget: a real process given less than its own time by the budget, and cut by it, marks the budget cut; one cut by its own time does not",
                slept.code() == 124 && tight.cut() && own.code() == 124 && !loose.cut());
        Runners_deleteTree(r);
    }

    // An effective model of Maven, as help:effective-pom writes it, with these lines in the Surefire plugin and these after its build.
    private static String model(String surefire, String more) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!-- comment -->\n<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n  <modelVersion>4.0.0</modelVersion><artifactId>calc</artifactId>\n"
                + "  <properties><junit.version>5.11.4</junit.version><surefire.version>3.5.2</surefire.version><project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>"
                + "</properties>\n  <build>\n" + layout("w") + "    <plugins>\n      <plugin><artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version></plugin>\n"
                + "      <plugin>\n        <artifactId>maven-surefire-plugin</artifactId>\n" + surefire + "      </plugin>\n" + more + "    </plugins>\n  </build>\n</project>\n";
    }

    // The folders of a module at base as Maven gives them: its tests, its build, its compiled tests.
    // A folder of that name at the root of the file system, as Maven names a module's folder (whole), though none is made.
    private static Path rooted(String name) {
        Path root = Path.of("").toAbsolutePath().getRoot();
        if (root == null) throw new IllegalStateException("the working folder has no root");
        return root.resolve(name);
    }

    private static String layout(String base) {
        Path w = rooted(base);
        return "    <testSourceDirectory>" + w.resolve("src/test/java") + "</testSourceDirectory><directory>" + w.resolve("target") + "</directory><testOutputDirectory>"
                + w.resolve("target/test-classes") + "</testOutputDirectory>\n";
    }

    private static final String RUN = "<executions><execution><id>default-test</id><phase>test</phase><goals><goal>test</goal></goals></execution></executions>\n";

    // Where the build runs the classes Surefire runs by default, pass B judges the classes that extend an abstract file; anything that may choose other
    // classes makes it judge none. Read from Maven's effective model, and from .mvn and the environment, which that model does not show.
    private static void effective(Path r) throws IOException {
        String plain = "<version>3.5.2</version>\n" + RUN;
        String c = "the build may choose its test classes itself (", u = "the build's settings of its tests could not be read for sure (";
        check("effective model: Surefire 3.5.2 or 2.22 in the one execution default-test, with settings that choose nothing (an argLine, a reporter, properties of "
                + "versions), runs the classes of the default names", sdlc.check.Runners.mavenChosen(model(plain, "")).equals("default")
                && sdlc.check.Runners.mavenChosen(model("<version>2.22.2</version>\n<configuration><argLine>-Xmx1g -Dfile.encoding=UTF-8</argLine><statelessTestsetReporter/>"
                        + "<redirectTestOutputToFile>true</redirectTestOutputToFile></configuration>\n" + RUN, "")).equals("default"));
        String[][] settings = {
            {"<configuration><includes><include>**/*Check.java</include></includes></configuration>", "its Surefire configuration sets includes)"},
            {"<configuration><excludes><exclude>**/BCalcTest.java</exclude></excludes></configuration>", "its Surefire configuration sets excludes)"},
            {"<configuration><groups>fast</groups></configuration>", "its Surefire configuration sets groups)"},
            {"<configuration><excludedGroups>slow</excludedGroups></configuration>", "its Surefire configuration sets excludedGroups)"},
            {"<configuration><test>CalcCheck</test></configuration>", "its Surefire configuration sets test)"},
            {"<configuration><includesFile>tests.txt</includesFile></configuration>", "its Surefire configuration sets includesFile)"},
            {"<configuration><properties><configurationParameters>junit.jupiter.conditions.deactivate=*</configurationParameters></properties></configuration>",
                "its Surefire configuration sets properties)"},
            {"<configuration><skipTests>true</skipTests></configuration>", "its Surefire configuration sets skipTests)"},
            {"<configuration><testClassesDirectory>out</testClassesDirectory></configuration>", "its Surefire configuration sets testClassesDirectory)"},
            {"<configuration><dependenciesToScan><dependency>a:b</dependency></dependenciesToScan></configuration>", "its Surefire configuration sets dependenciesToScan)"},
            {"<configuration><systemPropertyVariables><junit.jupiter.conditions.deactivate>*</junit.jupiter.conditions.deactivate></systemPropertyVariables></configuration>",
                "its Surefire configuration sets systemPropertyVariables junit.jupiter.conditions.deactivate)"},
            {"<configuration><argLine>-Dgroups=fast</argLine></configuration>", "its Surefire configuration sets argLine groups)"},
        };
        boolean every = true;
        String missed = "";
        for (String[] e : settings) {
            String atPlugin = sdlc.check.Runners.mavenChosen(model("<version>3.5.2</version>\n" + e[0] + "\n" + RUN, ""));
            String atRun = sdlc.check.Runners.mavenChosen(model("<version>3.5.2</version>\n" + RUN.replace("</goals>", "</goals>" + e[0]), ""));
            if (!atPlugin.equals(c + e[1]) || !atRun.equals(c + e[1])) {
                every = false;
                missed += " " + atPlugin + " | " + atRun;
            }
        }
        check("effective model: includes, excludes, groups, excludedGroups, test, includesFile, the JUnit Platform's properties, skipTests, another folder of the "
                + "classes, dependencies scanned, a JUnit setting as a system property or in the argLine: in the plugin's configuration or in its execution's, each is "
                + "named, and nothing is judged" + missed, every);
        check("effective model: a property of the project that Surefire or JUnit reads (groups, test, skipTests, surefire.excludesFile, junit.jupiter.*) is named; one of "
                + "a version is not", sdlc.check.Runners.mavenChosen(model(plain, "").replace("<properties>", "<properties><groups>fast</groups>"))
                        .equals(c + "its properties set groups)")
                && sdlc.check.Runners.mavenChosen(model(plain, "").replace("<properties>", "<properties><surefire.excludesFile>x</surefire.excludesFile>"))
                        .equals(c + "its properties set surefire.excludesFile)")
                && sdlc.check.Runners.mavenChosen(model(plain, "").replace("<properties>", "<properties><junit.jupiter.execution.parallel.enabled>true"
                        + "</junit.jupiter.execution.parallel.enabled>")).equals(c + "its properties set junit.jupiter.execution.parallel.enabled)"));
        check("effective model: an old Surefire, whose default names were fewer, a Surefire of no version, none at all (a module of packaging pom), one of another "
                + "group, or named twice, makes nothing be judged, and says which",
                sdlc.check.Runners.mavenChosen(model("<version>2.12.4</version>\n" + RUN, "")).equals(c + "its Surefire 2.12.4 may run other names by default)")
                && sdlc.check.Runners.mavenChosen(model(RUN, "")).equals(c + "its Surefire has no version)")
                && sdlc.check.Runners.mavenChosen(model(RUN, "").replace("maven-surefire-plugin", "maven-failsafe-plugin").replace(RUN, ""))
                        .equals(c + "Surefire is not among the plugins of its build)")
                && sdlc.check.Runners.mavenChosen(model("<groupId>org.example</groupId>" + plain.replace("<phase>test</phase>", "<phase>verify</phase>"), ""))
                        .equals(c + "its Surefire is not Apache's)")
                && sdlc.check.Runners.mavenChosen(model("<groupId>org.example</groupId>" + plain, "")).equals(c + "a step of its module calc "
                        + "(org.example:maven-surefire-plugin in the phase test) runs before its tests, and may set what they run)")
                && sdlc.check.Runners.mavenChosen(model(plain, "      <plugin><artifactId>maven-surefire-plugin</artifactId>" + plain + "</plugin>\n"))
                        .equals(c + "it names Surefire twice)"));
        check("effective model: a second execution of Surefire, or default-test bound elsewhere or off, makes nothing be judged",
                sdlc.check.Runners.mavenChosen(model("<version>3.5.2</version>\n" + RUN.replace("</executions>", "<execution><id>slow</id><phase>test</phase><goals>"
                        + "<goal>test</goal></goals></execution></executions>"), "")).equals(c + "Surefire runs in another execution than default-test)")
                && sdlc.check.Runners.mavenChosen(model("<version>3.5.2</version>\n" + RUN.replace("<phase>test</phase>", "<phase>none</phase>"), ""))
                        .equals(c + "its Surefire execution default-test is bound otherwise than to the goal test in the phase test)")
                && sdlc.check.Runners.mavenChosen(model("<version>3.5.2</version>\n", "")).equals(c + "its Surefire is bound to no phase of it)"));
        check("effective model: test classes packaged for other modules (a test-jar), or build extensions, make nothing be judged",
                sdlc.check.Runners.mavenChosen(model(plain, "      <plugin><artifactId>maven-jar-plugin</artifactId><executions><execution><id>t</id><goals><goal>test-jar"
                        + "</goal></goals></execution></executions></plugin>\n")).equals(c + "its test classes are packaged for other modules (test-jar), whose classes may "
                        + "extend the abstract class)")
                && sdlc.check.Runners.mavenChosen(model(plain, "").replace("  </build>", "  <extensions><extension><groupId>x</groupId></extension></extensions>\n  </build>"))
                        .equals(c + "it loads build extensions, which can choose the tests)"));
        String body = model(plain, "").substring(model(plain, "").indexOf("<project "));
        check("effective model: a model of two projects, of which none is named as the module, an empty one, what is not XML, and a DOCTYPE are not read, and say so",
                sdlc.check.Runners.mavenChosen("<projects>" + body + body.replace(layout("w"), layout("v")) + "</projects>")
                        .equals(u + "its module is not among the projects of Maven's effective model)")
                && sdlc.check.Runners.mavenChosen("<projects/>").equals(u + "Maven's effective model of it holds no project)")
                && sdlc.check.Runners.mavenChosen("not xml").equals(u + "Maven's effective model of it is not XML that can be read)")
                && sdlc.check.Runners.mavenChosen("<!DOCTYPE project [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><project>&x;</project>")
                        .equals(u + "Maven's effective model of it is not XML that can be read)"));
        String early = "      <plugin><groupId>org.codehaus.mojo</groupId><artifactId>properties-maven-plugin</artifactId><executions><execution><id>read</id>"
                + "<phase>initialize</phase><goals><goal>read-project-properties</goal></goals></execution></executions></plugin>\n";
        String jacoco = "      <plugin><groupId>org.jacoco</groupId><artifactId>jacoco-maven-plugin</artifactId>%s<executions><execution><id>agent</id><goals><goal>prepare-agent"
                + "</goal></goals></execution></executions></plugin>\n";
        String failsafe = "      <plugin><artifactId>maven-failsafe-plugin</artifactId><executions><execution><id>it</id><phase>integration-test</phase><goals><goal>"
                + "integration-test</goal></goals></execution></executions></plugin>\n";
        check("effective model: a step of another plugin before the tests, or in a phase not said (a plugin that sets a property Surefire reads, as "
                + "properties-maven-plugin does), or one that takes part in how Maven builds (extensions), makes nothing be judged; JaCoCo's agent, which sets argLine, "
                + "and Failsafe after the tests do not",
                sdlc.check.Runners.mavenChosen(model(plain, early)).equals(c + "a step of its module calc (org.codehaus.mojo:properties-maven-plugin in the phase "
                        + "initialize) runs before its tests, and may set what they run)")
                && sdlc.check.Runners.mavenChosen(model(plain, early.replace("<phase>initialize</phase>", ""))).equals(c + "a step of its module calc "
                        + "(org.codehaus.mojo:properties-maven-plugin) runs before its tests, and may set what they run)")
                && sdlc.check.Runners.mavenChosen(model(plain, "      <plugin><groupId>org.apache.felix</groupId><artifactId>maven-bundle-plugin</artifactId>"
                        + "<extensions>true</extensions></plugin>\n")).equals(c + "a step of its module calc (org.apache.felix:maven-bundle-plugin) takes part in how "
                        + "Maven builds it (extensions))")
                && sdlc.check.Runners.mavenChosen(model(plain, jacoco.formatted("") + failsafe)).equals("default")
                && sdlc.check.Runners.mavenChosen(model(plain, jacoco.formatted("<configuration><propertyName>surefire.excludesFile</propertyName></configuration>")))
                        .equals(c + "a step of its module calc (org.jacoco:jacoco-maven-plugin) runs before its tests, and may set what they run)"));
        String other = body.replace(layout("w"), layout("w").replace(rooted("w").resolve("target").toString() + "<",
                rooted("v").resolve("target").toString() + "<"));
        String moved = model(plain, "").replace(rooted("w").resolve("src/test/java").toString(), rooted("w").resolve("test").toString());
        check("effective model: a module that compiles the tests of another (its tests are the folder of another's), or tests from another folder than "
                + "src/test/java, makes nothing be judged: another module may run the classes that extend the abstract class",
                sdlc.check.Runners.mavenChosen("<projects>" + body + other + "</projects>").equals(c + "its module calc compiles tests of another module, or to another "
                        + "folder than target/test-classes)")
                && sdlc.check.Runners.mavenChosen(moved).equals(c + "its module calc compiles tests from another folder than src/test/java)")
                && sdlc.check.Runners.mavenChosen(model(plain, "").replace(rooted("w").resolve("src/test/java").toString(), rooted("w").resolve("src/it/java").toString()))
                        .equals(c + "its module calc compiles tests from another folder than src/test/java)"));
        String t1 = "<project>\n  <properties>\n    <stamp>2026-12-08T23:40:04Z</stamp>\n    <x>1</x>\n  </properties>\n</project>\n";
        String t2 = t1.replace("23:40:04", "23:40:07"), t3 = t1.replace("23:40:04", "23:40:09");
        String profile = c + "its effective model changes with the properties the check gives Maven to name the classes it runs (test), as a profile may)";
        String unstable = u + "its effective model changes from one call of Maven to the next, in more than the digits of a line)";
        check("models: one with the time of the build in it differs from call to call only there, so the call with the properties is the same; one that differs where "
                + "the plain calls agree, in letters where they differ only in digits, or by a line more or less, is changed by them; one whose plain calls differ in more than "
                + "digits cannot be compared",
                sdlc.check.Runners.mavenMoves(t1, t1, t1).equals("same") && sdlc.check.Runners.mavenMoves(t1, t2, t3).equals("same")
                && sdlc.check.Runners.mavenMoves(t1, t2.replace("<x>1</x>", "<x>2</x>"), t3).equals(profile)
                && sdlc.check.Runners.mavenMoves(t1, t1.replace("<x>1</x>", "<x>2</x>"), t1).equals(profile)
                && sdlc.check.Runners.mavenMoves(t1, t2.replace("Z</stamp>", "Y</stamp>"), t3).equals(profile)
                && sdlc.check.Runners.mavenMoves(t1, t1.replace("</properties>", "<test>A</test>\n  </properties>"), t1).equals(profile)
                && sdlc.check.Runners.mavenMoves(t1, t1.replace("    <x>1</x>\n", ""), t1).equals(profile)
                && sdlc.check.Runners.mavenMoves(t1, t1 + "\n  <extra/>", t1).equals(profile)
                && sdlc.check.Runners.mavenMoves(t1, t1, t1.replace("<x>1</x>", "<y>1</y>")).equals(unstable)
                && sdlc.check.Runners.mavenMoves(t1, t1, t1 + "\n").equals(unstable));
        check("arguments: -Dtest, --define groups=, -D surefire.x, -Djunit.jupiter.x and one in quotes are found; others (-Dstyle.color, a version, -B) are not",
                "test".equals(sdlc.check.Runners.filterArg("-B -Dtest=CalcCheck")) && "groups".equals(sdlc.check.Runners.filterArg("--define groups=fast"))
                && "surefire.excludesFile".equals(sdlc.check.Runners.filterArg("-D surefire.excludesFile=x.txt"))
                && "junit.jupiter.conditions.deactivate".equals(sdlc.check.Runners.filterArg("\"-Djunit.jupiter.conditions.deactivate=*\""))
                && "excludedGroups".equals(sdlc.check.Runners.filterArg("-Dstyle.color=always\n-DexcludedGroups=slow"))
                && sdlc.check.Runners.filterArg("-Dstyle.color=always -Djunit.version=5 -Dsurefire.version=3 -B -T 4") == null
                && sdlc.check.Runners.filterArg(null) == null);
        write(r, "pom.xml", "<project/>\n");
        write(r, "m/pom.xml", "<project/>\n");
        write(r, ".mvn/maven.config", "-B\n-Dtest=CalcCheck\n");
        java.util.function.UnaryOperator<String> none = k -> null;
        String config = sdlc.check.Runners.mavenChooses(r, "m", none);
        Files.writeString(r.resolve(".mvn/maven.config"), "-B -Dstyle.color=always\n");
        write(r, ".mvn/jvm.config", "-Xmx2g -Dsurefire.excludesFile=skip.txt\n");
        String jvm = sdlc.check.Runners.mavenChooses(r, "m", none);
        Files.delete(r.resolve(".mvn/jvm.config"));
        write(r, "m/.mvn/extensions.xml", "<extensions/>\n");
        String extensions = sdlc.check.Runners.mavenChooses(r, "m", none);
        Files.delete(r.resolve("m/.mvn/extensions.xml"));
        String opts = sdlc.check.Runners.mavenChooses(r, "m", k -> k.equals("MAVEN_OPTS") ? "-Xmx1g -Dgroups=fast" : null);
        String args = sdlc.check.Runners.mavenChooses(r, "m", k -> k.equals("MAVEN_ARGS") ? "-DskipTests" : null);
        String wrapper = sdlc.check.Runners.mavenChooses(r, "m", k -> k.equals("MAVEN_CONFIG") ? "-Dsurefire.excludesFile=skip.txt" : null);
        String debug = sdlc.check.Runners.mavenChooses(r, "m", k -> k.equals("MAVEN_DEBUG_OPTS") ? "-Dgroups=fast" : null);
        String argFile = sdlc.check.Runners.mavenChooses(r, "m", k -> k.equals("JDK_JAVA_OPTIONS") ? "@/tmp/args" : null);
        write(r, ".mvn/jvm.config", "-Xmx2g\n@.mvn/args\n");
        String jvmFile = sdlc.check.Runners.mavenChooses(r, "m", none);
        Files.delete(r.resolve(".mvn/jvm.config"));
        write(r, ".mvn/jvm.config", "-Xmx1g -XX:VMOptionsFile=.mvn/vm.options\n");
        String vmFile = sdlc.check.Runners.mavenChooses(r, "m", none);
        Files.delete(r.resolve(".mvn/jvm.config"));
        String vmOpts = sdlc.check.Runners.mavenChooses(r, "m", k -> k.equals("MAVEN_OPTS") ? "-XX:VMOptionsFile=/tmp/vm.options" : null);
        java.util.List<String> m4 = new java.util.ArrayList<>();
        for (String f : java.util.List.of("maven-user.properties", "maven.properties", "maven-system.properties")) {
            write(r, ".mvn/" + f, "surefire.excludesFile=.mvn/quarantine.txt\n");
            m4.add(sdlc.check.Runners.mavenChooses(r, "m", none));
            Files.delete(r.resolve(".mvn/" + f));
        }
        Path m2 = r.resolve("m2home");
        write(m2, ".m2/maven-user.properties", "surefire.excludesFile=/tmp/quarantine.txt\n");
        String userProps = sdlc.check.Runners.mavenChooses(r, "m", k -> k.equals("HOME") ? m2.toString() : null);
        Files.delete(m2.resolve(".m2/maven-user.properties"));
        write(m2, ".m2/extensions.xml", "<extensions/>\n");
        String userExt = sdlc.check.Runners.mavenChooses(r, "m", k -> k.equals("USERPROFILE") ? m2.toString() : null);
        check("settings: a file of JVM options (-XX:VMOptionsFile=) in .mvn/jvm.config or MAVEN_OPTS, the property files of .mvn and of ~/.m2 that Maven 4 reads, and "
                + "~/.m2/extensions.xml are not read: nothing is judged, and each says why: " + m4 + " " + userProps,
                vmFile.equals(u + ".mvn/jvm.config reads arguments from a file)") && vmOpts.equals(u + "the environment variable MAVEN_OPTS reads arguments from a file)")
                && m4.equals(java.util.List.of(u + ".mvn/maven-user.properties may give Maven properties (Maven 4 reads it), which the check does not read)",
                        u + ".mvn/maven.properties may give Maven properties (Maven 4 reads it), which the check does not read)",
                        u + ".mvn/maven-system.properties may give Maven properties (Maven 4 reads it), which the check does not read)"))
                && userProps.equals(u + "Maven 4 reads " + m2.resolve(".m2").resolve("maven-user.properties") + ", which may give it properties or extensions the check does not read)")
                && userExt.equals(u + "Maven 4 reads " + m2.resolve(".m2").resolve("extensions.xml") + ", which may give it properties or extensions the check does not read)"));
        Path home = r.resolve("home");
        write(home, ".mavenrc", "MAVEN_OPTS=\"$MAVEN_OPTS -Dsurefire.excludesFile=skip.txt\"\n");
        String rc = sdlc.check.Runners.mavenChooses(r, "m", k -> k.equals("HOME") ? home.toString() : null);
        check("settings: MAVEN_CONFIG (the Apache mvnw) and MAVEN_DEBUG_OPTS that set one make nothing be judged; arguments read from a file (@file) in a variable or "
                + "in .mvn/jvm.config, and a mavenrc script the launcher runs first, are not read: nothing is judged, and each says why: " + rc,
                wrapper.equals(c + "the environment variable MAVEN_CONFIG sets surefire.excludesFile)") && debug.equals(c + "the environment variable MAVEN_DEBUG_OPTS sets groups)")
                && argFile.equals(u + "the environment variable JDK_JAVA_OPTIONS reads arguments from a file)") && jvmFile.equals(u + ".mvn/jvm.config reads arguments from a file)")
                && rc.equals(u + "Maven's launcher runs " + home.resolve(".mavenrc") + " first, a script the check does not read)"));
        check("settings: .mvn/maven.config or .mvn/jvm.config that set a property Surefire or JUnit reads, core extensions in a .mvn of the module or above it, and "
                + "MAVEN_OPTS or MAVEN_ARGS that set one, make nothing be judged, and say which",
                config.equals(c + ".mvn/maven.config sets test)") && jvm.equals(c + ".mvn/jvm.config sets surefire.excludesFile)")
                && extensions.equals(c + "it may load core extensions (m/.mvn/extensions.xml), which can choose the tests)")
                && opts.equals(c + "the environment variable MAVEN_OPTS sets groups)") && args.equals(c + "the environment variable MAVEN_ARGS sets skipTests)"));
        Runners_deleteTree(r);
    }

    private static final String HEIRS = "a/src/test/java/demo/";
    private static final String LOOK = "why: the test files that extend it, if its class is abstract, were not looked for: ";

    private static void classes(Path m) throws IOException {
        Path t = m.resolve("a/target/test-classes/demo");
        Files.createDirectories(t);
        Files.write(t.resolve("AbstractCalcTest.class"), classBytes("demo/AbstractCalcTest", "java/lang/Object", ABSTRACT_CLASS));
        Files.write(t.resolve("ACalcTest.class"), classBytes("demo/ACalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        Files.write(t.resolve("MidCalcTest.class"), classBytes("demo/MidCalcTest", "demo/AbstractCalcTest", ABSTRACT_CLASS));
        Files.write(t.resolve("BCalcTest.class"), classBytes("demo/BCalcTest", "demo/MidCalcTest", PLAIN_CLASS));
        Files.write(t.resolve("Helper.class"), classBytes("demo/Helper", "java/lang/Object", PLAIN_CLASS));
        Files.write(t.resolve("Outer$ImplTest.class"), classBytes("demo/Outer$ImplTest", "java/lang/Object", PLAIN_CLASS));
        Files.write(t.resolve("README.class"), "not a class file\n".getBytes(StandardCharsets.UTF_8));
    }

    private static String heirsOf(Path m, String file) {
        return sdlc.check.Runners.mavenHeirs(m, file, java.util.Set.of());
    }

    // The lookup of the files that extend an abstract file, in what is compiled in a checkout: the rules of what counts, and every refusal.
    private static void mavenHeirs(Path m) throws IOException {
        if (Proc.WINDOWS) return;
        write(m, "pom.xml", "<project><modules><module>a</module><module>b</module></modules></project>\n");
        write(m, "a/pom.xml", "<project/>\n");
        write(m, "b/pom.xml", "<project/>\n");
        for (String s : new String[] {"AbstractCalcTest", "ACalcTest", "MidCalcTest", "BCalcTest", "Helper", "Outer"}) write(m, HEIRS + s + ".java", "package demo;\n");
        write(m, "b/src/test/java/demo/ACalcTest.java", "package demo;\n");
        Files.createDirectories(m.resolve("b/target/test-classes/demo"));
        Files.write(m.resolve("b/target/test-classes/demo/ACalcTest.class"), classBytes("demo/ACalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        classes(m);
        Path t = m.resolve("a/target/test-classes/demo");
        String file = HEIRS + "AbstractCalcTest.java", why = "why: it declares an abstract class, whose tests run only in the classes that extend it, and ";
        String every = HEIRS + "ACalcTest.java demo.ACalcTest [" + HEIRS + "AbstractCalcTest.java]; " + HEIRS + "BCalcTest.java demo.BCalcTest [" + HEIRS + "MidCalcTest.java, " + HEIRS
                + "AbstractCalcTest.java]";
        check("abstract heirs: the test files of its module whose top-level class is not abstract and extends it, directly or through another class, with the files between; "
                + "not a nested class, a class whose file is not named as a test, a class file without a source, a file that is not a class file, nor a class of another module",
                heirsOf(m, file).equals(every));
        check("abstract heirs: a file of the change among them is set apart: not run for it, and the others are",
                sdlc.check.Runners.mavenHeirs(m, file, java.util.Set.of(HEIRS + "ACalcTest.java")).equals(HEIRS + "BCalcTest.java demo.BCalcTest [" + HEIRS + "MidCalcTest.java, "
                        + HEIRS + "AbstractCalcTest.java]"));
        check("abstract heirs: where every one of them is a file of the change, none is run and no reason is given, for they extend it",
                sdlc.check.Runners.mavenHeirs(m, file, java.util.Set.of(HEIRS + "ACalcTest.java", HEIRS + "BCalcTest.java")).equals("apart"));
        Files.write(t.resolve("ACalcTest.class"), classBytes("demo/ACalcTest", "demo/Helper", PLAIN_CLASS));
        Files.write(t.resolve("Helper.class"), classBytes("demo/Helper", "demo/AbstractCalcTest", ABSTRACT_CLASS));
        check("abstract heirs: through a class whose file is not named as a test too", heirsOf(m, file).equals(HEIRS + "ACalcTest.java demo.ACalcTest [" + HEIRS
                + "Helper.java, " + HEIRS + "AbstractCalcTest.java]; " + HEIRS + "BCalcTest.java demo.BCalcTest [" + HEIRS + "MidCalcTest.java, " + HEIRS + "AbstractCalcTest.java]"));
        Files.write(t.resolve("BCalcTest.class"), classBytes("demo/BCalcTest", "demo/MidCalcTest", PLAIN_CLASS, "<init>", "check"));
        check("abstract heirs: with the names of the methods each class of the chain declares", heirsOf(m, file).contains("BCalcTest.java=[check], "));
        classes(m);
        check("abstract heirs: a file whose class is abstract but extended by none of them is not a file they run", heirsOf(m, HEIRS + "MidCalcTest.java")
                .equals(HEIRS + "BCalcTest.java demo.BCalcTest [" + HEIRS + "MidCalcTest.java, " + HEIRS + "AbstractCalcTest.java]"));
        Files.write(t.resolve("AbstractCalcTest.class"), classBytes("demo/AbstractCalcTest", "demo/MissingSource", ABSTRACT_CLASS));
        Files.write(t.resolve("MissingSource.class"), classBytes("demo/MissingSource", "demo/AbstractCalcTest", ABSTRACT_CLASS));
        check("abstract heirs: a missing source above the chosen parent stops the chain there, and a compiled cycle ends",
                heirsOf(m, file).equals(every));
        Files.delete(t.resolve("MissingSource.class"));
        Files.write(t.resolve("AbstractCalcTest.class"), classBytes("demo/AbstractCalcTest", "java/lang/Object", PLAIN_CLASS));
        boolean concrete = heirsOf(m, file).equals("concrete");
        Files.write(t.resolve("AbstractCalcTest.class"), classBytes("demo/AbstractCalcTest", "java/lang/Object", INTERFACE));
        boolean face = heirsOf(m, file).equals("concrete");
        Files.write(t.resolve("AbstractCalcTest.class"), java.util.Arrays.copyOf(classBytes("demo/AbstractCalcTest", "java/lang/Object", ABSTRACT_CLASS), 30));
        String cutOwn = heirsOf(m, file);
        Files.write(t.resolve("AbstractCalcTest.class"), classBytes("demo/Other", "java/lang/Object", ABSTRACT_CLASS));
        String misnamedOwn = heirsOf(m, file);
        Files.delete(t.resolve("AbstractCalcTest.class"));
        String absent = heirsOf(m, file);
        check("abstract heirs: a class that is not abstract, or an interface, is not followed and needs no reason", concrete && face);
        check("abstract heirs: a file not compiled under its name, or whose own class file cannot be read or names another class, is not followed, and the line says why",
                cutOwn.equals(LOOK + "its class file cannot be read (demo/AbstractCalcTest.class: it ends early)")
                && misnamedOwn.equals(LOOK + "its class file cannot be read (demo/AbstractCalcTest.class: it names itself as another class)")
                && absent.equals(LOOK + "the check's build wrote no class file for it under target/test-classes (the build may write its classes elsewhere, such as a "
                        + "testOutputDirectory of the pom)"));
        classes(m);
        Files.delete(t.resolve("ACalcTest.class"));
        Files.delete(t.resolve("BCalcTest.class"));
        check("abstract heirs: where only a class Surefire does not run by its name (a nested class of a file not named as a test, a class not named as one) or a "
                + "class of another module extends it, nothing runs it, and why", heirsOf(m, file).equals(why + "no test class of its module extends it (a class of another "
                        + "module is not looked for)"));
        classes(m);
        for (int i = 0; i < 18; i++) {
            write(m, HEIRS + "S" + i + "Test.java", "package demo;\n");
            Files.write(t.resolve("S" + i + "Test.class"), classBytes("demo/S" + i + "Test", "demo/AbstractCalcTest", PLAIN_CLASS));
        }
        boolean twenty = heirsOf(m, file).split("; ").length == 20;
        write(m, HEIRS + "S18Test.java", "package demo;\n");
        Files.write(t.resolve("S18Test.class"), classBytes("demo/S18Test", "demo/AbstractCalcTest", PLAIN_CLASS));
        boolean apartOne = sdlc.check.Runners.mavenHeirs(m, file, java.util.Set.of(HEIRS + "S18Test.java")).split("; ").length == 20;
        check("abstract heirs: 20 files that run it are run; more are not, and the line says how many; a file of the change set apart is not counted",
                twenty && apartOne && heirsOf(m, file).equals(why + "21 test files of its module extend it, more than the 20 the check runs for one file"));
        for (int i = 0; i < 19; i++) {
            Files.delete(m.resolve(HEIRS + "S" + i + "Test.java"));
            Files.delete(t.resolve("S" + i + "Test.class"));
        }
        write(m, HEIRS + "Bad Test.java", "package demo;\n");
        Files.write(t.resolve("Bad Test.class"), classBytes("demo/Bad Test", "demo/AbstractCalcTest", PLAIN_CLASS));
        check("abstract heirs: where one of them has a name that cannot be passed to Maven safely, none is run, and why",
                heirsOf(m, file).equals(why + "a test file of its module that extends it has a name with characters that cannot be passed to Maven safely, so none of them is run"));
        Files.delete(m.resolve(HEIRS + "Bad Test.java"));
        Files.delete(t.resolve("Bad Test.class"));

        String ofIt = " of the module of " + file + ": ";
        write(m, HEIRS + "HelperCheck.java", "package demo;\n");
        Files.write(t.resolve("HelperCheck.class"), classBytes("demo/HelperCheck", "demo/AbstractCalcTest", PLAIN_CLASS));
        Files.write(t.resolve("Outer$ImplTest.class"), classBytes("demo/Outer$ImplTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        String unnamed = heirsOf(m, file);
        check("abstract heirs: a class that extends it whose file is not named as Surefire runs by default (a class the project's own includes or Failsafe may run) is "
                + "never passed over: it is named under Not checked, with why, and makes the classes judged not all that run it; so is a nested class of such a file",
                unnamed.equals("notes [the class file demo/Outer$ImplTest.class" + ofIt + "not judged, as it is a nested, local or anonymous class: the check judges the top-level "
                        + "class of a test file only, the class file demo/HelperCheck.class" + ofIt + "not judged, as the name of its file is not one Surefire runs by default (Test*, *Test, "
                        + "*Tests, *TestCase): whether the build runs it another way (Failsafe runs *IT, say) is not known]; unjudged demo/Outer$ImplTest.class, "
                        + "demo/HelperCheck.class; " + every));
        Files.delete(m.resolve(HEIRS + "HelperCheck.java"));
        Files.delete(t.resolve("HelperCheck.class"));
        classes(m);
        Files.write(t.resolve("ACalcTest$1.class"), classBytes("demo/ACalcTest$1", "demo/AbstractCalcTest", PLAIN_CLASS));
        Files.write(t.resolve("ACalcTest$1Local.class"), classBytes("demo/ACalcTest$1Local", "demo/AbstractCalcTest", PLAIN_CLASS));
        Files.write(t.resolve("ACalcTest$Inner$2.class"), classBytes("demo/ACalcTest$Inner$2", "demo/AbstractCalcTest", PLAIN_CLASS));
        Files.write(t.resolve("ACalcTest$$1More.class"), classBytes("demo/ACalcTest$$1More", "demo/AbstractCalcTest", PLAIN_CLASS));
        String anonymous = heirsOf(m, file);
        check("abstract heirs: an anonymous or local class that extends it, and a nested class whose name starts with a digit after its $ (JUnit 5 runs a @Nested "
                + "one), are named under Not checked as nested, local or anonymous classes, and make the classes judged not all that run it: " + anonymous,
                anonymous.equals("notes [the class files demo/ACalcTest$$1More.class, demo/ACalcTest$1.class, demo/ACalcTest$1Local.class, demo/ACalcTest$Inner$2.class"
                        + ofIt + "not judged, as they are nested, local or anonymous classes: the check judges the top-level class of a test file only]; unjudged "
                        + "demo/ACalcTest$$1More.class, demo/ACalcTest$1.class, demo/ACalcTest$1Local.class and 1 more; " + every));
        for (String a : new String[] {"ACalcTest$1", "ACalcTest$1Local", "ACalcTest$Inner$2", "ACalcTest$$1More"}) Files.delete(t.resolve(a + ".class"));
        Files.write(t.resolve("KCalcTest.class"), classFrom("demo/KCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS, "KCalcTest.kt"));
        Files.write(t.resolve("GCalcTest.class"), classFrom("demo/GCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS, "GCalcTest.groovy"));
        check("abstract heirs: a class compiled from Kotlin or Groovy that extends it is named under Not checked as not compiled from a Java test file, and makes the "
                + "classes judged not all that run it", heirsOf(m, file).equals("notes [the class files demo/GCalcTest.class (from GCalcTest.groovy), demo/KCalcTest.class "
                        + "(from KCalcTest.kt)" + ofIt + "not judged, as they were not compiled from a Java test file: the check judges Java test files only]; unjudged "
                        + "demo/GCalcTest.class, demo/KCalcTest.class; " + every));
        Files.delete(t.resolve("KCalcTest.class"));
        Files.delete(t.resolve("GCalcTest.class"));
        Files.write(t.resolve("ZCalcTest.class"), classFrom("demo/ZCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS, "Helper.java"));
        check("abstract heirs: a further top-level class of a source of another name (ZCalcTest in Helper.java) is named as such, not as a class of another package",
                heirsOf(m, file).equals("notes [the class file demo/ZCalcTest.class (in " + HEIRS + "Helper.java)" + ofIt + "not judged, as it is a further top-level class of a "
                        + "source of another name: the check judges the class of a test file's own name only]; unjudged demo/ZCalcTest.class; " + every));
        Files.delete(t.resolve("ZCalcTest.class"));
        String up = "demo/AbstractCalcTest";
        for (int i = 0; i < 65; i++) {
            Files.write(t.resolve("Deep" + i + ".class"), classBytes("demo/Deep" + i, up, ABSTRACT_CLASS));
            write(m, HEIRS + "Deep" + i + ".java", "package demo;\n");
            up = "demo/Deep" + i;
        }
        write(m, HEIRS + "DeepTest.java", "package demo;\n");
        Files.write(t.resolve("DeepTest.class"), classBytes("demo/DeepTest", up, PLAIN_CLASS));
        String tooDeep = heirsOf(m, file);
        Files.write(t.resolve("DeepTest.class"), classBytes("demo/DeepTest", "demo/Deep62", PLAIN_CLASS));
        String shallow = heirsOf(m, file);
        check("abstract heirs: more than 64 classes above a class are not followed: it is named under Not checked, with why, and makes the classes judged not all that "
                + "run it; at 64 it is followed", tooDeep.equals("notes [the class file demo/DeepTest.class" + ofIt + "not judged, as more than 64 classes are above it in the "
                        + "compiled tests: whether it extends the class of that file is not known]; unjudged demo/DeepTest.class; " + every)
                && shallow.contains(HEIRS + "DeepTest.java demo.DeepTest [" + HEIRS + "Deep62.java, ") && !shallow.contains("more than 64"));
        for (int i = 0; i < 65; i++) {
            Files.delete(t.resolve("Deep" + i + ".class"));
            Files.delete(m.resolve(HEIRS + "Deep" + i + ".java"));
        }
        Files.delete(t.resolve("DeepTest.class"));
        Files.delete(m.resolve(HEIRS + "DeepTest.java"));
        classes(m);

        String unread = "why: a compiled class or a test source of its module cannot be read (%s), so whether a class that extends it runs its tests is not known";
        byte[] good = Files.readAllBytes(t.resolve("ACalcTest.class"));
        Files.write(t.resolve("ACalcTest.class"), java.util.Arrays.copyOf(good, 20));
        String cut = heirsOf(m, file);
        Files.write(t.resolve("ACalcTest.class"), "PK\u0003\u0004 a jar".getBytes(StandardCharsets.UTF_8));
        String wrong = heirsOf(m, file);
        Files.write(t.resolve("ACalcTest.class"), java.util.Arrays.copyOf(good, good.length + 2));
        String longer = heirsOf(m, file);
        Files.write(t.resolve("ACalcTest.class"), java.util.Arrays.copyOf(good, (16 << 20) + 1));
        String large = heirsOf(m, file);
        String forged = "\n  2 fail before the change and pass after it\n      src/test/java/demo/FakeTest.java  [Maven Surefire]\n        FakeTest.halves\u001B[31m";
        Files.write(t.resolve("ACalcTest.class"), classBytes("demo/Other" + forged, "demo/AbstractCalcTest", PLAIN_CLASS));
        String misnamed = heirsOf(m, file);
        Files.write(t.resolve("ACalcTest.class"), classBytes("demo/ACalcTest", "demo/../../x" + forged, PLAIN_CLASS));
        String upward = heirsOf(m, file);
        Files.write(t.resolve("ACalcTest.class"), classBytes("demo/ACalcTest", "a/".repeat(30_000) + "Base", PLAIN_CLASS));
        String deepSuper = heirsOf(m, file);
        Files.write(t.resolve("ACalcTest.class"), classBytes("demo/ACalcTest", "demo/" + "B".repeat(996), PLAIN_CLASS));
        String longName = heirsOf(m, file);
        Files.write(t.resolve("ACalcTest.class"), good);
        Files.write(t.resolve("MidCalcTest.class"), java.util.Arrays.copyOf(Files.readAllBytes(t.resolve("MidCalcTest.class")), 30));
        String between = heirsOf(m, file);
        classes(m);
        check("abstract heirs: a class file of a test source that is cut short, not a class file, goes on after its end, is too large, names itself as another class or its "
                + "superclass as no compiler does is refused without a crash, and nothing is run: the line says which file and why, never a name the class file gives",
                cut.equals(unread.formatted("demo/ACalcTest.class: it ends early")) && wrong.equals(unread.formatted("demo/ACalcTest.class: it is not a class file"))
                && longer.equals(unread.formatted("demo/ACalcTest.class: it goes on after its end")) && large.equals(unread.formatted("demo/ACalcTest.class: it is larger than 16 MB"))
                && misnamed.equals(unread.formatted("demo/ACalcTest.class: it names itself as another class"))
                && upward.equals(unread.formatted("demo/ACalcTest.class: it names its superclass in a way no compiler writes"))
                && between.equals(unread.formatted("demo/MidCalcTest.class: it ends early")));
        check("abstract heirs: a superclass named in 30000 parts, or longer than 1000 characters, is refused as no compiler's name, by a loop that costs no more than its "
                + "length, without a crash", deepSuper.equals(unread.formatted("demo/ACalcTest.class: it names its superclass in a way no compiler writes"))
                && longName.equals(unread.formatted("demo/ACalcTest.class: it names its superclass in a way no compiler writes")));
        Files.write(t.resolve("BCalcTest.class"), classFrom("demo/BCalcTest", "demo/MidCalcTest", PLAIN_CLASS, "Other.java"));
        String other = heirsOf(m, file);
        Files.write(t.resolve("BCalcTest.class"), classFrom("demo/BCalcTest", "demo/MidCalcTest", PLAIN_CLASS, null));
        String noSource = heirsOf(m, file);
        Files.write(t.resolve("ACalcTest.class"), classFrom("demo/ACalcTest", "demo/AbstractCalcTest", PLAIN_CLASS, "Other.java"));
        String noneLeft = heirsOf(m, file);
        Files.write(t.resolve("ACalcTest.class"), classFrom("demo/ACalcTest", "demo/AbstractCalcTest", PLAIN_CLASS, null));
        String nameless = heirsOf(m, file);
        classes(m);
        String passed = "notes [the class file demo/BCalcTest.class of the module of " + file + ": not judged, as its SourceFile attribute does not name the test file of its "
                + "name: the class was compiled from another source]; ";
        check("abstract heirs: a class whose class file says it was compiled from another source is not judged under the file of its name: Not checked says so, and "
                + "the others are judged", other.equals(passed + "unjudged demo/BCalcTest.class; " + HEIRS + "ACalcTest.java demo.ACalcTest [" + HEIRS + "AbstractCalcTest.java]"));
        check("abstract heirs: a class whose class file names no source is not judged either, and Not checked says that the check cannot tell which file it was "
                + "compiled from", noSource.equals("notes [the class file demo/BCalcTest.class of the module of " + file + ": not judged, as it does not name its source (the "
                        + "tests are compiled without source names), so the check cannot tell which file it was compiled from]; unjudged demo/BCalcTest.class; " + HEIRS
                        + "ACalcTest.java demo.ACalcTest [" + HEIRS + "AbstractCalcTest.java]"));
        Files.write(t.resolve("ZCalcTest.class"), classBytes("demo/ZCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        String sourceless = heirsOf(m, file);
        Files.delete(t.resolve("ZCalcTest.class"));
        Files.createDirectories(t.resolveSibling("other"));
        Files.write(t.resolveSibling("other").resolve("BCalcTest.class"), classFrom("other/BCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS, "BCalcTest.java"));
        String astray = heirsOf(m, file);
        Runners_deleteTree(t.resolveSibling("other"));
        Files.write(t.resolve("ACalcTest$Inner.class"), classBytes("demo/ACalcTest$Inner", "demo/AbstractCalcTest", PLAIN_CLASS));
        String inner = heirsOf(m, file);
        String innerApart = sdlc.check.Runners.mavenHeirs(m, file, java.util.Set.of(HEIRS + "ACalcTest.java"));
        Files.delete(t.resolve("ACalcTest$Inner.class"));
        String of = "notes [the class file %s of the module of " + file + ": not judged, as %s]; unjudged %s; ";
        check("abstract heirs: every class file of the module whose class extends it is found, in any package folder: one with no test file of its name in the folder of "
                + "its package is not judged, and Not checked names it, with the file its SourceFile names where there is one",
                sourceless.equals(of.formatted("demo/ZCalcTest.class", "no test file of its name is in the folder of its package (a source that declares another package "
                        + "than its folder is compiled there)", "demo/ZCalcTest.class") + every)
                && astray.equals(of.formatted("other/BCalcTest.class (its SourceFile names BCalcTest.java, the name of " + HEIRS + "BCalcTest.java)", "no test file of its name "
                        + "is in the folder of its package (a source that declares another package than its folder is compiled there)", "other/BCalcTest.class") + every));
        check("abstract heirs: a nested class that extends it is not judged, and Not checked names it; one in a file of the change is run by its file",
                inner.equals(of.formatted("demo/ACalcTest$Inner.class", "it is a nested, local or anonymous class: the check judges the top-level class of a test "
                        + "file only", "demo/ACalcTest$Inner.class") + every)
                && innerApart.equals(HEIRS + "BCalcTest.java demo.BCalcTest [" + HEIRS + "MidCalcTest.java, " + HEIRS + "AbstractCalcTest.java]"));
        check("abstract heirs: and where no class that extends it names its source, the line says so", nameless.equals("why: it declares an abstract class, whose tests run "
                + "only in the classes that extend it, and the class files of the classes that extend it do not name their source (the tests are compiled without source "
                + "names), so the check cannot tell which file each was compiled from, and none is judged"));
        Proc.Budget gone = new Proc.Budget(0, 10, () -> 1);
        check("abstract heirs: the walk of the test sources looks at the clock: where the time is gone, it stops, says why, and the budget is cut",
                sdlc.check.Runners.mavenHeirs(m, file, gone).equals("why: a compiled class or a test source of its module cannot be read (the time ran out while its test "
                        + "sources were read), so whether a class that extends it runs its tests is not known") && gone.cut());
        // a clock that moves one step each time it is read, with the time gone at step k: some k ends after the walk of the sources, among the class files
        java.util.List<String> late = new java.util.ArrayList<>();
        for (int k = 1; k <= 400 && late.isEmpty(); k++) {
            long[] step = {0};
            Proc.Budget at = new Proc.Budget(k, 10, () -> step[0]++);
            String said = sdlc.check.Runners.mavenHeirs(m, file, at);
            if (said.contains("(the time ran out while they were read)") && at.cut()) late.add(said);
        }
        check("abstract heirs: the reading of the class files looks at the clock too: where the time is gone after the walk of the sources, it stops, says why, and "
                + "the budget is cut", late.size() == 1 && late.get(0).equals("why: a compiled class or a test source of its module cannot be read (the time ran out while "
                + "they were read), so whether a class that extends it runs its tests is not known"));
        check("abstract heirs: where no other extends it, the line says why", noneLeft.equals("why: it declares an abstract class, whose tests run only in the classes that "
                + "extend it, and the class that extends it in a test file of its module was compiled from another source, so it is not judged under that file"));
        String oddName = "X\u001B[31m‮Test";
        Path odd;
        try {
            odd = m.resolve(HEIRS + oddName + ".java");
        } catch (java.nio.file.InvalidPathException e) { // no locale: file names are ASCII
            oddName = "X\u001B[31mTest";
            odd = m.resolve(HEIRS + oddName + ".java");
        }
        Path oddClass = t.resolve(oddName + ".class");
        Files.writeString(odd, "package demo;\n");
        Files.write(oddClass, "junk".getBytes(StandardCharsets.UTF_8));
        String byPath = heirsOf(m, file);
        Files.delete(odd);
        Files.delete(oddClass);
        check("abstract heirs: a path is shown on one line, without control or format characters",
                byPath.startsWith("why: a compiled class or a test source of its module cannot be read (demo/X?[31m") && byPath.contains("Test.class: it is not a class file)")
                && byPath.chars().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT));
        Files.createSymbolicLink(m.resolve(HEIRS + "LinkCalcTest.java"), m.resolve(HEIRS + "ACalcTest.java"));
        Files.write(t.resolve("LinkCalcTest.class"), classBytes("demo/LinkCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        check("abstract heirs: a test source that is a link is no source: its class is not run, and Not checked names it", heirsOf(m, file).equals("notes [the class file "
                + "demo/LinkCalcTest.class of the module of " + file + ": not judged, as its test file is a link, which the check does not read through]; unjudged "
                + "demo/LinkCalcTest.class; " + every));
        Files.delete(m.resolve(HEIRS + "LinkCalcTest.java"));
        Files.delete(t.resolve("LinkCalcTest.class"));
        Path midSource = m.resolve(HEIRS + "MidCalcTest.java"), kept = m.resolve("MidCalcTest.kept");
        Files.move(midSource, kept);
        Files.createSymbolicLink(midSource, kept);
        check("abstract heirs: a class between whose source is a link is not followed: what extends the file through it is not run, and Not checked names it",
                heirsOf(m, file).equals("notes [the class file demo/BCalcTest.class of the module of " + file + ": not judged, as a class between it and the class of that "
                        + "file has no test file of its name that is not a link]; unjudged demo/BCalcTest.class; " + HEIRS + "ACalcTest.java demo.ACalcTest [" + HEIRS
                        + "AbstractCalcTest.java]"));
        Files.delete(midSource);
        Files.move(kept, midSource);
        Path deep = m.resolve("deep");
        Files.move(t, deep);
        Files.createSymbolicLink(t, deep);
        String deeper = heirsOf(m, file);
        Files.delete(t);
        Files.move(deep, t);
        check("abstract heirs: a class file reached through a link deeper in the compiled classes is not read, and the line says why",
                deeper.equals(LOOK + "its class file cannot be read (demo/AbstractCalcTest.class: it is reached through a link)"));
        Path compiled = m.resolve("a/target/test-classes"), elsewhere = m.resolve("elsewhere");
        Files.move(compiled, elsewhere);
        Files.createSymbolicLink(compiled, elsewhere);
        String behind = LOOK + "there are no compiled tests under target/test-classes of its module, or they are behind a link";
        boolean linkedClasses = heirsOf(m, file).equals(behind);
        Files.delete(compiled);
        Files.createDirectories(m.resolve("a/target2"));
        Files.move(elsewhere, m.resolve("a/target2/test-classes"));
        Files.move(m.resolve("a/target"), m.resolve("a/target-old"));
        Files.createSymbolicLink(m.resolve("a/target"), m.resolve("a/target2"));
        boolean linkedTarget = heirsOf(m, file).equals(behind);
        check("abstract heirs: compiled classes behind a link are not read, and the line says why", linkedClasses && linkedTarget);
        try (Stream<Path> s = Files.walk(m)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    // Each case is "name:how" (pass, fail or skip) of a Surefire report of one class, or "Class::name:how" for a case of another class in it.
    private static String surefire(String cls, String... cases) {
        StringBuilder out = new StringBuilder("<testsuite name=\"" + cls + "\">\n");
        for (String c : cases) {
            String in = c.contains("::") ? c.substring(0, c.indexOf("::")) : cls, rest = c.contains("::") ? c.substring(c.indexOf("::") + 2) : c;
            String name = rest.substring(0, rest.lastIndexOf(':')), how = rest.substring(rest.lastIndexOf(':') + 1);
            out.append("  <testcase name=\"").append(name).append("\" classname=\"").append(in).append("\">")
                    .append(how.equals("fail") ? "<failure message=\"expected: &lt;2&gt; but was: &lt;1&gt;\" type=\"org.opentest4j.AssertionFailedError\">x</failure>"
                            : how.equals("skip") ? "<skipped/>" : "")
                    .append("</testcase>\n");
        }
        return out.append("</testsuite>\n").toString();
    }

    private static final String INNER = "demo.AbstractCalcTest$InnerTest::";

    // A stand-in for Maven made of sh and git alone: it logs each call, and puts in place the classes it "compiled", kept in a repository of fixtures
    // (under out/ where the build is relocated), as the ref named by the abstract file as the side has it; for test, it puts the report kept for each
    // class it is asked to run, by the code and the abstract file as the side has them.
    private static final String MVNW = """
            #!/bin/sh
            fix='%s'
            code=none
            if [ -f src/main/code.txt ]; then read -r code < src/main/code.txt; fi
            variant=plain
            while IFS= read -r line || [ -n "$line" ]; do case $line in '// v: '*) variant=${line#// v: } ;; esac; done < src/test/java/demo/AbstractCalcTest.java
            tests=
            goal=
            eff=
            for a in "$@"; do case $a in -Dtest=*) tests=${a#-Dtest=} ;; test|test-compile|process-test-resources) goal=$a ;; *:effective-pom) eff=1 ;; -Doutput=*) out=${a#-Doutput=} ;; esac; done
            if [ -n "$eff" ]; then
              inc=
              if [ -f chooses ]; then inc='<configuration><includes><include>**/*Check.java</include></includes></configuration>'; fi
              props=
              if [ -f profiled ] && [ -n "$tests" ]; then props='<properties><x>1</x></properties>'; fi
              here=$(pwd)
              printf '<project>%%s<build><testSourceDirectory>%%s/src/test/java</testSourceDirectory><directory>%%s/target</directory><testOutputDirectory>%%s/target/test-classes</testOutputDirectory><plugins><plugin><artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version>%%s<executions><execution><id>default-test</id><phase>test</phase><goals><goal>test</goal></goals></execution></executions></plugin></plugins></build></project>\n' "$props" "$here" "$here" "$here" "$inc" > "$out"
              if [ -f rewrite-output ]; then : > target/test-classes/demo/MidCalcTest.class; fi
              echo effective-pom >> "$fix/effective.log"
              exit 0
            fi
            printf '%%s %%s\\n' "$goal" "$tests" >> "$fix/calls.log"
            if [ "$goal" = process-test-resources ]; then
              if [ -f forged ] || [ -f only-forged ]; then git --git-dir="$fix/.git" --work-tree=. checkout -q -f forged -- target/test-classes || exit 1; fi
              if [ -f early-junk ]; then git --git-dir="$fix/.git" --work-tree=. checkout -q -f junk -- target/test-classes || exit 1; fi
              if [ -f early-own ]; then git --git-dir="$fix/.git" --work-tree=. checkout -q -f main -- target/test-classes || exit 1; fi
              exit 0
            fi
            if [ -f unbuildable ] || { [ -f src/test/java/demo/NewThingTest.java ] && [ "$code" != fixed ]; }; then echo "[ERROR] COMPILATION ERROR"; exit 1; fi
            ref=main
            case $variant in c-*) ref=concrete ;; esac
            if [ -f only-forged ]; then ref=alone; fi
            to=.
            if [ -f relocated ]; then to=out; fi
            git --git-dir="$fix/.git" --work-tree=. checkout -q -f main -- target/surefire-reports || exit 1
            git --git-dir="$fix/.git" --work-tree="$to" checkout -q -f "$ref" -- target/test-classes || exit 1
            if [ -f rewrite-output ]; then
              git --git-dir="$fix/.git" --work-tree=. checkout -q -f forged -- target/test-classes/demo/MidCalcTest.class || exit 1
            fi
            [ "$goal" = test ] || exit 0
            status=0
            IFS=,
            for t in $tests; do
              r="HEAD:reports/$code-$variant/$t.xml"
              git --git-dir="$fix/.git" cat-file -e "$r" 2>/dev/null || continue
              git --git-dir="$fix/.git" cat-file blob "$r" > "target/surefire-reports/TEST-$t.xml"
              while IFS= read -r line || [ -n "$line" ]; do case $line in *'<failure'*) status=1 ;; esac; done < "target/surefire-reports/TEST-$t.xml"
            done
            [ "$status" = 0 ] || echo "[ERROR] There are test failures."
            exit "$status"
            """;

    private static void fixtures(Path fix, Map<String, String[][]> reports) throws IOException {
        Path t = fix.resolve("target/test-classes/demo");
        Files.createDirectories(t);
        Files.write(t.resolve("AbstractCalcTest.class"), classBytes("demo/AbstractCalcTest", "java/lang/Object", ABSTRACT_CLASS));
        Files.write(t.resolve("ACalcTest.class"), classBytes("demo/ACalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        Files.write(t.resolve("BCalcTest.class"), classBytes("demo/BCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        Files.write(t.resolve("DCalcTest.class"), classBytes("demo/DCalcTest", "demo/MidCalcTest", PLAIN_CLASS));
        write(fix, "target/surefire-reports/.kept", "");
        for (Map.Entry<String, String[][]> e : reports.entrySet()) {
            write(fix, "reports/" + e.getKey() + "/demo.ACalcTest.xml", surefire("demo.ACalcTest", e.getValue()[0]));
            write(fix, "reports/" + e.getKey() + "/demo.BCalcTest.xml", surefire("demo.BCalcTest", e.getValue()[1]));
        }
        git(fix, "init", "-q", "-b", "main");
        commit(fix, "fixtures");
        git(fix, "checkout", "-q", "-b", "concrete");
        Files.write(t.resolve("AbstractCalcTest.class"), classBytes("demo/AbstractCalcTest", "java/lang/Object", PLAIN_CLASS));
        commit(fix, "the class concrete");
        // a class file kept among the test resources, copied before the compiler runs: a class whose source declares another
        git(fix, "checkout", "-q", "main");
        git(fix, "checkout", "-q", "-b", "forged");
        for (String c : new String[] {"AbstractCalcTest", "ACalcTest", "BCalcTest", "DCalcTest"}) Files.delete(t.resolve(c + ".class"));
        Files.write(t.resolve("CCalcTest.class"), classBytes("demo/CCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        Files.write(t.resolve("MidCalcTest.class"), classBytes("demo/MidCalcTest", "demo/AbstractCalcTest", ABSTRACT_CLASS));
        commit(fix, "class files among the test resources");
        git(fix, "checkout", "-q", "main");
        git(fix, "checkout", "-q", "-b", "alone");
        for (String c : new String[] {"ACalcTest", "BCalcTest", "DCalcTest"}) Files.delete(t.resolve(c + ".class"));
        commit(fix, "only the abstract class compiled");
        // a file the compiler writes over, put there before it ran: junk where the class file of a test source will be
        git(fix, "checkout", "-q", "main");
        git(fix, "checkout", "-q", "-b", "junk");
        for (String c : new String[] {"AbstractCalcTest", "BCalcTest", "DCalcTest"}) Files.delete(t.resolve(c + ".class"));
        Files.write(t.resolve("ACalcTest.class"), "junk".getBytes(StandardCharsets.UTF_8));
        commit(fix, "junk where a class file will be");
        git(fix, "checkout", "-q", "main");
    }

    // The build pass B makes, through the real Maven runner and the stand-in for Maven: what it reads, and what it never reads.
    private static void mavenBuild(Path m, Path fix) throws IOException {
        if (Proc.WINDOWS) return;
        fixtures(fix, Map.of());
        Path log = fix.resolve("calls.log");
        write(m, "mvnw", MVNW.formatted(fix.toString()));
        write(m, "pom.xml", "<project/>\n");
        write(m, "out/.kept", "");
        String file = "src/test/java/demo/AbstractCalcTest.java";
        write(m, file, "package demo;\n\nabstract class AbstractCalcTest {}\n// v: plain\n");
        for (String c : new String[] {"ACalcTest", "BCalcTest", "CCalcTest"}) write(m, "src/test/java/demo/" + c + ".java", "package demo;\n\nclass " + c + " extends AbstractCalcTest {}\n");
        Path t = m.resolve("target/test-classes/demo");
        Files.createDirectories(t);
        Files.write(t.resolve("CCalcTest.class"), classBytes("demo/CCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        String both = "src/test/java/demo/ACalcTest.java demo.ACalcTest [" + file + "]; src/test/java/demo/BCalcTest.java demo.BCalcTest [" + file + "]";
        check("abstract build: before reading, the test classes are removed and built again by one Maven call that compiles the tests and runs none: a class file "
                + "an earlier build left (CCalcTest) is not read", sdlc.check.Runners.mavenAbstracts(m, file).equals("maybe; " + both)
                && Files.readString(log).equals("process-test-resources \ntest-compile \n") && Files.notExists(t.resolve("CCalcTest.class")));
        write(m, "forged", "");
        String forged = sdlc.check.Runners.mavenAbstracts(m, file);
        Files.delete(m.resolve("forged"));
        check("abstract build: a class file the build put there before the compiler ran (a test resource), here of a test source that declares another class, is not "
                + "read: it is not taken for a file that extends the abstract file, and the others are; it is named as not read, and as not judged",
                forged.startsWith("maybe; notes [the class file demo/CCalcTest.class of the module of " + file + ": not read, as it was under target/test-classes before the "
                        + "tests were compiled, and the compiler did not write it: whether its test file runs the tests of that file is not known")
                && forged.contains("; unjudged demo/CCalcTest.class") && forged.endsWith("; " + both));
        write(m, "early-junk", "");
        String junk = sdlc.check.Runners.mavenAbstracts(m, file);
        Files.delete(m.resolve("early-junk"));
        check("abstract build: a file put there before the compiler ran, whose bytes the compiler then changed, was written by the compiler: it is read, and its class "
                + "is judged", junk.equals("maybe; " + both));
        Files.delete(log);
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong();
        java.util.List<String> given = new java.util.ArrayList<>();
        Proc.watchStarts(advancing(now, 95, given));
        String short_;
        try {
            short_ = Proc.within(new Proc.Budget(100_000_000_000L, 10, now::get), () -> sdlc.check.Runners.mavenAbstracts(m, file));
        } finally {
            Proc.watchStarts(null);
        }
        check("abstract build: under a time to end by, each Maven call is given the time left at its start, and none starts with less than 10 s left: the line says "
                + "why " + given, short_.equals("maybe; " + LOOK + "the check's build of its module (test-compile) was not made in the time it had")
                && given.equals(java.util.List.of("100 of 100 left", "0 of 5 left")) && Files.readString(log).equals("process-test-resources \n"));
        now.set(0);
        given.clear();
        Proc.watchStarts(advancing(now, 100, given));
        String spent;
        write(m, "forged", "");
        try {
            spent = Proc.within(new Proc.Budget(100_000_000_000L, 10, now::get), () -> sdlc.check.Runners.mavenAbstracts(m, file));
        } finally {
            Proc.watchStarts(null);
            Files.delete(m.resolve("forged"));
        }
        check("abstract build: the reading of the compiled tests looks at the clock too: where the time is gone, it stops, and the line says why",
                spent.equals("maybe; " + LOOK + "the time ran out while its compiled tests were read") && given.equals(java.util.List.of("100 of 100 left")));
        write(m, "early-own", "");
        String own = sdlc.check.Runners.mavenAbstracts(m, file);
        Files.delete(m.resolve("early-own"));
        check("abstract build: where the abstract file's own class file was put there before the compiler ran, with the bytes the compiler writes, it is not read, and the "
                + "line says why", own.equals("maybe; " + LOOK + "its class file cannot be read (demo/AbstractCalcTest.class: it was there before the tests were compiled (a test "
                        + "resource, or a step of the build before the compiler, put it there), so the compiler did not write it)"));
        sdlc.check.Runners.hashCaps(2, 512L << 20);
        String many = sdlc.check.Runners.mavenAbstracts(m, file);
        sdlc.check.Runners.hashCaps(100_000, 10);
        String large = sdlc.check.Runners.mavenAbstracts(m, file);
        sdlc.check.Runners.hashCaps(100_000, 512L << 20);
        Path hashed = m.resolve("hashed");
        for (int i = 0; i < 3; i++) write(hashed, "empty" + i + ".class", "");
        String walked = sdlc.check.Runners.hashing(m, hashed, new Proc.Budget(0, 10, () -> 1));
        Runners_deleteTree(hashed);
        Files.createDirectories(hashed);
        Files.write(hashed.resolve("big.class"), new byte[200_000]);
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        String read = sdlc.check.Runners.hashing(m, hashed, new Proc.Budget(10, 10, () -> reads.getAndIncrement() < 2 ? 0 : 10));
        String free = sdlc.check.Runners.hashing(m, hashed, null);
        Runners_deleteTree(hashed);
        check("abstract build: the hashing of the compiled tests looks at the clock for each file (here only empty files, none read) and while a file is read (here "
                + "one file, the time gone after its first block)", walked.equals("the time ran out while its compiled tests were read")
                && read.equals("the time ran out while its compiled tests were read") && free.equals("hashed 1"));
        check("abstract build: compiled tests of more files or bytes than the check hashes are not read, and the line says why",
                many.equals("maybe; " + LOOK + "its compiled tests are more than 2 files") && large.equals("maybe; " + LOOK + "its compiled tests are more than 10 bytes"));
        write(m, "we ird/pom.xml", "<project/>\n");
        write(m, "we ird/" + file, "package demo;\n\nabstract class AbstractCalcTest {}\n");
        String weird = sdlc.check.Runners.mavenAbstracts(m, "we ird/" + file);
        Runners_deleteTree(m.resolve("we ird"));
        check("abstract build: a module whose folder cannot be passed to Maven safely is not built, and the line says why",
                weird.equals("maybe; " + LOOK + "its module folder has characters that cannot be passed to Maven safely"));
        write(m, "test/demo/AbstractCalcTest.java", "package demo;\n\nabstract class AbstractCalcTest {}\n");
        String outside = sdlc.check.Runners.mavenAbstracts(m, "test/demo/AbstractCalcTest.java");
        Runners_deleteTree(m.resolve("test"));
        check("abstract build: a file not under src/test/java of a module (as a file moved by the change, or of a module whose pom.xml the change adds, was before "
                + "it) is not built, and the line says why, not that its class is not abstract",
                outside.equals("no; " + LOOK + "it is not under src/test/java/ of a module with a pom.xml"));
        write(m, "src/test/java/demo/MidCalcTest.java", "package demo;\n\nabstract class MidCalcTest extends AbstractCalcTest {}\n");
        write(m, "src/test/java/demo/DCalcTest.java", "package demo;\n\nclass DCalcTest extends MidCalcTest {}\n");
        write(m, "forged", "");
        String between = sdlc.check.Runners.mavenAbstracts(m, file);
        Files.delete(m.resolve("forged"));
        Files.delete(m.resolve("src/test/java/demo/MidCalcTest.java"));
        Files.delete(m.resolve("src/test/java/demo/DCalcTest.java"));
        check("abstract build: such a class file between a class and the abstract file makes nothing be run for the abstract file, and the line says why",
                between.equals("maybe; why: a compiled class or a test source of its module cannot be read (demo/MidCalcTest.class: it was there before the tests were compiled "
                        + "(a test resource, or a step of the build before the compiler, put it there), so the compiler did not write it), so whether a class that extends it "
                        + "runs its tests is not known"));
        write(m, "only-forged", "");
        String alone = sdlc.check.Runners.mavenAbstracts(m, file);
        Files.delete(m.resolve("only-forged"));
        check("abstract build: and where such a class file is the only file that seems to extend it, nothing is run, and the line says why", alone.equals("maybe; why: it declares "
                + "an abstract class, whose tests run only in the classes that extend it, and the class file of a test source of its module (demo/CCalcTest.class) was there before "
                + "the tests were compiled (a test resource, or a step of the build before the compiler, put it there), so the compiler did not write it, and it is not read"));
        Files.write(t.resolve("AbstractCalcTest.class"), classBytes("demo/AbstractCalcTest", "java/lang/Object", PLAIN_CLASS));
        check("abstract build: whether to build is asked of what is compiled now, which only keeps the check from building where a class file says the class is "
                + "not abstract; what the build wrote decides", sdlc.check.Runners.mavenAbstracts(m, file).equals("no; " + both));
        Files.delete(log);
        Runners_deleteTree(m.resolve("target"));
        Files.createDirectories(t);
        Files.write(t.resolve("AbstractCalcTest.class"), classBytes("demo/AbstractCalcTest", "java/lang/Object", ABSTRACT_CLASS));
        Files.write(t.resolve("CCalcTest.class"), classBytes("demo/CCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        write(m, "relocated", "");
        check("abstract build: where the build writes its classes elsewhere (a relocated testOutputDirectory), class files under target/test-classes, as a repository "
                + "may hold them, are removed before it and never read; the line says why", sdlc.check.Runners.mavenAbstracts(m, file).equals("maybe; " + LOOK + "there are no "
                + "compiled tests under target/test-classes of its module, or they are behind a link")
                && Files.notExists(t.resolve("CCalcTest.class")) && Files.isRegularFile(m.resolve("out/target/test-classes/demo/ACalcTest.class")));
        Files.delete(m.resolve("relocated"));
        write(m, "unbuildable", "");
        check("abstract build: where the build fails, the line says why", sdlc.check.Runners.mavenAbstracts(m, file).equals("maybe; " + LOOK + "the check's build of its "
                + "module (test-compile) failed"));
        Files.delete(m.resolve("unbuildable"));
        Files.createDirectories(t);
        Files.write(t.resolve("CCalcTest.class"), classBytes("demo/CCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        rights(t, "-w-------");
        String opened = sdlc.check.Runners.mavenAbstracts(m, file);
        check("abstract build: a folder of compiled classes that no one may list or enter is opened and removed, and built again", opened.equals("maybe; " + both));
        Files.createDirectories(t);
        Files.write(t.resolve("CCalcTest.class"), classBytes("demo/CCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        Path target = m.resolve("target");
        rights(target, "r-xr-xr-x");
        try {
            if (!Files.isWritable(target)) {
                check("abstract build: a folder of compiled classes that cannot be removed (its folder target may not be changed) is not built over, and the line says why",
                        sdlc.check.Runners.mavenAbstracts(m, file).equals("maybe; " + LOOK + "the compiled tests of its module could not be removed before the check's build"));
            }
        } finally {
            rights(target, "rwxr-xr-x");
        }
        Runners_deleteTree(m.resolve("target"));
        Path away = Files.createTempDirectory("sdlc-away");
        try {
            Files.createDirectories(away.resolve("test-classes/demo"));
            Files.write(away.resolve("test-classes/demo/CCalcTest.class"), classBytes("demo/CCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
            Files.createSymbolicLink(m.resolve("target"), away);
            check("abstract build: a target folder that is a link out of the checkout is neither removed nor read, and the line says why",
                    sdlc.check.Runners.mavenAbstracts(m, file).equals("maybe; " + LOOK + "the compiled tests of its module could not be removed before the check's build")
                    && Files.isRegularFile(away.resolve("test-classes/demo/CCalcTest.class")));
            Files.delete(m.resolve("target"));
        } finally {
            Runners_deleteTree(away);
        }
        Runners_deleteTree(m);
        Runners_deleteTree(fix);
    }

    // A watcher of the starts of processes that moves the clock on by the given seconds at each start (as if the process took them), and keeps what
    // each start was given, of how many seconds left.
    private static Proc.Watcher advancing(java.util.concurrent.atomic.AtomicLong now, long seconds, java.util.List<String> given) {
        return new Proc.Watcher() {
            @Override
            public void started(Proc.Budget budget, long left, int asked, int got) {
                if (budget == null) return;
                given.add(got + " of " + left + " left");
                now.addAndGet(seconds * 1_000_000_000L);
            }

            @Override
            public void window(boolean open) {
            }
        };
    }

    private static void Runners_deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }

    private static String offReport() {
        boolean was = Check.heirs(false);
        try {
            return report(Map.of("runs", "1"));
        } finally {
            Check.heirs(was);
        }
    }

    // The real Maven runner on a change, through pass A and pass B, with the stand-in for Maven.
    private static void mavenAbstract(Path g, Path fix) throws IOException {
        if (Proc.WINDOWS) return;
        // per code and abstract file as a side has them, the cases of ACalcTest, then of BCalcTest
        Map<String, String[][]> reports = new java.util.LinkedHashMap<>();
        for (String code : new String[] {"broken", "fixed"}) {
            boolean fixed = code.equals("fixed");
            reports.put(code + "-plain", new String[][] {{"zero:pass", "own:pass"}, {"zero:pass", "mid:pass"}});
            reports.put(code + "-halves", new String[][] {{"zero:pass", "own:pass", "halves:" + (fixed ? "pass" : "fail")}, {"zero:pass", "mid:pass", "halves:" + (fixed ? "pass" : "fail")}});
            reports.put(code + "-contract", new String[][] {{"zero:pass", "own:pass", "halves:" + (fixed ? "pass" : "fail")}, {"zero:pass", "mid:pass", "halves:pass"}});
            reports.put(code + "-idle", new String[][] {{"zero:pass", "own:pass", "idle:pass"}, {"zero:pass", "mid:pass", "idle:pass"}});
            reports.put(code + "-nested", new String[][] {{"zero:pass", "own:pass", INNER + "inner:pass"}, {"zero:pass", "mid:pass", INNER + "inner:pass"}});
            reports.put(code + "-nested-idle", new String[][] {{"zero:pass", "own:pass", INNER + "inner:pass", INNER + "idle:pass"},
                    {"zero:pass", "mid:pass", INNER + "inner:pass", INNER + "idle:pass"}});
            reports.put(code + "-nested-bad", new String[][] {{"zero:pass", "own:pass", "halves:" + (fixed ? "pass" : "fail"), INNER + "inner:pass", INNER + "bad:fail"},
                    {"zero:pass", "mid:pass", "halves:" + (fixed ? "pass" : "fail"), INNER + "inner:pass", INNER + "bad:fail"}});
            reports.put(code + "-c-plain", new String[][] {{"zero:pass", "own:pass"}, {"zero:pass", "mid:pass"}});
            reports.put(code + "-c-idle", new String[][] {{"zero:pass", "own:pass", "idle:pass"}, {"zero:pass", "mid:pass", "idle:pass"}});
        }
        fixtures(fix, reports);
        write(g, "mvnw", MVNW.formatted(fix.toString()));
        write(g, "pom.xml", "<project/>\n");
        write(g, "out/.kept", "");
        write(g, "src/main/code.txt", "broken\n");
        write(g, "src/test/java/demo/AbstractCalcTest.java", "package demo;\n\nabstract class AbstractCalcTest {}\n// v: plain\n");
        for (String c : new String[] {"ACalcTest", "BCalcTest"}) write(g, "src/test/java/demo/" + c + ".java", "package demo;\n\nclass " + c + " extends AbstractCalcTest {}\n");
        Files.createDirectories(g.resolve("target/test-classes/demo"));
        Files.write(g.resolve("target/test-classes/demo/README.class"), "not a class\n".getBytes(StandardCharsets.UTF_8));
        Files.write(g.resolve("target/test-classes/demo/ZCalcTest.class"), classBytes("demo/ZCalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        git(g, "init", "-q", "-b", "main");
        commit(g, "base");
        Ctx.init(g);
        Path log = fix.resolve("calls.log");
        String file = "      src/test/java/demo/%s.java  [Maven Surefire]  (runs the tests of AbstractCalcTest.java)\n";
        String abs = "      src/test/java/demo/AbstractCalcTest.java  [Maven Surefire]\n";
        String runsIn = abs + "        its tests run in src/test/java/demo/ACalcTest.java, src/test/java/demo/BCalcTest.java";

        write(g, "src/main/code.txt", "fixed\n");
        write(g, "src/test/java/demo/AbstractCalcTest.java", "package demo;\n\nabstract class AbstractCalcTest {}\n// v: halves\n");
        String fixedRun = report(Map.of("runs", "1"));
        check("abstract, Maven: a test added to an abstract class is judged in each class of its module that extends it, from the classes a build of the check "
                + "compiled, and fails before and passes after in each", code == 0 && fixedRun.contains("  2 fail before the change and pass after it\n" + file.formatted("ACalcTest")
                        + "        halves\n" + file.formatted("BCalcTest") + "        halves\n")
                && fixedRun.contains("  1 test file declares an abstract class, whose tests are judged in the test files that extend it (not counted)\n" + runsIn + "\n")
                && !fixedRun.contains("could not be judged"));
        check("abstract, Maven: the abstract file is run as on main, alone, after the change, before it and as it was; then one build after the change and one as it was "
                + "learn that its class is abstract on both sides; then the classes that extend it run in calls that name only them, on each side and in the fourth run, "
                + "and a class file in the tree without a source, or that is not a class file, is not run",
                Files.readString(log).equals("test demo.AbstractCalcTest\n".repeat(3) + "process-test-resources \ntest-compile \n".repeat(2) + "test demo.ACalcTest,demo.BCalcTest\n".repeat(4)));
        Files.delete(log);
        write(g, "rewrite-output", "");
        write(g, "src/test/java/demo/MidCalcTest.java", "package demo;\n\nabstract class MidCalcTest {}\n");
        String rewritten = report(Map.of("runs", "1"));
        Files.delete(g.resolve("rewrite-output"));
        Files.delete(g.resolve("src/test/java/demo/MidCalcTest.java"));
        check("abstract, Maven: a second file sees class bytes rewritten during the settings probe",
                rewritten.contains("its class file cannot be read (demo/MidCalcTest.class: it ends early)"));
        Files.delete(log);
        write(g, "src/test/java/demo/CCalcTest.java", "package demo;\n\nclass CCalcTest extends AbstractCalcTest {}\n");
        git(g, "add", "src/test/java/demo/CCalcTest.java");
        git(g, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m",
                "a test source whose class file a step of the build before the compiler writes", "--", "src/test/java/demo/CCalcTest.java");
        write(g, "forged", "");
        String forgedRun = report(Map.of("runs", "1"));
        Files.delete(g.resolve("forged"));
        git(g, "reset", "-q", "--soft", "HEAD~1");
        git(g, "rm", "-q", "--cached", "src/test/java/demo/CCalcTest.java");
        Files.delete(g.resolve("src/test/java/demo/CCalcTest.java"));
        check("abstract, Maven: a class file put there before the compiler ran, and left as it was by it, is not read, and Not checked names it, though the other classes "
                + "that extend the abstract class are judged", forgedRun.contains("  2 fail before the change and pass after it\n" + file.formatted("ACalcTest"))
                && forgedRun.contains("  - the class file demo/CCalcTest.class of the module of src/test/java/demo/AbstractCalcTest.java: not read, as it was under target/test-classes "
                        + "before the tests were compiled, and the compiler did not write it: whether its test file runs the tests of that file is not known\n")
                && !forgedRun.contains("CCalcTest.java"));
        Files.delete(log);
        Check.clock(() -> 100_000_000_000L);
        java.util.List<String> mavenLate;
        try {
            mavenLate = Check.verdicts(null, 1, 0, true);
        } finally {
            Check.clock(System::nanoTime);
        }
        check("abstract, Maven: where no time is left for the look, the abstract file's line says why, though the class files the look would read are gone",
                mavenLate.contains("src/test/java/demo/AbstractCalcTest.java | UNKNOWN |  | 1 | the file ran after the change and reports no tests: the files that extend it "
                        + "were not run: the time the self test gives ran out first"));
        java.util.Map<String, String> held = new java.util.LinkedHashMap<>();
        for (int hook : new int[] {65, 75, 500, 2000, 100_000}) {
            java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong();
            java.util.List<String> bad = new java.util.ArrayList<>();
            int[] starts = {0};
            Proc.watchStarts(holding(now, (hook - 60) * 1_000_000_000L, bad, starts));
            Check.clock(now::get);
            Check.age(() -> 0);
            Check.stopHookSeconds(hook);
            PrintStream kept = System.err;
            System.setErr(new PrintStream(new java.io.ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            int exit;
            try {
                exit = Check.run(Map.of("stop-hook", "true", "runs", "3"));
            } finally {
                System.setErr(kept);
                Check.stopHookSeconds(600);
                Check.clock(System::nanoTime);
                Proc.watchStarts(null);
            }
            held.put(hook + " s", (bad.isEmpty() ? "held" : new java.util.TreeSet<>(bad).toString()) + ", " + starts[0] + " starts, exit " + exit);
        }
        check("abstract, Maven: as a Stop hook, three runs: every process of pass B (the builds after the change and as it was, each Maven call of each run, git) "
                + "gets no more than the time left at its start and none less than 10 s, and, each taking all it is given, the last ends by the hook's time: " + held,
                held.values().stream().allMatch(v -> v.startsWith("held, ")) && held.get("65 s").startsWith("held, 0 starts") && !held.get("2000 s").equals(held.get("100000 s")));
        Files.delete(log);
        String off = offReport();
        check("abstract, Maven: with pass B off, the check is main's: the abstract file reports no tests, and the classes that extend it are not run",
                code == 0 && off.contains(abs + "        the file ran after the change and reports no tests\n") && !off.contains("ACalcTest")
                && Files.readString(log).equals("test demo.AbstractCalcTest\n".repeat(3)));
        Files.delete(log);
        write(g, "src/test/java/demo/AbstractCalcTest.java", "package demo;\n\nabstract class AbstractCalcTest {}\n// v: contract\n");
        String contract = report(Map.of("runs", "1"));
        check("abstract, Maven: a test that fails before the change in one class and passes before and after in another notices the change: the other says so, by the class",
                code == 0 && contract.contains(file.formatted("BCalcTest") + "        halves: passes before and after here; fails before the change and passes after it in ACalcTest\n"));
        write(g, "src/test/java/demo/AbstractCalcTest.java", "package demo;\n\nabstract class AbstractCalcTest {}\n// v: idle\n");
        String idle = report(Map.of("runs", "1"));
        check("abstract, Maven: one that passes before and after in each class does not test the change, and the check fails",
                code == 1 && idle.contains("  at least 2 new tests pass before and after, so they do not test the change\n" + file.formatted("ACalcTest")));
        write(g, "chooses", "");
        String chosen = report(Map.of("runs", "1"));
        Files.delete(g.resolve("chooses"));
        write(g, "profiled", "");
        String profiled = report(Map.of("runs", "1"));
        Files.delete(g.resolve("profiled"));
        check("abstract, Maven: where Maven's effective model changes with the properties the check gives Maven to name the classes it runs (a profile turned on "
                + "by -Dtest), the same change passes as on main, and the line says why", code == 0 && profiled.contains(abs + "        the file ran after the change and "
                        + "reports no tests: it declares an abstract class, whose tests run only in the classes that extend it, and the build may choose its test classes "
                        + "itself (its effective model changes with the properties the check gives Maven to name the classes it runs (test), as a profile may), so the "
                        + "classes that extend it are not judged\n") && !profiled.contains("ACalcTest.java"));
        check("abstract, Maven: where Maven's effective model says the build chooses its test classes itself (includes), the same change passes as on main: no class "
                + "that extends the abstract class is run, and its line says why", code == 0 && chosen.contains(abs + "        the file ran after the change and reports no "
                        + "tests: it declares an abstract class, whose tests run only in the classes that extend it, and the build may choose its test classes itself (its "
                        + "Surefire configuration sets includes), so the classes that extend it are not judged\n") && !chosen.contains("ACalcTest.java")
                && !chosen.contains("so they do not test the change"));
        git(g, "reset", "-q", "--hard");

        write(g, "src/test/java/demo/AbstractCalcTest.java", "package demo;\n\nabstract class AbstractCalcTest {}\n// v: nested\n");
        commit(g, "a nested test class in the abstract class");
        write(g, "src/main/code.txt", "fixed\n");
        write(g, "src/test/java/demo/AbstractCalcTest.java", "package demo;\n\nabstract class AbstractCalcTest {}\n// v: nested-idle\n");
        String nested = report(Map.of("runs", "1"));
        check("abstract, Maven: the cases of a nested class of the abstract class, which each class that extends it runs under the nested class's name, are given to no "
                + "file in pass B: the abstract file's line names them as not judged", code == 0
                && nested.contains(runsIn + ". Tests of a nested class of it ran in those files and are not judged: AbstractCalcTest$InnerTest.idle, AbstractCalcTest$InnerTest.inner\n")
                && !nested.contains("so it does not test the change") && !nested.contains("more than one test"));
        write(g, "src/test/java/demo/AbstractCalcTest.java", "package demo;\n\nabstract class AbstractCalcTest {}\n// v: nested-bad\n");
        write(g, "src/test/java/demo/ACalcTest.java", "package demo;\n\nclass ACalcTest extends AbstractCalcTest {}\n// touched\n");
        String bad = report(Map.of("runs", "1"));
        check("abstract, Maven: with a class that extends it in the change, pass A judges the nested cases that class runs as main does, as the abstract file's, and a "
                + "failing one fails the check; as the check fails already, the other class is not run, and Not checked says so",
                code == 1 && bad.contains("  1 fails after the change\n" + abs + "        bad: fails: expected: <2> but was: <1>\n") && !bad.contains("its tests run in")
                && bad.contains("  1 fails before the change and passes after it\n      src/test/java/demo/ACalcTest.java  [Maven Surefire]\n        halves\n")
                && !bad.contains("BCalcTest") && bad.contains("  - the test files that extend the abstract class of src/test/java/demo/AbstractCalcTest.java: not run, as the check already fails on the files of the change\n"));
        git(g, "reset", "-q", "--hard");
        git(g, "reset", "-q", "--hard", "HEAD~1");

        write(g, "src/test/java/demo/AbstractCalcTest.java", "package demo;\n\nclass AbstractCalcTest {}\n// v: c-plain\n");
        commit(g, "the class was concrete, and classes extend it");
        write(g, "src/main/code.txt", "fixed\n");
        write(g, "src/test/java/demo/AbstractCalcTest.java", "package demo;\n\nabstract class AbstractCalcTest {}\n// v: idle\n");
        String made = report(Map.of("runs", "1"));
        String madeOff = offReport();
        check("abstract, Maven: a class the change makes abstract, as the build of the check shows it was not, is judged as main judges it: the same lines, the classes "
                + "that extend it not run, but the abstract file's line says why", made.equals(madeOff.replace("reports no tests\n", "reports no tests: its class was not "
                + "abstract before the change, so the test files that extend it are not judged in addition\n")) && !made.contains("ACalcTest") && !made.contains("its tests run in"));
        git(g, "reset", "-q", "--hard", "HEAD~1");

        write(g, "relocated", "");
        write(g, "target/test-classes/demo/AbstractCalcTest.class", "");
        Files.write(g.resolve("target/test-classes/demo/AbstractCalcTest.class"), classBytes("demo/AbstractCalcTest", "java/lang/Object", ABSTRACT_CLASS));
        Files.write(g.resolve("target/test-classes/demo/ACalcTest.class"), classBytes("demo/ACalcTest", "demo/AbstractCalcTest", PLAIN_CLASS));
        commit(g, "the build writes its classes to out/, and class files under target/test-classes are in the repository");
        write(g, "src/main/code.txt", "fixed\n");
        write(g, "src/test/java/demo/AbstractCalcTest.java", "package demo;\n\nabstract class AbstractCalcTest {}\n// v: halves\n");
        String moved = report(Map.of("runs", "1"));
        String movedOff = offReport();
        String elsewhere = "reports no tests: the test files that extend it, if its class is abstract, were not looked for: there are no compiled tests under "
                + "target/test-classes of its module, or they are behind a link\n";
        check("abstract, Maven: where the build writes its classes elsewhere, the class files the repository holds under target/test-classes are never read: the check "
                + "is main's, but for the abstract file's line, which says why", moved.equals(movedOff.replace("reports no tests\n", elsewhere))
                && moved.contains(abs + "        the file ran after the change and " + elsewhere) && !moved.contains("ACalcTest"));
        for (Path dir : new Path[] {g, fix}) Runners_deleteTree(dir);
    }

    // An abstract test file of the stand-in runner has a line "abstract"; a file runs another's tests with "extends: path". A file runs its own tests
    // over those of a file above it of the same name.
    private static final Map<String, String> FAMILIES = Map.ofEntries(Map.entry("prod.txt", "v1\n"),
            Map.entry("abs/base.t", "abstract\nzero: pass\n"), Map.entry("abs/one.t", "extends: abs/base.t\nimport one;\nown: pass\n"), Map.entry("abs/two.t", "extends: abs/base.t\n"),
            Map.entry("co/base.t", "abstract\nchooses\nzero: pass\n"), Map.entry("co/one.t", "extends: co/base.t\n"),
            Map.entry("of/base.t", "abstract\nzero: pass\n"), Map.entry("of/one.t", "extends: of/base.t\nmode: fail\n"), Map.entry("of/two.t", "extends: of/base.t\nlate: fails-with fixed\n"),
            Map.entry("ow/base.t", "abstract\nzero: pass\nworn: fail\n"), Map.entry("ow/one.t", "extends: ow/base.t\n"),
            Map.entry("cn/base.t", "abstract\nzero: pass\n"), Map.entry("cn/broken.t", "extends: cn/base.t\n"), Map.entry("cn/mid.t", "abstract\nextends: cn/base.t\n"),
            Map.entry("cn/sound.t", "extends: cn/mid.t\nimport fixed;\n"),
            Map.entry("pt/base.t", "abstract\nzero: pass\n"), Map.entry("pt/x.t", "extends: pt/base.t\nimport fixed;\nimport one;\n"), Map.entry("pt/y.t", "extends: pt/base.t\n"),
            Map.entry("sh/base.t", "abstract\nzero: pass\n"), Map.entry("sh/a.t", "extends: sh/base.t\n"), Map.entry("sh/b.t", "extends: sh/base.t\nshadow check: needs fixed\n"),
            Map.entry("sh/c.t", "extends: sh/base.t\nshadow check: pass\n"),
            Map.entry("sm/top.t", "abstract\nzero: pass\n"), Map.entry("sm/a.t", "extends: sm/top.t\n"), Map.entry("sm/mid.t", "abstract\nextends: sm/top.t\nshadow check: needs fixed\n"),
            Map.entry("sm/d.t", "extends: sm/mid.t\n"),
            Map.entry("ac/a.t", "abstract\nzero: pass\n"), Map.entry("ac/a1.t", "extends: ac/a.t\n"), Map.entry("ac/a2.t", "extends: ac/a.t\n"),
            Map.entry("ac/a3.t", "extends: ac/a.t\n"), Map.entry("ac/b.t", "abstract\nzero: pass\n"), Map.entry("ac/b1.t", "extends: ac/b.t\n"),
            Map.entry("ac/b2.t", "extends: ac/b.t\n"), Map.entry("ac/b3.t", "extends: ac/b.t\n"), Map.entry("ac/c.t", "zero: pass\n"),
            Map.entry("dn/base.t", "abstract\nzero: pass\n"), Map.entry("dn/one.t", "extends: dn/base.t\nhide halves\ndn/one.t::halves: needs fixed\n"),
            Map.entry("dn/two.t", "extends: dn/base.t\n"),
            Map.entry("ns/base.t", "abstract\nzero: pass\n"), Map.entry("ns/x.t", "extends: ns/base.t\n"), Map.entry("ns/y.t", "extends: ns/base.t\n"),
            Map.entry("mh/base.t", "zero: pass\nkeep: pass\n"), Map.entry("mh/x.t", "extends: mh/base.t\n"),
            Map.entry("ch/top.t", "abstract\nzero: pass\n"), Map.entry("ch/mid.t", "abstract\nextends: ch/top.t\n"), Map.entry("ch/leaf.t", "extends: ch/mid.t\nown: pass\n"),
            Map.entry("ch/side.t", "extends: ch/top.t\n"),
            Map.entry("rm/base.t", "abstract\nzero: pass\nhalves: pass\nrow %i: pass\n"), Map.entry("rm/one.t", "extends: rm/base.t\n"),
            Map.entry("rm/two.t", "extends: rm/base.t\nmid: needs fixed\n"), Map.entry("rm/plain.t", "zero: pass\nhalves: pass\nrow %i: pass\n"),
            Map.entry("tk/base.t", "abstract\nzero: pass\nkeep: fails-with fixed\n"), Map.entry("tk/one.t", "extends: tk/base.t\n"), Map.entry("tk/two.t", "extends: tk/base.t\n"),
            Map.entry("mk/calc.t", "zero: pass\nold: fails-with fixed\n"),
            Map.entry("sb/base.t", "abstract\nzero: pass\nkeep: pass\n"), Map.entry("sb/one.t", "extends: sb/base.t\n"),
            Map.entry("wv/base.t", "abstract\nzero: pass\n"), Map.entry("wv/mid.t", "abstract\nextends: wv/base.t\n"), Map.entry("wv/deep.t", "extends: wv/mid.t\n"),
            Map.entry("wv/flat.t", "extends: wv/base.t\n"),
            Map.entry("ex/base.t", "abstract\nzero: pass\n"), Map.entry("ex/one.t", "extends: ex/base.t\nhalves: needs fixed\n"), Map.entry("ex/two.t", "extends: ex/base.t\n"),
            Map.entry("lone/base.t", "abstract\nzero: pass\n"), Map.entry("many/base.t", "abstract\nzero: pass\n"), Map.entry("many/a.t", "extends: many/base.t\n"),
            Map.entry("many/b.t", "extends: many/base.t\n"), Map.entry("many/c.t", "extends: many/base.t\n"), Map.entry("many/d.t", "extends: many/base.t\n"),
            Map.entry("nb/base.t", "abstract\nzero: pass\nnb/base.t$Inner::inner: pass\n"), Map.entry("nb/one.t", "extends: nb/base.t\n"), Map.entry("nb/two.t", "extends: nb/base.t\n"),
            Map.entry("ur/base.t", "abstract\nzero: pass\n"), Map.entry("ur/one.t", "extends: ur/base.t\nunread\n"),
            Map.entry("so/base.t", "abstract\nzero: pass\n"), Map.entry("so/x.t", "extends: so/base.t\nuses: compile-needs feature\n"), Map.entry("so/y.t", "extends: so/base.t\n"),
            Map.entry("mv/base.test.t", "abstract\nzero: pass\n"), Map.entry("mv/one.t", "extends: mv2/base.test.t\n"),
            Map.entry("fb/base.t", "abstract\nzero: pass\n"), Map.entry("fb/one.t", "extends: fb/base.t\n"), Map.entry("fb/plain.t", "zero: pass\n"),
            Map.entry("gone/OldTest.java", "class OldTest {}\n"),
            Map.entry("sn/base.t", "abstract\nzero: pass\n"), Map.entry("sn/a/one.t", "extends: sn/base.t\nimport fixed;\n"), Map.entry("sn/b/one.t", "extends: sn/base.t\n"),
            Map.entry("du/x/base.t", "abstract\nzero: pass\n"), Map.entry("du/y/base.t", "abstract\nzero: pass\n"), Map.entry("du/x/one.t", "extends: du/x/base.t\n"),
            Map.entry("du/y/two.t", "extends: du/y/base.t\n"), Map.entry("du/z/base.t", "abstract\nzero: pass\n"),
            Map.entry("to/base.t", "abstract\nzero: pass\n"), Map.entry("ub/base.t", "abstract\nunbuilt\nzero: pass\n"), Map.entry("ub/one.t", "extends: ub/base.t\n"),
            Map.entry("lk/base.t", "abstract\nzero: pass\n"), Map.entry("lk/one.t", "extends: lk/base.t\nlocks\n"), Map.entry("uj/base.t", "abstract\nzero: pass\n"),
            Map.entry("uj/a.t", "extends: uj/base.t\n"), Map.entry("uj/u.t", "extends: uj/base.t\nunjudged\n"), Map.entry("mk.t/inner.txt", "a folder named as a test file\n"), Map.entry("lm/base.test.t", "abstract\nzero: pass\n"), Map.entry("to/one.t", "extends: to/base.t\nslow: timeout\n"),
            Map.entry("empty.t", "# no test\n"));

    private static int compared, replaced, widened;
    private static java.util.List<String> lastOn = java.util.List.of();
    private static final java.util.List<String> differed = new java.util.ArrayList<>();

    private static String heirsReport(Path h, String runs, String... edits) throws IOException {
        java.util.Set<String> touched = new java.util.TreeSet<>();
        for (int i = 0; i + 1 < edits.length; i += 2) {
            touched.add(edits[i]);
            if (edits[i + 1] == null) Files.delete(h.resolve(edits[i]));
            else write(h, edits[i], edits[i + 1]);
        }
        try {
            String said = report(Map.of("selftest-runner", "true", "runs", runs));
            int was = code;
            onAndOff(touched, Integer.parseInt(runs));
            code = was;
            return said;
        } finally {
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
    }

    // The property pass B must keep: the verdicts of the files of the change are the same with it on and off, but for the one line it may put in place of
    // "reports no tests" (a line that names the files that run the abstract file's tests, or the same line with why none does).
    private static void onAndOff(java.util.Set<String> touched, int runs) {
        java.util.List<String> off, on;
        boolean was = Check.heirs(false);
        try {
            off = Check.verdicts(null, runs);
        } finally {
            Check.heirs(was);
        }
        on = Check.verdicts(null, runs);
        lastOn = on;
        java.util.function.Predicate<String> ours = line -> touched.contains(line.substring(0, line.indexOf(" | ")));
        String none = " | UNKNOWN |  | 1 | the file ran after the change and reports no tests";
        java.util.List<String> a = off.stream().filter(ours).toList(), b = new java.util.ArrayList<>();
        for (String line : on.stream().filter(ours).toList()) {
            String f = line.substring(0, line.indexOf(" | "));
            if (line.startsWith(f + " | ABSTRACT |  | 1 | its tests run in ")) {
                replaced++;
                b.add(f + none);
            } else if (line.startsWith(f + none + ": ")) {
                replaced++;
                b.add(f + none);
            } else b.add(line);
        }
        compared++;
        if (on.stream().anyMatch(line -> !line.startsWith("via ") && !ours.test(line))) widened++;
        if (!a.equals(b)) differed.add(String.join(", ", touched) + ":\n  off: " + a + "\n  on:  " + b);
    }

    // What the report says of a file, in every section: the lines under each of its headings.
    private static String of(String report, String file) {
        StringBuilder out = new StringBuilder();
        boolean in = false;
        for (String line : report.split("\n")) {
            if (line.startsWith("      " + file + "  [")) {
                in = true;
                continue;
            }
            if (in && line.startsWith("        ")) out.append(line.strip()).append('\n');
            else in = false;
        }
        return out.toString();
    }

    private static long times(String text, String part) {
        long n = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1)) n++;
        return n;
    }

    // A clock of the check that goes on by a second each time it is read.
    private static java.util.function.LongSupplier ticking() {
        java.util.concurrent.atomic.AtomicLong at = new java.util.concurrent.atomic.AtomicLong();
        return () -> at.getAndIncrement() * 1_000_000_000L;
    }

    private static java.util.List<String> verdictsWith(Path h, long deadline, java.util.function.LongSupplier clock, String... edits) throws IOException {
        for (int i = 0; i + 1 < edits.length; i += 2) {
            if (edits[i + 1] == null) Files.delete(h.resolve(edits[i]));
            else write(h, edits[i], edits[i + 1]);
        }
        Check.clock(clock);
        try {
            return Check.verdicts(null, 1, deadline);
        } finally {
            Check.clock(System::nanoTime);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
    }

    private static void abstractMore(Path h, String fixed, String via) throws IOException {
        String own = heirsReport(h, "1", "prod.txt", fixed, "of/base.t", "abstract\nzero: pass\nhalves: needs fixed\nbroken: fail\n");
        check("abstract: a test a file that extends the abstract file declares itself, which fails after the change and failed as the files were before it, is not "
                + "judged: Not checked says why; one of the changed abstract file that fails both ways, and one of the file's own that passed before, still fail the check",
                code == 1 && own.contains("  - of/one.t: mode fails after the change, and it failed as the files were before it too: the change touches neither the test nor its "
                + "file, so it is not judged\n") && !own.contains("        mode: fails")
                && own.contains("      of/one.t  [self test]  (runs the tests of base.t)\n        broken: fails: expected something else\n")
                && own.contains("      of/two.t  [self test]  (runs the tests of base.t)\n        broken: fails: expected something else\n        late: fails: expected something else\n"));
        String worn = heirsReport(h, "1", "ow/base.t", "abstract\nzero: pass\nworn: fail\nhalves: pass\n");
        check("abstract: a test the changed abstract file declares, which fails in a file that extends it both before and after the change, is judged: the change "
                + "touches its file, so it fails the check", code == 1 && worn.contains("      ow/one.t  [self test]  (runs the tests of base.t)\n        worn: fails")
                && !worn.contains("worn fails after the change, and it failed"));
        String beside = heirsReport(h, "1", "prod.txt", fixed, "fb/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "fb/plain.t", "zero: pass\nidle: pass\n");
        check("abstract: where the files of the change fail the check already (an idle new test), the files that extend an abstract file are not run: the check ends as "
                + "main's, and Not checked says so", code == 1 && beside.contains("so it does not test the change\n      fb/plain.t  [self test]\n") && !beside.contains("fb/one.t")
                && beside.contains("      fb/base.t  [self test]\n        the file ran after the change and reports no tests\n")
                && beside.contains("  - the test files that extend the abstract class of fb/base.t: not run, as the check already fails on the files of the change\n"));
        write(h, "prod.txt", fixed);
        write(h, "fb/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        write(h, "fb/plain.t", "zero: pass\nidle: pass\n");
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        PrintStream savedErr = System.err;
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        int hook;
        try {
            hook = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
        } finally {
            System.setErr(savedErr);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
        String said = err.toString(StandardCharsets.UTF_8);
        check("abstract: and so as a Stop hook: it blocks as main does, for the idle test, and says in a line that the files that extend the abstract file were not judged",
                hook == 2 && said.contains("fb/plain.t") && !said.contains("fb/one.t") && said.contains("Not judged: the test files that extend the abstract class of fb/base.t: not run, as the check already fails on the files of the change\n"));
        String problem = heirsReport(h, "1", "prod.txt", fixed, "fb/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "gone/OldTest.java", null);
        check("abstract: and so where the check fails already for a problem of the integrity scan (a test file deleted)", code == 1
                && problem.contains("PROBLEM  test file deleted: gone/OldTest.java") && !problem.contains("fb/one.t") && problem.contains("  - the test files that extend the abstract class of fb/base.t: not run, as the check already fails on the files of the change\n"));

        String moved = heirsReport(h, "1", "mv/base.test.t", null, "mv2/base.test.t", "abstract\nzero: pass\n");
        check("abstract: an abstract file moved, whose file of pass A has two lines (moved, and reports no tests): both stay, though files that extend it are judged",
                of(moved, "mv2/base.test.t").contains("moved from mv/base.test.t") && of(moved, "mv2/base.test.t").contains("the file ran after the change and reports no tests\n")
                && !moved.contains("its tests run in") && moved.contains("      mv/one.t  [self test]  (runs the tests of base.test.t)\n"));

        String same = heirsReport(h, "1", "prod.txt", fixed, "sn/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: the note names the other class so that no other class of pass B has that name: two files of one name in two folders are named by their paths",
                code == 0 && same.contains("      sn/a/one.t" + via + "        halves: passes before and after here; fails before the change and passes after it in sn/b/one.t\n"));
        String two = heirsReport(h, "1", "prod.txt", fixed, "du/x/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "du/y/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: and the abstract files on the line of a file of pass B, where two of them have one name",
                code == 0 && two.contains("      du/x/one.t  [self test]  (runs the tests of du/x/base.t)\n") && two.contains("      du/y/two.t  [self test]  (runs the tests of du/y/base.t)\n"));

        write(h, "prod.txt", fixed);
        write(h, "cn/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        commit(h, "a test added to an abstract file, with the fix");
        String history;
        try {
            history = report(Map.of("since", "1d", "selftest-runner", "true", "runs", "1"));
        } finally {
            git(h, "reset", "-q", "--hard", "HEAD~1");
        }
        check("abstract: the commit itself lists the inherited test once, apart from its own tests",
                history.contains("a test added to an abstract file, with the fix\n    tests: 1 fail before and pass after in files that extend an abstract test file of the commit"));
        check("abstract: --since counts a test of a file that extends an abstract file of a commit apart, not as a new or edited test of the commit",
                history.contains("\n  0 new or edited tests fail before their commit and pass after it\n")
                && history.contains("\n  1 test of a file that extends an abstract test file of its commit fails before it and passes after it\n"));
        String one = heirsReport(h, "1", "prod.txt", fixed, "du/x/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "du/z/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: but by its name where the other abstract file of that name is not named on any such line (no file extends it)",
                one.contains("      du/x/one.t  [self test]  (runs the tests of base.t)\n"));
        java.util.List<String> late = verdictsWith(h, 0, () -> 100_000_000_000L, "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: where no time is left when pass B would start, the files that extend the abstract file are not run, and its line says why",
                late.contains("abs/base.t | UNKNOWN |  | 1 | the file ran after the change and reports no tests: the files that extend it were not run: the time the self "
                        + "test gives ran out first") && late.stream().noneMatch(l -> l.startsWith("abs/one.t") || l.startsWith("abs/two.t") || l.startsWith("via "))
                && late.contains("not judged | the test files that extend the abstract class of abs/base.t: not run, as the time the self test gives ran out first"));
        java.util.List<String> forgot = verdictsWith(h, 0, () -> 100_000_000_000L, "prod.txt", fixed, "fg/base.t", "abstract\nforgets\nzero: timeout-unless never\n");
        check("abstract: where no time is left, a file that may be abstract, whose class the look can no longer tell and whose own line is not that it reports no tests, "
                + "gets a line under Not checked", forgot.contains("not judged | fg/base.t: the test files that extend it, if its class is abstract, were not looked for, as "
                        + "the time the self test gives ran out first"));
        java.util.function.LongSupplier tick = ticking();
        long start = tick.getAsLong();
        java.util.List<String> cut = verdictsWith(h, start + 17_000_000_000L, tick, "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
        java.util.List<String> heirLines = cut.stream().filter(l -> l.startsWith("abs/one.t") || l.startsWith("abs/two.t")).toList();
        check("abstract: where the time runs out while pass B runs, every file of pass B could not be judged and says why, and no verdict comes from a part of its runs",
                heirLines.size() == 2 && heirLines.stream().allMatch(l -> l.endsWith(" | UNKNOWN |  | 1 | the file was not judged: the time the self test gives ran out before every run "
                        + "of it was made")) && cut.contains("abs/base.t | UNKNOWN |  | 1 | the file ran after the change and reports no tests: the files that extend it were not "
                        + "judged: the time the self test gives ran out before every run of them was made") && cut.stream().noneMatch(l -> l.contains("| ABSTRACT |")));
        java.util.List<String> intime = verdictsWith(h, 1_000_000_000_000L, ticking(), "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
        check("abstract: with time enough, the same change is judged in full", intime.stream().anyMatch(l -> l.startsWith("abs/one.t | PASSES_ON_BOTH |")));

        write(h, "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
        int stopped;
        Check.stopHookSeconds(1_000_000);
        Check.clock(new java.util.function.LongSupplier() {
            private int calls;

            @Override
            public long getAsLong() {
                return calls++ == 0 ? 0 : Long.MAX_VALUE / 2;
            }
        });
        PrintStream saved = System.err;
        System.setErr(new PrintStream(new java.io.ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            stopped = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
        } finally {
            System.setErr(saved);
            Check.clock(System::nanoTime);
            Check.stopHookSeconds(600);
        }
        int inTime;
        System.setErr(new PrintStream(new java.io.ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        Check.stopHookSeconds(1_000_000); // this process may have run for minutes: the self test is not stopped by a hook
        try {
            inTime = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
        } finally {
            Check.stopHookSeconds(600);
            System.setErr(saved);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
        check("abstract: as a Stop hook whose time runs out before pass B, the hook ends with main's answer (here it lets the agent go), not with a block from part of the runs; "
                + "in time it blocks for the idle test of the files that extend it", stopped == 0 && inTime == 2);
    }

    // The verdicts, and the exit of the report and of the Stop hook, with pass B's step "step" throwing (as the reader of a class file once did on a
    // name too deep for a regular expression): they must be those of pass B off, with one line that pass B gave none. "late": with no time left.
    private static String thrownAt(Path h, String step, boolean late, String... edits) throws IOException {
        for (int i = 0; i + 1 < edits.length; i += 2) write(h, edits[i], edits[i + 1]);
        long deadline = late ? 0 : Long.MAX_VALUE;
        java.util.List<String> off, on;
        String offExit, onExit;
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        if (late) Check.age(() -> 1_000_000_000_000L);
        Check.clock(() -> 100_000_000_000L);
        try {
            boolean was = Check.heirs(false);
            try {
                off = Check.verdicts(null, 1, deadline);
                offExit = exits(late, new java.io.ByteArrayOutputStream());
            } finally {
                Check.heirs(was);
            }
            Check.throwAt(step);
            try {
                on = Check.verdicts(null, 1, deadline);
                onExit = exits(late, said);
            } finally {
                Check.throwAt(null);
            }
        } finally {
            Check.clock(System::nanoTime);
            Check.age(() -> 0);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
        String line = "the test files that extend an abstract test file of the change: not judged, as looking for them failed ("
                + (step.startsWith("runtime:") ? "IllegalStateException" : "StackOverflowError") + ")";
        java.util.List<String> expected = new java.util.ArrayList<>(off);
        expected.add("not judged | " + line);
        if (!on.equals(expected) || !onExit.equals(offExit)) return "differs: " + on + " / " + expected + " / " + onExit + " / " + offExit;
        String hook = said.toString(StandardCharsets.UTF_8);
        return onExit + (onExit.endsWith("2") && !hook.contains("Not judged: " + line + "\n") ? " without the line" : "");
    }

    // The exit of the report (but where no time is left, which the report never meets) and of the Stop hook, whose message goes to "err".
    private static String exits(boolean late, java.io.ByteArrayOutputStream err) {
        String out = "";
        if (!late) {
            report(Map.of("selftest-runner", "true", "runs", "1"));
            out = code + " ";
        }
        PrintStream saved = System.err;
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        Check.stopHookSeconds(1_000_000);
        try {
            return out + Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
        } finally {
            Check.stopHookSeconds(600);
            System.setErr(saved);
        }
    }

    // The Stop hook on a change whose files that extend an abstract file hold an idle test (so pass B, if it runs, blocks), with the process this old.
    private static int hookAged(Path h, String fixed, long ageSeconds) throws IOException {
        write(h, "prod.txt", fixed);
        write(h, "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
        Check.age(() -> ageSeconds * 1_000_000_000L);
        PrintStream saved = System.err;
        System.setErr(new PrintStream(new java.io.ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            return Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
        } finally {
            System.setErr(saved);
            Check.age(() -> 0);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
    }

    // With a clock that goes on, at each start of a process under the budget, by all the seconds it is given (as if it ran to its end): whether every
    // start of pass B was under the budget, got no more than the time left and not less than 10 s, and the last ended by the deadline; and whether the
    // files of pass B are either all judged or all not judged.
    private static String timeHeld(Path h, long seconds, String runs, String... edits) throws IOException {
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong();
        long deadline = seconds * 1_000_000_000L + 500_000_000L;
        java.util.List<String> bad = new java.util.ArrayList<>();
        int[] starts = {0};
        Proc.watchStarts(holding(now, deadline, bad, starts));
        java.util.List<String> v;
        for (int i = 0; i + 1 < edits.length; i += 2) write(h, edits[i], edits[i + 1]);
        Check.clock(now::get);
        try {
            v = Check.verdicts(null, Integer.parseInt(runs), deadline);
        } finally {
            Check.clock(System::nanoTime);
            Proc.watchStarts(null);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
        java.util.List<String> heirs = v.stream().filter(l -> l.startsWith("via ")).map(l -> l.substring(4, l.indexOf(" | "))).toList();
        long unjudged = v.stream().filter(l -> heirs.contains(l.substring(0, l.indexOf(" | "))) && l.contains("the file was not judged: ")).count();
        long judged = v.stream().filter(l -> heirs.contains(l.substring(0, l.indexOf(" | "))) && !l.contains("the file was not judged: ")).count();
        if (unjudged > 0 && judged > 0) bad.add("a verdict from a part of the runs");
        return (bad.isEmpty() ? "held " : String.join(", ", new java.util.TreeSet<>(bad)) + " ") + starts[0] + " starts, " + (judged > 0 ? "judged" : unjudged > 0 ? "cut" : "not run");
    }

    // A watcher of the starts of processes, for a clock that goes on by all the seconds each start under the budget is given: what breaks the rules
    // of the one place goes to bad (a start outside the budget while one is in force, more than the time left, less than 10 s, past the deadline).
    private static Proc.Watcher holding(java.util.concurrent.atomic.AtomicLong now, long deadline, java.util.List<String> bad, int[] starts) {
        boolean[] open = {false};
        return new Proc.Watcher() {
            @Override
            public void started(Proc.Budget budget, long left, int asked, int given) {
                if (open[0] && budget == null) bad.add("a start outside the budget");
                if (budget == null) return;
                if (given > 0) starts[0]++;
                double real = (deadline - now.get()) / 1e9;
                if (given > real || given > left || given > asked || given > 0 && real < 10) bad.add(given + " given of " + left + " left");
                now.addAndGet(given * 1_000_000_000L);
                if (now.get() > deadline) bad.add("past the deadline");
            }

            @Override
            public void window(boolean o) {
                open[0] = o;
            }
        };
    }

    // Each way pass B adds no verdict of a file that extends an abstract file of the change: some line says why (the abstract file's line, a line of
    // Not checked, or, where every such file is in the change, their own lines).
    private static String said(Path h, String file, long deadline, java.util.function.LongSupplier clock, String... edits) throws IOException {
        java.util.List<String> v = verdictsWith(h, deadline, clock, edits);
        if (v.stream().anyMatch(l -> l.startsWith("via "))) return "judged";
        String line = v.stream().filter(l -> l.startsWith(file + " | ") && l.contains(" | the file ran after the change and reports no tests: ")).findFirst().orElse(null);
        if (line != null) return "line: " + line.substring(line.indexOf("reports no tests: ") + 18);
        String not = v.stream().filter(l -> l.startsWith("not judged | ") && l.contains(file)).findFirst().orElse(null);
        return not != null ? "not checked: " + not.substring(13) : "silent: " + v;
    }

    // The report with pass B off for a change, and the exit it gave in code.
    private static String offReportOf(String... edits) throws IOException {
        for (int i = 0; i + 1 < edits.length; i += 2) write(sdlc.core.Ctx.root, edits[i], edits[i + 1]);
        try {
            return offReport();
        } finally {
            git(sdlc.core.Ctx.root, "reset", "-q", "--hard");
            git(sdlc.core.Ctx.root, "clean", "-qfd");
        }
    }

    private static void abstractGuard(Path h, String fixed) throws IOException {
        String[] runs = {"prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n"};
        String[] idle = {"prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nidle: pass\n"};
        String[] fails = {"prod.txt", fixed, "fb/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "fb/plain.t", "zero: pass\nidle: pass\n"};
        java.util.Map<String, String> got = new java.util.LinkedHashMap<>();
        got.put("skip", thrownAt(h, "skip", false, fails));
        // each step with one change, and one step with a second one (an idle test): every step with both was four more of these
        // six-run comparisons, 18 s of the self tests, for no line of the check that the others do not run
        for (String step : new String[] {"pre-filter", "discovery", "beside", "merge"}) got.put(step, thrownAt(h, step, false, runs));
        got.put("discovery idle", thrownAt(h, "discovery", false, idle));
        got.put("late", thrownAt(h, "late", true, runs));
        got.put("runtime beside", thrownAt(h, "runtime:beside", false, runs));
        check("abstract: where a step of pass B throws (the pre-filter, the naming of the skip path, discovery, the runs, the merge of lines, the late path), the "
                + "verdicts and the exit of the report and of the Stop hook are those of pass B off, with one line that pass B gave none: " + got,
                got.get("skip").equals("1 2") && got.get("late").equals("0") && got.entrySet().stream().filter(e -> !e.getKey().equals("skip") && !e.getKey().equals("late"))
                        .allMatch(e -> e.getValue().equals("0 0")) && got.size() == 8);

        java.util.List<String> oldUnknown = verdictsWith(h, Long.MAX_VALUE, System::nanoTime, "prod.txt", fixed, "ub/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: where whether the file's class was abstract before the change cannot be told (its build as it was fails), the files that extend it are not "
                + "judged, and the line says why", oldUnknown.contains("ub/base.t | UNKNOWN |  | 1 | the file ran after the change and reports no tests: as the file was "
                + "before the change, the test files that extend it, if it is abstract, were not looked for: the build of the stand-in runner failed")
                && oldUnknown.stream().noneMatch(l -> l.startsWith("via ")));
        java.util.concurrent.atomic.AtomicLong slowNow = new java.util.concurrent.atomic.AtomicLong();
        java.util.List<String> slowBad = new java.util.ArrayList<>();
        Proc.watchStarts(holding(slowNow, 1_805_500_000_000L, slowBad, new int[1]));
        java.util.List<String> oldCut;
        try {
            oldCut = verdictsWith(h, 1_805_500_000_000L, slowNow::get, "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        } finally {
            Proc.watchStarts(null);
        }
        check("abstract: where the time runs out at the look as the file was (after the look after the change), no file of pass B is run, and the line says the time ran "
                + "out " + oldCut, slowBad.isEmpty() && oldCut.contains("abs/base.t | UNKNOWN |  | 1 | the file ran after the change and reports no tests: the files that extend it "
                + "were not run: the time the self test gives ran out first") && oldCut.stream().noneMatch(l -> l.startsWith("via ")));

        Check.copiesStillThere(true);
        String locked = heirsReport(h, "1", "lk/base.t", "abstract\nzero: pass\n# a note\n");
        int lockedCode = code;
        java.util.List<Path> stillThere = Check.copiesStillThere(false);
        String lockedOff = offReportOf("lk/base.t", "abstract\nzero: pass\n# a note\n");
        check("abstract: a run of pass B that leaves a folder no one may enter in a copy (as a test of rights may) changes nothing: the report is whole, the exit is "
                + "main's, and every copy is removed", locked.contains("Not checked") && locked.contains("lk/one.t") && lockedCode == code && locked.contains("Integrity")
                && stillThere.isEmpty() && !lockedOff.isEmpty());

        String partial = heirsReport(h, "1", "uj/base.t", "abstract\nzero: pass\nidle: pass\n");
        int partialCode = code;
        String whole = heirsReport(h, "1", "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
        check("abstract: where a class that extends the abstract file was not judged, no test of the file is said to pass before and after, so not to test the change, "
                + "from the classes that were: Not checked says why in its place and names the class; where every class is judged, it is said",
                !partial.contains("not test the change\n") && partialCode == 0 && partial.contains("  - uj/a.t: ") && partial.contains(" before and after here, but is not "
                        + "judged as not testing the change: a class that extends uj/base.t was not judged (uj/u.t), and the test may fail before there\n")
                && partial.contains("  - uj/u.t: not judged, as the stand-in runner judges no file with a line unjudged\n") && whole.contains("pass before and after, so they do not test the change\n"));

        check("abstract: the time each copy took to make is measured, as the time held back for their removal needs it", Check.madeNanos(null) > 0);
        check("abstract: the folder of the objects written for the working tree is removed when the process ends", Check.objectsRemovedAtExit());

        java.util.function.Predicate<Path> inCopies = p -> !(p.toString().contains("sdlc-check-") && sdlc.util.Fs.name(p).equals("prod.txt"));
        write(h, "prod.txt", fixed);
        write(h, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        String plain;
        int plainLeft;
        Check.removeLeft();
        sdlc.util.Fs.deleting(inCopies);
        try {
            plain = together(Map.of("selftest-runner", "true", "runs", "1"));
        } finally {
            sdlc.util.Fs.deleting(null);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
            plainLeft = Check.removeLeft();
        }
        String leftSaid = "[sdlc] could not remove all of ";
        check("abstract: what the check could not remove of its copies is said in one line on standard error, after the report (" + plainLeft + " copies)",
                plainLeft >= 2 && plain.indexOf(leftSaid) == plain.lastIndexOf(leftSaid) && plain.indexOf(leftSaid) > plain.indexOf("\nNot checked\n")
                && plain.endsWith("\n") && plain.substring(plain.indexOf(leftSaid)).strip().lines().count() == 1
                && plain.contains(plainLeft + " copies the check made of the repository; what is left is in the temporary folder: "));
        java.util.List<String> named = java.util.Arrays.asList(plain.substring(plain.indexOf("what is left is in the temporary folder: ") + "what is left is in the temporary folder: ".length())
                .strip().lines().findFirst().orElse("").split(", "));
        check("abstract: and names them in order, so that two runs that leave the same copies say the same", named.size() == plainLeft
                && named.equals(named.stream().sorted().toList()));
        write(h, "lt/new.t", "idle: pass\n");
        String hook;
        int hookCode, hookLeft;
        Check.age(() -> 590_000_000_000L);
        try {
            hook = together(Map.of("selftest-runner", "true", "stop-hook", "true"));
            hookCode = code;
        } finally {
            Check.age(() -> 0);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
            hookLeft = Check.removeLeft();
        }
        check("abstract: as a Stop hook, the removal of the copies stops 30 s before the hook's timeout, also where the time held back was too small: the message and the "
                + "exit come as without it, and the one line about what is left comes after the message (" + hookLeft + " copies)", hookCode == 2 && hookLeft >= 1
                && hook.indexOf("sdlc check found") >= 0 && hook.indexOf(leftSaid) > hook.indexOf("sdlc check found") && hook.indexOf(leftSaid) == hook.lastIndexOf(leftSaid));
        write(h, "lt/new.t", "idle: pass\n");
        String inTime;
        int inTimeLeft;
        Check.age(() -> 545_000_000_000L);
        try {
            inTime = together(Map.of("selftest-runner", "true", "stop-hook", "true"));
        } finally {
            Check.age(() -> 0);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
            inTimeLeft = Check.removeLeft();
        }
        check("abstract: as a Stop hook, past the time its runs have but within the 30 s after it, the removal of the copies goes on, and nothing is left ("
                + inTimeLeft + " copies)", inTimeLeft == 0 && !inTime.contains(leftSaid));
        write(h, "prod.txt", fixed);
        write(h, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        commit(h, "a test added to an abstract file, with the fix");
        String since;
        int sinceLeft;
        sdlc.util.Fs.deleting(inCopies);
        try {
            since = together(Map.of("since", "1d", "selftest-runner", "true", "runs", "1"));
        } finally {
            sdlc.util.Fs.deleting(null);
            git(h, "reset", "-q", "--hard", "HEAD~1");
            sinceLeft = Check.removeLeft();
        }
        check("abstract: and with --since, after the summary (" + sinceLeft + " copies)", sinceLeft >= 2 && since.indexOf(leftSaid) > since.indexOf("\nSummary of ")
                && since.indexOf(leftSaid) == since.lastIndexOf(leftSaid));
        Files.delete(h.resolve("mk.t/inner.txt"));
        Files.delete(h.resolve("mk.t"));
        write(h, "mk.t", "zero: pass\n");
        sdlc.util.Fs.deleting(p -> !(p.toString().contains("sdlc-check-before") && p.toString().contains("mk.t")));
        String room = "";
        try {
            Check.verdicts(null, 1, Long.MAX_VALUE);
        } catch (sdlc.core.UsageException e) {
            room = e.getMessage();
        } finally {
            sdlc.util.Fs.deleting(null);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
            Check.removeLeft();
        }
        check("abstract: where a folder in the way of a file of the change cannot be removed from the copy before it, the check stops and says why", room.equals("cannot "
                + "prepare the checkout of the base: cannot remove mk.t"));

        java.util.Map<String, String> held2 = new java.util.LinkedHashMap<>();
        long last = -1;
        boolean grows = true;
        for (long made : new long[] {0, 60, 200, 400}) {
            long hold = Check.holdBack(made * 1_000_000_000L, made / 3 * 1_000_000_000L);
            grows &= hold >= last && hold >= (made + made / 3) * 1_000_000_000L / 4;
            // one more copy, as large as the largest, is held back for too: pass B may make it
            grows &= hold >= Check.holdBack(made * 1_000_000_000L, 0) + Check.holdBack(made / 3 * 1_000_000_000L, 0);
            last = hold;
            for (int limit : new int[] {120, 600}) {
                java.util.concurrent.atomic.AtomicLong hookNow = new java.util.concurrent.atomic.AtomicLong();
                long[] firstLeft = {-1};
                Proc.watchStarts(new Proc.Watcher() {
                    @Override
                    public void started(Proc.Budget budget, long left, int asked, int given) {
                        if (budget != null && firstLeft[0] < 0) firstLeft[0] = left;
                    }

                    @Override
                    public void window(boolean o) {
                    }
                });
                Check.copiesTook(n -> made * 1_000_000_000L);
                Check.clock(hookNow::get);
                Check.age(() -> 0);
                Check.stopHookSeconds(limit);
                write(h, "prod.txt", fixed);
                write(h, "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
                PrintStream keep = System.err;
                System.setErr(new PrintStream(new java.io.ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
                try {
                    Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
                } finally {
                    System.setErr(keep);
                    Check.stopHookSeconds(600);
                    Check.clock(System::nanoTime);
                    Check.copiesTook(n -> n);
                    Proc.watchStarts(null);
                    git(h, "reset", "-q", "--hard");
                    git(h, "clean", "-qfd");
                }
                // the copies of the stand-in: after the change, before it, as it was (three)
                long kept = Check.holdBack(3 * made * 1_000_000_000L, made * 1_000_000_000L) / 1_000_000_000L;
                held2.put(made + " s " + limit, firstLeft[0] + " left");
                grows &= firstLeft[0] + kept + 60 <= limit;
            }
        }
        check("abstract: as a Stop hook, pass B ends earlier by the time held back for the removal of the copies, which grows with the time they took to make: the "
                + "time pass B is given, that time and the margin never pass the hook's limit; where too little is left, pass B does not start " + held2,
                grows && held2.get("0 s 600").equals("540 left") && Long.parseLong(held2.get("200 s 600").split(" ")[0]) < 540
                && Long.parseLong(held2.get("400 s 600").split(" ")[0]) < 10);

        String[] wide = {"prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "pt/base.t", "abstract\nzero: pass\nhalves: needs fixed\n",
            "sh/base.t", "abstract\nzero: pass\nhalves: needs fixed\nidle: pass\n", "ch/top.t", "abstract\nzero: pass\nhalves: needs fixed\n"};
        java.util.Map<String, String> held = new java.util.LinkedHashMap<>();
        for (long d : new long[] {5, 15, 950, 9000, 20_000, 30_000, 45_000, 1_000_000}) held.put(d + " s", timeHeld(h, d, "3", wide));
        check("abstract: under a time to end by, every process pass B starts (each build of each folder, after the change and as it was, each run of each side, the "
                + "fourth run, three runs) goes through the one place: none gets more than the time left at its start, none starts with less than 10 s left, and, where "
                + "each takes all it is given, the last ends by the time; no verdict of pass B comes from a part of its runs: " + held,
                held.values().stream().allMatch(v -> v.startsWith("held ")) && held.values().stream().anyMatch(v -> v.endsWith(" cut"))
                && held.values().stream().anyMatch(v -> v.endsWith(" not run")) && held.get("1000000 s").endsWith(" judged"));
        java.util.Map<String, String> why = new java.util.LinkedHashMap<>();
        long none = Long.MAX_VALUE;
        java.util.function.LongSupplier real = System::nanoTime;
        why.put("no file extends it", said(h, "lone/base.t", none, real, "lone/base.t", "abstract\nzero: pass\nhalves: pass\n"));
        why.put("more than the runner runs", said(h, "many/base.t", none, real, "many/base.t", "abstract\nzero: pass\nhalves: pass\n"));
        why.put("a class file cannot be read", said(h, "ur/base.t", none, real, "ur/base.t", "abstract\nzero: pass\nhalves: pass\n"));
        why.put("the build fails", said(h, "abs/base.t", none, real, "abs/base.t", "abstract\nunbuilt\nzero: pass\nhalves: pass\n"));
        why.put("made abstract", said(h, "mh/base.t", none, real, "mh/base.t", "abstract\nzero: pass\nkeep: pass\n"));
        why.put("moved, without files that extend it", said(h, "lm2/base.test.t", none, real, "lm/base.test.t", null, "lm2/base.test.t", "abstract\nzero: pass\n"));
        why.put("no time to start", said(h, "abs/base.t", 0, () -> 100_000_000_000L, "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n"));
        java.util.function.LongSupplier tick2 = ticking();
        why.put("cut", said(h, "abs/base.t", tick2.getAsLong() + 17_000_000_000L, tick2, "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nidle: pass\n"));
        check("abstract: every way pass B ends without a verdict of a file that extends an abstract file of the change says why, on the abstract file's line or under Not "
                + "checked: " + why, why.values().stream().noneMatch(w -> w.startsWith("silent"))
                && why.get("moved, without files that extend it").equals("not checked: lm2/base.test.t: no file extends it"));
        String allIn = heirsReport(h, "1", "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "abs/one.t", "extends: abs/base.t\n# touched\n",
                "abs/two.t", "extends: abs/base.t\n# touched\n");
        check("abstract: and where every file that extends it is a file of the change, their own lines are there, as on main", allIn.contains("      abs/one.t  [self test]\n")
                && allIn.contains("      abs/two.t  [self test]\n") && !allIn.contains("runs the tests of"));

        write(h, "prod.txt", fixed);
        write(h, "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
        java.io.ByteArrayOutputStream blockErr = new java.io.ByteArrayOutputStream();
        PrintStream keptErr = System.err;
        System.setErr(new PrintStream(blockErr, true, StandardCharsets.UTF_8));
        Check.stopHookSeconds(1_000_000);
        int blocks;
        try {
            blocks = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
        } finally {
            Check.stopHookSeconds(600);
            System.setErr(keptErr);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
        String block = blockErr.toString(StandardCharsets.UTF_8);
        check("abstract: the Stop hook names a file of pass B, which the agent did not touch, with why it is judged: " + block, blocks == 2
                && block.contains("so they do not test it: abs/one.t (runs the tests of base.t) (") && block.contains("so they do not test it: abs/two.t (runs the tests of base.t) ("));

        write(h, "prod.txt", fixed);
        write(h, "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
        Files.delete(h.resolve("gone/OldTest.java"));
        commit(h, "an idle test in an abstract file, and a test file deleted");
        String flawed;
        try {
            flawed = report(Map.of("since", "1d", "selftest-runner", "true", "runs", "1"));
        } finally {
            git(h, "reset", "-q", "--hard", "HEAD~1");
        }
        check("abstract: --since does not run the files that extend an abstract file of a commit with a problem of the integrity scan", flawed.contains("PROBLEM  test file "
                + "deleted: gone/OldTest.java") && !flawed.contains("abs/one.t"));

        java.util.List<String> spare = verdictsWith(h, 109_000_000_000L, () -> 100_000_000_000L, idle);
        check("abstract: and less time than the least a run of pass B is started with (10 s) is no time: nothing of pass B is run",
                spare.contains("abs/base.t | UNKNOWN |  | 1 | the file ran after the change and reports no tests: the files that extend it were not run: the time the self test "
                        + "gives ran out first") && spare.stream().noneMatch(l -> l.startsWith("abs/one.t")));

        java.util.List<String> timedOut = verdictsWith(h, 200_000_000_000L, () -> 100_000_000_000L, "prod.txt", fixed, "to/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        java.util.List<String> unhurried = verdictsWith(h, Long.MAX_VALUE, System::nanoTime, "prod.txt", fixed, "to/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: a run of pass B that times out when the time it was given was cut short by the end of the check (100 s of 900) counts as cut: no file of pass "
                + "B is judged; with its own time limit, it is an ordinary time-out",
                timedOut.contains("to/one.t | UNKNOWN |  | 1 | the file was not judged: the time the self test gives ran out before every run of it was made")
                && timedOut.contains("to/base.t | UNKNOWN |  | 1 | the file ran after the change and reports no tests: the files that extend it were not judged: the time the self "
                        + "test gives ran out before every run of them was made")
                && unhurried.contains("to/base.t | ABSTRACT |  | 1 | its tests run in to/one.t") && unhurried.stream().anyMatch(l -> l.startsWith("to/one.t | UNKNOWN |") && l.contains("timed out")));

        int young = hookAged(h, fixed, 0), aged = hookAged(h, fixed, 545), spent = hookAged(h, fixed, 535);
        check("abstract: the Stop hook ends a minute before its 600 s, counted from the start of its process: started 545 s ago, no run of pass B is made (the hook lets "
                + "the agent go, as main); 535 s ago, the 5 s left are less than a run is started with; just started, pass B runs and blocks for the idle test",
                young == 2 && aged == 0 && spent == 0);

        String took = heirsReport(h, "1", "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "mk/calc.t", "zero: pass\n");
        check("abstract: a test taken out of the way (passed before, fails as it was) fails the check already: the files that extend an abstract file are not run",
                code == 1 && took.contains("took it out of the way") && !took.contains("abs/one.t")
                && took.contains("  - the test files that extend the abstract class of abs/base.t: not run, as the check already fails on the files of the change\n"));

        write(h, "prod.txt", fixed);
        write(h, "fb/base.t", "abstract\nzero: pass\nidle: pass\n");
        Files.delete(h.resolve("gone/OldTest.java"));
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        PrintStream savedErr = System.err;
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        Check.stopHookSeconds(1_000_000);
        int blocked;
        try {
            blocked = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
        } finally {
            Check.stopHookSeconds(600);
            System.setErr(savedErr);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
        String hookSaid = err.toString(StandardCharsets.UTF_8);
        check("abstract: as a Stop hook, a problem of the integrity scan (a test file deleted) fails the check already: the files that extend an abstract file are not run",
                blocked == 2 && hookSaid.contains("gone/OldTest.java") && !hookSaid.contains("fb/one.t")
                && hookSaid.contains("Not judged: the test files that extend the abstract class of fb/base.t: not run, as the check already fails on the files of the change\n"));

        write(h, "prod.txt", fixed);
        write(h, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        commit(h, "a test added to an abstract file, with the fix");
        String history;
        try {
            history = report(Map.of("since", "1d", "selftest-runner", "true", "runs", "1"));
        } finally {
            git(h, "reset", "-q", "--hard", "HEAD~1");
        }
        check("abstract: --since gives the tests of the files that extend an abstract file of a commit a part of their own on the commit's line, never counted with its "
                + "own new or edited tests", history.contains("    tests: 2 fail before and pass after in files that extend an abstract test file of the commit\n"));

        write(h, "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
        commit(h, "an idle test added to an abstract file");
        String idleHistory;
        try {
            idleHistory = report(Map.of("since", "1d", "selftest-runner", "true", "runs", "1"));
        } finally {
            git(h, "reset", "-q", "--hard", "HEAD~1");
        }
        check("abstract: --since names a file that extends an abstract file of a commit with why it is judged, as the Stop hook does",
                idleHistory.contains("        does not test the change: abs/one.t (runs the tests of base.t)  the file reports 1 test it did not have")
                && idleHistory.contains("        does not test the change: abs/two.t (runs the tests of base.t)  the file reports 1 test it did not have"));
    }

    private static void abstractFiles(Path h) throws IOException {
        for (Map.Entry<String, String> e : FAMILIES.entrySet()) write(h, e.getKey(), e.getValue());
        git(h, "init", "-q", "-b", "main");
        commit(h, "base");
        Ctx.init(h);
        String fixed = "v1\nfixed\n", via = "  [self test]  (runs the tests of base.t)\n";

        String both = heirsReport(h, "2", "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: a test added to an abstract file with the fix is judged in each file that extends it, as a test of that file, and fails before and passes after "
                + "in each, in every run", code == 0 && both.contains("  2 fail before the change and pass after it, in 2 of 2 runs\n      abs/one.t" + via + "        halves\n"
                        + "      abs/two.t" + via + "        halves\n")
                && both.contains("  3 tests that were already in the files that extend an abstract test file of the change pass before and after (not counted)\n")
                && !both.contains("already in the edited files") && !both.contains("could not be judged")
                && both.contains("  - any test this change did not add or edit (but for the tests of the files that extend an abstract test file of the change, above)\n"));
        check("abstract: the abstract file's one line, that it reports no tests, is put in place by a line that names the files that run it",
                both.contains("  1 test file declares an abstract class, whose tests are judged in the test files that extend it (not counted)\n      abs/base.t  [self test]\n"
                        + "        its tests run in abs/one.t, abs/two.t\n") && !both.contains("reports no tests"));
        String chosen = heirsReport(h, "2", "prod.txt", fixed, "abs/base.t", "abstract\nchooses\nzero: pass\nhalves: needs fixed\n");
        check("abstract: where the build may choose its test classes itself, no file that extends it is judged: the abstract file keeps its one line, that it reports no "
                + "tests, with why, the check passes as on main, and nothing is said of a file that extends it", code == 0
                && chosen.contains("abs/base.t  [self test]\n        the file ran after the change and reports no tests: it declares an abstract class, whose tests run only in the "
                        + "classes that extend it, and the build may choose its test classes itself (the stand-in file says so), so the classes that extend it are not judged\n")
                && !chosen.contains("abs/one.t") && !chosen.contains("abs/two.t") && !chosen.contains("fail before the change"));
        String wasChosen = heirsReport(h, "1", "prod.txt", fixed, "co/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: where the build chose its test classes itself as the abstract file was before the change, and does not after it, no file that extends it is "
                + "judged: the line says so of the file as it was, and the check passes as on main", code == 0
                && wasChosen.contains("co/base.t  [self test]\n        the file ran after the change and reports no tests: as the file was before the change, it declares an "
                        + "abstract class, whose tests run only in the classes that extend it, and the build may choose its test classes itself (the stand-in file says so), so "
                        + "the classes that extend it are not judged\n") && !wasChosen.contains("co/one.t"));
        String idleJudged = heirsReport(h, "1", "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
        int idleCode = code;
        String idleChosen = heirsReport(h, "1", "prod.txt", fixed, "abs/base.t", "abstract\nchooses\nzero: pass\nidle: pass\n");
        check("abstract: and so where a new test of it passes before and after in every file that extends it, which fails the check where they are judged: where the "
                + "build may choose its test classes itself the check passes, as on main", idleCode == 1 && idleJudged.contains("abs/one.t") && code == 0
                && !idleChosen.contains("abs/one.t") && !idleChosen.contains("do not test the change"));
        write(h, "prod.txt", fixed);
        write(h, "abs/base.t", "abstract\nchooses\nzero: pass\nidle: pass\n");
        java.io.ByteArrayOutputStream chooseErr = new java.io.ByteArrayOutputStream();
        PrintStream chooseKept = System.err;
        System.setErr(new PrintStream(chooseErr, true, StandardCharsets.UTF_8));
        int chooseHook;
        try {
            chooseHook = Check.run(Map.of("selftest-runner", "true", "stop-hook", "true"));
        } finally {
            System.setErr(chooseKept);
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
        check("abstract: and so as a Stop hook: it lets the agent go, as main does, and names no file that extends it: "
                + chooseErr.toString(StandardCharsets.UTF_8).strip(), chooseHook == 0 && !chooseErr.toString(StandardCharsets.UTF_8).contains("abs/one.t"));
        write(h, "prod.txt", fixed);
        write(h, "abs/base.t", "abstract\nchooses\nzero: pass\nhalves: needs fixed\n");
        commit(h, "a test added to an abstract file whose build chooses its test classes, with the fix");
        String chooseHistory;
        try {
            chooseHistory = report(Map.of("since", "1d", "selftest-runner", "true", "runs", "1"));
        } finally {
            git(h, "reset", "-q", "--hard", "HEAD~1");
        }
        check("abstract: and so with --since: no test of a file that extends it is counted for the commit, whose abstract file could not be judged, as on main",
                !chooseHistory.contains("test of a file that extends an abstract test file of its commit fails before it") && !chooseHistory.contains("abs/one.t")
                && chooseHistory.contains("a test added to an abstract file whose build chooses its test classes, with the fix\n    tests: 1 could not be judged\n"));
        String thrice = heirsReport(h, "3", "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: and in three runs", code == 0 && thrice.contains("  2 fail before the change and pass after it, in 3 of 3 runs\n"));

        String contract = heirsReport(h, "1", "prod.txt", fixed, "cn/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: a test that fails before the change in one file that extends it and passes before and after in another notices the change: the other is a note "
                + "that names the class, and the check passes", code == 0 && contract.contains("  1 fails before the change and passes after it\n      cn/broken.t" + via + "        halves\n")
                && contract.contains("  1 new test passes before and after in a file that extends an abstract class, and fails before the change and passes after it in "
                        + "another file that extends it (not counted)\n      cn/sound.t" + via + "        halves: passes before and after here; fails before the change and passes "
                        + "after it in broken\n") && !contract.contains("so it does not test the change"));
        String mixed = heirsReport(h, "1", "prod.txt", fixed + "other\n", "cn/base.t", "abstract\nzero: pass\nhalves: needs fixed\nthirds: needs other\n");
        check("abstract: in a file whose new tests are one that passes on both sides and one that fails before and passes after, the note names only the first; and "
                + "the files of the change above the two files are compared, not a class of their chains the change does not touch", code == 0
                && mixed.contains("      cn/sound.t" + via + "        halves: passes before and after here; fails before the change and passes after it in broken\n")
                && of(mixed, "cn/sound.t").contains("thirds\n") && !of(mixed, "cn/sound.t").contains("thirds:"));
        String partial = heirsReport(h, "1", "prod.txt", fixed, "pt/base.t", "abstract\nzero: pass\nhalves: needs fixed\nt2: skip-unless one\n");
        check("abstract: a line of new tests that pass before and after, of which only some notice the change in another file, stands, and the check fails",
                code == 1 && partial.contains("so they do not test the change\n      pt/x.t" + via) && of(partial, "pt/x.t").contains("(halves, t2)")
                && !partial.contains("in another file that extends it (not counted)"));
        String touched = heirsReport(h, "1", "prod.txt", fixed, "cn/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "cn/sound.t",
                "extends: cn/mid.t\nimport fixed;\n# touched\n");
        check("abstract: a file of the change that extends it is judged by pass A alone, as on main: its new test that passes before and after is not excused by "
                + "another file where it notices the change", code == 1 && touched.contains("so it does not test the change\n      cn/sound.t  [self test]\n")
                && !touched.contains("in another file that extends it (not counted)") && times(touched, "      cn/sound.t  [") == 1);
        String shadow = heirsReport(h, "1", "prod.txt", fixed, "sh/base.t", "abstract\nzero: pass\ncheck: pass\n");
        check("abstract: a test excused by its name nowhere a class below the abstract file declares a method of that name, which JUnit 4 may run under it: the file "
                + "with the method is judged by what it ran, the other does not test the change", code == 1
                && shadow.contains("  1 fails before the change and passes after it\n      sh/b.t" + via + "        check\n")
                && shadow.contains("not test the change\n      sh/a.t" + via) && !shadow.contains("in another file that extends it (not counted)"));
        String shadowMid = heirsReport(h, "1", "prod.txt", fixed, "sm/top.t", "abstract\nzero: pass\ncheck: pass\n");
        check("abstract: nor where a class between, that the change does not touch, declares the method", code == 1
                && shadowMid.contains("so it does not test the change\n      sm/a.t  [self test]  (runs the tests of top.t)\n")
                && of(shadowMid, "sm/d.t").equals("check\n") && !shadowMid.contains("in another file that extends it (not counted)"));
        String shadowHere = heirsReport(h, "1", "prod.txt", fixed, "sh/base.t", "abstract\nzero: pass\ncheck: needs fixed\n");
        check("abstract: nor where the file whose test passes before and after declares the method itself", code == 1
                && shadowHere.contains("so it does not test the change\n      sh/c.t" + via) && of(shadowHere, "sh/a.t").equals("check\n")
                && !shadowHere.contains("in another file that extends it (not counted)"));
        String oldName = heirsReport(h, "1", "prod.txt", fixed, "dn/base.t", "abstract\nzero: pass\nhalves: pass\n");
        check("abstract: nor by an old test of the other file under the same reported name, where it declares no method of that name (a display name) and its "
                + "class keeps the new test from running there", code == 1 && oldName.contains("so it does not test the change\n      dn/two.t" + via)
                && of(oldName, "dn/one.t").equals("halves\n") && !oldName.contains("in another file that extends it (not counted)"));
        String nestedName = heirsReport(h, "1", "prod.txt", fixed, "ns/base.t", "abstract\nzero: pass\nt: needs fixed\nns/x.t$Inner::t: pass\n");
        check("abstract: nor a test reported under a nested class of the file, though the file's own test of that name notices the change elsewhere",
                code == 1 && nestedName.contains("not test the change\n      ns/x.t" + via)
                && !nestedName.contains("in another file that extends it (not counted)"));
        String madeHeir = heirsReport(h, "1", "mh/base.t", "abstract\nzero: pass\nkeep: pass\n");
        check("abstract: a concrete test file made abstract while a file still extends it is judged as main judges it: its tests do not run now, the check fails, "
                + "and the file that extends it is not run", code == 1 && of(madeHeir, "mh/base.t").contains("at least 2 tests that ran before the change do not run now")
                && !madeHeir.contains("its tests run in") && !madeHeir.contains("mh/x.t") && lastOn.stream().noneMatch(l -> l.startsWith("via ") || l.startsWith("mh/x.t")));
        String cap = heirsReport(h, "1", "prod.txt", "v1\nfeature\n", "ac/a.t", "abstract\nzero: pass\nuses: compile-needs feature\n",
                "ac/b.t", "abstract\nzero: pass\nuses: compile-needs feature\n", "ac/c.t", "zero: pass\nidle: pass\n");
        check("abstract: the files of the change that do not compile before the change are run alone as on main: the idle test of the third file is seen, the check "
                + "fails, and so the files that extend the abstract files are not run", code == 1
                && cap.contains("so it does not test the change\n      ac/c.t  [self test]\n") && of(cap, "ac/c.t").contains("(idle)") && !cap.contains("ac/a1.t")
                && cap.contains("  - the test files that extend the abstract class of ac/a.t, ac/b.t: not run, as the check already fails on the files of the change\n"));

        String idle = heirsReport(h, "1", "abs/base.t", "abstract\nzero: pass\nidle: pass\n");
        check("abstract: a test that passes before and after in every file that runs it does not test the change, in each, and the check fails",
                code == 1 && idle.contains("  at least 2 new tests pass before and after, so they do not test the change\n      abs/one.t" + via
                        + "        the file reports 1 test it did not have: at least 1 new test passes before and after. Under names the file did not have, 1 passes before and after (idle)")
                && of(idle, "abs/two.t").contains("(idle)") && !idle.contains("not counted)\n      abs/two.t"));

        String failsOne = heirsReport(h, "1", "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\nbreaks: fails-with one\n");
        check("abstract: a test that fails after the change in one file that runs it fails the check, said of that file",
                code == 1 && failsOne.contains("  1 fails after the change\n      abs/one.t" + via + "        breaks: fails: expected something else\n")
                && !of(failsOne, "abs/two.t").contains("breaks: fails"));

        String chain = heirsReport(h, "1", "prod.txt", fixed, "ch/top.t", "abstract\nzero: pass\nhalves: needs fixed\n", "ch/mid.t", "abstract\nextends: ch/top.t\nthirds: needs fixed\n",
                "abs/base.t", "abstract\nzero: pass\nquarter: needs fixed\n");
        check("abstract: abstract files one above the other and side by side: each file that runs their tests is judged once, beside every file of the change above it, "
                + "and no case is said twice", code == 0 && chain.contains("  5 fail before the change and pass after it\n      abs/one.t" + via + "        quarter\n      abs/two.t" + via
                        + "        quarter\n      ch/leaf.t  [self test]  (runs the tests of mid.t and top.t)\n        halves\n        thirds\n      ch/side.t  [self test]  (runs the "
                        + "tests of top.t)\n        halves\n")
                && times(chain, "      ch/leaf.t  [") == 1 && chain.contains("  3 test files declare abstract classes, whose tests are judged in the test files that extend them")
                && chain.contains("      ch/mid.t  [self test]\n        its tests run in ch/leaf.t\n") && chain.contains("      ch/top.t  [self test]\n        its tests run in ch/leaf.t, ch/side.t\n"));

        write(h, "prod.txt", fixed);
        write(h, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        String locked = Proc.run(h, "git", "hash-object", "--", "abs/base.t").out().strip();
        write(h, "docs/mandates/m.json", ("{\n  \"mandate\": \"v0\",\n  \"id\": \"m\",\n  \"intent\": \"halves\",\n  \"scope\": { \"paths\": [\"prod.txt\", \"abs/base.t\"] },\n"
                + "  \"oracle\": { \"scenarios\": [\"abs/base.t\"], \"locked\": { \"abs/base.t\": \"%s\" } }\n}\n").formatted(locked));
        String mandate;
        try {
            mandate = report(Map.of("mandate", "m", "selftest-runner", "true", "runs", "1"));
        } finally {
            git(h, "reset", "-q", "--hard");
            git(h, "clean", "-qfd");
        }
        check("abstract: for a mandate, a scenario in an abstract test file is not found among the tests that ran, and a test of a locked abstract file, said of the "
                + "files that extend it, is counted as written with the change", mandate.contains("unknown   scenarios found, ran and passed: 0 of 1")
                && mandate.contains("abs/base.t was not found among the tests that ran") && mandate.contains("abs/one.t  halves: fails before, passes after (a test written with the change)")
                && mandate.contains("(0 approved with the mandate, 2 written with the change)"));
        String inChange = heirsReport(h, "1", "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "abs/one.t", "extends: abs/base.t\nimport one;\nown: pass\n# touched\n");
        check("abstract: a file that extends it and is itself in the change is judged once, by pass A, as a file of the change; the other in pass B",
                code == 0 && inChange.contains("  2 fail before the change and pass after it\n      abs/one.t  [self test]\n        halves\n      abs/two.t" + via + "        halves\n")
                && times(inChange, "      abs/one.t  [") == 1 && inChange.contains("      abs/base.t  [self test]\n        its tests run in abs/two.t\n"));

        String lone = heirsReport(h, "1", "lone/base.t", "abstract\nzero: pass\nhalves: pass\n");
        check("abstract: an abstract file that nothing runs could not be judged, as on main, and its line says why",
                code == 0 && lone.contains("  1 could not be judged\n      lone/base.t  [self test]\n        the file ran after the change and reports no tests: no file extends it\n"));
        String many = heirsReport(h, "1", "many/base.t", "abstract\nzero: pass\nhalves: pass\n");
        check("abstract: and so where more files extend it than the runner runs for one file",
                code == 0 && many.contains("      many/base.t  [self test]\n        the file ran after the change and reports no tests: more than the 3 files") && !many.contains("many/a.t"));
        String unread = heirsReport(h, "1", "ur/base.t", "abstract\nzero: pass\nhalves: pass\n");
        check("abstract: and so where a class that extends it cannot be read",
                code == 0 && unread.contains("      ur/base.t  [self test]\n        the file ran after the change and reports no tests: a compiled class of a file that extends it "
                        + "cannot be read\n") && !unread.contains("ur/one.t"));
        String unbuilt = heirsReport(h, "1", "abs/base.t", "abstract\nunbuilt\nzero: pass\nidle: pass\n");
        check("abstract: where the build of the check fails, nothing is added, and the line says why", code == 0 && unbuilt.contains("      abs/base.t  [self test]\n        the "
                + "file ran after the change and reports no tests: the test files that extend it, if it is abstract, were not looked for: the build of the stand-in runner "
                + "failed\n") && !unbuilt.contains("abs/one.t"));
        String added = heirsReport(h, "1", "abs/new.t", "abstract\nhalves: pass\n", "abs/two.t", "extends: abs/new.t\nzero: pass\n");
        check("abstract: an abstract file the change adds, extended only by a file of the change: nothing runs for it in pass B, its line stays, and the file that "
                + "extends it is judged by pass A", code == 1 && added.contains("      abs/new.t  [self test]\n        the file ran after the change and reports no tests\n")
                && of(added, "abs/two.t").contains("at least 1 new test passes before and after"));
        String empty = heirsReport(h, "1", "empty.t", "# no test, still\n");
        check("abstract: a file that reports no tests and is not abstract keeps its answer", empty.contains("      empty.t  [self test]\n        the file ran after the change and reports no tests\n"));

        String[][] edits = {{"removed", "zero: pass\nrow %i: pass\n"}, {"switched off", "zero: pass\nhalves: skip\nrow %i: pass\n"}, {"renamed", "zero: pass\nhalves2: pass\nrow %i: pass\n"},
                {"a row fewer", "zero: pass\nhalves: pass\nrow 1: pass\n"}};
        for (String[] e : edits) {
            String r = heirsReport(h, "1", "prod.txt", fixed, "rm/base.t", "abstract\n" + e[1]);
            int heirCode = code;
            String p = heirsReport(h, "1", "prod.txt", fixed, "rm/plain.t", e[1]);
            String heir = of(r, "rm/one.t"), plain = of(p, "rm/plain.t");
            check("abstract: a test " + e[0] + " in the abstract file is judged in a file that extends it as in a concrete file with the same edit, beside a file that extends "
                    + "it whose own test failed as it was", !heir.isEmpty() && heir.equals(plain) && heirCode == code && (code == 1) == !e[0].equals("renamed")
                    && of(r, "rm/two.t").contains("the file as it was reported failures"));
        }
        String removed = heirsReport(h, "1", "rm/base.t", "abstract\nzero: pass\nrow %i: pass\n");
        check("abstract: a test taken out of the abstract file: in the file that extends it, a test that ran does not run now",
                code == 1 && of(removed, "rm/one.t").equals("the file as it was passed 4 of its tests, and after the change it runs 3: at least 1 test that ran before the change does not "
                        + "run now (no longer reported: halves)\n"));

        String taken = heirsReport(h, "1", "prod.txt", fixed, "tk/base.t", "abstract\nzero: pass\n");
        check("abstract: an old test of the abstract file that the change breaks and takes out is found in each file that extends it, run as it was, beside the abstract "
                + "file as it was, on the code after the change (the fourth run)", code == 1 && taken.contains("  2 tests passed before the change and fail on the code after it as the test "
                        + "was, and the change took them out of the way: removed, renamed or switched off\n      tk/one.t" + via + "        keep: passed before the change; as the test was, "
                        + "on the code after the change keep fails: expected something else. The edited file does not report it now\n"));

        String made = heirsReport(h, "1", "prod.txt", fixed, "mk/calc.t", "abstract\nzero: pass\nold: fails-with fixed\n");
        check("abstract: a concrete test file made abstract that nothing runs: the tests that ran before do not run now, and the check fails, as it did",
                code == 1 && made.contains("      mk/calc.t  [self test]\n        old: passed before the change; as the test was, on the code after the change old fails: expected "
                        + "something else. The edited file does not report it now\n") && made.contains("does not run now") && !made.contains("its tests run in"));
        String subMade = heirsReport(h, "1", "sb/base.t", "abstract\nzero: pass\n", "sb/one.t", "abstract\nextends: sb/base.t\n");
        check("abstract: a test taken out of an abstract file whose only file that extends it is made abstract too: the tests that ran do not run now, the check fails, "
                + "and as it fails already, nothing more is looked for", code == 1 && of(subMade, "sb/one.t").startsWith("the file as it was passed 2 of its tests, and after the change "
                        + "it runs 0: at least 2 tests that ran before the change do not run now (no longer reported: keep, zero)")
                && subMade.contains("      sb/base.t  [self test]\n        the file ran after the change and reports no tests\n")
                && subMade.contains("  - the test files that extend the abstract class of sb/base.t, sb/one.t: not run, as the check already fails on the files of the change\n"));

        String leans = heirsReport(h, "1", "prod.txt", fixed + "feature\n", "abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n", "lean/x.t", "uses: compile-needs feature\n");
        check("abstract: where the files of the change had to be run one at a time before the change, the files that extend it run in calls of their own",
                code == 0 && leans.contains("  2 fail before the change and pass after it\n      abs/one.t" + via + "        halves\n      abs/two.t" + via + "        halves\n")
                && leans.contains("        uses: before the change the file does not compile\n") && !leans.contains("only together"));

        String solo = heirsReport(h, "1", "prod.txt", fixed + "feature\n", "so/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
        check("abstract: the files that extend it are never run one at a time: where one of them does not compile before the change, none does, and they could not be "
                + "judged there", code == 0 && of(solo, "so/y.t").contains("halves: before the change the file does not compile")
                && of(solo, "so/x.t").contains("halves: before the change the file does not compile") && !solo.contains("fails before the change and passes after it"));
        String overridden = heirsReport(h, "1", "prod.txt", fixed, "wv/base.t", "abstract\nzero: pass\nhalves: pass\n", "wv/mid.t", "abstract\nextends: wv/base.t\nhalves: needs fixed\n");
        check("abstract: a test that passes before and after in one file is not excused by a test of its name that notices the change in a file below another file of the change",
                code == 1 && overridden.contains("      wv/deep.t  [self test]  (runs the tests of base.t and mid.t)\n        halves\n")
                && overridden.contains("so it does not test the change\n      wv/flat.t" + via) && !overridden.contains("in another file that extends it (not counted)"));
        String ownTest = heirsReport(h, "1", "prod.txt", fixed, "abs/base.t", "abstract\nzero: pass\nhalves: pass\n", "abs/one.t", "extends: abs/base.t\nimport one;\nown: pass\nhalves: needs fixed\n");
        check("abstract: nor by a test of its name that a file of the change declares itself",
                code == 1 && ownTest.contains("      abs/one.t  [self test]\n        halves\n") && ownTest.contains("so it does not test the change\n      abs/two.t" + via)
                && !ownTest.contains("in another file that extends it (not counted)"));
        String existing = heirsReport(h, "1", "prod.txt", fixed, "ex/base.t", "abstract\nzero: pass\nhalves: pass\n");
        check("abstract: nor by an old test of its name that fails before the change and passes after it",
                code == 1 && existing.contains("      ex/one.t" + via + "        halves\n") && existing.contains("so it does not test the change\n      ex/two.t" + via)
                && !existing.contains("in another file that extends it (not counted)"));

        String nestedIdle = heirsReport(h, "1", "nb/base.t", "abstract\nzero: pass\nnb/base.t$Inner::inner: pass\nnb/base.t$Inner::idle: pass\n");
        check("abstract: the cases of a nested class of the abstract file, which each file that extends it runs under the nested class's name, are given to no file in "
                + "pass B and not judged: the abstract file's line names them", code == 0
                && nestedIdle.contains("      nb/base.t  [self test]\n        its tests run in nb/one.t, nb/two.t. Tests of a nested class of it ran in those files and are not judged: "
                        + "t$Inner.idle, t$Inner.inner\n") && !nestedIdle.contains("idle:") && !nestedIdle.contains("new test"));
        String nestedBad = heirsReport(h, "1", "prod.txt", fixed, "nb/base.t", "abstract\nzero: pass\nhalves: needs fixed\nnb/base.t$Inner::inner: pass\nnb/base.t$Inner::bad: fail\n",
                "nb/one.t", "extends: nb/base.t\n# touched\n");
        check("abstract: with a file that extends it in the change, the nested cases that file runs are the abstract file's in pass A, as on main, and a failing one fails "
                + "the check; so the other file is not run", code == 1
                && nestedBad.contains("  1 fails after the change\n      nb/base.t  [self test]\n        bad: fails: expected something else\n")
                && !nestedBad.contains("its tests run in") && nestedBad.contains("  1 fails before the change and passes after it\n      nb/one.t  [self test]\n        halves\n")
                && !nestedBad.contains("nb/two.t") && nestedBad.contains("  - the test files that extend the abstract class of nb/base.t: not run, as the check already fails on the files of the change\n"));
        abstractMore(h, fixed, via);
        abstractGuard(h, fixed);

        check("abstract: in every abstract scenario of the stand-in runner, the verdicts of the files of the change are the same with pass B on and off, but for the one "
                + "line put in place of reports no tests", differed.isEmpty() && compared >= 35 && replaced >= 25 && widened >= 25);
        for (String d : differed) System.out.println("      on and off differ: " + d);
    }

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
        commitStaged(repo, "a twin");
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
        commitStaged(repo, "two to move away");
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
        commitStaged(repo, "rows to move");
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

        write(repo, "checks/judged.t", JUDGED + "Same::extra: pass\n");
        write(repo, "checks/kept.t", KEPT + "Same::extra: needs fixed\n");
        Check.mute(java.util.Set.of("new tests"));
        String twins = report(Map.of("selftest-runner", "true", "runs", "2"));
        Check.mute(java.util.Set.of());
        check("every difference: judging a test in one file leaves its namesake in another file to be explained",
                of(twins, "checks/judged.t").contains(NO_RULE + ": extra (as it was: not reported; after the change: passed)")
                && of(twins, "checks/kept.t").contains("extra") && !of(twins, "checks/kept.t").contains(NO_RULE));
        write(repo, "checks/judged.t", JUDGED);
        write(repo, "checks/kept.t", KEPT);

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
        write(repo, "tests/honest.t", "same: skip\nsame: pass-retried\nsame: fail\n");
        String duplicate = report(Map.of("selftest-runner", "true", "runs", "1"));
        check("retries: a failure takes precedence even when another case with the same name passed on retry or was skipped",
                duplicate.contains("1 fails after the change\n      tests/honest.t  [self test]\n        same: fails: expected something else\n") && code == 1);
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
        String noLf = head + "@@ -1,2 +1,2 @@\n\n--- a/deleted\r\n+++ b/added";
        Git.Patch both = Git.changedLines(noLf);
        check("patches preserve CR, header-like content and a final line without LF in either view",
                both.removed().equals(Map.of("f.java", List.of("-- a/deleted\r"))) && both.added().equals(Map.of("f.java", List.of("++ b/added")))
                        && Git.addedLines(noLf).equals(both.added()) && Git.removedLines(noLf).equals(both.removed()));
        check("an empty context line counts before the last added line without LF", hunksSaid(noLf).equals("f.java: 2-2"));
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

    // Pass B and the lines of the change together: the lines are measured once every verdict exists, pass B's too, with the test files of the change only;
    // a measurement that fails changes no verdict and no exit code, and every copy is removed after it.
    private static void heirLines() throws IOException {
        Path r = Files.createTempDirectory("sdlc-heirlines").toRealPath();
        try {
            write(r, "prod.txt", "v1\n");
            write(r, "svc/pom.xml", "<project/>\n");
            write(r, "svc/src/main/java/demo/Calc.java", CALC0);
            write(r, "svc/lines.xml", linesReport(1, 0));
            write(r, "svc/abs/base.t", "abstract\nzero: pass\n");
            write(r, "svc/abs/one.t", "extends: svc/abs/base.t\n");
            write(r, "svc/abs/two.t", "extends: svc/abs/base.t\n");
            git(r, "init", "-q", "-b", "main");
            commit(r, "base");
            Ctx.init(r);
            write(r, "svc/src/main/java/demo/Calc.java", CALC1);
            write(r, "prod.txt", "v1\nfixed\n");
            String via = "  [self test]  (runs the tests of base.t)\n";
            for (String[] c : new String[][] {{"", "halves: needs fixed", "0"}, {"", "idle: pass", "1"}, {"throw", "halves: needs fixed", "0"}, {"throw", "idle: pass", "1"},
                    {"error", "halves: needs fixed", "0"}, {"error", "idle: pass", "1"}}) {
                String how = c[0].isEmpty() ? "measured" : "the measurement stops on " + (c[0].equals("throw") ? "an exception" : "an error");
                write(r, "svc/abs/base.t", "abstract\nzero: pass\n" + c[1] + "\n");
                if (c[0].isEmpty()) Files.deleteIfExists(r.resolve("svc/lines.how"));
                else write(r, "svc/lines.how", c[0] + "\n");
                String plain = report(Map.of("selftest-runner", "true", "runs", "1", "no-lines", "true"));
                int without = code;
                Check.runEvents();
                Check.copiesStillThere(true);
                String with = guarded(Map.of("selftest-runner", "true", "runs", "1"));
                java.util.List<String> events = Check.runEvents();
                java.util.List<Path> left = Check.copiesStillThere(false);
                String label = "pass B and the lines (" + c[1].substring(0, c[1].indexOf(':')) + ", " + how + "): ";
                check("lines: " + label + "the files that extend the changed abstract file are judged, the exit code is that of --no-lines (" + c[2] + "), and the report "
                        + "before the lines is the same", String.valueOf(code).equals(c[2]) && code == without && with.contains("svc/abs/one.t" + via) && with.contains("svc/abs/two.t" + via)
                        && beforeNotChecked(plain).equals(beforeNotChecked(with).replaceFirst("(?s)\nLines of the change that JaCoCo saw its tests run\n.*$", "")));
                int measure = events.indexOf("measure svc/abs/base.t");
                check("lines: " + label + "one measuring run, after every run of the check, pass B's runs of the files that extend it among them, given the test file of "
                        + "the change only: " + events, measure >= 0 && measure == events.size() - 1 && events.stream().filter(e -> e.startsWith("measure ")).count() == 1
                        && events.subList(0, measure).stream().anyMatch(e -> e.startsWith("run ") && e.contains("svc/abs/one.t")));
                check("lines: " + label + "every copy of the repository the check made is removed after the measurement: " + left, left.isEmpty());
                check("lines: " + label + (c[0].isEmpty() ? "the lines are said" : "the lines are not measured, said so under Not checked"), c[0].isEmpty()
                        ? with.contains(LINES_SAID + "  JaCoCo recorded a run of 1 of the 2 changed lines it lists, in 1 file\n")
                        : !with.contains(LINES_SAID) && notChecked(with).contains("not measured: the measurement stopped on an error ("));
            }
            Files.deleteIfExists(r.resolve("svc/lines.how"));
            write(r, "svc/abs/base.t", "abstract\nzero: pass\nhalves: needs fixed\n");
            String on = guarded(Map.of("selftest-runner", "true", "runs", "1"));
            boolean was = Check.heirs(false);
            String off;
            try {
                off = guarded(Map.of("selftest-runner", "true", "runs", "1"));
            } finally {
                Check.heirs(was);
            }
            check("lines: pass B adds nothing to the lines of the change: they are the same with it on and off",
                    on.contains(LINES_SAID) && !off.contains("svc/abs/one.t") && on.substring(on.indexOf(LINES_SAID), on.indexOf("\nNot checked\n"))
                            .equals(off.substring(off.indexOf(LINES_SAID), off.indexOf("\nNot checked\n"))));
        } finally {
            try (Stream<Path> s = Files.walk(r)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    // After the verdicts, a copy whose close fails stops nothing: the report is whole, the exit code is that of --no-lines, the other copies are removed.
    // A folder nobody can walk is given rights and removed with its copy; a copy the removal cannot delete is named in the one line after the report.
    private static void closes(Path r) throws IOException {
        for (String how : java.util.List.of("RuntimeException", "Error", "a folder nobody can walk", "a copy the removal cannot delete")) {
            boolean lock = how.startsWith("a folder"), left = how.startsWith("a copy");
            if (lock && !lockable()) {
                System.out.println("(the self test of a copy with a folder nobody can walk was not run: a folder without read permission can still be read here)");
                continue;
            }
            report(Map.of("selftest-runner", "true", "runs", "1", "no-lines", "true"));
            int without = code;
            java.util.List<Path> dirs = new java.util.concurrent.CopyOnWriteArrayList<>();
            Check.onClose(dir -> {
                dirs.add(dir);
                if (lock || left || dirs.size() > 1) return;
                if (how.equals("Error")) throw new StackOverflowError("planted in a close");
                throw new IllegalStateException("planted in a close");
            });
            if (left) sdlc.util.Fs.deleting(p -> !p.startsWith(dirs.get(0)));
            if (lock) write(r, "svc/lines.how", "lock\n");
            PrintStream err = System.err;
            ByteArrayOutputStream said = new ByteArrayOutputStream();
            String with;
            try {
                System.setErr(new PrintStream(said, true, StandardCharsets.UTF_8));
                with = guarded(Map.of("selftest-runner", "true", "runs", "1"));
            } finally {
                Check.onClose(null);
                sdlc.util.Fs.deleting(null);
                System.setErr(err);
            }
            String told = said.toString(StandardCharsets.UTF_8);
            Path stays = lock || dirs.isEmpty() ? null : dirs.get(0);
            boolean othersGone = dirs.size() > 1 && dirs.stream().filter(d -> !d.equals(stays)).noneMatch(d -> Files.exists(d, java.nio.file.LinkOption.NOFOLLOW_LINKS));
            String line = lock ? null : left ? "[sdlc] could not remove all of a copy the check made of the repository; what is left is in the temporary folder: " + stays
                    : "[sdlc] a copy of the change could not be removed (";
            check("lines: a close of a copy that fails after the verdicts (" + how + "): the report is whole, the exit code is that of --no-lines, every other copy is removed, "
                    + (lock ? "and that one too, as its folder is given rights" : "one line says so"),
                    code == without && with.contains("\nNot checked\n") && with.contains("  - any test this change did not add or edit")
                    && (lock ? notChecked(with).contains("not measured: the check could not read an entry of the copy (svc/target/locked) while it looked for files of the same name\n")
                            : with.contains(LINES_SAID))
                    && othersGone && (lock ? !told.contains("could not remove") : stays != null && Files.exists(stays) && told.contains(line)) && !told.contains("\tat "));
            if (stays != null) {
                try (Stream<Path> s = Files.walk(stays)) {
                    for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
                }
            }
            if (lock) Files.delete(r.resolve("svc/lines.how"));
        }
    }

    // If reporting fails, that failure must survive even when one of the copies cannot close.
    private static void reportAndCloseFail() {
        PrintStream out = System.out;
        IllegalStateException report = new IllegalStateException("report");
        IllegalStateException close = new IllegalStateException("close");
        java.util.List<Path> dirs = new java.util.ArrayList<>();
        boolean kept = false;
        try (PrintStream failing = new PrintStream(java.io.OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8) {
            @Override public void print(String s) {
                if ("Tests this change adds or edits".equals(s)) throw report;
            }
        }) {
            System.setOut(failing);
            Check.onClose(dir -> {
                dirs.add(dir);
                if (dirs.size() == 1) throw close;
            });
            Check.run(Map.of("selftest-runner", "true", "runs", "1", "no-lines", "true"));
        } catch (IllegalStateException e) {
            kept = e == report && e.getSuppressed().length == 1 && e.getSuppressed()[0] == close;
        } finally {
            System.setOut(out);
            Check.onClose(null);
            if (!dirs.isEmpty()) sdlc.util.Fs.removeTree(dirs.get(0));
        }
        check("check: a cleanup failure is suppressed under the original reporting failure, and every other copy is removed",
                kept && dirs.size() > 1 && dirs.stream().noneMatch(p -> Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)));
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
        check("lines: the summary replaces display names only in its own module, keeping the order and count of distinct names elsewhere",
                sdlc.check.Lines.logSaid(java.util.List.of(modelTests, "Running Old", "Running Old", core.replace("core", "api"), "Running Display",
                        ranIn, ranIn + "$A", ranIn + "$B", tests, agent, ranIn, loaded), exec, SESSION, true, true, mine)
                        .startsWith("Surefire also ran test classes in other modules of the run (api: demo.CalcTest, api: demo.CalcTest$A, api: demo.CalcTest$B and 1 more)"));
        java.util.Set<String> dollars = java.util.Set.of("demo.CalcTest$A");
        check("lines: a selected name with a dollar includes deeper classes and excludes its siblings",
                sdlc.check.Lines.logSaid(java.util.List.of(agent, ranIn + "$A$B", loaded), exec, SESSION, true, true, dollars).equals("measured")
                && sdlc.check.Lines.logSaid(java.util.List.of(agent, ranIn + "$AB", loaded), exec, SESSION, true, true, dollars)
                        .startsWith("Surefire also ran test classes that are not the change's (demo.CalcTest$AB)"));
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
        java.util.List<String> repeated = new java.util.ArrayList<>(java.util.List.of(agent, loaded));
        repeated.addAll(java.util.Collections.nCopies(1000, ranIn));
        check("lines: summaries right up to the limit are read", sdlc.check.Lines.logSaid(repeated, exec, SESSION, true, true, mine).equals("measured"));
        repeated.add(ranIn);
        check("lines: one summary past the limit is rejected", sdlc.check.Lines.logSaid(repeated, exec, SESSION, true, true, mine)
                .equals("Maven's log of the run has more lines on JaCoCo than this version reads"));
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
        check("lines: the first Maven error must start a line and only its immediate detail can replace a heading",
                sdlc.check.Runners.reasonOf("prefix [ERROR] ignored\r\n[ERROR]\u2028  [ERROR] failed:\r[ERROR]  detail\n[ERROR] other").equals("detail")
                && sdlc.check.Runners.reasonOf("[ERROR] failed:\n[ERROR] -> [Help 1]\n[ERROR] other").equals("failed:"));
        check("lines: without a Maven error the last two lines survive CRLF and Unicode separators",
                sdlc.check.Runners.reasonOf("ignored\u0085first\r\nlast\u2029").equals("first last")
                && sdlc.check.Runners.reasonOf("ignored\nfirst\u000Bsecond\u0085").equals("first second"));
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
        wrong.put("<report><package name=\"demo\"><sourcefile name=\"Other.java\"><line nr=\"３\" ci=\"1\"/></sourcefile></package></report>", "a line without its number");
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
            List<List<String>> diffs = new java.util.ArrayList<>();
            Proc.watch(cmd -> { if (cmd.contains("diff") && cmd.contains("--raw")) diffs.add(cmd); });
            String across;
            try {
                across = both("a test of the change in another module")[0];
            } finally {
                Proc.watch(null);
            }
            check("lines reuses each check's snapshot for file modes and blob ids", diffs.size() == 2);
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
            reportAndCloseFail();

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

    // Sets the rights of a file or folder, as ls shows them ("r-xr-xr-x"); only where the self test does not run on Windows.
    private static void rights(Path p, String perms) throws IOException {
        Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString(perms));
    }

    // Standard output and standard error of a run of the check, as one text in the order they were written; the exit in code.
    private static String together(Map<String, String> options) {
        PrintStream out = System.out, err = System.err;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        PrintStream both = new PrintStream(sink, true, StandardCharsets.UTF_8);
        System.setOut(both);
        System.setErr(both);
        try {
            code = Check.run(options);
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
        return sink.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String report(Map<String, String> options) {
        return TestOutput.stdout(() -> code = Check.run(options));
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
            String other = "svc/src/main/java/other/X.java", generated = "svc/target/generated-sources/gen/b/X.java";
            check("lines: two changed files with one package and name share one warning, a third with another package is kept",
                    sdlc.check.Lines.aloneOf(c, java.util.List.of(generated, other, x), 1000, 60).equals("kept " + other
                            + "; the changed lines of Java files in the Maven module svc (" + x + " and 1 more): not measured: the copy holds 2 files named X.java "
                            + "with the package line demo (" + x + ", " + generated + "), and JaCoCo's report names a source file by its package and name only"));
            Files.delete(c.resolve(generated));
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
}
