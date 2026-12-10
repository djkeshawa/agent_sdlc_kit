package sdlc.guard;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.core.Work;
import sdlc.util.Glob;
import sdlc.util.SafeOut;

final class RunRules {
    private static final Set<String> SHELLS = Set.of("bash", "sh", "zsh", "dash", "ksh", "ash", "hush", "mksh", "rbash", "rksh", "yash", "posh", "lksh", "pdksh", "tcsh", "csh", "fish");
    private static final Set<String> POWERSHELLS = Set.of("powershell", "pwsh");
    private static final Set<String> TEXT_RUNNERS = Set.of("tmux", "screen", "parallel", "sg");
    private static final Set<String> INLINE = Set.of("node", "python", "python3", "perl", "ruby", "deno", "bun", "php");
    private static final Pattern SCRIPT_FILE = Pattern.compile("(?i).*\\.(sh|bash|zsh|py|js|mjs|cjs|ts|rb|pl|php|ps1|bat|cmd)$");

    private final Guard g;
    private final ShellRules shell;
    private final BuildRules build;

    RunRules(Guard g, ShellRules shell, BuildRules build) {
        this.g = g;
        this.shell = shell;
        this.build = build;
    }

    Decision nested(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        if (SHELLS.contains(name)) {
            int i = -1;
            for (int k = 0; k < args.size() && i < 0; k++) if (args.get(k).matches("^-[a-zA-Z]*c[a-zA-Z]*$")) i = k;
            if (i >= 0) return i + 1 < args.size() ? shell.check(args.get(i + 1)) : Decision.allow();
            for (int k = 0; k < args.size(); k++) {
                if (args.get(k).startsWith("-") || args.get(k).startsWith("+")) continue;
                List<String> script = new ArrayList<>(args.subList(k, args.size()));
                if (build.isTool(script.get(0))) return build.check(script.subList(1, script.size()));
                return file(script.get(0));
            }
            return Decision.ask("`" + name + "` reads its commands from what is typed or piped into it; the guard cannot see them. Give the command with -c, or approve only if you know what is piped in.");
        }
        if (name.equals("source") || name.equals(".")) return args.isEmpty() ? Decision.allow() : file(args.get(0));
        if (POWERSHELLS.contains(name)) {
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i).toLowerCase(Locale.ROOT);
                if ((a.equals("-command") || a.equals("-c")) && i + 1 < args.size()) return shell.check(String.join(" ", args.subList(i + 1, args.size())));
                if (a.equals("-encodedcommand") || a.equals("-enc") || a.equals("-e")) return Decision.deny("encoded PowerShell commands cannot be checked.");
            }
            return Decision.allow();
        }
        if (name.equals("cmd")) {
            for (int i = 0; i < args.size(); i++) {
                if (args.get(i).equalsIgnoreCase("/c") || args.get(i).equalsIgnoreCase("/k")) return shell.check(String.join(" ", args.subList(i + 1, args.size())));
            }
            return Decision.allow();
        }
        if (name.equals("eval")) return shell.check(String.join(" ", args));
        // trap ACTION SIGNAL...: the action runs later in the same shell (at EXIT, on ERR, before each command for DEBUG), as eval does;
        // one word alone names a signal to reset, - resets, -l and -p print
        if (name.equals("trap")) {
            int k = 0;
            for (; k < args.size() && args.get(k).startsWith("-") && !args.get(k).equals("-"); k++) {
                if (args.get(k).equals("--")) {
                    k++;
                    break;
                }
                if (args.get(k).contains("l") || args.get(k).contains("p")) return null;
            }
            return args.size() - k >= 2 && !args.get(k).equals("-") ? shell.check(args.get(k)) : null;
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
        if (words.denied()) return words;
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
        Decision unread = Decision.ask("`expect` drives other programs and answers their questions; the guard cannot check its script. Approve only if you read it.");
        return result == null ? unread : result.denied() ? result : result.strictest(unread);
    }

    private Decision socat(List<String> args) {
        Decision result = null;
        for (String a : args) {
            java.util.regex.Matcher m = Pattern.compile("(?is)^(exec|system|shell):(.*)$").matcher(a);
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
            result = result.strictest(a.chars().anyMatch(Character::isWhitespace) ? shell.check(a) : shell.command(args.subList(k, args.size())));
            if (!a.chars().anyMatch(Character::isWhitespace) && !(k > 0 && args.get(k - 1).startsWith("-"))) break;
        }
        return result;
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

    Decision inlineCode(ShellCommand c) {
        String name = c.name();
        if (INLINE.contains(name) && c.args().stream().anyMatch(a -> a.equals("-e") || a.equals("--eval") || a.equals("-p") || a.equals("--print") || a.equals("-c") || a.equals("eval")
                || a.startsWith("--eval=") || a.startsWith("--print=")
                || inGroup(name, a))) {
            return Decision.ask("`" + name + "` runs inline code the guard cannot check (it could write files outside the task or read secrets). Approve only if you read the code.");
        }
        if (INLINE.contains(name) && readsProgram(c.args())) {
            return Decision.ask("`" + name + "` with no script reads the code it runs from its input (a pipe, a redirection), which the guard cannot see. "
                    + "Put the code in a file, or approve only if you read it.");
        }
        return null;
    }

    private static final java.util.regex.Pattern REDIRECT = java.util.regex.Pattern.compile("^[0-9]*(>>?|>\\||&>>?|<>|>&|<&)$");

    // An interpreter given no script (or - as its script) and nothing that ends it early (--version, --help) runs what it reads
    // from its input.
    private static boolean readsProgram(List<String> args) {
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (REDIRECT.matcher(a).matches()) {
                k++;
                continue;
            }
            if (a.equals("-")) return true;
            if (Set.of("-V", "--version", "-v", "-h", "--help", "-?", "-VV", "--help-env", "--help-xoptions", "--help-all").contains(a)) return false;
            // node's own test runner and package scripts: they run files the run rules check, not the input
            if (a.equals("--test") || a.startsWith("--test=") || a.equals("--run") || a.startsWith("--run=")) return false;
            if (!a.startsWith("-")) return false;
        }
        return true;
    }

    // One-letter options in a group (perl -ne, python3 -Bc, php -r): the letters that run code, and those whose value is the rest
    // of the word (perl -i.bak, -Mstrict), after which no letter is an option.
    private static final java.util.Map<String, String[]> GROUPS = java.util.Map.of("perl", new String[] {"eE", "iIMmxCdDV"}, "ruby", new String[] {"e", "IrxCEFiKTW"},
            "python", new String[] {"c", "WXmQ"}, "python3", new String[] {"c", "WXmQ"}, "node", new String[] {"ep", "rC"}, "php", new String[] {"rRBE", "dcfzt"});

    private static boolean inGroup(String name, String a) {
        String[] letters = GROUPS.get(name);
        if (letters == null || !a.startsWith("-") || a.startsWith("--")) return false;
        for (int p = 1; p < a.length(); p++) {
            if (letters[0].indexOf(a.charAt(p)) >= 0) return true;
            if (letters[1].indexOf(a.charAt(p)) >= 0) return false;
        }
        return false;
    }

    // Files and command lines other programs run, which the run rules check like a script: the makefile make reads (-f, or the one
    // in the folder -C names), cmake's script (-P) and project (CMakeLists.txt), a shell's startup file (--rcfile) and the options
    // that change its patterns (-O extglob), the commands tar, zip and man run (--to-command, -I, -TT, -P), and what python -m runs.
    Decision programFiles(ShellCommand c) {
        String name = c.name();
        List<String> args = c.plainArgs();
        Decision d = null;
        switch (name) {
            case "make", "gmake", "bmake" -> {
                java.nio.file.Path dir = g.folders.base();
                List<String> files = new ArrayList<>();
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    String file = null, into = null;
                    if (a.startsWith("--")) {
                        file = valued(a, args, k, "\0", List.of("--file", "--makefile"));
                        into = valued(a, args, k, "\0", List.of("--directory"));
                        if ((file != null || into != null) && !a.contains("=")) k++;
                    } else if (a.startsWith("-")) {
                        // a group of one-letter options: -f and -C take the rest of the word or the next word; -I, -j, -l, -o, -W and
                        // -O take a value too, which ends the group
                        for (int p = 1; p < a.length(); p++) {
                            char o = a.charAt(p);
                            if ("fC".indexOf(o) >= 0) {
                                String v = p + 1 < a.length() ? a.substring(p + 1) : k + 1 < args.size() ? args.get(++k) : "";
                                if (o == 'f') file = v;
                                else into = v;
                                break;
                            }
                            if ("IjloWO".indexOf(o) >= 0) break;
                        }
                    }
                    if (file != null) files.add(dir.resolve(ShellRules.expandHome(file)).normalize().toString());
                    if (into != null) dir = dir.resolve(ShellRules.expandHome(into)).normalize();
                }
                if (files.isEmpty()) {
                    for (String n : List.of("GNUmakefile", "makefile", "Makefile")) {
                        if (Files.exists(dir.resolve(n))) {
                            files.add(dir.resolve(n).toString());
                            break;
                        }
                    }
                }
                for (String f : files) if (!f.endsWith("/-") && !f.startsWith("/dev/")) d = strictest(d, unlessAllowed(file(f)));
                d = strictest(d, makeVariables(name, c.raw()));
            }
            case "cmake" -> {
                if (!args.isEmpty() && args.get(0).equals("-E")) {
                    d = cmakeTool(args.subList(1, args.size()));
                    break;
                }
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    String script = valued(a, args, k, "-P", List.of());
                    String cache = valued(a, args, k, "-C", List.of());
                    String source = valued(a, args, k, "-S", List.of());
                    if (script != null) d = strictest(d, unlessAllowed(file(script)));
                    if (cache != null) d = strictest(d, unlessAllowed(file(cache)));
                    if (source != null) d = strictest(d, project(source));
                    if ((script != null || cache != null || source != null) && a.length() == 2) k++;
                    else if (!a.startsWith("-")) d = strictest(d, project(a));
                }
                d = strictest(d, cmakeBuild(args));
            }
            case "tar", "gtar", "bsdtar" -> {
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    String action = longValue(a, args, k, "--checkpoint-action", 14);
                    if (action != null && action.startsWith("exec=")) d = strictest(d, shell.check(action.substring(5)));
                    for (String[] o : new String[][] {{"--to-command", "5"}, {"--use-compress-program", "5"}, {"--info-script", "6"}, {"--new-volume-script", "6"},
                            {"--rsh-command", "4"}}) {
                        String line = longValue(a, args, k, o[0], Integer.parseInt(o[1]));
                        if (line != null) d = strictest(d, shell.check(line));
                    }
                    // -I and -F take a program; in a group of one-letter options the value is the rest of the word or the next word
                    if (a.startsWith("-") && !a.startsWith("--") && a.matches("^-[A-Za-z]*[IF].*$")) {
                        int at = Math.min(a.indexOf('I') < 0 ? a.length() : a.indexOf('I'), a.indexOf('F') < 0 ? a.length() : a.indexOf('F'));
                        if (at + 1 < a.length()) d = strictest(d, shell.check(a.substring(at + 1)));
                        if (k + 1 < args.size()) d = strictest(d, shell.check(args.get(k + 1)));
                    }
                }
            }
            case "zip" -> {
                for (int k = 0; k < args.size(); k++) {
                    String line = args.get(k).equals("-TT") && k + 1 < args.size() ? args.get(k + 1) : longValue(args.get(k), args, k, "--unzip-command", 4);
                    if (line != null) d = strictest(d, shell.check(line));
                }
                for (String[] o : WriteRules.zipOptions(args)) if ((o[0].equals("-TT") || o[0].equals("--unzip-command")) && o[1] != null) d = strictest(d, shell.check(o[1]));
            }
            case "man" -> {
                for (int k = 0; k < args.size(); k++) {
                    String line = valued(args.get(k), args, k, "-P", List.of("--pager"));
                    if (line != null) d = strictest(d, shell.check(line));
                }
            }
            case "python", "python3" -> d = module(args);
            case "less", "more" -> {
                if (args.stream().anyMatch(a -> a.startsWith("--lesskey") || a.matches("^-[^-]*k.*$"))) {
                    d = Decision.ask("`" + name + "` reads key bindings from a file (-k, --lesskey-src), whose #env section can set LESSOPEN, a command less runs. "
                            + "Approve only if you read that file.");
                }
            }
            case "pytest", "py.test" -> d = tests("pytest", args);
            case "node" -> {
                if (args.stream().anyMatch(a -> a.equals("--test") || a.startsWith("--test="))) d = buildFiles("node --test", g.folders.base(), NODE_FILES.or(f -> f.matches("^(.*/)?(test|tests)/.*\\.[cm]?[jt]sx?$|.*[-_.]test\\.[cm]?[jt]sx?$")));
                if (args.stream().anyMatch(a -> a.equals("--run") || a.startsWith("--run="))) d = strictest(d, buildFiles("node --run", g.folders.base(), NODE_FILES));
            }
            case "rg" -> {
                // --pre runs a program on every file rg searches: a file of the agent's, or a shell or interpreter, which then runs
                // each file searched as a script
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    if (a.equals("--")) break;
                    String pre = a.equals("--pre") ? (k + 1 < args.size() ? args.get(k + 1) : "") : a.startsWith("--pre=") ? a.substring(6) : null;
                    if (pre == null || pre.isEmpty()) continue;
                    if (pre.contains("/") || pre.contains("\\")) d = strictest(d, unlessAllowed(file(pre)));
                    else if (!Set.of("cat", "zcat", "gzcat", "bzcat", "xzcat", "zstdcat", "lz4cat", "pdftotext", "gunzip", "unxz", "unzstd", "bunzip2").contains(ShellRules.baseName(pre))) {
                        d = strictest(d, Decision.ask("`rg --pre " + SafeOut.oneLine(pre) + "` runs that program on every file it searches (a shell or an interpreter runs "
                                + "each as a script), which the guard does not read. Approve only if you know it."));
                    }
                }
            }
            case "npm", "pnpm", "yarn", "bun" -> {
                d = buildFiles(name, folder(args, List.of("--prefix", "-C", "--dir", "--cwd"), false), NODE_FILES);
                // the shell the scripts run in, the options node starts with, and a settings file that can name either
                for (int k = 0; k < args.size(); k++) {
                    String shellFile = valued(args.get(k), args, k, "\0", List.of("--script-shell"));
                    String options = valued(args.get(k), args, k, "\0", List.of("--node-options"));
                    String settings = valued(args.get(k), args, k, "\0", List.of("--userconfig", "--globalconfig"));
                    if (shellFile != null && (shellFile.contains("/") || shellFile.contains("\\"))) d = strictest(d, unlessAllowed(file(shellFile)));
                    else if (shellFile != null && !shellFile.matches("^(sh|bash|dash|zsh|ksh|cmd(\\.exe)?|pwsh|powershell(\\.exe)?)$")) {
                        d = strictest(d, Decision.ask("`" + name + " --script-shell " + SafeOut.oneLine(shellFile) + "` runs the scripts with a program the guard does not "
                                + "know. Approve only if you know it."));
                    }
                    if (options != null && List.of(options.trim().split("\\s+")).stream().anyMatch(o -> o.matches("^(-r|--require|--import|--loader|--experimental-loader)(=.*)?$"))) {
                        d = strictest(d, Decision.ask("`" + name + " --node-options` loads a script into every node program the scripts start, which the guard does not read. "
                                + "Approve only if you read it."));
                    }
                    if (settings != null) d = strictest(d, unlessAllowed(file(settings)));
                    // npm init runs the file of --init-module to make package.json
                    String init = valued(args.get(k), args, k, "\0", List.of("--init-module", "--init.module"));
                    if (init != null) d = strictest(d, unlessAllowed(file(init)));
                }
                // installing a folder or a packed file runs its install scripts: one outside the repository, or not reviewed, needs a person
                String verb = args.stream().filter(x -> !x.startsWith("-")).findFirst().orElse("");
                if (Set.of("install", "i", "add", "ci", "isntall", "in").contains(verb)) {
                    for (String a : args.subList(args.indexOf(verb) + 1, args.size())) {
                        if (a.startsWith("-")) continue;
                        String v = a.startsWith("file:") ? a.substring(5) : a;
                        if (!(v.startsWith(".") || v.startsWith("/") || v.startsWith("~") || a.startsWith("file:"))) continue;
                        java.nio.file.Path p = g.folders.base().resolve(ShellRules.expandHome(v).replace('\\', '/')).normalize();
                        d = strictest(d, Files.isDirectory(p) || !v.matches(".*\\.(tgz|tar\\.gz|tar)$") ? buildFiles(name + " install", p, NODE_FILES) : unlessAllowed(file(v)));
                    }
                }
            }
            case "gradle", "gradlew" -> {
                // a build or settings file named elsewhere: its folder is the build's
                d = strictest(d, buildFiles(name, folder(args, List.of("-b", "--build-file", "-c", "--settings-file"), true), GRADLE_FILES));
                for (int k = 0; k < args.size(); k++) {
                    String init = valued(args.get(k), args, k, "-I", List.of("--init-script"));
                    if (init != null) d = strictest(d, unlessAllowed(file(init)));
                    // the user home of gradle holds init.d scripts and gradle.properties, which the build runs and reads
                    String home = valued(args.get(k), args, k, "-g", List.of("--gradle-user-home"));
                    if (home != null) {
                        d = strictest(d, Decision.ask("`" + name + " " + args.get(k) + "` makes gradle run the init scripts and read the settings of `" + SafeOut.oneLine(home)
                                + "`, and write its caches there, which the guard does not read. Approve only if you know that folder."));
                    }
                }
                d = strictest(d, buildFiles(name, folder(args, List.of("-p", "--project-dir"), false), GRADLE_FILES));
            }
            case "mvn", "mvnw" -> d = buildFiles(name, folder(args, List.of("-f", "--file"), true), MAVEN_FILES);
            case "ninja" -> {
                d = buildFiles(name, folder(args, List.of("-C"), false), f -> f.endsWith(".ninja"));
                // the build file of -f holds the commands ninja runs
                for (int k = 0; k < args.size(); k++) {
                    String build = valued(args.get(k), args, k, "-f", List.of());
                    if (build != null) d = strictest(d, unlessAllowed(file(build)));
                }
            }
            // ctest runs the tests its CTestTestfile.cmake lists (in --test-dir) and the script of -S; cpack the config of --config
            case "ctest", "cpack" -> {
                java.util.function.Predicate<String> cmakeFiles = f -> f.endsWith(".cmake") || f.matches("^(.*/)?CMakeLists\\.txt$");
                d = buildFiles(name, folder(args, List.of("--test-dir"), false), cmakeFiles);
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    // ctest's --config (-C) is a build configuration (Release), cpack's a file
                    String script = valued(a, args, k, "\0", name.equals("ctest") ? List.of("--script", "--script-new-process") : List.of("--config"));
                    if (script == null && name.equals("ctest") && a.matches("^-S[PR]?$") && k + 1 < args.size()) script = args.get(k + 1);
                    if (name.equals("ctest") && a.equals("--build-and-test")) {
                        d = strictest(d, Decision.ask("`ctest --build-and-test` configures and builds a project and runs a command of its own, which the guard does "
                                + "not read. Run cmake and ctest in steps, or approve if you know the project."));
                    }
                    if (script != null) d = strictest(d, unlessAllowed(file(script.replaceFirst(",.*$", ""))));
                }
            }
            // the interpreter a venv or a uv run is made with: an installed one is free; one in a folder the agent may write unseen runs as code
            case "uv", "virtualenv" -> {
                for (int k = 0; k < args.size(); k++) {
                    String python = valued(args.get(k), args, k, "-p", List.of("--python"));
                    if (python != null && (python.contains("/") || python.contains("\\") || python.contains("$") || python.contains("`"))) d = strictest(d, interpreter(name, python));
                }
                if (name.equals("uv")) d = strictest(d, pythonProject(name, args));
            }
            case "poetry", "pdm", "hatch", "rye" -> d = pythonProject(name, args);
            // the toolchain file names the folder of the rustc and cargo that run (path = "..."), for every command of rustup's proxies
            case "rustc", "rustdoc", "rustfmt", "rustup", "cargo-clippy", "cargo-fmt", "clippy-driver" -> d = buildFiles(name, g.folders.base(), RUST_TOOLCHAIN);
            // linters and formatters load the plugins their settings name: Python modules, JavaScript files
            case "mypy", "dmypy", "flake8", "pylint" -> d = buildFiles(name, g.folders.base(), PY_LINT_FILES);
            case "eslint", "prettier", "stylelint" -> d = buildFiles(name, g.folders.base(), JS_LINT_FILES);
            // ruff's settings turn fixing on (fix = true), whatever the command says
            case "ruff" -> d = buildFiles(name, g.folders.base(), f -> f.matches("^(.*/)?(\\.?ruff\\.toml|pyproject\\.toml)$"));
            // golangci-lint's settings name where it writes its reports (output.formats.*.path), and --config names another settings file
            case "golangci-lint" -> {
                d = buildFiles(name, g.folders.base(), GO_LINT_FILES);
                for (int k = 0; k < args.size(); k++) {
                    String config = valued(args.get(k), args, k, "-c", List.of("--config"));
                    if (config != null && !config.isEmpty() && !config.equals("/dev/null")) d = strictest(d, unlessAllowed(file(config)));
                }
            }
            // composer runs the scripts of composer.json (composer test, run-script, the install hooks)
            case "composer" -> d = buildFiles(name, folder(args, List.of("-d", "--working-dir"), false), f -> f.matches("^composer\\.json$"));
            case "rake" -> d = buildFiles(name, folder(args, List.of("-C", "--directory"), false), RAKE_FILES);
            case "bundle" -> d = buildFiles(name, folder(args, List.of("--gemfile"), true), RAKE_FILES.or(f -> f.matches("^(Gemfile|gems\\.rb|\\.bundle/.*)$")));
            case "go" -> {
                String sub = args.stream().filter(a -> !a.startsWith("-")).findFirst().orElse("");
                if (Set.of("test", "generate", "run").contains(sub)) d = buildFiles("go " + sub, folder(args, List.of("-C"), false), f -> f.endsWith(".go"));
                // the packages or files it is given: one outside the repository is a build nobody reviewed
                if (Set.of("test", "generate", "run").contains(sub)) {
                    List<String> rest = args.subList(args.indexOf(sub) + 1, args.size());
                    boolean first = true;
                    // the value of a flag given as its own word (-coverprofile /tmp/c.out, -run TestX) is not a package
                    Set<String> bools = Set.of("v", "race", "cover", "short", "failfast", "json", "c", "i", "x", "n", "a", "work", "trimpath", "benchmem", "modcacherw",
                            "msan", "asan", "linkshared", "buildvcs", "fullpath");
                    for (int k = 0; k < rest.size(); k++) {
                        String a = rest.get(k);
                        if (a.equals("-args") || a.equals("--args")) break;
                        if (a.startsWith("-")) {
                            String flag = a.replaceFirst("^--?", "").replaceFirst("^test\\.", "");
                            if (!flag.contains("=") && !bools.contains(flag) && !a.equals("--")) k++;
                            continue;
                        }
                        if (a.endsWith(".go") || first && (a.contains("/") || a.startsWith("."))) {
                            java.nio.file.Path p = g.folders.base().resolve(ShellRules.expandHome(a.replaceFirst("/\\.\\.\\.$", "")).replace('\\', '/')).normalize();
                            java.nio.file.Path dir = a.endsWith(".go") && p.getParent() != null ? p.getParent() : p;
                            d = strictest(d, buildFiles("go " + sub, dir, f -> f.endsWith(".go")));
                        }
                        if (sub.equals("run") && !a.endsWith(".go")) break;
                        first = sub.equals("run") ? false : first;
                    }
                }
                // -exec runs the test binary through a command, -toolexec runs every compiler step through one, -vettool is the vet program
                for (String a : args) {
                    String flag = a.replaceFirst("^--?", "-").replaceFirst("=.*$", "");
                    if (Set.of("-exec", "-toolexec", "-vettool", "-overlay", "-modfile").contains(flag)) {
                        d = strictest(d, Decision.ask("`go " + flag + "` runs a command the guard does not read around the build or its tests. Approve only if you know it."));
                    }
                }
            }
            case "cargo" -> {
                d = buildFiles(name, g.folders.base(), RUST_TOOLCHAIN);
                String sub = args.stream().filter(a -> !a.startsWith("-") && !a.startsWith("+")).findFirst().orElse("");
                if (Set.of("build", "b", "test", "t", "run", "r", "check", "c", "bench", "clippy", "doc", "d", "install").contains(sub)) {
                    d = strictest(d, buildFiles("cargo " + sub, folder(args, List.of("--manifest-path"), true), f -> f.endsWith(".rs") || f.matches("^(.*/)?Cargo\\.toml$|^\\.cargo/.*")));
                }
                // --config KEY=VALUE can name the compiler, its wrapper, a linker or a runner; --config FILE is such settings in a file
                for (int k = 0; k < args.size(); k++) {
                    String config = valued(args.get(k), args, k, "\0", List.of("--config"));
                    if (config == null) continue;
                    // net.*, http.* and term.* name no program
                    if (config.contains("=") && config.trim().matches("(?s)^(net|http|term)\\.[A-Za-z0-9_.-]+\\s*=.*") && !config.contains("$") && !config.contains("`")) continue;
                    if (config.contains("=")) {
                        d = strictest(d, Decision.ask("`cargo --config " + SafeOut.oneLine(config) + "` sets cargo's settings on the line, which can name a program it runs "
                                + "(rustc-wrapper, linker, runner). Approve only if you know the setting."));
                    } else {
                        d = strictest(d, unlessAllowed(file(config)));
                    }
                }
            }
            case "dotnet" -> {
                String sub = args.stream().filter(a -> !a.startsWith("-")).findFirst().orElse("");
                if (Set.of("build", "test", "run", "pack", "publish", "msbuild").contains(sub)) {
                    d = buildFiles("dotnet " + sub, folder(args, List.of("--project"), true), f -> f.matches(".*\\.(csproj|fsproj|vbproj|props|targets|cs|fs|vb)$"));
                }
            }
            case "gem" -> {
                // gem build runs the gemspec, Ruby code: the one named, or those of the folder
                if (!args.isEmpty() && args.get(0).equals("build")) {
                    String spec = args.subList(1, args.size()).stream().filter(a -> !a.startsWith("-")).findFirst().orElse(null);
                    d = spec != null ? unlessAllowed(file(spec)) : buildFiles("gem build", g.folders.base(), f -> f.endsWith(".gemspec"));
                }
            }
            case "pandoc" -> {
                // a lua filter runs inside pandoc; a filter named with a path is a program
                for (int k = 0; k < args.size(); k++) {
                    String a = args.get(k);
                    boolean lua = a.equals("-L") || a.equals("--lua-filter") || a.startsWith("--lua-filter=") || a.startsWith("-L") && a.length() > 2;
                    boolean filter = a.equals("-F") || a.equals("--filter") || a.startsWith("--filter=") || a.startsWith("-F") && a.length() > 2;
                    if (!lua && !filter) continue;
                    String v = a.contains("=") ? a.substring(a.indexOf('=') + 1) : a.length() > 2 && !a.startsWith("--") ? a.substring(2) : k + 1 < args.size() ? args.get(++k) : "";
                    if (lua || v.contains("/") || v.contains("\\") || v.contains(".")) d = strictest(d, unlessAllowed(file(v)));
                }
            }
            case "tox" -> d = buildFiles(name, folder(args, List.of("-c"), true), f -> f.matches("^(tox\\.ini|pyproject\\.toml|setup\\.cfg|setup\\.py)$"));
            case "nox" -> d = buildFiles(name, folder(args, List.of("-f", "--noxfile"), true), f -> f.equals("noxfile.py"));
            case "just" -> d = buildFiles(name, folder(args, List.of("-f", "--justfile", "-d", "--working-directory"), false), f -> f.matches("(?i)^\\.?justfile$"));
            case "task" -> d = buildFiles(name, folder(args, List.of("-d", "--dir"), false), f -> f.matches("^Taskfile(\\.dist)?\\.ya?ml$"));
            case "invoke", "inv" -> d = buildFiles(name, g.folders.base(), f -> f.equals("tasks.py"));
            case "pip", "pip3" -> d = pipBuild(name, args);
            default -> {
            }
        }
        d = strictest(d, codeRunner(name, args));
        if (WriteRules.JDK_TOOLS.contains(name)) {
            // options read from a file (@file, -XX:VMOptionsFile, -XX:Flags), which can be any option of the program: one nobody reviewed asks
            for (String a : args) {
                String o = a.startsWith("-J") ? a.substring(2) : a;
                String from = o.startsWith("@") && o.length() > 1 ? o.substring(1)
                        : o.matches("(?i)^-XX:(VMOptionsFile|Flags)=.+") ? o.substring(o.indexOf('=') + 1) : null;
                if (from != null) d = strictest(d, unlessAllowed(file(from)));
            }
        }
        if (SHELLS.contains(name)) {
            // the shell's own options, up to the script or -c's command
            for (int k = 0; k < args.size() && (args.get(k).startsWith("-") || args.get(k).startsWith("+")); k++) {
                String a = args.get(k);
                if ((a.equals("--rcfile") || a.equals("--init-file")) && k + 1 < args.size()) d = strictest(d, file(args.get(++k)));
                if (a.matches("^-[a-zA-Z]*c[a-zA-Z]*$")) break;
                if (a.matches("^[-+][a-zA-Z]*O$")) {
                    d = strictest(d, Decision.ask("`" + name + " " + a + "` turns on a shell option (such as extglob or nocaseglob) that changes what its patterns match, "
                            + "which the guard does not follow. Approve only if no guardrail file can match."));
                }
            }
        }
        return d;
    }

    // Other programs that run code: the JDK's jshell and jrunscript, m4 (esyscmd), a debugger's command files (gdb -x, whose shell
    // command runs anything), and interpreters of other languages. Code given on the line (-e, -ex, --eval) or read from the input
    // (no file, -, /dev/stdin) needs a person; a file of code is checked like a script.
    private record Runner(Set<String> code, Set<String> files, Set<String> valued, boolean operands) {
    }

    private static final java.util.Map<String, Runner> RUNNERS = java.util.Map.ofEntries(
            java.util.Map.entry("jshell", new Runner(Set.of(), Set.of("--startup"), Set.of("--class-path", "-cp", "--module-path", "--add-modules", "--add-exports", "--feedback",
                    "--execution", "-R", "-J", "-C"), true)),
            java.util.Map.entry("jrunscript", new Runner(Set.of("-e"), Set.of("-f"), Set.of("-cp", "-classpath", "-l", "-J"), true)),
            java.util.Map.entry("m4", new Runner(Set.of(), Set.of("-R", "--reload-state"), Set.of("-D", "-U", "-I", "-o", "-d", "-l", "-L", "-F", "-t", "--define", "--undefine",
                    "--include", "--error-output", "--debug", "--arglength", "--nesting-limit", "--freeze-state", "--trace", "--debugfile"), true)),
            java.util.Map.entry("gdb", new Runner(Set.of("-ex", "--ex", "-eval-command", "--eval-command", "-iex", "--init-eval-command"),
                    Set.of("-x", "--x", "-command", "--command", "-ix", "--init-command"), Set.of(), false)),
            java.util.Map.entry("lldb", new Runner(Set.of("-o", "--one-line", "-O", "--one-line-before-file", "-k", "--one-line-on-crash"),
                    Set.of("-s", "--source", "-S", "--source-before-file", "-K", "--source-on-crash"), Set.of(), false)),
            java.util.Map.entry("lua", new Runner(Set.of("-e"), Set.of(), Set.of("-l"), true)),
            java.util.Map.entry("luajit", new Runner(Set.of("-e"), Set.of(), Set.of("-l", "-b", "-j", "-O"), true)),
            java.util.Map.entry("tclsh", new Runner(Set.of(), Set.of(), Set.of("-encoding"), true)),
            java.util.Map.entry("expect", new Runner(Set.of("-c"), Set.of("-f"), Set.of(), true)),
            java.util.Map.entry("rscript", new Runner(Set.of("-e"), Set.of(), Set.of(), true)),
            java.util.Map.entry("julia", new Runner(Set.of("-e", "-E", "--eval", "--print"), Set.of("-L", "--load"), Set.of("-p", "--procs", "-t", "--threads", "-J", "--sysimage", "--project"), true)),
            java.util.Map.entry("groovy", new Runner(Set.of("-e"), Set.of(), Set.of("-cp", "-classpath", "--classpath", "-D"), true)),
            java.util.Map.entry("guile", new Runner(Set.of("-c", "-e"), Set.of("-l", "-s"), Set.of("-L", "-C", "-x"), true)),
            java.util.Map.entry("sbcl", new Runner(Set.of("--eval"), Set.of("--load", "--script"), Set.of("--core", "--dynamic-space-size"), true)),
            java.util.Map.entry("octave", new Runner(Set.of("--eval"), Set.of(), Set.of("-p", "--path"), true)),
            java.util.Map.entry("gnuplot", new Runner(Set.of("-e"), Set.of(), Set.of(), true)),
            java.util.Map.entry("osascript", new Runner(Set.of("-e"), Set.of(), Set.of("-l", "-s"), true)));
    private static final Set<String> JSHELL_STARTS = Set.of("DEFAULT", "PRINTING", "JAVASE", "TOOLING");

    private Decision codeRunner(String name, List<String> args) {
        Runner r = RUNNERS.get(name.toLowerCase(Locale.ROOT));
        if (r == null) return null;
        if (args.stream().anyMatch(a -> Set.of("--version", "-version", "-v", "-V", "--help", "-help", "-h", "-?").contains(a))) return null;
        Decision d = null;
        boolean code = false;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (REDIRECT.matcher(a).matches() || a.matches("^[0-9]*<$")) {
                k++;
                continue;
            }
            String flag = a.startsWith("--") && a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
            String value = a.startsWith("--") && a.contains("=") ? a.substring(a.indexOf('=') + 1) : null;
            if (r.code().contains(flag)) {
                return Decision.ask("`" + name + " " + SafeOut.oneLine(flag) + "` runs code given on the line, which may write any file or run any command (m4's esyscmd, "
                        + "gdb's shell). Approve only if you read it.");
            }
            if (r.files().contains(flag)) {
                if (value == null) value = k + 1 < args.size() ? args.get(++k) : "";
                if (name.equals("jshell") && JSHELL_STARTS.contains(value)) continue;
                d = strictest(d, input(name, value));
                code = true;
            } else if (r.valued().contains(flag) && value == null) {
                k++;
            } else if (!a.startsWith("-") || a.equals("-")) {
                if (!r.operands()) continue;
                d = strictest(d, input(name, a));
                code = true;
                // an interpreter's first word is its script; the rest are the script's own words (m4 reads them all as its input)
                if (!name.equals("m4")) break;
            }
        }
        // a debugger not in batch mode reads its commands from the input when that is no terminal
        boolean batch = args.stream().anyMatch(a -> Set.of("-batch", "--batch", "-b").contains(a) && !(name.equals("gdb") && a.equals("-b")));
        if (!r.operands() && !batch) {
            return Decision.ask("`" + name + "` without --batch reads its commands from its input, and its shell command runs anything. Run it with --batch and "
                    + "a command file, or approve only if you know what it reads.");
        }
        if (!code && r.operands()) {
            return Decision.ask("`" + name + "` with no file reads the code it runs from its input (a pipe, a redirection), which the guard cannot see. "
                    + "Put the code in a file, or approve only if you read it.");
        }
        return d;
    }

    private Decision input(String name, String file) {
        if (file.equals("-") || file.startsWith("/dev/stdin") || file.startsWith("/dev/fd/") || file.startsWith("/proc/self/fd/")) {
            return Decision.ask("`" + name + "` reads the code it runs from its input, which the guard cannot see. Put the code in a file, or approve only if you read it.");
        }
        return unlessAllowed(file(file));
    }

    // cmake -E <tool>: the tools that change files are read as the commands that do the same (rm, cp, mv, ln, mkdir, touch, tar),
    // those that run a command as that command; the rest only show or compare. A tool the guard does not know needs a person.
    private static final Set<String> CMAKE_READERS = Set.of("cat", "compare_files", "echo", "echo_append", "environment", "capabilities", "md5sum", "sha1sum",
            "sha224sum", "sha256sum", "sha384sum", "sha512sum", "sleep", "true", "false", "help");

    private Decision cmakeTool(List<String> args) {
        if (args.isEmpty()) return null;
        String tool = args.get(0);
        List<String> ops = args.subList(1, args.size());
        if (CMAKE_READERS.contains(tool)) return null;
        List<String> as = new ArrayList<>();
        switch (tool) {
            case "rm", "remove" -> as.add("rm");
            case "remove_directory" -> as.addAll(List.of("rm", "-rf"));
            case "make_directory" -> as.addAll(List.of("mkdir", "-p"));
            case "touch", "touch_nocreate" -> as.add("touch");
            case "copy", "copy_if_different" -> as.addAll(List.of("cp", "-r"));
            case "copy_directory", "copy_directory_if_different" -> {
                // copies what each folder holds into the last one, as cp -r folder/. does
                as.addAll(List.of("cp", "-r"));
                for (int k = 0; k < ops.size(); k++) as.add(k < ops.size() - 1 && !ops.get(k).startsWith("-") ? ops.get(k).replaceAll("/+$", "") + "/." : ops.get(k));
                return shell.command(as);
            }
            case "rename" -> as.add("mv");
            case "create_symlink" -> as.addAll(List.of("ln", "-s"));
            case "create_hardlink" -> as.add("ln");
            case "tar" -> as.add("tar");
            case "env" -> as.add("env");
            case "time" -> {
            }
            default -> {
                return Decision.ask("`cmake -E " + SafeOut.oneLine(tool) + "` is a tool of cmake's the guard does not read (chdir runs a command in another folder). "
                        + "Approve only if you know what it changes.");
            }
        }
        as.addAll(ops);
        return as.isEmpty() ? null : shell.command(as);
    }

    // The value of an option given as -X value, -Xvalue, --long value or --long=value; null when the word is not that option.
    private static String valued(String a, List<String> args, int k, String shortName, List<String> longs) {
        if (a.equals(shortName)) return k + 1 < args.size() ? args.get(k + 1) : "";
        if (a.startsWith(shortName) && !a.startsWith("--") && a.length() > 2) return a.substring(2);
        for (String l : longs) {
            if (a.equals(l)) return k + 1 < args.size() ? args.get(k + 1) : "";
            if (a.startsWith(l + "=")) return a.substring(l.length() + 1);
        }
        return null;
    }

    // A long option that the program takes by any start of its name of min letters or more, with its value after = or as the next word.
    private static String longValue(String a, List<String> args, int k, String full, int min) {
        if (!a.startsWith("--") || !GitRules.abbrev(a, full, min)) return null;
        if (a.contains("=")) return a.substring(a.indexOf('=') + 1);
        return k + 1 < args.size() ? args.get(k + 1) : "";
    }

    // The CMakeLists.txt of a project folder cmake configures, which runs as cmake code.
    private Decision project(String dir) {
        java.nio.file.Path lists = g.folders.base().resolve(ShellRules.expandHome(dir)).normalize().resolve("CMakeLists.txt");
        return Files.exists(lists) ? unlessAllowed(file(lists.toString())) : null;
    }

    // Modules of python -m that only run tests, tools or the files the build runs; those that run a file the guard checks it as a
    // script (cProfile x.py); any other module needs a person, as it may run code the guard does not read (timeit "code").
    private static final Set<String> SAFE_MODULES = Set.of("pytest", "unittest", "venv", "pip", "json.tool", "py_compile", "compileall", "mypy", "black", "ruff", "flake8",
            "pylint", "isort", "tox", "nox", "build", "ensurepip", "pyright");
    private static final Set<String> FILE_MODULES = Set.of("cProfile", "profile", "trace", "pdb", "runpy", "coverage", "doctest");

    private Decision module(List<String> args) {
        String mod = null;
        int at = -1;
        for (int k = 0; k < args.size() && mod == null; k++) {
            String a = args.get(k);
            if (!a.startsWith("-")) return null;
            if (a.equals("-m") && k + 1 < args.size()) {
                mod = args.get(k + 1);
                at = k + 2;
            } else if (a.startsWith("-m") && a.length() > 2) {
                mod = a.substring(2);
                at = k + 1;
            } else if (inGroup("python", a)) {
                return null;
            }
        }
        if (mod == null) return null;
        // python -m puts the folder it runs in first on the path it imports from: a file there by the module's name runs instead
        Decision shadow = shadowed(mod);
        if (shadow != null) return shadow;
        shadow = besideModules(g.folders.base(), "python -m " + mod);
        if (shadow != null) return shadow;
        // the linters load the plugins their settings name
        if (Set.of("mypy", "flake8", "pylint").contains(mod)) return buildFiles("python -m " + mod, g.folders.base(), PY_LINT_FILES);
        if (SAFE_MODULES.contains(mod)) return tests(mod, args.subList(Math.min(at, args.size()), args.size()));
        if (FILE_MODULES.contains(mod)) {
            Decision d = null;
            for (int k = at; k < args.size(); k++) {
                String a = args.get(k);
                if (a.equals("-m")) return Decision.ask("`python -m " + SafeOut.oneLine(mod) + " -m` runs another module, which the guard does not follow. Approve only if you know it.");
                if (a.startsWith("-") || mod.equals("coverage") && Set.of("run", "debug").contains(a)) continue;
                d = unlessAllowed(file(a));
                break;
            }
            return d;
        }
        return Decision.ask("`python -m " + SafeOut.oneLine(mod) + "` runs a module the guard does not know, which may run code it does not read (a file, or text such as "
                + "timeit's). Approve only if you know what it runs.");
    }

    // Variables given to make on its line or before it: SHELL and .SHELLFLAGS change what runs every recipe, MAKEFILES and MAKEFLAGS
    // add makefiles and options, and a value with the shell's own characters becomes a command where the makefile uses the variable
    // ($(CC), and make's own rules). A value that names a file is checked as a script; plain values (CC=clang, CFLAGS="-O2 -g") pass.
    private Decision makeVariables(String name, List<String> raw) {
        Decision d = null;
        for (String w : raw) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?s)^([A-Za-z_.][A-Za-z0-9_.]*)\\s*[:+?!]?=(.*)$").matcher(w);
            if (!m.matches()) continue;
            String variable = m.group(1), value = m.group(2);
            if (Set.of("SHELL", ".SHELLFLAGS", "MAKESHELL", "MAKEFILES", "MAKEFLAGS", "MFLAGS", "GNUMAKEFLAGS", ".RECIPEPREFIX").contains(variable)
                    || value.matches("(?s).*[;&|`$()<>\\n\\\\'\"].*")) {
                return Decision.ask("`" + name + " " + SafeOut.oneLine(variable) + "=" + ShellRules.brief(value) + "` changes what the recipes run (a variable a recipe uses "
                        + "becomes part of its command), which the guard does not read. Approve only if you know what it runs.");
            }
            for (String part : value.trim().split("\\s+")) {
                if ((part.contains("/") || part.startsWith(".")) && !part.startsWith("-") && Files.isRegularFile(g.folders.base().resolve(ShellRules.expandHome(part)))) {
                    d = strictest(d, unlessAllowed(file(part)));
                }
            }
        }
        return d;
    }

    // python puts the folder of the script, or for -m the folder it runs in, first on the path it imports from: a file there
    // nobody reviewed (argparse.py) runs in place of a module the program imports, whatever it is called.
    Decision besideModules(java.nio.file.Path folder, String what) {
        List<java.nio.file.Path> there = new ArrayList<>();
        try (java.util.stream.Stream<java.nio.file.Path> list = Files.list(folder)) {
            list.filter(p -> String.valueOf(p.getFileName()).endsWith(".py") || Files.isRegularFile(p.resolve("__init__.py"))).forEach(there::add);
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
        g.folders.written().stream().filter(p -> folder.equals(p.getParent()) && String.valueOf(p.getFileName()).endsWith(".py")).forEach(there::add);
        for (java.nio.file.Path p : there) {
            java.nio.file.Path f = Files.isDirectory(p) ? p.resolve("__init__.py") : p;
            boolean written = g.folders.written().contains(p);
            if (written || unlessAllowed(file(f.toString())) != null) {
                return Decision.ask("`" + what + "` imports modules from `" + SafeOut.oneLine(g.files.relative(folder.toString())) + "` first, where `"
                        + SafeOut.oneLine(String.valueOf(p.getFileName())) + "` was made or changed outside the task and would run in place of a module of that name. "
                        + "Approve only if you read it.");
            }
        }
        return null;
    }

    private Decision shadowed(String mod) {
        String top = mod.contains(".") ? mod.substring(0, mod.indexOf('.')) : mod;
        java.nio.file.Path here = g.folders.base();
        boolean there = Files.exists(here.resolve(top + ".py")) || Files.isDirectory(here.resolve(top))
                || g.folders.written().stream().anyMatch(p -> here.equals(p.getParent()) && Set.of(top + ".py", top).contains(String.valueOf(p.getFileName())));
        if (!there) return null;
        return Decision.ask("`python -m " + SafeOut.oneLine(mod) + "` would run `" + SafeOut.oneLine(top) + "` from this folder, not the module, as python imports from the "
                + "folder it runs in first. Approve only if you know that file.");
    }

    // The files that describe a build, which its tool runs as code: package.json's scripts and the settings that change how they run
    // (.npmrc's script-shell), a Gradle or Maven build, build.ninja, a Rakefile, go's and cargo's sources, test files of node.
    private static final java.util.function.Predicate<String> NODE_FILES = f -> f.matches("^(package\\.json|\\.npmrc|\\.yarnrc(\\.yml)?|\\.pnpmfile\\.cjs|"
            + "bunfig\\.toml|pnpm-workspace\\.yaml|[^/]*\\.config\\.[cm]?[jt]s)$") || f.matches("^(.*/)?(__tests__/.*|[^/]*\\.(test|spec)\\.[cm]?[jt]sx?)$");
    private static final java.util.function.Predicate<String> GRADLE_FILES = f -> f.matches(".*\\.gradle(\\.kts)?$|^(buildSrc|gradle)/.*|^gradle\\.properties$");
    private static final java.util.function.Predicate<String> MAVEN_FILES = f -> f.matches("^(.*/)?pom\\.xml$|^\\.mvn/.*");
    private static final java.util.function.Predicate<String> RAKE_FILES = f -> f.matches("^([Rr]akefile(\\.rb)?|rakelib/.*\\.rake)$");

    // The folder a build tool works in: the value of one of its options (a file's folder, where the option names a file), else the
    // folder the command runs in.
    private java.nio.file.Path folder(List<String> args, List<String> options, boolean fileOrFolder) {
        java.nio.file.Path dir = g.folders.base();
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            for (String o : options) {
                String v = a.equals(o) ? k + 1 < args.size() ? args.get(k + 1) : null : a.startsWith(o + "=") ? a.substring(o.length() + 1) : null;
                if (v == null) continue;
                try {
                    java.nio.file.Path p = dir.resolve(ShellRules.expandHome(v).replace('\\', '/')).normalize();
                    dir = fileOrFolder && !Files.isDirectory(p) && p.getParent() != null ? p.getParent() : p;
                } catch (RuntimeException e) {
                    return dir;
                }
            }
        }
        return dir;
    }

    private static final java.util.function.Predicate<String> RUST_TOOLCHAIN = f -> f.matches("^(.*/)?rust-toolchain(\\.toml)?$");
    // the files a Python project's build runs: its settings and setup, and Python modules (an in-tree build backend, backend-path)
    private static final java.util.function.Predicate<String> PY_PROJECT = f -> f.matches("^(.*/)?(pyproject\\.toml|setup\\.py|setup\\.cfg|hatch\\.toml|pdm\\.toml|Pipfile)$|.*\\.py$");
    private static final java.util.function.Predicate<String> PY_LINT_FILES = f -> f.matches("^(.*/)?(mypy\\.ini|\\.mypy\\.ini|setup\\.cfg|tox\\.ini|pyproject\\.toml|\\.flake8|"
            + "\\.pylintrc|pylintrc)$|.*\\.py$");
    private static final java.util.function.Predicate<String> GO_LINT_FILES = f -> f.matches("^(.*/)?\\.golangci\\.(ya?ml|toml|json)$");
    private static final java.util.function.Predicate<String> JS_LINT_FILES = f -> f.matches("^(.*/)?(package\\.json|\\.(eslintrc|prettierrc|stylelintrc)(\\.[a-z0-9]+)?)$|.*\\.[cm]?[jt]sx?$");

    // pip install, wheel and download of a folder build it: they run its setup.py or the build its pyproject.toml names
    private Decision pipBuild(String name, List<String> args) {
        Decision d = null;
        String verb = args.stream().filter(x -> !x.startsWith("-")).findFirst().orElse("");
        if (!Set.of("install", "wheel", "download").contains(verb)) return null;
        Set<String> valued = Set.of("-r", "--requirement", "-c", "--constraint", "-w", "--wheel-dir", "-d", "--dest", "-t", "--target", "--prefix", "--root",
                "-i", "--index-url", "--extra-index-url", "-f", "--find-links", "--src", "--cache-dir", "--platform", "--python-version", "--implementation",
                "--abi", "--log", "--proxy", "--retries", "--timeout", "--exists-action", "--trusted-host", "--cert", "--client-cert", "--global-option",
                "--config-settings", "-C", "--progress-bar", "--upgrade-strategy", "--only-binary", "--no-binary", "--python");
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (valued.contains(a)) k++;
            else if (!a.startsWith("-") && !a.equals(verb) && (a.startsWith(".") || a.startsWith("/") || a.startsWith("~"))) {
                d = strictest(d, buildFiles(name + " " + verb, g.folders.base().resolve(ShellRules.expandHome(a)).normalize(), PY_PROJECT));
            }
        }
        return d;
    }

    // uv, poetry, pdm, hatch and rye build and install the project of their folder for most commands (uv run and sync, poetry
    // install and build, hatch run): its build backend runs, which may be a module in the folder (backend-path). uv run with
    // --no-project or --no-sync before its command builds nothing.
    private Decision pythonProject(String name, List<String> args) {
        Set<String> globalValued = Set.of("--directory", "--project", "-C", "-P", "--cache-dir", "--config-file", "--color", "--python-preference", "-c", "--config",
                "-e", "--env", "--data-dir", "--pyproject", "--allow-insecure-host", "--index-url", "--default-index");
        int at = -1;
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (!a.startsWith("-")) {
                at = k;
                break;
            }
            if (globalValued.contains(a) || name.equals("pdm") && a.equals("-p")) k++;
        }
        if (at < 0) return null;
        String sub = args.get(at);
        List<String> rest = args.subList(at + 1, args.size());
        if (name.equals("uv") && sub.equals("pip")) return pipBuild("uv pip", rest);
        if (name.equals("uv") && sub.equals("tool") && !rest.isEmpty() && rest.get(0).equals("install")) return pipBuild("uv tool", rest);
        Set<String> builds = switch (name) {
            case "uv" -> Set.of("sync", "build", "run", "add", "remove", "lock", "export", "tree", "version");
            case "poetry" -> Set.of("install", "build", "sync", "add", "update", "remove", "lock");
            case "pdm" -> Set.of("install", "sync", "build", "add", "update", "remove", "lock");
            case "hatch" -> Set.of("build", "run", "shell", "test", "env", "fmt", "version", "clean");
            default -> Set.of("sync", "build", "run", "add", "remove", "lock", "test", "install");
        };
        java.nio.file.Path dir = switch (name) {
            case "uv" -> folder(args, List.of("--directory", "--project"), false);
            case "poetry" -> folder(args.subList(0, at), List.of("-C", "--directory", "-P", "--project"), false);
            case "pdm" -> folder(args.subList(0, at), List.of("-p", "--project"), false);
            case "rye" -> folder(args, List.of("--pyproject"), true);
            default -> g.folders.base();
        };
        // a project in a folder outside the repository: nobody reviewed its build, nor the tests or scripts it runs
        if (g.files.relative(dir.toString()).startsWith("..")) return buildFiles(name + " " + sub, dir, f -> true);
        if (!builds.contains(sub)) return null;
        if (name.equals("uv") && sub.equals("run")) {
            Set<String> runValued = Set.of("--with", "-w", "--with-editable", "--with-requirements", "--python", "-p", "--package", "--extra", "--group", "--only-group",
                    "--no-group", "--env-file", "--directory", "--project", "--index", "--index-url", "--extra-index-url", "--find-links", "-f", "--cache-dir",
                    "--config-file", "--color", "--python-preference", "--no-binary-package", "--no-build-package", "--refresh-package", "--reinstall-package",
                    "--upgrade-package", "-P", "--exclude-newer", "--link-mode", "--compile-bytecode", "--index-strategy", "--keyring-provider", "--resolution",
                    "--prerelease", "--fork-strategy", "--config-setting", "-C", "--no-build-isolation-package", "--default-index", "--allow-insecure-host");
            for (int k = 0; k < rest.size(); k++) {
                String a = rest.get(k);
                if (!a.startsWith("-") || a.equals("--")) break;
                if (Set.of("--no-project", "--no-sync", "--script", "--isolated").contains(a)) return null;
                if (runValued.contains(a)) k++;
            }
        }
        return buildFiles(name + " " + sub, dir, PY_PROJECT);
    }

    // cmake --preset reads CMakePresets.json, whose toolchain and cache files run as cmake code; a build folder's CMakeCache.txt can
    // name files cmake includes when it configures (or reconfigures on cmake --build): those run as code too.
    private Decision cmakeBuild(List<String> args) {
        Decision d = null;
        boolean preset = false;
        List<String> dirs = new ArrayList<>(List.of("."));
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (a.equals("--preset") || a.startsWith("--preset=") || a.equals("--workflow") || a.startsWith("--list-presets")) preset = true;
            String b = valued(a, args, k, "-B", List.of("--build"));
            if (b != null) dirs.add(b);
            else if (!a.startsWith("-")) dirs.add(a);
        }
        if (preset) d = buildFiles("cmake --preset", g.folders.base(), f -> f.matches("^(CMakePresets|CMakeUserPresets)\\.json$|.*\\.cmake$|^(.*/)?CMakeLists\\.txt$"));
        java.util.regex.Pattern runs = java.util.regex.Pattern.compile("^(CMAKE_PROJECT_?[A-Za-z0-9_]*_INCLUDE(_BEFORE)?|CMAKE_TOOLCHAIN_FILE|CMAKE_USER_MAKE_RULES_OVERRIDE[A-Z_]*"
                + "|[A-Za-z0-9_]*_COMPILER_LAUNCHER|CMAKE_[A-Z]+_COMPILER|CMAKE_MAKE_PROGRAM|CMAKE_MODULE_PATH|CMAKE_[A-Z_]*_LINKER_LAUNCHER)(:[A-Z]+)?=(?<value>.*)$");
        for (String dir : dirs) {
            java.nio.file.Path cache;
            try {
                cache = g.folders.base().resolve(ShellRules.expandHome(dir).replace('\\', '/')).normalize().resolve("CMakeCache.txt");
            } catch (RuntimeException e) {
                continue;
            }
            if (!Files.isRegularFile(cache)) continue;
            List<String> lines;
            try {
                lines = Files.readAllLines(cache, java.nio.charset.StandardCharsets.UTF_8);
            } catch (Exception e) {
                return Decision.ask("the guard cannot read `" + SafeOut.oneLine(cache.toString()) + "`, whose settings can name files cmake runs. Approve only if you know them.");
            }
            for (String line : lines) {
                java.util.regex.Matcher m = runs.matcher(line.trim());
                if (!m.matches() || m.group("value").isBlank()) continue;
                for (String v : m.group("value").split(";")) {
                    if (v.isBlank() || v.endsWith("-NOTFOUND")) continue;
                    // an installed compiler or tool (/usr/bin/cc) is free; one in the repository or a folder the agent writes runs as code
                    if (!new WriteRules(g).outsideTheProject(v.trim()) || v.trim().endsWith(".cmake")) d = strictest(d, unlessAllowed(file(v.trim())));
                }
            }
        }
        return d;
    }

    // A build tool runs the files that describe the build: one made or changed since the last commit, outside the task's scope (or
    // with no task), needs a person, as for a makefile, since the guard does not read what it runs.
    private Decision buildFiles(String tool, java.nio.file.Path dir, java.util.function.Predicate<String> runs) {
        List<String> changed = g.repo.dirty(true, false);
        if (changed == null) return Decision.ask("the guard cannot tell from git which build files `" + tool + "` would run. Approve only if you know them.");
        if (dir.normalize().toString().replace('\\', '/').equals("/dev/null")) return null;
        String here = g.files.relative(dir.toString());
        if (here.equals("..") || here.startsWith("../")) {
            return Decision.ask("`" + SafeOut.oneLine(tool) + "` builds or runs the project in `" + SafeOut.oneLine(dir.toString()) + "`, outside the repository, whose build "
                    + "files the guard does not read (they could edit files the guard protects). Approve only if you know that project.");
        }
        Work.Task task = g.task();
        // the files the line itself writes before the tool runs count as changed
        changed = new ArrayList<>(changed);
        for (java.nio.file.Path w : g.folders.written()) {
            String rel = g.files.relative(w.toString());
            if (!rel.startsWith("..") && !changed.contains(rel)) changed.add(rel);
        }
        for (String f : changed) {
            String inner = here.isEmpty() || here.equals(".") ? f : f.startsWith(here + "/") ? f.substring(here.length() + 1) : null;
            if (inner == null || !runs.test(inner)) continue;
            if (task != null && Glob.any(task.scope(), f)) continue;
            return Decision.ask("`" + SafeOut.oneLine(tool) + "` runs `" + SafeOut.oneLine(f) + "`, made or changed since the last commit outside the task's scope, which the "
                    + "guard does not read (it could edit files the guard protects). Approve only if you read it.");
        }
        return null;
    }

    // The test runners run the test files they find (and pytest its conftest.py): one the agent changed or made needs a person, as
    // the guard does not read it.
    Decision tests(String runner, List<String> args) {
        if (!Set.of("pytest", "unittest", "py.test").contains(runner)) return null;
        // test files, a rootdir, a config or a start folder outside the repository (pytest /tmp/x/test_x.py, cd /tmp/x && pytest): nobody
        // reviewed those tests, and the guard does not read them
        List<String> inputs = new ArrayList<>();
        Set<String> valued = Set.of("-k", "-m", "-p", "-o", "-n", "-r", "-W", "--tb", "--maxfail", "--deselect", "--ignore", "--ignore-glob", "--junitxml", "--junit-xml",
                "--basetemp", "--cov", "--cov-report", "--cov-config", "--durations", "--log-level", "--log-file", "--log-cli-level", "--color", "--capture", "--import-mode",
                "--override-ini", "--count", "--timeout", "--dist", "--numprocesses");
        Set<String> places = Set.of("-c", "--config-file", "--rootdir", "--confcutdir", "-s", "--start-directory", "-t", "--top-level-directory");
        for (int k = 0; k < args.size(); k++) {
            String a = args.get(k);
            if (a.equals("--")) continue;
            if (places.contains(a) && k + 1 < args.size()) inputs.add(args.get(++k));
            else if (a.startsWith("--") && a.contains("=") && places.contains(a.substring(0, a.indexOf('=')))) inputs.add(a.substring(a.indexOf('=') + 1));
            else if (a.startsWith("-")) {
                if (valued.contains(a)) k++;
            } else if (!Set.of("discover").contains(a)) inputs.add(a);
        }
        java.nio.file.Path base = g.folders.base();
        if (g.files.relative(base.toString()).startsWith("..")) return buildFiles(runner, base, f -> true);
        for (String in : inputs) {
            String v = in.replaceFirst("::.*$", "");
            if (v.equals("/dev/null")) continue;
            if (!(v.contains("/") || v.contains("\\") || v.startsWith("~") || v.startsWith(".") || v.endsWith(".py"))) continue;
            java.nio.file.Path at;
            try {
                at = base.resolve(ShellRules.expandHome(v)).normalize();
            } catch (RuntimeException e) {
                return Decision.ask("`" + runner + "` is given `" + SafeOut.oneLine(in) + "`, a place the guard cannot read. Approve only if you know it.");
            }
            String rel = g.files.relative(at.toString());
            if (rel.equals("..") || rel.startsWith("../")) {
                return Decision.ask("`" + runner + "` runs the tests in `" + SafeOut.oneLine(in) + "`, outside the repository, which nobody reviewed and the guard does not "
                        + "read (they could edit files the guard protects). Approve only if you read them.");
            }
        }
        List<String> changed = g.repo.dirty(true, false);
        if (changed == null) return Decision.ask("the guard cannot tell from git which test files `" + runner + "` would run. Approve only if you know them.");
        String here = g.files.relative(g.folders.base().toString());
        for (String f : changed) {
            String file = f.substring(f.lastIndexOf('/') + 1);
            boolean under = here.isEmpty() || here.equals(".") || f.startsWith(here + "/");
            boolean settings = Set.of("pytest.ini", "pyproject.toml", "setup.cfg", "tox.ini").contains(file) && (here.isEmpty() || here.equals(".") || f.equals(here + "/" + file));
            if (under && (settings || file.endsWith(".py") && (file.startsWith("test") || file.endsWith("_test.py") || file.equals("conftest.py")))) {
                return Decision.ask("`" + runner + "` would run `" + SafeOut.oneLine(f) + "`, a test file changed or made since the last commit, which the guard does not read. "
                        + "Approve only if you read it.");
            }
        }
        return null;
    }

    Decision scriptFile(ShellCommand c) {
        String cmd = c.cmd(), name = c.name();
        List<String> args = c.args();
        if (INLINE.contains(name) || name.equals("java")) {
            boolean module = args.contains("-m");
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i);
                if (Set.of("-r", "--require", "--import", "--loader", "-jar").contains(a) && i + 1 < args.size()) {
                    String v = args.get(++i);
                    if (a.equals("-jar") || v.startsWith(".") || v.startsWith("/") || v.startsWith("~")) {
                        Decision d = file(v);
                        if (d.kind() != Decision.Kind.ALLOW) return d;
                    }
                    if (a.equals("-jar")) return null;
                    continue;
                }
                if (a.startsWith("-")) continue;
                if (module) return null;
                boolean runner = name.equals("deno") || name.equals("bun");
                if (runner && i == 0 && Set.of("run", "test", "x").contains(a)) continue;
                if (name.equals("java") && !a.endsWith(".java")) return null;
                if (runner && !(a.contains("/") || a.contains("."))) return null;
                Decision script = unlessAllowed(file(a));
                if (script != null || !name.startsWith("python")) return script;
                java.nio.file.Path folder = g.folders.base().resolve(ShellRules.expandHome(a)).normalize().getParent();
                return folder == null ? null : besideModules(folder, name + " " + a);
            }
            return null;
        }
        if (cmd.contains("/") || cmd.contains("\\")) {
            String path = ShellRules.expandHome(cmd).replace('\\', '/');
            boolean temp = path.startsWith("/tmp/") || path.startsWith("/var/tmp/") || path.startsWith("/dev/shm/")
                    || path.startsWith(System.getProperty("java.io.tmpdir").replace('\\', '/'));
            if (!g.files.relative(path).startsWith("..") || temp || SCRIPT_FILE.matcher(path).matches()) return unlessAllowed(file(cmd));
        }
        return null;
    }

    private static Decision unlessAllowed(Decision d) {
        return d.kind() == Decision.Kind.ALLOW ? null : d;
    }

    private Decision interpreter(String tool, String python) {
        try {
            if (!python.contains("$") && !python.contains("`") && new WriteRules(g).outsideTheProject(ShellRules.expandHome(python).replace('\\', '/'))) return null;
        } catch (RuntimeException e) {
            // read as unclear below
        }
        return Decision.ask("`" + tool + " --python " + SafeOut.oneLine(python) + "` runs that program as python, one the agent may have written (the repository, a "
                + "temporary folder). Use an installed python, or approve if you know it.");
    }

    Decision file(String word) {
        String rel = g.files.relative(ShellRules.expandHome(word));
        String why;
        if (rel.startsWith("..")) {
            why = "is outside the repository";
        } else if (SafeOut.breaksLine(rel)) {
            why = "has a line break or a control character in its name (shown as ?)";
        } else {
            if (Files.isDirectory(g.root.resolve(rel)) || ShellRules.BUILD_OUTPUT.matcher(rel).matches() && !rel.startsWith(".sdlc/")) return Decision.allow();
            Work.Task task = g.task();
            if (rel.startsWith(".sdlc/")) why = "is an agent draft";
            else if (!g.repo.inHead(rel)) why = "is not a committed file of this repository";
            else if (g.repo.changedSinceHead(rel) && (task == null || !Glob.any(task.scope(), rel))) why = "was changed outside the task scope";
            else return Decision.allow();
        }
        return Decision.ask("`" + SafeOut.oneLine(word) + "` " + why + ", so nobody has reviewed what it runs (it could read secrets or edit files the guard protects). Approve only if you read it.");
    }

    Decision packageRunner(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        boolean npx = Set.of("npx", "pnpx", "bunx").contains(name);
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
        boolean local = !bin.contains("/") && g.folders.bases().stream().map(b -> b.resolve("node_modules/.bin"))
                .anyMatch(bins -> Files.exists(bins.resolve(bin)) || Files.exists(bins.resolve(bin + ".cmd")));
        if (!download && local) return null;
        return Decision.ask("`" + name + " " + SafeOut.oneLine(pkg) + "` downloads and runs a package that is not installed in this project. Approve only if you know the package.");
    }
}
