package sdlc.check;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

// Where the tests of one Rust source file are, read from its text alone. It lexes comments (nested /* */ too), strings, raw strings, byte
// and C strings, and char literals apart from lifetimes, pairs the brackets, and reads the items of each inline module: the functions
// at module level, the test functions (an attribute whose path ends in test, or rstest, test_case, wasm_bindgen_test, quickcheck),
// also those in the braces of a macro call, and the items under #[cfg(test)]. It works in one pass over the text, with no regular
// expression; a text it cannot follow is unsure, with the reason, and nothing else is given then.
// It is not a compiler and does not see: tests that a macro makes (macro_rules!, quickcheck! without an attribute), what #[path],
// include! or a build script bring in, which cfg holds, what mod name; holds (the caller reads that file), items in a function body,
// and the names cargo prints below a function for #[rstest] cases and #[test_case] (name::case_1, name::_1_2_expects).
public final class RustSource {
    private RustSource() {}

    public static final int MAX_CHARS = 2_000_000;
    public static final int MAX_LINE = 10_000;
    public static final int MAX_DEPTH = 100;
    private static final int SHOWN = 200;
    private static final Set<String> TEST_ATTRIBUTES = Set.of("test", "rstest", "test_case", "wasm_bindgen_test", "quickcheck");
    private static final int IDENT = 1, LIFETIME = 2, LITERAL = 3, PUNCT = 4, DOC = 5, INNER_DOC = 6;
    private static final int GAP = 1, BREAK = 2;
    private static final int MODULE = 0, MACRO = 1, NESTED = 2;

    // module: the inline modules around it in the file, joined by ::, empty at the top. first, last: its lines from 1, with its attributes
    // and doc comments. ignored: #[ignore] with no condition. condition: the attributes that compile or ignore it only under a condition,
    // its own and those of the modules around it (a cfg other than plain test, a cfg_attr that ignores it), else empty. assertions: the
    // calls in its body of macros whose name starts with assert, debug_assert or prop_assert.
    public record Fn(String module, String name, int first, int last, boolean test, boolean ignored, String condition, boolean shouldPanic, int assertions) {
        public String path() {
            return module.isEmpty() ? name : module + "::" + name;
        }
    }

    // A test function or an item under #[cfg(test)], or the whole file under #![cfg(test)]: its lines from 1.
    public record Part(int first, int last) {}

    // functions: the functions at module level, tests or not, in the order of the text. code: the text without its test parts and plain
    // comments, a space for each gap in a line and a line break for each gap over lines: two versions have the same code exactly when
    // nothing changed outside the test parts but comments, blank lines and the width of gaps. Doc comments are kept: rustdoc shows them
    // and their doctests run. unsure: why the text could not be followed, else null; then the lists are empty and code is null.
    public record Reading(List<Fn> functions, List<Part> testParts, String code, String unsure) {
        public List<Fn> tests() {
            return functions.stream().filter(Fn::test).toList();
        }

        public boolean holdsTests() {
            return !testParts.isEmpty();
        }

        public boolean inTestPart(int line) {
            for (Part p : testParts) if (p.first() <= line && line <= p.last()) return true;
            return false;
        }
    }

