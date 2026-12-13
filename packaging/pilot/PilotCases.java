package sdlc.check;

import java.math.BigInteger;

import sdlc.core.UsageException;

/** Generate example inputs from an explicit rule, without reading or executing a project. */
final class PilotCases {
    private PilotCases() {}

    private static final String USAGE = "Use cases minimum|maximum|split|quota N with a decimal integer.";

    static int run(String[] args) {
        if (args.length != 3 || !args[2].matches("-?[0-9]{1,19}")) throw new UsageException(USAGE);
        BigInteger n = new BigInteger(args[2]);
        if (n.bitLength() > 63) throw new UsageException("Use a signed 64-bit value.");
        switch (args[1]) {
            case "minimum", "maximum" -> threshold(n, args[1].equals("minimum"));
            case "split" -> {
                if (n.signum() < 0) throw new UsageException("Use a nonnegative budget.");
                System.out.println("Split whole units in the ratio 1 to 2 by largest remainder, without caps.");
                System.out.println("Budget | First | Second");
                for (int i = 0; i < 3; i++) split(n.add(BigInteger.valueOf(i)));
                BigInteger large = BigInteger.ONE.shiftLeft(53).add(BigInteger.ONE);
                if (n.compareTo(large) > 0 || n.add(BigInteger.TWO).compareTo(large) < 0) split(large);
                System.out.println("Also try equal weights with one unit. Reverse the priority to test the tie rule.");
            }
            case "quota" -> {
                if (n.signum() < 1) throw new UsageException("Use a positive quota.");
                quota(n);
            }
            default -> throw new UsageException(USAGE);
        }
        System.out.println("Review these examples against the requirement. No tests ran.");
        return 0;
    }

    private static void threshold(BigInteger n, boolean minimum) {
        System.out.println("Accept values " + (minimum ? "at least " : "at most ") + n + ".");
        System.out.println("Input | Expected");
        for (int i = -1; i <= 1; i++) {
            BigInteger v = n.add(BigInteger.valueOf(i));
            String result = (minimum ? i >= 0 : i <= 0) ? "accept" : "reject";
            System.out.println(v + " | " + (v.bitLength() > 63 ? "outside signed 64-bit range" : result));
        }
    }

    private static void split(BigInteger value) {
        if (value.bitLength() > 63) return;
        BigInteger first = value.add(BigInteger.ONE).divide(BigInteger.valueOf(3));
        System.out.println(value + " | " + first + " | " + value.subtract(first));
    }

    private static void quota(BigInteger n) {
        System.out.println("Per-account quota " + n + ". One window, one refund per ID, retries replay the original decision.");
        System.out.println("Step | Account | Action | Expected | Remaining for this account");
        System.out.println("1 | A | charge x " + n + " | accept | 0");
        System.out.println("2 | B | charge x " + n + " | accept | 0");
        System.out.println("3 | A | charge y 1 | reject | 0");
        System.out.println("4 | A | cancel x | accept | " + n);
        System.out.println("5 | A | retry x | accept | " + n);
        System.out.println("6 | A | cancel x again | reject | " + n);
        System.out.println("7 | B | charge z 1 | reject | 0");
    }
}
