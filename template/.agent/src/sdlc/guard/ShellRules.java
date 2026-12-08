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
import sdlc.util.BashReading;
import sdlc.util.ShellWords;

public final class ShellRules {
    static final Set<String> COPIERS = Set.of("cp", "copy", "copy-item", "cpi", "xcopy", "robocopy");
    static final Pattern BUILD_OUTPUT = Pattern.compile("^(.*/)?(target|build|out|dist|coverage|node_modules|\\.next)(/.*)?$");
    static final Pattern ASSIGNMENT = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)=(.*)$", Pattern.DOTALL);

    private static final Set<String> WRAPPERS = Set.of("env", "command", "exec", "time", "nohup", "nice", "builtin", "xargs",
            "timeout", "stdbuf", "unbuffer", "faketty", "setsid", "ionice", "chrt", "taskset", "strace", "ltrace", "busybox");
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
    private final BuildRules build;
    private final RunRules run;
    private final WriteRules write;
    private final FindRules find;
    private final List<ShellRule> rules;
    private int depth;
    private Map<List<String>, Decision> seen;
    private static final int MAX_NESTING = 12;

    ShellRules(Guard g) {
        this.g = g;
        this.env = new EnvRules(g);
        this.cd = new CdRules(g);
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
        if (line.toUpperCase(Locale.ROOT).contains(Markers.APPROVAL_WORD)) return Decision.deny("approvals are posted by a human in Jira, never by an agent.");
        if (SECRET_VAR.matcher(line).find()) return Decision.deny("the command reads a secret from an environment variable.");
        if (PIPE_TO_SHELL.matcher(line).find()) return Decision.deny("downloaded code is piped straight into an interpreter; it cannot be checked.");
        List<List<String>> commands = ShellWords.commands(line);
        Decision result = commands(commands);
        if (result.denied()) return result;
        if (line.indexOf('\\') >= 0) { // sh/bash read local.e\nv as local.env; cmd and PowerShell keep the backslash: check both
            List<List<String>> posix = ShellWords.commands(line, true);
            if (!posix.equals(commands)) {
                Decision d = commands(posix);
                if (d.denied()) return d;
                result = result.strictest(d);
            }
        }
        // bash skips comments and the text of here-documents, and reads the quotes of $(...) inside "..." on their own: a quote
        // there no longer hides the lines after it. Both readings are checked, so this one only ever adds to what is refused.
        BashReading.Result bash = BashReading.read(line);
        if (bash.unsure() != null) return Decision.deny(bash.unsure());
        if (!bash.commands().equals(commands)) {
            Decision d = commands(bash.commands());
            if (d.denied()) return d;
            result = result.strictest(d);
        }
        for (String nested : ShellWords.substitutions(line)) {
            Decision d = check(nested);
            if (d.denied()) return d;
            result = result.strictest(d);
        }
        Set<String> live = new java.util.LinkedHashSet<>(ShellWords.liveSubstitutions(line));
        bash.substitutions().forEach(s -> live.add(ShellWords.stripLiteralHeredocs(s)));
        for (String sub : live) {
            if (!predictable(sub)) {
                result = result.strictest(Decision.ask("the output of `" + brief(sub) + "` becomes part of the command, and the guard cannot see it. "
                        + "Approve only if it cannot name a credential or guardrail file."));
            }
        }
        return result;
    }

    // A name the line sets more than one way (a for loop's words, NAME=value twice, in a function's body) is checked once with
    // each value: the line is read once for each way to set its names together.
    private Decision commands(List<List<String>> commands) {
        Map<String, String> vars = assignments(commands);
        Decision result = Decision.allow();
        for (Map<String, String> round : rounds(commands, vars)) {
            Map<String, String> set = new HashMap<>(vars);
            set.putAll(round);
            Decision d = commands(commands, set);
            if (d.denied()) return d;
            result = result.strictest(d);
        }
        return result;
    }

    // Each way to set the names: each word of a for loop and each NAME=value word anywhere in the line. A name the line sets
    // another way (read NAME, printf -v NAME, NAME+=, NAME[i]=, ${NAME:=x}, unset NAME, a loop over words the guard cannot read
    // or over the arguments) has no value the guard knows (null), so what it names needs a person; so has every name that takes
    // more than one value when there are more than MAX_ROUNDS ways.
    private List<Map<String, String>> rounds(List<List<String>> commands, Map<String, String> vars) {
        Map<String, java.util.Set<String>> choices = new java.util.LinkedHashMap<>();
        java.util.Set<String> unknown = new java.util.HashSet<>();
        for (List<String> line : commands) {
            int at = 0;
            while (at < line.size() && RESERVED.contains(line.get(at))) at++;
            List<String> c = line.subList(at, line.size());
            if (c.size() >= 2 && (c.get(0).equals("for") || c.get(0).equals("select")) && c.get(1).matches(NAME)) {
                List<String> values = c.size() > 2 && c.get(2).equals("in") ? c.subList(3, c.size()).stream().map(w -> known(substitute(w, vars))).toList() : List.of();
                if (values.isEmpty() || values.stream().anyMatch(ShellRules::filledIn)) unknown.add(c.get(1));
                else choices.computeIfAbsent(c.get(1), k -> new java.util.LinkedHashSet<>()).addAll(values);
                continue;
            }
            boolean declares = !c.isEmpty() && DECLARERS.contains(c.get(0)) && c.stream().noneMatch(w -> w.startsWith("-"));
            for (String w : c) {
                Matcher m = ASSIGNMENT.matcher(w);
                if (m.matches()) choices.computeIfAbsent(m.group(1), k -> new java.util.LinkedHashSet<>()).add(known(substitute(m.group(2), vars)));
                else if (w.matches(NAME) && !declares) unknown.add(w);
                Matcher other = SETS.matcher(w);
                while (other.find()) unknown.add(other.group(1) != null ? other.group(1) : other.group(2) != null ? other.group(2) : other.group(3));
            }
        }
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

    private Decision commands(List<List<String>> commands, Map<String, String> vars) {
        Decision result = Decision.allow();
        Path lineStart = g.folders.cd();
        if (depth == 1) g.folders.written().clear();
        // a loop runs its commands again: the second time round, a patch an earlier command wrote may be the one applied
        List<List<String>> runs = new ArrayList<>(commands);
        if (commands.stream().anyMatch(c -> !c.isEmpty() && LOOPS.contains(c.get(0)))) runs.addAll(commands);
        try {
            for (List<String> raw : runs) {
                List<String> words = raw.stream().map(w -> known(substitute(w, vars))).toList();
                Decision d = command(words);
                if (d.denied()) return d;
                result = result.strictest(d).strictest(unresolved(words));
                cd.follow(words, lineStart);
            }
        } finally {
            g.folders.returnTo(lineStart);
        }
        return result;
    }

    Decision command(List<String> raw) {
        List<String> words = new ArrayList<>(raw);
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
                words.remove(0);
            } else if (WRAPPERS.contains(baseName(w)) && words.size() > 1) {
                // a wrapper named with a path is a file like any other: one that nobody reviewed asks, whatever it is called
                Decision file = w.contains("/") || w.contains("\\") ? run.scriptFile(new ShellCommand(List.of(w), List.of(w))) : null;
                return wrapped(baseName(w), words.subList(1, words.size())).strictest(question).strictest(file);
            } else {
                break;
            }
        }
        if (words.isEmpty()) return question;
        Decision inFolder = gitFolder(words);
        if (inFolder != null && inFolder.denied()) return inFolder;
        question = question.strictest(inFolder);
        ShellCommand command = new ShellCommand(raw, words);
        for (ShellRule rule : rules) {
            Decision d = rule.check(command);
            if (d != null) return d.denied() ? d : d.strictest(question).strictest(write.questions(command));
        }
        return question.strictest(write.questions(command));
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
            boolean kit = run && (w.endsWith(".agent/Sdlc.java") || w.endsWith(".agent/bin/sdlc") || w.endsWith(".agent/bin/sdlc.cmd") || w.equals("sdlc.Main"));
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
            String value = vars.containsKey(name) ? vars.get(name) : SAFE_ENV.contains(name) ? System.getenv(name) : null;
            m.appendReplacement(sb, Matcher.quoteReplacement(value == null ? m.group() : value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // What the shell fills in that the guard knows: the folder the shell is in, as ./ so that each folder the line may be in is
    // read, and the repository's root.
    private String known(String word) {
        String w = HERE.matcher(word).replaceFirst(".");
        return TOP.matcher(w).replaceFirst(Matcher.quoteReplacement(g.root.toString().replace('\\', '/')));
    }

    // A word the shell fills in when it runs (a variable, $(...), `...`, ~- or ~name) that the guard has not resolved.
    static boolean filledIn(String w) {
        return w.indexOf('$') >= 0 || w.indexOf('`') >= 0 || w.startsWith("~") && !w.equals("~") && !w.startsWith("~/");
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

    private static Decision unresolved(List<String> words) {
        for (String w : words) {
            if (ASSIGNMENT.matcher(w).matches()) continue;
            if (VAR_REF.matcher(w).find() && (w.contains("/") || w.contains("\\") || w.contains(".") || FileRules.isGlob(w))) {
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

    static String expandHome(String word) {
        return word.startsWith("~") ? System.getProperty("user.home") + word.substring(1) : word;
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
