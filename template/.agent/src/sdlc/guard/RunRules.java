package sdlc.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Work;
import sdlc.util.Glob;
import sdlc.util.SafeOut;

record RunRules(Guard g, ShellRules shell, BuildRules build) {
    // the shells that take a command line after -c; fish and the C shells read it in a syntax of their own, close enough for its
    // commands and files
    private static final Set<String> SHELLS = Set.of("bash", "sh", "zsh", "dash", "ksh", "mksh", "oksh", "pdksh", "yash", "posh", "ash", "rbash",
            "csh", "tcsh", "fish");
    private static final Set<String> POWERSHELLS = Set.of("powershell", "pwsh");
    private static final Set<String> TEXT_RUNNERS = Set.of("tmux", "screen", "parallel", "sg");
    private static final Set<String> INLINE = Set.of("node", "python", "python3", "perl", "ruby", "deno", "bun", "php");
    private static final Pattern SCRIPT_FILE = Pattern.compile("(?i).*\\.(sh|bash|zsh|py|js|mjs|cjs|ts|rb|pl|php|ps1|bat|cmd)$");

    Decision nested(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        if (SHELLS.contains(name)) {
            for (int i = 0; i < args.size(); i++) {
                if (ShellCommand.shortFlag(args.get(i), "c")) return i + 1 < args.size() ? shell.check(args.get(i + 1)) : Decision.allow();
            }
            for (int i = 0; i < args.size(); i++) {
                String script = args.get(i);
                if (script.startsWith("-") || script.startsWith("+")) continue;
                return build.isTool(script) ? build.check(args.subList(i + 1, args.size())) : file(script);
            }
            return Decision.ask("`" + name + "` reads its commands from what is typed or piped into it; the guard cannot see them. Give the command with -c, or approve only if you know what is piped in.");
        }
        if (name.equals("source") || name.equals(".")) return args.isEmpty() ? Decision.allow() : file(args.get(0));
        if (POWERSHELLS.contains(name)) {
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i).toLowerCase(Locale.ROOT);
                if ((a.equals("-command") || a.equals("-c")) && i + 1 < args.size()) return shell.check(String.join(" ", args.subList(i + 1, args.size())), false); // <# #> is a comment there
                if (a.equals("-encodedcommand") || a.equals("-enc") || a.equals("-e")) return Decision.deny("encoded PowerShell commands cannot be checked.");
            }
            return Decision.allow();
        }
        if (name.equals("cmd")) {
            for (int i = 0; i < args.size(); i++) {
                if (args.get(i).equalsIgnoreCase("/c") || args.get(i).equalsIgnoreCase("/k")) return shell.check(String.join(" ", args.subList(i + 1, args.size())), false); // cmd knows no # comment
            }
            return Decision.allow();
        }
        if (name.equals("eval")) return shell.check(String.join(" ", args));
        if (name.equals("invoke-expression") || name.equals("iex")) return invokeExpression(args);
        Decision later = name.equals("at") || name.equals("batch") ? at(name, args) : name.equals("java") ? javaArgFile(args) : null;
        if (later != null) return later;
        // busybox cp a b, toybox sh -c '...': one program with many commands, the first word names which
        if (name.equals("busybox") || name.equals("toybox")) {
            int k = 0;
            while (k < args.size() && args.get(k).startsWith("-")) k++;
            return k < args.size() ? shell.command(args.subList(k, args.size())) : Decision.allow();
        }
        if (name.equals("script")) return pseudoTerminal(args);
        if (name.equals("expect")) return expect(args);
        if (name.equals("socat")) return socat(args);
        if (name.equals("watch") || name.equals("flock")) return held(name, args);
        if (TEXT_RUNNERS.contains(name)) return text(args);
        return null;
    }

    // script -c '<command>' [file] (Linux), script [file [command ...]] (BSD and macOS), or a shell that reads what is typed or piped in
    private Decision pseudoTerminal(List<String> args) {
        Decision result = null;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (a.startsWith("--command=")) result = strictest(result, shell.check(a.substring("--command=".length())));
            else if ((a.equals("--command") || a.matches("^-[a-zA-Z]*c$")) && k + 1 < args.size()) result = strictest(result, shell.check(args.get(++k)));
            else if (a.matches("^-[a-zA-Z]*c.+$")) result = strictest(result, shell.check(a.substring(a.indexOf('c') + 1)));
        }
        if (result != null) return result;
        Decision words = Decision.allow();
        for (int k = 0; k < args.size() && !words.denied(); k++) if (!args.get(k).startsWith("-")) words = words.strictest(shell.command(args.subList(k, args.size())));
        return words.strictest(Decision.ask("`script` starts a shell in a pseudo terminal; the guard cannot see what is typed or piped into it. Approve only if you know what it runs."));
    }

    private Decision expect(List<String> args) {
        Decision result = null;
        for (int k = 0; k < args.size(); k++) {
            if (!args.get(k).equals("-c") || k + 1 >= args.size()) continue;
            for (String statement : args.get(++k).split("[;\\n]")) {
                String t = statement.strip();
                while (t.startsWith("spawn ") || t.startsWith("exec ") || t.startsWith("system ") || t.startsWith("-noecho ") || t.startsWith("-ignore ")) t = t.substring(t.indexOf(' ') + 1).strip();
                if (!t.isEmpty()) result = strictest(result, shell.check(t));
            }
        }
        return strictest(result, Decision.ask("`expect` drives other programs and answers their questions; the guard cannot check its script. Approve only if you read it."));
    }

    private static final Pattern SOCAT = Pattern.compile("(?is)^(exec|system|shell):(.*)$");

    private Decision socat(List<String> args) {
        Decision result = null;
        for (String a : args) {
            Matcher m = SOCAT.matcher(a);
            if (!m.matches()) continue;
            String text = m.group(2);
            result = strictest(result, shell.check(text));
            int comma = text.indexOf(',');
            if (comma > 0) result = strictest(result, shell.check(text.substring(0, comma)));
        }
        return result;
    }

    // watch '<command>' or watch <command ...>; flock <file> -c '<command>' or flock <file> <command ...>
    private Decision held(String name, List<String> args) {
        Decision result = Decision.allow();
        boolean lockFile = name.equals("flock");
        for (int k = 0; k < args.size() && !result.denied(); k++) {
            String a = args.get(k);
            if (a.startsWith("-")) continue;
            if (lockFile && !args.get(Math.max(0, k - 1)).matches("^-[a-zA-Z]*c$")) {
                lockFile = false;
                continue;
            }
            boolean text = a.chars().anyMatch(Character::isWhitespace);
            result = result.strictest(text ? shell.check(a) : shell.command(args.subList(k, args.size())));
            if (!text && (k == 0 || !args.get(k - 1).startsWith("-"))) break;
        }
        return result;
    }

    // PowerShell's Invoke-Expression (iex) runs its text as a command line, as eval does. Its parameters may be shortened
    // (-C, -Comm) and given with a colon (-Command:'...'), and the common ones (-Verbose, -ErrorAction Stop) may stand beside it.
    // With no text it runs what is piped into it; text in brackets or in a variable is the output of an expression.
    private static final Set<String> PS_COMMON_WITH_VALUE = Set.of("-erroraction", "-ea", "-warningaction", "-wa", "-informationaction", "-infa", "-errorvariable",
            "-ev", "-warningvariable", "-wv", "-informationvariable", "-iv", "-outvariable", "-ov", "-outbuffer", "-ob", "-pipelinevariable", "-pv", "-progressaction", "-proga");

    private Decision invokeExpression(List<String> args) {
        List<String> text = new ArrayList<>();
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k), lower = a.toLowerCase(Locale.ROOT);
            java.util.regex.Matcher m = Pattern.compile("(?i)-c(?:o(?:m(?:m(?:a(?:n(?:d)?)?)?)?)?)?:(.*)", Pattern.DOTALL).matcher(a);
            if (m.matches()) text.add(m.group(1));
            else if (PS_COMMON_WITH_VALUE.contains(lower.split(":", 2)[0])) k += lower.contains(":") ? 0 : 1;
            else if (lower.matches("-[a-z]+(:.*)?")) continue;
            else text.add(a);
        }
        String line = String.join(" ", text).strip();
        if (line.isEmpty()) return Decision.ask("`Invoke-Expression` runs the text piped into it; the guard cannot see it. Give the command itself, or approve only if you know what is piped in.");
        if (line.startsWith("(") || line.startsWith("$")) return Decision.ask("`Invoke-Expression` runs text that an expression makes (`" + sdlc.util.SafeOut.oneLine(line) + "`); the guard cannot see it. Give the command itself.");
        return shell.check(line);
    }

    // at and batch run, later, the commands piped or typed into them or written in the file after -f. -l, -r, -d, -c and -V on
    // their own only list, remove or print jobs; -f, -q and -t take a value, which is no such option.
    private static Decision at(String name, List<String> args) {
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (Set.of("-f", "-q", "-t").contains(a)) k++;
            else if (a.matches("-[lrdcV]+")) return null;
        }
        return Decision.ask("`" + name + "` runs, later, the commands piped or typed into it (or written in the file after -f); the guard cannot see them. Approve only if you know what they are.");
    }

    // The options whose value is the next word. That word is not the program, so the search for the program goes on behind it.
    private static final Set<String> JAVA_VALUES = Set.of("-cp", "-classpath", "--class-path", "-p", "--module-path", "--upgrade-module-path", "--add-modules", "--limit-modules",
            "--add-exports", "--add-opens", "--add-reads", "--patch-module", "--enable-native-access", "--source");
    // -W, -X and -m also stand at the end of a bundle: -uW ignore, -um http.server
    private static final Pattern PYTHON_VALUE = Pattern.compile("-[bBdEiIOPqRsStuvx]*[WX]");
    static final Pattern PYTHON_MODULE = Pattern.compile("-[bBdEiIOPqRsStuvx]*m");
    // Each option of `node --help` (26) that was seen to take the next word, but those in LOADS.
    private static final Set<String> NODE_VALUES = Set.of("""
            -C --conditions --cpu-prof-dir --cpu-prof-interval --cpu-prof-name --debug-port --diagnostic-dir --disable-proto --disable-warning --dns-result-order
            --experimental-test-isolation --experimental-test-tag-filter --heap-prof-dir --heap-prof-interval --heap-prof-name --heapsnapshot-near-heap-limit --heapsnapshot-signal
            --icu-data-dir --input-type --inspect-port --inspect-publish-uid --localstorage-file --max-http-header-size --max-old-space-size-percentage
            --network-family-autoselection-attempt-timeout --redirect-warnings --report-dir --report-directory --report-filename --report-signal --secure-heap --secure-heap-min
            --test-concurrency --test-coverage-branches --test-coverage-exclude --test-coverage-functions --test-coverage-include --test-coverage-lines --test-isolation
            --test-name-pattern --test-random-seed --test-reporter-destination --test-rerun-failures --test-shard --test-skip-pattern --test-timeout --title --tls-cipher-list
            --tls-keylog --trace-event-categories --trace-event-file-pattern --trace-require-module --unhandled-rejections --use-largepages --v8-pool-size --watch-kill-signal
            --watch-path""".split("\\s+"));
    // Their value is code that runs before the program, or a file that can name such code (NODE_OPTIONS in an --env-file).
    private static final Set<String> LOADS = Set.of("-r", "--require", "--import", "--loader", "--experimental-loader", "--test-reporter", "--test-global-setup",
            "--env-file", "--env-file-if-exists", "--experimental-config-file", "--experimental-package-map", "--openssl-config");
    private static final Set<String> LOADS_PATH = Set.of("--test-global-setup", "--env-file", "--env-file-if-exists", "--experimental-config-file", "--experimental-package-map", "--openssl-config"); // never the name of a package

    private static boolean takesNextWord(String name, String option) {
        return switch (name) {
            case "java" -> JAVA_VALUES.contains(option);
            case "python", "python3" -> PYTHON_VALUE.matcher(option).matches() || option.equals("--check-hash-based-pycs");
            case "node" -> NODE_VALUES.contains(option);
            default -> false;
        };
    }

    // node reads --test_global_setup=x as --test-global-setup=x
    private static String dashes(String option) {
        int eq = option.indexOf('=');
        return eq < 0 ? option.replace('_', '-') : option.substring(0, eq).replace('_', '-') + option.substring(eq);
    }

    // java @FILE reads options, the program and its words from FILE, up to the program: after the program (a .java or .jar file,
    // the main class, the module after -m) @x is a word of the program.
    private static Decision javaArgFile(List<String> args) {
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (a.startsWith("@")) return Decision.ask("`java " + sdlc.util.SafeOut.oneLine(a) + "` reads the program to run and its words from a file; the guard cannot see them. "
                    + "Approve only if you know what the file holds. To go on without a question, write them out.");
            if (JAVA_VALUES.contains(a)) k++;
            else if (a.startsWith("$")) continue; // java $JAVA_OPTS @FILE
            else if (a.equals("-jar") || a.equals("-m") || a.equals("--module") || !a.startsWith("-")) return null;
        }
        return null;
    }

    // tmux new-session '<command>', parallel ::: '<command>', sg group -c '<command>': a word with a blank in it is a command line
    private Decision text(List<String> args) {
        Decision result = null;
        for (String a : args) if (a.chars().anyMatch(Character::isWhitespace)) result = strictest(result, shell.check(a));
        return result;
    }

    private static Decision strictest(Decision so, Decision d) {
        return so == null ? d : so.strictest(d);
    }

    private static final Set<String> EVAL = Set.of("-e", "--eval", "-p", "--print", "-c", "eval");

    Decision inlineCode(ShellCommand c) {
        String name = interpreter(c.name());
        if (!INLINE.contains(name)) return null;
        if (name.equals("node") && c.args().size() == 2 && Set.of("-e", "-p", "--eval", "--print").contains(c.args().get(0)) && plainJs(c.args().get(1))) return Decision.allow();
        // echo 'print(1)' | python3, python3 <<'EOF': with no word of its own the program reads its code from what is piped or typed in
        return readsItsInput(name, c.args()) || c.args().stream().anyMatch(a -> EVAL.contains(a) || a.startsWith("--eval=") || a.startsWith("--print="))
                ? inline(name) : null;
    }

    // python3.12 is python3; nodejs is node's name on Debian
    private static String interpreter(String name) {
        if (name.equals("nodejs")) return "node";
        return name.startsWith("python") && name.matches("python[0-9.]+") ? "python3" : name;
    }

    // With no word of its own (options aside: python3 -u, node --, perl -w) the program reads its code from what is piped or
    // typed in. An option that only prints (--version, -h) does not.
    private boolean readsItsInput(String name, List<String> args) {
        if (name.equals("node") && args.contains("--test")) return false; // node --test runs the project's test files
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (shell.inputFile(a)) continue; // python3 <<'EOF', python3 <<< 'code', python3 < file: what is typed in, no word of its own
            if (a.matches("[0-9]?(<<?<?|>>?)|&>")) i++;
            else if (a.matches("[0-9]?>&[0-9-]+") || a.equals("--")) continue;
            else if (!a.startsWith("-") || a.matches("--version|--help|-V+|-h|-\\?") || a.equals("-v") && !name.startsWith("python")) return false;
        }
        return true;
    }

    private Decision inline(String name) {
        String way = g.scratch.wayOn();
        return Decision.ask("`" + name + "` runs inline code the guard cannot check (it could write files outside the task or read secrets). Approve only if you read the code."
                + (way.isEmpty() ? " With Claude Code: write the code to a file in the session's scratch folder and run that file; the guard keeps a copy of it." : way));
    }

    // One line of JavaScript that can only compute and print: every name in it is on the list below, so it reaches no file, no
    // process and no network. Left out on purpose, because each is a way to other names: constructor, this, globalThis, process,
    // import, a name in [ ] after a value, { }, backticks, backslashes, / (a regular expression or a comment), a line break.
    // require is taken for the one shape require('<package>/package.json'): JSON is read, never run.
    private static final Set<String> JS_NAMES = Set.of("console", "log", "error", "JSON", "stringify", "parse", "Math", "floor", "ceil", "round", "trunc", "max", "min", "abs",
            "pow", "sqrt", "Number", "String", "Boolean", "BigInt", "asUintN", "asIntN", "Array", "from", "isArray", "of", "map", "filter", "reduce", "join", "length", "slice",
            "split", "trim", "toFixed", "toString", "padStart", "padEnd", "includes", "indexOf", "sort", "reverse", "concat", "forEach", "some", "every", "find", "flat",
            "push", "pop", "repeat", "startsWith", "endsWith", "toUpperCase", "toLowerCase", "charAt", "at", "Date", "now", "toISOString", "parseInt", "parseFloat",
            "isNaN", "isInteger", "isFinite", "MAX_SAFE_INTEGER", "new", "typeof", "true", "false", "null", "undefined", "NaN", "Infinity", "version", "name", "a", "b",
            "c", "e", "i", "k", "n", "s", "v", "x", "y");
    private static final Pattern JS_PACKAGE_JSON = Pattern.compile("require\\((['\"])[A-Za-z0-9@_.-]+(/[A-Za-z0-9@_.-]+)*/package\\.json\\1\\)");
    private static final Pattern JS_TOKEN = Pattern.compile("\\s+|'[^'\\\\]*'|\"[^\"\\\\]*\"|[0-9][0-9a-fA-FxXn_]*(?:\\.[0-9]+)?(?![A-Za-z0-9_$])|([A-Za-z_$][A-Za-z0-9_$]*)|(\\[)|[(),.;:?=<>!+*%&|^~\\]-]");

    static boolean plainJs(String code) {
        if (code.length() > 2000 || !code.chars().allMatch(ch -> ch >= ' ' && ch < 127)) return false;
        Matcher m = JS_TOKEN.matcher(JS_PACKAGE_JSON.matcher(code).replaceAll("0"));
        int at = 0;
        char last = '(';
        while (at < m.regionEnd()) {
            m.region(at, m.regionEnd());
            if (!m.lookingAt()) return false;
            if (m.group(1) != null && !JS_NAMES.contains(m.group(1))) return false;
            if (m.group(2) != null && "(,=[:?".indexOf(last) < 0) return false; // [ after a value reads a name the guard cannot see
            if (!m.group().isBlank()) last = m.group().charAt(m.group().length() - 1);
            at = m.end();
        }
        return true;
    }

    // What java loads before or beside the program it is given: the entries of its class and module path, agents, and files of
    // more JVM options. Code from there runs like a script, so nobody may have to guess what it is.
    private static final Set<String> CLASS_PATHS = Set.of("java", "javac", "jshell", "kotlin", "scala", "groovy");
    private static final Set<String> JAVA_PATHS = Set.of("-cp", "-classpath", "--class-path", "--classpath", "-p", "--module-path", "--upgrade-module-path", "--patch-module",
            "-Djava.class.path", "-processorpath", "--processor-path", "--processor-module-path");
    private static final Pattern JAVA_AGENT = Pattern.compile("(?s)-(?:javaagent|agentpath):([^=]*)(=.*)?");
    private static final Pattern JAVA_BOOT = Pattern.compile("(?s)-Xbootclasspath(?:/[ap])?:(.*)");
    private static final Pattern JAVA_OPTION_FILE = Pattern.compile("(?s)-XX:(?:Flags|VMOptionsFile)=(.*)");
    // these take options and files in any order; the others stop at the program they run, and what follows are its words
    private static final Set<String> NO_PROGRAM = Set.of("javac", "jshell");

    Decision javaLoads(String name, List<String> args) {
        Decision result = null;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (name.equals("javac") && a.startsWith("-J")) a = a.substring(2); // an option of the java that javac runs on
            int eq = a.indexOf('=');
            String option = eq < 0 ? a : a.substring(0, eq);
            Matcher agent = JAVA_AGENT.matcher(a), boot = JAVA_BOOT.matcher(a), file = JAVA_OPTION_FILE.matcher(a);
            if (JAVA_PATHS.contains(option) && (eq > 0 || i + 1 < args.size())) {
                String value = eq > 0 ? a.substring(eq + 1) : args.get(++i);
                if (option.equals("--patch-module")) value = value.substring(value.indexOf('=') + 1); // MODULE=PATH
                result = strictest(result, classPath(value));
            } else if (agent.matches()) result = strictest(result, loaded(agent.group(1)));
            else if (boot.matches()) result = strictest(result, classPath(boot.group(1)));
            else if (file.matches()) result = strictest(result, loaded(file.group(1)));
            else if (name.equals("java") && a.startsWith("@") && a.length() > 1) result = strictest(result, file(a.substring(1))); // JDK_JAVA_OPTIONS=@FILE
            else if (NO_PROGRAM.contains(name) || a.startsWith("$")) continue; // java $JAVA_OPTS -cp DIR Main: a variable may hold options, or nothing
            else if (JAVA_VALUES.contains(a) || a.equals("-d") && i + 1 < args.size() && !args.get(i + 1).startsWith("-")) i++; // scala -d OUT
            else if (a.equals("-jar") || a.equals("-m") || a.equals("--module") || !a.startsWith("-")) break;
        }
        return result;
    }

    /** The strictest answer for the entries of a class path. */
    Decision classPath(String value) {
        Decision result = Decision.allow();
        for (String entry : Guard.classPathEntries(value, sdlc.util.Proc.WINDOWS)) if (!entry.isBlank()) result = result.strictest(loaded(entry));
        return result;
    }

    private Decision loaded(String typed) {
        String here = g.folders.base().toString();
        String entry = typed.replace("$(pwd)", here).replace("`pwd`", here).replace("$PWD", here).replace("${PWD}", here).replace("$(git rev-parse --show-toplevel)", g.root.toString());
        if (entry.indexOf('$') >= 0 || entry.indexOf('`') >= 0) return Decision.ask("the line names what java loads and runs through a variable or a command's output, which the guard cannot see. "
                + "To go on without a question, write the path out in the command.");
        boolean jars = entry.endsWith("/*") || entry.endsWith("\\*") || entry.equals("*"); // DIR/*: every jar in DIR
        String word = !jars ? entry : entry.length() == 1 ? "." : entry.substring(0, entry.length() - 1);
        try {
            String path = ShellRules.expandHome(word);
            if (downloaded(path)) return Decision.allow();
            String rel = g.files.relative(path);
            boolean outside = outside(rel);
            boolean archive = word.toLowerCase(Locale.ROOT).matches(".*\\.(jar|zip|jmod)");
            Path scratch = outside ? g.scratch.within(word) : null;
            if (scratch != null) {
                // What the agent compiles in its scratch folder runs as mvn test does in a copy there. A jar outside build output came from elsewhere.
                boolean built = ShellRules.BUILD_OUTPUT.matcher(scratch.toString().replace('\\', '/').replaceFirst("(?s)^.*?/scratchpad(/|$)", "")).matches();
                if (built || !jars && !archive && !Files.isRegularFile(scratch)) return Decision.allow();
                if (jars) return Decision.ask("`" + SafeOut.oneLine(entry) + "` names jars of the scratch folder, and nobody has reviewed them. Approve only if you know them.");
            }
            Path led = outside || ShellRules.BUILD_OUTPUT.matcher(rel).matches() ? null : linkedOutside(g.folders.resolve(path));
            if (led != null) return loaded(led + (jars ? "/*" : ""));
            if (!outside && archive && committed(rel)) return Decision.allow();
            // a folder of the project, also one that the line makes first; a draft is none
            if (outside || archive || rel.startsWith(".sdlc/") && !Files.isDirectory(g.root.resolve(rel)) || Files.isRegularFile(g.root.resolve(rel))) return file(word);
            if (rel.startsWith(".sdlc/")) return Decision.ask("`" + SafeOut.oneLine(entry) + "` is a folder of agent drafts, so nobody has reviewed the classes java loads from it. Approve only if you know them.");
            return jars ? jarsOf(rel, word) : Decision.allow();
        } catch (InvalidPathException e) {
            return Decision.ask("`" + SafeOut.oneLine(entry) + "` names what java loads and runs, and the guard cannot read it as a path. Approve only if you know what is there.");
        }
    }

    // The real place of a file or folder of the project that a link on the way leads out of it, or null.
    private Path linkedOutside(Path path) {
        try {
            Path real = Folders.real(path.toAbsolutePath().normalize()), root = Folders.real(g.root);
            return real == null || root == null || real.startsWith(root) ? null : real;
        } catch (IOException e) {
            return null; // a broken link: nothing to load
        }
    }

    // Committed, and the same on disk. Asked for a whole folder at once: a class path may name hundreds of jars of one folder.
    private boolean committed(String rel) {
        return !rel.startsWith(".sdlc/") && g.repo.committed(rel.contains("/") ? rel.substring(0, rel.lastIndexOf('/')) : "").contains(rel);
    }

    private Decision jarsOf(String rel, String word) {
        Path folder = g.root.resolve(rel);
        if (!Files.isDirectory(folder) || ShellRules.BUILD_OUTPUT.matcher(rel).matches()) return Decision.allow();
        Decision result = Decision.allow();
        try (var files = Files.list(folder)) {
            List<String> names = files.map(sdlc.util.Fs::name).filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".jar")).sorted().toList();
            for (String n : names) {
                if (committed(rel.isEmpty() ? n : rel + "/" + n)) continue;
                result = result.strictest(file((word.equals(".") ? "" : word) + n));
                if (result.kind() != Decision.Kind.ALLOW) return result;
            }
            return result;
        } catch (IOException | java.io.UncheckedIOException e) {
            return Decision.ask("`" + SafeOut.oneLine(word) + "*` names jars the guard cannot list. Approve only if you know them.");
        }
    }

    private static final List<String> CACHES = List.of(".m2/repository", ".gradle/caches", ".ivy2/cache", ".cache/coursier", "Library/Caches/Coursier");
    // where the system's own packages put their jars; only its administrator writes there
    private static final List<String> SYSTEM = sdlc.util.Proc.WINDOWS ? List.of() : List.of("/usr/share", "/usr/lib");

    // The libraries that build tools keep in the home folder, and those of the system: the project's own build loads them too, and no agent may write there.
    private boolean downloaded(String path) {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) return false;
        try {
            Path real = Folders.real(g.folders.resolve(path).toAbsolutePath().normalize());
            if (real != null && SYSTEM.stream().anyMatch(real::startsWith)) return true;
            for (String cache : CACHES) {
                Path folder = Path.of(home, cache).toAbsolutePath().normalize();
                if (real != null && real.startsWith(java.util.Objects.requireNonNull(Folders.real(folder)))) return true;
            }
        } catch (IOException e) {
            return false; // a broken link on the way
        }
        return false;
    }

    Decision scriptFile(String cmd, List<String> args) {
        String name = ShellRules.baseName(cmd);
        Decision d = program(cmd, args);
        Decision loads = CLASS_PATHS.contains(name) ? javaLoads(name, args) : null;
        return loads == null || loads.kind() == Decision.Kind.ALLOW ? d : strictest(d, loads);
    }

    private Decision program(String cmd, List<String> args) {
        String name = interpreter(ShellRules.baseName(cmd));
        if (INLINE.contains(name) || name.equals("java")) {
            boolean java = name.equals("java"), source = false; // java --source 21 FILE runs a file of any name
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i);
                if (a.startsWith("--") && name.equals("node")) a = dashes(a);
                source |= java && (a.equals("--source") || a.startsWith("--source="));
                if (takesNextWord(name, a)) {
                    i++;
                    continue;
                }
                if (a.equals("-jar")) return i + 1 < args.size() ? unlessAllowed(file(args.get(i + 1))) : null;
                int eq = a.startsWith("--") ? a.indexOf('=') : -1;
                String option = eq < 0 ? a : a.substring(0, eq);
                if (LOADS.contains(option) && (eq > 0 || i + 1 < args.size())) {
                    String v = eq > 0 ? a.substring(eq + 1) : args.get(++i);
                    if (v.matches("(?is)\\s*data:.*")) return inline(name);
                    v = ShellRules.fileAddress(v, sdlc.util.Proc.WINDOWS);
                    Decision d = LOADS_PATH.contains(option) || v.matches("(?s)([./~]|[A-Za-z]:[/\\\\]).*") ? unlessAllowed(file(v)) : null;
                    if (d != null) return d;
                    continue;
                }
                if (a.equals("-")) return inline(name); // python3 - <<'EOF': the code comes on the line itself
                if (java && a.equals("-m") || name.startsWith("python") && PYTHON_MODULE.matcher(a).matches()) return null; // a module: what follows are its words
                if (a.startsWith("-")) continue;
                boolean runner = name.equals("deno") || name.equals("bun");
                if (runner && i == 0 && Set.of("run", "test", "x").contains(a)) continue;
                if (java && a.startsWith("$") && !a.endsWith(".java")) continue; // java $JAVA_OPTS -jar FILE
                if (java && !source && !a.endsWith(".java")) return null;
                if (runner && !(a.contains("/") || a.contains("."))) return null;
                return unlessAllowed(file(a, java || runner || name.equals("node")));
            }
            return null;
        }
        return programFile(cmd);
    }

    // Read from the text: Windows has no folder of the repository on another drive, and takes /tmp/x for a path without its drive.
    public static boolean outside(String rel) {
        return rel.matches("(?s)(\\.\\.|/|[A-Za-z]:).*");
    }

    /** A program named with a path, whatever its name is: null when it may run. */
    Decision programFile(String cmd) {
        if (cmd.endsWith("/")) return null; // a word that ends in / names a folder, and the shell runs no folder
        if (cmd.contains("/") || cmd.contains("\\")) {
            String path = ShellRules.expandHome(cmd).replace('\\', '/');
            boolean temp = path.startsWith("/tmp/") || path.startsWith("/var/tmp/") || path.startsWith("/dev/shm/")
                    || inTempFolder(path);
            if (!outside(g.files.relative(path)) || temp || SCRIPT_FILE.matcher(path).matches()) return unlessAllowed(file(cmd));
        }
        return null;
    }

    // By either name of the folder: RUNNER~1 is runneradmin on Windows, and /var is /private/var on a Mac.
    private static boolean inTempFolder(String path) {
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        if (path.startsWith(temp.toString().replace('\\', '/'))) return true;
        try {
            return path.startsWith(temp.toRealPath().toString().replace('\\', '/'));
        } catch (IOException e) {
            return false; // no such folder
        }
    }

    private static Decision unlessAllowed(Decision d) {
        return d.kind() == Decision.Kind.ALLOW ? null : d;
    }

    Decision file(String word) {
        return file(word, false);
    }

    // test: the program is one that runs the project's tests, so a new test file needs no question: the project's own test command runs it as well.
    private Decision file(String word, boolean test) {
        String rel = g.files.relative(ShellRules.expandHome(word));
        String why;
        if (word.equals("/dev/null")) return Decision.allow(); // make -pn -f /dev/null: an empty file
        if (outside(rel)) {
            Decision scratch = g.scratch.run(word);
            if (scratch != null) return scratch;
            why = "is outside the repository";
        } else if (SafeOut.breaksLine(rel)) {
            why = "has a line break or a control character in its name (shown as ?)";
        } else {
            if (Files.isDirectory(g.root.resolve(rel)) || ShellRules.BUILD_OUTPUT.matcher(rel).matches() && !rel.startsWith(".sdlc/")) return Decision.allow();
            if (rel.startsWith(".sdlc/")) why = "is an agent draft";
            else if (!g.repo.inHead(rel)) {
                if (test && inScope(rel) && isTest(rel) && g.files.writeTargets(ShellRules.expandHome(word)).size() == 1) return Decision.allow(); // one name: no link on the way
                why = "is not a committed file of this repository";
            } else if (g.repo.changedSinceHead(rel) && !inScope(rel)) why = g.cfg.workflow() ? "was changed outside the task scope" : "was changed since the last commit";
            else if (!inScope(rel) && g.folders.writes(g.files.writeTargets(ShellRules.expandHome(word)))) why = "is written by this line before it runs";
            else return Decision.allow();
        }
        return Decision.ask("`" + SafeOut.oneLine(word) + "` " + why + ", so nobody has reviewed what it runs (it could read secrets or edit files the guard protects). Approve only if you read it." + g.scratch.wayOn());
    }

    // What the agent may edit now: the files of its task, or the project's code where no workflow gives out tasks.
    private boolean inScope(String rel) {
        Work.Task task = g.task();
        return task != null ? Glob.any(task.scope(), rel) : !g.cfg.workflow() && Glob.any(g.cfg.list("paths.code"), rel);
    }

    private boolean isTest(String rel) {
        return g.cfg.list("tests.codeExtensions").contains(rel.substring(rel.lastIndexOf('.') + 1)) && Glob.any(g.cfg.list("paths.test"), rel);
    }

    Decision packageRunner(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        boolean npx = name.equals("npx") || name.equals("pnpx") || name.equals("bunx");
        String sub = c.firstArg();
        boolean exec = name.equals("npm") && sub.equals("exec") || (name.equals("pnpm") || name.equals("yarn")) && sub.equals("dlx") || name.equals("bun") && sub.equals("x");
        if (!npx && !exec) return null;
        List<String> rest = npx ? args : args.subList(1, args.size());
        boolean download = sub.equals("dlx");
        String pkg = null;
        for (int i = 0; i < rest.size() && pkg == null; i++) {
            String a = rest.get(i);
            if (a.equals("-c") || a.equals("--call")) return i + 1 < rest.size() ? shell.check(rest.get(i + 1)) : null;
            if (a.equals("-p") || a.equals("--package")) {
                download = true;
                i++;
            } else if (a.startsWith("--package=") || a.equals("-y") || a.equals("--yes")) {
                download = true;
            } else if (!a.startsWith("-")) {
                pkg = a;
            }
        }
        if (pkg == null) return null;
        String scoped = pkg.startsWith("@") ? pkg.substring(pkg.indexOf('/') + 1) : pkg;
        String bin = scoped.indexOf('@') > 0 ? scoped.substring(0, scoped.indexOf('@')) : scoped;
        boolean local = !bin.contains("/") && installed(bin);
        if (!download && local) return null;
        return Decision.ask("`" + name + " " + SafeOut.oneLine(pkg) + "` downloads and runs a package that is not installed in this project. Approve only if you know the package.");
    }

    private boolean installed(String bin) {
        try {
            return g.folders.bases().stream().map(b -> b.resolve("node_modules/.bin"))
                    .anyMatch(bins -> Files.exists(bins.resolve(bin)) || Files.exists(bins.resolve(bin + ".cmd")));
        } catch (InvalidPathException e) { // a name Windows holds no file of, as one with a line break: no such package is installed
            return false;
        }
    }
}
