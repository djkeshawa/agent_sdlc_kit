package sdlc.util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// A script as a POSIX shell reads it, before any rule looks at its words. Comments and the texts of heredocs are no part of a
// command, and a quote in one of them ("it's fine") opens nothing: left in the line, it would hide every command after it.
//   line    the script without them
//   live    the text of each $(...) and `...` that runs, those in the text of an unquoted heredoc included; the outermost only
//   texts   the heredoc texts that may be commands (bash <<EOF); the text of a file or of a message is not
//   typed   the texts among them that stand between quoted end words and end where every shell ends them, each with its place in the line
//   unsure  a # after a bracket was read one way, and a shell may read it the other way
public record ShellScript(String line, List<String> live, List<String> texts, List<Typed> typed, boolean unsure) {
    /** Where the command starts that reads the text, where its << stands and where the end word behind it ends, all in the line. */
    public record Typed(int command, int sign, int after, String text) {}

    // a program of the line's own making (a function, an alias, another PATH) may run what it reads
    private static final Pattern OWN_CAT = Pattern.compile("\\b(?:cat\\s*\\(|function\\s+cat\\b|(?:alias|PATH|hash|enable)\\b)");
    private static final Pattern FUNCTION = Pattern.compile("([A-Za-z_][A-Za-z0-9_-]*)[ \\t]*\\([ \\t]*\\)");
    private static final Set<String> BEFORE_COMMAND = Set.of("{", "if", "then", "else", "elif", "while", "until", "do", "!", "time");
    // These print or store the text they read, and run none of it
    private static final Set<String> READERS = Set.of("cat", "tee", "grep", "egrep", "fgrep", "wc", "head", "tail", "cut", "tr", "uniq", "diff", "cmp", "jq");
    // These run a command only where the text has one of their own signs for it: \\! rm x, .shell rm x, copy t to program 'rm x'
    private static final Set<String> SQL = Set.of("mysql", "mariadb", "psql", "sqlite3");
    private static final Pattern SQL_RUNS = Pattern.compile("\\\\|(?im)^\\s*\\.|\\b(?:system|shell|program|pager|tee|source|outfile|dumpfile)\\b");
    private static final Set<String> HARMLESS = Set.of("echo", "printf", "read", "mapfile", "readarray", "for", "done", "fi", "}", "test", "[", "[[", "true", ":", "date", "sleep",
            "ls", "mkdir", "basename", "dirname", "return", "exit", "break", "continue");
    // the commands of the shell that read a text: read X <<EOF, while ... done <<EOF, : <<EOF
    private static final Set<String> TAKES = Set.of("read", "mapfile", "readarray", "done", "fi", "}", ":", "true");
    private static final Set<String> GIT = Set.of("commit", "add", "status", "log", "diff", "show", "tag", "push", "branch", "rev-parse"), GH = Set.of("pr", "issue", "release");
    // a name git, a pager or the shell itself runs the value of
    private static final Pattern VALUE = Pattern.compile("(?!GIT_|GH_|BASH|ENV=|LD_|PS\\d|PROMPT|[A-Z]*(?:PATH|PAGER|EDITOR|VISUAL))[A-Za-z_][A-Za-z0-9_]*\\+?=.*", Pattern.DOTALL);
    private static final Pattern RUNS = Pattern.compile("(?<![A-Za-z0-9_.-])(?:(?:ba|z|da|k|fi|a)?sh|eval|source|exec|coproc|ssh|sudo|su|doas|docker|podman|kubectl)(?![A-Za-z0-9_-])");
    private static final Pattern RUNS_FILE = Pattern.compile("(?<![A-Za-z0-9_.-])(?:python[0-9.]*|node|perl|ruby|php|xargs|parallel|chmod|env|make)(?![A-Za-z0-9_-])|(?:^|[\\n;&|(\\s])\\.(?:/|\\s)|[<>]\\(");
    private static final int DEEPEST = 40, LONGEST_SUM = 2000;

    public static ShellScript read(String script) {
        return read(script, true, false);
    }

    // alone: nothing outside the script takes what it prints and runs it. other: a # the shell may read either way is read the
    // other way.
    public static ShellScript read(String script, boolean alone, boolean other) {
        if (script.indexOf('#') < 0 && !script.contains("<<") && !script.contains("$(") && script.indexOf('`') < 0) return new ShellScript(script, List.of(), List.of(), List.of(), false);
        Reader r = new Reader(script, other);
        while (r.i < script.length()) r.commands(false);
        String line = r.out.toString();
        ShellScript all = new ShellScript(line, List.copyOf(r.live), List.of(), List.of(), r.unsure);
        List<String> texts = new ArrayList<>();
        Around around = new Around(all, alone);
        for (Text t : r.texts) if (!t.sure() || !data(around, t.of(), t.text())) texts.add(t.text());
        List<Typed> typed = r.texts.stream().filter(t -> t.sure() && t.exact() && t.of().quoted() && !t.of().tabs())
                .map(t -> new Typed(t.of().command(), t.of().sign(), t.of().after(), t.text())).toList();
        return new ShellScript(line, all.live, List.copyOf(texts), typed, r.unsure);
    }

