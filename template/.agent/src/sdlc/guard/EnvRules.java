package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Config;

public final class EnvRules {
    private static final Set<String> ENV_DUMP = Set.of("env", "printenv", "set", "export", "declare", "compgen");
    private static final Pattern GUARD_VAR = Pattern.compile("^(SDLC_|GIT_DIR=|GIT_WORK_TREE=|GIT_COMMON_DIR=|GIT_INDEX_FILE=|GIT_OBJECT_DIRECTORY=|GIT_CONFIG|HUSKY=0|SKIP=)");
    private static final Pattern IDENTITY_VAR = Pattern.compile("^(JIRA_|CONFLUENCE_|ATLASSIAN_|JENKINS_|SONAR_|GH_TOKEN|GITHUB_TOKEN|GH_HOST|GH_CONFIG_DIR|COPILOT_)");
    private static final Pattern PS_ENV = Pattern.compile("(?is)^\\$env:([A-Za-z_][A-Za-z0-9_]*)(?:=(.*))?$");
    private static final Pattern PROGRAM_VAR = Pattern.compile("^(GIT_SSH|GIT_SSH_COMMAND|GIT_EXTERNAL_DIFF|GIT_ASKPASS|SSH_ASKPASS|GIT_EDITOR|GIT_SEQUENCE_EDITOR|GIT_PAGER|GIT_EXEC_PATH"
            + "|GIT_TEMPLATE_DIR|GIT_PROXY_COMMAND|PAGER|EDITOR|VISUAL|LESSOPEN|LESSCLOSE|MANPAGER|BROWSER|SYSTEMD_PAGER|PERLDOC_PAGER)$");
    // where programs read their settings and startup files (git's config, a shell's rc files), and what cd - and the folder stack
    // and the shell's patterns go by
    private static final Pattern SETTINGS_VAR = Pattern.compile("^(HOME|XDG_[A-Z_]+|ZDOTDIR|OLDPWD|DIRSTACK|GLOBIGNORE|INPUTRC|LESSKEY|LESSKEYIN|LESSKEY_SYSTEM"
            + "|LESSKEYIN_SYSTEM|LESSKEY_CONTENT|LESSHISTFILE|GRADLE_USER_HOME)$");
    // where an interpreter finds the modules a program imports, before its own: a file there runs in place of the module
    private static final Pattern MODULE_VAR = Pattern.compile("^(PYTHONPATH|PYTHONHOME|PYTHONUSERBASE|PYTHONPYCACHEPREFIX|NODE_PATH|PERL5LIB|PERLLIB|RUBYLIB|GEM_HOME"
            + "|GEM_PATH|LUA_PATH|LUA_CPATH|CLASSPATH|PYTEST_PLUGINS)$");
    // options a program reads from the environment, some of which run commands or write files (tar --to-command, zip -TT, make -f)
    private static final Pattern OPTIONS_VAR = Pattern.compile("^(TAR_OPTIONS|ZIPOPT|ZIP|UNZIP|MAKEFLAGS|MFLAGS|GNUMAKEFLAGS|LESS|MORE|MANOPT|GREP_OPTIONS|RIPGREP_CONFIG_PATH|PYTEST_ADDOPTS)$");
    private static final Pattern BUILD_ENV = Pattern.compile("^(MAVEN_OPTS|MAVEN_ARGS|JAVA_TOOL_OPTIONS|_JAVA_OPTIONS|JDK_JAVA_OPTIONS|JAVA_OPTS|GRADLE_OPTS|NODE_OPTIONS)$");
    private static final Pattern NPM_CONFIG = Pattern.compile("(?i)^npm_config_(.+)$");
    private static final Pattern INJECT_VAR = Pattern.compile("^(LD_PRELOAD|LD_AUDIT|LD_LIBRARY_PATH|DYLD_[A-Z_]+|BASH_ENV|ENV|PROMPT_COMMAND|PERL5OPT|RUBYOPT|PYTHONSTARTUP)$");
    private static final Pattern JVM_VAR = Pattern.compile("^(MAVEN_OPTS|JAVA_TOOL_OPTIONS|_JAVA_OPTIONS|JDK_JAVA_OPTIONS|JAVA_OPTS|GRADLE_OPTS)$");
    private static final Pattern JVM_INJECT = Pattern.compile("(?i)^(-javaagent|-agentlib|-agentpath|-Xbootclasspath|--patch-module|-Djava\\.security\\.|-Djavax\\.net\\.ssl\\.|-Dcom\\.sun\\.net\\.ssl\\."
            + "|-Dsdlc\\.|-D(https?|socks)\\.?proxy|-Djdk\\.internal\\.httpclient\\.).*");
    // JVM options that write a file they name (a flight recording, a log, a heap dump, an archive) or read options from one
    static final Pattern JVM_FILES = Pattern.compile("(?i)^(-J)?(-XX:(StartFlightRecording|FlightRecorderOptions|HeapDumpPath|ErrorFile|LogFile|ReplayDataFile"
            + "|PerfDataSaveFile|ArchiveClassesAtExit|DumpLoadedClassList|SharedArchiveFile|CRaCCheckpointTo|VMOptionsFile|Flags)\\b|-Xlog:|-Xloggc:).*");
    // with the folders and files programs write their coverage, build output or warnings to
    private static final Pattern TRACE_VAR = Pattern.compile("^(GIT_TRACE[A-Z0-9_]*|SSLKEYLOGFILE|GIT_REDACT_COOKIES_FILE|NODE_V8_COVERAGE|NODE_REDIRECT_WARNINGS|GOCOVERDIR|CARGO_TARGET_DIR|CARGO_BUILD_TARGET_DIR)$");
    private static final Pattern NODE_INJECT = Pattern.compile("^(-r|--require|--import|--loader|--experimental-loader)(=.*)?$");
    private static final Pattern PROXY_VAR = Pattern.compile("(?i)^(https?_proxy|all_proxy)$");
    // the programs a build tool runs for each compile or each test: a bare name (sccache, clang) is an installed program; a path,
    // or a value the shell fills in, may be a script of the agent's
    private static final Pattern TOOL_PROGRAM_VAR = Pattern.compile("^(RUSTC_WRAPPER|RUSTC_WORKSPACE_WRAPPER|RUSTC|RUSTDOC|CARGO_BUILD_RUSTC(_WRAPPER|_WORKSPACE_WRAPPER)?"
            + "|CARGO_BUILD_RUSTDOC|CARGO_TARGET_[A-Z0-9_]+_(RUNNER|LINKER)|CARGO_HOME|CC|CXX|CPP|LD|AR|FC|PKG_CONFIG|CMAKE_[A-Z_]*COMPILER_LAUNCHER|CMAKE_[A-Z_]*COMPILER"
            + "|GOROOT|GOTOOLCHAIN|GOBIN|GOENV)$");

