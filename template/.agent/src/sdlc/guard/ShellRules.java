package sdlc.guard;

import java.nio.file.Files;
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
import sdlc.util.BashReading;
import sdlc.util.ShellWords;

public final class ShellRules {
    static final Set<String> COPIERS = Set.of("cp", "copy", "copy-item", "cpi", "xcopy", "robocopy");
    static final Pattern BUILD_OUTPUT = Pattern.compile("^(.*/)?(target|build|out|dist|coverage|node_modules|\\.next)(/.*)?$");
    static final Pattern ASSIGNMENT = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)=(.*)$", Pattern.DOTALL);

    private static final Set<String> WRAPPERS = Set.of("env", "command", "exec", "time", "nohup", "nice", "builtin", "xargs",
            "timeout", "stdbuf", "unbuffer", "faketty", "setsid", "ionice", "chrt", "taskset", "strace", "ltrace", "busybox", "toybox", "setpriv", "prlimit", "unshare",
            "runuser", "nsenter", "firejail", "cgexec", "numactl", "chronic", "ifne", "catchsegv", "valgrind", "faketime", "fakeroot", "proot",
            "systemd-run", "pkexec", "chpst", "softlimit", "envdir", "setuidgid", "with-contenv");
    // GNU tools installed with a g before the name (gcp, gsed on macOS) are the tools themselves
    private static final Set<String> GNU_NAMES = Set.of("cp", "mv", "ln", "install", "rm", "rmdir", "mkdir", "tee", "touch", "chmod", "chown", "truncate", "shred",
            "unlink", "sed", "find", "xargs", "patch", "tar", "env", "timeout", "nice", "nohup", "stdbuf", "dd");
    // timeout <duration>, taskset <mask>, chrt <priority>: one word of their own stands before the command
    private static final Set<String> WITH_A_VALUE = Set.of("timeout", "taskset", "chrt");
    private static final Pattern KIT_WORD = Pattern.compile("(?i)((^|.*/)(sdlc\\.java|\\.agent/bin/sdlc|\\.agent/bin/sdlc\\.cmd)|sdlc\\.main|sdlc)$");
    private static final Set<String> NETWORK = Set.of("curl", "wget", "invoke-webrequest", "iwr", "invoke-restmethod", "irm", "nc", "ncat", "netcat", "scp", "sftp", "ftp", "ssh", "rsync", "telnet");
    private static final Set<String> SYSTEM = Set.of("sudo", "su", "doas", "runas", "shutdown", "reboot", "mkfs", "dd", "format", "diskpart", "chown", "setx", "reg");
    private static final Set<String> INFRASTRUCTURE = Set.of("docker", "podman", "kubectl", "helm", "terraform");
    private static final Pattern SECRET_VAR = Pattern.compile("\\$(\\{)?(env:)?[A-Za-z0-9_]*(TOKEN|SECRET|PASSWORD|PASSWD|PASSPHRASE|API_KEY|APIKEY|CREDENTIAL)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PIPE_TO_SHELL = Pattern.compile("(?i)\\b(curl|wget|iwr|irm|invoke-webrequest|invoke-restmethod)\\b[^;&]*\\|\\s*(sudo\\s+)?(bash|sh|zsh|dash|ksh|python3?|node|perl|ruby|pwsh|powershell|iex|invoke-expression)\\b");
    private static final Pattern VAR_REF = Pattern.compile("\\$\\{?([A-Za-z_][A-Za-z0-9_]*)\\}?");
    // $name and ${name}: ${a[@]}, ${x:-y} and the like are no plain variable
    private static final Pattern PLAIN_VAR = Pattern.compile("\\$(?:\\{([A-Za-z_][A-Za-z0-9_]*)\\}|([A-Za-z_][A-Za-z0-9_]*))");
    private static final Set<String> SAFE_ENV = Set.of("HOME", "USER", "TMPDIR", "TMP", "TEMP", "USERPROFILE");
    // The folder the shell is in ($PWD, $(pwd), `pwd`, ~+) and the repository's root, at the start of a word
    private static final Pattern HERE = Pattern.compile("^(\\$\\{PWD\\}|\\$PWD|\\$\\(\\s*pwd(\\s+-[LP])?\\s*\\)|`\\s*pwd(\\s+-[LP])?\\s*`|~\\+)(?=/|$)");
    private static final Pattern TOP = Pattern.compile("^(\\$\\(\\s*git\\s+rev-parse\\s+--show-toplevel\\s*\\)|`\\s*git\\s+rev-parse\\s+--show-toplevel\\s*`)(?=/|$)");
    private static final int MAX_ROUNDS = 64;
    private static final Pattern FD_FOLDER = Pattern.compile("/dev/+fd/+[^/\\s'\"]+/+[^\\s'\"]|/proc/+[^/\\s'\"]+/+fd/+[^/\\s'\"]+/+[^\\s'\"]");
    private static final Pattern FD_PATH = Pattern.compile("/dev/+fd/|/proc/+[^/\\s'\"]+/+fd/|/dev/+std(out|err|in)");
    private static final Pattern FD_OPEN = Pattern.compile("([0-9]|\\{[A-Za-z_][A-Za-z0-9_]*\\})<");
    // a < with no number opens descriptor 0 (not <<, <<<, <( or <&): then /dev/stdin, /dev/fd/0 and /proc/.../fd/0 are that file
    private static final Pattern STDIN_OPEN = Pattern.compile("(^|[^<0-9}])<(?![<(&])");
    private static final Pattern STDIN_PATH = Pattern.compile("/dev/+stdin|/dev/+fd/+0+(?![0-9])|/proc/+[^/\\s'\"]+/+fd/+0+(?![0-9])");
    // the value a round gives a name the line may leave as it was: the guard reads it as if the line had not set it
    private static final String UNCHANGED = "\u0000unchanged";
    // the names the shell sets itself, as it runs: never surely what a NAME=value word set
    private static final Set<String> SHELL_SET = Set.of("PWD", "OLDPWD", "REPLY", "OPTARG", "OPTIND", "MAPFILE", "COPROC", "BASH_REMATCH", "DIRSTACK",
            "PIPESTATUS", "RANDOM", "SRANDOM", "SECONDS", "LINENO", "EPOCHSECONDS", "EPOCHREALTIME", "BASHPID", "BASH_COMMAND", "FUNCNAME", "HISTCMD",
            "COLUMNS", "LINES", "_");
    private static final Set<String> TEXT_SINKS = Set.of("cat", "tee", "read", "mapfile", "readarray", "grep", "head", "tail", "wc", "sort", "uniq", "diff", "git", "gh",
            "apply_patch", "echo", "printf", "base64", "tr", "cut", "column", "less", "more", "true", ":");
    private static final Set<String> SETTERS = Set.of("read", "mapfile", "readarray", "unset", "export", "declare", "typeset", "local", "readonly", "printf");
    private static final String SETTINGS = "(HOME|XDG_[A-Z_]+|ZDOTDIR|OLDPWD|DIRSTACK|GLOBIGNORE)";
    private static final Pattern SETTING_NAME = Pattern.compile("^(-v)?" + SETTINGS + "$");
    private static final Pattern SETTING_WORD = Pattern.compile("^" + SETTINGS + "(\\[.*\\])?\\+?=");
    private static final Pattern SETTING_DEFAULT = Pattern.compile("\\$\\{" + SETTINGS + ":?[=]");
    private static final Pattern GIT_SETTING = Pattern.compile("(?i)GIT_(ICASE|GLOB|NOGLOB|LITERAL)_PATHSPECS|core\\.ignorecase");
    private static final Set<String> CD_WORDS = Set.of("cd", "pushd");
    private static final Pattern BLANKS = Pattern.compile("[ \\t\\n]+");
    private static final Pattern MKTEMP = Pattern.compile("^(\\$\\(\\s*mktemp(\\s+-[dqtu]+)*\\s*\\)|`\\s*mktemp(\\s+-[dqtu]+)*\\s*`)$");
    private static final Pattern LISTING = Pattern.compile("^(?:\\$\\(\\s*(git\\s+[^()`$]*)\\)|`\\s*(git\\s+[^()`$]*)`)$");
    private static final String NAME = "[A-Za-z_][A-Za-z0-9_]*";
    // the other ways a word sets a name: -vNAME (printf), NAME+=, NAME[i]=, NAME++, ${NAME:=x}, ${NAME=x}
    private static final Pattern SETS = Pattern.compile("^-v(" + NAME + ")$|^(" + NAME + ")(?:\\[|\\+=|\\+\\+|--|[-*/%&|^]=)|\\$\\{(" + NAME + "):?=");
    // words of the shell's grammar that stand before a command: if rm x; then rm y; fi runs both (function f and coproc NAME take
    // a name before the body)
    private static final Set<String> RESERVED = Set.of("if", "then", "elif", "else", "while", "until", "do", "{", "!", "coproc");
    private static final Set<String> LOOPS = Set.of("do", "while", "until");
    private static final Set<String> DECLARERS = Set.of("export", "declare", "local", "readonly", "typeset");
    private static final Set<String> PREDICTABLE = Set.of("date", "pwd", "whoami", "hostname", "uname", "nproc", "id", "mktemp", "basename", "dirname",
            "which", "lsof", "pgrep", "pidof", "wc", "expr", "seq", "true");
    private static final Set<String> PREDICTABLE_GIT = Set.of("rev-parse", "merge-base", "describe", "symbolic-ref", "branch", "rev-list", "diff", "ls-files");

    private final Guard g;
    private final EnvRules env;
    private final CdRules cd;
    private final GitMoves moves;
    private final BuildRules build;
    private final RunRules run;
    private final WriteRules write;
    private final FindRules find;
    private final NameRules names;
    private final List<ShellRule> rules;
    private int depth;
    private boolean naming = true;
    // the words of the line being read whose *, ? or [ bash leaves unquoted, and whether such words are being filled in now
    private Set<String> globs = Set.of();
    private boolean filling, caseLine;
    private Map<List<String>, Decision> seen;
    private static final int MAX_NESTING = 12;

    ShellRules(Guard g) {
        this.g = g;
        this.env = new EnvRules(g);
        this.cd = new CdRules(g);
        this.names = new NameRules(g);
        this.moves = new GitMoves(g, names);
        this.build = new BuildRules(g);
        this.run = new RunRules(g, this, build);
        this.write = new WriteRules(g);
        this.find = new FindRules(g, this, write);
        ReadRules read = new ReadRules(g);
        this.rules = List.of(
                env::powershellAssignment,
                this::secretsAndToolCopy,
                this::forAPerson,
                this::ownTool,
                read::wholeFolder,
                cd::check,
                this::nested,
                this::find,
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

    public Decision check(String line) {
        depth++;
        try {
            if (depth > MAX_NESTING) return Decision.deny("the command nests commands more than " + MAX_NESTING + " levels deep ($(...), sh -c, eval); the guard cannot check that. Write it in plain steps.");
            return line(line);
        } finally {
            if (--depth == 0) g.folders.forgetLine();
        }
    }

    private Decision line(String line) {
        Set<String> outer = globs;
        boolean outerCase = caseLine;
        try {
            return lineRead(line);
        } finally {
            globs = outer;
            caseLine = outerCase;
        }
    }

    private Decision lineRead(String line) {
        if (line.toUpperCase(Locale.ROOT).contains(Markers.APPROVAL_WORD)) return Decision.deny("approvals are posted by a human in Jira, never by an agent.");
        if (SECRET_VAR.matcher(line).find()) return Decision.deny("the command reads a secret from an environment variable.");
        if (PIPE_TO_SHELL.matcher(line).find()) return Decision.deny("downloaded code is piped straight into an interpreter; it cannot be checked.");
        List<List<String>> commands = ShellWords.commands(line);
        // bash skips comments and the text of here-documents, and reads the quotes of $(...) inside "..." on their own: a quote
        // there no longer hides the lines after it. Each reading is checked, so each only ever adds to what is refused; the name
        // rule reads the commands as bash reads them, as text that runs nothing names no file.
        BashReading.Result bash = BashReading.read(line);
        globs = bash.globs();
        // the patterns of a case statement (*) a|b) ...) read as commands of one word: bash fills none of them in
        caseLine = bash.commands().stream().anyMatch(c -> !c.isEmpty() && c.get(0).equals("case"));
        boolean naming = this.naming;
        Decision result;
        try {
            this.naming = naming && bash.unsure() == null && bash.commands().equals(commands);
            result = commands(commands, ShellWords.links(line, false));
            if (result.denied()) return result;
            if (line.indexOf('\\') >= 0) { // sh/bash read local.e\nv as local.env; cmd and PowerShell keep the backslash: check both
                List<List<String>> posix = ShellWords.commands(line, true);
                if (!posix.equals(commands)) {
                    this.naming = naming && bash.unsure() == null && bash.commands().equals(posix);
                    Decision d = commands(posix, ShellWords.links(line, true));
                    if (d.denied()) return d;
                    result = result.strictest(d);
                }
            }
            if (bash.unsure() != null) return Decision.deny(bash.unsure());
            this.naming = naming;
            if (!bash.commands().equals(commands)) {
                Decision d = commands(bash.commands(), bash.links());
                if (d.denied()) return d;
                result = result.strictest(d);
            }
        } finally {
            this.naming = naming;
        }
        if (naming) result = result.strictest(fedText(bash.fed()));
        for (String nested : ShellWords.substitutions(line)) {
            Decision d = check(nested);
            if (d.denied()) return d;
            result = result.strictest(d);
        }
        result = result.strictest(deferred(line, commands)).strictest(deferred(line, bash.commands()));
        Set<String> live = new java.util.LinkedHashSet<>(ShellWords.liveSubstitutions(line));
        bash.substitutions().forEach(s -> live.add(ShellWords.stripLiteralHeredocs(s)));
        for (String sub : live) {
            if (!predictable(sub)) {
                result = result.strictest(Decision.ask("the output of `" + brief(sub) + "` becomes part of the command, and the guard cannot see it. "
                        + "Approve only if it cannot name a credential or guardrail file."));
            }
        }
        List<List<String>> both = new ArrayList<>(commands);
        both.addAll(bash.commands());
        return result.strictest(descriptors(line)).strictest(Arithmetic.check(line, both));
    }

    // /dev/fd/N, /proc/self/fd/N, /dev/stdout and /dev/stderr name what descriptor N holds: the terminal or a pipe, unless the line
    // opens it on a file or folder (exec 3<.git, cmd 3<dir, exec 1<AGENTS.md), which the guard does not follow. A name below one
    // (/dev/fd/3/hooks/pre-commit) is a file in the folder it holds, and needs a person; so does one of these names on a line that
    // opens a descriptor (N<), and /dev/stdin, /dev/fd/0 or /proc/.../fd/0 on a line with a plain < (cat R < AGENTS.md > /dev/stdin
    // rewrites AGENTS.md).
    private static Decision descriptors(String line) {
        if (FD_FOLDER.matcher(line).find()) {
            return Decision.ask("the line names a file below /dev/fd/N or /proc/.../fd/N, in the folder a descriptor holds, which the guard does not follow. "
                    + "Name the file by its path.");
        }
        if (FD_PATH.matcher(line).find() && FD_OPEN.matcher(line).find() || STDIN_PATH.matcher(line).find() && STDIN_OPEN.matcher(line).find()) {
            return Decision.ask("the line opens a descriptor (N<, or < for /dev/stdin) and names /dev/fd, /dev/stdout or /dev/stderr, which may then be a file the guard does not "
                    + "follow. Name the file by its path.");
        }
        return Decision.allow();
    }

    // Code that runs later than it is read: a function's body runs where the function is called, a trap's action where the signal
    // comes (at EXIT, before each command for DEBUG). The guard reads it once, in the folder the line is in where it stands, so a
    // line that also changes folder (cd, pushd, popd: anywhere, in the body or the action too) needs a person. A function named
    // as a command (a builtin, a program on the path: mktemp, pwd, cp) runs in that command's place, where the guard reads the command.
    private static final Set<String> BUILTINS = Set.of("cd", "pwd", "echo", "printf", "read", "source", ".", "test", "[", "export", "set", "unset", "trap", "eval",
            "exec", "command", "builtin", "type", "hash", "alias", "unalias", "let", "local", "declare", "typeset", "readonly", "shift", "getopts", "wait", "kill",
            "true", "false", "umask", "ulimit", "pushd", "popd", "dirs", "history", "fc", "jobs", "bg", "fg", "times", "enable", "help", "mapfile", "readarray",
            "caller", "compgen", "complete", "shopt", "disown", "exit", "return", "break", "continue");
    private static final Set<String> FOLDER_CHANGES = Set.of("cd", "pushd", "popd");

    private Decision deferred(String line, List<List<String>> commands) {
        List<String> functions = new ArrayList<>();
        boolean trapAction = false, moves = false;
        for (int k = 0; k < commands.size(); k++) {
            List<String> c = commands.get(k);
            if (c.isEmpty()) continue;
            int at = 0;
            while (at < c.size() && (KEYWORDS.contains(c.get(at)) || RESERVED.contains(c.get(at)) || ASSIGNMENT.matcher(c.get(at)).matches() || c.get(at).equals("builtin") || c.get(at).equals("command"))) at++;
            if (at >= c.size()) continue;
            String w = c.get(at);
            if (FOLDER_CHANGES.contains(baseName(w))) moves = true;
            if (w.equals("function") && at + 1 < c.size()) functions.add(c.get(at + 1).replaceFirst("\\(\\)$", ""));
            // NAME() takes any compound command for its body ({ }, ( ), if, for, while, case, (( )), [[ ]]), on the same line or the next;
            // the words read it as a command of the one word NAME, so that word with "()" after it on the line is a definition
            else if (c.size() == at + 1 && Pattern.compile("(^|[^A-Za-z0-9_$.:-])" + Pattern.quote(w) + "\\s*\\(\\s*\\)").matcher(line).find()) functions.add(w);
            if (w.equals("trap")) {
                List<String> args = c.subList(at + 1, c.size());
                int i = 0;
                while (i < args.size() && args.get(i).startsWith("-") && !args.get(i).equals("-") && !args.get(i).equals("--")) i++;
                if (i < args.size() && args.get(i).equals("--")) i++;
                if (args.size() - i >= 2 && !args.get(i).equals("-") && !args.get(i).isBlank()) {
                    trapAction = true;
                    for (List<String> inner : ShellWords.commands(args.get(i))) {
                        if (!inner.isEmpty() && FOLDER_CHANGES.contains(baseName(inner.get(0)))) moves = true;
                    }
                }
            }
        }
        for (String f : functions) {
            if (BUILTINS.contains(f) || onPath(f)) {
                return Decision.ask("the line defines a function `" + sdlc.util.SafeOut.oneLine(f) + "`, which runs in place of the command of that name, where the guard "
                        + "reads that command. Give the function another name.");
            }
        }
        if ((trapAction || !functions.isEmpty()) && moves) {
            return Decision.ask("the line defines " + (functions.isEmpty() ? "a trap's action" : "a function") + " and changes folder (cd, pushd, popd): the guard reads "
                    + "that code once, where it stands, but it runs later, perhaps in another folder, where its names may be other files. Run the commands plainly.");
        }
        return null;
    }

    private static boolean onPath(String name) {
        if (!name.matches("^[A-Za-z0-9_.+-]+$")) return false;
        String path = sdlc.core.Trusted.env.apply("PATH");
        if (path == null) return false;
        for (String dir : path.split(java.io.File.pathSeparator)) {
            if (dir.isEmpty()) continue;
            try {
                if (java.nio.file.Files.isExecutable(java.nio.file.Path.of(dir, name))) return true;
            } catch (RuntimeException e) {
                return true;
            }
        }
        return false;
    }

    // The text of a here-document that a program may read as code (sh, python, sqlite3, ...: any but those that only show or keep
    // text, and none of the commands it is piped into) is read by the name rule, line by line.
    private Decision fedText(List<BashReading.Fed> fed) {
        for (BashReading.Fed f : fed) {
            List<List<String>> reading = new ArrayList<>(List.of(f.command()));
            reading.addAll(f.then());
            if (reading.stream().allMatch(this::sink)) continue;
            for (String text : f.text().split("\n")) {
                if (names.mentions(text, false)) {
                    String who = f.command().isEmpty() ? "a command" : "`" + brief(f.command().get(0)) + "`";
                    return Decision.ask(who + " reads a here-document a program may run as code, and its text names `" + brief(text) + "`, which is or looks like a guardrail file. "
                            + "Approve only if it changes no guardrail file.");
                }
            }
        }
        return null;
    }

    private boolean sink(List<String> c) {
        int at = 0;
        while (at < c.size() && (RESERVED.contains(c.get(at)) || ASSIGNMENT.matcher(c.get(at)).matches())) at++;
        return at < c.size() && TEXT_SINKS.contains(baseName(c.get(at)));
    }

    // A name the line sets more than one way (a for loop's words, NAME=value twice, in a function's body) is checked once with
    // each value: the line is read once for each way to set its names together.
    private Decision commands(List<List<String>> commands, List<ShellWords.Link> links) {
        Map<String, String> vars = assignments(commands);
        Decision result = settings(commands);
        List<Map<String, String>> settled = settled(commands, links);
        for (Map<String, String> round : rounds(commands, vars, settled)) {
            Map<String, String> set = new HashMap<>(vars);
            set.putAll(round);
            Decision d = commands(commands, links, set, settled);
            if (d.denied()) return d;
            result = result.strictest(d);
        }
        return result;
    }

    // Each way to set the names: each word of a for loop and each NAME=value word anywhere in the line. A name the line sets
    // another way (read NAME, printf -v NAME, NAME+=, NAME[i]=, ${NAME:=x}, unset NAME, a loop over words the guard cannot read
    // or over the arguments) has no value the guard knows (null), so what it names needs a person; so has every name that takes
    // more than one value when there are more than MAX_ROUNDS ways.
    // A NAME=value word that may not set NAME in the shell that runs the rest (a word a command is given, `echo PWD=/tmp`, `: HOME=/tmp`;
    // one that sets it for one command, `PWD=/tmp true`; one in a subshell, a pipe, a function, a branch or a loop; one after
    // && or ||) leaves the name as it was too: the line is also read with the name unchanged (UNCHANGED). A name is only taken
    // as set when the first word of the line that names it sets it, alone in its command, in this shell, and the command runs.
    private List<Map<String, String>> rounds(List<List<String>> commands, Map<String, String> vars, List<Map<String, String>> settled) {
        Map<String, java.util.Set<String>> choices = new java.util.LinkedHashMap<>();
        java.util.Set<String> unknown = new java.util.HashSet<>(), assigned = new java.util.HashSet<>();
        for (List<String> line : commands) {
            int at = 0;
            while (at < line.size() && RESERVED.contains(line.get(at))) at++;
            List<String> c = line.subList(at, line.size());
            if (c.size() >= 2 && (c.get(0).equals("for") || c.get(0).equals("select")) && c.get(1).matches(NAME)) {
                List<String> values = c.size() > 2 && c.get(2).equals("in") ? c.subList(3, c.size()).stream().map(w -> known(substitute(w, vars))).toList() : List.of();
                if (values.size() == 1 && listing(values.get(0)) != null) values = listing(values.get(0));
                if (values.isEmpty() || values.stream().anyMatch(ShellRules::filledIn)) unknown.add(c.get(1));
                else choices.computeIfAbsent(c.get(1), k -> new java.util.LinkedHashSet<>()).addAll(values);
                continue;
            }
            boolean declares = !c.isEmpty() && DECLARERS.contains(c.get(0)) && c.stream().noneMatch(w -> w.startsWith("-"));
            for (String w : c) {
                Matcher m = ASSIGNMENT.matcher(w);
                if (m.matches()) {
                    choices.computeIfAbsent(m.group(1), k -> new java.util.LinkedHashSet<>()).add(known(substitute(m.group(2), vars)));
                    assigned.add(m.group(1));
                }
                else if (w.matches(NAME) && !declares) unknown.add(w);
                Matcher other = SETS.matcher(w);
                while (other.find()) unknown.add(other.group(1) != null ? other.group(1) : other.group(2) != null ? other.group(2) : other.group(3));
            }
        }
        java.util.Set<String> unsure = new java.util.HashSet<>();
        for (int i = 0; i < commands.size(); i++) {
            for (String name : reads(commands.get(i))) if (!settled.get(i).containsKey(name)) unsure.add(name);
        }
        choices.forEach((name, values) -> { if (assigned.contains(name) && unsure.contains(name)) values.add(UNCHANGED); });
        List<Map<String, String>> rounds = new ArrayList<>(List.of(new HashMap<>()));
        for (String name : unknown) rounds.get(0).put(name, null);
        for (Map.Entry<String, java.util.Set<String>> e : choices.entrySet()) {
            if (unknown.contains(e.getKey())) continue;
            List<Map<String, String>> next = new ArrayList<>();
            for (Map<String, String> r : rounds) {
                for (String v : e.getValue()) {
                    Map<String, String> m = new HashMap<>(r);
                    m.put(e.getKey(), v);
                    next.add(m);
                }
            }
            rounds = next;
        }
        if (rounds.size() <= MAX_ROUNDS) return rounds;
        Map<String, String> none = new HashMap<>();
        unknown.forEach(n -> none.put(n, null));
        choices.forEach((n, v) -> { if (v.size() > 1) none.put(n, null); });
        return List.of(none);
    }

    // What a setting of the line changes in how the shell or git reads the rest, which the guard does not follow: IFS (where a value
    // is split into names), CDPATH and HOME (where cd goes), the pathspec settings of git (GIT_ICASE_PATHSPECS, core.ignorecase).
    private Decision settings(List<List<String>> commands) {
        Decision result = Decision.allow();
        List<String> all = commands.stream().flatMap(List::stream).toList();
        if (all.stream().anyMatch(w -> GIT_SETTING.matcher(w).find())) {
            result = Decision.ask("the line sets how git matches its pathspecs (GIT_ICASE_PATHSPECS, GIT_GLOB_PATHSPECS, core.ignorecase, ...), which the guard does not "
                    + "follow. Approve only if no guardrail file can match.");
        }
        boolean cds = commands.stream().anyMatch(c -> c.stream().anyMatch(w -> CD_WORDS.contains(w)));
        if (cds && all.stream().anyMatch(w -> w.contains("CDPATH"))) {
            result = result.strictest(Decision.ask("the line sets CDPATH, so the guard cannot tell where `cd` goes. Name the folder with ./, or approve only if it stays in the task."));
        }
        boolean home = all.stream().anyMatch(w -> w.startsWith("HOME=") || w.startsWith("HOME+=") || w.equals("HOME"));
        if (home && commands.stream().anyMatch(c -> !c.isEmpty() && c.stream().anyMatch(CD_WORDS::contains) && c.indexOf("cd") == c.size() - 1)) {
            result = result.strictest(Decision.ask("the line sets HOME and runs `cd` with no folder, which goes there. Name the folder."));
        }
        // HOME, XDG_CONFIG_HOME and the like set another way than NAME=value (read, printf -v, local, ${NAME:=x}); NAME=value the
        // rules for variables read
        for (List<String> line : commands) {
            int at = 0;
            while (at < line.size() && RESERVED.contains(line.get(at))) at++;
            boolean setter = at < line.size() && SETTERS.contains(line.get(at));
            for (int k = at; k < line.size(); k++) {
                String w = line.get(k);
                java.util.regex.Matcher m = SETTING_WORD.matcher(w);
                if (setter && k > at && (SETTING_NAME.matcher(w).matches() || m.find()) || SETTING_DEFAULT.matcher(w).find()) {
                    return result.strictest(Decision.ask("the line sets `" + sdlc.util.SafeOut.oneLine(brief(w)) + "`, which changes where programs read their settings and startup files "
                            + "(git's config, a shell's rc files) or where cd - goes, which the guard does not follow. Approve only if you know what is there."));
                }
            }
        }
        for (List<String> line : commands) {
            int at = 0;
            while (at < line.size() && RESERVED.contains(line.get(at))) at++;
            int first = at;
            while (first < line.size() && ASSIGNMENT.matcher(line.get(first)).matches()) first++;
            boolean reads = first > at && first < line.size() && Set.of("read", "mapfile", "readarray").contains(line.get(first));
            for (int k = at; k < line.size(); k++) {
                String w = line.get(k);
                boolean sets = w.startsWith("IFS=") || w.startsWith("IFS+=") || w.equals("IFS") || w.equals("-vIFS");
                if (sets && !(reads && k < first)) {
                    return result.strictest(Decision.ask("the line sets IFS, so the guard cannot tell where the shell splits a value into names. "
                            + "Approve only if no name can be a guardrail file."));
                }
            }
        }
        return result;
    }

    private record Kept(int level, Path cd, Path previous, List<Path> stack) {}

    private static final Set<String> OPENERS = Set.of("if", "while", "until", "for", "select", "case", "{", "function");
    private static final Set<String> CLOSERS = Set.of("fi", "done", "esac", "}");
    private static final Set<String> KEYWORDS = Set.of("fi", "done", "esac", "}", "then", "else", "do", "{", "!");

    private Decision commands(List<List<String>> commands, List<ShellWords.Link> links, Map<String, String> round, List<Map<String, String>> settled) {
        Decision result = Decision.allow();
        Path lineStart = g.folders.cd();
        // a nested line (sh -c) runs in a shell of its own: its cd, pushd and popd leave this one's as they were
        Path previous = g.folders.previous();
        List<Path> stack = new ArrayList<>(g.folders.stack());
        if (depth == 1) {
            g.folders.written().clear();
            g.folders.forgetGit();
        }
        // a loop runs its commands again: the second time round, a patch an earlier command wrote may be the one applied
        List<List<String>> runs = new ArrayList<>(commands);
        List<ShellWords.Link> at = links != null && links.size() == commands.size() ? new ArrayList<>(links) : null;
        if (commands.stream().anyMatch(c -> !c.isEmpty() && LOOPS.contains(c.get(0)))) {
            runs.addAll(commands);
            if (at != null) at.addAll(links);
        }
        // Where the shell is, as it runs the commands: a cd in ( ) or $(...) holds until the ) closes; one in a pipe or run in the
        // background (|, &) changes nothing here; one that may not run (in if, while, a { } group or a function, after && or ||) or
        // may fail (no such folder now, or one an earlier command of the line writes) holds for the commands joined to it by &&,
        // and a command after those needs a person, as the guard cannot tell in which folder it runs.
        java.util.ArrayDeque<Kept> groups = new java.util.ArrayDeque<>();
        int level = 0, compound = 0, unsureAt = -1;
        boolean chained = false;
        String unsureCd = null;
        try {
            for (int k = 0; k < runs.size(); k++) {
                List<String> raw = runs.get(k);
                ShellWords.Link link = at == null ? new ShellWords.Link(0, ";", false) : at.get(k);
                // what joins this command to the one before it at its own level or above: the commands of a $(...) in between run inside
                // the command they stand in
                String before = "";
                if (at != null) {
                    for (int j = k - 1; j >= 0; j--) {
                        if (at.get(j).level() <= link.level()) {
                            before = at.get(j).after();
                            break;
                        }
                    }
                }
                while (!groups.isEmpty() && (groups.peek().level() > link.level() || groups.peek().level() == link.level() && link.opens())) {
                    Kept kept = groups.pop();
                    g.folders.returnTo(kept.cd());
                    g.folders.restoreCds(kept.previous(), kept.stack());
                    if (unsureAt > groups.size()) unsureAt = -1;
                }
                if (link.level() > level || link.opens() && link.level() > 0) {
                    groups.push(new Kept(link.level(), g.folders.cd(), g.folders.previous(), new ArrayList<>(g.folders.stack())));
                }
                level = link.level();
                String first = raw.isEmpty() ? "" : raw.get(0);
                if (OPENERS.contains(first)) compound++;
                chained = chained && before.equals("&&");
                // read as bash reads the line: the other readings split $(...) apart and lose what joins the commands
                if (naming && unsureAt >= 0 && !chained && unsureAt <= groups.size() && !raw.stream().allMatch(KEYWORDS::contains)) {
                    result = result.strictest(Decision.ask("`" + sdlc.util.SafeOut.oneLine(brief(unsureCd)) + "` may not run or may fail, so the guard cannot tell in which "
                            + "folder the commands after it run. Join them to the cd with &&, or name their paths from the repository root."));
                    unsureAt = -1;
                }
                Map<String, String> vars = seen(round, settled, k % commands.size());
                List<String> words = raw.stream().map(w -> known(substitute(home(w, vars), vars))).toList();
                Decision d = command(words);
                if (d.denied()) return d;
                result = result.strictest(d).strictest(unresolved(words));
                // a value the shell fills in unquoted is split at blanks: the words are checked that way too
                List<String> split = new ArrayList<>();
                for (int i = 0; i < words.size(); i++) {
                    String w = words.get(i);
                    if (w.equals(raw.get(i)) || !BLANKS.matcher(w).find() || ASSIGNMENT.matcher(w).matches()) split.add(w);
                    else for (String piece : BLANKS.split(w.strip())) if (!piece.isEmpty()) split.add(piece);
                }
                if (!split.equals(words)) {
                    d = command(split);
                    if (d.denied()) return d;
                    result = result.strictest(d).strictest(unresolved(split));
                }
                if (cd.isCd(words)) {
                    boolean apart = link.after().equals("|") || link.after().equals("&") || before.equals("|");
                    String next = k + 1 < runs.size() && !runs.get(k + 1).isEmpty() ? runs.get(k + 1).get(0) : "";
                    boolean exits = link.after().equals("||") && (next.equals("exit") || next.equals("return"));
                    boolean unsure = at == null || compound > 0 || before.equals("&&") || before.equals("||") || !exits && !cd.certain(words);
                    if (!apart) {
                        if (unsure) {
                            unsureAt = groups.size();
                            unsureCd = String.join(" ", words);
                            chained = true;
                        }
                        cd.follow(words, lineStart);
                    }
                } else {
                    cd.follow(words, lineStart);
                }
                if (CLOSERS.contains(first) && compound > 0) compound--;
                g.folders.commandDone();
            }
        } finally {
            g.folders.returnTo(lineStart);
            g.folders.restoreCds(previous, stack);
        }
        return result;
    }

    private static final Pattern INPUT = Pattern.compile("^[0-9]*<(<<|&|>)?$");

    // `< FILE` and `<<< TEXT` are no words of the command: bash opens FILE for it to read, and feeds it TEXT. Read as words they
    // would pass for its operands (git checkout -f </dev/null is no checkout of a path). They are taken out before any rule reads
    // the command; FILE is checked as `cat FILE` is, and TEXT as the text of a here-document is.
    Decision command(List<String> given) {
        // bash fills in an unquoted pattern with the names of the files that match it, in its own folder (/usr/bin/g?t is git,
        // -dele[t]e beside a file named -delete is -delete): the command is checked with those names too
        Decision filled = null;
        if (!filling && !globs.isEmpty()) {
            List<String> names = filledNames(given);
            if (names == null) {
                filled = Decision.ask("a pattern of the line names more than " + MAX_FILLED + " files, which the shell fills in and the guard does not read. Name fewer files.");
            } else if (!names.equals(given)) {
                filling = true;
                try {
                    filled = command(names);
                } finally {
                    filling = false;
                }
                if (filled.denied()) return filled;
            }
        }
        Decision d = redirected(given);
        return d.denied() || filled == null ? d : d.strictest(filled);
    }

    private static final int MAX_FILLED = 1000;

    // The words with each unquoted pattern that matches files replaced by their names, sorted; a pattern that matches none
    // stays as it is. Null: more than MAX_FILLED names.
    private List<String> filledNames(List<String> words) {
        if (caseLine && words.size() == 1) return words;
        List<String> out = new ArrayList<>();
        for (String w : words) {
            List<String> names = globs.contains(w) && FileRules.isGlob(w) ? matching(w) : List.of();
            if (names == null) return null;
            if (names.isEmpty()) out.add(w);
            else out.addAll(names);
            if (out.size() > MAX_FILLED) return null;
        }
        return out;
    }

    private List<String> matching(String pattern) {
        boolean absolute = pattern.startsWith("/");
        Path start;
        try {
            Path base = g.folders.base();
            start = absolute ? base.getRoot() : base;
        } catch (RuntimeException e) {
            return List.of();
        }
        if (start == null) return List.of();
        String[] parts = pattern.split("/", -1);
        List<Map.Entry<Path, String>> at = new ArrayList<>(List.of(Map.entry(start, absolute ? "/" : "")));
        for (int k = 0; k < parts.length; k++) {
            String part = parts[k];
            boolean last = k == parts.length - 1;
            if (part.isEmpty()) {
                if (last && k > 0) at.removeIf(e -> !Files.isDirectory(e.getKey()));
                continue;
            }
            List<Map.Entry<Path, String>> next = new ArrayList<>();
            Pattern match = FileRules.isGlob(part) ? globPattern(part) : null;
            for (Map.Entry<Path, String> e : at) {
                String join = e.getValue().isEmpty() || e.getValue().endsWith("/") ? e.getValue() : e.getValue() + "/";
                if (match == null) {
                    Path p = e.getKey().resolve(part);
                    if (Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) next.add(Map.entry(p, join + part));
                    continue;
                }
                if (!Files.isDirectory(e.getKey())) continue;
                try (java.util.stream.Stream<Path> list = Files.list(e.getKey())) {
                    for (Path p : (Iterable<Path>) list::iterator) {
                        String name = String.valueOf(p.getFileName());
                        if (name.startsWith(".") && !part.startsWith(".")) continue;
                        if (match.matcher(name).matches()) next.add(Map.entry(p, join + name));
                        if (next.size() > MAX_FILLED) return null;
                    }
                } catch (java.io.IOException | RuntimeException x) {
                    // a folder the guard cannot list fills in nothing it can see
                }
            }
            at = next;
            if (at.isEmpty()) return List.of();
        }
        List<String> names = new ArrayList<>();
        for (Map.Entry<Path, String> e : at) names.add(e.getValue() + (pattern.endsWith("/") ? "/" : ""));
        java.util.Collections.sort(names);
        return names;
    }

    // A part of a pattern as bash matches it: * any run, ? one sign, [...] one of a set ([!...] and [^...] none of it)
    static Pattern globPattern(String part) {
        StringBuilder re = new StringBuilder();
        for (int k = 0; k < part.length(); k++) {
            char c = part.charAt(k);
            int close = c == '[' ? part.indexOf(']', k + 2) : -1;
            if (c == '*') {
                re.append(".*");
            } else if (c == '?') {
                re.append('.');
            } else if (c == '[' && close > 0) {
                String set = part.substring(k + 1, close);
                boolean not = set.startsWith("!") || set.startsWith("^");
                if (not) set = set.substring(1);
                re.append('[').append(not ? "^" : "").append(set.replace("\\", "\\\\").replace("[", "\\[")).append(']');
                k = close;
            } else {
                re.append(Pattern.quote(String.valueOf(c)));
            }
        }
        try {
            return Pattern.compile(re.toString(), Pattern.DOTALL);
        } catch (java.util.regex.PatternSyntaxException e) {
            return Pattern.compile(Pattern.quote(part));
        }
    }

    private Decision redirected(List<String> given) {
        List<String> raw = new ArrayList<>(), files = new ArrayList<>(), texts = new ArrayList<>();
        String stdin = null;
        for (int k = 0; k < given.size(); k++) {
            String w = given.get(k);
            if (!INPUT.matcher(w).matches()) {
                raw.add(w);
            } else if (k + 1 < given.size()) {
                String next = given.get(++k), fd = w.replaceAll("[<>&]+$", "");
                boolean input = fd.isEmpty() || fd.equals("0");
                if (w.endsWith("<>")) { // N<> FILE opens FILE to write too: the write rules read it as N> FILE
                    raw.add(fd + ">");
                    raw.add(next);
                } else if (!w.endsWith("<&")) {
                    (w.endsWith("<<<") ? texts : files).add(next);
                }
                // what the command reads (the last of these redirections wins): FILE of < FILE; none the guard sees after
                // <<<, <& (a descriptor's file) or <> (a file opened to write too)
                if (input) stdin = w.equals(fd + "<") ? next : null;
            }
        }
        if (raw.size() == given.size()) return words(raw, null);
        Decision result = raw.isEmpty() ? Decision.allow() : words(raw, stdin);
        if (result.denied()) return result;
        for (String f : files) {
            Decision d = words(List.of("cat", f), null);
            if (d.denied()) return d;
            result = result.strictest(d);
        }
        if (naming && !raw.isEmpty() && !sink(raw)) {
            for (String t : texts) {
                if (names.mentions(t, false)) return result.strictest(Decision.ask("`" + brief(raw.get(0)) + "` reads a here-string a program may run as code, and its text names `"
                        + brief(t) + "`, which is or looks like a guardrail file. Approve only if it changes no guardrail file."));
            }
        }
        return result;
    }

    private Decision words(List<String> raw, String stdin) {
        List<String> words = new ArrayList<>(raw);
        List<String> assigned = new ArrayList<>();
        Decision question = Decision.allow();
        while (!words.isEmpty()) {
            String w = words.get(0);
            if (w.equals("function") && words.size() > 2 || w.equals("coproc") && words.size() > 2 && words.get(2).equals("{")) {
                words.subList(0, 2).clear();
            } else if (RESERVED.contains(w) && words.size() > 1) {
                words.remove(0);
            } else if (w.matches("(?s)^[A-Za-z_][A-Za-z0-9_]*=.*")) {
                Decision variable = env.variable(w);
                if (variable != null && variable.denied()) return variable;
                if (variable != null) question = question.strictest(variable);
                assigned.add(words.remove(0));
            } else if (WRAPPERS.contains(baseName(w)) && words.size() > 1) {
                words = new ArrayList<>(LongOptions.complete(words));
                // a wrapper named with a path is a file like any other: one that nobody reviewed asks, whatever it is called
                Decision file = w.contains("/") || w.contains("\\") ? run.scriptFile(new ShellCommand(List.of(w), List.of(w))) : null;
                Decision forms = wrapperForms(baseName(w), words.subList(1, words.size()));
                if (forms != null && forms.denied()) return forms;
                Decision inner = wrapped(baseName(w), words.subList(1, words.size()));
                return inner.denied() ? inner : inner.strictest(question).strictest(file).strictest(forms).strictest(named(null, assigned));
            } else {
                break;
            }
        }
        if (words.isEmpty()) return question.strictest(named(null, assigned));
        Decision inFolder = gitFolder(words);
        if (inFolder != null && inFolder.denied()) return inFolder;
        question = question.strictest(inFolder);
        ShellCommand command = new ShellCommand(raw, LongOptions.complete(words), stdin);
        for (ShellRule rule : rules) {
            Decision d = rule.check(command);
            if (d != null) return d.denied() ? d : d.strictest(question).strictest(beyond(command, assigned));
        }
        return question.strictest(beyond(command, assigned));
    }

    // What the rules do not decide: the questions of the writes, the shell's own forms the guard does not follow, and the name
    // rule. A refusal among them stands.
    private Decision beyond(ShellCommand c, List<String> assigned) {
        Decision d = write.questions(c);
        if (d != null && d.denied()) return d;
        // the words after a program are read as bash reads the line: the other readings take the text of a here-document for commands
        Decision tails = naming ? tails(c) : null;
        if (tails != null && tails.denied()) return tails;
        return Decision.allow().strictest(d).strictest(shellForms(c)).strictest(run.programFiles(c)).strictest(tails).strictest(named(c, assigned));
    }

    // Programs the guard checks the commands of, which a program it does not know may run with the words after it (prlimit, a
    // launcher of the project's): each such word is read as the start of a command too.
    private static final Set<String> RUNNABLE = Set.of("git", "sh", "bash", "dash", "zsh", "ksh", "ash", "mksh", "rbash", "python", "python3", "python2", "node", "perl",
            "ruby", "php", "rm", "mv", "cp", "ln", "tee", "sed", "awk", "mawk", "gawk", "nawk", "find", "xargs", "chmod", "truncate", "dd", "install", "make", "cmake",
            "tar", "zip", "unzip", "rsync", "java", "mvn", "gradle", "npm", "npx", "env", "printenv", "patch", "touch", "mkdir", "rmdir", "unlink", "shred", "git-lfs");
    // Programs whose words are no command they run, or whose commands the rules read themselves.
    private static final Set<String> NO_TAILS = Set.of("which", "type", "whereis", "man", "help", "apropos", "info", "command", "hash", "compgen", "complete", "ls", "stat",
            "file", "mkdir", "rmdir", "touch", "cp", "mv", "rm", "ln", "chmod", "git", "gh", "find", "apt", "apt-get", "brew", "yum", "dnf", "pip", "pip3", "npm", "npx", "yarn",
            "pnpm", "mvn", "gradle", "java", "python", "python3", "node", "perl", "ruby", "php", "sh", "bash", "dash", "zsh", "ksh", "sed", "awk", "mawk", "gawk", "tar", "zip",
            "make", "cmake", "test", "[", "[[", "export", "local", "declare", "unset", "readonly", "typeset", "set", "cd", "pushd", "popd", "dirs", "for", "case", "select",
            "function", "alias", "trap", "kill", "pkill", "killall", "wait", "jobs", "fg", "bg", "exit", "return", "source", ".", "eval", "exec", "time", "docker", "podman",
            "kubectl", "ssh", "scp", "rsync", "curl", "wget", "go", "virtualenv");
    // Package managers that run a command only after a run verb (uv run, poetry run, conda run -n x, pdm run, hatch run): the words
    // before it are options and their values (uv venv --python python3, poetry env use python3, go env).
    private static final Set<String> RUN_VERB = Set.of("uv", "poetry", "pdm", "conda", "mamba", "micromamba", "hatch", "pipenv", "rye", "pixi");

    private Decision tails(ShellCommand c) {
        if (NO_TAILS.contains(c.name()) || TEXT_SINKS.contains(c.name()) || WRAPPERS.contains(c.name())) return null;
        List<String> words = c.words();
        Decision result = null;
        int from = 1;
        if (RUN_VERB.contains(c.name())) {
            from = -1;
            for (int k = 1; k < words.size() && from < 0; k++) if (Set.of("run", "exec", "x").contains(words.get(k))) from = k + 1;
            if (from < 0) return null;
        }
        for (int k = from; k < words.size(); k++) {
            if (!RUNNABLE.contains(baseName(words.get(k)))) continue;
            Decision d = command(words.subList(k, words.size()));
            if (d.denied()) return d;
            result = d.strictest(result);
        }
        return result;
    }

    private Decision named(ShellCommand c, List<String> assigned) {
        return naming ? names.check(c, assigned) : null;
    }

    // Forms that change what later words mean, which the guard does not follow: aliases, a name that refers to another
    // (declare -n), a makefile read from the input.
    private static Decision shellForms(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        if (name.equals("alias") && !args.isEmpty() || name.equals("shopt") && args.contains("expand_aliases")) {
            return Decision.ask("the line defines or turns on aliases, which the guard does not expand. Write the commands out.");
        }
        if (name.equals("shopt") && args.stream().anyMatch(a -> a.startsWith("-") && (a.contains("s") || a.contains("u")))) {
            return Decision.ask("`shopt` changes how the shell matches patterns or reads names (extglob, nocaseglob, globstar, cdable_vars, ...), which the guard does "
                    + "not follow. Approve only if no guardrail file can match.");
        }
        // NAME[i]=value sets NAME as NAME=value does (PATH[0]=x sets PATH) and BASH_ALIASES[x], BASH_CMDS[x] make a command name run
        // another program; the guard reads such a word as a command name. A plain array of the line's own (files[0]=x) is free.
        Decision element = element(c.cmd(), args.isEmpty());
        if (element != null) return element;
        if (Set.of("declare", "typeset", "local", "export", "readonly", "read", "mapfile", "readarray").contains(name)) {
            for (String a : args) {
                Decision d = a.startsWith("-") ? null : element(a, true);
                if (d == null && !a.startsWith("-") && a.matches("^BASH_(ALIASES|CMDS)([=+\\[].*)?$")) d = element(a + "[x]=", false);
                if (d != null) return d;
            }
        }
        // read, mapfile, printf -v, getopts and let set the variables they name without NAME=value, which the rules for variables
        // read: PATH, BASH_CMDS, LD_PRELOAD and their kin set that way change what later commands run. A name of the line's own is
        // free.
        for (String set : setNames(name, args)) {
            String base = set.replaceFirst("\\[.*$", "");
            if (ownName(base)) continue;
            return Decision.ask("`" + name + "` sets `" + sdlc.util.SafeOut.oneLine(base) + "`, a variable the shell or a program reads, in a form the guard does not "
                    + "follow. Set it plainly (NAME=value), or use a name of your own.");
        }
        // set -k reads NAME=value after a command's name as its environment, which the guard reads as arguments
        if (name.equals("set") && (args.stream().anyMatch(a -> a.matches("^-[A-Za-z]*k[A-Za-z]*$")) || args.contains("keyword"))) {
            return Decision.ask("`set -k` makes NAME=value words after a command's name its environment, which the guard does not follow. Set them before the command.");
        }
        // hash -p PATH NAME makes NAME run PATH for the rest of the line, as an alias would; -r, -d, -t and -l only clear or show
        // the table. A word the shell fills in may be -p, so it fails closed.
        if (name.equals("enable") && args.stream().anyMatch(a -> a.startsWith("-") && !a.startsWith("--") && a.contains("f"))) {
            return Decision.ask("`enable -f` loads a shared library into the shell, which runs its code. Approve only if you know the library.");
        }
        if (name.equals("hash")) {
            boolean ends = false;
            for (String a : args) {
                if (!ends && a.equals("--")) { ends = true; continue; }
                if (!ends && a.startsWith("-") && !a.substring(1).matches("[rdtl]+") || a.contains("$") || a.contains("`")) {
                    return Decision.ask("`hash " + sdlc.util.SafeOut.oneLine(a) + "` may make a command name run another program, which the guard does not follow. "
                            + "Run the program by its own name.");
                }
            }
        }
        if (Set.of("declare", "typeset", "local").contains(name) && args.stream().anyMatch(a -> a.startsWith("-") && !a.startsWith("--") && a.contains("n"))) {
            return Decision.ask("`" + name + " -n` makes a name stand for another, which the guard does not follow. Use the name itself.");
        }
        if (Set.of("make", "gmake", "bmake").contains(name)) {
            if (args.stream().anyMatch(a -> a.equals("-E") || a.startsWith("--eval") || a.matches("^-[A-Za-z]*E.*$") && !a.startsWith("--"))) {
                return Decision.ask("`" + name + " --eval` reads makefile text from the line, whose recipes run commands the guard does not read. Write the makefile.");
            }
            for (int k = 0; k < args.size(); k++) {
                String a = args.get(k);
                String file = a.equals("-f") || a.equals("--file") || a.equals("--makefile") ? (k + 1 < args.size() ? args.get(k + 1) : "")
                        : a.startsWith("--file=") || a.startsWith("--makefile=") ? a.substring(a.indexOf('=') + 1) : a.startsWith("-f") ? a.substring(2) : null;
                if (file != null && (file.equals("-") || file.startsWith("/dev/") || file.startsWith("/proc/"))) {
                    return Decision.ask("`" + name + "` reads its makefile from the input, which the guard cannot see. Approve only if you know what is piped in.");
                }
            }
        }
        return null;
    }

    // The names read, mapfile, readarray, printf -v, getopts and let set.
    static List<String> setNames(String name, List<String> args) {
        List<String> out = new ArrayList<>();
        String var = "[A-Za-z_][A-Za-z0-9_]*(\\[.*\\])?";
        switch (name) {
            case "read", "mapfile", "readarray" -> {
                Set<Character> valued = name.equals("read") ? Set.of('d', 'i', 'n', 'N', 'p', 't', 'u') : Set.of('d', 'n', 'O', 's', 'u', 'C', 'c');
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    if (a.equals("--")) {
                        args.subList(k + 1, args.size()).stream().filter(w -> w.matches(var)).forEach(out::add);
                        break;
                    }
                    if (a.startsWith("-") && a.length() > 1) {
                        for (int p = 1; p < a.length(); p++) {
                            char ch = a.charAt(p);
                            if (ch == 'a' && name.equals("read")) {
                                String v = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                                if (v.matches(var)) out.add(v);
                                break;
                            }
                            if (valued.contains(ch)) {
                                if (p + 1 == a.length()) k++;
                                break;
                            }
                        }
                    } else if (a.matches(var)) {
                        out.add(a);
                    }
                }
            }
            case "printf" -> {
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    if (a.equals("-v") && k + 1 < args.size()) out.add(args.get(++k));
                    else if (a.startsWith("-v") && a.length() > 2) out.add(a.substring(2));
                    else if (!a.startsWith("-") || a.equals("--")) break;
                }
            }
            case "getopts" -> {
                List<String> words = args.stream().filter(a -> !a.startsWith("-")).toList();
                if (words.size() > 1) out.add(words.get(1));
            }
            case "let" -> {
                for (String a : args) {
                    java.util.regex.Matcher m = Pattern.compile("^\\s*(" + var + ")\\s*([-+*/%&|^]|<<|>>)?=").matcher(a);
                    if (m.find()) out.add(m.group(1));
                }
            }
            default -> { }
        }
        return out;
    }

    // The variables bash itself reads to find commands, split words, match patterns or pick folders.
    private static final Pattern SHELL_VARS = Pattern.compile("^(PATH|IFS|CDPATH|HOME|GLOBIGNORE|EXECIGNORE|SHELLOPTS|BASHOPTS|BASH_[A-Z_]+|FUNCNEST|OLDPWD|DIRSTACK|PWD"
            + "|TMPDIR|ENV|PS4|POSIXLY_CORRECT|LANG|LC_[A-Z_]+|GLOBSORT|TIMEFORMAT|HISTFILE|PROMPT_COMMAND)$");

    // A name a line uses for its own values (line, old_file_name, OPT, REPLY, _): not one bash reads, not one already in the
    // environment (a change to it reaches the programs the line starts), not one the rules for variables watch.
    static boolean ownName(String base) {
        if (base.equals("_")) return true;
        return base.matches("^[A-Za-z_][A-Za-z0-9_]*$") && !SHELL_VARS.matcher(base).matches() && System.getenv(base) == null && !EnvRules.watched(base);
    }

    private static final Pattern ELEMENT = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)\\[.*\\]\\+?=.*$", Pattern.DOTALL);

    private static Decision element(String word, boolean alone) {
        Matcher m = ELEMENT.matcher(word);
        if (!m.matches()) return null;
        String base = m.group(1);
        if (alone && ownName(base)) return null;
        return Decision.ask("`" + sdlc.util.SafeOut.oneLine(base) + "[...]=` sets " + (base.startsWith("BASH_") ? "what a command name runs" : "a variable the shell or a "
                + "program reads") + ", in a form the guard does not follow. Set it plainly (NAME=value), or run the program by its own name.");
    }

    // A file a wrapper writes outside the repository and the temporary folders: where programs keep their settings.
    private static Decision outsideFile(String what, String file) {
        return Decision.ask("`" + sdlc.util.SafeOut.oneLine(what) + "` writes `" + sdlc.util.SafeOut.oneLine(file) + "`, outside the repository and the folders for temporary "
                + "files, where programs keep their settings (~/.bashrc, ~/.config), some of which make them run commands the guard never sees. Approve only if you know what it changes.");
    }

    // What a wrapper's own options do: env -C runs the command in another folder and env -S splits a word into a command, which
    // the guard does not follow; strace -o, ltrace -o and valgrind's --log-file= write a file.
    private Decision wrapperForms(String wrapper, List<String> rest) {
        for (int k = 0; k < rest.size(); k++) {
            String a = rest.get(k);
            if (!a.startsWith("-") || a.equals("-") || a.equals("--")) break;
            if (wrapper.equals("env") && (a.startsWith("--c") || a.startsWith("--s") || a.startsWith("--a") || !a.startsWith("--") && a.matches("^-[^-]*[CSa].*$"))) {
                return Decision.ask("`env " + sdlc.util.SafeOut.oneLine(a) + "` runs the command in another folder, under another name or from a word it splits, "
                        + "which the guard does not follow. Run the command plainly.");
            }
            // the wrappers that run the command in another folder or under another root: the guard reads its names from this folder
            List<String> folderOptions = switch (wrapper) {
                case "unshare" -> List.of("--wd", "-w", "--root", "-R");
                case "nsenter" -> List.of("--wd", "-w", "--root", "-r");
                case "proot" -> List.of("--cwd", "-w", "--rootfs", "-r", "-b", "--bind", "-m", "--mount");
                case "systemd-run" -> List.of("--working-directory");
                case "firejail" -> List.of("--private-cwd", "--chroot", "--private", "--whitelist");
                case "chpst" -> List.of("-/");
                default -> List.of();
            };
            for (String o : folderOptions) {
                boolean shortOpt = !o.startsWith("--");
                if (a.equals(o) || a.startsWith(o + "=") || shortOpt && a.startsWith(o) && a.length() > o.length()
                        || shortOpt && !a.startsWith("--") && a.length() > 2 && a.substring(1).contains(o.substring(1))) {
                    return Decision.ask("`" + wrapper + " " + sdlc.util.SafeOut.oneLine(a) + "` runs the command in another folder or under another root, which the guard "
                            + "does not follow. Run the command plainly in its folder.");
                }
            }
            if (wrapper.equals("strace") || wrapper.equals("ltrace")) {
                String file = a.equals("-o") || a.equals("--output") ? (k + 1 < rest.size() ? rest.get(++k) : "") : a.startsWith("--output=") ? a.substring(9)
                        : a.startsWith("-o") ? a.substring(2) : null;
                if (file != null) {
                    Decision d = write.path(file);
                    if (d != null) return d;
                    if (write.outsideTheProject(file)) return outsideFile(wrapper + " -o", file);
                    if (filledIn(file)) return Decision.ask("`" + wrapper + " -o " + sdlc.util.SafeOut.oneLine(file) + "` writes a file the shell names when it runs. Name it plainly.");
                    continue;
                }
                if (a.matches("^-[eopsuabEIOPSX]$") && k + 1 < rest.size()) k++;
            }
            // valgrind's log, its xml and the files its tools write (--log-file=, --xml-file=, --massif-out-file=, --callgrind-out-file=)
            if (wrapper.equals("valgrind") && a.matches("^--([a-z]+-)*(log-file|xml-file|out-file|memory-file)(=.*)?$")) {
                String file = a.contains("=") ? a.substring(a.indexOf('=') + 1) : "";
                Decision d = write.path(file.replace("%p", "1").replace("%n", "1").replaceAll("%q\\{[^}]*\\}", "x"));
                if (d != null) return d;
                if (write.outsideTheProject(file)) return outsideFile("valgrind " + a.replaceFirst("=.*$", "="), file);
                if (filledIn(file) || file.isEmpty() || file.contains("%q")) {
                    return Decision.ask("`valgrind " + sdlc.util.SafeOut.oneLine(a) + "` writes a file the guard cannot name before it runs. Name it plainly.");
                }
            }
        }
        return null;
    }

    // git -C <folder> runs in that folder: its paths are read from there too (the command is also read as written, from here,
    // for its redirections and everything else). A folder the guard cannot read is refused.
    private Decision gitFolder(List<String> words) {
        if (!baseName(words.get(0)).equals("git")) return null;
        List<String> args = words.subList(1, words.size());
        int at = Math.min(GitRules.subcommand(args), args.size());
        List<String> plain = new ArrayList<>(List.of(words.get(0)));
        Path to = g.folders.base();
        boolean moved = false;
        for (int k = 0; k < at; k++) {
            String a = args.get(k);
            if (!a.equals("-C")) {
                plain.add(a);
                if (GitRules.VALUED.contains(a) && k + 1 < at) plain.add(args.get(++k));
                continue;
            }
            String dir = k + 1 < args.size() ? args.get(++k) : "";
            if (dir.contains("$") || dir.contains("`")) return Decision.deny("`git -C " + sdlc.util.SafeOut.oneLine(dir) + "` names a folder the guard cannot read. Run git from the folder, or name it plainly.");
            if (dir.isEmpty()) continue;
            try {
                Path p = Path.of(expandHome(dir).replace('\\', '/'));
                to = (p.isAbsolute() ? p : to.resolve(p)).normalize();
            } catch (RuntimeException e) {
                return Decision.deny("`git -C " + sdlc.util.SafeOut.oneLine(dir) + "` names a folder the guard cannot read. Run git from the folder, or name it plainly.");
            }
            moved = true;
        }
        if (!moved) return null;
        for (int k = at; k < args.size(); k++) {
            if (args.get(k).matches("^[0-9]*(>>?|>\\||<|<>|<<<?|&>>?|>&|<&)$")) k++;
            else plain.add(args.get(k));
        }
        Path before = g.folders.cd();
        try {
            g.folders.enter(to);
            return command(plain);
        } finally {
            g.folders.returnTo(before);
        }
    }

    // xargs hands the command names it reads from its input, which the guard cannot see: the command is checked once more
    // with a guardrail file's name where the names go. When that is refused, so is the line.
    private Decision xargsNames(List<String> from, List<String> options) {
        String probe = g.root.resolve(g.files.guardrailProbe()).toString();
        Set<String> marks = new java.util.LinkedHashSet<>();
        for (String o : options) {
            if (o.equals("-i") || o.equals("--replace")) marks.add("{}");
            else if (o.startsWith("--replace=")) marks.add(o.substring("--replace=".length()));
            else if (o.startsWith("-i") || o.startsWith("-I") && o.length() > 2) marks.add(o.substring(2));
        }
        for (int k = 0; k + 1 < options.size(); k++) if (options.get(k).equals("-I")) marks.add(options.get(k + 1));
        List<List<String>> variants = new ArrayList<>();
        List<String> appended = new ArrayList<>(from);
        appended.add(probe);
        variants.add(appended);
        for (String m : marks) if (!m.isEmpty()) variants.add(from.stream().map(w -> w.replace(m, probe)).toList());
        for (List<String> v : variants) {
            if (command(v).denied()) {
                return Decision.deny("`xargs` hands `" + brief(String.join(" ", from)) + "` file names it reads from its input, and the guard cannot see them. "
                        + "Name the files in the command, or use find with -exec or -delete, which the guard checks file by file.");
            }
        }
        return null;
    }

    // A wrapper takes options and values of its own before the command it runs (timeout -s KILL 60 git ...), and the guard does
    // not know each option. So each word the command can start at is checked as its start, and the strictest answer stands.
    Decision wrapped(String wrapper, List<String> rest) {
        boolean outermost = seen == null;
        if (outermost) seen = new HashMap<>();
        try {
            int free = WITH_A_VALUE.contains(wrapper) ? 2 : 1; // words that are no option and follow none: the last of them is the command
            Decision result = Decision.allow();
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
                if (wrapper.equals("xargs")) {
                    Decision named = xargsNames(from, rest.subList(0, k));
                    if (named != null) return named;
                }
            }
            return result;
        } finally {
            if (outermost) seen = null;
        }
    }

    // What only a person runs of the kit's tool is refused wherever the words stand, so that no program that runs another
    // (a pseudo terminal, a timer, find -exec) carries it past the rule for the tool run plainly.
    private Decision forAPerson(ShellCommand c) {
        List<String> words = c.raw();
        for (int i = 0; i < words.size(); i++) {
            String w = words.get(i);
            if (!KIT_WORD.matcher(w.replace('\\', '/')).matches() || i > 0 && w.equalsIgnoreCase("sdlc")) continue; // the bare word, further on, is a file or a folder
            Decision d = forAPerson(i + 1 < words.size() ? words.get(i + 1) : "", i + 2 < words.size() ? words.get(i + 2) : "");
            if (d != null && d.denied()) return d;
        }
        return null;
    }

    private Decision forAPerson(String sub, String sub2) {
        if (sub.equals("hook") || sub.equals("git-hook")) return Decision.deny("hooks are run by the IDE and git, not by hand.");
        if (sub.equals("setup") || sub.equals("upgrade") || sub.equals("config") && sub2.equals("apply")) return Decision.deny("setup, upgrade and config apply change guardrail files; a human runs them.");
        if (sub.equals("review") && sub2.equals("record")) return g.gate.recordReview();
        if (sub.equals("tests") && sub2.equals("lock")) return Decision.deny("locking acceptance tests is QE's approval; a human runs tests lock.");
        if (sub.equals("mandate") && sub2.equals("approve")) return Decision.deny("approving a mandate is a person's decision; a human runs mandate approve.");
        if (sub.equals("eval")) return Decision.deny("the scoping eval is collected and scored by a human (its report shows the ground truth); agents only answer cases with /eval-scoping.");
        return null;
    }

    // The shell redirects the output of the outer command itself, whatever command that one carries: script -c '...' > file
    private Decision nested(ShellCommand c) {
        Decision d = run.nested(c);
        return d == null ? null : d.strictest(write.targets(c));
    }

    private Decision find(ShellCommand c) {
        Decision d = find.check(c);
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
            boolean kit = run && (isKit(w) || w.equals("sdlc.Main"));
            boolean plain = w.equals("sdlc") && i == 0;
            boolean named = run && (w.equals("sdlc") || w.endsWith("/sdlc") || w.endsWith("sdlc.cmd") || w.endsWith("Sdlc.java")) || w.equals("sdlc");
            if (!(kit || plain || named)) continue;
            boolean vouched = kit || plain;
            int written = c.raw().size() - (words.size() - i);
            if (!vouched && !w.contains("/") && i > 0 && !wrappersOnly(c.raw().subList(0, Math.max(0, written)))) continue;
            String sub = i + 1 < words.size() ? words.get(i + 1) : "";
            String sub2 = i + 2 < words.size() ? words.get(i + 2) : "";
            if (kit && i > 1 && words.subList(1, i).stream().anyMatch(o -> o.startsWith("-"))) {
                return Decision.deny("Java options (`" + brief(String.join(" ", words.subList(1, i))) + "`) change how the guard's tool runs. Run it plainly: java .agent/Sdlc.java <command>");
            }
            Decision person = forAPerson(sub, sub2);
            if (person != null) return person;
            if (vouched) return Decision.allow();
        }
        return null;
    }

    // The kit's own tool: .agent/Sdlc.java or .agent/bin/sdlc of this repository, as the shell finds it from the folder it is in (a
    // file by that name elsewhere is any other file).
    private boolean isKit(String word) {
        if (!(word.endsWith(".agent/Sdlc.java") || word.endsWith(".agent/bin/sdlc") || word.endsWith(".agent/bin/sdlc.cmd"))) return false;
        String rel = g.files.relative(word);
        return Set.of(".agent/Sdlc.java", ".agent/bin/sdlc", ".agent/bin/sdlc.cmd").contains(rel);
    }

    private static final Set<String> INTERPRETERS = Set.of("java", "sh", "bash", "dash", "zsh", "ksh", "ash", "hush", "mksh", "rbash", "cmd");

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
        if (c.name().equals("git-lfs")) {
            // git lfs's own program, as git runs it for `git lfs`
            List<String> as = new ArrayList<>(List.of("lfs"));
            as.addAll(c.args());
            return g.git.check(as).strictest(unseen);
        }
        return c.name().equals("git") ? g.git.check(c.args()).strictest(unseen).strictest(moves.check(c.args())) : unseen;
    }

    private Decision gh(ShellCommand c) {
        return c.name().equals("gh") ? g.gh.check(c.args()) : null;
    }

    private Decision buildAndPackages(ShellCommand c) {
        Decision runner = run.packageRunner(c);
        return build.isTool(c.cmd()) ? build.check(c.args()).strictest(runner) : runner;
    }

    private Decision network(ShellCommand c) {
        return NETWORK.contains(c.name()) ? Decision.ask("`" + c.name() + "` talks to the network. Approve only if you know the destination and nothing secret is sent.") : null;
    }

    private Decision installers(ShellCommand c) {
        boolean pip = c.name().equals("pip") || c.name().equals("pip3");
        return pip && c.args().contains("install") ? Decision.ask("installs Python packages on this machine.") : null;
    }

    private Decision infrastructure(ShellCommand c) {
        return INFRASTRUCTURE.contains(c.name()) ? Decision.ask("`" + c.name() + "` can change shared infrastructure.") : null;
    }

    // The names each command of the line surely sees set, and the NAME=value word that set them: the line is walked as the shell
    // runs it, in frames (a subshell or $(...), the condition and the body of if, while, until, for and select, a { } group, a
    // function's body, case), each starting with what its parent surely set. A NAME=value command (nothing but such words, or
    // under export/readonly/declare/typeset), not in a pipe or in the background, sets its names in its frame when it starts its
    // and-or list (at the line's start, after ; or a line break, first in its frame), and for the commands joined to it by && when
    // it comes after && or ||. A frame's settings go when it closes, but for a { } group that starts its and-or list and is not
    // piped or put in the background (it always runs, in this shell), and an if with an else, so started, whose every branch set
    // the name (one of them always runs): those names stay set after the } or the fi. The names the shell sets itself (PWD at each cd, REPLY at
    // read, OPTARG at getopts, ...) are never surely set, nor is anything after a case, whose patterns' ) the plain reading takes
    // for the end of a subshell. A trap's command runs at the end: it sees what the line has set then.
    private static List<Map<String, String>> settled(List<List<String>> commands, List<ShellWords.Link> links) {
        List<Map<String, String>> at = new ArrayList<>();
        if (links == null || links.size() != commands.size()) {
            for (int i = 0; i < commands.size(); i++) at.add(Map.of());
            return at;
        }
        java.util.ArrayDeque<Frame> frames = new java.util.ArrayDeque<>();
        frames.push(new Frame(0, "line", new HashMap<>()));
        boolean cases = false;
        List<Integer> traps = new ArrayList<>();
        for (int i = 0; i < commands.size(); i++) {
            List<String> c = commands.get(i);
            ShellWords.Link link = links.get(i);
            // the operator before it at its own level: the commands of a $(...) in it come first, a level deeper. The plain reading
            // splits NAME=$(...) at its (, and loses the operator after the ): there it is read as going on, as bash's reading,
            // also checked, has them all
            String before = "";
            for (int j = i - 1; j >= 0; j--) {
                if (links.get(j).level() > link.level()) continue;
                before = substitution(commands.get(j), links.get(j)) ? ";" : links.get(j).after();
                break;
            }
            // a deeper level closes as the line comes back up; a new ( closes what an earlier one left at its level
            while (frames.size() > 1 && (frames.peek().level > link.level() || link.opens() && link.level() > 0 && frames.peek().level == link.level())) {
                frames.pop();
            }
            boolean first = before.isEmpty() || before.equals(";") || before.equals("\n") || link.opens();
            if (link.level() > frames.peek().level || link.opens() && link.level() > 0) {
                frames.push(new Frame(link.level(), "sub", sees(frames.peek(), before)));
                first = true;
            }
            Frame top = frames.peek();
            if (!before.equals("&&")) top.chain.clear();
            int s = 0;
            String after = substitution(c, link) ? ";" : link.after();
            boolean kept = !cases && !Set.of("|", "&").contains(after);
            if (!c.isEmpty() && c.get(0).equals("fi")) {
                Frame cond = branch(frames);
                if (cond != null) {
                    frames.pop();
                    if (kept && cond.alone && cond.otherwise) keep(frames.peek(), cond.branches);
                }
            } else if (!c.isEmpty() && c.get(0).equals("done")) close(frames, Set.of("cond"));
            else if (!c.isEmpty() && c.get(0).equals("esac")) close(frames, Set.of("case"));
            else if (!c.isEmpty() && c.get(0).equals("}")) {
                Frame group = close(frames, Set.of("brace", "func"));
                if (group != null && group.kind.equals("brace") && kept && group.alone) keep(frames.peek(), List.of(group.own));
            }
            if (!c.isEmpty() && Set.of("fi", "done", "esac", "}").contains(c.get(0))) s = 1;
            for (; s < c.size(); s++) {
                String w = c.get(s);
                if (Set.of("if", "while", "until", "for", "select").contains(w)) {
                    frames.push(new Frame(link.level(), "cond", sees(frames.peek(), before)));
                    frames.peek().alone = w.equals("if") && first && !before.equals("|") && !before.equals("&");
                } else if (w.equals("then") || w.equals("do")) frames.push(new Frame(link.level(), "body", sees(frames.peek(), before)));
                else if (w.equals("else") || w.equals("elif")) {
                    Frame cond = branch(frames);
                    if (cond != null) cond.otherwise = w.equals("else");
                    frames.push(new Frame(link.level(), "body", sees(frames.peek(), before)));
                } else if (w.equals("case")) {
                    cases = true;
                    frames.push(new Frame(link.level(), "case", sees(frames.peek(), before)));
                } else if (w.equals("{")) {
                    boolean function = s == 0 && i > 0 && links.get(i - 1).after().equals("(");
                    frames.push(new Frame(link.level(), function ? "func" : "brace", sees(frames.peek(), before)));
                    frames.peek().alone = first && !before.equals("|") && !before.equals("&");
                } else if (w.equals("function")) {
                    frames.push(new Frame(link.level(), "func", sees(frames.peek(), before)));
                    s += s + 2 < c.size() && c.get(s + 2).equals("{") ? 2 : 1;
                } else if (!w.equals("!")) break;
                first = true;
            }
            if (frames.peek() != top) top = frames.peek();
            Map<String, String> sees = sees(top, first ? "" : before);
            List<String> rest = c.subList(Math.min(s, c.size()), c.size());
            if (!rest.isEmpty() && rest.get(0).equals("trap")) traps.add(i);
            at.add(sees);
            int from = !rest.isEmpty() && Set.of("export", "readonly", "declare", "typeset").contains(rest.get(0)) ? 1 : 0;
            boolean only = from < rest.size() && rest.subList(from, rest.size()).stream().allMatch(w -> ASSIGNMENT.matcher(w).matches());
            boolean alone = !cases && !Set.of("|", "&", ")").contains(after) && !before.equals("|") && !before.equals("&");
            if (only && alone) {
                for (String w : rest.subList(from, rest.size())) {
                    Matcher m = ASSIGNMENT.matcher(w);
                    if (!m.matches() || SHELL_SET.contains(m.group(1))) continue;
                    if (first) {
                        top.set.put(m.group(1), m.group(2));
                        top.own.put(m.group(1), m.group(2));
                        top.chain.remove(m.group(1));
                    } else {
                        top.chain.put(m.group(1), m.group(2));
                    }
                }
            }
        }
        Map<String, String> end = new HashMap<>(frames.getLast().set);
        for (int t : traps) at.set(t, end);
        return at;
    }

    private static final class Frame {
        final int level;
        final String kind;
        final Map<String, String> set;
        final Map<String, String> chain = new HashMap<>();
        // what the frame itself surely set; for an if, what each finished branch set, and whether it has an else
        final Map<String, String> own = new HashMap<>();
        final List<Map<String, String>> branches = new ArrayList<>();
        boolean alone;
        boolean otherwise;

        Frame(int level, String kind, Map<String, String> set) {
            this.level = level;
            this.kind = kind;
            this.set = set;
        }
    }

    // what a command sees surely set in a frame: what the frame has set, and what its && chain has set when it is joined by &&
    private static Map<String, String> sees(Frame f, String before) {
        Map<String, String> m = new HashMap<>(f.set);
        if (before.equals("&&")) m.putAll(f.chain);
        return m;
    }

    // done, esac and } close the frames down to the one they end, and give it
    private static Frame close(java.util.ArrayDeque<Frame> frames, Set<String> kinds) {
        while (frames.size() > 1) {
            Frame f = frames.pop();
            if (kinds.contains(f.kind)) return f;
        }
        return null;
    }

    // else, elif and fi end a branch of an if: the frames down to its condition close, and what the branch's bodies set is one
    // branch of it. The condition's frame stays on top
    private static Frame branch(java.util.ArrayDeque<Frame> frames) {
        Map<String, String> set = new HashMap<>();
        while (frames.size() > 1 && !frames.peek().kind.equals("cond")) {
            Frame f = frames.pop();
            if (f.kind.equals("body")) f.own.forEach(set::putIfAbsent);
        }
        if (frames.size() <= 1) return null;
        frames.peek().branches.add(set);
        return frames.peek();
    }

    // the names every one of the branches set stay set in the frame the block ran in
    private static void keep(Frame f, List<Map<String, String>> branches) {
        if (branches.isEmpty()) return;
        for (Map.Entry<String, String> e : branches.get(0).entrySet()) {
            if (branches.stream().allMatch(b -> b.containsKey(e.getKey()))) {
                f.set.put(e.getKey(), e.getValue());
                f.own.put(e.getKey(), e.getValue());
                f.chain.remove(e.getKey());
            }
        }
    }

    // the names a command reads: $NAME, ${NAME}, and HOME in ~ at a word's start or after = or :
    private static java.util.Set<String> reads(List<String> c) {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (String w : c) {
            Matcher ref = PLAIN_VAR.matcher(w);
            while (ref.find()) names.add(ref.group(1) != null ? ref.group(1) : ref.group(2));
            if (w.startsWith("~") || w.contains("=~") || w.contains(":~")) names.add("HOME");
        }
        return names;
    }

    // the names of one command: a round's values, but a name the round leaves UNCHANGED is the value that surely holds there, if
    // one does, and otherwise read as the line had not set it
    private Map<String, String> seen(Map<String, String> round, List<Map<String, String>> settled, int i) {
        if (!round.containsValue(UNCHANGED)) return round;
        Map<String, String> vars = new HashMap<>(round);
        vars.values().removeIf(UNCHANGED::equals);
        Map<String, String> plain = new HashMap<>(vars);
        round.forEach((name, value) -> {
            if (!UNCHANGED.equals(value)) return;
            String set = i < settled.size() ? settled.get(i).get(name) : null;
            if (set != null) vars.put(name, known(substitute(set, plain)));
        });
        return vars;
    }

    private static boolean substitution(List<String> c, ShellWords.Link link) {
        return link.after().equals("(") && !c.isEmpty() && c.get(c.size() - 1).endsWith("$");
    }

    private Map<String, String> assignments(List<List<String>> commands) {
        Map<String, String> vars = new HashMap<>();
        for (List<String> words : commands) {
            for (int i = 0; i < words.size(); i++) {
                String w = words.get(i);
                if (i == 0 && DECLARERS.contains(w)) continue;
                Matcher m = ASSIGNMENT.matcher(w);
                if (!m.matches()) {
                    if (i > 0 && !DECLARERS.contains(words.get(0))) break;
                    continue;
                }
                vars.put(m.group(1), known(substitute(m.group(2), vars)));
            }
        }
        return vars;
    }

    private static String substitute(String word, Map<String, String> vars) {
        if (word.indexOf('$') < 0) return word;
        Matcher m = PLAIN_VAR.matcher(word);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String name = m.group(1) != null ? m.group(1) : m.group(2);
            String value = vars.containsKey(name) ? vars.get(name) : shellVar(name);
            m.appendReplacement(sb, Matcher.quoteReplacement(value == null ? m.group() : value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // What the shell fills in that the guard knows: the folder the shell is in, as ./ so that each folder the line may be in is
    // read, and the repository's root.
    // ~ when the line sets HOME: what HOME is set to, or $HOME, which the guard does not know, when it cannot tell.
    private static String home(String word, Map<String, String> vars) {
        if (!vars.containsKey("HOME")) return word;
        Matcher m = ASSIGNMENT.matcher(word);
        String prefix = m.matches() ? word.substring(0, word.indexOf('=') + 1) : "";
        String rest = word.substring(prefix.length());
        if (!(rest.equals("~") || rest.startsWith("~/"))) return word;
        String value = vars.get("HOME");
        return prefix + (value == null ? "$HOME" : value) + rest.substring(1);
    }

    // the name the guard reads for the file or folder mktemp makes: a new one in the folder for temporary files
    static String mktempFile() {
        String tmp = System.getenv("TMPDIR");
        return (tmp == null || tmp.isBlank() ? "/tmp" : tmp.replaceAll("/+$", "")) + "/tmp.XXXXXXXXXX";
    }

    private String known(String word) {
        // a file mktemp makes, with no name of the line's choosing, is in the folder for temporary files
        if (MKTEMP.matcher(word.strip()).matches()) return mktempFile();
        String w = HERE.matcher(word).replaceFirst(".");
        return TOP.matcher(w).replaceFirst(Matcher.quoteReplacement(g.root.toString().replace('\\', '/')));
    }

    // The files of a folder that git diff --name-only -- <folder> or git ls-files -- <folder> lists, when the line runs from the
    // root (git names files from there) and the folder holds few enough to check each: the files there now. Null: not such a word.
    private List<String> listing(String word) {
        Matcher m = LISTING.matcher(word.strip());
        if (!m.matches() || !g.folders.base().equals(g.root)) return null;
        List<List<String>> cmds = ShellWords.commands(m.group(1) != null ? m.group(1) : m.group(2));
        if (cmds.size() != 1) return null;
        List<String> w = cmds.get(0);
        int dashes = w.indexOf("--");
        if (w.size() < 2 || dashes < 0 || dashes == w.size() - 1) return null;
        List<String> options = w.subList(2, dashes);
        boolean diff = w.get(1).equals("diff") && options.contains("--name-only")
                && options.stream().allMatch(o -> Set.of("--name-only", "--cached", "--staged", "HEAD").contains(o));
        boolean files = w.get(1).equals("ls-files") && options.stream().allMatch(o -> Set.of("-c", "--cached", "-m", "--modified").contains(o));
        if (!diff && !files) return null;
        List<String> out = new ArrayList<>();
        for (String spec : w.subList(dashes + 1, w.size())) {
            if (spec.startsWith(":") || spec.startsWith("-") || FileRules.isGlob(spec) || filledIn(spec) || spec.contains("\\")) return null;
            Path at;
            try {
                at = g.root.resolve(spec).normalize();
            } catch (RuntimeException e) {
                return null;
            }
            if (!at.startsWith(g.root) || at.equals(g.root)) return null;
            if (!java.nio.file.Files.isDirectory(at)) {
                out.add(spec);
                continue;
            }
            try (java.util.stream.Stream<Path> s = java.nio.file.Files.walk(at)) {
                for (Path f : s.filter(java.nio.file.Files::isRegularFile).limit(MAX_ROUNDS + 1L).toList()) out.add(g.root.relativize(f).toString().replace('\\', '/'));
            } catch (java.io.IOException | RuntimeException e) {
                return null;
            }
            if (out.size() > MAX_ROUNDS) return null;
        }
        return out.isEmpty() ? null : out;
    }

    // A word the shell fills in when it runs (a variable, $(...), `...`, ~- or ~name) that the guard has not resolved. A $ that
    // starts nothing ($ alone, $ before a / or a blank) is a plain sign.
    static boolean filledIn(String w) {
        for (int i = w.indexOf('$'); i >= 0; i = w.indexOf('$', i + 1)) {
            char next = i + 1 < w.length() ? w.charAt(i + 1) : 0;
            if (next == '{' || next == '(' || next == '[' || next == '\'' || next == '"' || Character.isLetterOrDigit(next) || next == '_' || "@*#?$!-".indexOf(next) >= 0 && next != 0) return true;
        }
        return w.indexOf('`') >= 0 || w.startsWith("~") && !w.equals("~") && !w.startsWith("~/");
    }

    // The word with what the shell fills in left out: $(...), `...`, ${...}, $name, $1, $@ and the like.
    static String withoutExpansions(String w) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            char next = i + 1 < w.length() ? w.charAt(i + 1) : 0;
            if (c == '`') {
                int end = w.indexOf('`', i + 1);
                i = end < 0 ? w.length() : end;
            } else if (c == '$' && (next == '(' || next == '{')) {
                char close = next == '(' ? ')' : '}';
                int depth = 0, k = i + 1;
                for (; k < w.length(); k++) {
                    if (w.charAt(k) == next) depth++;
                    else if (w.charAt(k) == close && --depth == 0) break;
                }
                i = k;
            } else if (c == '$' && (Character.isLetter(next) || next == '_')) {
                int k = i + 1;
                while (k < w.length() && (Character.isLetterOrDigit(w.charAt(k)) || w.charAt(k) == '_')) k++;
                i = k - 1;
            } else if (c == '$' && next != 0 && "0123456789@*#?$!-".indexOf(next) >= 0) {
                i++;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    // ${x:1}, ${x#Z}, ${x/a/b} and the like: a value the guard does not work out from what it knows of x
    private static final Pattern PARAMETER_FORM = Pattern.compile("\\$\\{#?[A-Za-z_][A-Za-z0-9_]*(\\[[^]]*\\])?[^}A-Za-z0-9_\\[]");

    // echo, printf, test and the like with no redirection: what they are given they only show or compare
    private static boolean shows(List<String> words) {
        int at = 0;
        while (at < words.size() && (RESERVED.contains(words.get(at)) || ASSIGNMENT.matcher(words.get(at)).matches())) at++;
        return at < words.size() && Set.of("echo", "printf", "test", "[", "[[", ":", "true").contains(baseName(words.get(at)))
                && words.stream().noneMatch(x -> x.matches("^[0-9]*(>>?|>\\||&>>?)$")) && !(baseName(words.get(at)).equals("printf") && words.contains("-v"));
    }

    private static Decision unresolved(List<String> words) {
        for (String w : words) {
            if (ASSIGNMENT.matcher(w).matches()) continue;
            if (PARAMETER_FORM.matcher(w).find() && !shows(words)) {
                return Decision.ask("`" + sdlc.util.SafeOut.oneLine(w) + "` takes part of a variable's value (${x:1}, ${x#a}, ${x/a/b}, ...), which the guard does not work out. "
                        + "Approve only if it cannot name a guardrail file or code outside the task.");
            }
            if (VAR_REF.matcher(w).find() && !shows(words) && (w.contains("/") || w.contains("\\") || w.contains(".") || FileRules.isGlob(w))) {
                return Decision.ask("`" + sdlc.util.SafeOut.oneLine(w) + "` builds a path from a variable the guard cannot resolve. Approve only if it cannot name a credential file.");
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

    // bash fills in ~ from $HOME, which may differ from the home Java reads from the user's account
    // a variable of the environment the shell fills in, as the guard reads it (only those in SAFE_ENV; null for the others)
    static String shellVar(String name) {
        return SAFE_ENV.contains(name) ? System.getenv(name) : null;
    }

    static String expandHome(String word) {
        if (!word.startsWith("~")) return word;
        String home = sdlc.core.Trusted.env.apply("HOME");
        return (home == null || home.isBlank() ? System.getProperty("user.home") : home) + word.substring(1);
    }

    static String baseName(String cmd) {
        String n = cmd.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        for (String ext : List.of(".exe", ".bat", ".ps1")) if (n.endsWith(ext) && !n.equals("gradlew.bat")) n = n.substring(0, n.length() - ext.length());
        if (n.endsWith(".cmd") && !n.equals("mvnw.cmd")) n = n.substring(0, n.length() - 4);
        if (n.length() > 2 && n.charAt(0) == 'g' && GNU_NAMES.contains(n.substring(1))) n = n.substring(1);
        return n;
    }
}
