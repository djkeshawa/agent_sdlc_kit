package sdlc.guard;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The words of a program typed into a command, cut as Python or Node cuts them. Whatever two versions of the language could cut in two
// ways, and whatever is rare, is refused here: then the guard asks, as it always did.
final class TypedWords {
    /** The program is not one the guard can follow; the message ends the sentence "it ...". */
    static final class Unsure extends RuntimeException {
        private static final long serialVersionUID = 1;

        Unsure(String why) {
            super(why, null, false, false);
        }
    }

    /** kind: a name or word of the language, s text, n number, r pattern, o sign, e end of a statement. parts: what an f-string or a template is put
        together from, else null. fresh: the first on its line. */
    record Word(char kind, String text, List<Part> parts, boolean fresh) {
        boolean is(String sign) {
            return kind == 'o' && text.equals(sign);
        }

        boolean named(String name) {
            return kind == 'a' && text.equals(name);
        }
    }

    /** A piece of an f-string or a template: text, or code (then plain says that its value stands there unchanged). */
    record Part(String text, Code code, boolean plain) {}

    /** Words, the partner of each bracket, and the bracket each word stands in (-1: none). */
    record Code(List<Word> words, int[] match, int[] inside) {
        Word at(int i) {
            return i >= 0 && i < words.size() ? words.get(i) : NONE;
        }

        int size() {
            return words.size();
        }

        boolean opens(int i) {
            return at(i).kind == 'o' && match[i] > i;
        }

        boolean closes(int i) {
            return at(i).kind == 'o' && match[i] >= 0 && match[i] < i;
        }
    }

    private static final Word NONE = new Word(' ', "", null, false);
    private static final Pattern NUMBER = Pattern.compile("0[xXbBoO][0-9a-fA-F_]+n?|[0-9][0-9_]*(?:\\.[0-9][0-9_]*)?(?:[eE][+-]?[0-9]+)?n?");
    private static final List<String> PYTHON_SIGNS = List.of("**=", "//=", ">>=", "<<=", "...", "->", ":=", "==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=",
            "//", "**", "<<", ">>");
    private static final List<String> JS_SIGNS = List.of(">>>=", "...", "===", "!==", "**=", "<<=", ">>=", ">>>", "&&=", "||=", "??=", "=>", "==", "!=", "<=", ">=", "&&", "||", "??", "?.",
            "++", "--", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "**", "<<", ">>");
    /** After one of these a value begins, so a / opens a pattern. */
    static final Set<String> JS_BEFORE_VALUE = Set.of("return", "typeof", "case", "in", "of", "do", "else", "throw", "new", "instanceof");
    private static final int DEEPEST = 20;

    private final String s;
    private final boolean js;
    private int i, depth;

    private TypedWords(String text, boolean js) {
        this.s = text;
        this.js = js;
    }

    static Code read(String text, boolean js) {
        for (int k = 0; k < text.length(); k++) {
            char c = text.charAt(k);
            if (c < ' ' && c != '\n' && c != '\t' || c == 127 || c == '\u2028' || c == '\u2029' || c == '\uFEFF') throw new Unsure("holds a control character");
            if (Character.isHighSurrogate(c) && k + 1 < text.length() && Character.isLowSurrogate(text.charAt(k + 1))) k++;
            else if (Character.isSurrogate(c)) throw new Unsure("holds half a character");
        }
        return new TypedWords(text, js).code(text.length(), false);
    }

