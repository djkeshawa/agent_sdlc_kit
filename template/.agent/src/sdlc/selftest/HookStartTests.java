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
            functions(repo, kit.resolve(".githooks"));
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

    // Where sh is bash, it takes functions out of the environment. None may stand in for a command of the hooks.
    private static void functions(Path repo, Path hooks) throws IOException {
        if (!Files.isRegularFile(hooks.resolve("pre-commit")) || !Proc.run(repo, "bash", "-c", "ln -s \"$BASH\" stub/sh").ok()) return;
        TestRepo.git(repo, "init", "-q");
        for (String hook : List.of("pre-commit", "commit-msg", "pre-push")) hook(repo, hook, Files.readString(hooks.resolve(hook)));
        List<List<String>> starts = List.of(List.of(".githooks/pre-commit"), List.of(".githooks/commit-msg", ".git/COMMIT_EDITMSG"), List.of(".githooks/pre-push", "origin"),
                List.of(".agent/bin/sdlc", "hook", "pre-tool-use"), List.of(".agent/bin/sdlc", "hook", "post-tool-use", "--for", "claude", "--after", "command"));
        for (List<String> start : starts) functions(repo, "stub/sh", start);
        // The bash of a Mac (3.2), run as sh, removes no function whose name is no identifier, such as [. Seen on every system this way.
        for (String script : List.of(".githooks/pre-commit", ".githooks/commit-msg", ".githooks/pre-push", ".agent/bin/sdlc")) {
            String text = Files.readString(repo.resolve(script));
            check("hooks: no command of the name [ in " + script, !java.util.regex.Pattern.compile("(?m)(?:^|[\\s;&|(!])\\[\\s").matcher(text.replaceAll("(?m)^\\s*#.*", "")).find() && !text.contains("unset -f '['"));
        }
        // bash by its own name keeps to POSIX less: there a function goes before exec too
        for (List<String> start : starts.subList(0, 3)) functions(repo, "bash", start);
        Files.delete(repo.resolve("stub/sh"));
    }

    private static void functions(Path repo, String shell, List<String> start) {
        String plain = bash(repo, shell, "", start);
        List<String> replaced = java.util.stream.Stream.of("[", "cat", "cd", "command", "diff", "dirname", "echo", "env", "exec", "exit", "git", "grep", "java", "locale", "printf", "pwd", "read", "sh", "test", "true", "unset")
                .filter(name -> !bash(repo, shell, name, start).equals(plain)).toList();
        check("hooks: an exported function takes the place of no command: " + shell + " " + start + " " + replaced, plain.contains(start.get(0).equals(".agent/bin/sdlc") ? "hook p" : "git-hook " + start.get(0).substring(10)) && replaced.isEmpty());
    }

    private static String bash(Path repo, String shell, String function, List<String> start) {
        Map<String, String> env = new java.util.HashMap<>(Map.of("PATH", repo.resolve("stub") + ":" + System.getenv("PATH")));
        if (!function.isEmpty()) env.put("BASH_FUNC_" + function + "%%", "() {  return 0\n}");
        List<String> cmd = new java.util.ArrayList<>(List.of(shell));
        cmd.addAll(start);
        return Proc.runWithEnv(repo, env, ran("npm test", ""), 120, cmd.toArray(String[]::new)).out();
    }

    private static void hook(Path repo, String name, String text) throws IOException {
        write(repo, ".githooks/" + name, text);
        repo.resolve(".githooks/" + name).toFile().setExecutable(true);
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
            check("quick start: a hook starts from the jar, with the words it was tried with: " + fast, fast.strip().equals("-XX:SharedArchiveFile=" + build.resolve("kit.jsa") + " " + String.join(" ", QuickStart.OPTIONS) + " -cp " + build.resolve("kit.jar") + ":" + build + " sdlc.Main hook pre-tool-use --for claude"));
            check("quick start: other commands start from the classes", start(repo, "", "status").contains("-cp " + build + " sdlc.Main status") && start(repo, "", "git-hook", "pre-push").contains("-cp " + build + " sdlc.Main"));
            for (String line : List.of("git status", "git push --force origin HEAD", "echo x > .agent/sdlc.yml", "curl https://example.com/a")) {
                Proc jar = guard(repo, line);
                write(repo, ".agent/.build/kit.stamp", "other");
                Proc plain = guard(repo, line);
                write(repo, ".agent/.build/kit.stamp", "first\n" + at);
                check("quick start: the guard answers the same from the jar and from the classes: " + line + ": " + jar.out(), jar.code() == plain.code() && jar.out().equals(plain.out()) && jar.code() == (line.startsWith("git push") || line.startsWith("echo") ? 2 : 0));
            }
            // the launcher compares the sources with diff, which a small system may not have; Java then looks itself
            if (Proc.run(repo, "sh", "-c", "command -v diff").ok()) sources(repo, build);
            else System.out.println("(the tests of the sources beside the jar were not run: diff is not on the PATH)");
            commits(repo, launcher.resolveSibling("../../.githooks").normalize());
            write(repo, ".agent/.build/.stamp", "first");
            write(repo, ".agent/.build/kit.stamp", "first\n" + at);
            damaged(repo, build);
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
            Proc.run(repo, "rm", "-rf", ".agent/src", ".agent/Sdlc.java");
            write(repo, ".agent/.build/kit.jar", "no jar");
            Proc refused = guard(repo, "git push --force origin HEAD"), let = guard(repo, "git status");
            check("quick start: with a broken jar the guard answers from the classes: " + refused.err() + let.err() + let.out(), refused.code() == 2 && let.code() == 0);
            Files.move(build.resolve("sdlc"), build.resolve("away"));
            check("quick start: without the classes too it lets no call through", guard(repo, "git push --force origin HEAD").code() == 2 && guard(repo, "git status").code() == 2);
            Files.move(build.resolve("away"), build.resolve("sdlc"));
            Ctx.cfg = Config.parse("stack: node\n");
            QuickStart.refresh(false);
            check("quick start: with the workflow there is none, and the hooks start as before", !Files.exists(made) && !Files.exists(build.resolve("kit.jar")) && !Files.exists(build.resolve("kit.jsa")) && start(repo, "{}", "hook", "pre-tool-use").contains("-cp " + build + " sdlc.Main"));
        } finally {
            Ctx.root = root;
            Ctx.cfg = before;
        }
    }

    // Java looks for changed sources itself, unless bin/sdlc has compared them with the copy beside the jar.
    private static void sources(Path repo, Path build) throws IOException {
        String checked = "-Dsdlc.bootstrapped=true";
        check("quick start: without a copy of the sources Java looks for changes itself", !Files.exists(build.resolve("src")) && !start(repo, "{}", "hook", "pre-tool-use").contains(checked));
        write(repo, ".agent/src/sdlc/A.java", "class A {}\n");
        write(repo, ".agent/src/sdlc/b/B.java", "class B {}\n");
        write(repo, ".agent/.build/.stamp", "not of these sources");
        QuickStart.refresh(true);
        check("quick start: sources that are not those of the classes are not kept", Files.exists(build.resolve("kit.jar")) && !Files.exists(build.resolve("src")) && !start(repo, "{}", "hook", "pre-tool-use").contains(checked));
        write(repo, ".agent/.build/.stamp", sdlc.Main.fingerprint(repo.resolve(".agent/src")));
        QuickStart.refresh(true);
        for (String hook : List.of("hook pre-tool-use", "git-hook pre-commit", "git-hook commit-msg")) {
            String got = start(repo, "{}", hook.split(" "));
            check("quick start: sources that are as they were are not read again by Java: " + got, got.contains(checked + " -cp " + build.resolve("kit.jar") + ":" + build + " sdlc.Main " + hook));
        }
        String push = start(repo, "", "git-hook", "pre-push");
        check("quick start: other commands look for themselves", !push.contains(checked) && push.contains("-cp " + build + " sdlc.Main"));
        Path a = repo.resolve(".agent/src/sdlc/A.java"), moved = a.resolveSibling("C.java"), kept = build.resolve("src/sdlc/A.java");
        write(repo, ".agent/src/sdlc/A.java", "class A { }\n");
        boolean changed = start(repo, "{}", "hook", "pre-tool-use").contains(checked);
        write(repo, ".agent/src/sdlc/A.java", "class A {}\n");
        write(repo, ".agent/src/sdlc/b/New.java", "");
        boolean added = start(repo, "{}", "hook", "pre-tool-use").contains(checked);
        Files.delete(repo.resolve(".agent/src/sdlc/b/New.java"));
        Files.move(a, moved);
        boolean renamed = start(repo, "{}", "hook", "pre-tool-use").contains(checked);
        Files.delete(moved);
        boolean gone = start(repo, "{}", "hook", "pre-tool-use").contains(checked);
        write(repo, ".agent/src/sdlc/A.java", "class A {}\n");
        Files.delete(kept);
        boolean lost = start(repo, "{}", "hook", "pre-tool-use").contains(checked);
        Files.copy(a, kept);
        // BusyBox says so of a file it cannot read, and ends with 0
        write(repo, "stub/diff", "#!/bin/sh\necho \"diff: can't open 'A.java': Permission denied\" >&2\n");
        repo.resolve("stub/diff").toFile().setExecutable(true);
        boolean unreadable = start(repo, "{}", "hook", "pre-tool-use").contains(checked);
        Files.delete(repo.resolve("stub/diff"));
        check("quick start: a source changed, added, renamed or gone, not to be read, or a copy not whole: Java looks itself", !changed && !added && !renamed && !gone && !lost && !unreadable && start(repo, "{}", "hook", "pre-tool-use").contains(checked));
        check("quick start: no agent writes the copy", guard(repo, "echo x > .agent/.build/src/sdlc/A.java").code() == 2 && guard(repo, "cp a .agent/.build/kit.stamp").code() == 2);
    }

    // Whatever became of the jar, a commit that the hooks refuse is refused.
    private static void commits(Path repo, Path hooks) throws IOException {
        if (!Files.isRegularFile(hooks.resolve("commit-msg"))) return;
        for (String hook : List.of("pre-commit", "commit-msg")) hook(repo, hook, Files.readString(hooks.resolve(hook)));
        for (String[] s : new String[][] {{"core.hooksPath", ".githooks"}, {"user.name", "selftest"}, {"user.email", "selftest@example.com"}, {"commit.gpgsign", "false"}}) TestRepo.git(repo, "config", s[0], s[1]);
        write(repo, ".agent/sdlc.yml", OFF + "git:\n  commitPattern: \"^(feat|chore): .+\"\n");
        write(repo, ".gitignore", ".agent/.build/\n.sdlc/\nstub/\n");
        TestRepo.git(repo, "switch", "-q", "-c", "chore/start");
        Path build = repo.resolve(".agent/.build"), away = repo.resolve(".sdlc/away");
        String stamp = Files.readString(build.resolve("kit.stamp")), classes = Files.readString(build.resolve(".stamp"));
        byte[] jar = Files.readAllBytes(build.resolve("kit.jar"));
        Files.createDirectories(sdlc.util.Fs.parent(away));
        judged(repo, "from the jar", true);
        called(repo);
        write(repo, ".agent/.build/kit.stamp", "older\n" + build.toRealPath());
        judged(repo, "with an older jar", true);
        write(repo, ".agent/.build/kit.stamp", classes + "\n/another/folder");
        judged(repo, "with a jar that came along with a copy", true);
        Files.delete(build.resolve("kit.stamp"));
        Files.delete(build.resolve("kit.jar"));
        judged(repo, "without a jar", true);
        write(repo, ".agent/.build/kit.stamp", stamp);
        judged(repo, "with a stamp and no jar", true);
        write(repo, ".agent/.build/kit.jar", "no jar");
        judged(repo, "with a broken jar", true);
        Files.move(build.resolve("sdlc"), away);
        judged(repo, "with a broken jar and no classes", false);
        Files.move(away, build.resolve("sdlc"));
        Files.write(build.resolve("kit.jar"), jar);
        Files.move(build.resolve("kit.jsa"), away);
        judged(repo, "without its archive", true);
        write(repo, ".agent/.build/kit.jsa", "no archive");
        judged(repo, "with a broken archive", true);
        Files.move(away, build.resolve("kit.jsa"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.delete(build.resolve(".stamp"));
        write(repo, ".agent/Sdlc.java", "public class Sdlc { public static void main(String[] a) { System.exit(3); } }\n");
        judged(repo, "where the kit cannot be compiled", false);
        Files.delete(repo.resolve(".agent/Sdlc.java"));
        TestRepo.git(repo, "config", "--unset", "core.hooksPath");
        write(repo, ".agent/sdlc.yml", OFF);
        Proc.run(repo, "rm", "-rf", ".agent/src", ".agent/.build/src", ".githooks");
        write(repo, ".agent/.build/.stamp", classes);
        write(repo, ".agent/.build/kit.stamp", stamp);
    }

    // A jar that opens keeps its place before the classes, whatever is inside: nothing passes, and the refusal names the command that makes it again.
    private static void damaged(Path repo, Path build) throws IOException {
        Path jar = build.resolve("kit.jar");
        for (String name : List.of("sdlc/guard/Guard.class", "sdlc/Main.class")) {
            byte[] bytes = Files.readAllBytes(jar), called = name.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            int at = 0;
            while (!java.util.Arrays.equals(bytes, at, at + called.length, called, 0, called.length)) at++;
            java.util.Arrays.fill(bytes, at + called.length, at + called.length + 200, (byte) 0);
            Files.write(jar, bytes);
            // Java takes the whole classes out of the archive while the jar has its size and, to the second, its time
            Files.setLastModifiedTime(jar, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 10_000));
            Proc guard = guard(repo, "git status"), commit = Proc.runWithEnv(repo, Map.of("CLAUDECODE", "1"), "", 120, "sh", ".agent/bin/sdlc", "git-hook", "pre-commit");
            check("quick start: a jar damaged in " + name + " lets no call and no commit through, and the refusal names setup: " + guard.err() + commit.err(), guard.code() == 2 && !commit.ok()
                    && guard.err().contains("Ask a human to run: java .agent/Sdlc.java setup") && (name.endsWith("Main.class") || commit.err().contains("Ask a human to run: java .agent/Sdlc.java setup")));
            QuickStart.refresh(true); // as setup does
            check("quick start: setup makes a damaged jar again: " + name, guard(repo, "git status").code() == 0 && start(repo, "{}", "hook", "pre-tool-use").contains("-cp " + jar));
        }
    }

    // The file .githooks/pre-commit judges at once, whoever calls it and whatever git says of an editor.
    private static void called(Path repo) throws IOException {
        write(repo, ".husky/pre-commit", "#!/bin/sh\nsh .githooks/pre-commit\n");
        repo.resolve(".husky/pre-commit").toFile().setExecutable(true);
        hook(repo, "pre-merge-commit", "#!/bin/sh\nexec \"$(dirname \"$0\")/pre-commit\"\n");
        TestRepo.git(repo, "branch", "main");
        TestRepo.git(repo, "switch", "-q", "-c", "chore/side");
        write(repo, "side.txt", "x");
        TestRepo.git(repo, "add", "side.txt");
        TestRepo.git(repo, "commit", "-q", "--no-verify", "-m", "chore: side");
        TestRepo.git(repo, "switch", "-q", "main");
        protectedOnly(repo, "a merge", agent(repo, "git", "merge", "--no-ff", "-m", "chore: merge", "chore/side"));
        Proc.run(repo, "git", "merge", "--abort");
        write(repo, "a.txt", "main");
        TestRepo.git(repo, "add", "a.txt");
        protectedOnly(repo, "a call by hand", byHand(repo));
        protectedOnly(repo, "a commit", agentCommits(repo, "chore: a file"));
        TestRepo.git(repo, "config", "core.hooksPath", ".husky");
        protectedOnly(repo, "a hook of the team's own", agentCommits(repo, "chore: a file"));
        TestRepo.git(repo, "config", "core.hooksPath", ".githooks");
        TestRepo.git(repo, "reset", "-q", "--hard");
        TestRepo.git(repo, "switch", "-q", "chore/side");
        write(repo, "deploy/id_rsa", "x");
        TestRepo.git(repo, "add", "-f", "deploy/id_rsa");
        file(repo, "a call by hand", byHand(repo));
        TestRepo.git(repo, "config", "core.hooksPath", ".husky");
        file(repo, "a hook of the team's own", agentCommits(repo, "chore: a key"));
        TestRepo.git(repo, "config", "core.hooksPath", ".githooks");
        // git has read the index by then: what a later hook, or another program, takes out of it is committed all the same
        hook(repo, "prepare-commit-msg", "#!/bin/sh\ngit rm -q --cached deploy/id_rsa\n");
        file(repo, "a commit whose index changes after pre-commit", agentCommits(repo, "chore: a key"));
        Files.delete(repo.resolve(".githooks/prepare-commit-msg"));
        TestRepo.git(repo, "commit", "-q", "--no-verify", "-m", "chore: a key");
        TestRepo.git(repo, "switch", "-q", "chore/start");
        write(repo, "b.txt", "x");
        TestRepo.git(repo, "add", "b.txt");
        TestRepo.git(repo, "commit", "-q", "--no-verify", "-m", "chore: b");
        file(repo, "a merge", agent(repo, "git", "merge", "--no-ff", "-m", "chore: merge", "chore/side"));
        Proc.run(repo, "git", "merge", "--abort");
        Files.delete(repo.resolve(".githooks/pre-merge-commit"));
    }

    private static void protectedOnly(Path repo, String how, Proc p) {
        check("commit hooks: pre-commit judges at once, on a protected branch: " + how + ": " + p.err() + p.out(), !p.ok() && (p.err() + p.out()).contains("[sdlc pre-commit] BLOCKED You are on protected branch 'main'")
                && !Proc.run(repo, "git", "cat-file", "-e", "main:side.txt").ok());
    }

    private static void file(Path repo, String how, Proc p) {
        check("commit hooks: pre-commit judges at once, a credential file: " + how + ": " + p.err() + p.out(), !p.ok() && (p.err() + p.out()).contains("[sdlc pre-commit] BLOCKED Credential file staged: deploy/id_rsa")
                && !Proc.run(repo, "git", "cat-file", "-e", "HEAD:deploy/id_rsa").ok());
    }

    private static Proc byHand(Path repo) {
        return Proc.runWithEnv(repo, Map.of("CLAUDECODE", "1", "GIT_EDITOR", ":"), null, 120, "sh", ".githooks/pre-commit");
    }

    // passes: a commit with nothing wrong goes through, which shows that the refusals are the hooks' own.
    private static void judged(Path repo, String jar, boolean passes) throws IOException {
        TestRepo.git(repo, "reset", "-q");
        write(repo, "a.txt", jar);
        TestRepo.git(repo, "add", "a.txt");
        Proc subject = agentCommits(repo, "no type");
        write(repo, "deploy/id_rsa", "x");
        TestRepo.git(repo, "add", "-f", "deploy/id_rsa");
        Proc file = agentCommits(repo, "chore: a key");
        TestRepo.git(repo, "rm", "-q", "--cached", "deploy/id_rsa");
        check("commit hooks: " + jar + " a commit with a credential file and one with a wrong subject are refused: " + file.err() + subject.err(), !file.ok() && !subject.ok()
                && (!passes || file.err().contains("[sdlc pre-commit] BLOCKED Credential file staged: deploy/id_rsa") && subject.err().contains("[sdlc commit-msg] BLOCKED Commit subject 'no type'")));
        Proc good = agentCommits(repo, "chore: a file");
        check("commit hooks: " + jar + (passes ? " a good commit passes: " : " no commit passes: ") + good.err(), good.ok() == passes);
    }

    private static Proc agentCommits(Path repo, String message) {
        return agent(repo, "git", "commit", "-q", "-m", message);
    }

    private static Proc agent(Path repo, String... command) {
        return Proc.runWithEnv(repo, Map.of("CLAUDECODE", "1"), null, 120, command);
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
        // the build stands for one that runs git: it must not get the names git gives its hooks, which lead into the commit
        write(copy, ".agent/sdlc.yml", OFF + "audit:\n  commitRecord: on\nbuild:\n  verify: 'test -z \"$GIT_INDEX_FILE\"'\n");
        write(copy, ".hooks/pre-commit", "#!/bin/sh\nexec sh .agent/bin/sdlc git-hook pre-commit\n");
        copy.resolve(".hooks/pre-commit").toFile().setExecutable(true);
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
        check("commit hook: the verify of a real commit passes, and its build gets no name of the commit's index: " + commit.out() + commit.err(),
                (commit.out() + commit.err()).contains("[sdlc] verify passed") && message.contains("Audit-Verify: passed on "));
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
        return start(repo, call, Map.of(), words);
    }

    private static String start(Path repo, String call, Map<String, String> env, String... words) {
        List<String> cmd = new java.util.ArrayList<>(List.of("sh", repo.resolve(".agent/bin/sdlc").toString()));
        cmd.addAll(List.of(words));
        Map<String, String> all = new java.util.HashMap<>(env);
        all.put("PATH", repo.resolve("stub") + ":" + System.getenv("PATH"));
        return Proc.runWithEnv(repo, all, call, 120, cmd.toArray(String[]::new)).out();
    }
}