    public static Reading read(String text) {
        if (text == null) return unsure("no text");
        if (text.length() > MAX_CHARS) return unsure("larger than " + MAX_CHARS / 1_000_000 + " MB");
        int run = 0, line = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                run = 0;
                line++;
            } else if (++run > MAX_LINE) return unsure("line " + line + " is longer than " + MAX_LINE + " characters");
        }
        try {
            return new Reader(text).read();
        } catch (RuntimeException e) {
            return unsure("the reader failed: " + e);
        }
    }

    private static Reading unsure(String why) {
        return new Reading(List.of(), List.of(), null, why);
    }

    private static final class Attributes {
        boolean test, ignored, shouldPanic, testOnly;
        String condition = "";

        void when(String shown) {
            condition = join(condition, shown);
        }
    }

    private static String join(String a, String b) {
        if (a.isEmpty()) return b;
        if (b.isEmpty() || a.length() > 2 * SHOWN) return a;
        return a + " " + b;
    }

    private static final class Reader {
        private final String s;
        private final int n;
        private int count, ln = 1, kindOf;
        private int[] kind = new int[256], start = new int[256], end = new int[256], line = new int[256], endLine = new int[256], flags = new int[256];
        private int[] pair;
        private String unsure;
        private final List<Fn> fns = new ArrayList<>();
        private final List<int[]> parts = new ArrayList<>();

        Reader(String s) {
            this.s = s;
            this.n = s.length();
        }

        Reading read() {
            lex();
            if (unsure == null) pair();
            Attributes file = new Attributes();
            if (unsure == null) {
                int first = inner(0, count, file);
                if (file.testOnly) parts.add(new int[] {0, n, 1, s.endsWith("\n") ? ln - 1 : ln});
                items(first, count, "", file.condition, MODULE, 0);
            }
            if (unsure != null) return unsure(unsure);
            parts.sort(Comparator.<int[]>comparingInt(p -> p[0]).thenComparingInt(p -> -p[1]));
            List<Part> shown = new ArrayList<>();
            for (int[] p : parts) shown.add(new Part(p[2], p[3]));
            return new Reading(List.copyOf(fns), List.copyOf(shown), code(), null);
        }

        // Lexing

        private void lex() {
            int i = 0, gaps = 0;
            if (n > 0 && s.charAt(0) == '\uFEFF') i = 1;
            if (s.startsWith("#!", i)) {
                int j = i + 2;
                while (j < n && blank(s.charAt(j))) j++;
                if (j >= n || s.charAt(j) != '[') {
                    while (i < n && s.charAt(i) != '\n') i++;
                    gaps = GAP;
                }
            }
            while (i < n && unsure == null) {
                char c = s.charAt(i);
                int from = i, fromLine = ln;
                if (c == '\n') {
                    ln++;
                    gaps |= BREAK;
                    i++;
                } else if (blank(c)) {
                    gaps |= GAP;
                    i++;
                } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                    int e = s.indexOf('\n', i);
                    if (e < 0) e = n;
                    int doc = at(i + 2) == '!' ? INNER_DOC : at(i + 2) == '/' && at(i + 3) != '/' ? DOC : 0;
                    if (doc == 0) gaps |= GAP;
                    else {
                        add(doc, i, e > i && s.charAt(e - 1) == '\r' ? e - 1 : e, fromLine, gaps);
                        gaps = 0;
                    }
                    i = e;
                } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                    int e = blockComment(i);
                    if (e < 0) return;
                    int doc = at(i + 2) == '!' ? INNER_DOC : at(i + 2) == '*' && at(i + 3) != '*' && e - i > 4 ? DOC : 0;
                    if (doc == 0) gaps |= GAP;
                    else {
                        add(doc, i, e, fromLine, gaps);
                        gaps = 0;
                    }
                    i = e;
                } else {
                    i = token(i);
                    if (i < 0) return;
                    add(kindOf, from, i, fromLine, gaps);
                    gaps = 0;
                }
            }
        }

        // One token from i, not a comment: where it ends, or -1 when it is unsure. kindOf is its kind.
        private int token(int i) {
            char c = s.charAt(i);
            if (c == '"') {
                kindOf = LITERAL;
                return string(i + 1);
            }
            if (c == '\'') return quote(i);
            if (c >= '0' && c <= '9') {
                kindOf = LITERAL;
                int j = i + 1;
                boolean dot = false;
                while (j < n) {
                    char d = s.charAt(j);
                    if (d == '_' || Character.isLetterOrDigit(d) && d < 128) j++;
                    else if (d == '.' && !dot && j + 1 < n && s.charAt(j + 1) >= '0' && s.charAt(j + 1) <= '9') {
                        dot = true;
                        j++;
                    } else break;
                }
                return j;
            }
            int cp = s.codePointAt(i);
            if (cp == '_' || Character.isUnicodeIdentifierStart(cp)) {
                int j = name(i);
                int length = j - i;
                boolean raw = length == 1 && c == 'r' || length == 2 && (s.startsWith("br", i) || s.startsWith("cr", i));
                if (raw && (at(j) == '"' || at(j) == '#')) {
                    int h = j;
                    while (h < n && s.charAt(h) == '#') h++;
                    if (at(h) == '"') {
                        kindOf = LITERAL;
                        if (h - j > 255) return fail(ln, "a raw string with more than 255 #");
                        return raw(h + 1, h - j);
                    }
                    if (length == 1 && h - j == 1 && h < n && identifierStart(s.codePointAt(h))) {
                        kindOf = IDENT;
                        return name(h);
                    }
                } else if (length == 1 && (c == 'b' || c == 'c') && at(j) == '"') {
                    kindOf = LITERAL;
                    return string(j + 1);
                } else if (length == 1 && c == 'b' && at(j) == '\'') {
                    int e = quote(j);
                    if (kindOf == LIFETIME) return fail(ln, "a quote that starts neither a character nor a lifetime");
                    return e;
                }
                kindOf = IDENT;
                return j;
            }
            kindOf = PUNCT;
            return i + Character.charCount(cp);
        }

        private static boolean identifierStart(int cp) {
            return cp == '_' || Character.isUnicodeIdentifierStart(cp);
        }

        private int name(int i) {
            int j = i;
            while (j < n) {
                int cp = s.codePointAt(j);
                if (!Character.isUnicodeIdentifierPart(cp)) break;
                j += Character.charCount(cp);
            }
            return j;
        }

        // A char literal or a lifetime at the quote q.
        private int quote(int q) {
            kindOf = LITERAL;
            if (at(q + 1) == '\\') {
                if (q + 2 >= n || s.charAt(q + 2) == '\n') return fail(ln, "a quote that starts neither a character nor a lifetime");
                int j = q + 3;
                while (j < n && j < q + 14 && s.charAt(j) != '\'' && s.charAt(j) != '\n') j++;
                if (at(j) != '\'') return fail(ln, "a quote that starts neither a character nor a lifetime");
                return j + 1;
            }
            if (q + 1 >= n) return fail(ln, "a quote that starts neither a character nor a lifetime");
            int cp = s.codePointAt(q + 1), w = Character.charCount(cp);
            if (cp != '\n' && cp != '\'' && at(q + 1 + w) == '\'') return q + 2 + w;
            if (identifierStart(cp)) {
                kindOf = LIFETIME;
                return name(q + 1);
            }
            return fail(ln, "a quote that starts neither a character nor a lifetime");
        }

        private int string(int j) {
            int fromLine = ln;
            while (j < n) {
                char d = s.charAt(j);
                if (d == '"') return j + 1;
                if (d == '\\') {
                    if (at(j + 1) == '\n') ln++;
                    j += 2;
                    continue;
                }
                if (d == '\n') ln++;
                j++;
            }
            return fail(fromLine, "a string that is never closed");
        }

        private int raw(int j, int hashes) {
            int fromLine = ln;
            for (; j < n; j++) {
                char d = s.charAt(j);
                if (d == '\n') ln++;
                else if (d == '"') {
                    int h = 0;
                    while (h < hashes && j + 1 + h < n && s.charAt(j + 1 + h) == '#') h++;
                    if (h == hashes) return j + 1 + h;
                }
            }
            return fail(fromLine, "a string that is never closed");
        }

        private int blockComment(int i) {
            int fromLine = ln, depth = 0, j = i;
            while (j < n) {
                char d = s.charAt(j);
                if (d == '/' && at(j + 1) == '*') {
                    depth++;
                    j += 2;
                } else if (d == '*' && at(j + 1) == '/') {
                    j += 2;
                    if (--depth == 0) return j;
                } else {
                    if (d == '\n') ln++;
                    j++;
                }
            }
            return fail(fromLine, "a block comment that is never closed");
        }

        private int fail(int at, String why) {
            if (unsure == null) unsure = "line " + at + ": " + why;
            return -1;
        }

        private char at(int i) {
            return i < n ? s.charAt(i) : 0;
        }

        private static boolean blank(char c) {
            return c == ' ' || c == '\t' || c == '\r' || c == '\u000B' || c == '\u000C' || c == '\u0085' || c == '\u200E' || c == '\u200F' || c == '\u2028'
                    || c == '\u2029';
        }

        private void add(int k, int from, int to, int fromLine, int gaps) {
            if (count == kind.length) {
                int size = count * 2;
                kind = Arrays.copyOf(kind, size);
                start = Arrays.copyOf(start, size);
                end = Arrays.copyOf(end, size);
                line = Arrays.copyOf(line, size);
                endLine = Arrays.copyOf(endLine, size);
                flags = Arrays.copyOf(flags, size);
            }
            kind[count] = k;
            start[count] = from;
            end[count] = to;
            line[count] = fromLine;
            endLine[count] = ln;
            flags[count] = gaps;
            count++;
        }

        // Brackets

        private void pair() {
            pair = new int[count];
            int[] stack = new int[64];
            int top = 0;
            for (int t = 0; t < count; t++) {
                if (kind[t] != PUNCT) continue;
                char c = s.charAt(start[t]);
                if (c == '(' || c == '[' || c == '{') {
                    if (top == stack.length) stack = Arrays.copyOf(stack, top * 2);
                    stack[top++] = t;
                } else if (c == ')' || c == ']' || c == '}') {
                    if (top == 0) {
                        fail(line[t], "a " + c + " that closes nothing");
                        return;
                    }
                    int o = stack[--top];
                    char open = s.charAt(start[o]);
                    if (open != (c == ')' ? '(' : c == ']' ? '[' : '{')) {
                        fail(line[t], "a " + c + " that closes the " + open + " of line " + line[o]);
                        return;
                    }
                    pair[o] = t;
                    pair[t] = o;
                }
            }
            if (top > 0) fail(line[stack[top - 1]], "a " + s.charAt(start[stack[top - 1]]) + " that is never closed");
        }

        // Items

        private void items(int from, int to, String module, String condition, int mode, int depth) {
            if (depth > MAX_DEPTH) {
                if (unsure == null) unsure = "modules or macro bodies nested deeper than " + MAX_DEPTH;
                return;
            }
            int t = from;
            while (t < to && unsure == null) {
                Attributes a = new Attributes();
                int first = -1;
                while (t < to) {
                    if (kind[t] == DOC) {
                        if (first < 0) first = t;
                        t++;
                    } else if (kind[t] == INNER_DOC) t++;
                    else if (punct(t, '#') && t + 1 < to && punct(t + 1, '[')) {
                        if (first < 0) first = t;
                        attribute(a, t, pair[t + 1]);
                        t = pair[t + 1] + 1;
                    } else if (punct(t, '#') && t + 2 < to && punct(t + 1, '!') && punct(t + 2, '[')) t = pair[t + 2] + 1;
                    else break;
                }
                if (t >= to) break;
                t = item(first < 0 ? t : first, t, to, a, module, condition, mode, depth);
            }
        }

        // The inner attributes and doc comments at the start of a block, read into a: where its items start.
        private int inner(int from, int to, Attributes a) {
            int t = from;
            while (t < to) {
                if (kind[t] == INNER_DOC) t++;
                else if (punct(t, '#') && t + 2 < to && punct(t + 1, '!') && punct(t + 2, '[')) {
                    attribute(a, t, pair[t + 2]);
                    t = pair[t + 2] + 1;
                } else break;
            }
            return t;
        }

        // The item at t, its attributes and doc comments from first: where the next item starts.
        private int item(int first, int t, int to, Attributes a, String module, String condition, int mode, int depth) {
            int j = t;
            if (word(j, "pub")) {
                j++;
                if (j < to && punct(j, '(')) j = pair[j] + 1;
            }
            while (j < to) {
                if (word(j, "extern")) {
                    int k = j + 1;
                    if (k < to && kind[k] == LITERAL) k++;
                    if (k < to && punct(k, '{')) return done(first, pair[k], a);
                    if (word(k, "crate")) return done(first, semicolon(k, to), a);
                    j = k;
                } else if (word(j, "const") && !(word(j + 1, "fn") || word(j + 1, "unsafe") || word(j + 1, "async") || word(j + 1, "extern"))) break;
                else if (word(j, "const") || word(j, "async") || word(j, "unsafe") || word(j, "default") || word(j, "safe") || word(j, "auto")) j++;
                else break;
            }
            if (j >= to) return to;
            if (word(j, "fn")) return function(first, j, to, a, module, condition, mode);
            if (word(j, "mod") && j + 1 < to && kind[j + 1] == IDENT) {
                int k = j + 2;
                if (k < to && punct(k, '{')) {
                    Attributes in = new Attributes();
                    int body = inner(k + 1, pair[k], in);
                    items(body, pair[k], (module.isEmpty() ? "" : module + "::") + text(j + 1), join(join(condition, a.condition), in.condition), MODULE, depth + 1);
                    if (a.testOnly || in.testOnly) part(first, pair[k]);
                    return pair[k] + 1;
                }
                return done(first, semicolon(k, to), a);
            }
            if (word(j, "impl") || word(j, "trait")) {
                int k = body(j + 1, to);
                if (k < to && punct(k, '{')) {
                    items(k + 1, pair[k], module, condition, NESTED, depth + 1);
                    return done(first, pair[k], a);
                }
                return done(first, Math.min(k, to - 1), a);
            }
            if ((word(j, "struct") || word(j, "enum") || word(j, "union")) && j + 1 < to && kind[j + 1] == IDENT) {
                int k = body(j + 1, to);
                return done(first, k < to && punct(k, '{') ? pair[k] : Math.min(k, to - 1), a);
            }
            if (word(j, "macro_rules") && j + 1 < to && punct(j + 1, '!')) {
                int k = j + 2;
                if (k < to && kind[k] == IDENT) k++;
                if (k < to && open(k)) return done(first, after(pair[k], to, !punct(k, '{')), a);
                return k;
            }
            if (word(j, "use") || word(j, "static") || word(j, "const") || word(j, "type")) return done(first, semicolon(j, to), a);
            int k = j;
            if (kind[k] == IDENT) {
                k++;
                while (k + 2 < to && punct(k, ':') && punct(k + 1, ':') && kind[k + 2] == IDENT) k += 3;
            }
            if (k > j && k + 1 < to && punct(k, '!') && open(k + 1)) {
                if (punct(k + 1, '{')) items(k + 2, pair[k + 1], module, join(condition, a.condition), mode == NESTED ? NESTED : MACRO, depth + 1);
                return done(first, after(pair[k + 1], to, true), a);
            }
            if (mode == MACRO && punct(j, '{')) {
                items(j + 1, pair[j], module, condition, MACRO, depth + 1);
                return pair[j] + 1;
            }
            return open(j) ? pair[j] + 1 : j + 1;
        }

        private int function(int first, int j, int to, Attributes a, String module, String condition, int mode) {
            int k = body(j + 1, to);
            boolean body = k < to && punct(k, '{');
            int last = body ? pair[k] : Math.min(k, to - 1);
            if (mode != NESTED && body && j + 1 < to && kind[j + 1] == IDENT) {
                if (a.test || a.testOnly) part(first, last);
                fns.add(new Fn(module, text(j + 1), line[first], endLine[last], a.test, a.ignored, join(condition, a.condition), a.shouldPanic, assertions(k, last)));
            } else if (a.testOnly) part(first, last);
            return last + 1;
        }

        // The first { or ; from k at this level, past groups in () and []; to when there is none.
        private int body(int k, int to) {
            while (k < to && !punct(k, '{') && !punct(k, ';')) k = punct(k, '(') || punct(k, '[') ? pair[k] + 1 : k + 1;
            return k;
        }

        private int semicolon(int k, int to) {
            while (k < to && !punct(k, ';')) k = open(k) ? pair[k] + 1 : k + 1;
            return Math.min(k, to - 1);
        }

        // The end of a group that closes at close, with the ; after it when semicolon and there is one.
        private int after(int close, int to, boolean semicolon) {
            return semicolon && close + 1 < to && punct(close + 1, ';') ? close + 1 : close;
        }

        private int done(int first, int last, Attributes a) {
            if (a.testOnly) part(first, last);
            return last + 1;
        }

        private void part(int first, int last) {
            parts.add(new int[] {start[first], end[last], line[first], endLine[last]});
        }

        private int assertions(int open, int close) {
            int found = 0;
            for (int t = open + 1; t < close; t++) {
                if (kind[t] == IDENT && punct(t + 1, '!')
                        && (s.startsWith("assert", start[t]) || s.startsWith("debug_assert", start[t]) || s.startsWith("prop_assert", start[t]))) found++;
            }
            return found;
        }

        // Attributes

        private void attribute(Attributes a, int hash, int close) {
            int open = pair[close];
            int t = open + 1, last = path(t, close);
            if (last < 0) return;
            String name = text(last);
            boolean alone = last == t;
            int args = last + 1 < close && punct(last + 1, '(') ? last + 1 : -1;
            if (alone && name.equals("cfg") && args >= 0) {
                if (!(pair[args] == args + 2 && word(args + 1, "test"))) a.when(shown(hash, close));
                if (impliesTest(args + 1, pair[args], 0)) a.testOnly = true;
            } else if (alone && name.equals("cfg_attr") && args >= 0) {
                boolean conditional = false;
                int k = args + 1, stop = pair[args];
                while (k < stop && !punct(k, ',')) k = open(k) ? pair[k] + 1 : k + 1;
                while (k < stop) {
                    int p = path(k + 1, stop);
                    if (p >= 0) {
                        String inner = text(p);
                        boolean single = p == k + 1;
                        if (TEST_ATTRIBUTES.contains(inner)) a.test = true;
                        if (single && inner.equals("should_panic")) a.shouldPanic = true;
                        conditional |= TEST_ATTRIBUTES.contains(inner) || single && (inner.equals("ignore") || inner.equals("should_panic") || inner.equals("cfg"));
                    }
                    k++;
                    while (k < stop && !punct(k, ',')) k = open(k) ? pair[k] + 1 : k + 1;
                }
                if (conditional) a.when(shown(hash, close));
            } else if (alone && name.equals("ignore")) a.ignored = true;
            else if (alone && name.equals("should_panic")) a.shouldPanic = true;
            else if (TEST_ATTRIBUTES.contains(name)) a.test = true;
        }

        // The last name of the path a::b::c at t, or -1 when no path starts there.
        private int path(int t, int to) {
            if (t >= to || kind[t] != IDENT) return -1;
            while (t + 3 < to && punct(t + 1, ':') && punct(t + 2, ':') && kind[t + 3] == IDENT) t += 3;
            return t;
        }

        // Whether the cfg predicate in the tokens from..to holds only under test: test, or all(...) with such a predicate among its own.
        private boolean impliesTest(int from, int to, int depth) {
            if (to - from == 1) return word(from, "test");
            if (depth > 16 || !word(from, "all") || !punct(from + 1, '(') || pair[from + 1] != to - 1) return false;
            int p = from + 2;
            for (int k = from + 2; k < to; k++) {
                if (k == to - 1 || punct(k, ',')) {
                    if (k > p && impliesTest(p, k, depth + 1)) return true;
                    p = k + 1;
                } else if (open(k)) k = pair[k];
            }
            return false;
        }

        private String shown(int from, int to) {
            StringBuilder b = new StringBuilder();
            boolean space = false;
            for (int i = start[from]; i < end[to]; i++) {
                char c = s.charAt(i);
                if (c == '\n' || blank(c)) space = true;
                else {
                    if (space && b.length() > 0) b.append(' ');
                    space = false;
                    if (b.length() >= SHOWN) return b.append("...").toString();
                    b.append(c);
                }
            }
            return b.toString();
        }

        // The text without test parts and plain comments.
        private String code() {
            StringBuilder b = new StringBuilder();
            int p = 0;
            int gaps = 0;
            boolean skipped = false, any = false;
            for (int t = 0; t < count; t++) {
                gaps |= flags[t];
                while (p < parts.size() && parts.get(p)[1] <= start[t]) p++;
                if (p < parts.size() && parts.get(p)[0] <= start[t]) {
                    skipped = true;
                    continue;
                }
                if (any) b.append((gaps & BREAK) != 0 ? "\n" : gaps != 0 || skipped ? " " : "");
                b.append(s, start[t], end[t]);
                any = true;
                gaps = 0;
                skipped = false;
            }
            return b.toString();
        }

        private boolean punct(int t, char c) {
            return t < count && kind[t] == PUNCT && s.charAt(start[t]) == c;
        }

        private boolean open(int t) {
            return punct(t, '(') || punct(t, '[') || punct(t, '{');
        }

        private boolean word(int t, String w) {
            return t < count && kind[t] == IDENT && end[t] - start[t] == w.length() && s.startsWith(w, start[t]);
        }

        private String text(int t) {
            return s.substring(start[t], end[t]);
        }
    }
}
