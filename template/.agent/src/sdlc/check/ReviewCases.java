package sdlc.check;

import java.io.PrintStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

import sdlc.core.UsageException;

/** Generate example inputs from an explicit rule, without reading or executing a project. */
final class ReviewCases {
    private ReviewCases() {}

    private static final String USAGE = "Use cases minimum|maximum N with a decimal integer, cases rank FIELD:ORDER ..., "
            + "cases arrays java|js TARGET ARGS EXPECTED or cases money MAX_CENTS RATE.";

    static int run(String[] args, PrintStream out) {
        if (args.length >= 2 && args[1].equals("arrays")) return ArrayCases.print(args, out);
        if (args.length >= 2 && args[1].equals("money")) return money(args, out);
        if (args.length >= 2 && args[1].equals("rank")) return rank(args, out);
        if (args.length != 3 || !List.of("minimum", "maximum").contains(args[1])
                || !args[2].matches("-?[0-9]{1,19}")) throw new UsageException(USAGE);
        BigInteger n = new BigInteger(args[2]);
        if (n.bitLength() > 63) throw new UsageException("Use a signed 64-bit value.");
        threshold(out, n, args[1].equals("minimum"));
        out.println("Review these examples against the requirement. No tests ran.");
        return 0;
    }

    private static int money(String[] args, PrintStream out) {
        if (args.length != 4 || !args[2].matches("[0-9]{1,38}") || !args[3].matches("0(?:\\.[0-9]{1,12})?|1(?:\\.0{1,12})?")) {
            throw new UsageException("Use cases money MAX_CENTS RATE with up to 38 digits and a rate from 0 to 1, e.g. 0.125.");
        }
        BigInteger max = new BigInteger(args[2]);
        BigDecimal rate = new BigDecimal(args[3]);
        BigInteger scale = BigInteger.TEN.pow(rate.scale());
        BigInteger denominator = scale.divide(scale.gcd(rate.unscaledValue()));
        // In lowest terms an exact half-cent occurs first at half an even denominator.
        BigInteger half = denominator.shiftRight(1);
        TreeSet<BigInteger> values = new TreeSet<>();
        for (BigInteger n : List.of(BigInteger.ZERO, half, max)) {
            for (int offset = -1; offset <= 1; offset++) {
                BigInteger v = n.add(BigInteger.valueOf(offset));
                if (v.signum() >= 0 && v.compareTo(max) <= 0) values.add(v);
            }
        }
        out.println("One rate of " + args[3] + " on integer cents. Round this charge once, half up.");
        out.println(denominator.testBit(0) || half.compareTo(max) > 0
                ? "No exact half-cent in this range." : "First exact half-cent at " + half + " input cents.");
        out.println("Input (cents) | Exact charge (cents) | Rounded charge (currency units) | "
                + "Total if added (currency units) | Total if deducted (currency units)");
        for (BigInteger input : values) {
            BigDecimal exact = new BigDecimal(input).multiply(rate);
            BigInteger rounded = exact.setScale(0, RoundingMode.HALF_UP).toBigIntegerExact();
            out.println(input + " | " + exact.toPlainString() + " | " + amount(rounded) + " | "
                    + amount(input.add(rounded)) + " | " + amount(input.subtract(rounded)));
        }
        out.println("Confirm the base, sign and rounding step with the owner. No tests ran.");
        return 0;
    }

    private static String amount(BigInteger cents) {
        return new BigDecimal(cents, 2).toPlainString();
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
}
