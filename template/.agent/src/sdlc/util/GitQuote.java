package sdlc.util;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

// A file name as git writes it in a patch or in output without -z: "..." with C escapes, and octal for each byte that is not printable ASCII.
public final class GitQuote {
    private GitQuote() {
    }

    // The name a quoted text stands for, read up to its closing quote exactly as git reads it; null where git refuses the quoting.
    public static String unquote(String quoted) {
        if (!quoted.startsWith("\"")) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 1; i < quoted.length(); i++) {
            char c = quoted.charAt(i);
            if (c == '"') return out.toString(StandardCharsets.UTF_8);
            if (c != '\\') {
                int cp = quoted.codePointAt(i);
                out.writeBytes(new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8));
                i += Character.charCount(cp) - 1;
                continue;
            }
            if (++i == quoted.length()) return null;
            char e = quoted.charAt(i);
            int simple = "abtnvfr\\\"".indexOf(e);
            if (simple >= 0) {
                out.write(new byte[] {7, 8, 9, 10, 11, 12, 13, '\\', '"'}[simple]);
            } else if (e >= '0' && e <= '3' && i + 2 < quoted.length() && octal(quoted.charAt(i + 1)) && octal(quoted.charAt(i + 2))) {
                out.write((e - '0') << 6 | (quoted.charAt(i + 1) - '0') << 3 | (quoted.charAt(i + 2) - '0'));
                i += 2;
            } else {
                return null;
            }
        }
        return null;
    }

    // Where a quoted name ends: the index after its closing quote, or -1.
    public static int end(String quoted) {
        for (int i = 1; i < quoted.length(); i++) {
            if (quoted.charAt(i) == '\\') i++;
            else if (quoted.charAt(i) == '"') return i + 1;
        }
        return -1;
    }

    private static boolean octal(char c) {
        return c >= '0' && c <= '7';
    }
}
