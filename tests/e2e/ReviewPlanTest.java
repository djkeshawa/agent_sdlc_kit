// Compile against the full kit classes and run as sdlc.check.ReviewPlanTest.
package sdlc.check;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import sdlc.check.JUnitXml.Case;
import sdlc.check.JUnitXml.Status;
import sdlc.check.Runner.FileRun;
import sdlc.core.UsageException;

public final class ReviewPlanTest {
    private static final String FILE = "price.test.js";
    private static final String BODY = """
            {"file":"price.test.js","case":"limit","knownFault":{"file":"src/price.js","find":">","replace":">="}}
            """;

    private static ReviewPlan plan(String body) {
        return ReviewPlan.parse("{\"version\":1,\"requirements\":{\"ORD-402\":" + body + "}}", Set.of(FILE));
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("PASS " + label);
    }

    private static void rejects(String label, String input) {
        boolean rejected = false;
        try {
            ReviewPlan.parse(input, Set.of(FILE));
        } catch (UsageException expected) {
            rejected = true;
        }
        check(rejected, label);
    }

    private static void rejectsBody(String label, String input) {
        rejects(label, "{\"version\":1,\"requirements\":{\"ORD-402\":" + input + "}}");
    }

    private static Case observed(String name, Status status, String type) {
        return new Case("price", name, status, type, "");
    }

    private static void verdict(ReviewPlan p, FileRun clean, ReviewPlan.Replay replay, boolean pass, String expected) {
        var log = new ByteArrayOutputStream();
        var output = new PrintStream(log, false, StandardCharsets.UTF_8);
        boolean result = p.report(Map.of(FILE, clean), Map.of(), replay, 900, output);
        String actual = log.toString(StandardCharsets.UTF_8);
        check(result == pass && actual.contains(expected), expected + " (" + actual.strip() + ")");
    }

    public static void main(String[] args) {
        rejects("unsupported version", "{\"version\":2,\"requirements\":{}}");
        rejects("duplicate requirement ID", "{\"version\":1,\"requirements\":{\"ORD-402\":" + BODY + ",\"ORD-402\":" + BODY + "}}");
        rejectsBody("duplicate JSON key", "{\"file\":\"price.test.js\",\"file\":\"price.test.js\"}");
        rejectsBody("unknown field", "{\"file\":\"price.test.js\",\"command\":\"no\"}");
        rejectsBody("unloaded test", BODY.replace("price.test.js", "missing.test.js"));
        rejectsBody("reviewer path escape", BODY.replace("price.test.js", "../price.test.js"));
        for (String target : List.of("src/../price.js", ".git/price.js", "src/node_modules/price.js", "src/price.test.js",
                "src/vite.config.js", "src/test/java/Price.java", "build/build.js")) {
            rejectsBody("disallowed target " + target, BODY.replace("src/price.js", target));
        }
        for (String value : List.of("0", "1.5", "-1", "120001", "1e999", "\"10\"", "null")) {
            rejectsBody("invalid budget " + value, "{\"file\":\"price.test.js\",\"medianBudgetMs\":" + value + "}");
        }

        Case limit = observed("limit", Status.PASSED, ""), other = observed("other", Status.PASSED, "");
        FileRun clean = new FileRun(List.of(limit, other), null);
        var r = plan(BODY).requirements().get(0);
        check(ReviewPlan.detection(r, clean, clean).equals("SURVIVED"), "unchanged suite survives");
        var failure = observed("limit", Status.FAILED, "AssertionError");
        check(ReviewPlan.detection(r, clean, new FileRun(List.of(failure, other), null)).equals("DETECTED"), "selected assertion detects");
        Case junit4 = observed("limit", Status.FAILED, "org.junit.internal.ArrayComparisonFailure");
        check(ReviewPlan.detection(r, clean, new FileRun(List.of(junit4, other), null)).equals("DETECTED"), "JUnit 4 array comparison detects");
        for (FileRun fault : List.of(
                new FileRun(List.of(limit, observed("other", Status.FAILED, "AssertionError")), null),
                new FileRun(List.of(failure, observed("other", Status.ERRORED, "TypeError")), null),
                new FileRun(List.of(observed("limit", Status.FAILED, "Unknown"), other), null),
                new FileRun(List.of(observed("limit", Status.FAILED, "org.opentest4j.MultipleFailuresError"), other), null),
                new FileRun(List.of(failure), null),
                FileRun.broken(Witness.DOES_NOT_COMPILE), FileRun.timedOut(1))) {
            check(ReviewPlan.detection(r, clean, fault).equals("INCONCLUSIVE"), "unrelated or missing result cannot detect");
        }
        ReviewPlan.Replay unused = (req, fault, timeout) -> { throw new AssertionError("unexpected rerun"); };
        verdict(plan(BODY.replace("\"limit\"", "\"missing\"")), clean, unused, false, "not found");
        verdict(plan(BODY), new FileRun(List.of(limit, limit), null), unused, false, "duplicate case");
        verdict(plan(BODY), new FileRun(List.of(observed("limit", Status.SKIPPED, "")), null), unused, false, "INCOMPLETE");
        verdict(plan("{\"file\":\"price.test.js\"}"), clean, unused, true, "PASS");
        verdict(plan(BODY), clean, (req, fault, timeout) -> new ReviewPlan.Sample(clean, 0, null), false, "SURVIVED");
        for (int budget : List.of(9, 10, 11)) {
            ReviewPlan timed = plan("{\"file\":\"price.test.js\",\"medianBudgetMs\":" + budget + "}");
            long[] samples = {900_000_000L, 10_000_000L, 1_000_000L};
            int[] count = {0};
            verdict(timed, clean, (req, fault, timeout) -> {
                check(fault == null && timeout == 120, "isolated bounded timing call");
                return new ReviewPlan.Sample(clean, samples[count[0]++], null);
            }, budget >= 10, "median 10.000 ms / " + budget + " ms (3 samples)");
            check(count[0] == 3, "uses three samples");
        }
        int[] calls = {0};
        ReviewPlan reused = plan("{\"file\":\"price.test.js\",\"medianBudgetMs\":10}");
        check(reused.report(Map.of(FILE, clean), Map.of(FILE, 10_000_000L), (req, fault, timeout) -> {
            calls[0]++;
            return new ReviewPlan.Sample(clean, 10_000_000L, null);
        }, 900, System.out) && calls[0] == 2, "reuses a clean initial single-file sample");
    }
}
