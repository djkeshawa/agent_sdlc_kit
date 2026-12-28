package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.cli.AgentTools;
import sdlc.cli.QuickStart;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.util.Json;
import sdlc.util.Proc;

// Without the workflow the hook after a tool starts Java only where it has work. bin/sdlc decides by words of the call.
final class HookStartTests {
    private HookStartTests() {}

    private static final String OFF = "stack: node\nworkflow:\n  enabled: false\n";

    static void run(Path kit, boolean quick) throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-hook-start");
            registered();
            Path launcher = kit.resolve(".agent/bin/sdlc");
            if (Proc.WINDOWS || !Files.isRegularFile(launcher)) return;
            // the launcher and the stand-in for Java read with cat, a copy of a project is made with cp
            if (!Proc.run(repo, "sh", "-c", "command -v cat && command -v cp").ok()) {
                System.out.println("(the hook start tests were not run: cat or cp is not on the PATH)");
                return;
            }
            Files.createDirectories(repo.resolve(".agent/bin"));
            Files.copy(launcher, repo.resolve(".agent/bin/sdlc"));
            write(repo, ".agent/.build/.stamp", "1");
            write(repo, ".agent/.build/sdlc/Main.class", "");
            // in place of Java: says with which words it was started, and what it was given to read
            write(repo, "stub/java", "#!/bin/sh\nshift 3\necho \"$*\"\ncat\n");
            repo.resolve("stub/java").toFile().setExecutable(true);
            started(repo);
            if (!quick) quickStart(repos.temp("sdlc-quick-start"), launcher, repos.temp("sdlc-quick-copy"), repos.temp("sdlc-quick-link"));
        });
    }

    private static String after(String tool) {
        return Json.write(AgentTools.hooks(tool).get("PostToolUse"));
    }

    private static void registered() {
        Config before = Ctx.cfg;
        try {
            Ctx.cfg = Config.parse("stack: node\n");
            String on = after("claude");
            check("hooks: with the workflow the hook after a tool is the one it was: " + on, on.startsWith("[{\"matcher\":\"Bash|PowerShell|Edit|MultiEdit|Write|NotebookEdit|apply_patch\",\"hooks\":[{") && !on.contains("--after") && on.indexOf("matcher") == on.lastIndexOf("matcher"));
            Ctx.cfg = Config.parse(OFF);
            for (String tool : List.of("claude", "codex")) {
                String off = after(tool);
                check("hooks: without the workflow the hook after an edit and the one after a command look for their work first: " + off, off.contains("\"matcher\":\"Edit|MultiEdit|Write|NotebookEdit|apply_patch\"") && off.contains("\"matcher\":\"Bash|PowerShell\"")
                        && off.contains("hook post-tool-use --for " + tool + " --after edit;") && off.contains("hook post-tool-use --for " + tool + " --after command;"));
            }
            for (String stack : List.of("java-maven", "java-gradle")) {
                Ctx.cfg = Config.parse(OFF.replace("node", stack));
                check("hooks: the words cover the test folders and the build of " + stack, after("claude").contains("--after edit;") && after("claude").contains("--after command;"));
            }
            Ctx.cfg = Config.parse(OFF + "paths:\n  test: [\"qa/**\"]\nbuild:\n  verify: make all\n  verifyWindows: make all\n");
            check("hooks: test folders and a verify command of the team's own that hold none of the words: the hook starts after every edit and command", !after("claude").contains("--after"));
        } finally {
            Ctx.cfg = before;
        }
    }

    private static void started(Path repo) throws IOException {
        for (String yes : List.of("src/label.test.js", "src/test/java/a/ATest.java", "src/it/java/a/B.java", "cypress/a.js", "e2e/a.ts", "spec/a.js")) check("hooks: after an edit of a test file the tool starts: " + yes, starts(repo, "edit", edited(yes)));
        check("hooks: after an edit of another file it does not start", !starts(repo, "edit", edited("src/label.js")) && !starts(repo, "edit", edited("docs/a.md")));
        write(repo, "docs/agent/proven-lessons.md", "");
        check("hooks: an empty file of proven lessons starts nothing", !starts(repo, "edit", edited("src/label.js")));
        write(repo, "docs/agent/proven-lessons.md", "## L1\n");
        check("hooks: with proven lessons it starts after every edit", starts(repo, "edit", edited("src/label.js")));
        for (String yes : List.of("npm test 2>&1 | tail -3", "./mvnw -q install", "gradle build", "npx jest", "gh pr create --title x", "pnpm run check")) check("hooks: after this command the tool starts: " + yes, starts(repo, "command", ran(yes, "")));
        check("hooks: after another command it does not start, whatever its output says", !starts(repo, "command", ran("git status", "npm test")) && !starts(repo, "command", ran("ls src", "gh pr create")));
        check("hooks: an answer that comes before the call hides no call", starts(repo, "command", "{\"tool_response\":\"ok\",\"tool_input\":{\"command\":\"npm test\"}}"));
        check("hooks: without --after it starts always, also after a read command", !start(repo, ran("git status", ""), "hook", "post-tool-use", "--for", "claude").isEmpty());
        String text = edited("src/a.test.js").replace("NEW", "50% \\\\n \\u00e9 'x' $(date) `date` $HOME");
        check("hooks: the tool gets the call as it came, and no word of --after", start(repo, text, "hook", "post-tool-use", "--for", "codex", "--after", "edit").equals("hook post-tool-use --for codex\n" + text));
        // the words that a person's commands are known by stand where they stood: --after hides none of them
        check("hooks: --after belongs to this hook alone", start(repo, "x", "setup", "a", "b", "c", "--after", "edit").startsWith("setup a b c --after edit"));
    }

    // The jar and its archive, made from the classes this test runs from.
    private static void quickStart(Path repo, Path launcher, Path copy, Path link) throws IOException {
        Path classes;
        try {
            classes = Path.of(HookStartTests.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (java.net.URISyntaxException e) {
            throw new IOException(e);
        }
        Path build = repo.resolve(".agent/.build"), made = build.resolve("kit.stamp");
        try (var files = Files.walk(classes)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                Path to = build.resolve(classes.relativize(p).toString());
                Files.createDirectories(sdlc.util.Fs.parent(to));
                Files.copy(p, to);
            }
        }
        Files.createDirectories(repo.resolve(".agent/bin"));
        Files.copy(launcher, repo.resolve(".agent/bin/sdlc"));
        write(repo, ".agent/sdlc.yml", OFF);
        write(repo, "stub/java", "#!/bin/sh\ncat > /dev/null\necho \"$*\"\n");
        repo.resolve("stub/java").toFile().setExecutable(true);
        TestRepo.git(repo, "init", "-q", "-b", "develop");
        Path root = Ctx.root;
        Config before = Ctx.cfg;
        try {
            Ctx.init(repo);
            QuickStart.refresh(false);
            check("quick start: without the stamp of a finished build nothing is made", !Files.exists(made) && !Files.exists(build.resolve("kit.jar")));
            write(repo, ".agent/.build/.stamp", "first");
            QuickStart.refresh(true);
            String at = build.toRealPath().toString();
            check("quick start: a repository without the workflow gets the jar and its archive, and says of which classes: " + Files.readString(made), Files.readString(made).equals("first\n" + at) && Files.isRegularFile(build.resolve("kit.jar")) && Files.isRegularFile(build.resolve("kit.jsa")));
            String fast = start(repo, "{}", "hook", "pre-tool-use", "--for", "claude");
            check("quick start: a hook starts from the jar, with the words it was tried with: " + fast, fast.strip().equals("-XX:SharedArchiveFile=" + build.resolve("kit.jsa") + " " + String.join(" ", QuickStart.OPTIONS) + " -cp " + build.resolve("kit.jar") + " sdlc.Main hook pre-tool-use --for claude"));
            check("quick start: other commands start from the classes", start(repo, "", "status").contains("-cp " + build + " sdlc.Main status") && start(repo, "", "git-hook", "pre-push").contains("-cp " + build + " sdlc.Main"));
            for (String line : List.of("git status", "git push --force origin HEAD", "echo x > .agent/sdlc.yml", "curl https://example.com/a")) {
                Proc jar = guard(repo, line);
                write(repo, ".agent/.build/kit.stamp", "other");
                Proc plain = guard(repo, line);
                write(repo, ".agent/.build/kit.stamp", "first\n" + at);
                check("quick start: the guard answers the same from the jar and from the classes: " + line + ": " + jar.out(), jar.code() == plain.code() && jar.out().equals(plain.out()) && jar.code() == (line.startsWith("git push") || line.startsWith("echo") ? 2 : 0));
            }
            copied(repo, copy, link);
            Ctx.init(repo);
            write(repo, ".agent/src/sdlc/Changed.java", "class Changed {}\n");
            write(repo, ".agent/Sdlc.java", "public class Sdlc { public static void main(String[] a) { System.out.println(\"compiled again\"); } }\n");
            check("quick start: sources that changed since then are seen from the jar too, and compiled first", guard(repo, "git status").out().contains("compiled again"));
            write(repo, ".agent/.build/.stamp", "second");
            check("quick start: classes compiled since then are used, not the older jar", start(repo, "{}", "hook", "pre-tool-use").contains("-cp " + build + " sdlc.Main"));
            write(repo, ".agent/.build/kit.stamp", "failed second\n" + at);
            QuickStart.refresh(false);
            check("quick start: what could not be made is not tried at every session, and the hooks start from the classes", Files.readString(made).equals("failed second\n" + at) && start(repo, "{}", "hook", "stop").contains("-cp " + build + " sdlc.Main"));
            write(repo, ".agent/.build/kit.stamp", "second\n" + at);
            Files.delete(repo.resolve(".agent/src/sdlc/Changed.java"));
            Files.delete(repo.resolve(".agent/Sdlc.java"));
            write(repo, ".agent/.build/kit.jar", "no jar");
            check("quick start: a broken jar never lets a call through", guard(repo, "git push --force origin HEAD").code() == 2 && guard(repo, "git status").code() == 2);
            Ctx.cfg = Config.parse("stack: node\n");
            QuickStart.refresh(false);
            check("quick start: with the workflow there is none, and the hooks start as before", !Files.exists(made) && !Files.exists(build.resolve("kit.jar")) && !Files.exists(build.resolve("kit.jsa")) && start(repo, "{}", "hook", "pre-tool-use").contains("-cp " + build + " sdlc.Main"));
        } finally {
            Ctx.root = root;
            Ctx.cfg = before;
        }
    }

    // A copy of the project has the jar and the archive of the original, and Java gives a class out of that archive the original's path.
    private static void copied(Path repo, Path copy, Path link) throws IOException {
        Proc.run(repo, "cp", "-a", repo + "/.", copy.toString());
        Path build = copy.resolve(".agent/.build"), made = build.resolve("kit.stamp");
        check("quick start: a jar and archive that came along with a copy are not used", start(copy, "{}", "hook", "pre-tool-use").contains("-cp " + build + " sdlc.Main"));
        check("quick start: the guard of a copy judges the copy", judges(copy, repo));
        // also where the script lets the archive through
        write(copy, ".agent/.build/kit.stamp", "first\n" + build.toRealPath());
        check("quick start: the guard of a copy judges the copy, with an archive of the original too", start(copy, "{}", "hook", "pre-tool-use").contains("kit.jsa") && judges(copy, repo));
        recorded(copy, repo);
        TestRepo.git(link, "init", "-q", "-b", "develop");
        Files.createSymbolicLink(link.resolve(".agent"), repo.resolve(".agent"));
        Files.createDirectories(link.resolve("stub"));
        check("quick start: where .agent is a link, the guard judges the folder that holds the link", start(repo, "{}", "hook", "pre-tool-use").contains("kit.jsa") && judges(link, repo));
        String at = Files.readString(repo.resolve(".agent/.build/kit.stamp"));
        write(repo, ".agent/.build/kit.stamp", "other");
        check("quick start: where .agent is a link, also from the classes", judges(link, repo));
        write(repo, ".agent/.build/kit.stamp", at);
        write(copy, ".agent/.build/kit.stamp", "first\n" + repo.resolve(".agent/.build").toRealPath());
        Ctx.init(copy);
        QuickStart.refresh(false);
        check("quick start: a copied or moved repository makes its own at its next session: " + Files.readString(made), Files.readString(made).equals("first\n" + build.toRealPath()) && start(copy, "{}", "hook", "pre-tool-use").contains("-cp " + build.resolve("kit.jar")) && judges(copy, repo));
    }

    // The record of an agent's commit is made from a note that the guard writes in .git: in a copy, the copy's note and settings.
    private static void recorded(Path copy, Path original) throws IOException {
        Map<String, String> agent = Map.of("CLAUDECODE", "1", "CLAUDE_CODE_SESSION_ID", "copied-session");
        write(copy, ".agent/sdlc.yml", OFF + "audit:\n  commitRecord: on\n");
        write(copy, ".hooks/commit-msg", "#!/bin/sh\nexec sh .agent/bin/sdlc git-hook commit-msg \"$1\"\n");
        copy.resolve(".hooks/commit-msg").toFile().setExecutable(true);
        for (String[] s : new String[][] {{"core.hooksPath", ".hooks"}, {"user.name", "selftest"}, {"user.email", "selftest@example.com"}, {"commit.gpgsign", "false"}}) TestRepo.git(copy, "config", s[0], s[1]);
        Proc.runWithEnv(copy, agent, "{\"cwd\":" + Json.quote(copy.toString()) + ",\"session_id\":\"copied-session\",\"tool_name\":\"Bash\",\"tool_input\":{\"command\":\"git push --force origin HEAD\"}}", 120,
                "sh", copy.resolve(".agent/bin/sdlc").toString(), "hook", "pre-tool-use", "--for", "claude");
        TestRepo.git(copy, "add", ".agent/sdlc.yml");
        Proc commit = Proc.runWithEnv(copy, agent, null, 120, "git", "commit", "-q", "-m", "chore: copied");
        String message = Proc.run(copy, "git", "log", "-1", "--format=%B").out(), rules = Proc.run(copy, "git", "rev-parse", "HEAD:.agent/sdlc.yml").out();
        check("quick start: an agent's commit in a copy gets the record of the copy: " + commit.err() + message, commit.ok() && message.contains("guard refused 1, asked a person 0")
                && rules.length() > 10 && message.contains("Audit-Rules: sdlc.yml " + rules.substring(0, 10)));
        check("quick start: and nothing of it is noted in the original", Files.isDirectory(copy.resolve(".git/sdlc/audit")) && !Files.exists(original.resolve(".git/sdlc/audit")));
    }

    // Whether a refused call through the guard of home is judged there: its log grows, and the other repository's does not.
    private static boolean judges(Path home, Path other) throws IOException {
        String log = ".sdlc/logs/guard-decisions.jsonl";
        Files.deleteIfExists(home.resolve(log));
        Files.deleteIfExists(other.resolve(log));
        return guard(home, "git push --force origin HEAD").code() == 2 && Files.exists(home.resolve(log)) && !Files.exists(other.resolve(log));
    }

    private static Proc guard(Path repo, String line) {
        // a build server says CI=true, and nobody is asked there
        return Proc.runWithEnv(repo, Map.of("CI", ""), "{\"cwd\":" + Json.quote(repo.toString()) + ",\"tool_name\":\"Bash\",\"tool_input\":{\"command\":" + Json.quote(line) + "}}", 120, "sh", repo.resolve(".agent/bin/sdlc").toString(), "hook", "pre-tool-use", "--for", "claude");
    }

    private static String edited(String path) {
        return "{\"tool_name\":\"Edit\",\"tool_input\":{\"file_path\":" + Json.quote(path) + ",\"new_string\":\"NEW\"},\"tool_response\":{\"filePath\":\"the test passed\"}}";
    }

    private static String ran(String command, String output) {
        return "{\"tool_name\":\"Bash\",\"tool_input\":{\"command\":" + Json.quote(command) + "},\"tool_response\":{\"stdout\":" + Json.quote(output) + "}}";
    }

    private static boolean starts(Path repo, String after, String call) {
        return !start(repo, call, "hook", "post-tool-use", "--for", "claude", "--after", after).isEmpty();
    }

    private static String start(Path repo, String call, String... words) {
        List<String> cmd = new java.util.ArrayList<>(List.of("sh", repo.resolve(".agent/bin/sdlc").toString()));
        cmd.addAll(List.of(words));
        return Proc.runWithEnv(repo, Map.of("PATH", repo.resolve("stub") + ":" + System.getenv("PATH")), call, 120, cmd.toArray(String[]::new)).out();
    }
}
