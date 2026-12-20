package sdlc.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class Json {
    private static final int MAX_DEPTH = 200;
    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");
    private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]{4}");
    private final String s;
    private final boolean strict;
    private int i;
    private int depth;

    private Json(String s, boolean strict) {
        this.s = s;
        this.strict = strict;
    }

    public static Object parse(String text) {
        return new Json(text, false).document();
    }

    private Object document() {
        ws();
        Object result = value();
        ws();
        if (i != s.length()) throw new IllegalArgumentException(strict ? "there is more text after the end of the JSON value" : "trailing characters in JSON at " + i);
        return result;
    }

    public static Object parseStrict(String text) {
        Json j = new Json(text, true);
        try {
            return j.document();
        } catch (IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("the JSON ends too early (" + j.where(j.s.length()) + ")");
        } catch (IllegalArgumentException e) {
            String m = e.getMessage() == null ? "bad JSON" : e.getMessage().replaceFirst(" (in JSON )?at \\d+$", "").replace("unexpected end of JSON", "the JSON ends too early");
            throw new IllegalArgumentException(m + " (" + j.where(Math.min(j.i, j.s.length())) + ")");
        }
    }

    private String where(int offset) {
        int line = 1;
        int col = 1;
        for (int k = 0; k < offset; k++) {
            if (s.charAt(k) == '\n') {
                line++;
                col = 1;
            } else {
                col++;
            }
        }
        return "line " + line + ", column " + col;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Object o) {
        if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        throw new IllegalArgumentException("expected a JSON object");
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : new java.util.LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object o) {
        return o instanceof List<?> l ? (List<Object>) l : new ArrayList<>();
    }

    public static Object at(Object root, String path) {
        Object cur = root;
        for (String part : path.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m)) return null;
            cur = m.get(part);
        }
        return cur;
    }

    public static String str(Object root, String path) {
        Object v = at(root, path);
        return v == null ? "" : v instanceof Double d && d == Math.rint(d) ? String.valueOf(d.longValue()) : v.toString();
    }

    private Object value() {
        if (i >= s.length()) throw new IllegalArgumentException("unexpected end of JSON");
        char c = s.charAt(i);
        if (c == '{' || c == '[') {
            i++;
            if (++depth > MAX_DEPTH) throw new IllegalArgumentException("JSON nested deeper than " + MAX_DEPTH + " levels");
            Object result = c == '{' ? object() : array();
            depth--;
            return result;
        }
        if (c == '"') return string();
        if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
        if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
        if (s.startsWith("null", i)) { i += 4; return null; }
        int start = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        if (start == i) throw new IllegalArgumentException("bad JSON at " + i);
        String number = s.substring(start, i);
        if (strict && !NUMBER.matcher(number).matches()) {
            i = start;
            throw new IllegalArgumentException("\"" + number + "\" is not a JSON number");
        }
        return Double.parseDouble(number);
    }

    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<>();
        ws();
        if (s.charAt(i) == '}') { i++; return m; }
        while (true) {
            ws();
            int at = i;
            String k = string();
            if (strict && m.containsKey(k)) {
                i = at;
                throw new IllegalArgumentException("the key \"" + k + "\" appears twice in one object");
            }
            ws();
            expect(':');
            ws();
            m.put(k, value());
            ws();
            if (s.charAt(i) == ',') { i++; continue; }
            expect('}');
            return m;
        }
    }

    private List<Object> array() {
        List<Object> l = new ArrayList<>();
        ws();
        if (s.charAt(i) == ']') { i++; return l; }
        while (true) {
            ws();
            l.add(value());
            ws();
            if (s.charAt(i) == ',') { i++; continue; }
            expect(']');
            return l;
        }
    }

    private String string() {
        expect('"');
        int start = i;
        StringBuilder sb = null;
        while (s.charAt(i) != '"') {
            char c = s.charAt(i++);
            if (strict && c < 0x20) {
                i--;
                throw new IllegalArgumentException("a line break or control character inside a string; write it as an escape such as \\n");
            }
            if (c != '\\') continue;
            if (sb == null) sb = new StringBuilder();
            sb.append(s, start, i - 1);
            char e = s.charAt(i++);
            if (strict && "\"\\/bfnrtu".indexOf(e) < 0) {
                i -= 2;
                throw new IllegalArgumentException("\"\\" + e + "\" is not a JSON escape");
            }
            if (strict && e == 'u' && !HEX.matcher(s.substring(i, i + 4)).matches()) {
                i -= 2;
                throw new IllegalArgumentException("\\u must be followed by four hexadecimal digits");
            }
            switch (e) {
                case 'n' -> sb.append('\n');
                case 't' -> sb.append('\t');
                case 'r' -> sb.append('\r');
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'u' -> { sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                default -> sb.append(e);
            }
            start = i;
        }
        int end = i++;
        return sb == null ? s.substring(start, end) : sb.append(s, start, end).toString();
    }

    private void expect(char c) {
        if (i >= s.length() || s.charAt(i) != c) throw new IllegalArgumentException("expected '" + c + "' in JSON at " + i);
        i++;
    }

    private void ws() {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
    }

    public static String write(Object o) {
        return append(new StringBuilder(), o, null).toString();
    }

    public static String pretty(Object o) {
        return append(new StringBuilder(), o, "").toString();
    }

    // Write directly into the result. A null indent means compact JSON, an empty indent is the pretty-printed root.
    private static StringBuilder append(StringBuilder out, Object o, String indent) {
        if (o == null || o instanceof Integer || o instanceof Long || o instanceof Boolean) return out.append(o);
        if (o instanceof Number n) return n.doubleValue() == Math.rint(n.doubleValue()) ? out.append(n.longValue()) : out.append(n);
        if (!(o instanceof Map<?, ?>) && !(o instanceof List<?>)) return quote(out, o.toString());

        boolean object = o instanceof Map<?, ?>;
        Iterable<?> items = o instanceof Map<?, ?> m ? m.entrySet() : (List<?>) o;
        String next = indent == null ? null : indent + "  ";
        out.append(object ? '{' : '[');
        boolean first = true;
        for (Object item : items) {
            if (!first) out.append(',');
            first = false;
            if (next != null) out.append('\n').append(next);
            if (object) {
                Map.Entry<?, ?> entry = (Map.Entry<?, ?>) item;
                quote(out, String.valueOf(entry.getKey())).append(next == null ? ":" : ": ");
                item = entry.getValue();
            }
            append(out, item, next);
        }
        if (!first && indent != null) out.append('\n').append(indent);
        return out.append(object ? '}' : ']');
    }

    public static String quote(String str) {
        return quote(new StringBuilder(), str).toString();
    }

    private static StringBuilder quote(StringBuilder sb, String str) {
        sb.append('"');
        for (int k = 0; k < str.length(); k++) {
            char c = str.charAt(k);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append("\\u00").append(Character.forDigit(c >> 4, 16)).append(Character.forDigit(c & 15, 16));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"');
    }
}
