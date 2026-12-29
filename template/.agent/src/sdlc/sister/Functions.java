package sdlc.sister;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The functions of a file, each with the words of its code: names of what it calls, uses and is marked with. Comments and texts are left out, as
// two functions that do the same job share names, not prose. A light reading for a hint: what it cannot make out is no function.
final class Functions {
    private Functions() {}

    // line: where it starts, annotations included. at: the line of its name. lines: its code without comments and texts.
    record Function(String path, String name, int line, int at, Set<String> words, List<String> lines) {}

    private static final Set<String> BRACES = Set.of("java", "kt", "groovy", "scala", "go", "rs", "cs", "js", "jsx", "ts", "tsx", "mjs", "cjs", "mts", "cts");
    private static final Set<String> NOT_A_NAME = Set.of("if", "for", "while", "switch", "catch", "synchronized", "try", "else", "return", "new", "match", "when", "do", "with", "using", "lock", "class", "record", "enum", "interface", "pub", "crate", "impl");
    private static final int LONG = 100, LONG_LINE = 5_000, LARGE = 1 << 19;
    private static final Pattern WORD = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    // What stands before the { of a function: a name and its arguments, or a name that is given an arrow function.
    private static final Pattern NAMED = Pattern.compile("([A-Za-z_$][A-Za-z0-9_$]*)\\s*(?:<[^<>(){}]*>)?\\s*\\((?:[^()]++|\\((?:[^()]++|\\([^()]*+\\))*+\\))*+\\)[^()=;]*$"),
            ARROW = Pattern.compile("([A-Za-z_$][A-Za-z0-9_$]*)\\s*(?::[^=]*)?=\\s*(?:async\\s*)?(?:\\((?:[^()]++|\\([^()]*+\\))*+\\)|[A-Za-z_$][A-Za-z0-9_$]*)[^()=;]*=>\\s*$"),
            GIVEN = Pattern.compile("([A-Za-z_$][A-Za-z0-9_$]*)\\s*[=:]\\s*(?:async\\s+)?$"),
            DEF = Pattern.compile("^(\\s*)(?:async\\s+)?def\\s+([A-Za-z_][A-Za-z0-9_]*)");
    // Where a keyword starts a function, what stands after its name may hold anything: several results, a result with (), a = before the body.
    private static final Map<String, Pattern> KEYWORD = Map.of(
            "go", Pattern.compile("\\bfunc\\s+(?:\\([^()]*\\)\\s*)?([A-Za-z_][A-Za-z0-9_]*)\\s*[(\\[]"),
            "rs", Pattern.compile("\\bfn\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*[(<]"),
            "scala", Pattern.compile("\\bdef\\s+([A-Za-z_][A-Za-z0-9_]*)(?![\\s\\S]*\\b(?:def|val|var|class|object|trait|import)\\b)"));

    static boolean reads(String path) {
        String ext = ext(path);
        return ext.equals("py") || BRACES.contains(ext);
    }

