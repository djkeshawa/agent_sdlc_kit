package sdlc.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

// A command line read as bash reads it, beside ShellWords' reading: a # that starts a word begins a comment up to the line's end
// (a backslash there joins nothing), the text of a here-document is no command, and $(...) and `...` inside double quotes hold
// commands with quoting of their own. A quote in a comment or in a here-document then shifts nothing, and what $(...) runs is read.
// Where bash itself reads a construct in a way that depends on its version, the reading says so (unsure), and the guard refuses.
public final class BashReading {
    // globs: the words whose *, ? or [ the shell left unquoted, which it fills in with the names of files that match.
    public record Result(List<List<String>> commands, List<String> substitutions, String unsure, List<Fed> fed, List<ShellWords.Link> links, Set<String> globs) {}

    // The text of a here-document, the command it is given to, and the commands that command pipes into, in order (an empty
    // one: a pipe the line does not finish).
    public record Fed(List<String> command, List<List<String>> then, String text) {}

    private record Heredoc(String word, boolean tabs, boolean quoted, List<String> command) {}

    private static final int MAX_DEPTH = 32;
    private static final int MAX_STEPS = 4_000_000;
    private final String s;
    private final int[] steps;
    private int i;
    private final int depth;
    private final List<List<String>> out;
    private final List<String> subs;
    private final List<Fed> fed;
    private final Set<List<String>> pipes;
    private final List<Heredoc> pending = new ArrayList<>();
    private String unsure;
    private List<String> words = new ArrayList<>();
    private final StringBuilder w = new StringBuilder();
    private boolean inWord;
    // whether a quote or a backslash took part in the word: such a word is no descriptor number before a redirection ("1">x)
    private boolean quotedWord;
    // The signs bash expands in a word when they stand unquoted: { } and , of a brace expansion, and *, ? and [ of a pattern. The
    // word holds them as these marks until it ends, so that a quoted or escaped sign stays a plain one.
    private static final char OPEN = '\uE000', CLOSE = '\uE001', COMMA = '\uE002', STAR = '\uE003', QUESTION = '\uE004', BRACKET = '\uE005';
    private static final String SIGNS = "{},*?[", MARKS = "" + OPEN + CLOSE + COMMA + STAR + QUESTION + BRACKET;
    private static final int MAX_WORDS = 1000;
    private Set<String> globs = new java.util.LinkedHashSet<>();
    // where each command of out stands (shared with the readings of $(...), which start a level deeper)
    private List<ShellWords.Link> links = new ArrayList<>();
    private int base, open;
    private boolean opens;

    private BashReading(String s, int start, int depth, List<List<String>> out, List<String> subs, List<Fed> fed, Set<List<String>> pipes, int[] steps) {
        this.s = s;
        this.steps = steps;
        this.i = start;
        this.depth = depth;
        this.out = out;
        this.subs = subs;
        this.fed = fed;
        this.pipes = pipes;
    }

