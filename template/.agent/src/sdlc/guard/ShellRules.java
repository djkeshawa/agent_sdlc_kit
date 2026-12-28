package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import sdlc.core.Markers;
import sdlc.util.Fs;
import sdlc.util.ShellScript;
import sdlc.util.ShellWords;

public final class ShellRules {
    static final Set<String> COPIERS = Set.of("cp", "copy", "copy-item", "cpi", "xcopy", "robocopy");
    static final Pattern BUILD_OUTPUT = Pattern.compile("^(.*/)?(target|build|out|dist|coverage|node_modules|\\.next|test-results|playwright-report)(/.*)?$");
    static final Pattern ASSIGNMENT = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)=(.*)$", Pattern.DOTALL);

    private static final Set<String> WRAPPERS = Set.of("env", "command", "exec", "time", "nohup", "nice", "builtin", "xargs",
            "timeout", "stdbuf", "unbuffer", "faketty", "setsid", "ionice", "chrt", "taskset", "strace", "ltrace");
    // timeout <duration>, taskset <mask>, chrt <priority>: one word of their own stands before the command
    private static final Set<String> WITH_A_VALUE = Set.of("timeout", "taskset", "chrt");
    private static final Pattern KIT_WORD = Pattern.compile("(?i)((^|.*/)(sdlc\\.java|\\.agent/bin/sdlc|\\.agent/bin/sdlc\\.cmd)|sdlc\\.main|sdlc(\\.exe|\\.bat|\\.cmd)?)$");
    private static final Set<String> NETWORK = Set.of("curl", "wget", "invoke-webrequest", "iwr", "invoke-restmethod", "irm", "nc", "ncat", "netcat", "scp", "sftp", "ftp", "ssh", "rsync", "telnet");
    private static final Set<String> SYSTEM = Set.of("sudo", "su", "doas", "runas", "shutdown", "reboot", "mkfs", "dd", "format", "diskpart", "chown", "setx", "reg");
    private static final Set<String> INFRASTRUCTURE = Set.of("docker", "podman", "kubectl", "helm", "terraform");
    private static final Pattern SECRET_VAR = Pattern.compile("\\$(\\{)?(env:)?[A-Za-z0-9_]*(TOKEN|SECRET|PASSWORD|PASSWD|PASSPHRASE|API_KEY|APIKEY|CREDENTIAL)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PIPE_TO_SHELL = Pattern.compile("(?i)\\b(curl|wget|iwr|irm|invoke-webrequest|invoke-restmethod)\\b[^;&]*\\|\\s*(sudo\\s+)?(bash|sh|zsh|dash|ksh|python3?|node|perl|ruby|pwsh|powershell|iex|invoke-expression)\\b");
    private static final Pattern VAR_REF = Pattern.compile("\\$\\{?([A-Za-z_][A-Za-z0-9_]*)\\}?");
    private static final Pattern EXIT_CODES = Pattern.compile("\\$\\{PIPESTATUS\\[[0-9@*]\\]\\}");
    private static final Set<String> SAFE_ENV = Set.of("HOME", "PWD", "USER", "TMPDIR", "TMP", "TEMP", "USERPROFILE");
    private static final Set<String> DECLARERS = Set.of("export", "declare", "local", "readonly", "typeset");
    private static final Set<String> PREDICTABLE = Set.of("date", "pwd", "whoami", "hostname", "uname", "nproc", "id", "mktemp", "basename", "dirname",
            "which", "lsof", "pgrep", "pidof", "wc", "expr", "seq", "true");
    private static final Set<String> PREDICTABLE_GIT = Set.of("rev-parse", "merge-base", "describe", "symbolic-ref", "branch", "rev-list", "diff", "ls-files");

    private final Guard g;
    private final EnvRules env;
    private final CdRules cd;
    private final BuildRules build;
    private final RunRules run;
    private final CodeFiles code;
    private final ReadRules read;
    private final FeedRules feed;
    private WriteRules write;
    private boolean onlyReadsFollow;
    private int depth;
    private boolean scriptShell;
    private boolean alone = true; // nothing around the line that is read runs what it prints
    private boolean runs, text; // a shell stands around it; it is the text of a heredoc that no shell reads
    private Map<List<String>, Decision> seen;
    private static final int MAX_NESTING = 12;
    // Shell words that stand before a command and run it (do rm ..., then sudo ..., { curl ...): the command after them is
    // checked like any other.
    static final Set<String> KEYWORDS = Set.of("do", "then", "else", "elif", "if", "while", "until", "{", "!", "coproc");
    // A loop value the guard reads exactly as the shell does: plain text, so no glob, no quote, no blank and no expansion.
    // a glob is read as its pattern: for f in docs/*.md; do sed -i ... "$f" is judged like sed -i ... docs/*.md
    private static final Pattern LOOP_VALUE = Pattern.compile("[A-Za-z0-9_./@%+,:=*?-]+");
    private static final int MOST_VALUES = 16, MOST_PASSES = 64;
    // Programs that can give a variable another value in ways the guard does not read: with one of them on the line, a loop is
    // not followed.
    private static final Set<String> SETS_NAMES = Set.of("let", "eval", "source", "declare", "typeset", "local");
    // ${name%x}, ${name/x/y}, ${name:-x}, ${!name}: the shell changes the value before it uses it
    private static final Pattern CHANGED_VALUE = Pattern.compile("\\$\\{(?:!|([A-Za-z_][A-Za-z0-9_]*)[^A-Za-z0-9_}])");
    // What the assignments of the line that is being read give, for the commands in its $(...): they run in the same shell.
    private Map<String, String> lineVars = Map.of();
    private Map<String, String> outer = Map.of();

    private record Loop(int at, String name, List<String> values) {}
    // NAME=$(command)END as the line has it: the name, the words of the first command inside, and the value as the guard reads it
    private record Output(String name, List<String> first, String value) {}
    private static final Pattern OUTPUT_START = Pattern.compile("(?<![A-Za-z0-9_$])([A-Za-z_][A-Za-z0-9_]*)=(\"?)[A-Za-z0-9_./@%+,:~-]*\\$\\(");
    private List<Output> lineOutputs = List.of();

    // The words cut NAME=$(mktemp -d)/../.. at its brackets, and what stands behind the ) becomes a command of its own. So the
    // value is read from the line: one command inside is kept in words, anything else is output the guard does not know ($(...)),
    // and the text behind the ) belongs to the value.
    private static List<Output> outputs(String line) {
        List<Output> out = new ArrayList<>();
        Matcher m = OUTPUT_START.matcher(line);
        while (m.find()) {
            int open = m.end() - 1, close = ShellWords.closing(line, open);
            if (close < 0) continue;
            int end = close + 1;
            while (end < line.length() && " \t\r\n;|&()<>".indexOf(line.charAt(end)) < 0) end++;
            String tail = line.substring(close + 1, end);
            if (!m.group(2).isEmpty() && tail.endsWith("\"")) tail = tail.substring(0, tail.length() - 1); // out="/tmp/$(date +%s).log"
            String text = line.substring(open + 1, close);
            List<List<String>> inner = ShellWords.commands(text, false, true);
            boolean plain = tail.matches("[A-Za-z0-9_./@%+,:=~-]*");
            // $(mktemp -d 2>/dev/null || mktemp -d -t x): one way to a new temp folder or the other
            boolean either = inner.size() > 1 && inner.stream().allMatch(c -> !c.isEmpty() && c.get(0).equals("mktemp")) && text.matches("[^|&;\\n]*(\\|\\|[^|&;\\n]*)+");
            String value = (inner.size() == 1 || either ? "$(" + String.join(" ", inner.get(0)) + ")" : "$(...)") + (plain ? tail : "");
            out.add(new Output(m.group(1), inner.isEmpty() ? List.of() : inner.get(0), plain ? value : "$(...)"));
        }
        return out;
    }
    private static final Pattern SETS_VALUE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*\\+?=.*", Pattern.DOTALL);
    // files=(a b), failed+=("$t"): one word (ShellWords). It opens no file and runs nothing.
    private static final Pattern ARRAY_WORD = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*\\+?=\\(.*\\)$", Pattern.DOTALL);
    private static final Pattern COUNTER = Pattern.compile("[0-9]*");
    private static final Pattern PLAIN_ARRAY = Pattern.compile("\\(([A-Za-z0-9_./@%+,:=*? -]*)\\)");
    private static final Pattern ARRAY_REF = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\[([@*]|[0-9]{1,3})\\]\\}");
    private static final Pattern ARRAY_MORE = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)\\+=\\(([A-Za-z0-9_./@%+,:=*? -]*)\\)$");
    private static final Pattern SPAN = Pattern.compile("[$\uE000]\\([^()`]*\\)");
    private static final Pattern BASENAME_CALL = Pattern.compile("\\$\\(basename ([A-Za-z0-9_./@%+,:=*?~-]+)(?: ([A-Za-z0-9_.@%+,:=~-]+))?\\)");
    private static final char VALUE_DOLLAR = '\uE000'; // a $ that came in with a variable's value: no variable of the word itself
    private static final String TOO_MANY = "";
    private static final String ALL = "[@]"; // vars holds every value of a plain array under NAME[@], with one blank between them

    ShellRules(Guard g) {
        this.g = g;
        this.env = new EnvRules(g);
        this.cd = new CdRules(g);
        this.build = new BuildRules(g);
        this.run = new RunRules(g, this, build);
        this.code = new CodeFiles(g, this, run);
        this.write = new WriteRules(g, Set.of());
        this.read = new ReadRules(g);
        this.feed = new FeedRules(g, this);
    }

    // The line goes to a POSIX shell as one script (Claude Code's Bash tool: bash -c). A terminal that takes the line as typed
    // (PowerShell, cmd, fish) would run the lines of a heredoc one by one, so there every line stays a command.
    public Decision check(String line, boolean posixScript) {
        boolean before = scriptShell;
        scriptShell = posixScript;
        depth++;
        try {
            if (depth == 1) g.scratch.line = line;
            if (depth > MAX_NESTING) return Decision.deny("the command nests commands more than " + MAX_NESTING + " levels deep ($(...), sh -c, eval); the guard cannot check that. Write it in plain steps.");
            Decision d = line(line);
            return d.denied() || line.indexOf('\0') < 0 ? d : FileRules.NUL;
        } finally {
            scriptShell = before;
            if (--depth == 0) g.folders.forgetLine();
        }
    }

    public Decision check(String line) {
        return check(line, scriptShell);
    }

    // The variables by which the kit's tool knows that a coding agent runs it (AgentRun). Read in the words of each command, as
    // the shell runs them, so that the names written in a commit message or a search (grep "unset CLAUDECODE") are only text:
    // a builtin that removes, unexports or sets one (unset, export -n, declare +x, NAME= before a command, fish set -e), env
    // with -u NAME or NAME=, and PowerShell's Env: drive are refused; a builtin given a name only known at run time (unset $v),
    // and a command started without any variables (env -i, env -S, exec -c, systemd-run) ask.
    private static final Pattern MARKER = Pattern.compile(String.join("|", sdlc.core.AgentRun.MARKERS), Pattern.CASE_INSENSITIVE); // cmd and PowerShell: set claudecode=
    private static final Set<String> VAR_BUILTINS = Set.of("unset", "export", "declare", "typeset", "local", "readonly", "set", "setenv", "unsetenv");
    private static final Set<String> PS_ITEMS = Set.of("remove-item", "ri", "rm", "del", "erase", "rd", "rmdir", "clear-item", "cli", "set-item", "si", "rename-item",
            "rni", "ren", "move-item", "mi", "mv", "new-item", "ni", "copy-item", "cpi", "cp", "copy");
    // programs that start a command with fresh variables (setpriv --reset-env, bwrap --clearenv, a service manager, another
    // user's login), and the wrappers in front of which they still run
    private static final Set<String> CLEAN_START = Set.of("systemd-run", "setpriv", "runuser", "pkexec", "bwrap", "envdir", "s6-envdir", "chpst", "machinectl",
            "flatpak-spawn", "start-stop-daemon", "daemonize", "launchctl");
    private static final Pattern PS_DRIVE = Pattern.compile("(?i)^(\\$)?env:[\\\\/]?(" + MARKER.pattern() + ")(\\+?=.*)?$");
    private static final Pattern PS_SET = Pattern.compile("(?i)SetEnvironmentVariable\\s*\\(\\s*['\"](" + MARKER.pattern() + ")['\"]");

    private static Decision markerChanges(List<List<String>> commands) {
        Decision result = Decision.allow();
        for (List<String> marked : commands) {
            List<String> w = marked.stream().map(x -> x.replace(String.valueOf(ShellWords.INPUT_FILE), "").replace(ShellWords.LITERAL_DOLLAR, '$')).toList();
            int start = 0;
            while (start < w.size() && (KEYWORDS.contains(w.get(start)) || w.get(start).equals("builtin") || w.get(start).equals("command"))) start++;
            for (int i = start; i < w.size(); i++) { // the assignments before the program: CLAUDECODE= java ...
                Matcher m = ASSIGNMENT.matcher(w.get(i).replaceFirst("^([A-Za-z_][A-Za-z0-9_]*)\\+=", "$1="));
                if (!m.matches()) {
                    start = i;
                    break;
                }
                if (isMarker(m.group(1))) return markerDeny(m.group(1));
                start = i + 1;
            }
            if (start >= w.size()) continue;
            String program = baseName(w.get(start)).toLowerCase(Locale.ROOT);
            if (VAR_BUILTINS.contains(program)) {
                for (String word : w.subList(start + 1, w.size())) {
                    String name = word.split("=", 2)[0];
                    if (isMarker(name)) return markerDeny(name);
                    if (!program.equals("set") && !word.contains("=") && !word.startsWith("-") && !word.startsWith("+") && unknownName(word)) {
                        result = result.strictest(Decision.ask("`" + program + " " + brief(word) + "` acts on a variable whose name the guard cannot see; it could take away a variable by which the kit's tool knows that a coding agent runs it. Write the names out."));
                    }
                }
            }
            if (program.equals("exec") && w.size() > start + 1 && w.get(start + 1).matches("-[a-zA-Z]*c[a-zA-Z]*")) result = result.strictest(noVariables("exec -c"));
            for (int i = start; i < w.size(); i++) {
                String word = w.get(i), base = baseName(word).toLowerCase(Locale.ROOT);
                if (CLEAN_START.contains(base) && (i == start || WRAPPERS.contains(program) || program.equals("sudo") || program.equals("doas"))) result = result.strictest(noVariables(base));
                if (base.equals("env") && (i == start || !w.get(i - 1).startsWith("-"))) {
                    Decision d = env(w.subList(i + 1, w.size()));
                    if (d.denied()) return d;
                    result = result.strictest(d);
                }
                Matcher ps = PS_DRIVE.matcher(word);
                if (ps.matches()) {
                    boolean assigned = ps.group(1) != null && i == start && (ps.group(3) != null || i + 1 < w.size() && w.get(i + 1).matches("\\+?=.*"));
                    if (assigned || ps.group(1) == null && PS_ITEMS.contains(program)) return markerDeny(ps.group(2));
                }
            }
        }
        return result;
    }

    // env's options and assignments, up to the program it runs
    private static Decision env(List<String> args) {
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("--")) continue;
            Matcher m = ASSIGNMENT.matcher(a);
            if (m.matches()) {
                if (isMarker(m.group(1))) return markerDeny(m.group(1));
                continue;
            }
            if (!a.startsWith("-")) return Decision.allow();
            if (a.equals("-") || a.equals("--ignore-environment") || a.matches("-[a-zA-Z0-9]*i[a-zA-Z0-9]*")) return noVariables("env -i");
            if (a.equals("-S") || a.startsWith("--split-string") || a.matches("-[a-zA-Z0-9]*S.*")) { // env -S'-u CLAUDECODE sdlc setup': the text is more words of env
                String text = a.equals("-S") || a.equals("--split-string") ? i + 1 < args.size() ? args.get(++i) : "" : a.startsWith("--") ? a.substring(a.indexOf('=') + 1) : a.substring(a.indexOf('S') + 1);
                List<List<String>> split = ShellWords.commands(text);
                List<String> more = new ArrayList<>(split.isEmpty() ? List.of() : split.get(0));
                more.addAll(args.subList(i + 1, args.size()));
                return env(more);
            }
            String unset = a.startsWith("--unset=") ? a.substring(8) : a.matches("-[a-zA-Z0-9]*u.+") ? a.substring(a.indexOf('u') + 1) : null;
            if (unset == null && (a.equals("--unset") || a.matches("-[a-zA-Z0-9]*u"))) unset = i + 1 < args.size() ? args.get(++i) : "";
            if (unset != null) {
                if (isMarker(unset)) return markerDeny(unset);
                if (unknownName(unset)) return Decision.ask("`env -u " + brief(unset) + "` takes away a variable whose name the guard cannot see; it could be one by which the kit's tool knows that a coding agent runs it. Write the name out.");
            }
            if (a.equals("-C") || a.equals("--chdir") || a.equals("-a") || a.equals("--argv0")) i++;
        }
        return Decision.allow();
    }

    private static boolean isMarker(String name) {
        return MARKER.matcher(name).matches();
    }

    private static boolean unknownName(String word) {
        return word.indexOf('$') >= 0 || word.indexOf('`') >= 0 || word.matches(".*[*?\\[].*");
    }

    private static Decision markerDeny(String name) {
        return Decision.deny("the line takes away or changes `" + name + "`, by which the kit's tool knows that a coding agent runs it. Leave it as it is.");
    }

    private static Decision noVariables(String how) {
        return Decision.ask("`" + how + "` starts a command without the variables of this terminal, so the kit's tool cannot see that a coding agent runs it. Approve only if you know what runs.");
    }

    private Decision line(String line) {
        boolean aloneBefore = alone, runsBefore = runs, textBefore = text;
        try {
            ShellScript script = ShellScript.read(line, alone, false);
            Decision d = line(line, script);
            if (d.denied() || !script.unsure()) return d;
            text = textBefore;
            return d.strictest(line(line, ShellScript.read(line, aloneBefore, true)));
        } finally {
            alone = aloneBefore;
            runs = runsBefore;
        }
    }

    private Decision line(String line, ShellScript script) {
        boolean onlyText = text;
        text = false;
        if (line.contains("<<")) alone = alone && script.harmless();
        else alone = false;
        runs = runs || script.runsText();
        if (line.toUpperCase(Locale.ROOT).contains(Markers.APPROVAL_WORD)) return Decision.deny("approvals are posted by a human in Jira, never by an agent.");
        Matcher setVariable = PS_SET.matcher(line);
        if (setVariable.find()) return markerDeny(setVariable.group(1));
        if (SECRET_VAR.matcher(line).find()) return Decision.deny("the command reads a secret from an environment variable.");
        if (PIPE_TO_SHELL.matcher(line).find()) return Decision.deny("downloaded code is piped straight into an interpreter; it cannot be checked.");
        // the text of a heredoc and a comment are no words of the line (only where a POSIX shell reads the whole line)
        String typed = scriptShell ? script.line() : line, run = glued(typed);
        List<String> between = new ArrayList<>();
        List<List<String>> commands = ShellWords.commands(run, false, true, between);
        Decision markers = markerChanges(commands);
        if (markers.denied()) return markers;
        lineOutputs = outputs(run);
        Decision result = commands(commands, between).strictest(markers);
        if (result.denied()) return result;
        // a quote in a comment or in a heredoc's text hides the lines after it from the words above: a terminal may still be a POSIX shell
        if (!scriptShell && java.io.File.separatorChar == '/' && !script.line().equals(line)) {
            String plain = glued(script.line());
            List<String> signs = new ArrayList<>();
            List<List<String>> uncovered = ShellWords.commands(plain, false, true, signs);
            lineOutputs = outputs(plain);
            Decision d = commands(uncovered, signs);
            if (d.denied()) return d;
            result = result.strictest(d);
            lineOutputs = outputs(run);
        }
        if (run.indexOf('\\') >= 0) { // sh/bash read local.e\nv as local.env; cmd and PowerShell keep the backslash: check both
            List<String> signs = new ArrayList<>();
            List<List<String>> posix = ShellWords.commands(run, true, true, signs);
            if (!posix.equals(commands)) {
                Decision d = commands(posix, signs);
                if (d.denied()) return d;
                result = result.strictest(d);
            }
        }
        Map<String, String> mine = lineVars, before = outer;
        Set<String> inner = new java.util.LinkedHashSet<>(ShellWords.substitutions(typed));
        if (scriptShell) {
            inner.addAll(script.live());
            inner.addAll(script.texts()); // bash <<EOF: the text may be commands
        }
        if (scriptShell && !g.cfg.workflow() && !runs) inner.removeIf(x -> !script.live().contains(x) && !script.texts().contains(x) && onlyWritten(x, commands));
        for (String nested : inner) {
            Decision d;
            outer = mine;
            text = !runs && scriptShell && script.texts().contains(nested);
            try {
                d = check(nested);
            } finally {
                outer = before;
                text = false;
            }
            if (d.denied()) return d;
            result = result.strictest(d);
        }
        if (onlyText) return result;
        for (String sub : scriptShell ? script.live() : ShellWords.liveSubstitutions(line)) {
            if (!predictable(scriptShell ? ShellScript.read(sub).line() : sub)) {
                result = result.strictest(Decision.ask("the output of `" + brief(sub) + "` becomes part of the command, and the guard cannot see it. "
                        + "Approve only if it cannot name a credential or guardrail file."));
            }
        }
        return result;
    }

    // sed 's/`src/files`/x/', git commit -m 'Add `docs`': between single quotes the shell runs no `...`. Without the workflow one plain word there is
    // no command where every command of the line only searches, prints or keeps text. Anything longer, and any other program, is read as before.
    private static final Pattern PLAIN_WORD = Pattern.compile("[A-Za-z0-9_./\\\\-]+");
    private static final Set<String> KEEPS_TEXT = Set.of("sed", "grep", "egrep", "fgrep", "rg", "echo", "printf"), GIT_KEEPS = Set.of("commit", "log"), GH_KEEPS = Set.of("pr", "issue"),
            ONLY_READS = Set.of("cd", "ls", "cat", "head", "tail", "wc", "sort", "uniq", "cut", "tr", "diff", "mkdir", "true");

    private static boolean onlyWritten(String text, List<List<String>> commands) {
        if (!PLAIN_WORD.matcher(text).matches()) return false;
        boolean held = false;
        for (List<String> c : commands) {
            String name = c.get(0), next = c.size() > 1 ? c.get(1) : "";
            boolean holds = c.stream().anyMatch(w -> w.contains("`" + text + "`"));
            boolean keeps = KEEPS_TEXT.contains(name) && !next.startsWith("-v") || name.equals("git") && GIT_KEEPS.contains(next) || name.equals("gh") && GH_KEEPS.contains(next);
            boolean known = ONLY_READS.contains(name) || name.equals("git") || name.equals("npm") && next.equals("test") || name.equals("java") && next.equals(".agent/Sdlc.java");
            if (!keeps && (holds || !known)) return false;
            held |= holds;
        }
        return held;
    }

    private static final Pattern FIND_BEFORE = Pattern.compile("\\bfind[ \\t]+$");

    // echo y > $(pwd)/AGENTS.md: the words cut a $(...) out of the word it stands in, and the rest of the word becomes a command
    // of its own. Such a $(...) is read as it is between double quotes, where the word stays whole: "$(pwd)"/AGENTS.md. A
    // $(...) that stands alone, and one that gives a name its value (X=$(mktemp -d)/..), are read as before.
    static String glued(String line) {
        StringBuilder out = new StringBuilder(line.length() + 8);
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && quote != '\'' && i + 1 < line.length()) {
                out.append(c).append(line.charAt(++i));
                continue;
            }
            if (quote != 0) {
                if (c == quote) quote = 0;
                out.append(c);
                continue;
            }
            if (c == '\'' || c == '"') quote = c;
            int close = c == '$' && i + 1 < line.length() && line.charAt(i + 1) == '(' && !line.startsWith("$((", i) ? ShellWords.closing(line, i + 1) : -1;
            if (close < 0) {
                out.append(c);
                continue;
            }
            int start = i;
            while (start > 0 && " \t\r\n;&|()<>".indexOf(line.charAt(start - 1)) < 0) start--;
            String before = line.substring(start, i);
            boolean after = close + 1 < line.length() && " \t\r\n;&|()<>".indexOf(line.charAt(close + 1)) < 0;
            // find $(pwd) -delete: the folder to search stays in its command
            if ((before.isEmpty() && !after && !(line.startsWith("$(pwd)", i) && FIND_BEFORE.matcher(out).find())) || before.matches("[A-Za-z_][A-Za-z0-9_]*\\+?=.*")) {
                out.append(c);
                continue;
            }
            out.append('"').append(line, i, close + 1).append('"');
            i = close;
        }
        return out.toString();
    }

    // The words come with the $ of single quotes marked (ShellWords.LITERAL_DOLLAR) and the file of an input redirect marked
    // (ShellWords.INPUT_FILE). Every rule reads them as typed; only the question "does a variable build this path" leaves the
    // marked $ out, and only the question "which word does a copy write" uses the second mark.
    private Decision commands(List<List<String>> marked, List<String> between) {
        String inputMark = String.valueOf(ShellWords.INPUT_FILE);
        List<List<String>> kept = marked.stream().map(c -> c.stream().map(w -> w.replace(inputMark, "")).toList()).toList();
        List<List<String>> commands = kept.stream().map(c -> c.stream().map(w -> w.replace(ShellWords.LITERAL_DOLLAR, '$')).toList()).toList();
        Map<String, List<String>> several = new java.util.LinkedHashMap<>();
        Map<String, String> vars = assignments(commands, kept, lineOutputs, outer, several, folders(commands, between));
        boolean tooMany = several.remove(TOO_MANY) != null;
        // A variable the line gives two values (D=.agent; echo x > $D/sdlc.yml; D=docs), or uses before it sets it, is read with
        // each of them: the line is checked once for each set of values, like a loop, and the strictest answer counts.
        List<Loop> loops = new ArrayList<>();
        long passes = 1;
        for (Map.Entry<String, List<String>> e : several.entrySet()) {
            loops.add(new Loop(-1, e.getKey(), e.getValue()));
            if (passes <= MOST_PASSES) passes *= e.getValue().size();
        }
        Decision result = tooMany ? Decision.ask("the line gives a variable more values than the guard can follow. To go on without a question, write the values out in the commands.") : Decision.allow();
        if (passes > MOST_PASSES) {
            loops.clear();
            passes = 1;
            result = Decision.ask("the line gives its variables more values than the guard can follow. To go on without a question, write the values out in the commands.");
        }
        Map<String, String> once = new HashMap<>(vars); // the names the line gives one value
        once.keySet().removeAll(several.keySet());
        loops.addAll(loops(marked, commands, vars, once, MOST_PASSES / passes));
        int[] value = new int[loops.size()];
        try {
            while (true) { // once for each set of values; with no loop and no variable set twice, once
                Decision d = pass(marked, kept, commands, between, vars, loops, value);
                if (d.denied()) return d;
                result = result.strictest(d);
                int l = 0;
                while (l < value.length && ++value[l] == loops.get(l).values().size()) value[l++] = 0;
                if (l == value.length) return result;
            }
        } finally {
            lineVars = once; // inside $(...) a variable with several values is one the guard does not know
        }
    }

    // $PWD, $(pwd) and `pwd` are the folder the line is in at that command, whatever folder the hook itself runs in
    private static final Pattern HERE = Pattern.compile("\\$PWD(?![A-Za-z0-9_])|\\$\\{PWD\\}|\\$\\(pwd(?: -[LP])?\\)|`pwd(?: -[LP])?`"), PWD = Pattern.compile("\\$PWD(?![A-Za-z0-9_])|\\$\\{PWD\\}");

    static String inFolder(String word, String folder) {
        return word.indexOf('$') < 0 && word.indexOf('`') < 0 ? word : HERE.matcher(word).replaceAll(Matcher.quoteReplacement(folder));
    }

    String here() {
        return g.folders.base().toString().replace('\\', '/');
    }

    // The folder each command of the line runs in
    private List<String> folders(List<List<String>> commands, List<String> between) {
        if (commands.stream().noneMatch(c -> c.stream().anyMatch(w -> w.contains("PWD") || w.contains("pwd")))) return java.util.Collections.nCopies(commands.size(), "");
        List<String> out = new ArrayList<>();
        Path lineStart = g.folders.cd();
        CdRules.Shells shells = new CdRules.Shells(g, false);
        for (int n = 0; n < commands.size(); n++) {
            shells.between(between.get(n), n == 0 ? List.of() : commands.get(n - 1));
            out.add(here());
            cd.follow(commands.get(n), shells, CdRules.piped(between, n));
        }
        g.folders.returnTo(lineStart);
        return out;
    }

    private Decision pass(List<List<String>> marked, List<List<String>> kept, List<List<String>> commands, List<String> between, Map<String, String> vars, List<Loop> loops, int[] value) {
        Decision result = Decision.allow();
        Path lineStart = g.folders.cd();
        // Multi-valued assignments come first (at = -1), then for loops in command order.
        // Their names are disjoint. Only the former are substituted inside command output.
        Map<String, String> known = loops.isEmpty() ? vars : new HashMap<>(vars);
        Map<String, String> set = loops.isEmpty() ? vars : new HashMap<>(vars), loop = new HashMap<>();
        int next = 0;
        CdRules.Shells shells = new CdRules.Shells(g, true);
        LineBranch outer = g.line;
        g.line = new LineBranch(g.root);
        List<String> feeder = List.of();
        boolean defines = IntStream.range(0, commands.size()).anyMatch(i -> commands.get(i).contains("function")
                || commands.get(i).get(commands.get(i).size() - 1).equals("mkdir") && between.get(i + 1).startsWith("("));
        try {
            for (int n = 0; n < commands.size(); n++) {
                String joined = between.get(n).strip();
                if (depth == 1 && !joined.equals("&&")) g.folders.chainEnds();
                shells.between(between.get(n), n == 0 ? List.of() : commands.get(n - 1));
                while (next < loops.size() && loops.get(next).at() < n) {
                    Loop l = loops.get(next);
                    String selected = l.values().get(value[next++]);
                    known.put(l.name(), selected);
                    (l.at() < 0 ? set : loop).put(l.name(), selected);
                }
                String here = Matcher.quoteReplacement(here());
                List<String> words = commands.get(n).stream().map(w -> PWD.matcher(expand(w, set, loop)).replaceAll(here)).toList();
                g.line.next(between.get(n), words);
                WriteRules previous = write;
                write = new WriteRules(g, inputs(marked.get(n), words));
                onlyReadsFollow = CdRules.readsOnly(commands, n);
                Decision d;
                try {
                    d = command(words);
                    // only a mkdir of the line itself, behind no ||, tells something about what runs after it
                    if (depth == 1 && !defines && (joined.isEmpty() || joined.equals(";") || joined.equals("&&"))) write.makesFolders(words);
                    // F="docs/a AGENTS.md"; touch $F writes both: the shell cuts an unquoted value at its blanks. The guard
                    // does not know whether the word stood in quotes, so it reads the command both ways.
                    List<String> cut = cut(commands.get(n), words);
                    if (!d.denied() && !cut.equals(words)) d = d.strictest(command(cut));
                    if (!d.denied() && n > 0 && between.get(n).matches("\\)?\\|&?\\n*")) d = d.strictest(feed.piped(feeder, words));
                    // { echo x; } | and x | cat | pass on what they were given
                    if (!words.equals(List.of("}")) && !words.equals(List.of("cat"))) feeder = words;
                } finally {
                    onlyReadsFollow = false;
                    write = previous;
                }
                if (d.denied()) return d;
                List<String> literal = kept.get(n).equals(commands.get(n)) ? words : kept.get(n).stream().map(w -> PWD.matcher(expand(w, set, loop)).replaceAll(here)).toList();
                result = result.strictest(d).strictest(unresolved(opened(literal)))
                        .strictest(changedValue(opened(kept.get(n)), known)).strictest(program(kept.get(n), known)).strictest(splitting(commands.get(n)))
                        .strictest(openToPerson(literal));
                g.line.ran(words, g.folders.base());
                g.folders.ran();
                cd.follow(words, shells, CdRules.piped(between, n));
            }
        } finally {
            if (depth == 1) g.folders.forgetWrites(); // another reading of the line starts from what is on the disk
            g.line = outer;
            g.folders.returnTo(lineStart);
        }
        return result;
    }

    // A file that a variable makes a program write.
    Decision written(String path) {
        return write.targets(ShellCommand.read(List.of("tee", path), 0, write));
    }

    Decision program(String variable, String value) {
        return code.variable(variable, value);
    }

    Decision classPath(String value) {
        return run.classPath(value);
    }

    Decision javaLoads(List<String> options) {
        return run.javaLoads("java", options);
    }

    // A word that a command's input redirect names (the file after <, the end word of a heredoc, the text after <<<).
    boolean inputFile(String word) {
        return write.inputFiles().contains(word);
    }

    private static List<String> cut(List<String> words, List<String> expanded) {
        if (words.equals(expanded)) return expanded;
        List<String> out = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            String w = words.get(i), value = expanded.get(i);
            // a word that holds a blank itself stood in quotes; an assignment is never cut
            boolean cut = !value.equals(w) && !value.contains("$(") && !ASSIGNMENT.matcher(w).matches() && !ARRAY_WORD.matcher(w).matches() && w.chars().noneMatch(Character::isWhitespace) && value.chars().anyMatch(Character::isWhitespace);
            if (!cut) out.add(value);
            // a part that looks like a redirect is a plain word to the shell: M="a > b"; echo $M writes no file
            else for (String part : value.strip().split("\\s+")) if (!part.isEmpty()) out.add(part.matches("[0-9]?[<>]+[&|]?[0-9-]*|&>>?|[|&;]+") ? "./" + part : part);
        }
        return out;
    }

    // The files a command's input redirects name (cp a b < c: c), read as the rules read every other word.
    private static Set<String> inputs(List<String> marked, List<String> expanded) {
        Set<String> out = new java.util.HashSet<>();
        for (int i = 0; i < marked.size(); i++) if (marked.get(i).indexOf(ShellWords.INPUT_FILE) >= 0) out.add(expanded.get(i));
        return out;
    }

    // for NAME in plain words; do ...: the guard reads the rest of the line once for each value, as the shell runs it. Only
    // where it can be sure of the value: every value is plain text, there are few of them, and nothing else on the line sets
    // the name. Any other loop stays as it was: its variable is one the guard cannot resolve.
    private static List<Loop> loops(List<List<String>> marked, List<List<String>> commands, Map<String, String> vars, Map<String, String> once, long most) {
        List<Loop> loops = new ArrayList<>();
        for (List<String> words : commands) {
            int first = start(words);
            while (first < words.size() && ASSIGNMENT.matcher(words.get(first)).matches()) first++;
            if (first < words.size() && words.get(first).equals(".") || words.stream().anyMatch(w -> SETS_NAMES.contains(w) || w.startsWith("IFS="))) return List.of();
        }
        long passes = 1;
        for (int n = 0; n < commands.size(); n++) {
            List<String> words = marked.get(n);
            int first = start(words);
            if (words.size() < first + 4 || !words.get(first).equals("for") || !words.get(first + 2).equals("in")) continue;
            String name = words.get(first + 1);
            // for f in $FILES, for f in "${files[@]}": a value the line set once, in plain words, is read as those words
            List<String> values = new ArrayList<>();
            for (String v : words.subList(first + 3, words.size())) {
                String value = v.indexOf('$') < 0 ? v : substitute(v, once);
                if (value.equals(v)) values.add(v);
                else for (String part : value.strip().split("\\s+")) if (!part.isEmpty()) values.add(part);
            }
            if (values.isEmpty()) continue;
            if (!name.matches("[A-Za-z_][A-Za-z0-9_]*") || vars.containsKey(name) || SAFE_ENV.contains(name) || values.size() > MOST_VALUES
                    || !values.stream().allMatch(v -> LOOP_VALUE.matcher(v).matches()) || setElsewhere(name, commands, n)) continue;
            loops.add(new Loop(n, name, values));
            passes *= values.size();
            if (passes > most) return List.of();
        }
        return loops;
    }

    private static int start(List<String> words) {
        int i = 0;
        while (i < words.size() && KEYWORDS.contains(words.get(i))) i++;
        return i;
    }

    // The name stands on the line as a word of its own (read f, unset f, a second loop over f), or a word sets or counts it
    // (f=..., f+=..., f[0]=..., f++, --f, also inside a sum: x+f++).
    private static boolean setElsewhere(String name, List<List<String>> commands, int loop) {
        Pattern sets = Pattern.compile("(^|[^A-Za-z0-9_$])" + name + "(=|\\[|\\+\\+|--|[-+*/%&|^]=)|(\\+\\+|--)" + name + "($|[^A-Za-z0-9_])");
        for (int k = 0; k < commands.size(); k++) {
            if (k == loop) continue;
            for (String w : commands.get(k)) if (w.equals(name) || sets.matcher(w).find()) return true;
        }
        return false;
    }

    // ${f%X}, ${f/a/b}, ${f:-x} on a variable the guard knows, and ${!name}: the guard would read the value unchanged, the
    // shell changes it first. So the guard asks (f=guardprobe.envX; cat .agent/${f%X} reads guardprobe.env).
    private static Decision changedValue(List<String> words, Map<String, String> vars) {
        for (String word : words) {
            if (noReference(word)) continue;
            String read = ARRAY_REF.matcher(EXIT_CODES.matcher(word).replaceAll("0")).replaceAll(r -> vars.containsKey(r.group(1) + ALL) ? "0" : Matcher.quoteReplacement(r.group()));
            Matcher m = CHANGED_VALUE.matcher(read);
            while (m.find()) {
                if (m.group(1) != null && !vars.containsKey(m.group(1)) && !SAFE_ENV.contains(m.group(1))) continue;
                return Decision.ask("`" + sdlc.util.SafeOut.oneLine(word.replace(ShellWords.LITERAL_DOLLAR, '$')) + "` reads a variable through ${...} in a form the guard cannot follow (a changed value, an array, a name held in another name). "
                        + "To go on without a question, write the value out in the command.");
            }
        }
        return Decision.allow();
    }

    // IFS=X; f=local.envX; cat $f reads local.env: the shell cuts the value of $f at each X. The guard reads a variable's value
    // as one word, so a line that sets IFS for the commands after it asks. IFS= read -r line and IFS=, read -r a b set it for
    // that one command only, whose words the shell has cut before: they pass.
    // IFS+=:, read IFS, printf -v IFS, for IFS in set it too; IFS=: eval '...' reads the line again with it.
    private static Decision splitting(List<String> words) {
        boolean set = words.stream().anyMatch(w -> w.equals("IFS") || w.startsWith("IFS+="));
        int i = 0;
        while (i < words.size() && (KEYWORDS.contains(words.get(i)) || DECLARERS.contains(words.get(i)))) i++;
        boolean first = false; // IFS=x among the assignments the command starts with
        for (; i < words.size(); i++) {
            Matcher m = ASSIGNMENT.matcher(words.get(i));
            if (!m.matches()) break;
            first |= m.group(1).equals("IFS") && !m.group(2).isEmpty();
        }
        // with no command behind the assignments IFS stays set for the line; eval, source and . read text again with it
        set |= first && (i == words.size() || Set.of("eval", "source", ".").contains(words.get(i)));
        return !set ? Decision.allow() : Decision.ask("the line sets IFS, which changes where the shell cuts a variable's value into words, and the guard cannot follow that. "
                + "To go on without a question, leave IFS as it is, or set it for one command only (IFS=, read -r a b).");
    }

    // The program a command runs has to be readable. A value that is empty runs the next word, and a variable the guard does
    // not know names a program it cannot see.
    private Decision program(List<String> words, Map<String, String> vars) {
        int i = 0;
        while (i < words.size() && (KEYWORDS.contains(words.get(i)) || ASSIGNMENT.matcher(words.get(i)).matches())) i++;
        if (i == words.size()) return Decision.allow();
        String word = words.get(i);
        if (word.indexOf('$') < 0 || word.equals("$") || ARRAY_WORD.matcher(word).matches()) return Decision.allow();
        String value = substitute(word, vars);
        boolean known = value.indexOf('$') < 0;
        // PowerShell starts an assignment and an expression with a variable ($x = 1, $list | ...) and runs no program that way: where
        // the line may be PowerShell (Windows, and the shell is not known) a variable the guard does not know is left alone.
        boolean posix = scriptShell || java.io.File.separatorChar == '/';
        if (known ? !value.isBlank() : !posix) return Decision.allow(); // a value with blanks is read cut into words as well (cut)
        return Decision.ask("`" + sdlc.util.SafeOut.oneLine(word) + "` names the program to run through a variable, and the guard cannot see which program that is. "
                + "To go on without a question, write the program's name out.");
    }

    Decision command(List<String> raw) {
        Decision question = Decision.allow();
        int at = 0;
        while (at < raw.size()) {
            String w = raw.get(at);
            int left = raw.size() - at;
            if (w.equals("coproc") && left > 3 && raw.get(at + 2).equals("{")) at += 2; // coproc NAME { command
            else if ((KEYWORDS.contains(w) || w.isEmpty()) && left > 1) at++; // c=; $c rm -rf / runs rm
            else if (w.equals("function") && left > 2) at += 2; // function NAME { command
            else if (w.indexOf('=') > 0 && SETS_VALUE.matcher(w).matches()) {
                // An array value or appended text can name a credential file, just like an argument.
                Decision secret = ARRAY_WORD.matcher(w).matches() ? secretsAndToolCopy(arrayValues(w)) : null;
                if (secret == null && w.charAt(w.indexOf('=') - 1) == '+') secret = secretsAndToolCopy(List.of(w));
                if (secret != null) return secret;
                question = question.strictest(env.variable(w.replaceFirst("\\+=", "=")));
                if (question.denied()) return question;
                at++;
            } else if (w.equals("command") && left > 1 && (raw.get(at + 1).equals("-v") || raw.get(at + 1).equals("-V"))) {
                return question; // command -v node says where node is; it runs nothing
            } else if (left > 1 && WRAPPERS.contains(baseName(w))) {
                // A wrapper named with a path is a file like any other.
                Decision file = w.contains("/") || w.contains("\\") ? run.scriptFile(w, List.of()) : null;
                Decision own = TRACERS.contains(baseName(w)) ? write.targets(ShellCommand.read(raw, at, write)) : null; // strace -o FILE
                return wrapped(baseName(w), raw.subList(at + 1, raw.size())).strictest(question).strictest(file).strictest(own);
            } else break;
        }
        if (at == raw.size()) return question;
        // declare -A m=([a]=x [b]=.agent/local.env): a credential file among an array's values, also behind declare
        for (String w : raw.subList(at + 1, raw.size())) {
            if (!w.endsWith(")") || !ARRAY_WORD.matcher(w).matches()) continue;
            Decision secret = secretsAndToolCopy(arrayValues(w));
            if (secret != null) return secret;
        }
        ShellCommand command = ShellCommand.read(raw, at, write);
        write.runs(command);
        question = question.strictest(write.unknownTarget(command)).strictest(code.check(command)).strictest(inside(command)).strictest(feed.check(command));
        for (String hidden : HiddenCommands.of(command.name(), command.args())) question = question.strictest(alone(hidden));
        for (String text : HiddenCommands.builds(command, write.inputFiles())) {
            Decision built = alone(text);
            if (sdlc.util.Proc.WINDOWS) built = built.strictest(alone(text, false)); // the line's own shell fills in "$X", and cmd /c runs what comes out
            if (built.kind() == Decision.Kind.ASK && HiddenCommands.holdsMore(text)) built = Decision.ask("The guard cannot see what `" + sdlc.util.SafeOut.oneLine(text)
                    + "` holds, and the kit's `bugs` runs the text after --build as a command. To go on without a question, write the arguments out.");
            question = question.strictest(built);
        }
        question = question.strictest(HiddenCommands.onFiles(command.name(), command.args()));
        Decision first = firstRule(command);
        return first == null ? question : first.strictest(question);
    }

    // A command that a program runs for an option, judged as if typed: a cd in it leaves the line's own folder as it is.
    Decision alone(String text) {
        return alone(text, scriptShell);
    }

    private Decision alone(String text, boolean posixScript) {
        Path before = g.folders.cd();
        try {
            return check(text, posixScript);
        } finally {
            g.folders.returnTo(before);
        }
    }

    private static final Set<String> TRACERS = Set.of("strace", "ltrace", "time");

    private int within; // how many such programs stand around the command

    // uv run CMD, npx CMD, cmake -E chdir DIR CMD: the command inside is judged as it is when it stands alone.
    private Decision inside(ShellCommand c) {
        OutputRules.Inner inner = OutputRules.inner(c.name(), c.args());
        if (inner == null || inner.words().isEmpty()) return null;
        if (within >= MAX_NESTING) return Decision.ask("the command runs commands through other programs more than " + MAX_NESTING + " deep (uv run, npx, cmake -E); the guard cannot check that. Write it in plain steps.");
        Path before = g.folders.cd();
        try {
            if (inner.folder() != null) g.folders.enter(g.folders.resolve(expandHome(inner.folder())).normalize());
        } catch (RuntimeException e) {
            return null; // no name of a folder: the program fails
        }
        try {
            within++;
            return wrapped("", inner.words());
        } finally {
            within--;
            g.folders.returnTo(before);
        }
    }

    // First matching rule wins, including an explicit allow. A question about an unknown write still applies above.
    private Decision firstRule(ShellCommand c) {
        Decision d = env.powershellAssignment(c);
        if (d == null) d = secretsAndToolCopy(c.words());
        if (d == null) d = forAPerson(c);
        if (d == null) d = ownTool(c);
        if (d == null) d = read.wholeFolder(c);
        if (d == null) d = cd.check(c, onlyReadsFollow);
        if (d == null) d = trap(c);
        if (d != null) return d;

        d = run.nested(c);
        if (d != null) return d.strictest(write.targets(c));
        String name = c.name();
        if (SYSTEM.contains(name)) return Decision.deny("`" + name + "` changes the machine, not the project.");
        d = env.dump(c);
        if (d == null) d = write.targets(c);
        if (d != null) return d;

        d = write.patchOrArchive(c);
        if (name.equals("git")) return g.git.check(c.args()).strictest(d);
        if (d != null) return d;
        if (name.equals("gh")) return g.gh.check(c.args());
        d = run.packageRunner(c);
        if (build.isTool(c.cmd())) return build.check(c.args()).strictest(d);
        if (d == null) d = run.inlineCode(c);
        if (d == null) d = run.scriptFile(c.cmd(), c.args());
        if (d != null) return d;

        if (localRequest(c)) return Decision.allow();
        if (NETWORK.contains(name)) return Decision.ask("`" + name + "` talks to the network. Approve only if you know the destination and nothing secret is sent.");
        d = write.remove(c);
        if (d != null) return d;
        if ((name.equals("pip") || name.equals("pip3")) && c.args().contains("install")) return Decision.ask("installs Python packages on this machine.");
        return INFRASTRUCTURE.contains(name) ? Decision.ask("`" + name + "` can change shared infrastructure.") : null;
    }

    // The values of files=(a b) and of m=([k]=a [l]=b), each as a word, the second also without its key.
    private static List<String> arrayValues(String word) {
        List<String> out = new ArrayList<>();
        for (String v : word.substring(word.indexOf('(') + 1, word.length() - 1).replaceAll("[\"']", "").strip().split("\\s+")) {
            out.add(v);
            if (v.startsWith("[") && v.contains("]=")) out.add(v.substring(v.indexOf("]=") + 2));
        }
        return out;
    }

    // A wrapper takes options and values of its own before the command it runs (timeout -s KILL 60 git ...), and the guard does
    // not know each option. So each word the command can start at is checked as its start, and the strictest answer stands.
    Decision wrapped(String wrapper, List<String> rest) {
        boolean outermost = seen == null;
        if (outermost) seen = new HashMap<>();
        try {
            int free = WITH_A_VALUE.contains(wrapper) ? 2 : 1; // words that are no option and follow none: the last of them is the command
            Decision result = Decision.allow();
            String split = wrapper.equals("env") ? envSplit(rest) : null;
            if (split != null) {
                result = check(split);
                if (result.denied()) return result;
            }
            for (int k = 0; k < rest.size() && free > 0; k++) {
                String w = rest.get(k);
                boolean option = w.startsWith("-");
                if (!option && (k == 0 || !rest.get(k - 1).startsWith("-"))) free--;
                if (option) continue;
                List<String> from = List.copyOf(rest.subList(k, rest.size()));
                Decision d = seen.get(from);
                if (d == null) {
                    d = command(from);
                    seen.put(from, d);
                }
                if (d.denied()) return d;
                result = result.strictest(d);
            }
            return result;
        } finally {
            if (outermost) seen = null;
        }
    }

    // env -S TEXT, -STEXT and --split-string=TEXT (or any start of that name) cut TEXT into words as a shell does and run them, with
    // the words after it added: the command line env runs, or null where env runs no such text. Options stop at the first other word.
    static String envSplit(List<String> rest) {
        for (int k = 0; k < rest.size(); k++) {
            String w = rest.get(k), text = null;
            int next = k + 1;
            if (w.equals("--") || !w.startsWith("-")) return null;
            String flag = w.split("=", 2)[0];
            if (w.startsWith("--") && flag.length() >= 3 && "--split-string".startsWith(flag)) {
                if (w.contains("=")) text = w.substring(w.indexOf('=') + 1);
                else if (k + 1 < rest.size()) text = rest.get(next++);
            } else if (w.matches("(?s)-[iv0]*S.*")) {
                text = w.substring(w.indexOf('S') + 1);
                if (text.isEmpty() && k + 1 < rest.size()) text = rest.get(next++);
            } else if (w.matches("-[iv0]*[uC]") || w.equals("--unset") || w.equals("--chdir")) {
                k++; // the option's value is the next word
            }
            if (text == null) continue;
            StringBuilder line = new StringBuilder(text);
            for (String a : rest.subList(Math.min(next, rest.size()), rest.size())) line.append(" '").append(a.replace("'", "'\\''")).append('\'');
            return line.toString();
        }
        return null;
    }

    // What only a person runs of the kit's tool is refused wherever the words stand, so that no program that runs another
    // (a pseudo terminal, a timer, find -exec) carries it past the rule for the tool run plainly.
    // Braces the shell expands ({approve,x}) are read as the shell reads them, and PowerShell's Start-Process java -ArgumentList
    // 'a','b' (or "a b") as the words it runs.
    private Decision forAPerson(ShellCommand c) {
        List<String> words = new ArrayList<>();
        for (String w : started(c.raw())) words.addAll(ShellWords.braces(w));
        for (int i = 0; i < words.size(); i++) {
            String w = words.get(i);
            if (!kitAt(words, i)) continue;
            Decision d = forAPerson(words.subList(i + 1, words.size()));
            if (d != null && d.denied()) return d;
        }
        return null;
    }

    // Start-Process java -ArgumentList 'a','b' runs java a b: its words, with the list cut at its commas and blanks and without
    // the parameter names (-FilePath, -ArgumentList, -NoNewWindow, ...). The tool's own options start with two dashes.
    private static List<String> started(List<String> words) {
        if (words.isEmpty() || !Set.of("start-process", "saps", "start").contains(baseName(words.get(0)))) return words;
        List<String> out = new ArrayList<>(List.of(words.get(0)));
        for (String w : words.subList(1, words.size())) {
            for (String part : w.strip().split("[,\\s]+")) if (!part.matches("-[A-Za-z]+(:.*)?")) out.add(part);
        }
        return out;
    }

    // The kit's tool at word i: its path anywhere (a pseudo terminal, a timer or find -exec runs it further on). The bare word
    // sdlc (the packaged tool on the PATH; sdlc.exe, sdlc.bat on Windows) further on is the tool where a program runs the word
    // after it (find -exec, gdb --args, pnpm exec, fd -x) or behind a program that runs the command it is given (
    // screen -dm, unshare -w DIR, whatever its options); elsewhere it is a file, a folder or a package (make -C sdlc setup, pnpm --filter sdlc setup). What this
    // misses, the tool itself refuses when an agent runs it (AgentRun).
    private static final Set<String> RUNS_ANOTHER = Set.of("gdb", "valgrind", "screen", "tmux", "parallel", "sem", "strace", "ltrace", "setsid", "ionice", "prlimit",
            "systemd-run", "faketime", "firejail", "unshare", "xvfb-run", "rlwrap", "chronic", "ifne", "dbus-run-session", "systemd-inhibit", "chrt", "taskset", "flock", "start-process", "saps", "start");
    private static final Set<String> RUNS_NEXT = Set.of("-exec", "-execdir", "-ok", "-okdir", "--args", "exec", "dlx", "x", "-x", "-X", "--exec", "--exec-batch");

    private static boolean kitAt(List<String> words, int i) {
        String w = words.get(i);
        if (!KIT_WORD.matcher(w.replace('\\', '/')).matches()) return false;
        int first = 0;
        while (first < i && KEYWORDS.contains(words.get(first))) first++; // do sdlc setup: the command is sdlc
        if (i == first || !w.matches("(?i)sdlc(\\.exe|\\.bat|\\.cmd)?")) return true;
        String program = baseName(words.get(first)), previous = words.get(i - 1);
        if (INFRASTRUCTURE.contains(program)) return false; // docker exec sdlc setup: a container named sdlc (docker asks anyway)
        return RUNS_NEXT.contains(previous) || RUNS_ANOTHER.contains(program) && !previous.startsWith(":::"); // parallel echo ::: sdlc: a word for echo
    }

    // What only a person runs of the kit's tool, as the words that follow the tool. openToPerson tries each tail of each.
    private static final List<List<String>> PERSON_ONLY = List.of(List.of("tasks", "create", "--create-anyway"), List.of("stories", "create", "--create-anyway"),
            List.of("hook"), List.of("git-hook"), List.of("setup"), List.of("upgrade"), List.of("config", "apply"), List.of("tests", "lock"),
            List.of("mandate", "approve"), List.of("eval"));
    private static final Set<String> EXEC_FLAGS = Set.of("-exec", "-execdir", "-ok", "-okdir", "--args");
    private static final Set<String> FEEDERS = Set.of("xargs", "parallel");

    // Words of the kit's tool that the shell makes only when it runs the line: a variable the guard does not know, a glob, the {}
    // of find -exec, what xargs or parallel add from their input, also the tool's own path given that way (java $J setup). Where
    // such a word could make a command that only a person runs, the line asks, so that the person sees what it may become. Only
    // where the tool runs: behind programs that run another and interpreters, not where grep or ls name its file.
    private Decision openToPerson(List<String> words) {
        String token = replaced(words);
        for (int i = 0; i < words.size(); i++) {
            String w = words.get(i);
            List<String> before = words.subList(0, i), rest = words.subList(i + 1, words.size());
            boolean tool = kitAt(words, i) && runs(before);
            boolean hidden = i > 0 && (unknownWord(w) || w.equals(token)) && INTERPRETERS.contains(baseName(lastProgram(before)));
            if (!tool && !hidden) continue;
            if (hidden) {
                Decision d = forAPerson(rest);
                if (d != null && d.denied()) return openAsk("`" + sdlc.util.SafeOut.oneLine(w) + "`", rest);
            }
            boolean fed = before.stream().anyMatch(b -> FEEDERS.contains(baseName(b)));
            int open = -1;
            for (int k = 0; k < rest.size() && open < 0; k++) if (unknownWord(rest.get(k)) || rest.get(k).equals(token)) open = k;
            if (open < 0 && fed) open = rest.size(); // the input goes after the words written
            if (open < 0) continue;
            String shown = open < rest.size() ? "`" + sdlc.util.SafeOut.oneLine(rest.get(open)) + "`" : "the input of " + (before.stream().anyMatch(b -> baseName(b).equals("xargs")) ? "xargs" : "parallel");
            for (List<String> person : PERSON_ONLY) {
                for (int s = person.size() - 1; s >= 0; s--) { // the shortest first: the message shows the least it takes
                    List<String> probe = new ArrayList<>(rest.subList(0, open));
                    probe.addAll(person.subList(s, person.size()));
                    Decision d = forAPerson(probe);
                    if (d != null && d.denied()) return openAsk(shown, probe);
                }
            }
        }
        return Decision.allow();
    }

    private static Decision openAsk(String shown, List<String> becomes) {
        return Decision.ask(shown + " is filled in only when the line runs, so the guard cannot see the kit's command: it could become `" + sdlc.util.SafeOut.oneLine(String.join(" ", becomes))
                + "`, which only a person runs. Approve only if you know what it becomes. To go on without a question, write the words out.");
    }

    // The tool runs at the word after these: nothing, or, read back from it, only programs that run another, interpreters, their
    // options and the values of those (timeout 60 java, xargs -I K java -Dx=1), up to the start or to find's -exec or gdb's --args.
    private static boolean runs(List<String> before) {
        for (int k = before.size() - 1; k >= 0; k--) {
            String w = before.get(k), name = baseName(w);
            if (EXEC_FLAGS.contains(w)) return true;
            if (KEYWORDS.contains(w) || BEFORE_A_COMMAND.contains(name) || FEEDERS.contains(name) || INTERPRETERS.contains(name) || w.startsWith("-") || w.contains("=") || name.matches("\\d+[smhd]?")) continue;
            if (k > 0 && before.get(k - 1).startsWith("-") && !EXEC_FLAGS.contains(before.get(k - 1))) continue; // find -exec grep: grep is the program
            return false;
        }
        return true;
    }

    // The last word before the end that is no option: the program the next word is given to (java -cp x $J: java).
    private static String lastProgram(List<String> before) {
        for (int k = before.size() - 1; k >= 0; k--) {
            String w = before.get(k);
            if (w.startsWith("-") || k > 0 && Set.of("-cp", "-classpath", "--class-path", "-p", "--module-path").contains(before.get(k - 1))) continue;
            return w;
        }
        return "";
    }

    // The word xargs -I K (or -i, -J, --replace) or parallel replaces with each input: {} unless named.
    private static String replaced(List<String> words) {
        if (words.stream().noneMatch(w -> FEEDERS.contains(baseName(w)))) return null;
        for (int k = 0; k < words.size(); k++) {
            String w = words.get(k);
            if ((w.equals("-I") || w.equals("-J")) && k + 1 < words.size()) return words.get(k + 1);
            if (w.matches("-[IJ].+")) return w.substring(2);
            if (w.startsWith("--replace=")) return w.substring("--replace=".length());
        }
        return "{}";
    }

    // A word the shell (or cmd, or PowerShell) turns into words the guard does not see: a variable it could not resolve, a
    // command's output, the {} of find -exec and parallel, a glob, braces too many to read, cmd's %X%, !X! and ^, and a
    // PowerShell expression in brackets.
    private static boolean unknownWord(String w) {
        if (w.isEmpty()) return false;
        if (w.indexOf('`') >= 0 || w.contains("{}") || w.indexOf('^') >= 0 || w.charAt(0) == '(') return true;
        int d = w.indexOf('$');
        if (d >= 0 && d + 1 < w.length() && !Character.isWhitespace(w.charAt(d + 1))) return true;
        if (w.chars().anyMatch(ch -> ch == '*' || ch == '?' || ch == '[')) return true;
        if (w.matches("(?s).*%[^%\\s]+%.*|.*![^!\\s]+!.*")) return true;
        return w.indexOf('{') >= 0 && ShellWords.braces(w).size() > 256;
    }

    private Decision forAPerson(List<String> rest) {
        String sub = rest.isEmpty() ? "" : rest.get(0);
        String sub2 = rest.size() < 2 ? "" : rest.get(1);
        if ((sub.equals("tasks") || sub.equals("stories")) && sub2.equals("create") && rest.contains("--create-anyway")) {
            return Decision.deny("--create-anyway creates what Jira cannot confirm is missing; a person checks Jira and runs it.");
        }
        if (sub.equals("hook") || sub.equals("git-hook")) return Decision.deny("hooks are run by the IDE and git, not by hand.");
        if (sub.equals("setup") || sub.equals("upgrade") || sub.equals("config") && sub2.equals("apply")) return Decision.deny("setup, upgrade and config apply change guardrail files; a human runs them.");
        if (sub.equals("review") && sub2.equals("record")) return g.gate.recordReview();
        if (sub.equals("tests") && sub2.equals("lock")) return Decision.deny("locking acceptance tests is QE's approval; a human runs tests lock.");
        if (sub.equals("mandate") && sub2.equals("approve")) return Decision.deny("approving a mandate is a person's decision; a human runs mandate approve.");
        if (sub.equals("eval")) return Decision.deny("the scoping eval is collected and scored by a human (its report shows the ground truth); agents only answer cases with /eval-scoping.");
        return null;
    }

    // The shell redirects the output of the outer command itself, whatever command that one carries: script -c '...' > file
    // trap 'echo y > "$T"' EXIT; T=AGENTS.md: the text runs when the shell gets the signal, as a command line of its own. Its
    // variables come in with the values the line gives them last, as they have when the shell leaves.
    private Decision trap(ShellCommand c) {
        if (!c.name().equals("trap")) return null;
        List<String> a = c.args();
        int k = 0;
        while (k < a.size() && a.get(k).startsWith("-") && !a.get(k).equals("-")) {
            if (a.get(k++).equals("--")) break;
        }
        // trap -p, trap -l, trap - EXIT and trap EXIT (one word) set no command
        if (a.size() - k < 2 || a.get(k).equals("-") || a.get(k).isBlank()) return null;
        return check(a.get(k));
    }

    // Programs that open the files their words name. Only there, and behind <, is a bare word such as secrets read as the file of
    // that name: git commit -m secrets and make secrets open nothing.
    private static final Set<String> OPENERS = Set.of("cat", "tac", "nl", "head", "tail", "less", "more", "bat", "batcat", "wc", "sort", "uniq", "cut", "paste", "comm",
            "join", "diff", "cmp", "grep", "egrep", "fgrep", "zgrep", "rg", "awk", "gawk", "sed", "strings", "hexdump", "od", "xxd", "base64", "base32", "md5sum",
            "sha1sum", "sha256sum", "sha512sum", "cp", "mv", "install", "ln", "dd", "scp", "rsync", "tar", "zip", "gzip", "openssl", "gpg", "jq", "yq", "source", ".",
            "vi", "vim", "nano", "type", "get-content", "gc", "copy", "copy-item");

    private Decision secretsAndToolCopy(List<String> words) {
        String program = words.isEmpty() ? "" : baseName(words.get(0));
        boolean opens = OPENERS.contains(program), grep = program.endsWith("grep") || program.equals("rg");
        // grep's first operand is what it looks for, unless -e or -f gave that
        boolean pattern = grep && words.stream().noneMatch(w -> ShellCommand.shortFlag(w, "ef"));
        for (int i = 0; i < words.size(); i++) {
            String w = words.get(i);
            // no option, and not the text -e looks for, a name --exclude leaves out, or the value of -t of sort and rg
            boolean operand = opens && i > 0 && !w.startsWith("-") && !(grep && words.get(i - 1).equals("-e")) && !words.get(i - 1).startsWith("--exclude")
                    && !(words.get(i - 1).equals("-t") && (program.equals("sort") || program.equals("rg")));
            // the number of grep -A 3 is not what it looks for; the 5432 of grep 5432 is
            if (operand && pattern && !(w.matches("\\d+") && words.get(i - 1).matches("-[a-zA-Z]*[ABCm]|--.*(context|count)"))) operand = pattern = false;
            if (w.toUpperCase(Locale.ROOT).contains(Markers.APPROVAL_WORD)) return Decision.deny("approvals are posted by a human in Jira, never by an agent.");
            if (g.files.isSecretWord(w, operand || inputFile(w))) return Decision.deny("`" + sdlc.util.SafeOut.oneLine(w) + "` holds credentials or hidden test data. Agents never read it.");
            if (w.replace('\\', '/').contains(".agent/.build") || !w.startsWith("-") && (g.files.relative(w).startsWith(".agent/.build")
                    || g.files.otherReadings(w).stream().anyMatch(r -> r.startsWith(".agent/.build")))) return Decision.deny("the compiled tool copy is managed by the tool only.");
        }
        return null;
    }

    private Decision ownTool(ShellCommand c) {
        List<String> words = c.words();
        for (int i = 0; i < words.size(); i++) {
            String w = words.get(i).replace('\\', '/');
            boolean run = i == 0 || isRunBy(words, i);
            boolean kit = run && (w.endsWith(".agent/Sdlc.java") || w.endsWith(".agent/bin/sdlc") || w.endsWith(".agent/bin/sdlc.cmd") || w.equals("sdlc.Main"));
            boolean plain = w.equals("sdlc") && i == 0;
            boolean named = run && (w.equals("sdlc") || w.endsWith("/sdlc") || w.endsWith("sdlc.cmd") || w.endsWith("Sdlc.java")) || w.equals("sdlc");
            if (!(kit || plain || named)) continue;
            boolean vouched = kit || plain;
            int written = c.raw().size() - (words.size() - i);
            if (!vouched && !w.contains("/") && i > 0 && !wrappersOnly(c.raw().subList(0, Math.max(0, written)))) continue;
            if (kit && i > 1 && words.subList(1, i).stream().anyMatch(o -> o.startsWith("-"))) {
                return Decision.deny("Java options (`" + brief(String.join(" ", words.subList(1, i))) + "`) change how the guard's tool runs. Run it plainly: java .agent/Sdlc.java <command>");
            }
            Decision person = forAPerson(words.subList(i + 1, words.size()));
            if (person != null) return person;
            if (vouched) return Decision.allow();
        }
        return null;
    }

    static final Set<String> INTERPRETERS = Set.of("java", "sh", "bash", "dash", "zsh", "ksh", "cmd");

    private static boolean isRunBy(List<String> words, int i) {
        String interpreter = baseName(words.get(0));
        if (!INTERPRETERS.contains(interpreter)) return false;
        int operand = 1;
        while (operand < i && (words.get(operand).startsWith("-") || words.get(operand).equalsIgnoreCase("/c"))) operand++;
        if (operand == i) return true;
        return interpreter.equals("java") && words.subList(1, i).stream().anyMatch(o -> o.startsWith("-")) && words.subList(1, i).stream().noneMatch(o -> o.endsWith(".java") || o.endsWith(".jar"));
    }
    private static final Set<String> BEFORE_A_COMMAND = Set.of("env", "command", "exec", "nohup", "time", "nice", "sudo", "doas", "stdbuf", "timeout", "builtin", "xargs");

    private static boolean wrappersOnly(List<String> before) {
        for (int k = 0; k < before.size(); k++) {
            String w = before.get(k).replace('\\', '/');
            String name = Fs.fileName(w);
            if (BEFORE_A_COMMAND.contains(name) || w.startsWith("-") || w.contains("=")) continue;
            if (k > 0 && before.get(k - 1).startsWith("-")) continue;
            if (name.matches("\\d+[smhd]?")) continue;
            return false;
        }
        return true;
    }

    // curl to this machine itself (the project's own dev server), printing the answer or dropping it: nothing leaves the machine and
    // no file is written or sent. Every other option, or a file given with @, asks as before; so does -L, which would follow a
    // redirect to another host.
    private static final Pattern LOCAL_URL = Pattern.compile("(?i)(https?://)?(localhost|127\\.0\\.0\\.1|\\[::1\\])(:\\d{1,5})?(/[A-Za-z0-9_./?&=%+,~:-]*)?");
    private static final Set<String> CURL_PLAIN = Set.of("-s", "-S", "-sS", "-f", "-fsS", "-sf", "-i", "-I", "-v", "-sI", "-si", "--silent", "--show-error", "--fail", "--head", "--include", "--verbose");
    private static final Set<String> CURL_WITH_TEXT = Set.of("-w", "--write-out", "-m", "--max-time", "--connect-timeout", "--retry", "-X", "--request", "-H", "--header", "-d", "--data", "--data-raw", "--json");

    private static boolean localRequest(ShellCommand c) {
        if (!c.name().equals("curl") || !c.cmd().equals("curl")) return false;
        List<String> args = c.args();
        boolean local = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (CURL_PLAIN.contains(a)) continue;
            if (a.equals("-o") || a.equals("--output") || WriteRules.redirect(a)) {
                if (i + 1 >= args.size() || !args.get(++i).equals("/dev/null")) return false;
            } else if (CURL_WITH_TEXT.contains(a)) {
                if (i + 1 >= args.size() || args.get(++i).startsWith("@") || args.get(i).contains("$")) return false;
            } else if (LOCAL_URL.matcher(a).matches()) local = true;
            else return false;
        }
        return local;
    }

    // What the line's assignments give each name: the last value (as before). A name with more than one value on the line, or
    // one that a command uses before the line sets it (there the shell reads the value from before the line: taken as empty),
    // goes into several with all its values.
    private static Map<String, String> assignments(List<List<String>> commands, List<List<String>> typed, List<Output> outputs, Map<String, String> outer, Map<String, List<String>> several, List<String> folders) {
        List<Output> free = new ArrayList<>(outputs);
        Map<String, String> vars = new HashMap<>(outer);
        Map<String, Set<String>> all = new HashMap<>();
        Set<String> used = new java.util.HashSet<>(), more = new java.util.HashSet<>();
        boolean body = false;
        for (int n = 0; n < commands.size(); n++) {
            List<String> words = commands.get(n);
            // cleanup() { rm -rf "$WORK"; }; WORK=...: the body of a function is read when the function runs, not where it stands
            String head = words.isEmpty() ? "" : words.get(0);
            if (head.equals("}")) body = false;
            else if (head.equals("function") || head.equals("{") && n > 0 && commands.get(n - 1).size() == 1 && commands.get(n - 1).get(0).matches("[A-Za-z_][A-Za-z0-9_-]*")) body = true;
            // a command reads its words before its own assignments count: D=.agent cat $D/x reads the D from before. The text
            // of single quotes reads nothing (trap 'rm -rf "$WORK"' EXIT): there the $ is marked and is no variable here.
            for (String w : body ? List.<String>of() : typed.get(n)) {
                Matcher ref = VAR_REF.matcher(w);
                while (ref.find()) if (!all.containsKey(ref.group(1)) && !outer.containsKey(ref.group(1))) used.add(ref.group(1));
            }
            // { local out=/tmp/x, then D=docs, function f { o=x: the assignment stands right behind the keyword
            int first = 0;
            while (first < words.size() - 1) {
                if (KEYWORDS.contains(words.get(first))) first++;
                else if (words.get(first).equals("function") && first + 2 < words.size()) first += 2;
                else break;
            }
            for (int i = first; i < words.size(); i++) {
                String w = words.get(i);
                if (i == first && DECLARERS.contains(w)) continue;
                // opts=(-q); opts+=(-B): an array in plain words takes the new words
                Matcher grown = ARRAY_MORE.matcher(w);
                if (grown.matches() && vars.containsKey(grown.group(1) + ALL)) {
                    String name = grown.group(1);
                    String items = (vars.get(name + ALL) + " " + grown.group(2).strip()).strip();
                    vars.put(name + ALL, items);
                    if (vars.get(name).isEmpty()) vars.put(name, element(items, 0));
                    more.add(name);
                    continue;
                }
                Matcher m = ASSIGNMENT.matcher(w);
                if (!m.matches()) {
                    if (i > first && !DECLARERS.contains(words.get(first)) || first > 0) break;
                    continue;
                }
                // a value the shell changes on the way (${x%y}, ${!x}) is one the guard does not know: the name then stands for itself
                String name = m.group(1), value = m.group(2), folder = folders.get(n);
                if (!vars.containsKey("PWD")) value = inFolder(value, folder);
                boolean changed = CHANGED_VALUE.matcher(EXIT_CODES.matcher(value).replaceAll("0")).find();
                Matcher array = PLAIN_ARRAY.matcher(value);
                String asTyped = changed ? substitute(value, vars) : null;
                vars.remove(name + ALL);
                String ticks = value.startsWith("`") ? String.join(" ", words.subList(i, words.size())) : "";
                if (ticks.endsWith("`") && ticks.chars().filter(c -> c == '`').count() == 2) {
                    // WORK=`mktemp -d`: the old way to write WORK=$(mktemp -d)
                    vars.put(name, substitute("$(" + ticks.substring(ticks.indexOf('`') + 1, ticks.length() - 1) + ")", vars));
                } else if (value.endsWith("$") && !value.endsWith("$$") && i == words.size() - 1 && n + 1 < commands.size()) { // not $$, the shell's own number
                    // WORK=$(mktemp -d): the words of the command stand as the next command; the value is its output (outputs)
                    Output found = null;
                    for (int k = 0; k < free.size() && found == null; k++) {
                        if (free.get(k).name().equals(name) && free.get(k).first().equals(commands.get(n + 1))) found = free.remove(k);
                    }
                    vars.put(name, found == null ? "${" + name + "}" : substitute(value.substring(0, value.length() - 1) + inFolder(found.value(), folder), vars));
                } else if (array.matches()) { // files=(a b): $files is a, "${files[@]}" is a b
                    String items = array.group(1).strip();
                    vars.put(name + ALL, items);
                    vars.put(name, element(items, 0));
                } else {
                    changed |= value.startsWith("(");
                    vars.put(name, changed ? "${" + name + "}" : substitute(value, vars));
                }
                var values = all.computeIfAbsent(name, k -> new java.util.LinkedHashSet<>());
                if (values.isEmpty() && used.contains(name)) values.add("");
                if (name.equals("PWD")) values.add("${PWD}"); // the next cd sets it again
                values.add(vars.get(name));
                // f=${f%.txt}.env: the guard does not follow the change, so it also reads the text as typed, as it always did
                if (changed && !value.startsWith("(")) values.add(asTyped);
            }
        }
        if (vars.isEmpty()) return vars;
        all.forEach((name, values) -> {
            if (values.size() > 1) {
                several.put(name, List.copyOf(values));
                vars.remove(name + ALL); // an array the line sets twice is one the guard does not follow
            }
        });
        // declare -n r=a; r=(AGENTS.md) sets a through another name: with such a name on the line no array is followed, and every
        // name stands for itself as well (f=x; declare -n r=f; r=AGENTS.md; echo y > "$f")
        boolean references = commands.stream().anyMatch(c -> c.stream().anyMatch(DECLARERS::contains) && c.stream().anyMatch(w -> ShellCommand.shortFlag(w, "n")));
        if (references) vars.keySet().removeIf(k -> k.endsWith(ALL));
        // read D, printf -v D, for D in ..., D+=x, D[0]=x, declare -n D=E: a command gives the name a value the guard does not
        // follow, so the name stands for itself and a path built from it asks. The values the line itself gives the name are
        // read as well, each in a pass of its own: for f in a; do f=.env; cat "$f"; done reads .env.
        var assigned = commandValues(commands, vars.keySet(), more);
        if (!references && assigned.isEmpty()) return vars;
        for (String name : List.copyOf(vars.keySet())) {
            if (name.endsWith(ALL) || !references && !assigned.containsKey(name)) continue;
            var values = all.computeIfAbsent(name, k -> new java.util.LinkedHashSet<>());
            values.removeIf(v -> COUNTER.matcher(v).matches()); // a counter names no file
            values.addAll(assigned.getOrDefault(name, List.of()));
            String reference = "${" + name + "}";
            values.add(reference);
            vars.put(name, reference);
            vars.remove(name + ALL);
            if (values.size() > MOST_VALUES) several.put(TOO_MANY, List.of());
            if (values.size() > 1 && values.size() <= MOST_VALUES) several.put(name, List.copyOf(values));
            else several.remove(name);
        }
        return vars;
    }

    private static final Set<String> NAME_SETTERS = Set.of("read", "readarray", "mapfile", "for", "select", "getopts", "unset", "let", "declare", "typeset", "local");

    // Match the name, leaving operators available to the next match (a++b). A shell parameter
    // expansion is not a write. A simple array append was already followed by assignments.
    private static final Pattern UPDATED = Pattern.compile("(?<![A-Za-z0-9_${])[A-Za-z_][A-Za-z0-9_]*(?=\\[|\\+\\+|--|[-+*/%&|^]=)|(?<=\\+\\+|--)[A-Za-z_][A-Za-z0-9_]*");

    // Names assigned by other commands, with any plain words of their for loops, in line order.
    private static Map<String, List<String>> commandValues(List<List<String>> commands, Set<String> known, Set<String> grown) {
        Map<String, List<String>> out = new HashMap<>();
        for (List<String> words : commands) {
            int first = start(words);
            String program = first < words.size() ? words.get(first) : "";
            for (int i = first + 1; i < words.size(); i++) {
                String name = words.get(i);
                if (!known.contains(name) || !(NAME_SETTERS.contains(program) || program.equals("printf") && words.get(i - 1).equals("-v"))) continue;
                List<String> values = out.computeIfAbsent(name, k -> new ArrayList<>());
                if (program.equals("for") && i == first + 1 && i + 2 < words.size() && words.get(i + 1).equals("in")) {
                    for (String v : words.subList(i + 2, words.size())) if (LOOP_VALUE.matcher(v).matches()) values.add(v);
                }
            }
            for (String word : words) {
                Matcher m = UPDATED.matcher(word);
                while (m.find()) {
                    String name = m.group();
                    if (known.contains(name) && !(grown.contains(name) && word.startsWith(name + "+=") && ARRAY_MORE.matcher(word).matches()))
                        out.computeIfAbsent(name, k -> new ArrayList<>());
                }
            }
        }
        return out;
    }

    // The values go in as substitute puts them, with two differences. $(basename PATH) and $(basename PATH END) become the name
    // they print. Inside any other $(...) the variable of a for loop stays as typed: what a command makes of a value is not the
    // value, and the guard asked about such a word before it followed loops.
    private static String expand(String word, Map<String, String> set, Map<String, String> loop) {
        if (word.indexOf('$') < 0) return word;
        String w = substitute(word, set, true);
        boolean spans = w.contains("$(") || w.contains(VALUE_DOLLAR + "(") || w.indexOf('`') >= 0;
        if (!spans) return substitute(w, loop).replace(VALUE_DOLLAR, '$');
        String rest = SPAN.matcher(w).replaceAll("");
        boolean nested = rest.contains("$(") || rest.contains(VALUE_DOLLAR + "(") || rest.indexOf('`') >= 0;
        StringBuilder sb = new StringBuilder();
        Matcher m = SPAN.matcher(w);
        int at = 0;
        while (m.find()) {
            String between = w.substring(at, m.start());
            sb.append(nested ? between : substitute(between, loop));
            Matcher call = BASENAME_CALL.matcher(substitute(m.group().replace(VALUE_DOLLAR, '$'), loop));
            String name = call.matches() ? printedName(call.group(1), call.group(2)) : null;
            sb.append(name == null ? m.group() : name);
            at = m.end();
        }
        sb.append(nested ? w.substring(at) : substitute(w.substring(at), loop));
        return sb.toString().replace(VALUE_DOLLAR, '$');
    }

    // What basename prints for a path, also for a pattern: then a pattern that every printed name fits.
    private static String printedName(String path, String end) {
        String name = Fs.fileName(Fs.stripTrailingSlashes(path));
        if (name.isEmpty() || name.equals(".") || name.equals("..")) return null;
        if (end == null || name.equals(end)) return name;
        if (name.endsWith(end)) return name.substring(0, name.length() - end.length());
        int glob = FileRules.firstGlob(name);
        return glob < 0 ? name : name.substring(0, glob) + "*";
    }

    // Like split(" "), including empty fields between adjacent spaces. Read only as far as the index.
    private static String element(String values, int index) {
        int start = 0;
        for (int end; (end = values.indexOf(' ', start)) >= 0; start = end + 1) {
            if (index-- == 0) return values.substring(start, end);
        }
        return index == 0 ? values.substring(start) : "";
    }

    private static String substitute(String word, Map<String, String> vars) {
        return substitute(word, vars, false);
    }

    // marked: each $ of a value that goes in is marked (VALUE_DOLLAR), so the caller can tell it from a $ of the word itself
    private static String substitute(String word, Map<String, String> vars, boolean marked) {
        if (word.indexOf('$') < 0) return word;
        java.util.function.UnaryOperator<String> in = v -> marked ? v.replace('$', VALUE_DOLLAR) : v;
        if (word.indexOf('[') > 0) word = ARRAY_REF.matcher(word).replaceAll(r -> {
            String all = vars.get(r.group(1) + ALL);
            if (all == null) return Matcher.quoteReplacement(r.group());
            String index = r.group(2);
            String value = Character.isDigit(index.charAt(0)) ? element(all, Integer.parseInt(index)) : all;
            return Matcher.quoteReplacement(in.apply(value));
        });
        return VAR_REF.matcher(word).replaceAll(m -> {
            String name = m.group(1);
            String value = vars.containsKey(name) ? vars.get(name) : SAFE_ENV.contains(name) && !name.equals("PWD") ? System.getenv(name) : null;
            if (value != null && ("${" + name + "}").equals(value)) value = null; // a name the guard does not follow stays as typed
            return Matcher.quoteReplacement(value == null ? m.group() : in.apply(value));
        });
    }

    // echo and printf open no file: of their words only a file their output goes to can be a path
    private static List<String> opened(List<String> words) {
        int first = 0;
        while (first < words.size() && KEYWORDS.contains(words.get(first))) first++;
        if (first == words.size() || !Set.of("echo", "printf").contains(words.get(first))) return words;
        return WriteRules.redirects(words, first);
    }

    // Assignments are handled separately. Neither check needs to parse a plain word.
    private static boolean noReference(String word) {
        return word.indexOf('$') < 0 || ASSIGNMENT.matcher(word).matches() || ARRAY_WORD.matcher(word).matches();
    }

    private Decision unresolved(List<String> words) {
        for (String word : words) {
            if (noReference(word)) continue;
            String w = EXIT_CODES.matcher(word).replaceAll("0"); // exit codes of the last pipeline: numbers, never a path
            // "/tmp/$(basename "$f" .java).log": basename gives one name, so the file lies in the temp folder whatever $f is
            // -Dtest="$(basename "$f" .java)" names no folder at all
            int sub = w.indexOf("$(basename ");
            String named = WriteRules.ANY_BASENAME.matcher(w).replaceAll("x");
            if (sub >= 0 && w.indexOf('$') == sub && (named.indexOf('/') < 0 && named.indexOf('\\') < 0 || sub > 0 && write.belowTemp(expandHome(w.substring(0, sub))))) w = named;
            if (VAR_REF.matcher(w).find() && (w.contains("/") || w.contains("\\") || w.contains(".") || FileRules.isGlob(w))) {
                return Decision.ask("`" + sdlc.util.SafeOut.oneLine(word.replace(ShellWords.LITERAL_DOLLAR, '$')) + "` builds a path from a variable the guard cannot resolve. Approve only if it cannot name a credential file. To go on without a question, write the path out in the command.");
            }
        }
        return Decision.allow();
    }

    static boolean predictable(String sub) {
        String t = sub.strip();
        if (t.isEmpty() || t.startsWith("(")) return true;
        if (t.matches("(?s)^cat\\s*<<-?\\s*(['\"]\\w+['\"]|\\\\\\w+)\\s*$")) return true;
        for (List<String> words : ShellWords.commands(t)) {
            String name = baseName(words.get(0));
            if (PREDICTABLE.contains(name)) continue;
            if (name.equals("command") && words.size() > 1 && words.get(1).equals("-v")) continue;
            if (name.equals("git") && words.size() > 1 && PREDICTABLE_GIT.contains(words.get(1))
                    && words.stream().noneMatch(w -> w.equals("-o") || w.equals("--others") || w.equals("-i") || w.equals("--ignored"))) continue;
            return false;
        }
        return true;
    }

    static String brief(String text) {
        String t = sdlc.util.SafeOut.oneLine(text.strip().replaceAll("\\s+", " "));
        return t.length() > 60 ? t.substring(0, 57) + "..." : t;
    }

    /** The path in a file: address, as node reads it: file:x is /x, and on Windows file:///C:/x is C:/x. Another word is given back as it is. */
    public static String fileAddress(String word, boolean windows) {
        if (!word.matches("(?is)\\s*file:.*")) return word;
        String path = word.replace('\\', '/').replaceFirst("(?i)^\\s*file:(//(localhost)?(?=/))?/*", "");
        return windows && path.matches("(?s)[A-Za-z]:/.*") ? path : "/" + path;
    }

    static String expandHome(String word) {
        return word.startsWith("~") ? System.getProperty("user.home") + word.substring(1) : word;
    }

    static String baseName(String cmd) {
        String n = cmd.replace('\\', '/');
        n = Fs.fileName(n).toLowerCase(Locale.ROOT);
        for (String ext : List.of(".exe", ".bat", ".ps1")) if (n.endsWith(ext) && !n.equals("gradlew.bat")) n = n.substring(0, n.length() - ext.length());
        if (n.endsWith(".cmd") && !n.equals("mvnw.cmd")) n = n.substring(0, n.length() - 4);
        return n;
    }
}