    // the flags rustc is given for each crate: a linker, a link argument or a codegen backend is a program or a library it runs
    private static final Pattern RUST_FLAGS_VAR = Pattern.compile("^(RUSTFLAGS|RUSTDOCFLAGS|CARGO_ENCODED_RUSTFLAGS|CARGO_BUILD_RUSTFLAGS|CARGO_BUILD_RUSTDOCFLAGS"
            + "|CARGO_TARGET_[A-Z0-9_]+_RUSTFLAGS|CARGO_HOST_RUSTFLAGS)$");

    // the Java a build runs (mvn, gradle and the JDK's tools run $JAVA_HOME/bin/java): a JDK installed on the machine is free; one
    // in a folder the agent may write unseen (the repository, the temporary folders) may be a script of the agent's
    private static final Pattern JAVA_PROGRAM_VAR = Pattern.compile("^(JAVA_HOME|JDK_HOME|JRE_HOME|JAVACMD|M2_HOME|MAVEN_HOME|GRADLE_HOME|GRAALVM_HOME)$");

    // A name the rules for variables watch, whatever its value: a line that sets it another way than NAME=value (read, printf -v)
    // needs a person.
    static boolean watched(String name) {
        String a = name + "=";
        return GUARD_VAR.matcher(a).find() || IDENTITY_VAR.matcher(a).find() || PROGRAM_VAR.matcher(name).matches() || SETTINGS_VAR.matcher(name).matches()
                || MODULE_VAR.matcher(name).matches() || OPTIONS_VAR.matcher(name).matches() || BUILD_ENV.matcher(name).matches() || NPM_CONFIG.matcher(name).matches()
                || INJECT_VAR.matcher(name).matches() || JVM_VAR.matcher(name).matches() || TRACE_VAR.matcher(name).matches() || PROXY_VAR.matcher(name).matches()
                || TOOL_PROGRAM_VAR.matcher(name).matches() || JAVA_PROGRAM_VAR.matcher(name).matches() || RUST_FLAGS_VAR.matcher(name).matches() || Set.of("GIT_ALLOW_PROTOCOL", "GOFLAGS", "TMPDIR", "TMP", "TEMP", "PATH", "BASH_ALIASES", "BASH_CMDS").contains(name)
                || name.toLowerCase(Locale.ROOT).matches("^(no|ftp)_proxy$|^(yarn|pnpm|bun)_config_.*");
    }

