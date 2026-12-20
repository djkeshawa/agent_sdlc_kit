package sdlc.util;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

// The kit's reader of YAML: block maps and lists, a value in quotes, a [list] or a {map} on one line, and the blocks |, |-, |+, >, >- and >+.
// It reads every value as a YAML 1.2 reader does, as text (a number or a boolean as written), or it refuses the file with the line: it never reads a
// value otherwise. It refuses what it does not read: an anchor, an alias or a tag, a value in quotes or brackets over lines, a key twice, a second
// document, a tab outside a value in quotes or a block but at a line's end, a character YAML does not allow or that some readers take as a line break,
// and a | or > block that keeps its last line break and ends the file on a line of blanks with no line break, where readers keep a break or do not.
public final class Yaml {
    private record Line(int indent, String text, String raw, int number, String fault) {
        Line with(int indent, String text) {
            return new Line(indent, text, raw, number, null);
        }
    }

    // A key as text, what YAML takes it for (a key that YAML takes for the same number or boolean is the same key), and the rest of the line.
    private record Entry(String key, String id, String value) {}

    // Where a comment starts on a line (-1 for none), whether a value in quotes stays open at its end, whether a tab stands outside quotes with
    // more of the line after it: a tab at the end of the line or before its comment is a blank there, as in YAML.
    private record Scan(int comment, boolean open, boolean tab) {}

    private static final String INDICATORS = ",[]{}#&*!|>'\"%@`";
    private static final String FLOW = ",[]{}";

    private final List<Line> lines = new ArrayList<>();
    private int pos;
    // The index of the file's last line when no line break ends it, or -1.
    private int unbroken;
    private static final int DEPTH = 1000;

    // A document of a file and the file's line it starts on, so that a message names the file's own line.
    public record Document(String text, int line) {}

    private Yaml(String text, int first) {
        String t = text.startsWith("﻿") ? text.substring(1) : text;
        String[] raw = t.replace("\r\n", "\n").split("\n", -1);
        int count = raw.length - (raw[raw.length - 1].isEmpty() ? 1 : 0);
        unbroken = raw[raw.length - 1].isEmpty() ? -1 : count - 1;
        boolean started = false, content = false, ended = false;
        for (int n = 0; n < count; n++) {
            String r = raw[n];
            String bad = badChar(r);
            if (bad != null) throw error(n + first, bad, r);
            if (r.startsWith("%") && !started && !content) throw error(n + first, "a directive (%YAML, %TAG), which the kit does not read", r);
            if (marker(r)) {
                String rest = trim(r.substring(3));
                boolean start = r.startsWith("---");
                if (!rest.isEmpty() && !rest.startsWith("#")) throw error(n + first, "a document marker with a value on its line", r);
                if (start ? started || content || ended : ended) throw error(n + first, "a second document, which the kit does not read", r);
                if (start) started = true;
                else ended = true;
                lines.add(new Line(-1, "", r, n + first, null));
                continue;
            }
            Line l = line(r, n + first);
            if (l.indent >= 0 && ended) throw error(n + first, "text after the end of the document (...)", r);
            if (l.indent >= 0) content = true;
            lines.add(l);
        }
    }

    // The documents of a file that holds more than one, each to parse alone: one starts at a line --- (alone, or a blank and a comment after it)
    // and one ends after a line ...; a --- that is indented, as in a | block, is text. A marker line stays with its document,
    // and so does a directive (%YAML) before its ---, so that the document it heads is refused whole, not read without it.
    public static List<Document> documents(String text) {
        List<Document> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        int first = 1;
        boolean directive = false, body = false;
        for (int n = 0; n < lines.length; n++) {
            String line = lines[n];
            if (line.startsWith("---") && marker(line) && !cur.isEmpty() && !(directive && !body)) {
                out.add(new Document(cur.toString(), first));
                cur.setLength(0);
                first = n + 1;
                directive = body = false;
            }
            String t = trim(line);
            if (line.startsWith("%")) directive = true;
            else if (!t.isEmpty() && !t.startsWith("#")) body = true;
            // the file's last line keeps its end as it is: with no line break after it, none is added
            cur.append(line);
            if (n < lines.length - 1) cur.append('\n');
            if (line.startsWith("...") && marker(line)) {
                out.add(new Document(cur.toString(), first));
                cur.setLength(0);
                first = n + 2;
                directive = body = false;
            }
        }
        out.add(new Document(cur.toString(), first));
        return out;
    }

