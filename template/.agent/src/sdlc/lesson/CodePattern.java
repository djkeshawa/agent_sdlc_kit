package sdlc.lesson;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import sdlc.core.UsageException;
import sdlc.lesson.Tokens.Kind;
import sdlc.lesson.Tokens.Style;
import sdlc.lesson.Tokens.Token;

// A piece of code with holes, looked for in a file whatever its layout and comments:
//   ...       anything, also nothing; inside a string ("SELECT ..."), any text
//   $NUMBER   one number     $STRING  one string     $NAME  one word
//   $X        one expression; the same name twice must be the same code twice
final class CodePattern {
    static final int MAX = 300;
    // A wildcard ends after this many tokens, and a place that needs more steps than this holds no match: a check must never hang an edit.
    private static final int REACH = 400, STEPS = 20_000;
    private static final Set<String> OPEN = Set.of("(", "[", "{"), CLOSE = Set.of(")", "]", "}");
    private static final Set<String> NOT_IN_EXPRESSION = Set.of(",", ";", "=", "->", "=>", "{");
    private static final Set<String> BEFORE_WORD = Set.of("new", "await", "instanceof", "typeof", "not", "and", "or", "in", "is");

    // What a search over many files and checks may still cost, counted in signs read and tokens compared, about 50 million a second. No clock, so the
    // same change gives the same answer on every machine.
    static final class Work {
        static final long SECOND = 50_000_000;
        private long left;

        Work(long left) {
            this.left = left;
        }

        void take(long n) {
            left -= n;
        }

        boolean spent() {
            return left <= 0;
        }
    }

    private enum Type { TOKEN, TEXT, NUMBER, STRING, NAME, EXPRESSION, ANYTHING }

    // inside: the bracket of the check the part stands in, "" for none. A hole inside { } may hold whole statements, and one inside any bracket more lines.
    // begins: a statement ended before it, so it may stand on a new line, and a hole here runs over whole statements to the end of their block.
    private record Part(Type type, Token token, List<String> texts, String name, String inside, boolean begins) {}

    // code: the tokens found, one space between them, so the same code laid out in another way is the same. text: the whole file, start and end in it.
    record Hit(int line, int lastLine, String code, String text, int start, int end) {
        private static final int AROUND = 1000;

        String source() {
            return text.substring(start, end);
        }

        // The whole lines it stands on, as what is left and right of it can say what it is; of a very long line only the part around it.
        List<String> lines() {
            int from = Math.max(text.lastIndexOf('\n', start - 1) + 1, start - AROUND), to = text.indexOf('\n', end);
            return List.of(text.substring(from, Math.min(to < 0 ? text.length() : to, end + AROUND)).split("\n", -1));
        }

        // A long one with both its ends, as either can be the mistake.
        String shown() {
            String line = source().replaceAll("\\s+", " ");
            return line.length() <= 120 ? line : line.substring(0, 70) + " ... " + line.substring(line.length() - 45);
        }
    }

    final String source;
    private final Style style;
    private final List<Part> parts = new ArrayList<>();
    private final List<String> needed = new ArrayList<>();

    private CodePattern(String source, Style style) {
        this.source = source;
        this.style = style;
    }

    static CodePattern of(String source, Style style) {
        String shown = "`" + sdlc.util.SafeOut.oneLine(source) + "`";
        if (source.isBlank() || source.length() > MAX) throw new UsageException("a check is one piece of code of at most " + MAX + " signs");
        CodePattern p = new CodePattern(source, style);
        Deque<String> open = new ArrayDeque<>();
        for (Token t : Tokens.pattern(source, style)) {
            String inside = open.isEmpty() ? "" : open.peek();
            if (OPEN.contains(t.text()) && t.kind() == Kind.SIGN) open.push(t.text());
            else if (CLOSE.contains(t.text()) && t.kind() == Kind.SIGN && (open.isEmpty() || !closes(open.pop(), t.text()))) throw new UsageException("the brackets of " + shown + " do not match");
            Part last = p.parts.isEmpty() ? null : p.parts.get(p.parts.size() - 1);
            boolean begins = last != null && inside.isEmpty() && (last.type == Type.ANYTHING ? last.begins : last.token.kind() == Kind.SIGN && List.of(";", "}").contains(last.token.text()));
            p.parts.add(part(t, inside, begins));
        }
        if (!open.isEmpty()) throw new UsageException("the brackets of " + shown + " do not match");
        if (p.parts.get(0).type == Type.ANYTHING || p.parts.get(p.parts.size() - 1).type == Type.ANYTHING) throw new UsageException(shown + " starts or ends with ..., which says nothing: leave it out, or add the bracket that closes it");
        for (Part part : p.parts) {
            if (part.type == Type.TOKEN && part.token.kind() == Kind.WORD) p.needed.add(part.token.text());
            else if (part.type == Type.TOKEN && part.token.kind() == Kind.STRING || part.type == Type.TEXT) for (String text : part.texts) if (text.length() > 1) p.needed.add(text);
        }
        if (p.needed.isEmpty()) throw new UsageException(shown + " names no word and no text, so it would find almost any code. Add the name of what is called or set");
        return p;
    }

