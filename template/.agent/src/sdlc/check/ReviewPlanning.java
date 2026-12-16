package sdlc.check;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

import sdlc.core.UsageException;
import sdlc.util.Json;

/** Local planning helpers shared by the full and portable tools. */
public final class ReviewPlanning {
    private ReviewPlanning() {}

    private static final String HELP = """
            Local reviewer planning
              cases money MAX_CENTS RATE
              cases arrays java Class.method | js module.cjs:method ARGS EXPECTED ...
              cases rank FIELD:min|max|asc|desc|lex-asc|lex-desc ...
              review complexity SOURCE
              review faults SOURCE
              review plan-diff BEFORE.json AFTER.json
              review budget ID TEST target MS
              review budget ID TEST baseline HEADROOM_PERCENT MS MS MS

            Use repository-relative source paths. Helpers read data locally and never run project code.
            Review suggestions before putting them in an external review plan.
            """;

    public static boolean handles(String[] args) {
        if (args[0].equals("cases")) return true;
        if (!args[0].equals("review")) return false;
        return args.length == 1 || switch (args[1]) {
            case "help", "faults", "complexity", "plan-diff", "budget" -> true;
            default -> false; // Full kit commands such as review record keep their existing dispatch.
        };
    }

    public static int run(String[] args, Path project, PrintStream out) {
        try {
            if (args[0].equals("cases")) return ReviewCases.run(args, out);
            if (args.length == 1 || args.length == 2 && args[1].equals("help")) {
                out.print(HELP);
                return 0;
            }
            return switch (args[1]) {
                case "faults", "complexity" -> {
                    if (args.length != 3) throw new UsageException("Select one repository-relative source file.");
                    ReviewSource.run(project, args[2], args[1].equals("faults"), out);
                    yield 0;
                }
                case "plan-diff" -> {
                    if (args.length != 4) throw new UsageException("Use review plan-diff BEFORE.json AFTER.json.");
                    yield diff(ReviewPlan.forComparison(args[2]), ReviewPlan.forComparison(args[3]), out);
                }
                case "budget" -> {
                    out.println(budget(args));
                    yield 0;
                }
                default -> throw new UsageException("Unknown planning command. See review help.");
            };
        } catch (IOException | IllegalArgumentException e) {
            throw new UsageException("Cannot read planning input. Use bounded UTF-8 files and valid paths.");
        }
    }

    private static String budget(String[] args) {
        if (args.length < 5 || !ReviewPlan.reviewerTestPath(args[3])) throw new UsageException("Use a reviewer test path and a budget mode.");
        long ms;
        if (args.length == 6 && args[4].equals("target")) {
            ms = integer(args[5], 1, 120_000);
        } else if (args.length == 9 && args[4].equals("baseline")) {
            long headroom = integer(args[5], 0, 1000);
            long[] samples = {integer(args[6], 1, 120_000), integer(args[7], 1, 120_000), integer(args[8], 1, 120_000)};
            Arrays.sort(samples);
            ms = (samples[1] * (100 + headroom) + 99) / 100;
            if (ms > 120_000) throw new UsageException("Median plus headroom exceeds 120000 ms.");
        } else {
            throw new UsageException("Use review budget ID TEST target MS or baseline HEADROOM_PERCENT MS MS MS.");
        }
        String spec = Json.write(Map.of("version", 1, "requirements",
                Map.of(args[2], Map.of("file", args[3], "medianBudgetMs", ms))));
        ReviewPlan.parse(spec, null);
        return spec;
    }

    private static long integer(String text, long min, long max) {
        if (text.matches("[0-9]{1,6}")) {
            long value = Long.parseLong(text);
            if (value >= min && value <= max) return value;
        }
        throw new UsageException("Use a whole number from " + min + " to " + max + ".");
    }

    static int diff(ReviewPlan before, ReviewPlan after, PrintStream out) {
        var old = index(before);
        var next = index(after);
        var ids = new TreeSet<>(old.keySet());
        ids.addAll(next.keySet());
        boolean changed = false;
        for (String id : ids) {
            var a = old.get(id);
            var b = next.get(id);
            if (Objects.equals(a, b)) continue;
            changed = true;
            if (a == null) out.println("ADDED | " + id);
            else if (b == null) out.println("LOST | " + id);
            else {
                if (!a.file().equals(b.file()) || !a.name().equals(b.name())) out.println("REMAPPED | " + id);
                if (!Objects.equals(a.fault(), b.fault())) {
                    String kind = a.fault() == null ? "FAULT ADDED" : b.fault() == null ? "FAULT LOST" : "FAULT CHANGED";
                    out.println(kind + " | " + id);
                }
                if (a.budgetMs() != b.budgetMs()) {
                    String kind = a.budgetMs() == 0 ? "BUDGET ADDED" : b.budgetMs() == 0 ? "BUDGET LOST"
                            : a.budgetMs() < b.budgetMs() ? "BUDGET RELAXED" : "BUDGET TIGHTENED";
                    out.println(kind + " | " + id + " | " + a.budgetMs() + " -> " + b.budgetMs() + " ms");
                }
            }
        }
        out.println(changed ? "REVIEW | Requirement evidence changed." : "IDENTICAL | Requirement mappings and controls match.");
        out.println("Matching test paths and case names say nothing about test contents.");
        return changed ? 1 : 0;
    }

    private static Map<String, ReviewPlan.Requirement> index(ReviewPlan plan) {
        var map = new TreeMap<String, ReviewPlan.Requirement>();
        for (var requirement : plan.requirements()) map.put(requirement.id(), requirement);
        return map;
    }
}
