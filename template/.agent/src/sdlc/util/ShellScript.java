package sdlc.util;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// A script as a POSIX shell reads it, before any rule looks at its words. Comments and the texts of heredocs are no part of a
// command, and a quote in one of them ("it's fine") opens nothing: left in the line, it would hide every command after it.
//   line    the script without them
//   live    the text of each $(...) and `...` that runs, those in the text of an unquoted heredoc included; the outermost only
//   texts   the heredoc texts that may be commands (bash <<EOF); the text of a file (cat > FILE <<EOF) and of a commit message is not
public record ShellScript(String line, List<String> live, List<String> texts) {
    // cat > FILE <<WORD: only this plain shape is a file's text (the program is cat, it has no operand, its output goes to one
    // plainly named file): then no pipe, group or $(...) around it receives the text. The file may be named with a variable
    // ($DIR/notes.json): the name is still checked as the target of the write, like any other.
    private static final String NAMED = "\\$[A-Za-z_][A-Za-z0-9_]*|\\$\\{[A-Za-z_][A-Za-z0-9_]*\\}";
    private static final String PLAIN_PATH = "(?:(?:[A-Za-z0-9_./@%+,=~-]|" + NAMED + ")+|\"(?:[A-Za-z0-9_./@%+,=~ -]|" + NAMED + ")+\"|'[A-Za-z0-9_./@%+,=~ -]+')";
    private static final Pattern CAT_BEFORE = Pattern.compile("[ \\t]*cat(?:[ \\t]+-)?[ \\t]*(>>?[ \\t]*" + PLAIN_PATH + "[ \\t]*)?");
    private static final Pattern CAT_AFTER = Pattern.compile("[ \\t]*(>>?[ \\t]*" + PLAIN_PATH + ")?[ \\t]*");
    // git commit -F - <<WORD: the lines are the commit message
    private static final Pattern COMMIT_BEFORE = Pattern.compile("[ \\t]*git[ \\t]+commit(?:[ \\t]+(?:-q|--quiet|-a|--all|-s|--signoff))*[ \\t]+(?:-F[ \\t]*-|--file=-)(?:[ \\t]+(?:-q|--quiet|-a|--all|-s|--signoff))*[ \\t]*");
    // a cat of the line's own making (a function, an alias, another PATH) may run what it reads
    private static final Pattern OWN_CAT = Pattern.compile("\\b(?:cat\\s*\\(|function\\s+cat\\b|(?:alias|PATH|hash|enable)\\b)");
    private static final int DEEPEST = 40, LONGEST_SUM = 2000;

    public static ShellScript read(String script) {
        if (script.indexOf('#') < 0 && !script.contains("<<") && !script.contains("$(") && script.indexOf('`') < 0) return new ShellScript(script, List.of(), List.of());
        Reader r = new Reader(script);
        while (r.i < script.length()) r.commands(false);
        return new ShellScript(r.out.toString(), List.copyOf(r.live), List.copyOf(r.texts));
    }

    // <<WORD: the end word, whether a quote keeps the text from being expanded, whether tabs before a line go (<<-), and where
    // in the output its command starts, the sign stands and the word ends
    private record Heredoc(String word, boolean quoted, boolean tabs, int command, int sign, int after) {}

    private static final class Reader {
        private final String s;
        private final boolean ownCat;
        private final StringBuilder out = new StringBuilder();
        private final List<String> live = new ArrayList<>(), texts = new ArrayList<>();
        private int i, depth;

        Reader(String s) {
            this.s = s;
            this.ownCat = OWN_CAT.matcher(s).find();
        }

        private void copy(int n) {
            int end = Math.min(s.length(), i + n);
            out.append(s, i, end);
            i = end;
        }

        private boolean at(String text) {
            return s.startsWith(text, i);
        }

