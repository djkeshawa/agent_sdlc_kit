package sdlc.guard;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// A build or test tool that is told to run one named file runs it as an interpreter does: make -f /tmp/x is sh /tmp/x with another
// name. The rule asks only about a file outside the project and about an agent draft: the project's own test command and build run
// its new files as well. A folder to work in (make -C DIR, npm --prefix DIR) is left alone, as cd DIR is: agents test copies.
record CodeFiles(Guard g, ShellRules shell, RunRules run) {
    private static final Set<String> GRADLE = Set.of("-I", "--init-script", "-b", "--build-file", "-c", "--settings-file"), CONFIG = Set.of("-c", "--config");
    private static final Map<String, Set<String>> OPTIONS = Map.ofEntries(Map.entry("make", Set.of("-f", "--file", "--makefile")), Map.entry("gmake", Set.of("-f", "--file", "--makefile")),
            Map.entry("cmake", Set.of("-P", "-C")), Map.entry("ctest", Set.of("-S")), Map.entry("gdb", Set.of("-x", "--command", "-command")), Map.entry("lldb", Set.of("-s", "--source")),
            Map.entry("jshell", Set.of("--startup")), Map.entry("cargo", Set.of("--config")), Map.entry("mvn", Set.of("-f", "--file")), Map.entry("mvnw", Set.of("-f", "--file")),
            Map.entry("gradle", GRADLE), Map.entry("gradlew", GRADLE), Map.entry("ant", Set.of("-f", "-file", "-buildfile")), Map.entry("just", Set.of("-f", "--justfile")),
            Map.entry("rake", Set.of("-f", "--rakefile")), Map.entry("vitest", CONFIG), Map.entry("vite", CONFIG), Map.entry("jest", CONFIG), Map.entry("eslint", CONFIG),
            Map.entry("webpack", CONFIG), Map.entry("rollup", CONFIG), Map.entry("playwright", CONFIG));
    // make -sfFILE: the option among others in one word, with its file behind it
    private static final Pattern MAKE_FILE = Pattern.compile("(?s)-[bBdeikLnpqrRsStvw]*f(.*)");
    private static final Set<String> MAKES = Set.of("make", "gmake");
    // tools that are handed a file as a plain word
    private static final Set<String> PYTEST = Set.of("pytest", "py.test", "unittest"), RUNNERS = Set.of("npx", "pnpx", "bunx");
    private static final Pattern PYTHON_RUNS = Pattern.compile("cProfile|profile|trace|pdb"); // python3 -m cProfile FILE is python3 FILE
    private static final Set<String> GO_VALUE = Set.of("-tags", "-mod", "-modfile", "-overlay", "-ldflags", "-gcflags", "-asmflags", "-exec", "-p", "-C", "-pkgdir", "-toolexec");
    // make CC=/tmp/x, RUSTC=/tmp/x cargo build: the tool runs the program the variable names
    private static final Pattern PROGRAM = Pattern.compile("JAVACMD|RUSTC|RUSTC_WRAPPER|RUSTC_WORKSPACE_WRAPPER|CC|CXX|MAKEFILES|(?i:npm_config_script_shell)");