    // A document of a file, read as parse reads a file; a message names the file's line.
    public static Object parse(Document d) {
        return parse(d.text(), d.line());
    }

    public static Object parse(String text) {
        return parse(text, 1);
    }

    private static Object parse(String text, int first) {
        Yaml y = new Yaml(text, first);
        y.skipBlank();
        if (y.pos >= y.lines.size()) return new LinkedHashMap<String, Object>();
        Object v = y.node();
        y.skipBlank();
        if (y.pos < y.lines.size()) {
            Line l = y.lines.get(y.pos);
            throw error(l, l.fault != null ? l.fault : "unexpected indentation");
        }
        return v;
    }

    // Where a comment starts on the line as YAML reads it: at a # after a blank or at the start, outside a value in quotes, which opens only where
    // a value or a key starts. Or -1: also when a value in quotes does not close on the line.
    public static int commentStart(String line) {
        int indent = 0;
        while (indent < line.length() && line.charAt(indent) == ' ') indent++;
        Scan s = scan(line.substring(indent));
        return s.open || s.comment < 0 ? -1 : indent + s.comment;
    }

    private static String badChar(String r) {
        for (int i = 0; i < r.length(); ) {
            int c = r.codePointAt(i);
            i += Character.charCount(c);
            if (c == '\t') continue;
            if (c == '\r' || c == 0x85 || c == 0x2028 || c == 0x2029) {
                return "a line break " + String.format("U+%04X", c) + " (a carriage return alone, NEL, LS or PS), where some YAML readers end the line "
                        + "and others do not: end every line with LF or CR LF";
            }
            if (c < 0x20 || c >= 0x7F && c <= 0x9F || c == 0xFEFF || c == 0xFFFE || c == 0xFFFF || c >= 0xD800 && c <= 0xDFFF) {
                return "a character " + String.format("U+%04X", c) + " that YAML does not allow in a file";
            }
        }
        return null;
    }

    private static boolean marker(String r) {
        return (r.startsWith("---") || r.startsWith("...")) && (r.length() == 3 || r.charAt(3) == ' ' || r.charAt(3) == '\t');
    }

    private static Line line(String r, int number) {
        int indent = 0;
        while (indent < r.length() && r.charAt(indent) == ' ') indent++;
        String rest = r.substring(indent), s = trim(rest);
        if (s.isEmpty() || s.startsWith("#")) return new Line(-1, "", r, number, null);
        if (rest.charAt(0) == '\t') return new Line(indent, null, r, number, "a tab in the indentation");
        Scan sc = scan(rest);
        if (sc.open) return new Line(indent, null, r, number, "a value in quotes that does not close on its line");
        if (sc.tab) return new Line(indent, null, r, number, "a tab outside a value in quotes or a | or > block");
        String text = sc.comment >= 0 ? rest.substring(0, sc.comment) : rest;
        return new Line(indent, trimTrailing(text), r, number, null);
    }