    // field: the code between { and } of an f-string or a template; it ends at its }, for Python also at a : or a !
    private Code code(int to, boolean field) {
        if (++depth > DEEPEST) throw new Unsure("puts text into text too deep");
        List<Word> out = new ArrayList<>();
        List<Integer> match = new ArrayList<>(), inside = new ArrayList<>(); // -1: none
        Deque<Integer> open = new ArrayDeque<>();
        boolean fresh = true;
        while (true) {
            if (i >= to) {
                if (field) throw new Unsure("has a { in a text that nothing closes");
                break;
            }
            char c = s.charAt(i);
            Word last = out.isEmpty() ? NONE : out.get(out.size() - 1), word;
            if (field && open.isEmpty() && (c == '}' || !js && (c == ':' || c == '!' && !s.startsWith("!=", i)))) break;
            if (c == ' ' || c == '\t') {
                i++;
                continue;
            }
            if (c == '\n') {
                i++;
                fresh = true;
                if (js || field || !open.isEmpty() || last.kind == 'e' || out.isEmpty()) continue;
                word = new Word('e', "", null, false);
            } else if (!js && c == '\\' && !field && s.startsWith("\\\n", i)) {
                i += 2;
                continue;
            } else if (comment(c, field)) {
                continue;
            } else if (letter(c)) {
                word = name(to, field, fresh);
            } else if (c >= '0' && c <= '9') {
                Matcher m = NUMBER.matcher(s).region(i, to);
                if (!m.lookingAt() || m.end() < to && (letter(s.charAt(m.end())) || s.charAt(m.end()) == '.' || digit(s.charAt(m.end())))) throw new Unsure("has a number the guard cannot read");
                word = new Word('n', m.group(), null, fresh);
                i = m.end();
            } else if (c == '"' || c == '\'' || js && c == '`') {
                if (c == '`' && (value(last) || last.is("}"))) throw new Unsure("hands a template to a function");
                word = c == '`' ? template(to, fresh) : js ? jsText(c, to, fresh) : text("", to, field, fresh);
            } else if (js && c == '/' && pattern(last)) {
                word = regex(to, fresh);
            } else {
                word = sign(to, fresh);
                if (word.text.equals(";")) word = new Word(js ? 'o' : 'e', js ? ";" : "", null, fresh);
            }
            fresh = false;
            int at = out.size(), partner = -1;
            boolean opens = word.kind == 'o' && "([{".contains(word.text), closes = word.kind == 'o' && ")]}".contains(word.text);
            if (closes) {
                if (open.isEmpty() || ")]}".indexOf(word.text) != "([{".indexOf(out.get(open.peek()).text)) throw new Unsure("has brackets that do not match");
                partner = open.pop();
                match.set(partner, at);
            }
            out.add(word);
            match.add(partner);
            inside.add(open.isEmpty() ? Integer.valueOf(-1) : open.peek());
            if (opens) open.push(at);
        }
        if (!open.isEmpty()) throw new Unsure("has brackets that do not match");
        depth--;
        return new Code(out, match.stream().mapToInt(Integer::intValue).toArray(), inside.stream().mapToInt(Integer::intValue).toArray());
    }

