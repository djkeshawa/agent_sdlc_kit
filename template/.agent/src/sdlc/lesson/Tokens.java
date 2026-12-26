package sdlc.lesson;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

// A source text as its words, numbers, strings and signs. Comments and layout are left out, so a check sees code and not how it is written.
final class Tokens {
    enum Kind { WORD, NUMBER, STRING, SIGN }

    // text: of a string without its quotes, so 'x' and "x" are the same. newLine: the first token of its line.
    record Token(Kind kind, String text, int start, int end, int line, boolean newLine) {}

    // How a language marks comments and strings. In a style whose lines end statements, no wildcard runs over the end of a line.
    enum Style {
        C, SCRIPT, HASH, MARKUP, SQL, TEXT;

        boolean linesEnd() {
            return this == HASH || this == TEXT;
        }
    }

    private static final Set<String> C = Set.of("java", "kt", "kts", "groovy", "gradle", "scala", "go", "rs", "c", "h", "cc", "cpp", "hpp", "cs", "swift", "php", "dart", "proto", "jenkinsfile");
    private static final Set<String> SCRIPT = Set.of("js", "jsx", "ts", "tsx", "mjs", "cjs", "mts", "cts", "vue", "svelte");
    private static final Set<String> HASH = Set.of("py", "sh", "bash", "yml", "yaml", "properties", "toml", "rb", "tf", "conf", "cfg", "ini", "dockerfile", "makefile");
    private static final Set<String> MARKUP = Set.of("xml", "html", "htm", "xhtml", "svg");
    // Two signs or more that are one operator, the longest first: "= null" must not be found inside "== null".
    private static final List<String> OPERATORS = List.of("...", "===", "!==", "==", "!=", "<=", ">=", "&&", "||", "->", "=>", "::", "++", "--", "+=", "-=", "*=", "/=", "?.", "??");
    private static final Set<String> BEFORE_REGEX = Set.of("return", "typeof", "case", "in", "of", "await");

    // Of a path or a glob; of *.{ts,tsx} by the first of its endings.
    static Style style(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        String ext = name.substring(name.lastIndexOf('.') + 1).replaceFirst("^\\{([^,}]*).*", "$1");
        if (C.contains(ext)) return Style.C;
        if (SCRIPT.contains(ext)) return Style.SCRIPT;
        if (HASH.contains(ext) || name.startsWith("dockerfile")) return Style.HASH;
        if (MARKUP.contains(ext)) return Style.MARKUP;
        return ext.equals("sql") ? Style.SQL : Style.TEXT;
    }

    // Paths to try a check on for a glob: the glob itself, or one of each style where it names no kind of file (src/main/**).
    static List<String> samples(String glob) {
        String name = glob.substring(glob.lastIndexOf('/') + 1), end = name.substring(name.lastIndexOf('.') + 1);
        boolean kind = style(glob) != Style.TEXT || name.contains(".") && !end.endsWith("*");
        return kind ? List.of(glob) : List.of("x.java", "x.ts", "x.yml", "x.xml", "x.sql", "x.txt");
    }

    private final String s;
    private final Style style;
    private final boolean pattern;
    private final List<Token> out = new ArrayList<>();
    private int line = 1;
    private boolean fresh = true;

    private Tokens(String s, Style style, boolean pattern) {
        this.s = s;
        this.style = style;
        this.pattern = pattern;
    }

    static List<Token> of(String text, Style style) {
        return new Tokens(text, style, false).read();
    }

    // A check is read as the language of the files it is for, but for its own $NAMES and a # or // in it, which are no comment there.
    static List<Token> pattern(String text, Style style) {
        return new Tokens(text, style, true).read();
    }

    private List<Token> read() {
        for (int i = 0; i < s.length();) {
            char c = s.charAt(i);
            if (c == '\n') {
                line++;
                fresh = true;
                i++;
            } else if (Character.isWhitespace(c)) i++;
            else {
                int comment = pattern ? -1 : comment(i);
                i = comment >= 0 ? skip(i, comment) : token(i, c);
            }
        }
        return out;
    }

    private int skip(int from, int to) {
        for (int i = from; i < to; i++) if (s.charAt(i) == '\n') {
            line++;
            fresh = true;
        }
        return to;
    }

