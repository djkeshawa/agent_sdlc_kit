package sdlc.check;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.check.Runner.FileRun;

/** Hints only. Never turn a failed build or a runtime error into an assertion. */
final class IsolationFeedback {
    private static final String MISSING = "missing symbol ";
    // Compiler output is untrusted and can contain source text. Capture one short
    // identifier from a javac diagnostic. Do not echo the line or method arguments.
    private static final Pattern SYMBOL = Pattern.compile(
            "(?m)^(?:\\[ERROR]\\h*)?\\h*symbol:\\h*(?:class|method|variable|interface)\\h+"
            + "([a-zA-Z_$][a-zA-Z0-9_$]{0,63})(?=\\(|\\h|$)");
    private static final Pattern ARGUMENTS = Pattern.compile(
            "\\bmethod ([a-zA-Z_$][a-zA-Z0-9_$]{0,63}) in (?:class|interface|record) [\\w.$]{1,256} cannot be applied to given types");
    private static final Pattern RUNTIME = Pattern.compile(
            "(?m)^(?:Exception in thread \"main\" )?([a-zA-Z.]{1,64})(?=:|$)");
    private static final Set<String> KINDS = Set.of("ReferenceError", "TypeError", "SyntaxError", "RangeError",
            "java.lang.NullPointerException", "java.lang.IllegalArgumentException", "java.lang.IllegalStateException");

    static String runtime(String output) {
        var match = RUNTIME.matcher(output);
        while (match.find()) if (KINDS.contains(match.group(1))) return match.group(1);
        return null;
    }

    static String compiler(String output) {
        int start = output.indexOf("cannot find symbol");
        if (start >= 0) {
            var match = SYMBOL.matcher(output).region(start, Math.min(output.length(), start + 2048));
            if (match.find()) return MISSING + match.group(1);
        }
        var method = ARGUMENTS.matcher(output);
        return method.find() ? "incompatible call to " + method.group(1) : null;
    }

    static String describe(String hint) {
        if (hint.startsWith(MISSING)) {
            return "The baseline cannot resolve " + hint.substring(MISSING.length()) + ". This is expected if the patch introduces it.";
        }
        if (KINDS.contains(hint)) {
            return hint + ". Check that the test can call the baseline API before comparing behavior.";
        }
        return hint + ". This is expected if the patch changes the method signature.";
    }

    record Hit(String file, String suite, String name) {}

    final Set<Hit> hits = new LinkedHashSet<>();
    private final Set<String> kinds = new LinkedHashSet<>();
    private int errors;
    private int assertions;
    private String firstError;

    String problem(String file, FileRun clean, FileRun run) {
        if (run == null) return "No result";
        if (run.timedOut() > 0) return "Timeout";
        if (Witness.DOES_NOT_COMPILE.equals(run.problem()) || Standalone.sourceCompilationFailed(run.problem())) {
            String hint = run.isolationHint();
            if (hint == null) return "Compilation failed. Check imports and changed declarations.";
            return "Compilation failed, " + hint + (hint.startsWith(MISSING)
                    ? ". Check its import or declaration and callers." : ". Check the arguments against the declaration.");
        }
        // Standalone drivers have no case report after a runtime failure. Count
        // that error but keep inspecting other files for a mixed result.
        if (run.problem() != null && run.isolationHint() != null && KINDS.contains(run.isolationHint())) {
            error(file, run.isolationHint());
            return null;
        }
        if (!ReviewPlan.comparable(clean, run)) return "Build, load or case mismatch";
        for (var c : run.cases()) {
            if (c.retried()) return "Retry";
            if (c.status() == JUnitXml.Status.PASSED) continue;
            if (c.status() == JUnitXml.Status.SKIPPED || c.status() == JUnitXml.Status.NO_RESULT) return "Skipped or missing case";
            if (ReviewPlan.assertion(c)) {
                hits.add(new Hit(file, c.suite(), c.name()));
                assertions++;
            } else error(file, c.type());
        }
        return null;
    }

    private void error(String file, String type) {
        errors++;
        if (firstError == null) firstError = file;
        if (type != null && KINDS.contains(type)) kinds.add(type);
    }

    String mixed() {
        if (errors == 0) return null;
        String types = kinds.isEmpty() ? "" : " (" + String.join(", ", kinds) + ")";
        String next = kinds.contains("ReferenceError") || kinds.contains("TypeError")
                ? "Check declarations and exports used by " : "Reproduce the error in ";
        return assertions + (assertions == 1 ? " assertion failure, " : " assertion failures, ")
                + errors + (errors == 1 ? " other error" : " other errors") + types + ". " + next + firstError + ".";
    }
}