    private static boolean letter(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_' || c == '$';
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    /** The word ends a value, so what follows goes on with that value. */
    static boolean value(Word w) {
        return w.kind == 's' || w.kind == 'n' || w.kind == 'r' || w.kind == 'a' && !JS_BEFORE_VALUE.contains(w.text) || w.is(")") || w.is("]");
    }

    private static boolean pattern(Word last) {
        if (last.is(")") || last.is("}") || last.is("++") || last.is("--")) throw new Unsure("has a / that could begin a pattern or divide");
        return !value(last);
    }

    private boolean comment(char c, boolean field) {
        if (js ? !s.startsWith("//", i) && !s.startsWith("/*", i) : c != '#') return false;
        if (field) throw new Unsure("has a comment inside a text");
        int from = i;
        if (js && s.charAt(i + 1) == '*') {
            int end = s.indexOf("*/", i + 2);
            if (end < 0) throw new Unsure("has a comment that nothing closes");
            if (s.substring(i, end).indexOf('\n') >= 0) throw new Unsure("has a comment of several lines between /* and */"); // it counts as a line break or not, by its place
            i = end + 2;
            return true;
        }
        i = s.indexOf('\n', i) < 0 ? s.length() : s.indexOf('\n', i);
        if (!js && s.substring(from, i).matches(".*coding[:=].*")) throw new Unsure("names an encoding of its own");
        return true;
    }

    private Word name(int to, boolean field, boolean fresh) {
        int from = i;
        while (i < to && (letter(s.charAt(i)) || digit(s.charAt(i)))) i++;
        String name = s.substring(from, i);
        if (!js && name.indexOf('$') >= 0) throw new Unsure("has a sign the guard does not know");
        if (js || i >= to || s.charAt(i) != '"' && s.charAt(i) != '\'') return new Word('a', name, null, fresh);
        if (!name.matches("(?i)[rbuf]|rb|br|rf|fr")) throw new Unsure("has a text with a sign before it that the guard does not know");
        return text(name.toLowerCase(java.util.Locale.ROOT), to, field, fresh);
    }

    private Word sign(int to, boolean fresh) {
        if (js && (s.startsWith("<!--", i) || s.startsWith("-->", i))) throw new Unsure("has a comment of an HTML page");
        for (String sign : js ? JS_SIGNS : PYTHON_SIGNS) {
            if (i + sign.length() > to || !s.startsWith(sign, i)) continue;
            i += sign.length();
            return new Word('o', sign, null, fresh);
        }
        char c = s.charAt(i);
        if ("()[]{}.,:=+-*/%<>!&|^~;".indexOf(c) < 0 && !(js && c == '?')) throw new Unsure("has a sign the guard does not know");
        if (c == '.' && i + 1 < to && digit(s.charAt(i + 1))) throw new Unsure("has a number the guard cannot read");
        i++;
        return new Word('o', String.valueOf(c), null, fresh);
    }

    // ---- Python's texts

    // Up to Python 3.11 an f-string ends at the first closing quote; from 3.12 on a quote between { and } may open a text of its own. Read the old
    // way, and with each { closed before that quote, both read the same.
    private Word text(String prefix, int to, boolean field, boolean fresh) {
        boolean raw = prefix.contains("r"), bytes = prefix.contains("b"), pieces = prefix.contains("f");
        String quote = s.startsWith(s.substring(i, i + 1).repeat(3), i) ? s.substring(i, i + 3) : s.substring(i, i + 1);
        int from = i + quote.length(), end = from;
        while (end < to && !s.startsWith(quote, end)) {
            if (s.charAt(end) == '\\') end++;
            else if (s.charAt(end) == '\n' && quote.length() == 1) throw new Unsure("has a text that nothing closes");
            end++;
        }
        if (end + quote.length() > to) throw new Unsure("has a text that nothing closes");
        if (field && s.substring(from, end).indexOf('\\') >= 0) throw new Unsure("has a \\ between { and } of a text");
        StringBuilder all = new StringBuilder(), piece = new StringBuilder();
        List<Part> parts = new ArrayList<>();
        i = from;
        while (i < end) {
            char c = s.charAt(i);
            if (c == '\\' && pieces && "{}".indexOf(s.charAt(i + 1)) >= 0) throw new Unsure("has a \\ before a { of a text"); // no escape: the { opens code
            if (c == '\\' && raw) {
                piece.append(s, i, Math.min(end, i + 2));
                i += 2;
            } else if (c == '\\') {
                piece.append(escape(bytes));
            } else if (pieces && (s.startsWith("{{", i) || s.startsWith("}}", i))) {
                piece.append(c);
                i += 2;
            } else if (pieces && c == '}') {
                throw new Unsure("has a } in a text that nothing opens");
            } else if (pieces && c == '{') {
                parts.add(new Part(piece.toString(), null, true));
                all.append(piece).append('\n');
                piece.setLength(0);
                i++;
                Code code = code(end, true);
                Matcher m = Pattern.compile("(![rsa])?(:[^{}'\"\\\\\n]*)?\\}").matcher(s).region(i, end);
                if (!m.lookingAt() || code.size() == 0 || code.at(code.size() - 1).is("=")) throw new Unsure("has a form between { and } of a text that the guard cannot read");
                parts.add(new Part(null, code, m.group(1) == null && m.group(2) == null));
                i = m.end();
            } else {
                piece.append(c);
                i++;
            }
        }
        i = end + quote.length();
        all.append(piece);
        if (pieces) parts.add(new Part(piece.toString(), null, true));
        return new Word('s', all.toString(), pieces ? parts : null, fresh);
    }

    private String escape(boolean bytes) {
        char c = s.charAt(i + 1);
        i += 2;
        int at = "\\'\"abfnrtv\n".indexOf(c);
        if (at >= 0) return c == '\n' ? "" : String.valueOf("\\'\"\u0007\b\f\n\r\t\u000B".charAt(at));
        if (c == 'x') return code(2);
        if (c >= '0' && c <= '7') {
            int from = i - 1;
            while (i < from + 3 && s.charAt(i) >= '0' && s.charAt(i) <= '7') i++;
            return String.valueOf((char) Integer.parseInt(s.substring(from, i), 8));
        }
        if (bytes || "uUN".indexOf(c) < 0) return "\\" + c;
        if (c == 'N') throw new Unsure("names a letter by its description (\\N)");
        return code(c == 'u' ? 4 : 8);
    }

    // The letter that so many hexadecimal digits name
    private String code(int digits) {
        String hex = s.substring(i, Math.min(s.length(), i + digits));
        if (!hex.matches("[0-9a-fA-F]{" + digits + "}") || !Character.isValidCodePoint((int) Long.parseLong(hex, 16))) throw new Unsure("has a letter by its number that the guard cannot read");
        i += digits;
        return Character.toString(Integer.parseInt(hex, 16));
    }

    // ---- JavaScript's texts

    private String jsEscape() {
        char c = s.charAt(i + 1);
        i += 2;
        int at = "nrtbfv\n".indexOf(c);
        if (at >= 0) return c == '\n' ? "" : String.valueOf("\n\r\t\b\f\u000B".charAt(at));
        if (digit(c)) throw new Unsure("has a letter by its number that the guard cannot read");
        if (c == 'x') return code(2);
        if (c != 'u') return String.valueOf(c);
        if (s.startsWith("{", i)) throw new Unsure("has a letter by its number that the guard cannot read");
        return code(4);
    }

    private Word jsText(char quote, int to, boolean fresh) {
        StringBuilder text = new StringBuilder();
        for (i++; i < to && s.charAt(i) != quote;) {
            if (s.charAt(i) == '\n') throw new Unsure("has a text that nothing closes");
            if (s.charAt(i) == '\\' && i + 1 < to) text.append(jsEscape());
            else text.append(s.charAt(i++));
        }
        if (i++ >= to) throw new Unsure("has a text that nothing closes");
        return new Word('s', text.toString(), null, fresh);
    }

    private Word template(int to, boolean fresh) {
        StringBuilder all = new StringBuilder(), piece = new StringBuilder();
        List<Part> parts = new ArrayList<>();
        for (i++; i < to && s.charAt(i) != '`';) {
            if (s.charAt(i) == '\\' && i + 1 < to) {
                piece.append(jsEscape());
            } else if (s.startsWith("${", i)) {
                i += 2;
                parts.add(new Part(piece.toString(), null, true));
                all.append(piece).append('\n');
                piece.setLength(0);
                parts.add(new Part(null, code(to, true), true));
                i++;
            } else {
                piece.append(s.charAt(i++));
            }
        }
        if (i++ >= to) throw new Unsure("has a text that nothing closes");
        parts.add(new Part(piece.toString(), null, true));
        return new Word('s', all.append(piece).toString(), parts.size() == 1 ? null : parts, fresh);
    }

    private Word regex(int to, boolean fresh) {
        int from = i;
        boolean set = false;
        for (i++; i < to && (set || s.charAt(i) != '/'); i++) {
            char c = s.charAt(i);
            if (c == '\n') throw new Unsure("has a pattern that nothing closes");
            if (c == '\\') i++;
            else if (c == '[') set = true;
            else if (c == ']') set = false;
        }
        if (i++ >= to) throw new Unsure("has a pattern that nothing closes");
        while (i < to && letter(s.charAt(i))) i++;
        return new Word('r', s.substring(from, i), null, fresh);
    }
}