    /** A shell, or a program that starts one, stands in the line. */
    public boolean runsText() {
        return RUNS.matcher(line).find();
    }

    /** No command of the line runs a text it is given or prints one to a program that does. */
    public boolean harmless() {
        return harmless(this, 0);
    }

    private static boolean harmless(ShellScript script, int depth) {
        if (depth > 5 || script.line.contains(">(") || OWN_CAT.matcher(script.line).find()) return false;
        Set<String> own = new HashSet<>();
        Matcher m = FUNCTION.matcher(script.line);
        while (m.find()) own.add(m.group(1));
        for (List<String> words : ShellWords.commands(script.line)) {
            List<String> command = command(words);
            if (!command.isEmpty() && !own.contains(command.get(0)) && !harmless(command)) return false;
        }
        for (String sub : script.live) if (!harmless(read(sub), depth + 1)) return false;
        return true;
    }

    private static List<String> command(List<String> words) {
        int k = 0;
        while (k < words.size() && (BEFORE_COMMAND.contains(words.get(k)) || words.get(k).equals("function"))) k += words.get(k).equals("function") ? 2 : 1;
        return words.subList(Math.min(k, words.size()), words.size());
    }

    private static boolean harmless(List<String> command) {
        return HARMLESS.contains(command.get(0)) || reader(command) || command.stream().allMatch(w -> VALUE.matcher(w).matches());
    }

    private static boolean reader(List<String> command) {
        String name = command.get(0), next = command.size() > 1 ? command.get(1) : "";
        if (name.equals("git")) return GIT.contains(next) && command.stream().noneMatch(w -> w.matches("--(exec|receive-pack).*"));
        if (name.equals("docker") || name.equals("podman")) return next.equals("build"); // a Dockerfile runs in its image
        return name.equals("gh") ? GH.contains(next) : READERS.contains(name);
    }

    // What the whole script says about each of its texts, looked for once
    private static final class Around {
        private final ShellScript script;
        private final boolean alone, ownCat;
        private Boolean prints, harmless;

        Around(ShellScript script, boolean alone) {
            this.script = script;
            this.alone = alone;
            this.ownCat = OWN_CAT.matcher(script.line).find();
        }

        // what a command prints goes to nobody who runs it: no shell, no function, no pipe to another program
        boolean prints() {
            if (prints == null) prints = alone && !script.runsText() && !RUNS_FILE.matcher(script.line).find() && !FUNCTION.matcher(script.line).find() && pipesRead(script.line);
            return prints;
        }

        boolean harmless() {
            if (harmless == null) harmless = alone && script.harmless();
            return harmless;
        }
    }

    // Whether the text is only a file's, a message's or a search's: the shell never runs it, so its words are no commands.
    private static boolean data(Around around, Heredoc h, String text) {
        String line = around.script.line;
        int end = end(line, h.after());
        List<List<String>> one = ShellWords.commands(line.substring(h.command(), h.sign()) + " " + line.substring(h.after(), end), true);
        if (one.size() != 1) return false;
        List<String> command = command(one.get(0));
        boolean piped = line.startsWith("|", end) && !line.startsWith("||", end);
        if (command.isEmpty() || around.ownCat) return false;
        if (!piped && toFile(command)) return true;
        if (SQL.contains(command.get(0))) return around.prints() && !SQL_RUNS.matcher(text).find();
        return reader(command) ? around.prints() || around.harmless() : TAKES.contains(command.get(0)) && around.harmless();
    }

    // cat > FILE, tee FILE > /dev/null: then no pipe, group or $(...) around the command receives the text. The file's name is still
    // checked as the target of the write, like any other.
    private static boolean toFile(List<String> command) {
        if (!command.get(0).equals("cat") && !command.get(0).equals("tee")) return false;
        int files = 0;
        for (int k = 1; k < command.size(); k++) {
            String w = command.get(k);
            if (w.matches("1?>>?")) {
                String to = k + 1 < command.size() ? command.get(++k) : "";
                if (to.isEmpty() || to.startsWith("/dev/") && !to.equals("/dev/null") || to.contains("$(") || to.contains("`")) return false;
                files++;
            } else if (w.matches("2>>?")) k++;
            else if (!w.equals("-") && command.get(0).equals("cat")) return false;
        }
        return files == 1;
    }

    // Each command behind a | only reads
    private static boolean pipesRead(String line) {
        List<String> between = new ArrayList<>();
        List<List<String>> commands = ShellWords.commands(line, false, false, between);
        for (int n = 1; n < commands.size(); n++) {
            if (between.get(n).matches("(?s).*(?<!\\|)\\|&?\\s*\\(*") && !reader(commands.get(n))) return false;
        }
        return true;
    }

