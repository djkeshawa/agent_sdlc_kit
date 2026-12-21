package sdlc.util;

import java.io.PrintStream;
import java.nio.charset.Charset;

public final class SafeOut extends PrintStream {
    private final PrintStream to;

    private SafeOut(PrintStream to) {
        super(to, true, Charset.defaultCharset());
        this.to = to;
    }

    public static PrintStream stream(PrintStream to) {
        return to instanceof SafeOut ? to : new SafeOut(to);
    }

    public static boolean unprintable(int codePoint) {
        if (codePoint >= ' ' && codePoint <= '~') return false;
        int type = Character.getType(codePoint);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
                || type == Character.SURROGATE || type == Character.UNASSIGNED || type == Character.PRIVATE_USE;
    }

    public static boolean hasUnprintable(String text) {
        for (int i = 0; i < text.length();) {
            int c = text.codePointAt(i);
            if (unprintable(c)) return true;
            i += Character.charCount(c);
        }
        return false;
    }

    // A file name a reader of lines may cut in two: git output without -z, a message, a list of names. U+FFFD counts too: Java
    // reads a name whose bytes are no UTF-8 with it, and writing that name back would make a different file.
    public static boolean breaksLine(String name) {
        return name.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029 || c == 0xFFFD);
    }

    // One line of printable signs: a line break, a tab or a character that is not printed shows as ?, and so does U+FFFD.
    public static String oneLine(String text) {
        return printable(text, "").replace('\uFFFD', '?');
    }

    public static String abbreviate(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max) + "...";
    }

    public static String clean(String text) {
        return text == null ? "null" : printable(text, "\n\t");
    }

    public static String printable(String text, String keep) {
        StringBuilder out = null;
        for (int i = 0; i < text.length();) {
            int c = text.codePointAt(i);
            if (unprintable(c) && keep.indexOf(c) < 0) {
                if (out == null) out = new StringBuilder(text.length()).append(text, 0, i);
                out.append('?');
            } else if (out != null) out.appendCodePoint(c);
            i += Character.charCount(c);
        }
        return out == null ? text : out.toString();
    }

    @Override
    public void print(String s) {
        flush();
        to.print(clean(s));
    }

    @Override
    public void print(Object o) {
        print(String.valueOf(o));
    }

    @Override
    public void print(char c) {
        print(String.valueOf(c));
    }

    @Override
    public void print(char[] s) {
        print(new String(s));
    }
}
