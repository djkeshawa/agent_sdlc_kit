package sdlc.util;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ShellWords {
    private ShellWords() {}

    public static String join(List<String> argv) {
        StringBuilder sb = new StringBuilder();
        for (String a : argv) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(a.matches("[A-Za-z0-9_./:=@%+,-]+") ? a : "'" + a.replace("'", "'\\''") + "'");
        }
        return sb.toString();
    }

    public static List<List<String>> commands(String line) {
        return commands(line, false);
    }

    // Where a command stands in the line: how many subshells hold it (( ) and $(...)), the operator after it (";", "&&", "||", "|",
    // "&", a line break "\n", "(" or ")", or "" at the end), and whether a ( opened just before it.
    public record Link(int level, String after, boolean opens) {}

    public static List<Link> links(String line, boolean posix) {
        List<Link> links = new ArrayList<>();
        split(line, posix, links);
        return links;
    }

    public static List<List<String>> commands(String line, boolean posix) {
        return split(line, posix, null);
    }

    private static List<List<String>> split(String line, boolean posix, List<Link> links) {
        List<List<String>> out = new ArrayList<>();
        int level = 0;
        boolean opens = false;
        List<String> words = new ArrayList<>();
        StringBuilder w = new StringBuilder();
        boolean inWord = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '$' && i + 1 < line.length() && line.charAt(i + 1) == '\'') {
                i = ansiC(line, i + 2, w); // $'...': the shell decodes \x2e, \056, ... before running the command
                inWord = true;
            } else if (c == '\\' && i + 1 < line.length() && line.charAt(i + 1) == '\n') {
                i++; // a backslash at the end of a line joins the next line to it: the shell drops both
            } else if (c == '$' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                inWord = true;
            } else if (c == '\'') {
                int end = line.indexOf('\'', i + 1);
                if (end < 0) end = line.length();
                w.append(line, i + 1, end);
                i = end;
                inWord = true;
            } else if (c == '"') {
                int j = i + 1;
                while (j < line.length() && line.charAt(j) != '"') {
                    if (line.charAt(j) == '\\' && j + 1 < line.length() && line.charAt(j + 1) == '\n') {
                        j += 2;
                        continue;
                    }
                    if (line.charAt(j) == '\\' && j + 1 < line.length()) j++;
                    w.append(line.charAt(j));
                    j++;
                }
                i = j;
                inWord = true;
            } else if (c == '\\' && i + 1 < line.length() && (posix || " \t\"'\\$`;&|()<>\n".indexOf(line.charAt(i + 1)) >= 0)) {
                w.append(line.charAt(++i));
                inWord = true;
            } else if (c == ';' || c == '|' || c == '&' || c == '\n' || c == '(' || c == ')') {
                if (c == '&' && i + 1 < line.length() && line.charAt(i + 1) == '>') {
                    flush(words, w, inWord);
                    inWord = false;
                    words.add("&>");
                    i++;
                    continue;
                }
                flush(words, w, inWord);
                inWord = false;
                if (!words.isEmpty()) {
                    out.add(words);
                    if (links != null) {
                        boolean twice = (c == '&' || c == '|') && i + 1 < line.length() && line.charAt(i + 1) == c;
                        links.add(new Link(level, twice ? "" + c + c : String.valueOf(c), opens));
                    }
                    opens = false;
                }
                if (c == '(') {
                    level++;
                    opens = true;
                } else if (c == ')') {
                    level = Math.max(0, level - 1);
                }
                words = new ArrayList<>();
            } else if (c == '>' || c == '<') {
                String digit = inWord && w.toString().matches("[0-9]") ? w.toString() : "";
                if (!digit.isEmpty()) {
                    w.setLength(0);
                    inWord = false;
                }
                flush(words, w, inWord);
                inWord = false;
                String op = digit + c;
                if (i + 1 < line.length() && line.charAt(i + 1) == c) {
                    op += c;
                    i++;
                }
                if (i + 1 < line.length() && line.charAt(i + 1) == '&') {
                    i++;
                    int from = i + 1;
                    while (i + 1 < line.length() && (Character.isDigit(line.charAt(i + 1)) || line.charAt(i + 1) == '-')) i++; // >&2, <&-
                    if (op.equals(digit + "<")) { // N<&M: N reads what M holds
                        words.add(op + "&");
                        words.add(line.substring(from, i + 1));
                    }
                    continue;
                }
                if (c == '<' && op.endsWith("<<") && i + 1 < line.length() && line.charAt(i + 1) == '<') {
                    words.add(op + "<"); // a here-string: the word after it is text fed to the command
                    i++;
                    continue;
                }
                boolean plainIn = c == '<' && op.equals(digit + "<") && !(i + 1 < line.length() && "<>(".indexOf(line.charAt(i + 1)) >= 0);
                if (c == '>' || plainIn) words.add(op); // < FILE: the word after it is the file the command reads
            } else if (Character.isWhitespace(c)) {
                flush(words, w, inWord);
                inWord = false;
            } else {
                w.append(c);
                inWord = true;
            }
        }
        flush(words, w, inWord);
        if (!words.isEmpty()) {
            out.add(words);
            if (links != null) links.add(new Link(level, "", opens));
        }
        return out;
    }

    // $'...' as bash 5 reads it: the text ends at the first quote no backslash escapes, and its escapes give bytes. A NUL byte ends
    // the text there; a byte that is no part of UTF-8 becomes a control character (0x80 to 0x9F; \x85 stays NEL), so a name
    // with such a byte is refused as a name with a control character.
    static int ansiC(String line, int j, StringBuilder w) {
        int end = j;
        while (end < line.length() && line.charAt(end) != '\'') end += line.charAt(end) == '\\' ? 2 : 1;
        end = Math.min(end, line.length());
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        String s = line.substring(j, end);
        for (int i = 0; i < s.length(); i++) {
            char d = s.charAt(i);
            if (d != '\\' || i + 1 == s.length()) {
                int cp = s.codePointAt(i);
                out.writeBytes(new String(Character.toChars(cp)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                i += Character.charCount(cp) - 1;
                continue;
            }
            char e = s.charAt(++i);
            int simple = "abeEfnrtv\\'\"?".indexOf(e);
            int k = i + 1;
            if (simple >= 0) {
                out.write(new byte[] {7, 8, 27, 27, 12, 10, 13, 9, 11, '\\', '\'', '"', '?'}[simple]);
            } else if (e >= '0' && e <= '7') {
                k = i;
                while (k < s.length() && k < i + 3 && s.charAt(k) >= '0' && s.charAt(k) <= '7') k++;
                out.write(Integer.parseInt(s.substring(i, k), 8) & 0xff);
                i = k - 1;
            } else if (e == 'x' && k < s.length() && s.charAt(k) == '{') { // \x{HEX}: every hex digit, cut to one byte; the } is optional, no digit is a NUL
                int v = 0;
                for (k++; k < s.length() && hex(s.charAt(k)) >= 0; k++) v = (v << 4 | hex(s.charAt(k))) & 0xff;
                if (k < s.length() && s.charAt(k) == '}') k++;
                out.write(v);
                i = k - 1;
            } else if (e == 'x' || e == 'u' || e == 'U') {
                int max = e == 'x' ? 2 : e == 'u' ? 4 : 8;
                while (k < s.length() && k < i + 1 + max && hex(s.charAt(k)) >= 0) k++;
                if (k == i + 1) {
                    out.write('\\');
                    out.write(e);
                    continue;
                }
                long v = Long.parseLong(s.substring(i + 1, k), 16);
                i = k - 1;
                if (e == 'x' || v < 0x80) out.write((int) v & 0xff);
                else if (v > Character.MAX_CODE_POINT || v >= 0xD800 && v <= 0xDFFF) out.write(0x80); // bash writes bytes that are no UTF-8: read as a control character, refused
                else out.writeBytes(new String(Character.toChars((int) v)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } else if (e == 'c' && i + 1 < s.length()) { // \cX is X & 0x1f (\c? is DEL) on the first byte of X; \c\\ takes both backslashes
                int cp = s.codePointAt(++i);
                byte[] b = new String(Character.toChars(cp)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (cp == '\\' && i + 1 < s.length() && s.charAt(i + 1) == '\\') i++;
                else i += Character.charCount(cp) - 1;
                out.write(cp == '?' ? 0x7f : b[0] & 0x1f);
                out.write(b, 1, b.length - 1);
            } else { // bash keeps the backslash of an escape it does not know
                int cp = s.codePointAt(i);
                out.write('\\');
                out.writeBytes(new String(Character.toChars(cp)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                i += Character.charCount(cp) - 1;
            }
        }
        byte[] bytes = out.toByteArray();
        int nul = 0;
        while (nul < bytes.length && bytes[nul] != 0) nul++;
        w.append(GitQuote.name(java.util.Arrays.copyOf(bytes, nul)));
        return end;
    }

    // An ASCII hex digit, as bash's ISXDIGIT: Character.digit would also take other scripts' digits
    private static int hex(char c) {
        return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
    }

    public static List<String> braces(String word) {
        List<String> out = new ArrayList<>();
        expandBraces(word, out);
        return out.isEmpty() ? List.of(word) : out;
    }

    private static final Pattern RANGE = Pattern.compile("^(-?\\d+|[A-Za-z])\\.\\.(-?\\d+|[A-Za-z])$");

    private static void expandBraces(String s, List<String> out) {
        if (out.size() > 256) return;
        int depth = 0, open = -1, dollar = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '{' && i > 0 && s.charAt(i - 1) == '$') {
                dollar++;
            } else if (c == '{') {
                if (depth++ == 0) open = i;
            } else if (c == '}' && dollar > 0 && depth == 0) {
                dollar--;
            } else if (c == '}' && depth > 0 && --depth == 0) {
                String inner = s.substring(open + 1, i), head = s.substring(0, open), tail = s.substring(i + 1);
                List<String> parts = splitTopLevel(inner);
                if (parts.size() > 1) {
                    for (String p : parts) expandBraces(head + p + tail, out);
                    return;
                }
                Matcher m = RANGE.matcher(inner);
                if (m.matches()) {
                    boolean letters = !Character.isDigit(m.group(1).charAt(m.group(1).length() - 1));
                    int a = letters ? m.group(1).charAt(0) : Integer.parseInt(m.group(1));
                    int b = letters ? m.group(2).charAt(0) : Integer.parseInt(m.group(2));
                    int step = a <= b ? 1 : -1;
                    for (int v = a, n = 0; n < 64; v += step, n++) {
                        expandBraces(head + (letters ? String.valueOf((char) v) : String.valueOf(v)) + tail, out);
                        if (v == b) break;
                    }
                    return;
                }
            }
        }
        out.add(s);
    }

    private static List<String> splitTopLevel(String inner) {
        List<String> parts = new ArrayList<>();
        int depth = 0, start = 0;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') depth--;
            else if (c == ',' && depth == 0) {
                parts.add(inner.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(inner.substring(start));
        return parts;
    }

    // An unquoted < or > never reaches a word's text (it is read as a redirection), so a word that reads as one came from quotes or
    // a backslash ('>', \>): it is kept quoted, an argument like any other, so no rule takes it, and the word after it, for a redirection.
    private static final Pattern OPERATOR_TEXT = Pattern.compile("^[0-9]*(>>?|>\\||&>>?|<>|>&|<&|<<<|<<-?|<)$");

    private static void flush(List<String> words, StringBuilder w, boolean inWord) {
        if (inWord) words.add(OPERATOR_TEXT.matcher(w).matches() ? "'" + w + "'" : w.toString());
        w.setLength(0);
    }

    private static final Pattern LITERAL_HEREDOC = Pattern.compile("<<-?[ \\t]*(?:'([^'\\n]+)'|\"([^\"\\n]+)\"|\\\\(\\w+))");

    public static String stripLiteralHeredocs(String line) {
        StringBuilder sb = new StringBuilder();
        Matcher m = LITERAL_HEREDOC.matcher(line);
        int pos = 0;
        while (pos < line.length() && m.find(pos)) {
            String word = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
            int bodyStart = line.indexOf('\n', m.end());
            if (bodyStart < 0) break;
            int k = bodyStart + 1, after = -1;
            while (k <= line.length()) {
                int e = line.indexOf('\n', k);
                String l = line.substring(k, e < 0 ? line.length() : e);
                if (l.strip().equals(word)) {
                    after = e < 0 ? line.length() : e;
                    break;
                }
                if (e < 0) break;
                k = e + 1;
            }
            if (after < 0) break;
            sb.append(line, pos, bodyStart);
            pos = after;
        }
        return sb.append(line.substring(Math.min(pos, line.length()))).toString();
    }

    public static List<String> liveSubstitutions(String line) {
        List<String> out = new ArrayList<>();
        String s = stripLiteralHeredocs(line);
        boolean dq = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '\'' && !dq) {
                int end = s.indexOf('\'', i + 1);
                if (end < 0) break;
                i = end;
            } else if (c == '"') {
                dq = !dq;
            } else if (c == '`') {
                int end = i + 1;
                while (end < s.length() && s.charAt(end) != '`') end += s.charAt(end) == '\\' ? 2 : 1;
                out.add(s.substring(i + 1, Math.min(end, s.length())));
                i = end;
            } else if (c == '$' && arithmetic(s, i)) {
                i += 2; // $((...)) is arithmetic: only the $(...) and `...` in it run
            } else if (c == '$' && i + 1 < s.length() && s.charAt(i + 1) == '(') {
                int depth = 1, j = i + 2;
                while (j < s.length() && depth > 0) {
                    if (s.charAt(j) == '(') depth++;
                    if (s.charAt(j) == ')') depth--;
                    j++;
                }
                out.add(s.substring(i + 2, Math.max(i + 2, depth == 0 ? j - 1 : j)));
                i = j - 1;
            }
        }
        return out;
    }

    public static List<String> substitutions(String line) {
        List<String> out = new ArrayList<>();
        Matcher back = Pattern.compile("`([^`]*)`").matcher(line);
        while (back.find()) out.add(back.group(1));
        int i = line.indexOf("$(");
        while (i >= 0) {
            if (arithmetic(line, i)) { // $((...)) is arithmetic: only the $(...) and `...` in it run
                i = line.indexOf("$(", i + 3);
                continue;
            }
            int depth = 1;
            int j = i + 2;
            while (j < line.length() && depth > 0) {
                if (line.charAt(j) == '(') depth++;
                if (line.charAt(j) == ')') depth--;
                j++;
            }
            out.add(line.substring(i + 2, Math.max(i + 2, j - 1)));
            i = line.indexOf("$(", j);
        }
        return out;
    }

    /** Whether the $(( at at is arithmetic, as bash reads it: the ( it opens with closes just before the ) of the $( does, and
     *  nothing in it is quoted. Otherwise ($((cd a); ls)) it is a $(...) whose commands start with a subshell. */
    public static boolean arithmetic(String s, int at) {
        return arithmeticEnd(s, at) > 0;
    }

    // the index after the )) that ends the arithmetic $(( at at, or -1 where it is none
    private static int arithmeticEnd(String s, int at) {
        if (!s.startsWith("$((", at)) return -1;
        int depth = 0;
        for (int j = at + 1; j < s.length(); j++) {
            char c = s.charAt(j);
            if (c == '\\' || c == '\'' || c == '"' || c == '`') return -1;
            if (c == '(') depth++;
            else if (c == ')' && --depth == 1) return j + 1 < s.length() && s.charAt(j + 1) == ')' ? j + 2 : -1;
        }
        return -1;
    }

    /** The text with each arithmetic $((...)) left out but for the $(...) in it, which run: the * and [ ] of arithmetic are no
     *  pattern, and its names no file ($((3 * 2)) names no file; $(( $(cat x) )) runs cat x). */
    public static String withoutArithmetic(String s) {
        int at = s.indexOf("$((");
        if (at < 0) return s;
        StringBuilder out = new StringBuilder();
        int from = 0;
        for (; at >= 0; at = s.indexOf("$((", at + 1)) {
            if (at < from) continue;
            int end = arithmeticEnd(s, at);
            if (end < 0) continue;
            out.append(s, from, at).append(' ');
            for (String sub : substitutions(s.substring(at + 3, end - 2))) out.append("$(").append(sub).append(") ");
            from = end;
        }
        return out.append(s, from, s.length()).toString();
    }
}
