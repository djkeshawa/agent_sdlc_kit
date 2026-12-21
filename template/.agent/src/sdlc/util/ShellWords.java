package sdlc.util;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ShellWords {
    private ShellWords() {}

    private static final Pattern PLAIN = Pattern.compile("[A-Za-z0-9_./:=@%+,-]+");

    public static String join(List<String> argv) {
        StringBuilder sb = new StringBuilder();
        for (String a : argv) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(PLAIN.matcher(a).matches() ? a : "'" + a.replace("'", "'\\''") + "'");
        }
        return sb.toString();
    }

    public static List<List<String>> commands(String line) {
        return commands(line, false);
    }

    public static List<List<String>> commands(String line, boolean posix) {
        return commands(line, posix, false);
    }

    // A $ between single quotes is text for the program (sed -n '$p', awk '{print $NF}'), never a variable of this shell.
    // With literalDollars it is written as LITERAL_DOLLAR, so that the caller can tell it from a live one.
    public static final char LITERAL_DOLLAR = '\uE000';
    // With literalDollars, the word after <, << or <<< starts with INPUT_FILE: the command reads from it, it is no operand
    // (cp a b < c copies to b). The caller takes the mark off before any rule reads the word.
    public static final char INPUT_FILE = '\uE001';

    public static List<List<String>> commands(String line, boolean posix, boolean literalDollars) {
        if (literalDollars && (line.indexOf(LITERAL_DOLLAR) >= 0 || line.indexOf(INPUT_FILE) >= 0)) literalDollars = false; // a mark itself is typed: every $ counts as live, no word is marked
        List<List<String>> out = new ArrayList<>();
        List<String> words = new ArrayList<>();
        StringBuilder w = new StringBuilder();
        boolean inWord = false;
        boolean[] input = {false}; // the next word is the file of an input redirect
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            int arrayEnd;
            if (c == '$' && i + 1 < line.length() && line.charAt(i + 1) == '\'') {
                i = ansiC(line, i + 2, w); // $'...': the shell decodes \x2e, \056, ... before running the command
                inWord = true;
            } else if (c == '\\' && i + 1 < line.length() && line.charAt(i + 1) == '\n') {
                i++; // a backslash at the end of a line joins the next line to it: the shell drops both
            } else if (c == '$' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                inWord = true;
            } else if (c == '\'') {
                braceBefore(w, line, i + 1);
                int end = line.indexOf('\'', i + 1);
                if (end < 0) end = line.length();
                w.append(literalDollars ? line.substring(i + 1, end).replace('$', LITERAL_DOLLAR) : line.substring(i + 1, end));
                i = end;
                inWord = true;
            } else if (c == '"') {
                braceBefore(w, line, i + 1);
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
                braceBefore(w, line, j + 1);
                i = j;
                inWord = true;
            } else if (c == '\\' && i + 1 < line.length() && (posix || " \t\"'\\$`;&|()<>\n".indexOf(line.charAt(i + 1)) >= 0)) {
                w.append(line.charAt(++i));
                inWord = true;
            } else if (c == '(' && inWord && ARRAY_START.matcher(w).matches() && (arrayEnd = closing(line, i)) > 0) {
                // files=(a b), failed+=("$t"): an array's values are data of the assignment, no commands. The word keeps them:
                // plain values with one blank between them, any other text as typed.
                String values = line.substring(i + 1, arrayEnd);
                // ("src/a.ts" 'src/b.ts'): quotes around a plain word change nothing in it
                if (QUOTED_VALUES.matcher(values).matches()) values = values.replace("\"", "").replace("'", "");
                w.append('(').append(PLAIN_VALUES.matcher(values).matches() ? SPACE.matcher(values.strip()).replaceAll(" ") : values).append(')');
                i = arrayEnd;
            } else if (c == ';' || c == '|' || c == '&' || c == '\n' || c == '(' || c == ')') {
                flush(words, w, inWord, input);
                inWord = false;
                if (c == '&' && i + 1 < line.length() && line.charAt(i + 1) == '>') {
                    words.add("&>");
                    i++;
                    if (i + 1 < line.length() && (line.charAt(i + 1) == '|' || line.charAt(i + 1) == '!')) i++; // zsh's &>| and &>! write as &> does
                    continue;
                }
                input[0] = false;
                if (!words.isEmpty()) out.add(words);
                words = new ArrayList<>();
            } else if (c == '>' || c == '<') {
                String digit = inWord && w.length() == 1 && w.charAt(0) >= '0' && w.charAt(0) <= '9' ? w.toString() : "";
                flush(words, w, inWord && digit.isEmpty(), input);
                inWord = false;
                String op = digit + c;
                if (i + 1 < line.length() && line.charAt(i + 1) == c) {
                    op += c;
                    i++;
                }
                // >| FILE writes the file as > FILE does, and so do zsh's and tcsh's >! FILE and >>! FILE
                if (c == '>' && i + 1 < line.length() && (line.charAt(i + 1) == '|' || line.charAt(i + 1) == '!')) i++;
                if (i + 1 < line.length() && line.charAt(i + 1) == '&') {
                    i++;
                    if (c == '>' && i + 1 < line.length() && (line.charAt(i + 1) == '|' || line.charAt(i + 1) == '!')) i++; // >&! FILE and >&| FILE
                    int to = i + 1;
                    while (to < line.length() && (line.charAt(to) == ' ' || line.charAt(to) == '\t')) to++;
                    int end = to;
                    while (end < line.length() && !Character.isWhitespace(line.charAt(end)) && ";&|()<>".indexOf(line.charAt(end)) < 0) end++;
                    // 2>&1, >&2 and >&- copy or close a descriptor. >& FILE sends both outputs to the file: a write like > FILE.
                    if (c == '<' || end == to || DESCRIPTOR.matcher(line).region(to, end).matches()) {
                        while (i + 1 < line.length() && Character.isDigit(line.charAt(i + 1))) i++;
                        continue;
                    }
                }
                if (c == '>') words.add(op);
                else if (literalDollars) input[0] = true;
            } else if (Character.isWhitespace(c)) {
                flush(words, w, inWord, input);
                inWord = false;
            } else {
                w.append(c);
                inWord = true;
            }
        }
        flush(words, w, inWord, input);
        if (!words.isEmpty()) out.add(words);
        return out;
    }

    // "$f"nv and $f"v" are $f and then nv to the shell: a quote ends the name. Taken out, the quote would join them into one
    // name ($fnv), so a name that a quote ends is written ${f} where text that could go on with the name follows.
    private static final Pattern NAME_AT_END = Pattern.compile("(?<![$\\\\])\\$([A-Za-z_][A-Za-z0-9_]*)$");

    private static void braceBefore(StringBuilder w, String line, int next) {
        if (next >= line.length()) return;
        char n = line.charAt(next);
        if (n == '"' || n == '\'') n = next + 1 < line.length() ? line.charAt(next + 1) : ' ';
        if (!Character.isLetterOrDigit(n) && n != '_') return;
        Matcher m = NAME_AT_END.matcher(w);
        if (m.find()) w.replace(m.start(), w.length(), "${" + m.group(1) + "}");
    }

    private static final Pattern SPACE = Pattern.compile("\\s+"), DESCRIPTOR = Pattern.compile("[0-9]+-?|-");
    private static final Pattern ARRAY_START = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*\\+?=");
    private static final Pattern QUOTED_VALUES = Pattern.compile("\\s*(?:(?:\"[A-Za-z0-9_./@%+,:=-]+\"|'[A-Za-z0-9_./@%+,:=-]+'|[A-Za-z0-9_./@%+,:=*?-]+)\\s*)*");
    private static final Pattern PLAIN_VALUES = Pattern.compile("[A-Za-z0-9_./@%+,:=*?\\s-]*");

    /** The ) that closes the ( at open, with quotes and brackets inside counted; -1 with none. */
    public static int closing(String line, int open) {
        return closing(line, open, true);
    }

    // Substitutions also count parentheses in quotes. Array assignments skip over quoted text.
    private static int closing(String line, int open, boolean quotes) {
        int depth = 0;
        for (int i = open; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quotes && c == '\\') i++;
            else if (quotes && (c == '\'' || c == '"')) {
                int close = i + 1;
                while (close < line.length() && line.charAt(close) != c) close += c == '"' && line.charAt(close) == '\\' ? 2 : 1;
                i = close;
            } else if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return i;
        }
        return -1;
    }

    private static final byte[] SIMPLE = {7, 8, 27, 27, 12, 10, 13, 9, 11, '\\', '\'', '"', '?'};

    // $'...' as bash 5 reads it: the text ends at the first quote no backslash escapes, and its escapes give bytes. A NUL byte ends
    // the text there; a byte that is no part of UTF-8 becomes a control character (0x80 to 0x9F; \x85 stays NEL), so a name
    // with such a byte is refused as a name with a control character.
    private static int ansiC(String line, int j, StringBuilder w) {
        int end = j;
        while (end < line.length() && line.charAt(end) != '\'') end += line.charAt(end) == '\\' ? 2 : 1;
        end = Math.min(end, line.length());
        String s = line.substring(j, end);
        // Each escape contracts or keeps its UTF-8 byte length. Reuse the encoded input for the result.
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        int written = 0;
        for (int i = 0; i < s.length();) {
            char c = s.charAt(i++);
            if (c != '\\' || i == s.length()) {
                if (c < 128) bytes[written++] = (byte) c;
                else {
                    int next = s.indexOf('\\', i);
                    if (next < 0) next = s.length();
                    written = put(bytes, written, s.substring(i - 1, next));
                    i = next;
                }
                continue;
            }
            char e = s.charAt(i++);
            int simple = "abeEfnrtv\\'\"?".indexOf(e);
            if (simple >= 0) {
                bytes[written++] = SIMPLE[simple];
            } else if (e >= '0' && e <= '7') {
                int value = e - '0', max = Math.min(s.length(), i + 2);
                while (i < max && s.charAt(i) >= '0' && s.charAt(i) <= '7') value = value << 3 | (s.charAt(i++) - '0');
                bytes[written++] = (byte) value;
            } else if (e == 'x' || e == 'u' || e == 'U') {
                boolean braced = e == 'x' && i < s.length() && s.charAt(i) == '{';
                if (braced) i++;
                int start = i, max = braced ? s.length() : Math.min(s.length(), i + (e == 'x' ? 2 : e == 'u' ? 4 : 8));
                long value = 0;
                while (i < max && HexFormat.isHexDigit(s.charAt(i))) value = value << 4 | HexFormat.fromHexDigit(s.charAt(i++));
                if (braced && i < s.length() && s.charAt(i) == '}') i++;
                if (!braced && start == i) { // No hex digit: both characters are literal.
                    bytes[written++] = '\\';
                    bytes[written++] = (byte) e;
                } else if (e == 'x' || value < 0x80) bytes[written++] = (byte) value;
                else if (value > Character.MAX_CODE_POINT || value >= 0xD800 && value <= 0xDFFF) bytes[written++] = (byte) 0x80; // invalid UTF-8
                else written = put(bytes, written, Character.toString((int) value));
            } else if (e == 'c' && i < s.length()) { // \cX applies to the first byte, \c? is DEL and \c\\ takes both backslashes
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if (cp == '\\' && i < s.length() && s.charAt(i) == '\\') i++;
                if (cp < 128) bytes[written++] = (byte) (cp == '?' ? 0x7f : cp & 0x1f);
                else {
                    int first = written;
                    written = put(bytes, written, Character.toString(cp));
                    bytes[first] &= 0x1f;
                }
            } else { // Keep both the backslash and the following character of an unknown escape.
                bytes[written++] = '\\';
                i--;
            }
        }
        int nul = 0;
        while (nul < written && bytes[nul] != 0) nul++;
        w.append(GitQuote.name(bytes, 0, nul));
        return end;
    }

    private static int put(byte[] bytes, int at, String text) {
        byte[] encoded = text.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(encoded, 0, bytes, at, encoded.length);
        return at + encoded.length;
    }

    public static List<String> braces(String word) {
        List<String> out = new ArrayList<>(1);
        expandBraces(word, out);
        return out;
    }

    private static final Pattern RANGE = Pattern.compile("^(-?\\d+|[A-Za-z])\\.\\.(-?\\d+|[A-Za-z])$");

    private static void expandBraces(String s, List<String> out) {
        if (out.size() > 256) return;
        int depth = 0, open = -1, dollar = 0;
        for (int i = s.indexOf('{'); i >= 0 && i < s.length(); i++) {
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

    private static void flush(List<String> words, StringBuilder w, boolean inWord, boolean[] input) {
        if (inWord) {
            words.add(input[0] ? INPUT_FILE + w.toString() : w.toString());
            input[0] = false;
        }
        w.setLength(0);
    }

    private static final Pattern LITERAL_HEREDOC = Pattern.compile("<<-?[ \\t]*(?:'([^'\\n]+)'|\"([^\"\\n]+)\"|\\\\(\\w+))");

    // Both delimiter patterns capture the end word in exactly one group. Return the newline
    // following the terminator (or EOF), leaving it in the command text.
    private static int heredocEnd(String line, int eol, Matcher delimiter) {
        int group = 1;
        while (delimiter.start(group) < 0) group++;
        String word = delimiter.group(group);
        if (!word.equals(word.strip())) return -1;
        while (eol >= 0 && eol < line.length()) {
            int start = eol + 1;
            eol = line.indexOf('\n', start);
            int end = eol < 0 ? line.length() : eol;
            while (start < end && Character.isWhitespace(line.charAt(start))) start++;
            if (!line.startsWith(word, start)) continue;
            int rest = start + word.length();
            while (rest < end && Character.isWhitespace(line.charAt(rest))) rest++;
            if (rest == end) return end;
        }
        return -1;
    }

    public static String stripLiteralHeredocs(String line) {
        if (!line.contains("<<")) return line;
        StringBuilder out = new StringBuilder();
        Matcher m = LITERAL_HEREDOC.matcher(line);
        int pos = 0;
        while (pos < line.length() && m.find(pos)) {
            int eol = line.indexOf('\n', m.end()), after = heredocEnd(line, eol, m);
            if (after < 0) break;
            out.append(line, pos, eol);
            pos = after;
        }
        return pos == 0 ? line : out.append(line, pos, line.length()).toString();
    }

    // A file written from a heredoc: cat > FILE <<WORD, the lines up to WORD being the file's text. bash never runs that text, so the
    // guard need not read it as commands. Only this plain shape counts (the program is cat, it has no operand, its output goes to
    // one plainly named file): then no pipe, group or $(...) around it receives the text. Anything the reading is not sure of
    // (a $(...), a backtick or a comment sign before it, an end word with an expansion, no end line) leaves the line as it is.
    // Returns the line without those texts; with literalOnly, only without the texts of a quoted end word (in the others $(...) runs).
    // The file may be named with a variable ($DIR/notes.json): the name is still checked as the target of the write, like any other.
    private static final String NAMED = "\\$[A-Za-z_][A-Za-z0-9_]*|\\$\\{[A-Za-z_][A-Za-z0-9_]*\\}";
    private static final String PLAIN_PATH = "(?:(?:[A-Za-z0-9_./@%+,=~-]|" + NAMED + ")+|\"(?:[A-Za-z0-9_./@%+,=~ -]|" + NAMED + ")+\"|'[A-Za-z0-9_./@%+,=~ -]+')";
    private static final Pattern CAT_BEFORE = Pattern.compile("[ \\t]*cat(?:[ \\t]+-)?[ \\t]*(>>?[ \\t]*" + PLAIN_PATH + "[ \\t]*)?");
    // git commit -F - <<WORD: the lines are the commit message
    private static final Pattern COMMIT_BEFORE = Pattern.compile("[ \\t]*git[ \\t]+commit(?:[ \\t]+(?:-q|--quiet|-a|--all|-s|--signoff))*[ \\t]+(?:-F[ \\t]*-|--file=-)(?:[ \\t]+(?:-q|--quiet|-a|--all|-s|--signoff))*[ \\t]*");
    private static final Pattern CAT_AFTER = Pattern.compile("[ \\t]*(>>?[ \\t]*" + PLAIN_PATH + ")?[ \\t]*");
    private static final Pattern END_WORD = Pattern.compile("-?[ \\t]*(?:'([^'\\n]+)'|\"([^\"\\\\$`\\n]+)\"|\\\\(\\w+)|(\\w+))(?=[ \\t\\n>]|$)");

    // a cat of the line's own making (a function, an alias, another PATH) may run what it reads
    private static final Pattern OWN_CAT = Pattern.compile("\\b(?:cat\\s*\\(|function\\s+cat\\b|(?:alias|PATH|hash|enable)\\b)");

    public static String withoutFileText(String line, boolean literalOnly) {
        if (line.indexOf("<<") < 0 || OWN_CAT.matcher(line).find()) return line;
        StringBuilder out = new StringBuilder();
        int copied = 0, start = 0; // start: where the command the scan stands in begins
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '\'') {
                i = line.indexOf('\'', i + 1);
                if (i < 0) break;
            } else if (c == '"') {
                int j = i + 1;
                while (j < line.length() && line.charAt(j) != '"') {
                    if (line.charAt(j) == '`' || line.charAt(j) == '$' && j + 1 < line.length() && line.charAt(j + 1) == '(') return out.append(line.substring(copied)).toString();
                    j += line.charAt(j) == '\\' ? 2 : 1;
                }
                i = j;
            } else if (c == '`' || c == '$' && i + 1 < line.length() && (line.charAt(i + 1) == '(' || line.charAt(i + 1) == '\'')) {
                break;
            } else if (c == '#' && (i == 0 || " \t\n;&|()<>".indexOf(line.charAt(i - 1)) >= 0)) {
                break;
            } else if (c == ';' || c == '&' || c == '|' || c == '\n' || c == '(' || c == ')') {
                start = i + 1;
            } else if (c == '<' && line.startsWith("<<", i) && !line.startsWith("<<<", i)) {
                Matcher word = END_WORD.matcher(line).region(i + 2, line.length());
                int eol = line.indexOf('\n', i);
                if (!word.lookingAt() || eol < 0) break;
                boolean literal = word.group(4) == null;
                String prefix = line.substring(start, i), suffix = line.substring(word.end(), eol);
                Matcher before = CAT_BEFORE.matcher(prefix), after = CAT_AFTER.matcher(suffix);
                boolean file = before.matches() && after.matches() && (before.group(1) == null) != (after.group(1) == null);
                if (!file && !(COMMIT_BEFORE.matcher(prefix).matches() && suffix.isBlank())) break;
                int endOfEnd = heredocEnd(line, eol, word);
                if (endOfEnd < 0) break;
                if (literal || !literalOnly) {
                    out.append(line, copied, eol);
                    copied = endOfEnd;
                }
                i = endOfEnd - 1;
                start = endOfEnd;
            }
        }
        return copied == 0 ? line : out.append(line, copied, line.length()).toString();
    }

    public static List<String> liveSubstitutions(String line) {
        List<String> out = new ArrayList<>();
        if (!line.contains("$(") && line.indexOf('`') < 0) return out;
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
            } else if (c == '$' && s.startsWith("$(", i)) {
                int end = closing(s, i + 1, false);
                if (end < 0) end = s.length();
                out.add(s.substring(i + 2, end));
                i = end;
            }
        }
        return out;
    }

    private static final Pattern BACKTICKS = Pattern.compile("`([^`]*)`");

    public static List<String> substitutions(String line) {
        List<String> out = new ArrayList<>();
        if (line.indexOf('`') >= 0) {
            Matcher back = BACKTICKS.matcher(line);
            while (back.find()) out.add(back.group(1));
        }
        for (int i = line.indexOf("$("); i >= 0; i = line.indexOf("$(", i + 1)) {
            int end = closing(line, i + 1, false);
            // Unlike the live view above, an unfinished substitution here omits the final character.
            if (end < 0) end = Math.max(i + 2, line.length() - 1);
            out.add(line.substring(i + 2, end));
            i = end;
        }
        return out;
    }
}
