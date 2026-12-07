package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import sdlc.check.Check;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.mandate.MandateCli;
import sdlc.util.Proc;

// sdlc check --pr-report: the advisory report on a pull request, made from git objects and test reports, with nothing of the pull request run.
final class PrReportTests {
    private PrReportTests() {}

    private static final String ADVISORY = "> **ADVISORY.** This report does not block a merge, and no saving in review effort is claimed from it.";
    private static final String UNTRUSTED = "> **NOT TRUSTWORTHY FOR THIS PULL REQUEST.**";
    private static final String STEERING = "> - the change touches files that decide how this report is made or what it is checked against:";
    private static final String TOOL = "> - the change touches the sdlc tool in the checkout, its hooks, or the settings, skills, commands and MCP servers of the agents. "
            + "This report ran none of them. After a merge the team's machines run them:";
    private static final String SUBMODULE = "> - the change adds, moves or removes a submodule. Its files are not in this pull request and this report cannot read them; "
            + "after a submodule update the team's machines hold them:";
    private static final String NO_MANDATE = "No mandate is declared in this pull request.";
    private static final String CANDIDATE = "From the candidate's own build, which ran the pull request's code; not protected.";
    private static final String MAY_HAVE = "the build may have changed, so no test result of this run can be relied on";
    private static final String FIX = "src/test/java/demo/FixTest.java";
    private static final String KEEP = "src/test/java/demo/KeepTest.java";
    private static final String FAIL = "<failure type=\"java.lang.AssertionError\" message=\"expected 2\"/>";