    private static boolean closes(String open, String close) {
        return "([{".indexOf(open) == ")]}".indexOf(close);
    }

    private static Part part(Token t, String inside, boolean begins) {
        if (t.kind() == Kind.SIGN && t.text().equals("...")) return new Part(Type.ANYTHING, t, List.of(), "", inside, begins);
        if (t.kind() == Kind.WORD && t.text().matches("\\$[A-Z][A-Z0-9_]*")) {
            Type type = switch (t.text()) {
                case "$NUMBER" -> Type.NUMBER;
                case "$STRING" -> Type.STRING;
                case "$NAME" -> Type.NAME;
                default -> Type.EXPRESSION;
            };
            return new Part(type, t, List.of(), type == Type.EXPRESSION ? t.text() : "", inside, begins);
        }
        if (t.kind() == Kind.STRING && t.text().contains("...")) return new Part(Type.TEXT, t, Arrays.asList(t.text().split("\\.\\.\\.", -1)), "", inside, begins);
        return new Part(Type.TOKEN, t, t.kind() == Kind.STRING ? List.of(t.text()) : List.of(), "", inside, begins);
    }

    // Without reading the text token by token: whether it holds every word and text the check names.
    boolean possible(String text) {
        for (String word : needed) if (!text.contains(word)) return false;
        return true;
    }

    // Whether it has a "..." of its own, so that what it finds can hold more than it names.
    boolean open() {
        return parts.stream().anyMatch(p -> p.type == Type.ANYTHING);
    }

    // Nothing where the work is spent: ask it before the answer counts.
    List<Hit> find(String text, Work work) {
        if (!possible(text)) return List.of();
        work.take(text.length());
        if (work.spent()) return List.of();
        List<Token> tokens = Tokens.of(text, style);
        List<Hit> hits = new ArrayList<>();
        Search search = new Search(tokens, work);
        for (int at = 0; at < tokens.size() && !work.spent(); at++) {
            search.steps = STEPS;
            search.bound.clear();
            int end = search.match(0, at);
            if (end <= at) continue;
            StringBuilder code = new StringBuilder();
            for (Token t : tokens.subList(at, end)) code.append(code.isEmpty() ? "" : " ").append(t.kind() == Kind.STRING ? '"' + t.text() + '"' : t.text());
            hits.add(new Hit(tokens.get(at).line(), tokens.get(end - 1).line(), code.toString(), text, tokens.get(at).start(), tokens.get(end - 1).end()));
            at = end - 1;
        }
        return hits;
    }

    private final class Search {
        private final List<Token> tokens;
        private final Map<String, int[]> bound = new HashMap<>();
        private final Work work;
        private int steps;

        Search(List<Token> tokens, Work work) {
            this.tokens = tokens;
            this.work = work;
        }

        // The token after the match of the parts from p on at t, or -1.
        int match(int p, int t) {
            if (p == parts.size()) return t;
            work.take(1);
            if (steps-- <= 0 || work.spent()) return -1;
            Part part = parts.get(p);
            int none = noArgument(p);
            if (none > 0) {
                int found = match(p + none, t);
                if (found >= 0) return found;
            }
            if (part.type == Type.ANYTHING) return part.begins ? statements(p, t) : anything(p, t, part.inside);
            if (t >= tokens.size()) return -1;
            Token token = tokens.get(t);
            return switch (part.type) {
                case TOKEN -> token.kind() == part.token.kind() && token.text().equals(part.token.text()) ? match(p + 1, t + 1) : -1;
                case TEXT -> token.kind() == Kind.STRING && holds(token.text(), part.texts) ? match(p + 1, t + 1) : -1;
                case NUMBER -> token.kind() == Kind.NUMBER ? match(p + 1, t + 1) : -1;
                case STRING -> token.kind() == Kind.STRING ? match(p + 1, t + 1) : -1;
                case NAME -> token.kind() == Kind.WORD ? match(p + 1, t + 1) : -1;
                default -> expression(p, t, part.name, part.inside);
            };
        }