        // Up to the end of the script, or up to the ) that closes the $( it stands in
        void commands(boolean inside) {
            int groups = 0, command = out.length();
            boolean word = false; // a # inside a word is no comment
            List<Heredoc> heredocs = new ArrayList<>();
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '\\') {
                    word |= !at("\\\n");
                    copy(2);
                } else if (c == '\'' || c == '"' || c == '`' || c == '$') {
                    quoted(c);
                    word = true;
                } else if (c == '#' && !word) {
                    int eol = s.indexOf('\n', i); // a backslash at its end joins no line to it
                    i = eol < 0 ? s.length() : eol;
                } else if (at("<<<")) {
                    copy(3);
                    word = false;
                } else if (at("<<")) {
                    Heredoc h = heredoc(command);
                    if (h != null) heredocs.add(h);
                    word = false;
                } else if (c == '(' && sum(i)) {
                    sum();
                    word = false;
                } else if (c == ')' && inside && groups == 0) {
                    return;
                } else {
                    copy(1);
                    word = " \t\r\n;&|()<>".indexOf(c) < 0;
                    if (c == '(') groups++;
                    if (c == ')') groups = Math.max(0, groups - 1);
                    if (c == '\n' && !heredocs.isEmpty()) {
                        for (Heredoc h : heredocs) {
                            text(h, heredocs.size() == 1, inside);
                            if (h != heredocs.get(heredocs.size() - 1)) i = Math.min(s.length(), s.indexOf('\n', i) < 0 ? s.length() : s.indexOf('\n', i) + 1);
                        }
                        heredocs.clear();
                    }
                    if (";&|()\n".indexOf(c) >= 0) command = out.length();
                }
            }
        }

        // '...', $'...', "...", `...`, ${...}, $((...)) and $(...), whole
        private void quoted(char c) {
            if (c == '\'') {
                int end = s.indexOf('\'', i + 1);
                copy(end < 0 ? s.length() : end + 1 - i);
            } else if (c == '"') {
                copy(1);
                inQuotes('"');
            } else if (c == '`') {
                int end = i + 1;
                while (end < s.length() && s.charAt(end) != '`') end += s.charAt(end) == '\\' ? 2 : 1;
                end = Math.min(end, s.length());
                if (depth == 0) live.add(s.substring(i + 1, end).replace("\\`", "`"));
                copy(end + 1 - i);
            } else if (at("$'")) {
                int end = i + 2;
                while (end < s.length() && s.charAt(end) != '\'') end += s.charAt(end) == '\\' ? 2 : 1;
                copy(end + 1 - i);
            } else {
                expansion(false);
            }
        }

        private void expansion(boolean inQuotes) {
            if (at("${")) {
                copy(2);
                while (i < s.length() && s.charAt(i) != '}') {
                    char c = s.charAt(i);
                    if (c == '\\') copy(2);
                    else if (c == '"' || c == '`' || c == '$' || c == '\'' && !inQuotes) quoted(c);
                    else copy(1);
                }
                copy(1);
            } else if (at("$((") && sum(i + 1)) {
                copy(1);
                sum();
            } else if (at("$(") && depth < DEEPEST) {
                copy(2);
                int from = i;
                depth++;
                commands(true);
                depth--;
                if (depth == 0) live.add(s.substring(from, i));
                copy(1);
            } else {
                copy(1);
            }
        }

        // Up to the closing quote; with no quote (end 0) the text of a heredoc, to its end
        private void inQuotes(char end) {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '\\') {
                    copy(2);
                } else if (c == end) {
                    copy(1);
                    return;
                } else if (c == '`') {
                    quoted(c);
                } else if (c == '$') {
                    expansion(true);
                } else {
                    copy(1);
                }
            }
        }

        // ((...)) is arithmetic: << shifts in it and # is a number's base. $((a); (b)) is a subshell that starts with one.
        private boolean sum(int open) {
            if (!s.startsWith("((", open)) return false;
            String text = s.substring(open, Math.min(s.length(), open + LONGEST_SUM));
            int close = ShellWords.closing(text, 0);
            return close > 0 && ShellWords.closing(text, 1) == close - 1;
        }

        private void sum() {
            int end = i + ShellWords.closing(s.substring(i, Math.min(s.length(), i + LONGEST_SUM)), 0) + 1;
            while (i < end) {
                char c = s.charAt(i);
                if (c == '`' || c == '$') quoted(c);
                else copy(1);
            }
        }

        private Heredoc heredoc(int command) {
            int sign = out.length();
            copy(2);
            boolean tabs = at("-"), quoted = false;
            if (tabs) copy(1);
            while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) copy(1);
            StringBuilder word = new StringBuilder();
            while (i < s.length() && " \t\r\n;&|()<>".indexOf(s.charAt(i)) < 0) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < s.length()) {
                    word.append(s.charAt(i + 1));
                    quoted = true;
                    copy(2);
                } else if (c == '\'' || c == '"') {
                    int end = s.indexOf(c, i + 1);
                    if (end < 0) end = s.length();
                    word.append(s, i + 1, end);
                    quoted = true;
                    copy(end + 1 - i);
                } else {
                    word.append(c);
                    copy(1);
                }
            }
            return word.isEmpty() && !quoted ? null : new Heredoc(word.toString(), quoted, tabs, command, sign, out.length());
        }

        // Takes the lines up to the end word out of the script. As bash reads them: the end word stands alone on its line; with
        // none the text goes to the end of the script; inside $(...) a ) may follow the word.
        private void text(Heredoc h, boolean only, boolean inside) {
            int from = Math.min(i, s.length()), end = -1, after = s.length();
            for (int start = from; start < s.length() && end < 0;) {
                int eol = s.indexOf('\n', start), first = start;
                if (eol < 0) eol = s.length();
                while (h.tabs() && first < eol && s.charAt(first) == '\t') first++;
                boolean word = s.startsWith(h.word(), first);
                int rest = first + h.word().length();
                if (word && (rest == eol || rest == eol - 1 && s.charAt(rest) == '\r' || inside && rest < eol && s.charAt(rest) == ')')) {
                    end = start;
                    after = rest;
                }
                start = eol + 1;
            }
            String text = s.substring(from, end < 0 ? s.length() : end);
            i = after;
            if (depth > 0) return; // read with the $(...) it stands in
            if (!h.quoted()) {
                Reader r = new Reader(text);
                while (r.i < text.length()) r.inQuotes((char) 0);
                live.addAll(r.live);
            }
            // a line like "  EOF" ends no text in bash, but whoever wrote it may have meant so: what follows is read
            boolean sure = end >= 0 && text.lines().noneMatch(l -> l.strip().equals(h.word()));
            if (!(only && sure && data(h))) texts.add(text);
        }

        private boolean data(Heredoc h) {
            String before = out.substring(h.command(), h.sign()), rest = out.substring(h.after(), out.length() - 1);
            Matcher first = CAT_BEFORE.matcher(before), last = CAT_AFTER.matcher(rest);
            boolean file = !ownCat && first.matches() && last.matches() && (first.group(1) == null) != (last.group(1) == null);
            return file || COMMIT_BEFORE.matcher(before).matches() && rest.isBlank();
        }
    }
}
