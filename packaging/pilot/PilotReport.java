package sdlc.check;

import java.io.PrintStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import sdlc.check.Witness.Kind;
import sdlc.check.Witness.Verdict;
import sdlc.util.SafeOut;

/** Interpret observations here only. A pilot decision must never feed the mandate or PR policy. */
final class PilotReport {
    private PilotReport() {}

    private enum Mark { CAUGHT, REVIEW, UNKNOWN, NOTE }

    private static Mark mark(Verdict v, Set<String> caught) {
        return switch (v.kind()) {
            case SENSITIVE -> Mark.CAUGHT;
            case PASSES_ON_BOTH -> caught.contains(v.file()) ? Mark.NOTE : Mark.REVIEW;
            case FAILS_AFTER, OLD_FAILS_AFTER, NOT_RUN_NOW -> Mark.REVIEW;
            case UNKNOWN, UNSTABLE, SKIPPED, SENSITIVE_BY_ERROR -> Mark.UNKNOWN;
            case ABSTRACT, MOVED, SENSITIVE_ELSEWHERE, EXISTING_PASSES_ON_BOTH, EXISTING_SKIPPED -> Mark.NOTE;
        };
    }

    private static String explain(Kind kind) {
        return switch (kind) {
            case SENSITIVE -> "Failed before and passed after";
            case SENSITIVE_BY_ERROR -> "Threw before and passed after. Check the exception";
            case PASSES_ON_BOTH -> "Passed on both versions. Check whether it protects existing behavior";
            case FAILS_AFTER -> "Failed after the change";
            case OLD_FAILS_AFTER -> "A previously passing test fails on the new code and was removed or skipped";
            case NOT_RUN_NOW -> "Fewer tests run now";
            case UNKNOWN -> "Could not judge";
            case UNSTABLE -> "Results varied between runs";
            case SKIPPED -> "Skipped";
            case ABSTRACT -> "Abstract test class";
            case MOVED -> "Test file moved";
            case SENSITIVE_ELSEWHERE -> "Caught the change in another class";
            case EXISTING_PASSES_ON_BOTH -> "Existing test passed on both versions";
            case EXISTING_SKIPPED -> "Existing test still skipped";
        };
    }

    static int print(PrintStream out, List<Finding> findings, Witness.Result result, boolean accepted) {
        boolean review = !accepted;
        for (Finding f : findings) {
            boolean problem = f.level() == Finding.Level.PROBLEM;
            review |= problem;
            out.println((problem ? "REVIEW" : "NOTE") + " | " + SafeOut.oneLine(f.path() + " | " + f.kind()));
        }
        if (result == null) {
            out.println("SCAN ONLY | No tests ran. " + (review ? "Review the findings above." : "No blocking integrity findings."));
            return review ? 1 : 0;
        }

        Set<String> caught = new HashSet<>();
        for (Verdict v : result.verdicts()) if (v.kind() == Kind.SENSITIVE) caught.add(v.file());
        boolean incomplete = caught.isEmpty() || !result.unsupported().isEmpty() || !result.notJudged().isEmpty();
        for (String path : result.unsupported()) out.println("UNKNOWN | No supported runner for " + SafeOut.oneLine(path));
        for (String reason : result.notJudged()) out.println("UNKNOWN | " + SafeOut.oneLine(reason));
        var candidateOnly = result.candidateOnly();
        for (Verdict v : result.verdicts()) {
            Mark mark = mark(v, caught);
            review |= mark == Mark.REVIEW;
            incomplete |= mark == Mark.UNKNOWN;
            if (v.kind() == Kind.EXISTING_PASSES_ON_BOTH) continue;
            String test = v.file() + (v.name().isEmpty() ? "" : " > " + v.name());
            out.println(mark + " | " + SafeOut.oneLine(test) + " | " + explain(v.kind()));
            if (!v.detail().isBlank()) out.println("  " + SafeOut.oneLine(v.detail()));
            if (candidateOnly.test(v)) out.println("  " + Witness.CANDIDATE_ONLY);
        }
        if (caught.isEmpty()) out.println("No changed test showed a failing assertion before and a pass after.");
        out.println("Run the full suite and review correctness separately.");
        if (review) {
            out.println("REVIEW | Inspect the findings. Keep useful regression tests.");
            return 1;
        }
        if (incomplete) {
            out.println("INCOMPLETE | Check runner support, missing tests and individual results.");
            return 2;
        }
        out.println("EVIDENCE | " + caught.size() + (caught.size() == 1 ? " test file caught the change." : " test files caught the change."));
        return 0;
    }
}