    private static String ext(String path) {
        return path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    // A file with a very long line, such as a bundle, is no code of a person's and takes long to read.
    static List<Function> of(String path, String text) {
        if (text.length() > LARGE || text.lines().anyMatch(l -> l.length() > LONG_LINE)) return List.of();
        String code = code(text, ext(path));
        List<String> lines = List.of(code.split("\n", -1));
        return ext(path).equals("py") ? byIndent(path, lines, 0, lines.size()) : byBraces(path, code, lines);
    }

    private static Function function(String path, String name, int line, int at, int last, List<String> lines) {
        List<String> own = List.copyOf(lines.subList(line - 1, Math.min(last, lines.size())));
        Set<String> words = new HashSet<>();
        for (String l : own) words.addAll(words(l));
        words.remove(name);
        return new Function(path, name, line, at, words, own);
    }

    // Names of three signs and more.
    static Set<String> words(String line) {
        Set<String> words = new HashSet<>();
        Matcher m = WORD.matcher(line);
        while (m.find()) if (m.group().length() > 2) words.add(m.group());
        return words;
    }

    private static List<Function> byBraces(String path, String code, List<String> lines) {
        List<Function> out = new ArrayList<>();
        int start = 0, line = 1, startLine = 1, depth = 0, until = -1, from = 0, at = 0;
        String name = null, ext = ext(path);
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '\n') line++;
            if (c == '{') {
                if (until < 0) {
                    int begin = whole(code, start, i);
                    String head = code.substring(begin, i);
                    Matcher hit = head.length() < 2000 ? named(head, ext) : null;
                    if (hit != null) {
                        name = hit.group(1);
                        until = depth;
                        from = begin == start ? startLine : line - newlines(head.stripLeading());
                        at = line - newlines(head.substring(hit.start(1)));
                    }
                }
                depth++;
            } else if (c == '}') {
                depth--;
                if (until >= 0 && depth <= until) {
                    out.add(function(path, name, from, at, line, lines));
                    until = -1;
                }
            }
            if (until < 0 && (c == ';' || c == '{' || c == '}')) {
                start = i + 1;
                startLine = line;
                for (int k = start; k < code.length() && Character.isWhitespace(code.charAt(k)); k++) if (code.charAt(k) == '\n') startLine++;
            }
        }
        return out;
    }

    // A { or ; inside the brackets of the arguments, as in ({ id }) => {, cuts the head short: then it starts before those brackets.
    private static int whole(String code, int start, int end) {
        int open = 0, missing = 0;
        for (int i = start; i < end; i++) {
            if (code.charAt(i) == '(') open++;
            else if (code.charAt(i) == ')' && open-- == 0) {
                open = 0;
                missing++;
            }
        }
        if (missing == 0) return start;
        int i = start - 1;
        for (; i >= 0 && missing > 0 && end - i < 2000; i--) {
            if (code.charAt(i) == '(') missing--;
            else if (code.charAt(i) == ')') missing++;
        }
        if (missing > 0) return start;
        while (i >= 0 && ";{}".indexOf(code.charAt(i)) < 0) i--;
        return i + 1;
    }

    // A match whose first group is the name of the function that the { after this head opens; null where it opens none.
    private static Matcher named(String head, String ext) {
        Pattern keyword = KEYWORD.get(ext);
        Matcher m = (keyword != null ? keyword : head.contains("=>") ? ARROW : NAMED).matcher(head);
        if (!m.find() || keyword == null && NOT_A_NAME.contains(m.group(1))) return null;
        if (!m.group(1).equals("function")) return m;
        // exports.total = function (...) is total
        Matcher given = GIVEN.matcher(head.substring(0, m.start(1)));
        return given.find() ? given : m;
    }

    private static int newlines(String s) {
        return (int) s.chars().filter(x -> x == '\n').count();
    }

    private static List<Function> byIndent(String path, List<String> lines, int start, int stop) {
        List<Function> out = new ArrayList<>();
        for (int i = start; i < stop; i++) {
            Matcher m = DEF.matcher(lines.get(i));
            if (!m.find()) continue;
            int indent = m.group(1).length(), end = i + 1, depth = 0;
            for (int k = i; k < lines.size(); k++) {
                String l = lines.get(k);
                if (k > i && depth <= 0 && !l.isBlank() && indent(l) <= indent) break;
                depth += (int) (l.chars().filter(x -> x == '(' || x == '[' || x == '{').count() - l.chars().filter(x -> x == ')' || x == ']' || x == '}').count());
                if (!l.isBlank()) end = k + 1;
            }
            // a long function that holds others, such as one that sets up a server, is read as those
            List<Function> inner = end - i > LONG ? byIndent(path, lines, i + 1, end) : List.of();
            if (inner.isEmpty()) out.add(function(path, m.group(2), i + 1, i + 1, end, lines));
            else out.addAll(inner);
            i = end - 1;
        }
        return out;
    }

    private static int indent(String line) {
        return line.length() - line.stripLeading().length();
    }

    // The text without its comments and the insides of its strings, line by line as it was.
    static String code(String s, String ext) {
        boolean python = ext.equals("py"), letters = Set.of("java", "kt", "scala", "go", "rs", "cs").contains(ext);
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length();) {
            char c = s.charAt(i);
            int end = -1;
            if (python ? c == '#' : s.startsWith("//", i)) end = until(s, "\n", i, 0);
            else if (!python && s.startsWith("/*", i)) end = until(s, "*/", i + 2, 2);
            else if (s.startsWith("\"\"\"", i) || python && s.startsWith("'''", i)) end = until(s, s.substring(i, i + 3), i + 3, 3);
            else if (c == '"' || c == '\'' || c == '`' && !python) end = string(s, i, c, letters);
            if (end < 0) {
                out.append(c);
                i++;
                continue;
            }
            for (int k = i; k < end; k++) if (s.charAt(k) == '\n') out.append('\n');
            if (c == '"' || c == '\'' || c == '`') out.append('"');
            else out.append(' ');
            i = end;
        }
        return out.toString();
    }

    private static int until(String s, String mark, int from, int more) {
        int at = s.indexOf(mark, from);
        return at < 0 ? s.length() : at + more;
    }

    // -1: a quote that nothing closes on its line, or a lifetime of Rust. letters: ' holds one letter, as in Java, and no text.
    private static int string(String s, int i, char quote, boolean letters) {
        if (quote == '\'' && letters && !(i + 2 < s.length() && (s.charAt(i + 1) == '\\' || s.charAt(i + 2) == '\''))) return -1;
        for (int at = i + 1; at < s.length(); at++) {
            char d = s.charAt(at);
            if (d == '\\') at++;
            else if (d == quote) return at + 1;
            else if (d == '\n' && quote != '`') return -1;
        }
        return -1;
    }
}
