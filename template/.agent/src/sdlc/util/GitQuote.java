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

    // The name a quoted text stands for, read up to its closing quote exactly as git reads it; null where git refuses the quoting.
    public static String unquote(String quoted) {
        if (!quoted.startsWith("\"")) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 1; i < quoted.length(); i++) {
            char c = quoted.charAt(i);
            if (c == '"') return name(out.toByteArray());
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

    // The bytes of a name read as UTF-8; a byte that is no part of UTF-8 becomes a control character (0x80 to 0x9F, so 0x85 stays NEL),
    // and a name with such a byte is refused as a name with a control character.
    public static String name(byte[] bytes) {
        String decoded = new String(bytes, StandardCharsets.UTF_8);
        if (decoded.indexOf('\uFFFD') < 0) return decoded;
        // A literal U+FFFD is valid. Use the decoder to locate only the invalid bytes.
        StringBuilder out = new StringBuilder();
        java.nio.charset.CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder();
        java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(bytes);
        java.nio.CharBuffer chars = java.nio.CharBuffer.allocate(bytes.length + 1);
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

    private static boolean octal(char c) {
        return c >= '0' && c <= '7';
    }
}
