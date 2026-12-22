package sdlc.mandate;

import java.util.Map;

import sdlc.util.SafeOut;

public final class MandateCard {
    private MandateCard() {}

    static final int WIDTH = 80;

    public static String safe(String text) {
        return SafeOut.printable(text, "");
    }

    public static String render(Mandate m, String blobId) {
        StringBuilder sb = new StringBuilder();
        sb.append("Mandate ").append(m.id()).append('\n');
        wrap(sb, m.intent(), "  ");
        if (m.featureKey() != null) sb.append("  Part of the feature ").append(m.featureKey()).append('\n');

        sb.append("\nMust stay true\n");
        if (m.mustStayTrue().isEmpty()) sb.append("  Nothing is listed.\n");
        for (Mandate.Truth t : m.mustStayTrue()) {
            wrap(sb, "- " + t.is(), "    ");
            sb.append("    kept by the test ").append(t.test()).append('\n');
        }

        sb.append("\nThis fails if\n");
        if (m.failsIf() == null) sb.append("  No one has written this sentence yet.\n");
        else wrap(sb, m.failsIf(), "  ");

        sb.append("\nMay change\n");
        for (String p : m.scopePaths()) sb.append("  ").append(p).append('\n');
        if (m.apis() != null) sb.append("  The mandate also limits the APIs. This version does not check that.\n");

        sb.append("\nMust pass\n");
        for (Mandate.Scenario s : m.scenarios()) {
            if (s.wholeFile()) sb.append("  every test in ").append(s.path()).append('\n');
            else sb.append("  ").append(s.name()).append(" in ").append(s.path()).append('\n');
        }

        sb.append("\nLocked tests (each must stay exactly as it is)\n");
        if (m.locked().isEmpty()) sb.append("  None.\n");
        for (Map.Entry<String, String> e : m.locked().entrySet()) {
            sb.append("  ").append(e.getKey()).append('\n');
            sb.append("    blob ").append(e.getValue()).append('\n');
        }

        sb.append("\nThis mandate is the file with blob ").append(blobId).append('\n');
        return SafeOut.printable(sb.toString(), "\n");
    }

    private static void wrap(StringBuilder sb, String text, String continuation) {
        String before = "  ";
        int width = 0;
        for (String word : text.strip().split("\\s+")) {
            if (width > 0 && width + 1 + word.length() > WIDTH) {
                sb.append('\n');
                before = continuation;
                width = 0;
            }
            sb.append(before).append(word);
            width += before.length() + word.length();
            before = " ";
        }
        sb.append('\n');
    }
}