    private final Guard g;

    EnvRules(Guard g) {
        this.g = g;
    }

    Decision variable(String assignment) {
        if (GUARD_VAR.matcher(assignment).find()) return Decision.deny("the command changes a variable that controls the guardrails or git.");
        if (IDENTITY_VAR.matcher(assignment).find()) return Decision.deny("the command changes the identity or token the tools run with.");
        int eq = assignment.indexOf('=');
        String name = assignment.substring(0, eq), value = assignment.substring(eq + 1);
        if (PROGRAM_VAR.matcher(name).matches() && !GitRules.harmlessProgram(value)) {
            return Decision.deny("`" + name + "` makes git run `" + ShellRules.brief(value) + "`, a program the guard cannot check.");
        }
        if (INJECT_VAR.matcher(name).matches() && !value.isBlank()) {
            return Decision.deny("`" + name + "` loads code into every program the command starts, the guard's own tool included.");
        }
        if (TOOL_PROGRAM_VAR.matcher(name).matches() && !value.isBlank() && (value.contains("/") || value.contains("\\") || value.contains("$") || value.contains("`")
                || value.strip().contains(" ") || name.equals("CARGO_HOME") || name.equals("GOROOT") || name.equals("GOBIN") || name.equals("GOENV") && !value.trim().equals("off"))) {
            return Decision.ask("`" + name + "` makes the build run `" + ShellRules.brief(value) + "` (or the tools of that folder) for each step, which the guard does "
                    + "not read. Approve only if you know it.");
        }
        if (RUST_FLAGS_VAR.matcher(name).matches() && value.matches("(?is).*(linker|link-arg|link-args|codegen-backend|plugin|\\$|`).*")) {
            return Decision.ask("`" + name + "` gives rustc a linker, link arguments or a backend (`" + ShellRules.brief(value) + "`), a program it runs for each "
                    + "build, which the guard does not read. Approve only if you know it.");
        }
        if (JAVA_PROGRAM_VAR.matcher(name).matches() && !value.isBlank()) {
            Decision java = javaHome(name, value);
            if (java != null) return java;
        }
        if (name.equals("BASH_ALIASES") || name.equals("BASH_CMDS")) {
            return Decision.ask("`" + name + "` makes a command name run another program, which the guard does not follow. Run the program by its own name.");
        }
        if (SETTINGS_VAR.matcher(name).matches()) {
            return Decision.ask("`" + name + "` changes where programs read their settings and startup files (git's config, a shell's rc files) or where the shell "
                    + "goes back to, which the guard does not follow. Approve only if you know what is there.");
        }
        if (name.equals("GIT_ALLOW_PROTOCOL") && value.toLowerCase(Locale.ROOT).matches("(?s).*\\bext\\b.*")) {
            return Decision.deny("`GIT_ALLOW_PROTOCOL` lets git use ext:: addresses, which run a command the guard cannot check.");
        }
        if (TRACE_VAR.matcher(name).matches() && !value.isBlank() && !value.trim().matches("(?i)^([0-9]|true|false|yes|no|on|off)$")) {
            Decision trace = traceFile(name, value);
            if (trace != null) return trace;
        }
        if (Set.of("TMPDIR", "TMP", "TEMP").contains(name) && !value.isBlank() && !ShellRules.filledIn(value) && !value.contains("$") && !value.contains("`")) {
            Decision temp = temporary(name, value);
            if (temp != null) return temp;
        }
        if (MODULE_VAR.matcher(name).matches() && !value.isBlank()) {
            return Decision.ask("`" + name + "` makes an interpreter load the modules a program imports from another folder first, where a file of the agent's runs in "
                    + "place of the module. Approve only if you know what is there.");
        }
        if (OPTIONS_VAR.matcher(name).matches() && !value.isBlank()) {
            return Decision.ask("`" + name + "` passes options to a program from the environment, which the guard does not read (some run commands or write files). "
                    + "Give the options on the command line.");
        }
        List<String> options = List.of(value.trim().split("\\s+"));
        if (JVM_VAR.matcher(name).matches() && options.stream().anyMatch(o -> JVM_INJECT.matcher(o).matches())) {
            return Decision.deny("`" + name + "` loads an agent into, or changes the security settings of, every Java program the command starts.");
        }
        if (JVM_VAR.matcher(name).matches() && options.stream().anyMatch(o -> JVM_FILES.matcher(o).matches() || o.startsWith("@"))) {
            return Decision.ask("`" + name + "` gives every Java program the command starts an option that writes or reads a file it names, which the guard does not "
                    + "check. Give the option on the command line.");
        }
        if (name.equals("GOFLAGS") && options.stream().anyMatch(o -> o.matches("^--?(exec|toolexec|vettool|overlay|modfile)(=.*)?$"))) {
            return Decision.ask("`GOFLAGS` makes go run a command, or read files, the guard does not read. Give the option on the command line.");
        }
        if (name.equals("GOFLAGS") && options.stream().anyMatch(o -> o.matches("^--?(test\\.)?(o|coverprofile|cpuprofile|memprofile|blockprofile|mutexprofile|trace|outputdir|"
                + "testlogfile|gocoverdir|fuzzcachedir|pkgdir|json-file)(=.*)?$"))) {
            return Decision.ask("`GOFLAGS` gives go an option that writes a file, which the guard does not check there. Give the option on the command line.");
        }
        Matcher npmShell = NPM_CONFIG.matcher(name);
        if (npmShell.matches() && npmShell.group(1).toLowerCase(Locale.ROOT).replace('-', '_').matches("^(script_shell|node_options|userconfig|globalconfig|shell)$") && !value.isBlank()) {
            return Decision.ask("`" + name + "` changes the program npm runs scripts with, the options node starts with, or the settings file npm reads, which the "
                    + "guard does not read. Give the option on the command line.");
        }
        if (name.equals("NODE_OPTIONS") && options.stream().anyMatch(o -> NODE_INJECT.matcher(o).matches())) {
            return Decision.deny("`NODE_OPTIONS` loads a script into every Node program the command starts.");
        }
        if (name.equals("NODE_OPTIONS") && options.stream().anyMatch(o -> o.matches("^--(redirect-warnings|cpu-prof-dir|cpu-prof-name|heap-prof-dir|heap-prof-name|diagnostic-dir|report-directory|"
                + "report-dir|report-filename|logfile|trace-event-file-pattern|test-reporter-destination|prof|cpu-prof|heap-prof|heapsnapshot-signal|heapsnapshot-near-heap-limit)(=.*)?$"))) {
            return Decision.ask("`NODE_OPTIONS` gives every Node program the command starts an option that writes a file, which the guard does not check. "
                    + "Give the option on the command line.");
        }
        String build = buildEnvProblem(g.cfg, name, value);
        if (build != null) return Decision.deny(build);
        if (PROXY_VAR.matcher(name).matches() && !value.isBlank()) {
            return Decision.ask("`" + name + "` sends the tools' network traffic through `" + ShellRules.brief(value) + "`. Approve only if that is your company's proxy.");
        }
        if (name.equalsIgnoreCase("PATH") && writablePathEntry(value) != null) {
            return Decision.ask("`PATH` puts `" + sdlc.util.SafeOut.oneLine(writablePathEntry(value)) + "` first, a folder agents can write to: `git`, `mvn` or `java` could then be another program. "
                    + "Approve only if you know what is in it.");
        }
        return null;
    }

