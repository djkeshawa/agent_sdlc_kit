package sdlc.guard;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Config;
import sdlc.util.ShellWords;

public final class EnvRules {
    private static final Set<String> ENV_DUMP = Set.of("env", "printenv", "set", "export", "declare", "typeset", "local", "readonly", "compgen"); // typeset -x NAME=x exports as export does
    private static final Pattern GUARD_VAR = Pattern.compile("^(SDLC_|GIT_DIR=|GIT_WORK_TREE=|GIT_COMMON_DIR=|GIT_INDEX_FILE=|GIT_OBJECT_DIRECTORY=|GIT_CONFIG|HUSKY=0|SKIP=|GITHUB_BASE_REF=|CHANGE_TARGET=)");
    private static final Pattern IDENTITY_VAR = Pattern.compile("^(JIRA_|CONFLUENCE_|ATLASSIAN_|JENKINS_|SONAR_|GH_TOKEN|GITHUB_TOKEN|GH_HOST|GH_CONFIG_DIR|COPILOT_|HOME=|XDG_CONFIG_HOME=)"); // another HOME brings in another git and gh configuration
    private static final Pattern PS_ENV = Pattern.compile("(?is)^\\$env:([A-Za-z_][A-Za-z0-9_]*)(?:=(.*))?$");
    private static final Pattern PROGRAM_VAR = Pattern.compile("^(GIT_SSH|GIT_SSH_COMMAND|GIT_EXTERNAL_DIFF|GIT_ASKPASS|SSH_ASKPASS|GIT_EDITOR|GIT_SEQUENCE_EDITOR|GIT_PAGER|GIT_EXEC_PATH"
            + "|GIT_TEMPLATE_DIR|GIT_PROXY_COMMAND|PAGER|EDITOR|VISUAL)$");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern BUILD_ENV = Pattern.compile("^(MAVEN_OPTS|MAVEN_ARGS|JAVA_TOOL_OPTIONS|_JAVA_OPTIONS|JDK_JAVA_OPTIONS|JAVA_OPTS|GRADLE_OPTS|NODE_OPTIONS)$");
    private static final Pattern NPM_CONFIG = Pattern.compile("(?i)^npm_config_(.+)$");
    private static final Pattern INJECT_VAR = Pattern.compile("^(LD_PRELOAD|LD_AUDIT|LD_LIBRARY_PATH|DYLD_[A-Z_]+|BASH_ENV|ENV|PROMPT_COMMAND|PERL5OPT|RUBYOPT|PYTHONSTARTUP)$");
    private static final Pattern SHELL_VAR = Pattern.compile("^(SHELLOPTS|BASHOPTS)$"); // bash takes its options from them, a git hook's shell too
    private static final Pattern JVM_VAR = Pattern.compile("^(MAVEN_OPTS|JAVA_TOOL_OPTIONS|_JAVA_OPTIONS|JDK_JAVA_OPTIONS|JAVA_OPTS|GRADLE_OPTS)$");
    private static final Pattern JVM_INJECT = Pattern.compile("(?i)^(-javaagent|-agentlib|-agentpath|-Xbootclasspath|--patch-module|-Djava\\.security\\.|-Djavax\\.net\\.ssl\\.|-Dcom\\.sun\\.net\\.ssl\\."
            + "|-Dsdlc\\.|-D(https?|socks)\\.?proxy|-Djdk\\.internal\\.httpclient\\.).*");
    private static final Pattern NODE_INJECT = Pattern.compile("^(-r|--require|--import|--loader|--experimental-loader)(=.*)?$");
    private static final Pattern PROXY_VAR = Pattern.compile("(?i)^(https?_proxy|all_proxy)$");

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
        if (name.equals("GIT_ALLOW_PROTOCOL") && java.util.Arrays.stream(value.split(":")).anyMatch(p -> p.strip().equalsIgnoreCase("ext"))) {
            return Decision.deny("`GIT_ALLOW_PROTOCOL` with `ext` lets a remote address of the form ext::<command> run that command, which the guard cannot check.");
        }
        if (INJECT_VAR.matcher(name).matches() && !value.isBlank()) {
            return Decision.deny("`" + name + "` loads code into every program the command starts, the guard's own tool included.");
        }
        if (SHELL_VAR.matcher(name).matches() && !value.isBlank()) return shellSetting(name);
        String plain = value.replaceAll("[\"']", "").trim(); // java reads JDK_JAVA_OPTIONS='"-cp" "/tmp/x"' without the inner quotes
        if (JVM_VAR.matcher(name).matches() && SPACES.splitAsStream(plain).anyMatch(JVM_INJECT.asMatchPredicate())) {
            return Decision.deny("`" + name + "` loads an agent into, or changes the security settings of, every Java program the command starts.");
        }
        if (name.equals("NODE_OPTIONS") && SPACES.splitAsStream(value.trim()).anyMatch(NODE_INJECT.asMatchPredicate())) {
            return Decision.deny("`NODE_OPTIONS` loads a script into every Node program the command starts.");
        }
        String build = buildEnvProblem(g.cfg, name, value);
        if (build != null) return Decision.deny(build);
        Decision hidden = Decision.allow();
        for (String text : HiddenCommands.variable(name, value)) hidden = hidden.strictest(g.shell.alone(text));
        if (name.equals("LESSOPEN") || name.equals("LESSCLOSE")) hidden = hidden.strictest(HiddenCommands.onFiles(HiddenCommands.variable(name, value)));
        if (hidden.kind() != Decision.Kind.ALLOW) return hidden;
        // CLASSPATH=/tmp/x java Main, JDK_JAVA_OPTIONS='-cp /tmp/x' java Main: java loads the code from there as with -cp
        Decision loads = name.equals("CLASSPATH") ? g.shell.classPath(value.replaceAll("\\$(CLASSPATH\\b|\\{CLASSPATH\\})", "")) : JVM_VAR.matcher(name).matches() ? g.shell.javaLoads(SPACES.splitAsStream(plain).toList()) : g.shell.program(name, value);
        if (loads != null && loads.kind() != Decision.Kind.ALLOW) return loads;
        if (PROXY_VAR.matcher(name).matches() && !value.isBlank()) {
            return Decision.ask("`" + name + "` sends the tools' network traffic through `" + ShellRules.brief(value) + "`. Approve only if that is your company's proxy.");
        }
        String writable = name.equalsIgnoreCase("PATH") ? writablePathEntry(value) : null;
        if (writable != null) {
            return Decision.ask("`PATH` puts `" + sdlc.util.SafeOut.oneLine(writable) + "` first, a folder agents can write to: `git`, `mvn` or `java` could then be another program. "
                    + "Approve only if you know what is in it.");
        }
        return null;
    }

    private static Decision shellSetting(String name) {
        return Decision.deny("`" + name + "` sets options for every shell the command starts, so the git hooks can be switched off.");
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
        java.util.stream.Stream<String> tokens;
        Matcher npm = NPM_CONFIG.matcher(name);
        if (npm.matches()) tokens = java.util.stream.Stream.of("--" + npm.group(1).toLowerCase(Locale.ROOT).replace('_', '-'));
        else if (BUILD_ENV.matcher(name).matches()) tokens = SPACES.splitAsStream(value.trim());
        else return null;
        String t = cfg.firstBuildMatch("forbiddenArgs", tokens);
        return t == null ? null : "`" + name + "` passes `" + t + "` to the build, which switches off tests or quality checks. Fix the failure instead.";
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
            boolean exports = name.equals("export") || !name.equals("set") && args.stream().anyMatch(a -> ShellCommand.shortFlag(a, "x"));
            boolean unexports = name.equals("export") && !args.isEmpty() && args.get(0).equals("-n"); // behind a name, -n is no option
            // export {SHELLOPTS,X} names both: braces before the = are read as the names they make
            for (String word : args) for (String a : word.indexOf('{') >= 0 && !word.substring(0, word.indexOf('{')).contains("=") ? ShellWords.braces(word) : List.of(word)) {
                if (exports && !unexports && SHELL_VAR.matcher(a).matches()) return shellSetting(a);
                if (GUARD_VAR.matcher(a).find() || IDENTITY_VAR.matcher(a).find()) return Decision.deny("the command changes a variable that controls the guardrails, git or the tools' identity.");
                Decision env = ShellRules.ASSIGNMENT.matcher(a).matches() ? variable(a) : null;
                if (env != null && env.denied()) return env;
                if (env != null) question = env;
            }
            if (question != null) return question;
        }
        if (name.equals("ps") && args.stream().anyMatch(a -> a.matches("^[A-Za-z]*e[A-Za-z]*$") || ShellCommand.shortFlag(a, "E"))) {
            return Decision.deny("`ps` with `e` prints the environment of running programs, tokens included.");
        }
        if ((name.equals("get-childitem") || name.equals("gci") || name.equals("dir") || name.equals("ls"))
                && args.stream().anyMatch(a -> a.toLowerCase(Locale.ROOT).startsWith("env:"))) {
            return Decision.deny("listing env: would expose tokens.");
        }
        return null;
    }
}