    // Where the comment that starts here ends, or -1.
    private int comment(int i) {
        return switch (style) {
            case C, SCRIPT -> s.startsWith("//", i) ? lineEnd(i) : s.startsWith("/*", i) ? after("*/", i + 2) : -1;
            case SQL -> s.startsWith("--", i) ? lineEnd(i) : s.startsWith("/*", i) ? after("*/", i + 2) : -1;
            case HASH -> s.charAt(i) == '#' && (i == 0 || Character.isWhitespace(s.charAt(i - 1))) ? lineEnd(i) : -1;
            case MARKUP -> s.startsWith("<!--", i) ? after("-->", i + 4) : -1;
            case TEXT -> -1;
        };
    }

    private int lineEnd(int i) {
        int end = s.indexOf('\n', i);
        return end < 0 ? s.length() : end;
    }

    private int after(String mark, int from) {
        int at = s.indexOf(mark, from);
        return at < 0 ? s.length() : at + mark.length();
    }

    private int token(int i, char c) {
        int end = string(i, c);
        if (end > i) return end;
        if (Character.isDigit(c)) {
            end = i + 1;
            while (end < s.length() && (Character.isLetterOrDigit(s.charAt(end)) || s.charAt(end) == '_' || s.charAt(end) == '.' && end + 1 < s.length() && Character.isDigit(s.charAt(end + 1)))) end++;
            return add(Kind.NUMBER, s.substring(i, end), i, end);
        }
        if (Character.isJavaIdentifierStart(c) && (c != '$' || style == Style.C || style == Style.SCRIPT || pattern)) {
            end = i + 1;
            while (end < s.length() && Character.isJavaIdentifierPart(s.charAt(end))) end++;
            return add(Kind.WORD, s.substring(i, end), i, end);
        }
        for (String op : OPERATORS) if (s.startsWith(op, i)) return add(Kind.SIGN, op, i, i + op.length());
        end = i + Character.charCount(s.codePointAt(i));
        return add(Kind.SIGN, s.substring(i, end), i, end);
    }

    private int add(Kind kind, String text, int start, int end) {
        if (style == Style.C && kind == Kind.WORD && Character.isUpperCase(text.charAt(0))) unqualify();
        out.add(new Token(kind, text, start, end, line, fresh));
        fresh = false;
        return kind == Kind.STRING ? skip(start, end) : end;
    }

    // java.math.BigDecimal is read as BigDecimal: the package in front of a type, two names or more in small letters, says nothing new.
    private void unqualify() {
        int from = out.size();
        while (from >= 2 && out.get(from - 1).text.equals(".") && out.get(from - 2).kind == Kind.WORD && Character.isLowerCase(out.get(from - 2).text.charAt(0))) from -= 2;
        if (out.size() - from < 4 || from > 0 && out.get(from - 1).text.equals(".")) return;
        fresh |= out.get(from).newLine;
        out.subList(from, out.size()).clear();
    }

    // The end of the string that starts here, once it is added; i where none does. A quote that nothing closes on its line is a sign.
    private int string(int i, char c) {
        if (style == Style.TEXT) return i;
        if (c == '/' && style == Style.SCRIPT && regexMayStart()) {
            int end = regex(i);
            return end < 0 ? i : add(Kind.STRING, s.substring(i, end), i, end);
        }
        if (c != '"' && c != '\'' && c != '`' || c == '`' && style != Style.C && style != Style.SCRIPT || c == '\'' && style == Style.MARKUP) return i;
        String triple = String.valueOf(c).repeat(3);
        if (c != '`' && (style == Style.C || style == Style.HASH) && s.startsWith(triple, i)) {
            int end = after(triple, i + 3);
            return add(Kind.STRING, s.substring(Math.min(i + 3, end), Math.max(i + 3, end - 3)), i, end);
        }
        for (int at = i + 1; at < s.length(); at++) {
            char d = s.charAt(at);
            if (d == '\\' && style != Style.SQL) at++;
            else if (d == c) return add(Kind.STRING, s.substring(i + 1, at), i, at + 1);
            else if (d == '\n' && c != '`') return i;
        }
        return i;
    }

    private boolean regexMayStart() {
        if (out.isEmpty()) return true;
        Token last = out.get(out.size() - 1);
        return last.kind == Kind.SIGN ? !last.text.equals(")") && !last.text.equals("]") && !last.text.equals("}") : last.kind == Kind.WORD && BEFORE_REGEX.contains(last.text);
    }

    private int regex(int i) {
        boolean set = false;
        for (int at = i + 1; at < s.length(); at++) {
            char c = s.charAt(at);
            if (c == '\n') return -1;
            if (c == '\\') at++;
            else if (c == '[') set = true;
            else if (c == ']') set = false;
            else if (c == '/' && !set) {
                int end = at + 1;
                while (end < s.length() && Character.isLetter(s.charAt(end))) end++;
                return end;
            }
        }
        return -1;
    }
}
