package sdlc.util;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Json {
    private static final int MAX_DEPTH = 200;
    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");
    private final String s;
    private final boolean strict;
    private int i;
    private Matcher number;

    private Json(String s, boolean strict) {
        this.s = s;
        this.strict = strict;
    }

    public static Object parse(String text) {
        return new Json(text, false).document();
    }

    private Object document() {
        Object result = value(0);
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
        int line = 1, start = 0;
        for (int k = 0; k < offset; k++) if (s.charAt(k) == '\n') {
            line++;
            start = k + 1;
        }
        return "line " + line + ", column " + (offset - start + 1);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Object o) {
        if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        throw new IllegalArgumentException("expected a JSON object");
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object o) {
        return o instanceof List<?> l ? (List<Object>) l : new ArrayList<>();
    }

    public static Object at(Object root, String path) {
        int dot = path.indexOf('.');
        if (dot < 0) return root instanceof Map<?, ?> m ? m.get(path) : null;
        // Like split on a dot: keep internal empty names and ignore trailing separators.
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '.') end--;
        int start = 0;
        while (start < end) {
            if (!(root instanceof Map<?, ?> m)) return null;
            if (dot < 0) return m.get(path.substring(start));
            root = m.get(path.substring(start, dot));
            start = dot + 1;
            dot = path.indexOf('.', start);
        }
        return root;
    }

    public static String str(Object root, String path) {
        Object v = at(root, path);
        return v == null ? "" : v instanceof Double d && d == Math.rint(d) ? String.valueOf(d.longValue()) : v.toString();
    }

    private Object value(int depth) {
        ws();
        if (i >= s.length()) throw new IllegalArgumentException("unexpected end of JSON");
        char c = s.charAt(i);
        if (c == '{' || c == '[') {
            i++;
            if (depth == MAX_DEPTH) throw new IllegalArgumentException("JSON nested deeper than " + MAX_DEPTH + " levels");
            return c == '{' ? object(depth + 1) : array(depth + 1);
        }
        if (c == '"') return string();
        if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
        if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
        if (s.startsWith("null", i)) { i += 4; return null; }
        int start = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        if (start == i) throw new IllegalArgumentException("bad JSON at " + i);
        if (i == start + 1 && c >= '0' && c <= '9') return (double) (c - '0');
        String token = s.substring(start, i);
        if (strict && number == null) number = NUMBER.matcher("");
        if (strict && !number.reset(token).matches()) throw error(start, "\"" + token + "\" is not a JSON number");
        return Double.parseDouble(token);
    }

    private IllegalArgumentException error(int offset, String message) {
        i = offset;
        return new IllegalArgumentException(message);
    }

    private boolean take(char c) {
        ws();
        if (s.charAt(i) != c) return false;
        i++;
        return true;
    }

    private Map<String, Object> object(int depth) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (take('}')) return m;
        do {
            ws();
            int at = i;
            String k = string();
            if (strict && m.containsKey(k)) throw error(at, "the key \"" + k + "\" appears twice in one object");
            ws();
            expect(':');
            m.put(k, value(depth));
        } while (take(','));
        expect('}');
        return m;
    }

    private List<Object> array(int depth) {
        List<Object> values = new ArrayList<>();
        if (take(']')) return values;
        do {
            values.add(value(depth));
        } while (take(','));
        expect(']');
        return values;
    }

    private String string() {
        expect('"');
        StringBuilder sb = null;
        while (true) {
            int start = i, end = i;
            char c;
            while ((c = s.charAt(end)) != '"' && c != '\\') {
                if (strict && c < 0x20) throw error(end, "a line break or control character inside a string; write it as an escape such as \\n");
                end++;
            }
            i = end + 1;
            if (c == '"') return sb == null ? s.substring(start, end) : sb.append(s, start, end).toString();
            if (sb == null) sb = new StringBuilder();
            sb.append(s, start, end);
            char e = s.charAt(i++);
            sb.append(switch (e) {
                case 'n' -> '\n';
                case 't' -> '\t';
                case 'r' -> '\r';
                case 'b' -> '\b';
                case 'f' -> '\f';
                case 'u' -> unicode();
                default -> {
                    if (strict && "\"\\/".indexOf(e) < 0) throw error(i - 2, "\"\\" + e + "\" is not a JSON escape");
                    yield e;
                }
            });
        }
    }

    private char unicode() {
        String digits = s.substring(i, i + 4);
        // The lenient reader accepts Java's wider set of digits, including a leading sign.
        if (strict) for (int k = 0; k < 4; k++) {
            if (!HexFormat.isHexDigit(digits.charAt(k))) throw error(i - 2, "\\u must be followed by four hexadecimal digits");
        }
        i += 4;
        return (char) Integer.parseInt(digits, 16);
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