    Decision check(ShellCommand c) {
        String name = ShellRules.baseName(c.cmd());
        List<String> args = c.args();
        if (RUNNERS.contains(name)) {
            int at = 0;
            while (at < args.size() && args.get(at).startsWith("-")) at++;
            if (at == args.size()) return null;
            name = args.get(at);
            args = args.subList(at + 1, args.size());
        }
        if (name.matches("python[0-9.]*|py")) {
            int m = 0;
            while (m < args.size() && args.get(m).startsWith("-") && !args.get(m).equals("-m")) m += args.get(m).matches("-[WX]") ? 2 : 1;
            if (m + 1 >= args.size() || !args.get(m).equals("-m")) return null;
            name = args.get(m + 1);
            args = args.subList(m + 2, args.size());
            if (PYTHON_RUNS.matcher(name).matches()) return firstPlain(args, ".py", true);
        }
        if (name.equals("coverage") && !args.isEmpty() && args.get(0).equals("run")) { // coverage run FILE, coverage run -m pytest FILE
            int m = args.indexOf("-m");
            if (m < 0 || m + 1 >= args.size()) return firstPlain(args.subList(1, args.size()), ".py", true);
            name = args.get(m + 1);
            args = args.subList(m + 2, args.size());
        }
        Decision result = PYTEST.contains(name) ? everyPlain(args, ".py") : name.equals("jshell") ? everyPlain(args, "") : null;
        if (name.equals("go") && !args.isEmpty() && args.get(0).equals("run")) result = firstPlain(args.subList(1, args.size()), ".go", false);
        Set<String> options = OPTIONS.get(name);
        for (int i = 0; options != null && i < args.size(); i++) {
            String a = args.get(i);
            int eq = a.startsWith("--") ? a.indexOf('=') : -1;
            Matcher glued = MAKE_FILE.matcher(a);
            String file = eq > 0 && options.contains(a.substring(0, eq)) ? a.substring(eq + 1)
                    : options.contains(a) && i + 1 < args.size() ? args.get(++i)
                    : a.matches("(?s)-[A-Za-z][^=]*[/\\\\].*") && options.contains(a.substring(0, 2)) ? a.substring(2) // mvn -f/tmp/pom.xml; mvn -fae is another option
                    : MAKES.contains(name) && glued.matches() ? glued.group(1).isEmpty() ? i + 1 < args.size() ? args.get(++i) : null : glued.group(1) : null;
            if (file != null) result = stricter(result, named(file));
            else if (MAKES.contains(name) && ShellRules.ASSIGNMENT.matcher(a).matches()) result = stricter(result, variable(a.substring(0, a.indexOf('=')), a.substring(a.indexOf('=') + 1)));
        }
        return result;
    }

    /** The programs that a variable names for a build tool, or null. */
    Decision variable(String name, String value) {
        if (value.isBlank() || value.indexOf('$') >= 0 || value.indexOf('`') >= 0) return null;
        // git writes its trace to the file with this full path, and a TLS library the keys of each connection
        if (name.startsWith("GIT_TRACE") && value.matches("(?s)[/~].*") || name.equals("SSLKEYLOGFILE")) return shell.written(value);
        if (name.equals("JAVA_HOME")) {
            String java = value.replaceFirst("[/\\\\]+$", "") + "/bin/java";
            return java.startsWith("..") ? run.file(java) : run.programFile(java);
        }
        if (!PROGRAM.matcher(name).matches()) return null;
        String program = value.strip().split("\\s+")[0];
        return run.programFile(program);
    }

    private Decision everyPlain(List<String> args, String end) {
        Decision result = null;
        for (String a : args) {
            String file = a.contains("::") ? a.substring(0, a.indexOf("::")) : a; // pytest FILE::test
            if (!a.startsWith("-") && file.endsWith(end)) result = stricter(result, named(file));
        }
        return result;
    }

    private Decision firstPlain(List<String> args, String end, boolean script) {
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (!script && GO_VALUE.contains(a)) {
                i++;
                continue;
            }
            if (!a.startsWith("-") && a.endsWith(end)) return script ? run.file(a) : named(a);
            if (!a.startsWith("-") && !script) return null; // go run ./cmd/x FILE: what follows are the program's words
        }
        return null;
    }

    private Decision named(String word) {
        if (word.isEmpty() || word.equals("-") || word.indexOf('$') >= 0 || word.indexOf('`') >= 0) return null;
        try {
            String path = ShellRules.expandHome(word), rel = g.files.relative(path);
            if (rel.startsWith("..") && !word.startsWith("..") && !RunRules.outside(path) && !Path.of(path).isAbsolute()) return null; // cd COPY && pytest tests/test_x.py
            if (!RunRules.outside(rel) && !rel.startsWith(".sdlc/") || Files.isDirectory(g.folders.resolve(path))) return null;
            return run.file(word);
        } catch (InvalidPathException e) {
            return null; // no file has such a name, and the tool finds none
        }
    }

    private static Decision stricter(Decision a, Decision b) {
        return a == null ? b : a.strictest(b);
    }
}