    // Where the command that goes on here ends
    private static int end(String line, int from) {
        char quote = 0;
        for (int i = from; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && quote != '\'') i++;
            else if (quote != 0) quote = c == quote ? 0 : quote;
            else if (c == '\'' || c == '"') quote = c;
            else if (";|()\n".indexOf(c) >= 0 || c == '&' && line.charAt(i - 1) != '>' && !line.startsWith(">", i + 1)) return i;
        }
        return line.length();
    }

    // <<WORD: the end word, whether a quote keeps the text from being expanded, whether tabs before a line go (<<-), and where
    // in the output its command starts, the sign stands and the word ends
    private record Heredoc(String word, boolean quoted, boolean tabs, int command, int sign, int after) {}

    // sure: the text is the only one of its line and ends where it seems to. exact: its end word is a plain word and alone on its line, to the letter
    private record Text(Heredoc of, String text, boolean sure, boolean exact) {}

    // What a ( opens: a subshell; the values of an array or a <(...), whose ) ends no word; a part of a pattern, where # is a sign
    private enum Group { SHELL, LIST, PATTERN }

    private static final class Reader {
        private final String s;
        private final boolean other;
        private boolean unsure;
        private final StringBuilder out = new StringBuilder();
        private final List<String> live = new ArrayList<>();
        private final List<Text> texts = new ArrayList<>();
        private int i, depth;

        Reader(String s, boolean other) {
            this.s = s;
            this.other = other;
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
            int command = out.length();
            Deque<Group> groups = new ArrayDeque<>();
            boolean word = false, test = false; // a # inside a word is no comment; [[ ... ]]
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
                    boolean pattern = groups.contains(Group.PATTERN), open = pattern || i > 0 && "()<>|".indexOf(s.charAt(i - 1)) >= 0;
                    unsure |= open;
                    if ((pattern || test && open) != (open && other)) {
                        copy(1);
                        word = true;
                        continue;
                    }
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
                } else if (c == ')' && inside && groups.isEmpty()) {
                    return;
                } else {
                    if (c == '(') groups.push(group(command, word, test));
                    if (!word && at("[[") && starts(command)) test = true;
                    if (!word && at("]]")) test = false;
                    copy(1);
                    word = " \t\n;&|()<>".indexOf(c) < 0; // a carriage return is a letter to the shell, so a # behind it opens no comment
                    word |= c == ')' && !groups.isEmpty() && groups.pop() != Group.SHELL;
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

        // Only words like if and then stand before this place in its command
        private boolean starts(int command) {
            return List.of(out.substring(command).strip().split("\\s+")).stream().allMatch(w -> w.isEmpty() || BEFORE_COMMAND.contains(w));
        }

        private Group group(int command, boolean word, boolean test) {
            char before = i > 0 ? s.charAt(i - 1) : '\n';
            if (before == '<' || before == '>' || before == '=' && word) return Group.LIST;
            return word || test || !starts(command) ? Group.PATTERN : Group.SHELL;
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
            } else if (at("$$")) { // the shell's number: the second $ opens nothing
                copy(2);
            } else if (at("$'")) {
                int end = i + 2;
                while (end < s.length() && s.charAt(end) != '\'') end += s.charAt(end) == '\\' ? 2 : 1;
                copy(end + 1 - i);
            } else {
                expansion(false);
            }
        }

        private void expansion(boolean inQuotes) {
            if (at("$$")) {
                copy(2);
            } else if (at("${")) {
                copy(2);
                while (i < s.length() && s.charAt(i) != '}') {
                    char c = s.charAt(i);
                    if (c == '\\') copy(2);
                    else if (c == '"' || c == '`' || c == '$' || c == '\'' && !inQuotes) quoted(c);
                    else copy(1);
                }
                copy(1);
            } else if (at("$[") && s.indexOf(']', i) > 0) { // $[1<<2], the old $((1<<2))
                while (i < s.length() && s.charAt(i) != ']') {
                    if (s.charAt(i) == '`' || s.charAt(i) == '$' && !at("$[")) quoted(s.charAt(i));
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
                } else if (at("$'") || at("$\"")) { // <<$'EOF' ends at EOF
                    copy(1);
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
                Reader r = new Reader(text, other);
                while (r.i < text.length()) r.inQuotes((char) 0);
                live.addAll(r.live);
                unsure |= r.unsure;
            }
            // a line like "  EOF" ends no text in bash, but whoever wrote it may have meant so: what follows is read
            boolean sure = end >= 0 && text.lines().noneMatch(l -> l.strip().equals(h.word()));
            texts.add(new Text(h, text, only && sure, h.word().matches("[A-Za-z_][A-Za-z0-9_]*") && (after == s.length() || s.charAt(after) == '\n')));
        }
    }
}
