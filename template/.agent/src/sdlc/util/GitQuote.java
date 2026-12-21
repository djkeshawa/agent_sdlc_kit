package sdlc.util;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

// A file name as git writes it in a patch or in output without -z: "..." with C escapes, and octal for each byte that is not printable ASCII.
public final class GitQuote {
    private GitQuote() {
    }

    // The guard needs Git's exact quoting and preserves invalid UTF-8 as control characters.
    public static String unquote(String quoted) {
        int end = quoted.startsWith("\"") ? end(quoted) : -1;
        return end < 0 ? null : decode(quoted, end - 1, true);
    }

    // The displayed hunk also accepts truncated headers and unfamiliar escapes in a partial patch.
    public static String hunkPath(String quoted) {
        if (!quoted.startsWith("\"")) return quoted;
        int end = end(quoted);
        if (end < 0) end = quoted.length();
        if (end > 1 && quoted.charAt(end - 1) == '"') end--;
        return decode(quoted, end, false);
    }

    // Octal escapes represent bytes, not characters. Encode the whole span once and undo escapes in place.
    private static String decode(String quoted, int end, boolean strict) {
        byte[] bytes = quoted.substring(1, end).getBytes(StandardCharsets.UTF_8);
        int n = 0;
        for (int i = 0; i < bytes.length; i++) {
            int c = bytes[i];
            if (c == '\\' && i + 1 < bytes.length) {
                c = bytes[++i];
                int simple = "abtnvfr".indexOf(c);
                if (simple >= 0) c = 7 + simple;
                else if (c >= '0' && c <= (strict ? '3' : '7') && i + 2 < bytes.length && octal(bytes[i + 1]) && octal(bytes[i + 2])) {
                    c = (c - '0') << 6 | (bytes[i + 1] - '0') << 3 | (bytes[i + 2] - '0');
                    i += 2;
                } else if (strict && c != '"' && c != '\\') return null;
            }
            bytes[n++] = (byte) c;
        }
        return strict ? name(bytes, 0, n) : new String(bytes, 0, n, StandardCharsets.UTF_8);
    }

    // The bytes of a name read as UTF-8; a byte that is no part of UTF-8 becomes a control character (0x80 to 0x9F, so 0x85 stays NEL),
    // and a name with such a byte is refused as a name with a control character.
    public static String name(byte[] bytes) {
        return name(bytes, 0, bytes.length);
    }

    public static String name(byte[] bytes, int offset, int length) {
        String decoded = new String(bytes, offset, length, StandardCharsets.UTF_8);
        if (decoded.indexOf('\uFFFD') < 0) return decoded;
        // A literal U+FFFD is valid. Use the decoder to locate only the invalid bytes.
        StringBuilder out = new StringBuilder();
        java.nio.charset.CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder();
        java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(bytes, offset, length);
        java.nio.CharBuffer chars = java.nio.CharBuffer.allocate(length + 1);
        while (in.hasRemaining()) {
            java.nio.charset.CoderResult r = utf8.decode(in, chars, true);
            out.append(chars.flip());
            chars.clear();
            if (r.isError()) {
                for (int b = 0; b < r.length(); b++) out.append((char) (0x80 | in.get() & 0x1f));
            }
        }
        return out.toString();
    }

    // The names of git output with -z, each read as name() reads it: git ends each with NUL and quotes none.
    public static List<String> names(byte[] out) {
        List<String> names = new ArrayList<>();
        each(out, bytes -> names.add(name(bytes)));
        return names;
    }

    // Some callers need the original bytes, including names the local file system cannot spell.
    public static void each(byte[] out, Consumer<byte[]> use) {
        int from = 0;
        for (int i = 0; i <= out.length; i++) {
            if (i < out.length && out[i] != 0) continue;
            if (i > from) use.accept(Arrays.copyOfRange(out, from, i));
            from = i + 1;
        }
    }

    // A name as one line that git reads back byte for byte (git hash-object --stdin-paths): quoted only where a plain line would
    // lose it, at a control byte (LF ends the line, a CR before it is dropped) or a leading quote, which git unquotes.
    public static byte[] line(byte[] name) {
        boolean plain = name.length > 0 && name[0] != '"';
        for (byte b : name) plain &= (b & 0xff) >= 0x20 && b != 0x7f;
        if (plain) return name.clone();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('"');
        for (byte b : name) {
            int c = b & 0xff;
            if (c == '"' || c == '\\') out.write('\\');
            if (c < 0x20 || c == 0x7f) {
                out.write('\\');
                out.write('0' + (c >> 6));
                out.write('0' + ((c >> 3) & 7));
                out.write('0' + (c & 7));
            } else out.write(c);
        }
        out.write('"');
        return out.toByteArray();
    }

    // Where a quoted name ends: the index after its closing quote, or -1.
    public static int end(String quoted) {
        for (int i = 1; i < quoted.length(); i++) {
            if (quoted.charAt(i) == '\\') i++;
            else if (quoted.charAt(i) == '"') return i + 1;
        }
        return -1;
    }

    private static boolean octal(byte c) {
        return c >= '0' && c <= '7';
    }
}