        // f(..., $X) also finds f(x), and f($X, ...) too: the comma belongs to the arguments that are not there.
        private int noArgument(int p) {
            boolean hole = parts.get(p).type == Type.ANYTHING, comma = is(p, ",");
            if (hole && is(p + 1, ",") && p > 0 && (is(p - 1, "(") || is(p - 1, "[") || is(p - 1, "{") || is(p - 1, ","))) return 2;
            return comma && p + 2 < parts.size() && parts.get(p + 1).type == Type.ANYTHING && (is(p + 2, ")") || is(p + 2, "]") || is(p + 2, "}")) ? 2 : 0;
        }

        private boolean is(int p, String sign) {
            return p < parts.size() && parts.get(p).type == Type.TOKEN && parts.get(p).token.kind() == Kind.SIGN && parts.get(p).token.text().equals(sign);
        }

        private int anything(int p, int t, String inside) {
            for (int end = t; end - t <= REACH; ) {
                if (end < tokens.size() && endsLine(p, t, end, inside)) return -1;
                int found = match(p + 1, end);
                if (found >= 0) return found;
                if (end >= tokens.size() || !inside.equals("{") && sign(end, ";")) return -1;
                end = unit(end);
                if (end < 0) return -1;
            }
            return -1;
        }

        // Over whole statements, also into the blocks among them, and not out of the block they stand in.
        private int statements(int p, int t) {
            int depth = 0;
            for (int end = t; end - t <= REACH && end < tokens.size(); end++) {
                int found = match(p + 1, end);
                if (found >= 0) return found;
                if (tokens.get(end).kind() == Kind.SIGN) depth += OPEN.contains(tokens.get(end).text()) ? 1 : CLOSE.contains(tokens.get(end).text()) ? -1 : 0;
                if (depth < 0) return -1;
            }
            return -1;
        }

        private int expression(int p, int t, String name, String inside) {
            int[] same = bound.get(name);
            for (int end = t; end - t <= REACH && end < tokens.size(); ) {
                Token next = tokens.get(end);
                if (next.kind() == Kind.SIGN && NOT_IN_EXPRESSION.contains(next.text()) || endsLine(p, t, end, inside) || end > t && twoWords(end)) return -1;
                end = unit(end);
                if (end < 0) return -1;
                if (same != null && !equal(same, t, end)) continue;
                if (same == null) bound.put(name, new int[] {t, end});
                int found = match(p + 1, end);
                if (found >= 0) return found;
                if (same == null) bound.remove(name);
            }
            return -1;
        }

        // Past one token, or past a whole pair of brackets; -1 where a bracket closes that opened before.
        private int unit(int t) {
            if (tokens.get(t).kind() != Kind.SIGN) return t + 1;
            if (CLOSE.contains(tokens.get(t).text())) return -1;
            int depth = 0;
            for (int i = t; i < tokens.size() && i - t <= 10 * REACH; i++) {
                work.take(1);
                if (tokens.get(i).kind() == Kind.SIGN) depth += OPEN.contains(tokens.get(i).text()) ? 1 : CLOSE.contains(tokens.get(i).text()) ? -1 : 0;
                if (depth == 0) return i + 1;
            }
            return -1;
        }

        private boolean endsLine(int p, int from, int t, String inside) {
            return style.linesEnd() && inside.isEmpty() && (p > 0 && !parts.get(p).begins || t > from) && tokens.get(t).newLine();
        }

        private boolean twoWords(int t) {
            Token before = tokens.get(t - 1);
            return before.kind() != Kind.SIGN && tokens.get(t).kind() != Kind.SIGN && !BEFORE_WORD.contains(before.text()) && !BEFORE_WORD.contains(tokens.get(t).text());
        }

        private boolean sign(int t, String text) {
            return tokens.get(t).kind() == Kind.SIGN && tokens.get(t).text().equals(text);
        }

        private boolean equal(int[] a, int from, int to) {
            if (a[1] - a[0] != to - from) return false;
            work.take(to - from);
            for (int i = 0; i < to - from; i++) {
                Token x = tokens.get(a[0] + i), y = tokens.get(from + i);
                if (x.kind() != y.kind() || !x.text().equals(y.text())) return false;
            }
            return true;
        }
    }

    private static boolean holds(String text, List<String> texts) {
        String first = texts.get(0), last = texts.get(texts.size() - 1);
        if (!text.startsWith(first) || text.length() < first.length() + last.length() || !text.endsWith(last)) return false;
        int at = first.length(), end = text.length() - last.length();
        for (String middle : texts.subList(1, texts.size() - 1)) {
            int found = text.indexOf(middle, at);
            if (found < 0 || found + middle.length() > end) return false;
            at = found + middle.length();
        }
        return true;
    }
}
