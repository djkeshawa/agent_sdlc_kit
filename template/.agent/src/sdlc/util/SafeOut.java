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
        int type = Character.getType(codePoint);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
                || type == Character.SURROGATE || type == Character.UNASSIGNED || type == Character.PRIVATE_USE;
    }

    // A file name a reader of lines may cut in two: git output without -z, a message, a list of names. U+FFFD counts too: Java
    // reads a name whose bytes are no UTF-8 with it, and writing that name back would make a different file. So does a lone
    // surrogate (\ud800 in JSON), which no file name can hold and which Java writes as U+FFFD.
    public static boolean breaksLine(String name) {
        return name.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029 || c == 0xFFFD || c >= 0xD800 && c <= 0xDFFF);
    }

    // Java reads file names in the character set of the locale: under LANG=C every sign beyond ASCII comes as U+FFFD, a name in
    // UTF-8 too. Such a name read from the disk is refused for the locale, and not called a control character unless it has one.
    // Windows hands Java its names in UTF-16, whatever the locale: a U+FFFD there is in the name itself.
    public static boolean localeLoses(String name) {
        if (java.io.File.separatorChar == '\\') return false;
        Charset names;
        try {
            names = Charset.forName(System.getProperty("sun.jnu.encoding", "UTF-8"));
        } catch (RuntimeException e) {
            names = null;
        }
        return name.indexOf(0xFFFD) >= 0 && !java.nio.charset.StandardCharsets.UTF_8.equals(names) && !breaksLine(name.replace((char) 0xFFFD, '?'));
    }

    public static String nameProblem(String name) {
        return localeLoses(name) ? "has a name Java cannot read in this locale, which spells file names in " + System.getProperty("sun.jnu.encoding")
                + " (shown as ?): run it again under a UTF-8 locale, such as LANG=C.UTF-8" : "has a line break or a control character in its name (shown as ?)";
    }

    // One line of printable signs: a line break, a tab or a character that is not printed shows as ?, and so does U+FFFD.
    public static String oneLine(String text) {
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(c -> out.appendCodePoint(unprintable(c) || c == 0xFFFD ? '?' : c));
        return out.toString();
    }

    public static String clean(String text) {
        if (text == null) return "null";
        if (text.codePoints().noneMatch(c -> c != '\n' && c != '\t' && unprintable(c))) return text;
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            if (c != '\n' && c != '\t' && unprintable(c)) out.append('?');
            else out.appendCodePoint(c);
        });
        return out.toString();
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