    private static int code;
    private static String error = "";

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-prreport").toRealPath();
        Path reports = Files.createTempDirectory("sdlc-prreport-reports").toRealPath();
        Path away = Files.createTempDirectory("sdlc-prreport-away").toRealPath();
        try {
            Trusted.env = name -> null;
            build(repo, away);
            options(repo);
            bases(repo);
            declared(repo);
            mandates(repo);
            evidence(repo, reports, away);
            entries(repo, reports);
            runsNothing(repo, reports, away);
            labels(repo);
            forged(repo, reports);
            approval(repo);
            paths(repo, reports, away);
            stale(repo);
            vitest(repo, reports);
            modules(repo, reports);
            kotlin(repo, reports);
            brokenRules(repo);
        } finally {
            Trusted.env = System::getenv;
            Proc.watch(null);
            Check.reportBounds(0, 0, 0);
            Check.reportSizeHints(true);
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            for (Path p : List.of(repo, reports, away)) delete(p);
        }
    }

    // main: the base; fix: the pull request, on a branch named like its mandate; main then moves on, with other rules at its tip.
    private static void build(Path repo, Path away) throws IOException {
        write(repo, ".agent/sdlc.yml", "delivery:\n  baseBranch: main\n");
        write(repo, "pom.xml", "<project/>\n");
        write(repo, "mvnw", "#!/bin/sh\ntouch '" + away.resolve("mvnw-ran") + "'\n");
        repo.resolve("mvnw").toFile().setExecutable(true);
        write(repo, "src/main/java/demo/Prod.java", "package demo;\nclass Prod { int v() { return 1; } }\n");
        write(repo, KEEP, "package demo;\nclass KeepTest {}\n");
        git(repo, "init", "-q", "-b", "main");
        commit(repo, "base");
        Ctx.init(repo);
        String keep = Proc.run(repo, "git", "hash-object", "--", KEEP).out().strip();
        git(repo, "switch", "-q", "-c", "fix");
        write(repo, "docs/mandates/fix.json", """
                {
                  "mandate": "v0",
                  "id": "fix",
                  "intent": "The fix is applied",
                  "mustStayTrue": [ { "is": "the old behaviour holds", "test": "%s" } ],
                  "scope": { "paths": ["src/**"] },
                  "oracle": { "scenarios": ["%s#fixes"], "locked": { "%s": "%s" } }
                }
                """.formatted(KEEP, FIX, KEEP, keep));
        write(repo, "src/main/java/demo/Prod.java", "package demo;\nclass Prod { int v() { return 2; } }\n");
        write(repo, FIX, "package demo;\nclass FixTest {}\n");
        write(repo, ".agent/sdlc.yml", "delivery:\n  baseBranch: release\n");
        commit(repo, "the fix");
        git(repo, "switch", "-q", "main");
        write(repo, ".agent/sdlc.yml", "delivery:\n  baseBranch: tipname\n");
        write(repo, "src/main/java/demo/Later.java", "package demo;\nclass Later {}\n");
        commit(repo, "later on main");
        git(repo, "update-ref", "refs/remotes/origin/main", "main");
        git(repo, "update-ref", "refs/remotes/origin/release", "main~1");
        git(repo, "switch", "-q", "fix");
    }

    private static void options(Path repo) throws IOException {
        Map<String, String> env = Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: fix");
        for (String other : List.of("base", "since", "stop-hook", "runs", "no-run", "tests", "max")) {
            check("pr report: --" + other + " with --pr-report is a usage error", usage(env, Map.of(other, other.equals("base") ? "main" : "true"))
                    && error.contains("--" + other + " does not go with --pr-report"));
        }
        check("pr report: --pr-report takes no value", usage(env, Map.of("pr-report", "main")));
        check("pr report: --reports needs a folder", usage(env, Map.of("reports", "true")));
        check("pr report: --out needs a file", usage(env, Map.of("out", "true")));
        Path file = repo.resolve("../" + repo.getFileName() + "-report.md").normalize();
        try {
            String said = report(env, Map.of("out", file.toString()));
            String written = Files.readString(file, StandardCharsets.UTF_8);
            check("pr report: --out writes the report to the file, and says where", code == 0 && written.startsWith(ADVISORY + "\n") && said.contains("the report is in " + file)
                    && !said.contains(ADVISORY));
            Path link = repo.resolve("../" + repo.getFileName() + "-link.md").normalize();
            try {
                Files.createSymbolicLink(link, file);
                Files.writeString(file, "kept\n");
                check("pr report: --out does not write through a link", usage(env, Map.of("out", link.toString())) && Files.readString(file).equals("kept\n")
                        && error.contains("is a link"));
            } catch (UnsupportedOperationException | IOException e) {
                System.out.println("(the self test of --out at a link was not run: this file system makes no link: " + e.getMessage() + ")");
            } finally {
                Files.deleteIfExists(link);
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void bases(Path repo) throws IOException {
        write(repo, ".agent/sdlc.yml", "delivery: [ : not yaml\n");
        write(repo, "src/main/java/demo/Untracked.java", "package demo;\nclass Untracked {}\n");
        try {
            check("pr report: without a base from the pull request event it is a usage error that names the variables, though sdlc.yml names a base",
                    usage(Map.of("SDLC_PR_BODY", "Mandate: fix"), Map.of()) && error.contains("SDLC_BASE_BRANCH") && error.contains("GITHUB_BASE_REF") && error.contains("CHANGE_TARGET"));
            check("pr report: a base branch that is not in the checkout is a usage error", usage(Map.of("GITHUB_BASE_REF", "nosuch"), Map.of()) && error.contains("fetch it first"));
            String r = report(Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: fix"), Map.of());
            check("pr report: the base is the event's, not the one the branch's sdlc.yml names", code == 0 && r.contains("- base: `origin/main` at ") && r.contains("named by GITHUB_BASE_REF")
                    && !r.contains("release"));
            check("pr report: the rules are read at the tip of the base branch, not from the branch's sdlc.yml or the working tree's", Ctx.cfg.baseBranch().equals("tipname"));
            check("pr report: the change runs from the merge base to the committed head: later commits of the base and files not committed are not in it",
                    r.contains("- changed: 4 files") && !r.contains("Later.java") && !r.contains("Untracked.java"));
            check("pr report: the branch's change of sdlc.yml is outside the mandate and makes the report not trustworthy", r.contains("**OUTSIDE**: 1 changed file is not covered by the mandate:\n\n- `.agent/sdlc.yml`")
                    && r.contains(UNTRUSTED) && r.contains(">   - `.agent/sdlc.yml`") && r.contains(">   - `docs/mandates/fix.json`"));
            String target = report(Map.of("CHANGE_TARGET", "main", "SDLC_PR_BODY", "Mandate: fix"), Map.of());
            check("pr report: a Jenkins pull request's base (CHANGE_TARGET) counts too", code == 0 && target.contains("named by CHANGE_TARGET"));
        } finally {
            git(repo, "checkout", "-q", "--", ".agent/sdlc.yml");
            Files.delete(repo.resolve("src/main/java/demo/Untracked.java"));
        }
    }

    private static void declared(Path repo) throws IOException {
        Map<String, String> base = Map.of("GITHUB_BASE_REF", "main");
        String body = report(with(base, "SDLC_PR_BODY", "Fixes the bug.\n\n  MANDATE :  fix  \r\nMandate: other\n"), Map.of());
        check("pr report: the mandate id is read from the first line of the pull request text that declares it, its case and spaces free",
                code == 0 && body.contains("### Mandate `fix`") && body.contains("- declared in the pull request text"));
        String option = report(base, Map.of("mandate", "fix"));
        check("pr report: or from --mandate", code == 0 && option.contains("### Mandate `fix`") && option.contains("- named with --mandate\n"));
        String both = report(with(base, "SDLC_PR_BODY", "Mandate: fix"), Map.of("mandate", "fix"));
        check("pr report: --mandate and the text may name the same mandate", code == 0 && both.contains("- named with --mandate and in the pull request text"));
        check("pr report: --mandate and the text naming different mandates is a usage error", usage(with(base, "SDLC_PR_BODY", "Mandate: other"), Map.of("mandate", "fix"))
                && error.contains("name different mandates"));
        String invalid;
        try {
            invalid = report(with(base, "SDLC_PR_BODY", "Mandate: ../x"), Map.of());
        } catch (UsageException e) {
            invalid = "a usage error: " + e.getMessage();
        }
        check("pr report: a declared id that is not an id is said in the report, with its labels: the pull request's text never stops the report",
                code == 0 && invalid.startsWith(ADVISORY + "\n\n" + UNTRUSTED) && invalid.contains("The pull request's text declares the mandate `../x`, which is not a valid id: ")
                        && !invalid.contains("### "));
        check("pr report: an id given with --mandate is validated", usage(base, Map.of("mandate", "../x")));
        check("pr report: --mandate needs an id", usage(base, Map.of("mandate", "true")));
        String none = report(base, Map.of());
        check("pr report: with no mandate declared it says so after the labels and stops, though the branch is named fix like a mandate",
                code == 0 && none.startsWith(ADVISORY + "\n") && none.contains(UNTRUSTED) && none.endsWith("\n" + NO_MANDATE + "\n") && !none.contains("### "));
        String prose = report(with(base, "SDLC_PR_BODY", "Mandate: fix, as agreed\nThe mandate: fix"), Map.of());
        check("pr report: a line that says more than the id declares nothing", code == 0 && prose.endsWith("\n" + NO_MANDATE + "\n"));
    }

    private static void mandates(Path repo) throws IOException {
        Map<String, String> base = Map.of("GITHUB_BASE_REF", "main");
        String ghost = report(base, Map.of("mandate", "ghost"));
        check("pr report: a mandate the pull request does not hold is one line, not a stack trace",
                code == 0 && ghost.contains("- `docs/mandates/ghost.json`: `is not in this pull request, nor on the base branch`") && !ghost.contains("### Evidence"));
        check("pr report: a mandate on neither side is labelled as that, not as one the pull request brings",
                ghost.contains("> - the mandate `ghost` is not on the base branch and not in the pull request, so nobody approved it\n") && !ghost.contains("brings it"));
        write(repo, "docs/mandates/fresh.json", Files.readString(repo.resolve("docs/mandates/fix.json")).replace("\"fix\"", "\"fresh\""));
        String original = Files.readString(repo.resolve("docs/mandates/fix.json"));
        write(repo, "docs/mandates/fix.json", original.replace("The fix is applied", "EDITED in the working tree").replace("\"src/**\"", "\"**\""));
        try {
            check("pr report: a mandate only in the working tree is not in the pull request", report(base, Map.of("mandate", "fresh")).contains("`is not in this pull request, nor on the base branch`"));
            String committed = report(base, Map.of("mandate", "fix"));
            check("pr report: the mandate is read as the pull request committed it, not from the working tree",
                    committed.contains("- intent: `The fix is applied`") && !committed.contains("EDITED") && committed.contains("**OUTSIDE**"));
        } finally {
            Files.delete(repo.resolve("docs/mandates/fresh.json"));
            write(repo, "docs/mandates/fix.json", original);
        }
        git(repo, "switch", "-q", "-c", "bad-mandates", "main");
        write(repo, "docs/mandates/bad.json", "{ \"mandate\": \"v0\", \"id\": \"bad\" ");
        Files.write(repo.resolve("docs/mandates/latin.json"), ("{\"mandate\":\"v0\",\"id\":\"latin\",\"intent\":\"café\",\"scope\":{\"paths\":[\"src/**\"]},"
                + "\"oracle\":{\"scenarios\":[\"" + KEEP + "\"]}}\n").getBytes(StandardCharsets.ISO_8859_1));
        boolean links = true;
        try {
            Files.createSymbolicLink(repo.resolve("docs/mandates/linked.json"), Path.of("latin.json"));
        } catch (UnsupportedOperationException | IOException e) {
            links = false;
            System.out.println("(the self test of a mandate that is a link was not run: this file system makes no link: " + e.getMessage() + ")");
        }
        commit(repo, "bad mandates");
        String bad = report(base, Map.of("mandate", "bad"));
        check("pr report: a mandate that is not valid is said in one line", code == 0 && bad.contains("- `docs/mandates/bad.json` as the pull request has it: `is not a valid mandate: the file is not valid JSON")
                && !bad.contains("### Evidence") && !bad.contains("Exception"));
        check("pr report: a mandate that is not UTF-8 is said in one line", report(base, Map.of("mandate", "latin")).contains("`is not UTF-8 text.`"));
        if (links) check("pr report: a mandate that is a link is said in one line", report(base, Map.of("mandate", "linked")).contains("`is a link. A mandate is a file of its own.`"));
        git(repo, "switch", "-q", "fix");
    }

    private static void evidence(Path repo, Path reports, Path away) throws IOException {
        Map<String, String> env = Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: fix");
        String none = report(env, Map.of());
        check("pr report: obligations 1 and 2 are read from git, with the rules of sdlc check --mandate",
                none.contains("- **satisfied** locked tests are the files the mandate names (1). Read from git.")
                        && none.contains("- **satisfied** build files and test configuration are unchanged. Read from git."));
        check("pr report: without --reports, obligations 3 and 4 are not run", none.contains("- **not run** scenarios found, ran and passed.\n  - no test reports were given (--reports)")
                && none.contains("- **not run** what must stay true passes before and after.\n"));
        check("pr report: a line not run says nothing of where a result came from, as none was read", !none.contains("**not run**") || none.lines()
                .filter(l -> l.startsWith("- **not run**")).noneMatch(l -> l.contains("candidate")));
        check("pr report: obligation 5 is not run, with the reason", none.contains("- **not run** the change's own tests fail before it and pass after it."
                + "\n  - it needs runs of the change's own tests before the change and after it, and this report runs nothing"));
        check("pr report: the approval is not checked, and nothing is said to be inside an approved mandate", none.contains("- approval: not checked in this report")
                && !none.contains("INSIDE") && !none.contains("AMENDED"));

        String passed = withReports(env, reports, Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", ""), "TEST-demo.KeepTest.xml", xml("demo.KeepTest", "holds", "")));
        check("pr report: a scenario that passed in the reports is satisfied by one run after the change",
                code == 0 && passed.contains("- **satisfied** scenarios found, ran and passed: 1 of 1, in the one run after the change that the reports hold. " + CANDIDATE)
                        && passed.contains("  - `" + FIX + "#fixes` passed"));
        check("pr report: a test that must stay true and passed after the change is unknown: the run before it is not made",
                passed.contains("- **unknown** what must stay true passes before and after: 1 of 1 pass after the change, and whether they passed before it is not known here. " + CANDIDATE)
                        && passed.contains("passed after the change; whether it passed before the change needs a run before it, which this report does not make"));
        check("pr report: the reports read are counted", passed.contains("### Test reports\n\n- `" + reports + "`: 2 report files read, 2 tests in them"));

        String failed = withReports(env, reports, Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", FAIL), "TEST-demo.KeepTest.xml", xml("demo.KeepTest", "holds", "")));
        check("pr report: a scenario that failed is violated, and the report is still written with exit code 0",
                code == 0 && failed.contains("- **violated** scenarios found, ran and passed: 0 of 1") && failed.contains("`" + FIX + "#fixes` failed: `fails: expected 2`"));
        String broke = withReports(env, reports, Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", ""), "TEST-demo.KeepTest.xml", xml("demo.KeepTest", "holds", FAIL)));
        check("pr report: a test that must stay true and failed after the change is violated",
                code == 0 && broke.contains("- **violated** what must stay true passes before and after: 0 of 1") && broke.contains("`" + KEEP + "`: failed (`holds`): `fails: expected 2` after the change"));
        String skipped = withReports(env, reports, Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", "<skipped/>")));
        check("pr report: a skipped scenario is unknown", skipped.contains("- **unknown** scenarios found, ran and passed: 0 of 1") && skipped.contains("`" + FIX + "#fixes` skipped"));
        String absent = withReports(env, reports, Map.of("TEST-demo.KeepTest.xml", xml("demo.KeepTest", "holds", "")));
        check("pr report: a scenario that is not in the reports is unknown", absent.contains("- **unknown** scenarios found, ran and passed: 0 of 1")
                && absent.contains("`" + FIX + "#fixes` is not in the test reports"));
        String other = withReports(env, reports, Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "another", "")));
        check("pr report: a scenario whose test is not among its file's reported tests is unknown", other.contains("- **unknown** scenarios found")
                && other.contains("`was not found among the tests that ran, or more than one test has that name`"));
        String malformed = withReports(env, reports, Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", ""), "TEST-broken.xml", "<testsuite><testcase name="));
        check("pr report: a report that is not XML is a line that it could not be read, and the others still count",
                code == 0 && malformed.contains("- `TEST-broken.xml`: could not be read (`not a JUnit XML report: TEST-broken.xml")
                        && malformed.contains("- **satisfied** scenarios found") && malformed.contains("1 entry of the reports folder could not be read (see Test reports): a result in it is not counted"));
        String doctype = withReports(env, reports, Map.of("TEST-demo.FixTest.xml", "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                + "<testsuite><testcase classname=\"demo.FixTest\" name=\"fixes\">&e;</testcase></testsuite>"));
        check("pr report: a report with a DOCTYPE is not read", doctype.contains("`TEST-demo.FixTest.xml`: could not be read") && doctype.contains("is not in the test reports"));

        Check.reportBounds(0, 100, 0);
        String large = withReports(env, reports, Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", "")));
        check("pr report: a report file over the bound is not read", large.contains("- `TEST-demo.FixTest.xml`: larger than 100 bytes, not read") && large.contains("is not in the test reports"));
        Check.reportBounds(1, 0, 0);
        String many = withReports(env, reports, Map.of("TEST-a.xml", xml("demo.FixTest", "fixes", ""), "TEST-b.xml", xml("demo.KeepTest", "holds", "")));
        check("pr report: report files over the bound of their number are not read", many.contains("- more than 1 report files: 1 was not opened") && many.contains("1 report file read"));
        Check.reportBounds(0, 0, 250);
        String total = withReports(env, reports, Map.of("TEST-a.xml", xml("demo.FixTest", "fixes", ""), "TEST-b.xml", xml("demo.KeepTest", "holds", "")));
        check("pr report: report files over the bound of their bytes together are not read", total.contains("together: `TEST-b.xml` and the rest were not read"));
        Check.reportBounds(0, 100, 250);
        Check.reportSizeHints(false);
        String x = "x".repeat(150);
        String refused = withReports(env, reports, Map.of("a.xml", x, "b.xml", x, "c.xml", x, "d.xml", x));
        Check.reportSizeHints(true);
        check("pr report: the bytes read of a file over its own bound count toward the bound of all files together, and each read stops at what is left of it",
                refused.contains("- `a.xml`: larger than 100 bytes, not read") && refused.contains("- `b.xml`: larger than 100 bytes, not read")
                        && refused.contains("- the report files are larger than 250 bytes together: `c.xml` and the rest were not read") && !refused.contains("`d.xml`"));
        Check.reportBounds(0, 100, 0);
        folder(reports, Map.of("TEST-big.xml", x, "TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", "")));
        Path big = reports.resolve("TEST-big.xml");
        if (big.toFile().setReadable(false, false) && !Files.isReadable(big)) {
            String unopened = report(env, Map.of("reports", reports.toString()));
            check("pr report: a report file whose size is over the bound is not opened", unopened.contains("- `TEST-big.xml`: larger than 100 bytes, not read")
                    && !unopened.contains("`TEST-big.xml`: could not be read"));
        } else {
            System.out.println("(the self test of a report file that is not opened was not run: a file without read permission can still be read here)");
        }
        big.toFile().setReadable(true, false);
        Check.reportBounds(0, 0, 0);

        Path out = away.resolve("TEST-out.xml");
        Files.writeString(out, xml("demo.FixTest", "fixes", FAIL));
        try {
            folder(reports, Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", "")));
            Files.createSymbolicLink(reports.resolve("TEST-away.xml"), out);
            Files.createSymbolicLink(reports.resolve("linked"), away);
            String linked = report(env, Map.of("reports", reports.toString()));
            check("pr report: no link in the reports folder is followed out of it", code == 0 && linked.contains("- `TEST-away.xml`: a link, not followed")
                    && linked.contains("- `linked`: a link, not followed") && linked.contains("- **satisfied** scenarios found") && !linked.contains("expected 2"));
            Path whole = away.resolve("reports-link");
            Files.createSymbolicLink(whole, reports);
            String folderLink = report(env, Map.of("reports", whole.toString()));
            check("pr report: a reports folder that is a link is not read", folderLink.contains(": the folder is a link, so it was not read") && folderLink.contains("0 report files read"));
            Files.delete(whole);
        } catch (UnsupportedOperationException | IOException e) {
            System.out.println("pr report: the self tests of links in the reports folder were not run: this file system makes no link: " + e.getMessage());
        }
        String missing = report(env, Map.of("reports", reports.resolve("nothing-here").toString()));
        check("pr report: a reports folder that is not there is said, and the scenarios are unknown", code == 0 && missing.contains("nothing-here`: there is no such folder")
                && missing.contains("- **unknown** scenarios found"));

        git(repo, "switch", "-q", "-c", "build-changed", "fix");
        write(repo, "pom.xml", "<project><!-- changed --></project>\n");
        commit(repo, "a changed build");
        String built = withReports(env, reports, Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", "")));
        check("pr report: with the build changed, obligation 2 is violated and 3 and 4 are unknown, whatever the reports say",
                built.contains("- **violated** build files and test configuration are unchanged") && built.contains("- **unknown** scenarios found, ran and passed. " + CANDIDATE
                        + "\n  - the build changed, so no test result of this run can be relied on") && built.contains("- **unknown** what must stay true passes before and after."));
        git(repo, "switch", "-q", "fix");
    }

    // A locked test, a test that must stay true or a scenario's file replaced by an entry that is not a file but carries the file's blob id: a link
    // whose target text is the test's bytes, or a submodule entry named by that id. Neither is the file, and neither can run.
    private static void entries(Path repo, Path reports) throws IOException {
        Map<String, String> env = Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: fix");
        String keep = Proc.run(repo, "git", "rev-parse", "fix:" + KEEP).out().strip();
        String fix = Proc.run(repo, "git", "rev-parse", "fix:" + FIX).out().strip();
        Map<String, String> passed = Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", ""), "TEST-demo.KeepTest.xml", xml("demo.KeepTest", "holds", ""));
        try {
            String honest = withReports(env, reports, passed);
            check("pr report: the honest pull request's locked test is the file the mandate names",
                    honest.contains("- **satisfied** locked tests are the files the mandate names (1). Read from git."));

            entryHead(repo, KEEP, "120000", keep);
            String link = withReports(env, reports, passed);
            check("pr report: a locked test replaced by a link with its blob id violates obligation 1, which says it is a link",
                    code == 0 && link.contains("- **violated** locked tests are the files the mandate names (1). Read from git.\n  - `" + KEEP + " is a link, not a file`"));
            check("pr report: a test that must stay true replaced by a link is a changed link: obligation 2 is unknown, and the test runs are not relied on, whatever "
                    + "the reports say", link.contains("- **unknown** build files and test configuration are unchanged") && link.contains("links the change adds, edits, "
                    + "deletes or moves: " + KEEP + " (") && link.contains(MAY_HAVE) && !link.contains("passed after the change;"));

            entryHead(repo, KEEP, "160000", keep);
            String gitlink = withReports(env, reports, passed);
            check("pr report: a locked test replaced by a submodule entry named by its blob id violates obligation 1, which says what it is",
                    code == 0 && gitlink.contains("- **violated** locked tests are the files the mandate names (1). Read from git.\n  - `" + KEEP + " is a submodule entry, not a file`"));

            entryHead(repo, KEEP, "100755", keep);
            String executable = withReports(env, reports, passed);
            check("pr report: a locked test made executable is still the file the mandate names: its bytes are the same",
                    executable.contains("- **satisfied** locked tests are the files the mandate names (1). Read from git."));

            entryHead(repo, KEEP, null, null);
            String gone = withReports(env, reports, passed);
            check("pr report: a locked test deleted violates obligation 1", gone.contains("  - `" + KEEP + " is gone`"));

            entryHead(repo, FIX, "120000", fix);
            String scenario = withReports(env, reports, passed);
            check("pr report: a scenario's file replaced by a link gets no result from the reports: it is a changed link",
                    scenario.contains("links the change adds, edits, deletes or moves: " + FIX + " (") && scenario.contains(MAY_HAVE) && !scenario.contains("#fixes` passed"));

            // a base that has the mandate, and a pull request whose copy of it is a link with the same blob id
            git(repo, "update-ref", "refs/remotes/origin/with-mandate", "fix");
            entryHead(repo, "docs/mandates/fix.json", "120000", Proc.run(repo, "git", "rev-parse", "fix:docs/mandates/fix.json").out().strip());
            String copy = report(Map.of("GITHUB_BASE_REF", "with-mandate", "SDLC_PR_BODY", "Mandate: fix"), Map.of());
            check("pr report: a pull request whose copy of the mandate is a link with the base's blob id has the base's mandate, and the label says it is a link",
                    copy.contains("- the pull request has a link here, not a file; the base branch's is used")
                            && copy.contains("> - the pull request's copy of the mandate `fix` is a link, not a file: the report uses the base branch's"));
        } finally {
            git(repo, "symbolic-ref", "HEAD", "refs/heads/fix");
            git(repo, "update-ref", "-d", "refs/remotes/origin/with-mandate");
        }
    }

    // HEAD detached at a commit on fix whose tree has one entry set by mode and id, or taken out where mode is null; the working tree and the index
    // are not touched, as the report reads git objects only.
    private static void entryHead(Path repo, String path, String mode, String id) throws IOException {
        Path index = Files.createTempFile("sdlc-prreport-index", "");
        Files.delete(index);
        try {
            Map<String, String> env = Map.of("GIT_INDEX_FILE", index.toString());
            List<List<String>> steps = new ArrayList<>(List.of(List.of("git", "read-tree", "fix"), mode == null ? List.of("git", "update-index", "--force-remove", "--", path)
                    : List.of("git", "update-index", "--add", "--cacheinfo", mode + "," + id + "," + path)));
            for (List<String> step : steps) {
                Proc p = Proc.runWithEnv(repo, env, null, 60, step.toArray(new String[0]));
                if (!p.ok()) throw new IllegalStateException(String.join(" ", step) + ": " + p.err());
            }
            Proc tree = Proc.runWithEnv(repo, env, null, 60, "git", "write-tree");
            Proc made = Proc.run(repo, "git", "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "commit-tree", tree.out().strip(), "-p", "fix", "-m", "one entry");
            if (!tree.ok() || !made.ok()) throw new IllegalStateException("git write-tree or commit-tree: " + tree.err() + made.err());
            git(repo, "update-ref", "--no-deref", "HEAD", made.out().strip());
        } finally {
            Files.deleteIfExists(index);
        }
    }

    // Only git runs, and only commands that read: no runner, no build, no script of the checkout (mvnw would leave a file behind).
    private static void runsNothing(Path repo, Path reports, Path away) throws IOException {
        List<List<String>> started = new ArrayList<>();
        Proc.watch(cmd -> {
            synchronized (started) {
                started.add(cmd);
            }
        });
        String r;
        try {
            r = withReports(Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: fix"), reports,
                    Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", "fixes", FAIL), "TEST-demo.KeepTest.xml", xml("demo.KeepTest", "holds", "")));
        } finally {
            Proc.watch(null);
        }
        Set<String> reads = Set.of("rev-parse", "merge-base", "ls-tree", "show", "cat-file", "diff", "grep", "hash-object");
        List<List<String>> others = started.stream().filter(c -> c.size() < 2 || !c.get(0).equals("git") || !reads.contains(c.get(1))).toList();
        check("pr report: it starts no program but git, and git only to read", code == 0 && r.contains("- **violated** scenarios") && !started.isEmpty() && others.isEmpty());
        if (!others.isEmpty()) System.out.println("    started: " + others);
        check("pr report: no script of the checkout ran", !Files.exists(away.resolve("mvnw-ran")));
    }

    private static void labels(Path repo) throws IOException {
        Map<String, String> env = Map.of("GITHUB_BASE_REF", "main");
        for (String path : List.of(".github/workflows/ci.yml", ".github/actions/setup/action.yml", "Jenkinsfile", "ci/release/Jenkinsfile.nightly", ".agent/sdlc.yml", ".agent/org.yml", "docs/mandates/notes.md")) {
            git(repo, "switch", "-q", "-c", "touch-" + path.replaceAll("[^A-Za-z0-9]", "-"), "main");
            write(repo, path, "changed: true\n");
            commit(repo, "touch one file");
            String r = report(env, Map.of());
            check("pr report: a change of " + path + " makes the report not trustworthy for the pull request, the label second after the advisory one",
                    code == 0 && r.startsWith(ADVISORY + "\n\n" + UNTRUSTED) && r.contains(">   - `" + path + "`\n") && r.endsWith(NO_MANDATE + "\n"));
        }
        git(repo, "switch", "-q", "-c", "touch-code", "main");
        write(repo, "src/main/java/demo/Other.java", "package demo;\nclass Other {}\n");
        write(repo, "docs/workflows.md", "the workflows\n");
        commit(repo, "touch code");
        String plain = report(env, Map.of());
        check("pr report: a change of other files has the advisory label alone", code == 0 && plain.equals(ADVISORY + "\n\n" + NO_MANDATE + "\n"));
        git(repo, "switch", "-q", "fix");
        tool(repo);
        ignoredSubmodules(repo);
        crowded(repo);
        gitlinks(repo);
    }

    // A submodule entry anywhere that the change adds, moves to another commit, removes, or turns into or out of a file or folder: the files of the
    // submodule are not in the pull request, and a team member who updates submodules gets them, settings and skills of the agents among them.
    private static void gitlinks(Path repo) throws IOException {
        String main = Proc.run(repo, "git", "rev-parse", "main").out().strip(), fix = Proc.run(repo, "git", "rev-parse", "fix").out().strip();
        String blob = Proc.runWithInput(repo, "notes\n", 30, "git", "hash-object", "-w", "--stdin").out().strip();
        String sub = "[submodule \"b\"]\n\tpath = services/b\n\turl = https://example.com/lib.git\n";
        String modules = Proc.runWithInput(repo, sub, 30, "git", "hash-object", "-w", "--stdin").out().strip();
        String ignored = Proc.runWithInput(repo, sub + "\tignore = all\n", 30, "git", "hash-object", "-w", "--stdin").out().strip();
        String base = commitOf(repo, main, new String[][] {{"vendor/kit", "160000", main}, {"services/c", "100644", blob}, {"services/d/notes.md", "100644", blob}});
        git(repo, "update-ref", "refs/remotes/origin/sub-base", base);
        Map<String, String> onMain = Map.of("GITHUB_BASE_REF", "main"), onBase = Map.of("GITHUB_BASE_REF", "sub-base");
        try {
            for (Object[] c : new Object[][] {
                    {"a submodule added at an ordinary folder", main, onMain, new String[][] {{".gitmodules", "100644", modules}, {"services/b", "160000", fix}}, "services/b"},
                    {"a submodule added that .gitmodules says to ignore", main, onMain, new String[][] {{".gitmodules", "100644", ignored}, {"services/b", "160000", fix}},
                            "services/b"},
                    {"a submodule moved to another commit", base, onBase, new String[][] {{"vendor/kit", "160000", fix}}, "vendor/kit"},
                    {"a submodule removed", base, onBase, new String[][] {{"vendor/kit"}}, "vendor/kit"},
                    {"a submodule turned into a folder", base, onBase, new String[][] {{"vendor/kit"}, {"vendor/kit/notes.md", "100644", blob}}, "vendor/kit"},
                    {"a file turned into a submodule", base, onBase, new String[][] {{"services/c", "160000", fix}}, "services/c"},
                    {"a folder turned into a submodule", base, onBase, new String[][] {{"services/d/notes.md"}, {"services/d", "160000", fix}}, "services/d"}}) {
                git(repo, "update-ref", "--no-deref", "HEAD", commitOf(repo, (String) c[1], (String[][]) c[3]));
                @SuppressWarnings("unchecked")
                String r = report((Map<String, String>) c[2], Map.of());
                check("pr report: " + c[0] + " is named, with the reason that the report cannot read its files",
                        code == 0 && r.equals(ADVISORY + "\n\n" + UNTRUSTED + "\n" + SUBMODULE + "\n>   - `" + c[4] + "`\n\n" + NO_MANDATE + "\n"));
            }

            // nothing of the kind: .gitmodules alone, and a plain folder where the submodule would be
            git(repo, "update-ref", "--no-deref", "HEAD", commitOf(repo, main, new String[][] {{".gitmodules", "100644", modules}, {"services/b/notes.md", "100644", blob}}));
            String plain = report(onMain, Map.of());
            check("pr report: a change of .gitmodules alone, and a plain folder where it names a submodule, have the advisory label alone",
                    code == 0 && plain.equals(ADVISORY + "\n\n" + NO_MANDATE + "\n"));

            // a submodule entry at a path of the tool is named there, and not twice
            git(repo, "update-ref", "--no-deref", "HEAD", commitOf(repo, main, new String[][] {{"services/a/.claude", "160000", fix}, {"services/b", "160000", fix}}));
            String both = report(onMain, Map.of());
            check("pr report: a submodule entry at a path of the tool is named under the tool, not again under the submodules",
                    code == 0 && both.equals(ADVISORY + "\n\n" + UNTRUSTED + "\n" + TOOL + "\n>   - `services/a/.claude`\n" + SUBMODULE + "\n>   - `services/b`\n\n" + NO_MANDATE + "\n"));

            String[][] many = new String[52][];
            for (int i = 0; i < 52; i++) many[i] = new String[] {"vendor/m" + String.format("%02d", i), "160000", fix};
            git(repo, "update-ref", "--no-deref", "HEAD", commitOf(repo, main, many));
            String crowd = report(onMain, Map.of());
            check("pr report: of 52 submodules added the label lists 50 and says how many more there are",
                    code == 0 && crowd.contains(SUBMODULE + "\n>   - `vendor/m00`\n") && crowd.contains(">   - `vendor/m49`\n>   - and 2 more\n\n" + NO_MANDATE) && !crowd.contains("`vendor/m50`"));
        } finally {
            git(repo, "symbolic-ref", "HEAD", "refs/heads/fix");
            git(repo, "update-ref", "-d", "refs/remotes/origin/sub-base");
        }
    }

    // A commit on the given parent whose tree has the entries set by path, mode and id, or taken out where only the path is given; the working
    // tree and the index are not touched.
    private static String commitOf(Path repo, String parent, String[][] entries) throws IOException {
        Path index = Files.createTempFile("sdlc-prreport-index", "");
        Files.delete(index);
        try {
            Map<String, String> env = Map.of("GIT_INDEX_FILE", index.toString());
            List<List<String>> steps = new ArrayList<>();
            steps.add(List.of("git", "read-tree", parent));
            for (String[] e : entries) {
                steps.add(e.length == 1 ? List.of("git", "update-index", "--force-remove", "--", e[0]) : List.of("git", "update-index", "--add", "--cacheinfo", e[1] + "," + e[2] + "," + e[0]));
            }
            for (List<String> step : steps) {
                Proc p = Proc.runWithEnv(repo, env, null, 60, step.toArray(new String[0]));
                if (!p.ok()) throw new IllegalStateException(String.join(" ", step) + ": " + p.err());
            }
            Proc tree = Proc.runWithEnv(repo, env, null, 60, "git", "write-tree");
            Proc made = Proc.run(repo, "git", "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "commit-tree", tree.out().strip(), "-p", parent, "-m", "entries");
            if (!tree.ok() || !made.ok()) throw new IllegalStateException("git write-tree or commit-tree: " + tree.err() + made.err());
            return made.out().strip();
        } finally {
            Files.deleteIfExists(index);
        }
    }

    // A submodule entry that the pull request's own .gitmodules, or the checkout's git settings, tell git to ignore is a changed file all the same:
    // named by the label where it is the tool or steers the report, and OUTSIDE where the mandate does not cover it.
    private static void ignoredSubmodules(Path repo) throws IOException {
        Map<String, String> env = Map.of("GITHUB_BASE_REF", "main");
        String build = ADVISORY + "\n\n" + UNTRUSTED + "\n" + TOOL + "\n>   - `.agent/.build`\n\n" + NO_MANDATE + "\n";
        try {
            submodules(repo, "sub-tool", "main", ".agent/.build");
            String r = report(env, Map.of());
            check("pr report: a submodule entry at .agent/.build that .gitmodules says to ignore is named as the tool", code == 0 && r.equals(build));
            // the same, where only the checkout's git settings say to ignore it
            write(repo, ".gitmodules", "[submodule \".agent/.build\"]\n\tpath = .agent/.build\n\turl = ./elsewhere\n");
            git(repo, "config", "diff.ignoreSubmodules", "all");
            git(repo, "config", "submodule..agent/.build.ignore", "all");
            String set = report(env, Map.of());
            check("pr report: so it is where the checkout's git settings say to ignore submodules", code == 0 && set.equals(build));
            git(repo, "config", "--unset", "diff.ignoreSubmodules");
            git(repo, "config", "--unset", "submodule..agent/.build.ignore");
            git(repo, "checkout", "-q", "--", ".gitmodules");

            submodules(repo, "sub-actions", "main", ".github/actions/setup");
            String actions = report(env, Map.of());
            check("pr report: a submodule entry at .github/actions/setup that .gitmodules says to ignore is named as steering the report",
                    code == 0 && actions.equals(ADVISORY + "\n\n" + UNTRUSTED + "\n" + STEERING + "\n>   - `.github/actions/setup`\n\n" + NO_MANDATE + "\n"));

            submodules(repo, "sub-scope", "fix", "vendor/lib");
            String scope = report(Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: fix"), Map.of());
            check("pr report: a submodule entry outside the mandate's scope that .gitmodules says to ignore is OUTSIDE",
                    code == 0 && scope.contains("**OUTSIDE**: 3 changed files are not covered by the mandate:\n\n- `.agent/sdlc.yml`\n- `.gitmodules`\n- `vendor/lib`\n")
                            && scope.contains("- changed: 6 files"));
        } finally {
            Proc.run(repo, "git", "config", "--unset", "diff.ignoreSubmodules");
            Proc.run(repo, "git", "config", "--unset", "submodule..agent/.build.ignore");
            Proc.run(repo, "git", "checkout", "-q", "--", ".gitmodules");
            git(repo, "switch", "-q", "fix");
        }
    }

    // A branch from the given one with one commit: a .gitmodules that says to ignore each path, and a submodule entry at each path.
    private static void submodules(Path repo, String branch, String from, String... paths) throws IOException {
        git(repo, "switch", "-q", "-c", branch, from);
        String id = Proc.run(repo, "git", "rev-parse", "main").out().strip();
        StringBuilder modules = new StringBuilder();
        for (String p : paths) modules.append("[submodule \"").append(p).append("\"]\n\tpath = ").append(p).append("\n\turl = ./elsewhere\n\tignore = all\n");
        write(repo, ".gitmodules", modules.toString());
        git(repo, "add", "--", ".gitmodules");
        for (String p : paths) git(repo, "update-index", "--add", "--cacheinfo", "160000," + id + "," + p);
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "vendor");
    }

    // A pull request that changes more files of the first reason than the label shows, and one of the tool: each list stops at 50 lines and says
    // how many more there are, so that the second reason stays near the top of the report.
    private static void crowded(Path repo) throws IOException {
        git(repo, "switch", "-q", "-c", "crowded", "main");
        try {
            for (int i = 0; i < 52; i++) add(repo, ".github/actions/pad/" + String.format("%02d", i) + ".yml");
            add(repo, ".agent/bin/sdlc");
            commit(repo, "many actions, and the launcher");
            String r = report(Map.of("GITHUB_BASE_REF", "main"), Map.of());
            String head = ADVISORY + "\n\n" + UNTRUSTED + "\n" + STEERING + "\n>   - `.github/actions/pad/00.yml`\n";
            check("pr report: the first reason lists 50 of its 52 files and says how many more there are, and the second reason follows with its file",
                    code == 0 && r.startsWith(head) && r.contains(">   - `.github/actions/pad/49.yml`\n>   - and 2 more\n" + TOOL + "\n>   - `.agent/bin/sdlc`\n\n" + NO_MANDATE)
                            && !r.contains("pad/50.yml"));

            // exactly 50 of the first reason, and 52 of the second
            git(repo, "switch", "-q", "-c", "crowded-tool", "main");
            for (int i = 0; i < 50; i++) add(repo, ".github/actions/pad/" + String.format("%02d", i) + ".yml");
            for (int i = 0; i < 52; i++) add(repo, ".agent/pad/" + String.format("%02d", i));
            commit(repo, "50 actions, 52 files of the tool");
            String both = report(Map.of("GITHUB_BASE_REF", "main"), Map.of());
            check("pr report: a reason with exactly 50 files lists them all and says no more",
                    code == 0 && both.contains(">   - `.github/actions/pad/49.yml`\n" + TOOL + "\n") && !both.contains(">   - and 0 more"));
            check("pr report: the second reason lists 50 of its 52 files too, and says how many more there are",
                    both.contains(">   - `.agent/pad/49`\n>   - and 2 more\n\n" + NO_MANDATE) && !both.contains("`.agent/pad/50`"));
        } finally {
            git(repo, "switch", "-q", "fix");
        }
    }

    // The tool in the checkout, its hooks and the files that set the hooks up: the report runs none of them, and says that the change touches them.
    private static void tool(Path repo) throws IOException {
        Map<String, String> env = Map.of("GITHUB_BASE_REF", "main");
        for (String path : List.of(".agent/Sdlc.java", ".agent/src/sdlc/Main.java", ".agent/bin/sdlc", ".agent/.build/sdlc/Main.class", ".agent/local.env", ".agent/attack.sh",
                ".agent/local.env.example", ".githooks/pre-commit", ".github/hooks/guardrails.json", ".claude/settings.json", ".claude/settings.local.json", ".codex/hooks.json",
                ".vscode/settings.json", ".github/skills/code-review/SKILL.md", ".claude/skills/code-review/SKILL.md", ".agents/skills/code-review/SKILL.md", ".claude/commands/review.md",
                ".github/prompts/review.prompt.md", ".github/agents/reviewer.agent.md", ".mcp.json", ".codex/config.toml", ".codex/agents/reviewer.toml",
                "services/a/.claude/skills/notes/SKILL.md", "services/a/.claude/commands/x.md", "services/a/.claude/settings.json", "services/a/.claude/settings.local.json",
                "services/a/.agents/skills/notes/SKILL.md", "services/a/.codex/config.toml", "services/a/.mcp.json", ".agent/templates/.claude/skills/x/SKILL.md",
                ".agent/templates/.mcp.json", ".agent/templates/.codex/config.toml")) {
            git(repo, "switch", "-q", "-c", "tool-" + path.replaceAll("[^A-Za-z0-9]", "-"), "main");
            add(repo, path);
            commit(repo, "touch one file");
            String r = report(env, Map.of());
            check("pr report: a change of " + path + " gets the label, which says that it is the tool or its hooks, not run here and run by the team after a merge",
                    code == 0 && r.equals(ADVISORY + "\n\n" + UNTRUSTED + "\n" + TOOL + "\n>   - `" + path + "`\n\n" + NO_MANDATE + "\n"));
        }
        for (String path : List.of(".agent/templates/lld.md", ".agent/templates/design.md", ".agent/README.md", ".agent/kit.version")) {
            git(repo, "switch", "-q", "-c", "text-" + path.replaceAll("[^A-Za-z0-9]", "-"), "main");
            add(repo, path);
            commit(repo, "touch one file");
            String r = report(env, Map.of());
            check("pr report: a change of " + path + ", which nothing runs and no hook reads, has the advisory label alone", code == 0 && r.equals(ADVISORY + "\n\n" + NO_MANDATE + "\n"));
        }
        git(repo, "switch", "-q", "-c", "text-others", "main");
        for (String path : List.of("AGENTS.md", "CLAUDE.md", ".github/copilot-instructions.md", ".github/instructions/java.instructions.md", ".github/CODEOWNERS",
                ".claude/agents/reviewer.md", ".vscode/extensions.json", ".vscode/mcp.json", ".vscode/tasks.json",
                ".gitattributes", ".gitignore", "gradlew", ".mvn/wrapper/maven-wrapper.properties", "agent/Sdlc.java", "services/a/.agent/Sdlc.java", "services/a/.githooks/pre-commit",
                "services/a/.github/skills/x/SKILL.md", "services/a/.vscode/settings.json", ".github/skills.md", ".claude/commands.md", "services/a/claude/skills/x",
                "services/.claudex/skills/x", "docs/.mcp.json.md", "x.codex/config.toml", "services/a/.claude/agents/x.md")) {
            add(repo, path);
        }
        commit(repo, "touch what an agent reads, and files that only look like the tool");
        String others = report(env, Map.of());
        check("pr report: instructions for agents, the build's wrappers, and a folder named like the tool's below the root have the advisory label alone",
                code == 0 && others.equals(ADVISORY + "\n\n" + NO_MANDATE + "\n"));
        git(repo, "switch", "-q", "fix");

        // the pull request of the branch fix, which changes the rules and brings a mandate, and one entry more: written in another case, a link, a
        // submodule entry, or one of them where a folder of the tool is
        String blob = Proc.run(repo, "git", "rev-parse", "fix:" + KEEP).out().strip();
        String rules = STEERING + "\n>   - `.agent/sdlc.yml`\n>   - `docs/mandates/fix.json`\n";
        try {
            for (String[] entry : new String[][] {{".Agent/Sdlc.java", "100644", "a file whose name differs in case"}, {".GITHOOKS/pre-push", "100755", "a hook whose folder differs in case"},
                    {".agent/Sdlc.java", "120000", "a link"}, {".agent/src", "160000", "a submodule entry where the tool's sources are"}, {".githooks", "120000", "a link where the hooks are"},
                    {".claude", "120000", "a link where the folder of the hooks' settings is"}, {"Services/A/.Claude/Skills/notes/SKILL.md", "100644",
                    "a skill below the root whose name differs in case"}, {"services/a/.claude", "120000", "a link where a folder of Claude Code below the root is"},
                    {"services/a/.mcp.json", "160000", "a submodule entry where the MCP servers below the root are"}}) {
                entryHead(repo, entry[0], entry[1], blob);
                String r = report(env, Map.of());
                check("pr report: " + entry[2] + " (" + entry[0] + ") is named as the tool, after the files that steer the report",
                        code == 0 && r.equals(ADVISORY + "\n\n" + UNTRUSTED + "\n" + rules + TOOL + "\n>   - `" + entry[0] + "`\n\n" + NO_MANDATE + "\n"));
            }
        } finally {
            git(repo, "symbolic-ref", "HEAD", "refs/heads/fix");
        }

        // a base that has the tool: a pull request that deletes a file of it, or moves one away from it or onto it
        git(repo, "switch", "-q", "-c", "tooled", "main");
        for (String path : List.of(".agent/Sdlc.java", ".agent/bin/sdlc", ".githooks/pre-commit", "scripts/run.sh")) add(repo, path);
        commit(repo, "a base with the tool");
        git(repo, "update-ref", "refs/remotes/origin/tooled", "tooled");
        Map<String, String> tooled = Map.of("GITHUB_BASE_REF", "tooled");
        try {
            for (String[] move : new String[][] {{".agent/Sdlc.java", null, ".agent/Sdlc.java", "deletes a file of the tool"}, {".agent/bin/sdlc", "tools/sdlc", ".agent/bin/sdlc", "moves the launcher away"},
                    {"scripts/run.sh", ".githooks/pre-push", ".githooks/pre-push", "moves a script onto a hook"}}) {
                git(repo, "switch", "-q", "-c", "moved-" + move[0].replaceAll("[^A-Za-z0-9]", "-"), "tooled");
                if (move[1] == null) git(repo, "rm", "-q", "--", move[0]);
                else {
                    sdlc.util.Fs.makeParent(repo.resolve(move[1]));
                    git(repo, "mv", "--", move[0], move[1]);
                }
                commit(repo, "one move");
                String r = report(tooled, Map.of());
                check("pr report: a pull request that " + move[3] + " gets the label, which names " + move[2] + " alone",
                        code == 0 && r.equals(ADVISORY + "\n\n" + UNTRUSTED + "\n" + TOOL + "\n>   - `" + move[2] + "`\n\n" + NO_MANDATE + "\n"));
            }
        } finally {
            git(repo, "update-ref", "-d", "refs/remotes/origin/tooled");
            git(repo, "switch", "-q", "fix");
        }
    }

    // Names from the change and from the reports cannot make a line, a heading or a list item of the report.
    private static void forged(Path repo, Path reports) throws IOException {
        git(repo, "switch", "-q", "-c", "forged", "fix");
        write(repo, "docs/mandates/md.json", "{\"mandate\":\"v0\",\"id\":\"md\",\"intent\":\"**bold** # Forged intent\",\"scope\":{\"paths\":[\"src/**\"]},"
                + "\"oracle\":{\"scenarios\":[\"" + FIX + "\"]}}\n");
        boolean named = true;
        try {
            write(repo, "notes/a\n# Forged file.md", "x\n");
        } catch (IOException | java.nio.file.InvalidPathException e) {
            named = false;
            System.out.println("(the self test of a file name with a line break was not run: this file system refuses it: " + e.getMessage() + ")");
        }
        commit(repo, "forged names");
        String evil = "evil&#10;# Forged heading&#10;- [x] approved ``tick``";
        String r = withReports(Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: md"), reports,
                Map.of("TEST-demo.FixTest.xml", xml("demo.FixTest", evil, "<failure type=\"java.lang.AssertionError\" message=\"one&#10;## Forged two&#13;### Forged three\"/>")));
        boolean clean = r.lines().noneMatch(l -> l.contains("Forged") && !l.startsWith("  - ") && !l.startsWith("- ") && !l.startsWith("> - ") && !l.startsWith(">   - "))
                && r.lines().noneMatch(l -> l.startsWith("# ") || l.startsWith("- [x]"));
        check("pr report: a test name and a failure message with line breaks and Markdown stay inside one line, in a code span",
                code == 0 && clean && r.contains("failed (``` evil?# Forged heading?- [x] approved ``tick`` ```): `fails: one ## Forged two ### Forged three`"));
        check("pr report: so does the mandate's own text", r.contains("- intent: `**bold** # Forged intent`"));
        if (named) {
            check("pr report: and a changed file's name", r.contains("- `notes/a?# Forged file.md`") && r.lines().noneMatch(l -> l.startsWith("# Forged")));
        }
        git(repo, "switch", "-q", "fix");
    }

    // A self approval on this machine is not an approval in a pull request: sdlc check --mandate says INSIDE, the report does not.
    private static void approval(Path repo) throws IOException {
        git(repo, "switch", "-q", "-c", "approved", "main");
        write(repo, "docs/mandates/ok.json", "{\"mandate\":\"v0\",\"id\":\"ok\",\"intent\":\"One thing\",\"scope\":{\"paths\":[\"src/**\"]},"
                + "\"oracle\":{\"scenarios\":[\"" + KEEP + "\"]}}\n");
        write(repo, "src/main/java/demo/Prod.java", "package demo;\nclass Prod { int v() { return 3; } }\n");
        ArrayDeque<String> answers = new ArrayDeque<>(List.of("it breaks", "1", "ok"));
        int approved = MandateCli.approve(repo, "ok", q -> answers.poll(), new PrintStream(new ByteArrayOutputStream(), false, StandardCharsets.UTF_8));
        commit(repo, "approved mandate");
        Map<String, String> env = Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: ok");
        Trusted.env = env::get;
        String local = capture(() -> Check.run(Map.of("mandate", "ok", "no-run", "true")));
        String r = report(env, Map.of());
        check("pr report: the scope holds for the files, and a self approval on this machine is not checked, though sdlc check --mandate counts it",
                approved == 0 && local.contains("Scope     INSIDE") && code == 0 && r.contains("Every changed file is inside the mandate's scope.paths")
                        && r.contains("- approval: not checked in this report") && !r.contains("INSIDE") && !r.contains("approved by"));
        git(repo, "switch", "-q", "fix");
    }

    // A path inside the checkout that passes through a link below its root is refused, for --out and --reports alike; outside it the path is the CI's.
    private static void paths(Path repo, Path reports, Path away) throws IOException {
        Map<String, String> env = Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: fix");
        Path inside = repo.resolve("outlink"), mine = away.resolve("ci-link");
        try {
            Files.createSymbolicLink(inside, away);
            Files.createSymbolicLink(mine, reports);
        } catch (UnsupportedOperationException | IOException e) {
            System.out.println("(the self tests of paths through links were not run: this file system makes no link: " + e.getMessage() + ")");
            return;
        }
        try {
            check("pr report: --out through a folder that is a link inside the checkout is refused, and nothing is written behind it",
                    usage(env, Map.of("out", inside.resolve("report.md").toString())) && error.contains("`outlink`, a link inside the checkout") && !Files.exists(away.resolve("report.md")));
            check("pr report: --out may not go up with .. inside the checkout", usage(env, Map.of("out", repo.resolve("src/../../escaped.md").toString()))
                    && error.contains("goes up with .. inside the checkout"));
            String ci = report(env, Map.of("out", mine.resolve("report.md").toString()));
            check("pr report: --out through a link outside the checkout is the CI's own path, and is written", code == 0 && Files.isRegularFile(reports.resolve("report.md"))
                    && ci.contains("the report is in"));
            Files.delete(reports.resolve("report.md"));
            Files.writeString(away.resolve("TEST-behind.xml"), xml("demo.FixTest", "fixes", ""), StandardCharsets.UTF_8);
            String none = "0 report files read, 0 tests in them";
            String linked = report(env, Map.of("reports", inside.toString()));
            check("pr report: --reports through a link inside the checkout is not read", code == 0 && linked.contains("outlink`: the folder is a link, so it was not read")
                    && linked.contains(none) && linked.contains("- **unknown** scenarios found"));
            // Windows reads outlink\sub\.. as outlink, the link itself; elsewhere it is a folder below the link: refused either way, with nothing read
            String below = report(env, Map.of("reports", repo.resolve("outlink/sub/..").toString()));
            check("pr report: nor a folder below such a link", code == 0 && (below.contains("a link inside the checkout, so it was not read")
                    || below.contains(": the folder is a link, so it was not read")) && below.contains(none) && below.contains("- **unknown** scenarios found"));
            String file = report(env, Map.of("reports", repo.resolve("pom.xml").toString()));
            check("pr report: --reports that names a file says it is not a folder", code == 0 && file.contains("pom.xml`: a file, not a folder, so it was not read"));
        } finally {
            Files.deleteIfExists(inside);
            Files.deleteIfExists(mine);
            Files.deleteIfExists(away.resolve("TEST-behind.xml"));
        }
        Check.reportBounds(3, 0, 0);
        Map<String, String> many = new LinkedHashMap<>();
        for (int i = 1; i <= 4; i++) many.put("b" + i + ".xml", "x");
        many.put("z.xml", xml("demo.FixTest", "fixes", ""));
        String counted = withReports(env, reports, many);
        check("pr report: the bound of report files counts every file opened, read or not", counted.contains("- more than 3 report files: 2 were not opened")
                && counted.contains("0 report files read") && counted.contains("`b3.xml`: could not be read") && !counted.contains("`b4.xml`") && counted.contains("is not in the test reports"));
        Check.reportBounds(0, 0, 0);
        Map<String, String> broken = new LinkedHashMap<>();
        for (int i = 10; i < 70; i++) broken.put("b" + i + ".xml", "x");
        String shown = withReports(env, reports, broken);
        check("pr report: at most 50 lines of what could not be read, then how many more", shown.lines().filter(l -> l.contains(": could not be read (")).count() == 50
                && shown.contains("- and 10 more that could not be read") && shown.contains("60 entries of the reports folder could not be read"));
    }

    // The mandate is read at the tip of the base branch; the pull request's own copy only where the base branch has none, and then it is labelled.
    private static void stale(Path repo) throws IOException {
        String wide = "{\"mandate\":\"v0\",\"id\":\"st\",\"intent\":\"wide\",\"scope\":{\"paths\":[\"**\"]},\"oracle\":{\"scenarios\":[\"" + KEEP + "\"]}}\n";
        git(repo, "switch", "-q", "-c", "stale-main", "main");
        write(repo, "docs/mandates/st.json", wide);
        commit(repo, "a wide mandate");
        git(repo, "switch", "-q", "-c", "stale-pr");
        write(repo, "other/x.txt", "x\n");
        commit(repo, "outside src");
        git(repo, "switch", "-q", "stale-main");
        write(repo, "docs/mandates/st.json", wide.replace("wide", "narrowed").replace("[\"**\"]", "[\"src/**\"]"));
        commit(repo, "the mandate narrowed");
        git(repo, "update-ref", "refs/remotes/origin/stale", "stale-main");
        git(repo, "switch", "-q", "stale-pr");
        Map<String, String> env = Map.of("GITHUB_BASE_REF", "stale", "SDLC_PR_BODY", "Mandate: st");
        String narrowed = report(env, Map.of());
        check("pr report: a mandate the base branch narrowed since is read at its tip, and the pull request's older copy makes the report not trustworthy",
                code == 0 && narrowed.contains("- file: `docs/mandates/st.json` as it is at the tip of the base branch") && narrowed.contains("- intent: `narrowed`")
                        && narrowed.contains("**OUTSIDE**: 1 changed file is") && narrowed.contains("- `other/x.txt`") && narrowed.startsWith(ADVISORY + "\n\n" + UNTRUSTED)
                        && narrowed.contains("> - the pull request's copy of the mandate `st` is not the one at the tip of the base branch: the report uses the base branch's")
                        && narrowed.contains("- the pull request has another version of this file"));
        git(repo, "switch", "-q", "stale-main");
        git(repo, "rm", "-q", "docs/mandates/st.json");
        commit(repo, "the mandate removed");
        git(repo, "update-ref", "refs/remotes/origin/stale", "stale-main");
        git(repo, "switch", "-q", "stale-pr");
        String removed = report(env, Map.of());
        check("pr report: a mandate the base branch removed is the pull request's own, said so, and the report is not trustworthy",
                code == 0 && removed.contains("- file: `docs/mandates/st.json` as the pull request has it; the base branch does not have it") && removed.contains("- intent: `wide`")
                        && removed.contains("> - the mandate `st` is not on the base branch: the pull request brings it, or the base branch deleted it"));
        git(repo, "switch", "-q", "-c", "stale-gone", "stale-main");
        write(repo, "docs/mandates/st.json", wide.replace("wide", "kept"));
        commit(repo, "the mandate again");
        git(repo, "update-ref", "refs/remotes/origin/stale", "stale-gone");
        git(repo, "switch", "-q", "stale-pr");
        git(repo, "rm", "-q", "docs/mandates/st.json");
        commit(repo, "the pull request without the mandate");
        String gone = report(env, Map.of());
        check("pr report: a mandate the base branch has and the pull request does not is the base branch's, and the report is not trustworthy",
                code == 0 && gone.contains("- intent: `kept`") && gone.contains("- the pull request does not have this file; the base branch's is used")
                        && gone.contains("> - the mandate `st` is not in the pull request, though the base branch has it"));
        git(repo, "switch", "-q", "fix");
    }

    // Two Vitest projects each report src/index.test.ts: neither file is credited or blamed with a result that may be the other's.
    private static void vitest(Path repo, Path reports) throws IOException {
        git(repo, "switch", "-q", "-c", "vitest", "main");
        write(repo, "packages/a/src/index.test.ts", "test('a', () => {})\n");
        write(repo, "packages/b/src/index.test.ts", "test('keeps', () => {})\n");
        write(repo, "packages/b/src/sum.test.ts", "test('sum', () => {})\n");
        String lock = Proc.run(repo, "git", "hash-object", "--", "packages/b/src/index.test.ts").out().strip();
        write(repo, "docs/mandates/vi.json", "{\"mandate\":\"v0\",\"id\":\"vi\",\"intent\":\"sum in b\",\"mustStayTrue\":[{\"is\":\"b keeps working\",\"test\":\"packages/b/src/index.test.ts\"}],"
                + "\"scope\":{\"paths\":[\"packages/b/**\"]},\"oracle\":{\"scenarios\":[\"packages/b/src/sum.test.ts#sum\"],\"locked\":{\"packages/b/src/index.test.ts\":\"" + lock + "\"}}}\n");
        commit(repo, "two vitest projects");
        String a = "<testsuites><testsuite name=\"src/index.test.ts\"><testcase classname=\"src/index.test.ts\" name=\"a\"><failure message=\"expected 1 to be 2\" type=\"AssertionError\"/>"
                + "</testcase></testsuite></testsuites>";
        String b = "<testsuites><testsuite name=\"src/index.test.ts\"><testcase classname=\"src/index.test.ts\" name=\"keeps\"/></testsuite>"
                + "<testsuite name=\"src/sum.test.ts\"><testcase classname=\"src/sum.test.ts\" name=\"sum\"/></testsuite></testsuites>";
        String r = withReports(Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: vi"), reports, Map.of("a.xml", a, "b.xml", b));
        check("pr report: a Vitest file whose reported name two files of the pull request end with gets no result, neither of them",
                code == 0 && r.contains("- **unknown** what must stay true passes before and after: 0 of 1") && r.contains("is reported as `src/index.test.ts` only, a name that 2 files")
                        && !r.contains("expected 1 to be 2"));
        check("pr report: a reported name only one file ends with is that file's",
                r.contains("`packages/b/src/sum.test.ts#sum` passed, but a JUnit report does not say whether a test passed only when it was run again"));
        git(repo, "switch", "-q", "fix");
    }

    // Two modules each have a test class demo.SmokeTest: a JUnit report names the class, not its module, so neither file gets its result.
    private static void modules(Path repo, Path reports) throws IOException {
        git(repo, "switch", "-q", "-c", "modules", "main");
        write(repo, "a/src/test/java/demo/SmokeTest.java", "package demo;\nclass SmokeTest {}\n");
        write(repo, "b/src/test/java/demo/SmokeTest.java", "package demo;\nclass SmokeTest {}\n");
        write(repo, "c/src/test/kotlin/demo/SmokeTest.kt", "package demo\nclass SmokeTest\n");
        write(repo, "d/src/test/java/other/Widget.java", "package other; // the widget\nclass Widget {}\n");
        write(repo, "e/src/test/java/other/Widget.java", "package other;\nclass Widget {}\n");
        write(repo, "f/src/test/java/demo/LoneTest.java", "package demo;\nclass LoneTest {}\n");
        write(repo, "g/src/test/java/x/LoneTest.java", "package x;\nclass LoneTest {}\n");
        String lock = Proc.run(repo, "git", "hash-object", "--", "c/src/test/kotlin/demo/SmokeTest.kt").out().strip();
        write(repo, "docs/mandates/mo.json", "{\"mandate\":\"v0\",\"id\":\"mo\",\"intent\":\"two modules\",\"mustStayTrue\":[{\"is\":\"c keeps working\",\"test\":"
                + "\"c/src/test/kotlin/demo/SmokeTest.kt\"}],\"scope\":{\"paths\":[\"**\"]},\"oracle\":{\"scenarios\":[\"a/src/test/java/demo/SmokeTest.java#passes\","
                + "\"b/src/test/java/demo/SmokeTest.java\",\"e/src/test/java/other/Widget.java#works\",\"f/src/test/java/demo/LoneTest.java#runs\"],"
                + "\"locked\":{\"c/src/test/kotlin/demo/SmokeTest.kt\":\"" + lock + "\"}}}\n");
        commit(repo, "two modules with the same test class");
        Map<String, String> env = Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: mo");
        String told = "a class name that 3 files of the pull request have: whose result it is cannot be told";
        for (String inner : List.of("", FAIL)) {
            String r = withReports(env, reports, Map.of("TEST-demo.SmokeTest.xml", xml("demo.SmokeTest", "passes", inner), "TEST-other.Widget.xml", xml("other.Widget", "works", ""),
                    "TEST-demo.LoneTest.xml", xml("demo.LoneTest", "runs", "")));
            String as = (inner.isEmpty() ? "passed" : "failed") + " in the reports";            check("pr report: a test class that files of two modules declare, " + as + ", is unknown for both, by name and as a whole file",
                    code == 0 && r.contains("- **unknown** scenarios found, ran and passed: 1 of 4") && r.contains("`a/src/test/java/demo/SmokeTest.java#passes` is reported as `demo.SmokeTest`, " + told)
                            && r.contains("`b/src/test/java/demo/SmokeTest.java` is reported as `demo.SmokeTest`, " + told) && !r.contains("expected 2"));
            check("pr report: so is a test that must stay true, a Kotlin file of that class, " + as,
                    r.contains("- **unknown** what must stay true passes before and after: 0 of 1") && r.contains("`c/src/test/kotlin/demo/SmokeTest.kt`: is reported as `demo.SmokeTest`, " + told));
            check("pr report: a file of the same name whose package line cannot be read may declare the class, so the result is unknown, " + as,
                    r.contains("`e/src/test/java/other/Widget.java#works` is reported as `other.Widget`, a class name that 2 files of the pull request may have, as the package line of 1 of them "
                            + "cannot be read: whose result it is cannot be told"));
            check("pr report: a class only one file declares keeps its result, though another file has its file name in another package, " + as,
                    r.contains("`f/src/test/java/demo/LoneTest.java#runs` passed"));
        }
        try {
            git(repo, "switch", "-q", "-c", "modules-link", "modules");
            Path link = repo.resolve("h/src/test/java/demo/LoneTest.java");
            sdlc.util.Fs.makeParent(link);
            Files.createSymbolicLink(link, Path.of("../../../../../f/src/test/java/demo/LoneTest.java"));
            commit(repo, "a link to the lone test");
            String r = withReports(env, reports, Map.of("TEST-demo.LoneTest.xml", xml("demo.LoneTest", "runs", "")));
            check("pr report: a file of the same name that is a link the change adds is a changed link, so the result is unknown",
                    r.contains("links the change adds, edits, deletes or moves: h/src/test/java/demo/LoneTest.java (") && r.contains(MAY_HAVE)
                            && !r.contains("LoneTest.java#runs` passed"));
        } catch (UnsupportedOperationException | IOException e) {
            System.out.println("(the self test of a test file that is a link was not run: this file system makes no link: " + e.getMessage() + ")");
        }
        git(repo, "switch", "-q", "fix");
    }

    // Kotlin and Groovy tests are reported as Java ones are: a method by its name, then its parameters or its run in brackets.
    private static void kotlin(Path repo, Path reports) throws IOException {
        git(repo, "switch", "-q", "-c", "kotlin", "main");
        write(repo, "src/test/kotlin/a/KTest.kt", "package a\nclass KTest\n");
        write(repo, "src/test/groovy/a/GTest.groovy", "package a\nclass GTest {}\n");
        write(repo, "docs/mandates/kt.json", "{\"mandate\":\"v0\",\"id\":\"kt\",\"intent\":\"x\",\"scope\":{\"paths\":[\"src/**\"]},\"oracle\":{\"scenarios\":["
                + "\"src/test/kotlin/a/KTest.kt#refunds\",\"src/test/kotlin/a/KTest.kt#plain\",\"src/test/groovy/a/GTest.groovy#refunds\"]}}\n");
        commit(repo, "kotlin and groovy");
        Map<String, String> files = new LinkedHashMap<>();
        for (String c : List.of("KTest", "GTest")) {
            files.put("TEST-a." + c + ".xml", "<testsuite name=\"a." + c + "\"><testcase name=\"refunds(int)[1]\" classname=\"a." + c + "\"/><testcase name=\"refunds(int)[2]\" classname=\"a."
                    + c + "\"/><testcase name=\"plain()\" classname=\"a." + c + "\"/></testsuite>");
        }
        String r = withReports(Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: kt"), reports, files);
        check("pr report: a Kotlin or Groovy test named with its parameters or its brackets is found, as a Java one is",
                code == 0 && r.contains("- **satisfied** scenarios found, ran and passed: 3 of 3") && r.contains("`src/test/kotlin/a/KTest.kt#plain` passed"));
        git(repo, "switch", "-q", "fix");
    }

    // Rules at the tip of the base branch that are not valid are one usage line that says where, with no exception's name.
    private static void brokenRules(Path repo) throws IOException {
        git(repo, "switch", "-q", "-c", "broken-rules", "main");
        write(repo, ".agent/sdlc.yml", "delivery: [ : not yaml\n");
        commit(repo, "broken rules");
        git(repo, "update-ref", "refs/remotes/origin/broken", "broken-rules");
        git(repo, "switch", "-q", "fix");
        check("pr report: a base branch whose sdlc.yml is not valid is a usage error that names the file and the branch",
                usage(Map.of("GITHUB_BASE_REF", "broken", "SDLC_PR_BODY", "Mandate: fix"), Map.of())
                        && error.startsWith(".agent/sdlc.yml at the tip of the base branch origin/broken is not valid: YAML line 1") && !error.contains("Exception"));
    }

    private static Map<String, String> with(Map<String, String> env, String key, String value) {
        Map<String, String> out = new HashMap<>(env);
        out.put(key, value);
        return out;
    }

    private static String xml(String cls, String name, String inner) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<testsuite name=\"" + cls + "\" tests=\"1\">\n  <testcase classname=\"" + cls + "\" name=\"" + name + "\">" + inner
                + "</testcase>\n</testsuite>\n";
    }

    private static void folder(Path reports, Map<String, String> files) throws IOException {
        try (Stream<Path> s = Files.list(reports)) {
            for (Path p : s.toList()) {
                if (Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) delete(p);
                else Files.delete(p);
            }
        }
        for (Map.Entry<String, String> f : files.entrySet()) Files.writeString(reports.resolve(f.getKey()), f.getValue(), StandardCharsets.UTF_8);
    }

    private static String withReports(Map<String, String> env, Path reports, Map<String, String> files) throws IOException {
        folder(reports, files);
        return report(env, Map.of("reports", reports.toString()));
    }

    private static String report(Map<String, String> env, Map<String, String> options) {
        Trusted.env = env::get;
        Map<String, String> opt = new LinkedHashMap<>();
        opt.put("pr-report", "true");
        opt.putAll(options);
        code = -1;
        return capture(() -> Check.run(opt));
    }

    private static boolean usage(Map<String, String> env, Map<String, String> options) {
        try {
            report(env, options);
            error = "";
            return false;
        } catch (UsageException e) {
            error = e.getMessage();
            return true;
        } catch (RuntimeException e) {
            error = e.toString();
            return false;
        }
    }

    private static String capture(java.util.function.IntSupplier run) {
        PrintStream out = System.out;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        System.setOut(new PrintStream(sink, true, StandardCharsets.UTF_8));
        try {
            code = run.getAsInt();
        } finally {
            System.setOut(out);
        }
        return sink.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static void commit(Path repo, String subject) {
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
    }

    // A changed file, staged though an ignore file of the machine names it.
    private static void add(Path repo, String rel) throws IOException {
        write(repo, rel, "changed: true\n");
        git(repo, "add", "-f", "--", rel);
    }

    private static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        sdlc.util.Fs.makeParent(f);
        Files.writeString(f, text);
    }

    private static void git(Path repo, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Proc p = Proc.run(repo, cmd);
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
    }

    private static void delete(Path dir) throws IOException {
        if (!Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }
}