    // The line from its first sign on, read from node to node: a value or a key starts after -, ? or : and a blank, at [, { and , in brackets, and
    // after : in brackets where a key in quotes or brackets ends. Only there does a quote open a value in quotes.
    private static Scan scan(String s) {
        int n = s.length(), flow = 0;
        boolean start = true, json = false, tab = false, trailing = false;
        for (int i = 0; i < n; ) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t') {
                trailing |= c == '\t';
                i++;
                continue;
            }
            boolean blankNext = i + 1 == n || blank(s.charAt(i + 1));
            if (c == '#' && (i == 0 || blank(s.charAt(i - 1)))) return new Scan(i, false, tab);
            tab |= trailing;
            trailing = false;
            if (start && (c == '"' || c == '\'')) {
                int j = close(s, i);
                if (j < 0) return new Scan(-1, true, tab);
                i = j + 1;
                start = false;
                json = true;
            } else if (start && flow == 0 && (c == '-' || c == '?' || c == ':') && blankNext) {
                i++;
            } else if ((c == '[' || c == '{') && (start || flow > 0)) {
                flow++;
                i++;
                start = true;
                json = false;
            } else if (flow > 0 && (c == ']' || c == '}')) {
                flow--;
                i++;
                start = false;
                json = true;
            } else if (flow > 0 && c == ',') {
                i++;
                start = true;
                json = false;
            } else if (c == ':' && (blankNext || flow > 0 && (json || FLOW.indexOf(s.charAt(i + 1)) >= 0))) {
                i++;
                start = true;
                json = false;
            } else {
                i++;
                start = json = false;
            }
        }
        return new Scan(-1, false, tab);
    }

    private static boolean blank(char c) {
        return c == ' ' || c == '\t';
    }

    // YAML's blanks are the space and the tab only: Java's strip() and isBlank() also take U+2000, U+3000 and the like, which YAML reads as text.
    public static String trim(String s) {
        return trimTrailing(trimLeading(s));
    }

    public static String trimLeading(String s) {
        int i = 0;
        while (i < s.length() && blank(s.charAt(i))) i++;
        return s.substring(i);
    }

    public static String trimTrailing(String s) {
        int end = s.length();
        while (end > 0 && blank(s.charAt(end - 1))) end--;
        return s.substring(0, end);
    }

    public static boolean isBlank(String s) {
        return trimLeading(s).isEmpty();
    }

    // The index of the quote that closes the value in quotes opening at i, or -1.
    private static int close(String s, int i) {
        char q = s.charAt(i);
        for (int j = i + 1; j < s.length(); j++) {
            char c = s.charAt(j);
            if (q == '"' && c == '\\') j++;
            else if (q == '\'' && c == '\'' && j + 1 < s.length() && s.charAt(j + 1) == '\'') j++;
            else if (c == q) return j;
        }
        return -1;
    }

    private void skipBlank() {
        while (pos < lines.size() && lines.get(pos).indent < 0) pos++;
    }

    private static String text(Line l) {
        if (l.fault != null) throw error(l, l.fault);
        return l.text;
    }

    private int depth;

    private Object node() {
        if (++depth > DEPTH) throw error(lines.get(pos), "lists and maps nested deeper than " + DEPTH + ", which the kit does not read");
        try {
            return nested();
        } finally {
            depth--;
        }
    }

    private Object nested() {
        skipBlank();
        Line l = lines.get(pos);
        return isSeqItem(text(l)) ? sequence(l.indent) : mapping(l.indent);
    }

    private static boolean isSeqItem(String t) {
        return t.equals("-") || t.startsWith("- ");
    }

    private List<Object> sequence(int indent) {
        List<Object> out = new ArrayList<>();
        while (true) {
            skipBlank();
            if (pos >= lines.size()) return out;
            Line l = lines.get(pos);
            if (l.indent < indent) return out;
            String t = text(l);
            if (l.indent > indent) throw error(l, "bad indentation in a list");
            if (!isSeqItem(t)) return out;
            String rest = trimLeading(t.substring(1));
            if (rest.isEmpty()) {
                pos++;
                skipBlank();
                out.add(pos < lines.size() && lines.get(pos).indent > indent ? node() : null);
            } else if (isSeqItem(rest) || entry(rest, l) != null) {
                lines.set(pos, l.with(indent + t.length() - rest.length(), rest));
                out.add(node());
            } else {
                out.add(value(rest, l, indent));
            }
        }
    }

    private Map<String, Object> mapping(int indent) {
        Map<String, Object> out = new LinkedHashMap<>();
        Set<String> ids = new HashSet<>();
        while (true) {
            skipBlank();
            if (pos >= lines.size()) return out;
            Line l = lines.get(pos);
            if (l.indent < indent) return out;
            String t = text(l);
            if (l.indent > indent) throw error(l, "bad indentation");
            if (isSeqItem(t)) return out;
            Entry e = entry(t, l);
            if (e == null) throw error(l, "expected 'key: value'" + wideBlank(t));
            if (out.containsKey(e.key) || !ids.add(e.id)) throw error(l, "the key '" + e.key + "' a second time in the same map");
            if (e.value.isEmpty()) {
                pos++;
                skipBlank();
                if (pos < lines.size()) {
                    Line next = lines.get(pos);
                    if (next.indent > indent || next.indent == indent && next.fault == null && isSeqItem(next.text)) {
                        out.put(e.key, node());
                        continue;
                    }
                }
                out.put(e.key, null);
            } else {
                out.put(e.key, value(e.value, l, indent));
            }
        }
    }

    // The key and the rest of a line that is key: value, or null for a line that is not.
    private static Entry entry(String t, Line l) {
        char c = t.charAt(0);
        if (c == '[' || c == '{') return null;
        if (c == '"' || c == '\'') {
            int j = close(t, 0), k = j + 1;
            if (j < 0) return null;
            while (k < t.length() && t.charAt(k) == ' ') k++;
            if (k >= t.length() || t.charAt(k) != ':' || k + 1 < t.length() && t.charAt(k + 1) != ' ') return null;
            if (k > 1024) throw error(l, "a key longer than 1024 signs, which YAML does not read");
            String key = quoted(t.substring(0, j + 1), l);
            return new Entry(key, key(key, false, l), trim(t.substring(k + 1)));
        }
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) != ':' || i + 1 < t.length() && t.charAt(i + 1) != ' ') continue;
            String key = trimTrailing(t.substring(0, i));
            if (key.isEmpty()) throw error(l, "a key that is empty");
            if (i > 1024) throw error(l, "a key longer than 1024 signs, which YAML does not read");
            return new Entry(plain(key, l), key(key, true, l), trim(t.substring(i + 1)));
        }
        return null;
    }

    private Object value(String v, Line l, int indent) {
        pos++;
        char c = v.charAt(0);
        if (c == '|' || c == '>') return block(v, l, indent);
        if (c == '[' || c == '{') {
            Flow f = new Flow(v, l, depth);
            Object o = f.value();
            f.ws();
            if (f.i != v.length()) throw error(l, "unexpected text after a [list] or {map}");
            return o;
        }
        if (c == '"' || c == '\'') {
            if (close(v, 0) != v.length() - 1) throw error(l, "text after a value in quotes");
            return quoted(v, l);
        }
        if (v.contains(": ") || v.endsWith(":")) throw error(l, "a value with ': ' in it, which YAML reads as a key in a value");
        return resolve(plain(v, l));
    }

    // A value without quotes, as written, once its first sign is one that YAML reads as text.
    private static String plain(String v, Line l) {
        char c = v.charAt(0);
        if (c == '&' || c == '*' || c == '!') throw error(l, "an anchor (&name), an alias (*name) or a tag (!tag), which the kit does not read");
        boolean alone = v.length() == 1 || blank(v.charAt(1)) || FLOW.indexOf(v.charAt(1)) >= 0;
        if (INDICATORS.indexOf(c) >= 0 || (c == '-' || c == '?' || c == ':') && alone) {
            throw error(l, "a value or a key that starts with " + c + ", which YAML does not read as text: put it in quotes");
        }
        return v;
    }

    private static Object resolve(String v) {
        return v.equals("~") || v.equals("null") || v.equals("Null") || v.equals("NULL") ? null : v;
    }

    private static final Pattern RADIX = Pattern.compile("0o[0-7]+|0x[0-9a-fA-F]+");
    private static final Pattern DECIMAL = Pattern.compile("[-+]?(\\.[0-9]+|[0-9]+(\\.[0-9]*)?)([eE][-+]?[0-9]+)?");

    // What YAML 1.2 takes a key for: a number or a boolean by its value, other text as it is. A key that YAML takes for null, the key << and a
    // key over 1024 signs are refused.
    private static String key(String k, boolean plain, Line l) {
        if (k.isEmpty()) throw error(l, "a key that is empty");
        if (k.length() > 1024) throw error(l, "a key longer than 1024 signs, which YAML does not read");
        if (!plain) return "s" + k;
        if (resolve(k) == null) throw error(l, "a key that YAML reads as null");
        if (k.equals("<<")) throw error(l, "the key <<, which some YAML readers take to merge a map in and others as a key");
        return switch (k) {
            case "true", "True", "TRUE" -> "btrue";
            case "false", "False", "FALSE" -> "bfalse";
            case ".nan", ".NaN", ".NAN" -> "nnan";
            case ".inf", ".Inf", ".INF", "+.inf", "+.Inf", "+.INF" -> number(Double.POSITIVE_INFINITY);
            case "-.inf", "-.Inf", "-.INF" -> number(Double.NEGATIVE_INFINITY);
            default -> numberOrText(k);
        };
    }

    private static String numberOrText(String k) {
        if ("0123456789.+-".indexOf(k.charAt(0)) < 0) return "s" + k;
        try {
            if (RADIX.matcher(k).matches()) return number(new BigInteger(k.substring(2), k.charAt(1) == 'o' ? 8 : 16).doubleValue());
            if (DECIMAL.matcher(k).matches()) return number(new BigDecimal(k).doubleValue());
        } catch (NumberFormatException e) {
            return "s" + k;
        }
        return "s" + k;
    }

    // A number key as a reader that holds numbers as doubles takes it: 9007199254740993 and 9007199254740992 are one key there, so the second is
    // refused. A reader that holds them exactly sees two, and reads no other value.
    private static String number(double d) {
        return "n" + (d == 0 ? "0.0" : Double.toString(d));
    }

    private String block(String header, Line l, int indent) {
        String h = header.substring(1);
        if (!h.isEmpty() && !h.equals("-") && !h.equals("+")) {
            throw error(l, "a | or > block with " + h + " after it; the kit reads |, |-, |+, >, >- and >+");
        }
        List<String> body = new ArrayList<>();
        int base = -1, leading = 0;
        for (; pos < lines.size(); pos++) {
            Line b = lines.get(pos);
            String r = b.raw;
            int sp = 0;
            while (sp < r.length() && r.charAt(sp) == ' ') sp++;
            boolean empty = isBlank(r);
            if (base < 0 && !empty) {
                if (sp <= indent) break;
                base = sp;
                if (leading > base) throw error(b, "a | or > block whose first empty lines hold more blanks than its first line");
            } else if (base < 0) {
                leading = Math.max(leading, sp);
            } else if (!empty && sp < base) {
                break;
            }
            if (empty && r.indexOf('\t') >= 0 && (base < 0 || r.indexOf('\t') < base)) throw error(b, "a tab in the indentation of a | or > block");
            body.add(r);
        }
        List<String> text = new ArrayList<>();
        int last = -1;
        for (String r : body) {
            boolean content = base >= 0 && r.length() > base && !(isBlank(r) && r.length() <= base);
            text.add(content ? r.substring(base) : "");
            if (content) last = text.size() - 1;
        }
        char chomp = h.isEmpty() ? ' ' : h.charAt(0);
        // Each line of the block ends in a line break but the file's last line when none ends it: there YAML keeps no break ("a: |\n  x" is x).
        // A last line of blanks only with no line break is refused where the block keeps its break (|+, or | when the line is the block's last text):
        // YAML readers keep one there or do not.
        boolean open = !body.isEmpty() && pos - 1 == unbroken;
        if (open && isBlank(lines.get(pos - 1).raw) && (chomp == '+' || chomp == ' ' && last == body.size() - 1)) {
            throw error(lines.get(pos - 1), "a | or > block whose last line holds only blanks and has no line break after it, at the end of the "
                    + "file, which YAML readers read differently: end the file with a line break");
        }
        int breaks = body.size() - (open ? 1 : 0);
        if (last < 0) return chomp == '+' ? "\n".repeat(breaks) : "";
        String s = header.charAt(0) == '>' ? fold(text.subList(0, last + 1)) : String.join("\n", text.subList(0, last + 1));
        if (chomp == '-') return s;
        return s + "\n".repeat(chomp == '+' ? breaks - last : Math.min(1, breaks - last));
    }

    // The lines of a > block folded as YAML folds them: two lines of text with no empty line between are one, with a blank; each empty line
    // between is a line break; a line that starts with a blank keeps its line breaks.
    private static String fold(List<String> text) {
        StringBuilder sb = new StringBuilder();
        int empty = 0;
        boolean seen = false, more = false;
        for (String t : text) {
            if (t.isEmpty()) {
                empty++;
                continue;
            }
            boolean indented = blank(t.charAt(0));
            if (indented) sb.append("\n".repeat(seen ? empty + 1 : empty));
            else if (more) sb.append("\n".repeat(empty + 1));
            else if (empty == 0) sb.append(seen ? " " : "");
            else sb.append("\n".repeat(empty));
            sb.append(t);
            seen = true;
            more = indented;
            empty = 0;
        }
        return sb.toString();
    }

    // The text of a value in quotes, its escapes decoded as YAML decodes them.
    private static String quoted(String q, Line l) {
        String in = q.substring(1, q.length() - 1);
        if (q.charAt(0) == '\'') return in.replace("''", "'");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < in.length(); i++) {
            char c = in.charAt(i);
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            char e = in.charAt(++i);
            int hex = e == 'x' ? 2 : e == 'u' ? 4 : e == 'U' ? 8 : 0;
            if (hex > 0) {
                int cp = i + 1 + hex <= in.length() && in.substring(i + 1, i + 1 + hex).matches("[0-9A-Fa-f]+") ? (int) Long.parseLong(in.substring(i + 1, i + 1 + hex), 16) : -1;
                if (cp < 0 || cp > 0x10FFFF || cp >= 0xD800 && cp <= 0xDFFF) throw error(l, "an escape \\" + e + " that is not a character");
                sb.appendCodePoint(cp);
                i += hex;
                continue;
            }
            int at = "0abt\tnvfre \"/\\N_LP".indexOf(e);
            if (at < 0) throw error(l, "an escape \\" + e + " that YAML does not know");
            sb.append("\0\u0007\b\t\t\n\u000B\f\r\u001B \"/\\\u0085\u00a0\u2028\u2029".charAt(at));
        }
        return sb.toString();
    }

    private static IllegalArgumentException error(Line l, String msg) {
        return error(l.number, msg, l.raw);
    }

    // The line as it stands, or for a line of blanks only its blanks by name: a tab-only line would show nothing.
    private static IllegalArgumentException error(int number, String msg, String raw) {
        String shown = raw.trim();
        if (shown.isEmpty()) shown = "a line of " + (raw.isEmpty() ? "nothing" : raw.replace(" ", "<space>").replace("\t", "<tab>"));
        return new IllegalArgumentException("YAML line " + number + ": " + msg + ": " + shown);
    }

    // Where a line that is not read as 'key: value' holds a sign that looks like a blank and is not one to YAML (U+00A0, U+3000, ...), it is named:
    // the line looks right on screen.
    private static String wideBlank(String t) {
        for (int i = 0; i < t.length(); ) {
            int c = t.codePointAt(i);
            i += Character.charCount(c);
            if (c != ' ' && c != '\t' && (Character.isSpaceChar(c) || Character.isWhitespace(c))) {
                return String.format(" (the line holds U+%04X, which looks like a blank but is text to YAML: write a space)", c);
            }
        }
        return "";
    }

    // A [list] or a {map} on one line.
    private static final class Flow {
        final String s;
        final Line line;
        int i;

        // depth: the block lists and maps it is in, so that the limit counts both kinds of nesting together.
        Flow(String s, Line line, int depth) {
            this.s = s;
            this.line = line;
            this.depth = depth;
        }

        int depth;

        Object value() {
            ws();
            if (!peek('[') && !peek('{')) return nested();
            if (++depth > DEPTH) throw error(line, "lists and maps nested deeper than " + DEPTH + ", which the kit does not read");
            try {
                return nested();
            } finally {
                depth--;
            }
        }

        Object nested() {
            ws();
            if (i >= s.length()) throw error(line, "a [list] or {map} must close on the line it opens on");
            char c = s.charAt(i);
            if (c == '[') return list();
            if (c == '{') return map();
            if (c == '"' || c == '\'') return quote();
            return resolve(plain());
        }

        List<Object> list() {
            List<Object> out = new ArrayList<>();
            i++;
            ws();
            if (peek(']')) {
                i++;
                return out;
            }
            while (true) {
                if (peek(',')) throw error(line, "an empty entry in a [list]");
                out.add(value());
                ws();
                if (peek(':')) throw error(line, "a key: value in a [list], which YAML reads as a {map} in the list");
                if (peek(',')) {
                    i++;
                    ws();
                    if (peek(']')) {
                        i++;
                        return out;
                    }
                    continue;
                }
                if (peek(']')) {
                    i++;
                    return out;
                }
                throw error(line, "expected , or ] in a list");
            }
        }

        Map<String, Object> map() {
            Map<String, Object> out = new LinkedHashMap<>();
            Set<String> ids = new HashSet<>();
            i++;
            ws();
            if (peek('}')) {
                i++;
                return out;
            }
            while (true) {
                if (i >= s.length()) throw error(line, "a [list] or {map} must close on the line it opens on");
                char c = s.charAt(i);
                if (c == ',') throw error(line, "an empty entry in a {map}");
                if (c == '[' || c == '{') throw error(line, "a key that is a [list] or {map}");
                boolean plain = c != '"' && c != '\'';
                String key = plain ? plain() : quote();
                String id = key(key, plain, line);
                ws();
                Object v = null;
                if (peek(',') || peek('}')) {
                    // {name, uses: x}: YAML reads a key alone as a key with no value; k:v alone is refused, as its author meant k: v.
                    if (plain && key.contains(":")) throw error(line, "expected ':' in a {map}");
                } else {
                    if (!peek(':')) throw error(line, "expected ':' in a {map}");
                    i++;
                    // {a:}: YAML readers do not agree whether the key is a or a:, so the kit refuses it
                    if (plain && (peek(',') || peek('}'))) throw error(line, "a key not in quotes with its colon right before , or }, which YAML readers do not read alike: write a blank after the colon");
                    // after a key not in quotes YAML wants a blank between the colon and a [list] or {map}: {k:[v]} is not YAML
                    if (plain && (peek('[') || peek('{'))) throw error(line, "a [list] or {map} right after the colon of a key not in quotes, which YAML does not read: write a blank after the colon");
                    ws();
                    v = peek(',') || peek('}') ? null : value();
                }
                if (out.containsKey(key) || !ids.add(id)) throw error(line, "the key '" + key + "' a second time in the same map");
                out.put(key, v);
                ws();
                if (peek(',')) {
                    i++;
                    ws();
                    if (peek('}')) {
                        i++;
                        return out;
                    }
                    continue;
                }
                if (peek('}')) {
                    i++;
                    return out;
                }
                throw error(line, "expected , or } in a map");
            }
        }

        String quote() {
            int j = close(s, i);
            if (j < 0) throw error(line, "a value in quotes that does not close on its line");
            String q = quoted(s.substring(i, j + 1), line);
            i = j + 1;
            return q;
        }

        String plain() {
            int start = i;
            for (; i < s.length(); i++) {
                char c = s.charAt(i);
                if (FLOW.indexOf(c) >= 0 || c == ':' && (i + 1 == s.length() || blank(s.charAt(i + 1)) || FLOW.indexOf(s.charAt(i + 1)) >= 0)) break;
            }
            String v = trim(s.substring(start, i));
            if (v.isEmpty()) {
                if (i >= s.length()) throw error(line, "a [list] or {map} must close on the line it opens on");
                throw error(line, "a value or a key that starts with " + s.charAt(i) + ", which YAML does not read as text: put it in quotes");
            }
            // [?x]: the YAML spec reads the text ?x, other YAML readers a map with the key x, so the kit refuses it
            if (v.startsWith("?")) throw error(line, "a value or a key in a [list] or {map} that starts with ?, which YAML readers do not read alike: put it in quotes");
            return Yaml.plain(v, line);
        }

        boolean peek(char c) {
            return i < s.length() && s.charAt(i) == c;
        }

        void ws() {
            while (i < s.length() && s.charAt(i) == ' ') i++;
        }
    }
}