    private String writablePathEntry(String value) {
        for (String entry : value.split("[:;]")) {
            String e = entry.strip();
            if (e.isEmpty() || e.startsWith("$") || e.startsWith("%") || e.startsWith("~") || e.length() == 1) continue;
            String clean = e.replace('\\', '/');
            boolean absolute = clean.startsWith("/");
            if (!absolute || clean.startsWith("/tmp") || clean.startsWith("/var/tmp") || clean.startsWith("/dev/shm")) return e;
            try {
                if (Path.of(clean).normalize().startsWith(g.root)) return e;
            } catch (RuntimeException ex) {
                return e;
            }
        }
        return null;
    }

    public static String buildEnvProblem(Config cfg, String name, String value) {
        List<String> tokens = new ArrayList<>();
        Matcher npm = NPM_CONFIG.matcher(name);
        if (npm.matches()) tokens.add("--" + npm.group(1).toLowerCase(Locale.ROOT).replace('_', '-'));
        else if (BUILD_ENV.matcher(name).matches()) tokens.addAll(List.of(value.trim().split("\\s+")));
        else return null;
        for (String t : tokens) {
            for (String re : cfg.list("build.forbiddenArgs")) {
                if (t.matches(re)) return "`" + name + "` passes `" + t + "` to the build, which switches off tests or quality checks. Fix the failure instead.";
            }
        }
        return null;
    }

