package sdlc.check;

import java.io.PrintStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

import sdlc.core.UsageException;

/** Generate example inputs from an explicit rule, without reading or executing a project. */
final class ReviewCases {
    private ReviewCases() {}

    private static final String USAGE = "Use cases minimum|maximum|split|quota N with a decimal integer.";

    static int run(String[] args, PrintStream out) {
        if (args.length >= 2 && args[1].equals("rank")) return rank(args, out);
        if (args.length != 3 || !args[2].matches("-?[0-9]{1,19}")) throw new UsageException(USAGE);
        BigInteger n = new BigInteger(args[2]);
        if (n.bitLength() > 63) throw new UsageException("Use a signed 64-bit value.");
        switch (args[1]) {
            case "minimum", "maximum" -> threshold(out, n, args[1].equals("minimum"));
            case "split" -> {
                if (n.signum() < 0) throw new UsageException("Use a nonnegative budget.");
                out.println("Split whole units in the ratio 1 to 2 by largest remainder, without caps.");
                out.println("Budget | First | Second");
                for (int i = 0; i < 3; i++) split(out, n.add(BigInteger.valueOf(i)));
                BigInteger large = BigInteger.ONE.shiftLeft(53).add(BigInteger.ONE);
                if (n.compareTo(large) > 0 || n.add(BigInteger.TWO).compareTo(large) < 0) split(out, large);
                out.println("Also try equal weights with one unit. Reverse the priority to test the tie rule.");
            }
            case "quota" -> {
                if (n.signum() < 1) throw new UsageException("Use a positive quota.");
                quota(out, n);
            }
            default -> throw new UsageException(USAGE);
        }
        out.println("Review these examples against the requirement. No tests ran.");
        return 0;
    }

    private record Rule(String field, boolean ascending, boolean lexical) {
        String value(int value) {
            return lexical ? List.of("A", "A-", "B").get(value) : Integer.toString(value);
        }
    }

    private static int rank(String[] args, PrintStream out) {
        if (args.length < 3 || args.length > 10) throw new UsageException("Declare 1 to 8 distinct rank fields.");
        List<Rule> rules = new ArrayList<>();
        var names = new HashSet<String>();
        for (int i = 2; i < args.length; i++) {
            String[] parts = args[i].split(":", -1);
            if (parts.length != 2 || !parts[0].matches("[A-Za-z][A-Za-z0-9_-]{0,31}")
                    || !names.add(parts[0].toLowerCase(Locale.ROOT))) {
                throw new UsageException("Use distinct FIELD:min|max|asc|desc|lex-asc|lex-desc rules.");
            }
            String order = parts[1];
            if (!List.of("min", "max", "asc", "desc", "lex-asc", "lex-desc").contains(order)) {
                throw new UsageException("Use min, max, asc or desc for numbers, lex-asc or lex-desc for ASCII text.");
            }
            rules.add(new Rule(parts[0], List.of("min", "asc", "lex-asc").contains(order), order.startsWith("lex-")));
        }
        out.println("Compare fields in this order: " + String.join(", ", rules.stream().map(Rule::field).toList()));
        for (int i = 0; i < rules.size(); i++) {
            List<String> a = new ArrayList<>(), b = new ArrayList<>();
            for (int j = 0; j < rules.size(); j++) {
                Rule rule = rules.get(j);
                int first = j < i ? 1 : (j == i) == rule.ascending() ? 0 : 2;
                a.add(rule.value(first));
                b.add(rule.value(j < i ? 1 : 2 - first));
            }
            String field = rules.get(i).field();
            out.println(field + " | A=[" + String.join(", ", a) + "] B=[" + String.join(", ", b)
                    + "] | B,A -> A | A,B -> A");
            Rule rule = rules.get(i);
            String boundary = rule.lexical() ? "A vs A- (shorter prefix)" : "9007199254740992 vs 9007199254740993 (exact adjacent integers)";
            out.println("  Boundary for " + field + ": " + boundary + "; winner " + (rule.ascending() ? "first value" : "second value")
                    + " with prior fields tied. Use only values in the contract's domain.");
            if (rule.lexical()) {
                caseBoundary(out, rules, i, "Z");
                caseBoundary(out, rules, i, "A");
            }
        }
        if (rules.stream().anyMatch(Rule::lexical)) {
            out.println("For case-sensitive ASCII contracts, compare original values without locale rules or case folding.");
        }
        out.println("Exact tie | identical field values | equal rank in both input orders; check the contract's fallback if it defines one.");
        return 0;
    }

    private static void caseBoundary(PrintStream out, List<Rule> rules, int index, String uppercase) {
        List<String> a = new ArrayList<>(rules.stream().map(rule -> rule.value(1)).toList());
        List<String> b = new ArrayList<>(a);
        a.set(index, uppercase);
        b.set(index, "a");
        Rule rule = rules.get(index);
        String winner = rule.ascending() ? "A" : "B";
        out.println("Case boundary for " + rule.field() + " | A=[" + String.join(", ", a) + "] B=["
                + String.join(", ", b) + "] | B,A -> " + winner + " | A,B -> " + winner);
    }

    private static void threshold(PrintStream out, BigInteger n, boolean minimum) {
        out.println("Accept values " + (minimum ? "at least " : "at most ") + n + ".");
        out.println("Input | Expected");
        for (int i = -1; i <= 1; i++) {
            BigInteger v = n.add(BigInteger.valueOf(i));
            String result = (minimum ? i >= 0 : i <= 0) ? "accept" : "reject";
            out.println(v + " | " + (v.bitLength() > 63 ? "outside signed 64-bit range" : result));
        }
    }

    private static void split(PrintStream out, BigInteger value) {
        if (value.bitLength() > 63) return;
        BigInteger first = value.add(BigInteger.ONE).divide(BigInteger.valueOf(3));
        out.println(value + " | " + first + " | " + value.subtract(first));
    }

    private static void quota(PrintStream out, BigInteger n) {
        out.println("Per-account quota " + n + ". One window, one refund per ID, retries replay the original decision.");
        out.println("Step | Account | Action | Expected | Remaining for this account");
        out.println("1 | A | charge x " + n + " | accept | 0");
        out.println("2 | B | charge x " + n + " | accept | 0");
        out.println("3 | A | charge y 1 | reject | 0");
        out.println("4 | A | cancel x | accept | " + n);
        out.println("5 | A | retry x | accept | " + n);
        out.println("6 | A | cancel x again | reject | " + n);
        out.println("7 | B | charge z 1 | reject | 0");
        out.println("For expiring credits, interleave two accounts and spend across two original grants.");
        out.println("If the contract supports partial reversal, check its slice order before and at expiry.");
        out.println("Retry the partial request, vary its payload, then reverse the remainder and spend the restored units.");
        out.println("Check a denied oversized reversal leaves the remainder and available credit unchanged.");
    }
}