    public static Result read(String line) {
        BashReading r = new BashReading(line, 0, 0, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), Collections.newSetFromMap(new IdentityHashMap<>()), new int[1]);
        r.list(false);
        return new Result(r.out, r.subs, r.unsure, r.fed, r.links, r.globs);
    }

    // Commands up to the end, or up to the ) that closes a $( when closing is set. True when that ) was met.
    private boolean list(boolean closing) {
        open = 0;
        while (i < s.length() && !spent()) {
            char c = s.charAt(i);
            char next = i + 1 < s.length() ? s.charAt(i + 1) : 0;
            if (c == '\\' && next == '\n') {
                i += 2;
            } else if (c == '\\') {
                w.append(next == 0 ? '\\' : next);
                inWord = true;
                quotedWord = true;
                i += next == 0 ? 1 : 2;
            } else if (c == '#' && !inWord) {
                while (i < s.length() && s.charAt(i) != '\n') i++;
            } else if (c == '\'') {
                quotedWord = true;
                int end = s.indexOf('\'', i + 1);
                if (end < 0) {
                    w.append(c);
                    i++;
                } else {
                    w.append(s, i + 1, end);
                    i = end + 1;
                }
                inWord = true;
            } else if (c == '$' && next == '\'') {
                i = Math.min(s.length(), ShellWords.ansiC(s, i + 2, w) + 1);
                inWord = true;
                quotedWord = true;
            } else if (c == '"' || c == '$' && next == '"') {
                if (c == '$') i++;
                quotedWord = true;
                quoted(false);
            } else if (c == '`') {
                backtick();
            } else if (c == '$' && next == '(') {
                dollarParen();
            } else if (c == '$' && next == '{') {
                brace();
            } else if (c == '(' && next == '(' && !inWord && words.isEmpty()) {
                int start = i;
                i = arithmetic(i + 2);
                if (i < 0) {
                    i = start + 1;
                    endCommand("(");
                    open++;
                    opens = true;
                }
            } else if (c == '(') {
                endCommand("(");
                open++;
                opens = true;
                i++;
            } else if (c == ')') {
                endCommand(")");
                i++;
                if (closing && open == 0) return true;
                open = Math.max(0, open - 1);
            } else if (c == '\n') {
                endCommand("\n");
                i++;
                if (!pending.isEmpty()) bodies();
            } else if (c == '&' && next == '>') {
                flush();
                words.add("&>");
                i += 2;
                if (i < s.length() && s.charAt(i) == '>') i++;
            } else if (c == ';' || c == '&' || c == '|') {
                flush();
                if (c == '|' && next != '|' && !words.isEmpty()) pipes.add(words);
                endCommand((c == '&' || c == '|') && next == c ? "" + c + c : String.valueOf(c));
                i++;
            } else if (c == '<' || c == '>') {
                redirect(c, next);
            } else if (Character.isWhitespace(c)) {
                flush();
                i++;
            } else {
                int sign = SIGNS.indexOf(c);
                w.append(sign >= 0 ? MARKS.charAt(sign) : c);
                inWord = true;
                i++;
            }
        }
        endCommand("");
        return false;
    }

    private void redirect(char c, char next) {
        String fd = "";
        String named = w.toString();
        if (inWord && !quotedWord && !w.isEmpty() && w.chars().allMatch(d -> d >= '0' && d <= '9')) {
            fd = w.toString();
            w.setLength(0);
            inWord = false;
        } else if (inWord && !quotedWord && named.length() > 2 && named.charAt(0) == OPEN && named.charAt(named.length() - 1) == CLOSE
                && named.substring(1, named.length() - 1).matches("[A-Za-z_][A-Za-z0-9_]*")) {
            fd = "10"; // {name}>file: bash opens a descriptor of 10 or more and keeps its number in name
            w.setLength(0);
            inWord = false;
        }
        flush();
        if (next == '(') { // <(...) and >(...): the command inside runs, the word is a name
            sub(i, i + 2);
            return;
        }
        if (c == '<') {
            if (s.startsWith("<<<", i)) { // a here-string: the word after it is text fed to the command, not one of its words
                words.add(fd + "<<<");
                i += 3;
            } else if (next == '<') {
                i += 2;
                boolean tabs = i < s.length() && s.charAt(i) == '-';
                if (tabs) i++;
                heredoc(tabs);
            } else if (next == '>') { // N<> FILE: opens FILE to read and write (made when missing)
                words.add(fd + "<>");
                i += 2;
            } else if (next == '&') { // N<&M: N reads what M holds, which ShellRules cannot see
                i += 2;
                int from = i;
                while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '-')) i++;
                words.add(fd + "<&");
                words.add(s.substring(from, i));
            } else { // < FILE: the command reads FILE; the word after it is no word of the command's own
                words.add(fd + "<");
                i++;
            }
            return;
        }
        String op = fd + ">";
        i++;
        if (i < s.length() && s.charAt(i) == '>') {
            op += ">";
            i++;
        } else if (i < s.length() && s.charAt(i) == '|') {
            i++;
        }
        if (i < s.length() && s.charAt(i) == '&') {
            i++;
            int j = i;
            while (j < s.length() && (Character.isDigit(s.charAt(j)) || s.charAt(j) == '-')) j++;
            if (j > i && (j == s.length() || " \t\n;&|<>()".indexOf(s.charAt(j)) >= 0)) {
                i = j; // >&2, >&-: another file descriptor, no file
                return;
            }
        }
        words.add(op);
    }

    // The end word of a here-document: quotes are taken off it, and any quote in it keeps $( and ` in the text from running.
    private void heredoc(boolean tabs) {
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) i++;
        StringBuilder word = new StringBuilder();
        boolean quoted = false;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || ";&|<>()".indexOf(c) >= 0) break;
            if (c == '\\' && i + 1 < s.length()) {
                word.append(s.charAt(i + 1));
                quoted = true;
                i += 2;
            } else if (c == '\'' || c == '"') {
                int end = s.indexOf(c, i + 1);
                if (end < 0) break;
                word.append(s, i + 1, end);
                quoted = true;
                i = end + 1;
            } else if (c == '$' && i + 1 < s.length() && s.charAt(i + 1) == '\'') {
                i = Math.min(s.length(), ShellWords.ansiC(s, i + 2, word) + 1);
                quoted = true;
            } else {
                word.append(c);
                i++;
            }
        }
        if (word.isEmpty() || word.indexOf("\n") >= 0) {
            unsure("a here-document (<<) has no end word the guard can read, so it cannot tell where its text ends. Put the end word right after <<, as in <<'EOF'.");
            return;
        }
        pending.add(new Heredoc(word.toString(), tabs, quoted, words));
    }

    // The text of each here-document that waits, in order, from the start of the next line to its end line. Its lines run nothing;
    // without a quote on the end word, $( and ` in them do. With no end line, the lines are read as commands, which is stricter.
    private void bodies() {
        List<Heredoc> docs = new ArrayList<>(pending);
        pending.clear();
        for (Heredoc h : docs) {
            int start = i;
            StringBuilder body = new StringBuilder();
            boolean found = false;
            while (i < s.length()) {
                int e = s.indexOf('\n', i);
                String line = s.substring(i, e < 0 ? s.length() : e);
                while (!h.quoted && e >= 0 && trailingBackslashes(line) % 2 != 0) { // unquoted: a backslash at the line's end joins the next line
                    int f = s.indexOf('\n', e + 1);
                    line = line.substring(0, line.length() - 1) + s.substring(e + 1, f < 0 ? s.length() : f);
                    e = f;
                }
                String bare = h.tabs ? line.replaceFirst("^\t+", "") : line;
                i = e < 0 ? s.length() : e + 1;
                if (bare.equals(h.word)) {
                    found = true;
                    break;
                }
                if (depth > 0 && bare.startsWith(h.word) && bare.substring(h.word.length()).strip().startsWith(")")) {
                    unsure("a here-document inside $(...) or `...` ends on a line that holds more than its end word `" + SafeOut.oneLine(h.word)
                            + "`; shells read that differently. End it on a line of its own.");
                }
                body.append(line).append('\n');
            }
            if (!found) {
                i = start;
                return;
            }
            fed.add(new Fed(h.command, pipedInto(h.command), body.toString()));
            if (!h.quoted) {
                BashReading text = inner(new BashReading(body.toString(), 0, depth + 1, out, subs, fed, pipes, steps));
                text.quoted(true);
                inherit(text);
            }
        }
    }

    private List<List<String>> pipedInto(List<String> command) {
        List<List<String>> then = new ArrayList<>();
        int at = -1;
        for (int k = 0; k < out.size(); k++) if (out.get(k) == command) at = k;
        if (at < 0) return pipes.contains(command) ? List.of(List.of()) : then;
        while (pipes.contains(out.get(at))) {
            if (++at >= out.size()) {
                then.add(List.of());
                break;
            }
            then.add(out.get(at));
        }
        return then;
    }

    private static int trailingBackslashes(String line) {
        int n = 0;
        while (n < line.length() && line.charAt(line.length() - 1 - n) == '\\') n++;
        return n;
    }

    // "...": a backslash escapes only $ ` " \ and a line break; $( ` and ${ hold their own quoting. In a here-document's text
    // (heredoc) the text runs to its end and " is a plain sign. With no closing quote, the quote is read as a plain sign.
    private void quoted(boolean heredoc) {
        int open = i, length = w.length();
        if (!heredoc) i++;
        while (i < s.length() && !spent()) {
            char c = s.charAt(i);
            char next = i + 1 < s.length() ? s.charAt(i + 1) : 0;
            if (c == '\\' && next == '\n') {
                i += 2;
            } else if (c == '\\' && next != 0 && "$`\"\\".indexOf(next) >= 0) {
                w.append(next);
                i += 2;
            } else if (c == '$' && next == '(') {
                dollarParen();
            } else if (c == '$' && next == '{') {
                brace();
            } else if (c == '`') {
                backtick();
            } else if (c == '"' && !heredoc) {
                i++;
                inWord = true;
                return;
            } else {
                w.append(c);
                i++;
            }
        }
        if (heredoc) return;
        w.setLength(length);
        w.append('"');
        i = open + 1;
        inWord = true;
    }

    // $(...) holds commands; $((...)) is arithmetic, whose $( and ` still run. The word keeps the text as written.
    private void dollarParen() {
        int start = i;
        if (s.startsWith("$((", i)) {
            int end = arithmetic(i + 3);
            if (end >= 0) {
                w.append(s, start, end);
                i = end;
                inWord = true;
                return;
            }
        }
        sub(start, i + 2);
    }

    // The commands of $(...), <(...) or >(...) that starts at start, whose text starts at content.
    private void sub(int start, int content) {
        if (depth >= MAX_DEPTH) {
            unsure("the command nests $(...) more than " + MAX_DEPTH + " levels deep; the guard cannot check that. Write it in plain steps.");
            i = s.length();
            return;
        }
        BashReading inner = inner(new BashReading(s, content, depth + 1, out, subs, fed, pipes, steps));
        boolean closed = inner.list(true);
        inherit(inner);
        if (!inner.pending.isEmpty()) {
            unsure("a here-document starts inside $(...), and the $(...) ends before its line does; shells read what follows differently. Write the here-document over whole lines.");
        }
        if (!closed) { // no ) closes it: bash runs nothing from here on, and the inner reading took the rest as commands
            w.append(s, start, s.length());
            i = s.length();
            inWord = true;
            return;
        }
        subs.add(s.substring(content, inner.i - 1));
        w.append(s, start, inner.i);
        i = inner.i;
        inWord = true;
    }

    // The index after the )) that ends arithmetic begun before from, or -1 when none does.
    private int arithmetic(int from) {
        int open = 0, j = from;
        while (j < s.length() && !spent()) {
            char c = s.charAt(j);
            if (c == '\\') {
                j += 2;
            } else if (c == '\'' || c == '"') {
                int end = s.indexOf(c, j + 1);
                if (end < 0) return -1;
                j = end + 1;
            } else if (c == '$' && j + 1 < s.length() && s.charAt(j + 1) == '(' && !s.startsWith("$((", j) || c == '`') {
                int at = i;
                StringBuilder saved = new StringBuilder(w);
                boolean was = inWord;
                i = j;
                if (c == '`') backtick();
                else dollarParen();
                j = i;
                i = at;
                w.setLength(0);
                w.append(saved);
                inWord = was;
            } else if (c == '(') {
                open++;
                j++;
            } else if (c == ')' && open == 0) {
                return j + 1 < s.length() && s.charAt(j + 1) == ')' ? j + 2 : -1;
            } else if (c == ')') {
                open--;
                j++;
            } else {
                j++;
            }
        }
        return -1;
    }

    // `...`: the text runs to the first backquote no backslash escapes; inside it \` \\ \$ lose their backslash, and it is read again.
    private void backtick() {
        int j = i + 1;
        while (j < s.length() && s.charAt(j) != '`') j += s.charAt(j) == '\\' ? 2 : 1;
        if (j >= s.length()) {
            w.append('`');
            i++;
            inWord = true;
            return;
        }
        StringBuilder text = new StringBuilder();
        for (int k = i + 1; k < j; k++) {
            char c = s.charAt(k);
            if (c == '\\' && k + 1 < j && "`\\$".indexOf(s.charAt(k + 1)) >= 0) c = s.charAt(++k);
            text.append(c);
        }
        if (depth >= MAX_DEPTH) {
            unsure("the command nests `...` more than " + MAX_DEPTH + " levels deep; the guard cannot check that. Write it in plain steps.");
            i = s.length();
            return;
        }
        BashReading inner = inner(new BashReading(text.toString(), 0, depth + 1, out, subs, fed, pipes, steps));
        inner.list(false);
        inherit(inner);
        if (!inner.pending.isEmpty()) {
            unsure("a here-document starts inside `...`, and the `...` ends before its line does; shells read what follows differently. Write the here-document over whole lines.");
        }
        subs.add(text.toString());
        w.append(s, i, j + 1);
        i = j + 1;
        inWord = true;
    }

    // ${...}: up to the } that closes it, past quotes, $( and ` inside it, whose commands are read. The word keeps the text as written.
    private void brace() {
        int start = i, open = 0;
        i += 2;
        while (i < s.length() && !spent()) {
            char c = s.charAt(i);
            char next = i + 1 < s.length() ? s.charAt(i + 1) : 0;
            if (c == '\\') {
                i += 2;
            } else if (c == '\'') {
                int end = s.indexOf('\'', i + 1);
                i = end < 0 ? s.length() : end + 1;
            } else if (c == '"') {
                int length = w.length();
                quoted(false);
                w.setLength(length);
            } else if (c == '$' && (next == '(' || next == '{') || c == '`') {
                int length = w.length();
                if (c == '`') backtick();
                else if (next == '(') dollarParen();
                else open++;
                if (c == '$' && next == '{') i += 2;
                w.setLength(length);
            } else if (c == '}' && open > 0) {
                open--;
                i++;
            } else if (c == '}') {
                i++;
                w.append(s, start, i);
                inWord = true;
                return;
            } else {
                i++;
            }
        }
        w.append(s.charAt(start));
        i = start + 1;
        inWord = true;
    }

    private boolean spent() {
        if (++steps[0] <= MAX_STEPS) return false;
        unsure("the command is too long or nests too deeply for the guard to read. Write it in plain steps, or put it in a script file.");
        i = s.length();
        return true;
    }

    private void inherit(BashReading inner) {
        if (unsure == null) unsure = inner.unsure;
    }

    private void unsure(String why) {
        if (unsure == null) unsure = why;
    }

    private void flush() {
        if (inWord) {
            String marked = w.toString();
            String word = plain(marked);
            if (depth > 0 && words.isEmpty() && word.equals("case")) {
                unsure("a case statement inside $(...) or `...` ends its patterns with ), which shells read in different ways. Write it in plain steps.");
            }
            // a NAME=value word sets a name: bash expands no braces in it
            boolean assignment = words.isEmpty() && word.matches("(?s)^[A-Za-z_][A-Za-z0-9_]*=.*");
            List<String> expanded = marked.indexOf(OPEN) >= 0 && !assignment ? braces(marked) : List.of(marked);
            if (expanded == null) {
                unsure("a brace expansion makes more than " + MAX_WORDS + " words. Name the files or run it in parts.");
                expanded = List.of(marked);
            }
            for (String e : expanded) {
                String plain = plain(e);
                if (plain.isEmpty() && !quotedWord && expanded.size() > 1) continue; // {-f,}: bash drops the empty word
                if (!assignment && (e.indexOf(STAR) >= 0 || e.indexOf(QUESTION) >= 0 || e.indexOf(BRACKET) >= 0)) globs.add(plain);
                words.add(plain);
            }
        }
        w.setLength(0);
        inWord = false;
        quotedWord = false;
    }

    private static String plain(String marked) {
        StringBuilder out = new StringBuilder(marked.length());
        for (char c : marked.toCharArray()) {
            int m = MARKS.indexOf(c);
            out.append(m >= 0 ? SIGNS.charAt(m) : c);
        }
        return out.toString();
    }

    // Bash's brace expansion of a marked word: a{b,c}d is abd and acd, {1..3} and {a..c} are sequences, braces nest, and a brace
    // with neither a comma nor a sequence inside it is a plain sign ({}, {v}). Null: more than MAX_WORDS words.
    private static List<String> braces(String marked) {
        List<String> out = new ArrayList<>();
        return expand(marked, out) ? out : null;
    }

    private static boolean expand(String word, List<String> out) {
        for (int o = word.indexOf(OPEN); o >= 0; o = word.indexOf(OPEN, o + 1)) {
            int level = 0, close = -1;
            List<Integer> commas = new ArrayList<>();
            for (int k = o + 1; k < word.length() && close < 0; k++) {
                char c = word.charAt(k);
                if (c == OPEN) level++;
                else if (c == CLOSE && level > 0) level--;
                else if (c == CLOSE) close = k;
                else if (c == COMMA && level == 0) commas.add(k);
            }
            if (close < 0) break;
            List<String> alternatives = new ArrayList<>();
            if (!commas.isEmpty()) {
                int from = o + 1;
                for (int k : commas) {
                    alternatives.add(word.substring(from, k));
                    from = k + 1;
                }
                alternatives.add(word.substring(from, close));
            } else {
                alternatives = sequence(word.substring(o + 1, close));
                if (alternatives == null) continue;
            }
            String prefix = word.substring(0, o), suffix = word.substring(close + 1);
            for (String a : alternatives) if (!expand(prefix + a + suffix, out)) return false;
            return true;
        }
        out.add(word);
        return out.size() <= MAX_WORDS;
    }

    // {1..5}, {5..1..2}, {a..e}: the words of a sequence; null when the text is none
    private static List<String> sequence(String inside) {
        java.util.regex.Matcher m = SEQUENCE.matcher(inside);
        if (!m.matches()) return null;
        boolean numbers = m.group(1).length() > 1 || Character.isDigit(m.group(1).charAt(0));
        if (numbers != (m.group(2).length() > 1 || Character.isDigit(m.group(2).charAt(0)))) return null;
        long a, b, step;
        try {
            a = numbers ? Long.parseLong(m.group(1)) : m.group(1).charAt(0);
            b = numbers ? Long.parseLong(m.group(2)) : m.group(2).charAt(0);
            step = m.group(4) == null ? 1 : Math.max(1, Math.abs(Long.parseLong(m.group(4))));
        } catch (NumberFormatException e) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (long v = a; (a <= b ? v <= b : v >= b) && out.size() <= MAX_WORDS; v += a <= b ? step : -step) {
            out.add(numbers ? Long.toString(v) : String.valueOf((char) v));
        }
        return out;
    }

    private static final java.util.regex.Pattern SEQUENCE = java.util.regex.Pattern.compile("^(-?[0-9]+|[A-Za-z])\\.\\.(-?[0-9]+|[A-Za-z])(\\.\\.(-?[0-9]+))?$");

    private void endCommand(String after) {
        flush();
        if (!words.isEmpty()) {
            out.add(words);
            links.add(new ShellWords.Link(base + open, after, opens));
            opens = false;
        }
        words = new ArrayList<>();
    }

    // A reading of $(...), `...` or a here-document's text inside this one: its commands go to the same lists, a level deeper.
    private BashReading inner(BashReading r) {
        r.links = links;
        r.globs = globs;
        r.base = base + open + 1;
        r.opens = true;
        return r;
    }
}