    // TMPDIR and its kin name the folder the temporary files programs make go to (mktemp, sort, compilers): inside the repository
    // only build output, outside it only a folder for temporary files, may take them unseen.
    // A file a program writes its trace or keys to, named by a variable (GIT_TRACE=/path, GIT_TRACE2_EVENT=/dir, SSLKEYLOGFILE): it may
    // land on code outside the task, a guardrail file or the home folder, so outside build output and the temporary folders it asks.
    private Decision traceFile(String name, String value) {
        String v = value.trim().replaceAll("^[\"']|[\"']$", "");
        if (v.startsWith("af_unix:")) return Decision.ask("`" + name + "` sends git's trace to a socket the guard does not know. Approve only if you know it.");
        try {
            if (!v.contains("$") && !v.contains("`")) {
                String path = ShellRules.expandHome(v).replace('\\', '/');
                String rel = g.files.relative(path);
                boolean inside = !rel.startsWith("..");
                if (inside ? ShellRules.BUILD_OUTPUT.matcher(rel).matches() || sdlc.util.Glob.any(g.cfg.list("paths.agentWritable"), rel)
                        : !new WriteRules(g).outsideTheProject(path)) return null;
            }
        } catch (RuntimeException e) {
            // read as unclear below
        }
        return Decision.ask("`" + name + "=" + sdlc.util.SafeOut.oneLine(value) + "` makes the program write its trace or output to that file or folder, which the guard does not check "
                + "(it may be code outside the task, a guardrail file or a file in the home folder). Write it to build output or /tmp, or approve if you know the file.");
    }

    private Decision javaHome(String name, String value) {
        String v = value.trim().replaceAll("^[\"']|[\"']$", "");
        try {
            if (!v.contains("$") && !v.contains("`") && !ShellRules.filledIn(v)) {
                // a folder in the repository or a temporary one is no place outside the project
                if (new WriteRules(g).outsideTheProject(ShellRules.expandHome(v).replace('\\', '/') + "/bin/java")) return null;
            }
        } catch (RuntimeException e) {
            // read as unclear below
        }
        return Decision.ask("`" + name + "=" + sdlc.util.SafeOut.oneLine(value) + "` makes the build run the java of that folder, one the agent may have written (the "
                + "repository, a temporary folder). Use a JDK installed on the machine, or approve if you know the folder.");
    }

    private Decision temporary(String name, String value) {
        try {
            String path = ShellRules.expandHome(value).replace('\\', '/');
            String rel = g.files.relative(path);
            boolean inside = !rel.startsWith("..");
            if (inside ? ShellRules.BUILD_OUTPUT.matcher(rel).matches() || sdlc.util.Glob.any(g.cfg.list("paths.agentWritable"), rel + "/x")
                    : !new WriteRules(g).outsideTheProject(path + "/x")) return null;
        } catch (RuntimeException e) {
            return null;
        }
        return Decision.ask("`" + name + "=" + sdlc.util.SafeOut.oneLine(value) + "` sends the temporary files programs make (mktemp, sort, compilers) to a folder that is neither build "
                + "output nor one for temporary files, where they may land on code or settings. Approve only if you know the folder.");
    }

    Decision powershellAssignment(ShellCommand c) {
        List<String> words = c.words();
        Matcher ps = PS_ENV.matcher(c.cmd());
        if (!ps.matches()) return null;
        String value = ps.group(2) != null ? ps.group(2) : words.size() > 2 && words.get(1).equals("=") ? String.join(" ", words.subList(2, words.size())) : "";
        return variable(ps.group(1) + "=" + value);
    }

    Decision dump(ShellCommand c) {
        String name = c.name();
        List<String> args = c.args();
        if (ENV_DUMP.contains(name) && (args.isEmpty() || args.contains("-p"))) return Decision.deny("printing all environment variables would expose tokens.");
        if (ENV_DUMP.contains(name)) {
            Decision question = null;
            for (String a : args) {
                if (GUARD_VAR.matcher(a).find() || IDENTITY_VAR.matcher(a).find()) return Decision.deny("the command changes a variable that controls the guardrails, git or the tools' identity.");
                Decision env = ShellRules.ASSIGNMENT.matcher(a).matches() ? variable(a) : null;
                if (env != null && env.denied()) return env;
                if (env != null) question = env;
            }
            if (question != null) return question;
        }
        if (name.equals("ps") && args.stream().anyMatch(a -> a.matches("^[A-Za-z]*e[A-Za-z]*$") || a.matches("^-[A-Za-z]*E[A-Za-z]*$"))) {
            return Decision.deny("`ps` with `e` prints the environment of running programs, tokens included.");
        }
        if ((name.equals("get-childitem") || name.equals("gci") || name.equals("dir") || name.equals("ls"))
                && args.stream().anyMatch(a -> a.toLowerCase(Locale.ROOT).startsWith("env:"))) {
            return Decision.deny("listing env: would expose tokens.");
        }
        return null;
    }
}
