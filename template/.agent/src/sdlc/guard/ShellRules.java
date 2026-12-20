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

import sdlc.core.Markers;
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
    private final WriteRules write;
    private final List<ShellRule> rules;
    private int depth;
    private boolean scriptShell;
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
    // files=(a b), failed+=("$t"): one word (ShellWords). It opens no file and runs nothing.
    private static final Pattern ARRAY_WORD = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*\\+?=\\(.*\\)$", Pattern.DOTALL);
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
        this.write = new WriteRules(g);
        ReadRules read = new ReadRules(g);
        this.rules = List.of(
                env::powershellAssignment,
                this::secretsAndToolCopy,
                this::forAPerson,
                this::ownTool,
                read::wholeFolder,
                cd::check,
                this::trap,
                this::nested,
                this::machine,
                env::dump,
                write::targets,
                this::gitAndPatches,
                this::gh,
                this::buildAndPackages,
                run::inlineCode,
                run::scriptFile,
                this::network,
                write::remove,
                this::installers,
                this::infrastructure);
    }

    // The line goes to a POSIX shell as one script (Claude Code's Bash tool: bash -c). A terminal that takes the line as typed
    // (PowerShell, cmd, fish) would run the lines of a heredoc one by one, so there every line stays a command.
    public Decision check(String line, boolean posixScript) {
        boolean before = scriptShell;
        scriptShell = posixScript;
        try {
            return check(line);
        } finally {
            scriptShell = before;
        }
    }

    public Decision check(String line) {
        depth++;
        try {
            if (depth == 1) g.scratch.line = line;
            if (depth > MAX_NESTING) return Decision.deny("the command nests commands more than " + MAX_NESTING + " levels deep ($(...), sh -c, eval); the guard cannot check that. Write it in plain steps.");
            return line(line);
        } finally {
            if (--depth == 0) g.folders.forgetLine();
        }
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
        if (line.toUpperCase(Locale.ROOT).contains(Markers.APPROVAL_WORD)) return Decision.deny("approvals are posted by a human in Jira, never by an agent.");
        Matcher setVariable = PS_SET.matcher(line);
        if (setVariable.find()) return markerDeny(setVariable.group(1));
        if (SECRET_VAR.matcher(line).find()) return Decision.deny("the command reads a secret from an environment variable.");
        if (PIPE_TO_SHELL.matcher(line).find()) return Decision.deny("downloaded code is piped straight into an interpreter; it cannot be checked.");
        // the text of a file written with cat > FILE <<WORD is data: its words are no commands (only where a POSIX shell reads the line)
        String run = glued(scriptShell ? ShellWords.withoutFileText(line, false) : line);
        String expanded = scriptShell ? ShellWords.withoutFileText(line, true) : line;
        List<List<String>> commands = ShellWords.commands(run, false, true);
        Decision markers = markerChanges(commands);
        if (markers.denied()) return markers;
        lineOutputs = outputs(run);
        Decision result = commands(commands).strictest(markers);
        if (result.denied()) return result;
        if (run.indexOf('\\') >= 0) { // sh/bash read local.e\nv as local.env; cmd and PowerShell keep the backslash: check both
            List<List<String>> posix = ShellWords.commands(run, true, true);
            if (!posix.equals(commands)) {
                Decision d = commands(posix);
                if (d.denied()) return d;
                result = result.strictest(d);
            }
        }
        Map<String, String> mine = lineVars, before = outer;
        for (String nested : ShellWords.substitutions(expanded)) {
            Decision d;
            outer = mine;
            try {
                d = check(nested);
            } finally {
                outer = before;
            }
            if (d.denied()) return d;
            result = result.strictest(d);
        }
        for (String sub : ShellWords.liveSubstitutions(line)) {
            if (!predictable(sub)) {
                result = result.strictest(Decision.ask("the output of `" + brief(sub) + "` becomes part of the command, and the guard cannot see it. "
                        + "Approve only if it cannot name a credential or guardrail file."));
            }
        }
        return result;
    }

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
            if ((before.isEmpty() && !after) || before.matches("[A-Za-z_][A-Za-z0-9_]*\\+?=.*")) {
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
    private Decision commands(List<List<String>> marked) {
        String inputMark = String.valueOf(ShellWords.INPUT_FILE);
        List<List<String>> kept = marked.stream().map(c -> c.stream().map(w -> w.replace(inputMark, "")).toList()).toList();
        List<List<String>> commands = kept.stream().map(c -> c.stream().map(w -> w.replace(ShellWords.LITERAL_DOLLAR, '$')).toList()).toList();
        Map<String, List<String>> several = new java.util.LinkedHashMap<>();
        Map<String, String> vars = assignments(commands, kept, lineOutputs, outer, several);
        boolean tooMany = several.remove(TOO_MANY) != null;
        // A variable the line gives two values (D=.agent; echo x > $D/sdlc.yml; D=docs), or uses before it sets it, is read with
        // each of them: the line is checked once for each set of values, like a loop, and the strictest answer counts.
        List<Loop> loops = new ArrayList<>();
        long passes = 1;
        for (Map.Entry<String, List<String>> e : several.entrySet()) {
            loops.add(new Loop(-1, e.getKey(), e.getValue()));
            passes *= e.getValue().size();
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
                Decision d = pass(marked, kept, commands, vars, loops, value);
                if (d.denied()) return d;
                result = result.strictest(d);
                int l = 0;
                while (l < value.length && ++value[l] == loops.get(l).values().size()) value[l++] = 0;
                if (l == value.length) return result;
            }
        } finally {
            Map<String, String> sure = new HashMap<>(vars); // inside $(...) a variable with several values is one the guard does not know
            sure.keySet().removeAll(several.keySet());
            lineVars = sure;
        }
    }

    private Decision pass(List<List<String>> marked, List<List<String>> kept, List<List<String>> commands, Map<String, String> vars, List<Loop> loops, int[] value) {
        Decision result = Decision.allow();
        Path lineStart = g.folders.cd();
        try {
            for (int n = 0; n < commands.size(); n++) {
                Map<String, String> known = new HashMap<>(vars), set = new HashMap<>(vars); // set: without the variables of the for loops
                for (int l = 0; l < loops.size(); l++) {
                    if (loops.get(l).at() >= n) continue;
                    known.put(loops.get(l).name(), loops.get(l).values().get(value[l]));
                    if (loops.get(l).at() < 0) set.put(loops.get(l).name(), loops.get(l).values().get(value[l]));
                }
                List<String> words = commands.get(n).stream().map(w -> expand(w, known, set)).toList();
                Set<String> outerInputs = write.inputFiles;
                write.inputFiles = inputs(marked.get(n), known, set);
                cd.onlyReadsFollow = CdRules.readsOnly(commands, n);
                Decision d;
                try {
                    d = command(words);
                    // F="docs/a AGENTS.md"; touch $F writes both: the shell cuts an unquoted value at its blanks. The guard
                    // does not know whether the word stood in quotes, so it reads the command both ways.
                    List<String> cut = cut(commands.get(n), known, set);
                    if (!d.denied() && !cut.equals(words)) d = d.strictest(command(cut));
                } finally {
                    cd.onlyReadsFollow = false;
                    write.inputFiles = outerInputs;
                }
                if (d.denied()) return d;
                result = result.strictest(d).strictest(unresolved(opened(kept.get(n).stream().map(w -> expand(w, known, set)).toList())))
                        .strictest(changedValue(opened(kept.get(n)), known)).strictest(program(kept.get(n), known)).strictest(splitting(commands.get(n)))
                        .strictest(openToPerson(kept.get(n).stream().map(w -> expand(w, known, set)).toList()));
                cd.follow(words, lineStart);
            }
        } finally {
            g.folders.returnTo(lineStart);
        }
        return result;
    }

    // A word that a command's input redirect names (the file after <, the end word of a heredoc, the text after <<<).
    boolean inputFile(String word) {
        return write.inputFiles.contains(word);
    }

    private static List<String> cut(List<String> words, Map<String, String> known, Map<String, String> set) {
        List<String> out = new ArrayList<>();
        for (String w : words) {
            String value = expand(w, known, set);
            // a word that holds a blank itself stood in quotes; an assignment is never cut
            boolean cut = !value.equals(w) && !value.contains("$(") && !ASSIGNMENT.matcher(w).matches() && !ARRAY_WORD.matcher(w).matches() && w.chars().noneMatch(Character::isWhitespace) && value.chars().anyMatch(Character::isWhitespace);
            if (!cut) out.add(value);
            // a part that looks like a redirect is a plain word to the shell: M="a > b"; echo $M writes no file
            else for (String part : value.strip().split("\\s+")) if (!part.isEmpty()) out.add(part.matches("[0-9]?[<>]+[&|]?[0-9-]*|&>>?|[|&;]+") ? "./" + part : part);
        }
        return out;
    }

    // The files a command's input redirects name (cp a b < c: c), read as the rules read every other word.
    private static Set<String> inputs(List<String> marked, Map<String, String> known, Map<String, String> set) {
        Set<String> out = new java.util.HashSet<>();
        String mark = String.valueOf(ShellWords.INPUT_FILE);
        for (String w : marked) if (w.contains(mark)) out.add(expand(w.replace(mark, "").replace(ShellWords.LITERAL_DOLLAR, '$'), known, set));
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
        }
        return passes > most ? List.of() : loops;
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
            if (ASSIGNMENT.matcher(word).matches()) continue; // the name it sets counts as not known (assignments)
            if (ARRAY_WORD.matcher(word).matches()) continue;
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
        List<String> words = new ArrayList<>(raw);
        Decision question = Decision.allow();
        while (!words.isEmpty()) {
            String w = words.get(0);
            if (w.equals("coproc") && words.size() > 3 && words.get(2).equals("{")) { // coproc NAME { command
                words.remove(0);
                words.remove(0);
            } else if ((KEYWORDS.contains(w) || w.isEmpty()) && words.size() > 1) { // an empty word: c=; $c rm -rf / runs rm
                words.remove(0);
            } else if (w.equals("function") && words.size() > 2) { // function NAME { command
                words.remove(0);
                words.remove(0);
            } else if (w.matches("(?s)^[A-Za-z_][A-Za-z0-9_]*\\+?=.*")) { // x+=1 rm -rf / runs rm, as x=1 rm -rf / does
                if (ARRAY_WORD.matcher(w).matches()) { // a credential file among an array's values is refused like any word that names one
                    Decision secret = secretsAndToolCopy(new ShellCommand(arrayValues(w), arrayValues(w)));
                    if (secret != null) return secret;
                }
                if (w.matches("(?s)^[A-Za-z_][A-Za-z0-9_]*\\+=.*")) { // f+=.env names a credential file like any word that does
                    Decision secret = secretsAndToolCopy(new ShellCommand(List.of(w), List.of(w)));
                    if (secret != null) return secret;
                }
                Decision variable = env.variable(w.replaceFirst("\\+=", "="));
                if (variable != null && variable.denied()) return variable;
                if (variable != null) question = question.strictest(variable);
                words.remove(0);
            } else if (w.equals("command") && words.size() > 1 && words.get(1).matches("-[vV]")) {
                return question; // command -v node says where node is; it runs nothing
            } else if (WRAPPERS.contains(baseName(w)) && words.size() > 1) {
                // a wrapper named with a path is a file like any other: one that nobody reviewed asks, whatever it is called
                Decision file = w.contains("/") || w.contains("\\") ? run.scriptFile(new ShellCommand(List.of(w), List.of(w))) : null;
                return wrapped(baseName(w), words.subList(1, words.size())).strictest(question).strictest(file);
            } else {
                break;
            }
        }
        if (words.isEmpty()) return question;
        // declare -A m=([a]=x [b]=.agent/local.env): a credential file among an array's values, also behind declare
        for (String w : words.subList(1, words.size())) {
            if (!ARRAY_WORD.matcher(w).matches()) continue;
            Decision secret = secretsAndToolCopy(new ShellCommand(arrayValues(w), arrayValues(w)));
            if (secret != null) return secret;
        }
        ShellCommand command = new ShellCommand(raw, words);
        question = question.strictest(write.unknownTarget(command));
        for (ShellRule rule : rules) {
            Decision d = rule.check(command);
            if (d != null) return d.strictest(question);
        }
        return question;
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

    private Decision nested(ShellCommand c) {
        Decision d = run.nested(c);
        return d == null ? null : d.strictest(write.targets(c));
    }

    private Decision secretsAndToolCopy(ShellCommand c) {
        for (String w : c.words()) {
            if (w.toUpperCase(Locale.ROOT).contains(Markers.APPROVAL_WORD)) return Decision.deny("approvals are posted by a human in Jira, never by an agent.");
            if (g.files.isSecretWord(w)) return Decision.deny("`" + sdlc.util.SafeOut.oneLine(w) + "` holds credentials or hidden test data. Agents never read it.");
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

    private static final Set<String> INTERPRETERS = Set.of("java", "sh", "bash", "dash", "zsh", "ksh", "cmd");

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
            String name = w.substring(w.lastIndexOf('/') + 1);
            if (BEFORE_A_COMMAND.contains(name) || w.startsWith("-") || w.contains("=")) continue;
            if (k > 0 && before.get(k - 1).startsWith("-")) continue;
            if (name.matches("\\d+[smhd]?")) continue;
            return false;
        }
        return true;
    }

    private Decision machine(ShellCommand c) {
        return SYSTEM.contains(c.name()) ? Decision.deny("`" + c.name() + "` changes the machine, not the project.") : null;
    }

    private Decision gitAndPatches(ShellCommand c) {
        Decision unseen = write.patchOrArchive(c);
        return c.name().equals("git") ? g.git.check(c.args()).strictest(unseen) : unseen;
    }

    private Decision gh(ShellCommand c) {
        return c.name().equals("gh") ? g.gh.check(c.args()) : null;
    }

    private Decision buildAndPackages(ShellCommand c) {
        Decision runner = run.packageRunner(c);
        return build.isTool(c.cmd()) ? build.check(c.args()).strictest(runner) : runner;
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
        int urls = 0;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (CURL_PLAIN.contains(a)) continue;
            if (a.matches("[0-9]?>>?|&>") && i + 1 < args.size() && args.get(i + 1).equals("/dev/null")) { // > /dev/null drops the answer
                i++;
                continue;
            }
            if (a.equals("-o") || a.equals("--output")) {
                if (i + 1 >= args.size() || !args.get(++i).equals("/dev/null")) return false;
            } else if (CURL_WITH_TEXT.contains(a)) {
                if (i + 1 >= args.size() || args.get(++i).startsWith("@") || args.get(i).contains("$")) return false;
            } else if (LOCAL_URL.matcher(a).matches()) {
                urls++;
            } else {
                return false;
            }
        }
        return urls > 0;
    }

    private Decision network(ShellCommand c) {
        if (localRequest(c)) return Decision.allow();
        return NETWORK.contains(c.name()) ? Decision.ask("`" + c.name() + "` talks to the network. Approve only if you know the destination and nothing secret is sent.") : null;
    }

    private Decision installers(ShellCommand c) {
        boolean pip = c.name().equals("pip") || c.name().equals("pip3");
        return pip && c.args().contains("install") ? Decision.ask("installs Python packages on this machine.") : null;
    }

    private Decision infrastructure(ShellCommand c) {
        return INFRASTRUCTURE.contains(c.name()) ? Decision.ask("`" + c.name() + "` can change shared infrastructure.") : null;
    }

    // What the line's assignments give each name: the last value (as before). A name with more than one value on the line, or
    // one that a command uses before the line sets it (there the shell reads the value from before the line: taken as empty),
    // goes into several with all its values.
    private static Map<String, String> assignments(List<List<String>> commands, List<List<String>> typed, List<Output> outputs, Map<String, String> outer, Map<String, List<String>> several) {
        List<Output> free = new ArrayList<>(outputs);
        Map<String, String> vars = new HashMap<>(outer);
        Map<String, java.util.LinkedHashSet<String>> all = new HashMap<>();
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
                    vars.put(grown.group(1) + ALL, (vars.get(grown.group(1) + ALL) + " " + grown.group(2).strip()).strip());
                    if (vars.get(grown.group(1)).isEmpty()) vars.put(grown.group(1), vars.get(grown.group(1) + ALL).split(" ")[0]);
                    more.add(grown.group(1));
                    continue;
                }
                Matcher m = ASSIGNMENT.matcher(w);
                if (!m.matches()) {
                    if (i > first && !DECLARERS.contains(words.get(first)) || first > 0) break;
                    continue;
                }
                // a value the shell changes on the way (${x%y}, ${!x}) is one the guard does not know: the name then stands for itself
                boolean changed = CHANGED_VALUE.matcher(EXIT_CODES.matcher(m.group(2)).replaceAll("0")).find();
                Matcher array = PLAIN_ARRAY.matcher(m.group(2));
                String asTyped = substitute(m.group(2), vars);
                vars.remove(m.group(1) + ALL);
                String ticks = String.join(" ", words.subList(i, words.size()));
                if (m.group(2).startsWith("`") && ticks.endsWith("`") && ticks.chars().filter(c -> c == '`').count() == 2) {
                    // WORK=`mktemp -d`: the old way to write WORK=$(mktemp -d)
                    vars.put(m.group(1), substitute("$(" + ticks.substring(ticks.indexOf('`') + 1, ticks.length() - 1) + ")", vars));
                } else if (m.group(2).matches("(?s)(.*[^$])?\\$") && i == words.size() - 1 && n + 1 < commands.size()) { // not $$, the shell's own number
                    // WORK=$(mktemp -d): the words of the command stand as the next command; the value is its output (outputs)
                    Output found = null;
                    for (int k = 0; k < free.size() && found == null; k++) {
                        if (free.get(k).name().equals(m.group(1)) && free.get(k).first().equals(commands.get(n + 1))) found = free.remove(k);
                    }
                    vars.put(m.group(1), found == null ? "${" + m.group(1) + "}" : substitute(m.group(2).substring(0, m.group(2).length() - 1) + found.value(), vars));
                } else if (array.matches()) { // files=(a b): $files is a, "${files[@]}" is a b
                    vars.put(m.group(1) + ALL, array.group(1).strip());
                    vars.put(m.group(1), array.group(1).strip().split(" ")[0]);
                } else {
                    changed |= m.group(2).startsWith("(");
                    vars.put(m.group(1), changed ? "${" + m.group(1) + "}" : substitute(m.group(2), vars));
                }
                java.util.LinkedHashSet<String> values = all.computeIfAbsent(m.group(1), k -> new java.util.LinkedHashSet<>());
                if (values.isEmpty() && used.contains(m.group(1))) values.add("");
                values.add(vars.get(m.group(1)));
                // f=${f%.txt}.env: the guard does not follow the change, so it also reads the text as typed, as it always did
                if (changed && !m.group(2).startsWith("(")) values.add(asTyped);
            }
        }
        all.forEach((name, values) -> {
            if (values.size() > 1) {
                several.put(name, List.copyOf(values));
                vars.remove(name + ALL); // an array the line sets twice is one the guard does not follow
            }
        });
        // declare -n r=a; r=(AGENTS.md) sets a through another name: with such a name on the line no array is followed, and every
        // name stands for itself as well (f=x; declare -n r=f; r=AGENTS.md; echo y > "$f")
        boolean references = commands.stream().anyMatch(c -> c.stream().anyMatch(DECLARERS::contains) && c.stream().anyMatch(w -> w.matches("-[A-Za-z]*n[A-Za-z]*")));
        if (references) vars.keySet().removeIf(k -> k.endsWith(ALL));
        // read D, printf -v D, for D in ..., D+=x, D[0]=x, declare -n D=E: a command gives the name a value the guard does not
        // follow, so the name stands for itself and a path built from it asks. The values the line itself gives the name are
        // read as well, each in a pass of its own: for f in a; do f=.env; cat "$f"; done reads .env.
        for (String name : List.copyOf(vars.keySet())) {
            if (name.endsWith(ALL) || !references && !setByCommand(name, commands, more)) continue;
            java.util.LinkedHashSet<String> values = new java.util.LinkedHashSet<>();
            for (String v : all.getOrDefault(name, new java.util.LinkedHashSet<>())) if (!v.matches("[0-9]*")) values.add(v); // a counter names no file
            values.addAll(loopWords(name, commands));
            values.add("${" + name + "}");
            vars.put(name, "${" + name + "}");
            vars.remove(name + ALL);
            if (values.size() > MOST_VALUES) several.put(TOO_MANY, List.of());
            if (values.size() > 1 && values.size() <= MOST_VALUES) several.put(name, List.copyOf(values));
            else several.remove(name);
        }
        return vars;
    }

    // The plain words of each for NAME in ... on the line.
    private static List<String> loopWords(String name, List<List<String>> commands) {
        List<String> out = new ArrayList<>();
        for (List<String> words : commands) {
            int first = start(words);
            if (words.size() < first + 4 || !words.get(first).equals("for") || !words.get(first + 1).equals(name) || !words.get(first + 2).equals("in")) continue;
            for (String v : words.subList(first + 3, words.size())) if (LOOP_VALUE.matcher(v).matches()) out.add(v);
        }
        return out;
    }

    private static final Set<String> NAME_SETTERS = Set.of("read", "readarray", "mapfile", "for", "select", "getopts", "unset", "let", "declare", "typeset", "local");

    private static boolean setByCommand(String name, List<List<String>> commands, Set<String> grown) {
        Pattern sets = Pattern.compile("(^|[^A-Za-z0-9_${])" + name + "(\\[|\\+\\+|--|[-+*/%&|^]=)|(\\+\\+|--)" + name + "($|[^A-Za-z0-9_])");
        for (List<String> words : commands) {
            int first = start(words);
            String program = first < words.size() ? words.get(first) : "";
            boolean reference = DECLARERS.contains(program) && words.stream().anyMatch(w -> w.matches("-[A-Za-z]*n[A-Za-z]*"));
            for (int i = first + 1; i < words.size(); i++) {
                String w = words.get(i);
                if (w.equals(name) && (NAME_SETTERS.contains(program) || program.equals("printf") && words.get(i - 1).equals("-v"))) return true;
                if (reference && w.startsWith(name + "=")) return true;
            }
            for (String w : words) if (sets.matcher(w).find() && !(grown.contains(name) && ARRAY_MORE.matcher(w).matches() && w.startsWith(name + "+="))) return true;
        }
        return false;
    }

    // The values go in as substitute puts them, with two differences. $(basename PATH) and $(basename PATH END) become the name
    // they print. Inside any other $(...) the variable of a for loop stays as typed: what a command makes of a value is not the
    // value, and the guard asked about such a word before it followed loops.
    private static String expand(String word, Map<String, String> known, Map<String, String> set) {
        if (word.indexOf('$') < 0) return word;
        Map<String, String> loop = new HashMap<>(known);
        loop.keySet().removeAll(set.keySet());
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
        String name = path.replaceAll("/+$", "");
        name = name.substring(name.lastIndexOf('/') + 1);
        if (name.isEmpty() || name.equals(".") || name.equals("..")) return null;
        if (end == null || name.equals(end)) return name;
        if (name.endsWith(end)) return name.substring(0, name.length() - end.length());
        Matcher glob = Pattern.compile("[*?\\[]").matcher(name);
        return glob.find() ? name.substring(0, glob.start()) + "*" : name;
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
            if (!Character.isDigit(r.group(2).charAt(0))) return Matcher.quoteReplacement(in.apply(all));
            String[] each = all.isEmpty() ? new String[0] : all.split(" ");
            int i = Integer.parseInt(r.group(2));
            return Matcher.quoteReplacement(in.apply(i < each.length ? each[i] : ""));
        });
        Matcher m = VAR_REF.matcher(word);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            String value = vars.containsKey(name) ? vars.get(name) : SAFE_ENV.contains(name) ? System.getenv(name) : null;
            if (("${" + name + "}").equals(value)) value = null; // a name the guard does not follow stays as typed
            m.appendReplacement(sb, Matcher.quoteReplacement(value == null ? m.group() : in.apply(value)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // echo and printf open no file: of their words only a file their output goes to can be a path
    private static List<String> opened(List<String> words) {
        int first = 0;
        while (first < words.size() && KEYWORDS.contains(words.get(first))) first++;
        if (first == words.size() || !Set.of("echo", "printf").contains(words.get(first))) return words;
        List<String> targets = new ArrayList<>();
        for (int i = first; i + 1 < words.size(); i++) if (words.get(i).matches("[0-9]?>>?|&>")) targets.add(words.get(i + 1));
        return targets;
    }

    private Decision unresolved(List<String> words) {
        for (String word : words) {
            if (ASSIGNMENT.matcher(word).matches() || ARRAY_WORD.matcher(word).matches()) continue;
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

    static String expandHome(String word) {
        return word.startsWith("~") ? System.getProperty("user.home") + word.substring(1) : word;
    }

    static String baseName(String cmd) {
        String n = cmd.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        for (String ext : List.of(".exe", ".bat", ".ps1")) if (n.endsWith(ext) && !n.equals("gradlew.bat")) n = n.substring(0, n.length() - ext.length());
        if (n.endsWith(".cmd") && !n.equals("mvnw.cmd")) n = n.substring(0, n.length() - 4);
        return n;
    }
}
