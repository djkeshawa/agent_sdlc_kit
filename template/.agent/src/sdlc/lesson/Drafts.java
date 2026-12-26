package sdlc.lesson;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import sdlc.check.ChangeHunk;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.lesson.Fix.Place;
import sdlc.lesson.Fix.Proof;
import sdlc.lesson.Lesson.Finder;
import sdlc.lesson.Tokens.Kind;
import sdlc.lesson.Tokens.Style;
import sdlc.lesson.Tokens.Token;
import sdlc.util.Glob;

// Checks read off a small fix itself, without a model: the calls and settings it changed, with what varies cut out of them, as far as the fix
// proves them. Proven says only that a check tells the old code from the new. Whether it says why the old code was wrong is for whoever knows
// the reason of the fix, so these are a start and are never saved by themselves.
final class Drafts {
    static final int SHOWN = 3, MANY = 20;
    private static final int TRIED = 60, SMALL = 60, OTHERS = 8, ARGUMENTS = 4, TEXT = 40;

    private Drafts() {}

    // today: the other places that match now. wrote: past commits that wrote it.
    record Draft(Lesson lesson, Proof proof, List<Place> today, List<Places.Wrote> wrote) {}

    static List<Draft> of(Fix fix) {
        List<Lesson> tried = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>(), own = declared(fix);
        List<ChangeHunk.Hunk> hunks = fix.hunks(0).stream().filter(h -> Tokens.style(h.path()) != Style.TEXT).toList();
        if (hunks.stream().filter(h -> !Glob.any(Ctx.cfg.list("paths.test"), h.path())).mapToInt(h -> h.oldCount() + h.newCount()).sum() > SMALL) return List.of();
        for (ChangeHunk.Hunk h : hunks) {
            String before = fix.before.get(h.path()), after = fix.after.get(h.path());
            Style style = Tokens.style(h.path());
            if (before == null || after == null || h.oldCount() > SMALL) continue;
            for (String find : candidates(Tokens.of(before, style), Tokens.of(after, style), h, style, own)) {
                if (tried.size() < TRIED && seen.add(style + find)) tried.add(new Lesson("?", List.of(glob(h.path())), List.of(), find, "", "", fix.id, List.of()));
            }
        }
        List<Lesson> proven = new ArrayList<>();
        List<Proof> proofs = new ArrayList<>();
        for (Lesson l : tried) {
            try {
                l.valid();
            } catch (UsageException e) {
                continue;
            }
            Proof proof = fix.prove(l.finder());
            if (!proof.proven()) continue;
            proven.add(l);
            proofs.add(proof);
        }
        if (proven.isEmpty()) return List.of();
        List<Finder> finders = proven.stream().map(Lesson::finder).toList();
        List<List<Place>> today = Places.today(finders);
        List<List<Places.Wrote>> wrote = Places.history(finders, fix.id);
        List<Draft> drafts = new ArrayList<>();
        for (int i = 0; i < proven.size(); i++) if (today.get(i).size() <= OTHERS) drafts.add(new Draft(proven.get(i), proofs.get(i), today.get(i), wrote.get(i)));
        // first what more than one commit wrote, then what is still there, then the shorter one
        drafts.sort(Comparator.comparing((Draft d) -> d.wrote.size() > 1 ? 0 : 1).thenComparing(d -> d.today.isEmpty() ? 1 : 0)
                .thenComparing(d -> d.lesson.find().contains("$") || d.lesson.find().contains("...") ? 0 : 1).thenComparing(d -> d.lesson.find().length()));
        return drafts;
    }

