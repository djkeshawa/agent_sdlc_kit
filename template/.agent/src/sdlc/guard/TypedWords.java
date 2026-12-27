package sdlc.guard;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The words of a Python program typed into a command, cut as Python cuts them. Whatever two versions of the language could cut in two ways, and
// whatever is rare, is refused here: then the guard asks, as it always did.
final class TypedWords {
    /** The program is not one the guard can follow; the message ends the sentence "it ...". */
    static final class Unsure extends RuntimeException {
        private static final long serialVersionUID = 1;

        Unsure(String why) {
            super(why, null, false, false);
        }
    }

    /** kind: a name or word of the language, s text, b bytes, n number, o sign, e end of a statement. parts: what an f-string is put together from,
        else null. */
    record Word(char kind, String text, List<Part> parts) {
        boolean is(String sign) {
            return kind == 'o' && text.equals(sign);
        }

        boolean named(String name) {
            return kind == 'a' && text.equals(name);
        }
    }

    /** A piece of an f-string: text, or code (then plain says that its value stands there unchanged). */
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

    private static final Word NONE = new Word(' ', "", null);
    private static final Pattern NUMBER = Pattern.compile("0[xXbBoO][0-9a-fA-F_]+|[0-9][0-9_]*(?:\\.[0-9][0-9_]*)?(?:[eE][+-]?[0-9]+)?");
    private static final List<String> SIGNS = List.of("**=", "//=", ">>=", "<<=", "...", "->", ":=", "==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=",
            "//", "**", "<<", ">>");
    private static final int DEEPEST = 20;

    private final String s;
    private int i, depth;

    private TypedWords(String text) {
        this.s = text;
    }

    static Code read(String text) {
        for (int k = 0; k < text.length(); k++) {
            char c = text.charAt(k);
            if (c < ' ' && c != '\n' && c != '\t' || c == 127 || c == '\u2028' || c == '\u2029' || c == '\uFEFF') throw new Unsure("holds a control character");
            if (Character.isHighSurrogate(c) && k + 1 < text.length() && Character.isLowSurrogate(text.charAt(k + 1))) k++;
            else if (Character.isSurrogate(c)) throw new Unsure("holds half a character");
        }
        return new TypedWords(text).code(text.length(), false);
    }

    // field: the code between { and } of an f-string; it ends at its }, a : or a !
    private Code code(int to, boolean field) {
        if (++depth > DEEPEST) throw new Unsure("puts text into text too deep");
        List<Word> out = new ArrayList<>();
        List<Integer> match = new ArrayList<>(), inside = new ArrayList<>(); // -1: none
        Deque<Integer> open = new ArrayDeque<>();
        while (true) {
            if (i >= to) {
                if (field) throw new Unsure("has a { in a text that nothing closes");
                break;
            }
            char c = s.charAt(i);
            Word last = out.isEmpty() ? NONE : out.get(out.size() - 1), word;
            if (field && open.isEmpty() && (c == '}' || c == ':' || c == '!' && !s.startsWith("!=", i))) break;
            if (c == ' ' || c == '\t') {
                i++;
                continue;
            }
            if (c == '\n') {
                i++;
                if (field || !open.isEmpty() || last.kind == 'e' || out.isEmpty()) continue;
                word = new Word('e', "", null);
            } else if (c == '\\' && !field && s.startsWith("\\\n", i)) {
                i += 2;
                continue;
            } else if (comment(c, field)) {
                continue;
            } else if (letter(c)) {
                word = name(to, field);
            } else if (c >= '0' && c <= '9') {
                Matcher m = NUMBER.matcher(s).region(i, to);
                if (!m.lookingAt() || m.end() < to && (letter(s.charAt(m.end())) || s.charAt(m.end()) == '.' || digit(s.charAt(m.end())))) throw new Unsure("has a number the guard cannot read");
                word = new Word('n', m.group(), null);
                i = m.end();
            } else if (c == '"' || c == '\'') {
                word = text("", to, field);
            } else {
                word = sign(to);
                if (word.text.equals(";")) word = new Word('e', "", null);
            }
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
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_';
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    private boolean comment(char c, boolean field) {
        if (c != '#') return false;
        if (field) throw new Unsure("has a comment inside a text");
        int from = i;
        i = s.indexOf('\n', i) < 0 ? s.length() : s.indexOf('\n', i);
        if (s.substring(from, i).matches(".*coding[:=].*")) throw new Unsure("names an encoding of its own");
        return true;
    }

    private Word name(int to, boolean field) {
        int from = i;
        while (i < to && (letter(s.charAt(i)) || digit(s.charAt(i)))) i++;
        String name = s.substring(from, i);
        if (i >= to || s.charAt(i) != '"' && s.charAt(i) != '\'') return new Word('a', name, null);
        if (!name.matches("(?i)[rbuf]|rb|br|rf|fr")) throw new Unsure("has a text with a sign before it that the guard does not know");
        return text(name.toLowerCase(java.util.Locale.ROOT), to, field);
    }

    private Word sign(int to) {
        for (String sign : SIGNS) {
            if (i + sign.length() > to || !s.startsWith(sign, i)) continue;
            i += sign.length();
            return new Word('o', sign, null);
        }
        char c = s.charAt(i);
        if ("()[]{}.,:=+-*/%<>!&|^~;".indexOf(c) < 0) throw new Unsure("has a sign the guard does not know");
        if (c == '.' && i + 1 < to && digit(s.charAt(i + 1))) throw new Unsure("has a number the guard cannot read");
        i++;
        return new Word('o', String.valueOf(c), null);
    }

    // ---- texts

    // Up to Python 3.11 an f-string ends at the first closing quote; from 3.12 on a quote between { and } may open a text of its own. Read the old
    // way, and with each { closed before that quote, both read the same.
    private Word text(String prefix, int to, boolean field) {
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
        return new Word(bytes ? 'b' : 's', all.toString(), pieces ? parts : null);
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
}