    // All files of the kind the mistake was in: a mistake seldom comes back in the same file.
    static String glob(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1), ext = name.contains(".") ? "*" + name.substring(name.lastIndexOf('.')) : name;
        for (String root : List.of("src/main/", "src/test/")) if (path.startsWith(root) || path.contains("/" + root)) return "**/" + root + "**/" + ext;
        return "**/" + ext;
    }

    // The methods the files of the fix declare. A call of one of them changed because the fix changed the method.
    private static Set<String> declared(Fix fix) {
        Set<String> names = new java.util.HashSet<>();
        fix.after.forEach((path, text) -> {
            if (Tokens.style(path) == Style.TEXT) return;
            List<Token> t = Tokens.of(text, Tokens.style(path));
            for (int i = 1; i + 1 < t.size(); i++) {
                Token type = t.get(i - 1);
                if (t.get(i).kind() != Kind.WORD || !t.get(i + 1).text().equals("(") || !(type.kind() == Kind.WORD && !Set.of("new", "return", "throw", "else", "await", "in", "not", "and", "or").contains(type.text())
                        || type.text().equals(">") || type.text().equals("]"))) continue;
                names.add(t.get(i).text());
            }
        });
        return names;
    }

    private static List<String> candidates(List<Token> before, List<Token> after, ChangeHunk.Hunk h, Style style, Set<String> own) {
        int from = first(before, h.oldStart()), to = first(before, h.oldStart() + h.oldCount());
        int newFrom = first(after, h.newStart()), newTo = first(after, h.newStart() + h.newCount());
        List<String> out = new ArrayList<>();
        for (int at : changed(before.subList(from, to), after.subList(newFrom, newTo))) {
            int i = from + at;
            for (int open = enclosing(before, i), start; open >= 0; open = start > 0 ? enclosing(before, start - 1) : -1) {
                int close = closing(before, open);
                start = nameStart(before, open);
                if (start == open || close < 0 || close - start > 80) break;
                if (!own.contains(before.get(open - 1).text())) call(before, start, open, close, out);
                if (start <= from) break;
            }
            if (style == Style.HASH || style == Style.MARKUP || style == Style.SQL) window(before, from, to, i, out);
        }
        return out;
    }

    private static int first(List<Token> tokens, int line) {
        int i = 0;
        while (i < tokens.size() && tokens.get(i).line() < line) i++;
        return i;
    }

    // The places in the old tokens that the new ones leave out, or where they put something in: what a longest common part leaves over.
    private static List<Integer> changed(List<Token> a, List<Token> b) {
        List<Integer> at = new ArrayList<>();
        if (a.isEmpty() || (long) a.size() * b.size() > 400_000) return at;
        int[][] lcs = new int[a.size() + 1][b.size() + 1];
        for (int i = a.size() - 1; i >= 0; i--) for (int j = b.size() - 1; j >= 0; j--) {
            lcs[i][j] = same(a.get(i), b.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
        }
        for (int i = 0, j = 0; i < a.size(); ) {
            if (j < b.size() && same(a.get(i), b.get(j))) {
                i++;
                j++;
            } else if (j < b.size() && lcs[i][j + 1] >= lcs[i + 1][j]) {
                at.add(i);
                while (j < b.size() && lcs[i][j + 1] >= lcs[i + 1][j] && !same(a.get(i), b.get(j))) j++;
            } else at.add(i++);
        }
        return at.stream().distinct().toList();
    }

    private static boolean same(Token x, Token y) {
        return x.kind() == y.kind() && x.text().equals(y.text());
    }

    // The bracket ( whose inside, or whose name in front, holds token i.
    private static int enclosing(List<Token> t, int i) {
        if (i >= 0 && i + 1 < t.size() && t.get(i).kind() == Kind.WORD && t.get(i + 1).text().equals("(")) return i + 1;
        int depth = 0;
        for (int k = i; k >= 0 && i - k < 200; k--) {
            if (t.get(k).kind() != Kind.SIGN) continue;
            String s = t.get(k).text();
            if (s.equals(")") && k < i) depth++;
            else if (s.equals("(") && (k < i || i == k) && depth-- == 0) return k;
            else if (s.equals(";") || s.equals("{") || s.equals("}")) return -1;
        }
        return -1;
    }

    private static int closing(List<Token> t, int open) {
        int depth = 0;
        for (int k = open; k < t.size() && k - open < 200; k++) {
            if (t.get(k).kind() != Kind.SIGN) continue;
            if (t.get(k).text().equals("(")) depth++;
            else if (t.get(k).text().equals(")") && --depth == 0) return k;
        }
        return -1;
    }

    // Names.of.things( with new in front where it stands; a variable before the last dot is left out: .getBytes(
    private static int nameStart(List<Token> t, int open) {
        int k = open - 1;
        if (k < 0 || t.get(k).kind() != Kind.WORD) return open;
        while (k >= 2 && t.get(k - 1).text().equals(".") && t.get(k - 2).kind() == Kind.WORD && Character.isUpperCase(t.get(k - 2).text().charAt(0))) k -= 2;
        if (k >= 1 && t.get(k - 1).text().equals("new")) return k - 1;
        return k >= 1 && t.get(k - 1).text().equals(".") ? k - 1 : k;
    }

    private static void call(List<Token> t, int start, int open, int close, List<String> out) {
        List<String> exact = new ArrayList<>(), loose = new ArrayList<>();
        for (int from = open + 1, k = from, depth = 0; k <= close && open + 1 < close; k++) {
            String s = t.get(k).kind() == Kind.SIGN ? t.get(k).text() : "";
            if (k < close && (depth > 0 || !s.equals(","))) {
                depth += s.isEmpty() ? 0 : "([{".contains(s) ? 1 : ")]}".contains(s) ? -1 : 0;
                continue;
            }
            List<Token> arg = t.subList(from, k);
            Token only = arg.size() == 1 ? arg.get(0) : null;
            boolean variable = only != null && only.kind() == Kind.WORD && Character.isLowerCase(only.text().charAt(0)) && !Set.of("null", "true", "false", "this").contains(only.text());
            exact.add(variable ? "$X" : text(arg));
            loose.add(only != null && only.kind() == Kind.NUMBER ? "$NUMBER" : only != null && only.kind() == Kind.STRING ? "$STRING" : "$X");
            from = k + 1;
        }
        if (exact.size() > ARGUMENTS) return;
        // what is called on the result of another call often says more than the last name: .getFileName().toString()
        int inner = start >= 2 && t.get(start).text().equals(".") && t.get(start - 1).text().equals(")") ? opening(t, start - 1) : -1;
        String name = text(t.subList(start, open + 1));
        List<String> names = new ArrayList<>(List.of(name));
        if (inner > 0 && nameStart(t, inner) < inner) names.add(0, text(t.subList(nameStart(t, inner), inner + 1)) + (inner + 1 == start - 1 ? "" : "...") + ")" + name);
        for (String n : names) for (List<String> args : List.of(exact, loose)) {
            String find = n + String.join(", ", numbered(args)) + ")";
            if (args.stream().allMatch(a -> a.length() <= TEXT)) out.add(find);
        }
    }

    private static int opening(List<Token> t, int close) {
        int depth = 0;
        for (int k = close; k >= 0 && close - k < 200; k--) {
            if (t.get(k).kind() != Kind.SIGN) continue;
            if (t.get(k).text().equals(")")) depth++;
            else if (t.get(k).text().equals("(") && --depth == 0) return k;
        }
        return -1;
    }

    private static List<String> numbered(List<String> args) {
        int n = 0;
        List<String> out = new ArrayList<>();
        for (String a : args) out.add(a.equals("$X") ? "$" + (char) ('A' + n++ % 26) : a);
        return out;
    }

    // The changed token with two tokens on each side, as it stands: for settings and conditions, which are no calls.
    private static void window(List<Token> t, int from, int to, int i, List<String> out) {
        for (int width = 1; width <= 2; width++) {
            int a = Math.max(from, i - width), b = Math.min(to, i + width + 1);
            String find = text(t.subList(a, b));
            if (b - a >= 2 && find.length() <= 2 * TEXT) out.add(find);
        }
    }

    private static String text(List<Token> tokens) {
        StringBuilder out = new StringBuilder();
        Token last = null;
        for (Token t : tokens) {
            String s = t.kind() == Kind.STRING && !t.text().startsWith("/") ? '"' + t.text() + '"' : t.text();
            if (last != null && (last.kind() != Kind.SIGN && t.kind() != Kind.SIGN || last.end() < t.start())) out.append(' ');
            out.append(s.replace('\n', ' '));
            last = t;
        }
        return out.toString();
    }
}
