package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.cli.AgentTools;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.util.Json;
import sdlc.util.Proc;

// Without the workflow the hook after a tool starts Java only where it has work. bin/sdlc decides by words of the call.
final class HookStartTests {
    private HookStartTests() {}

    private static final String OFF = "stack: node\nworkflow:\n  enabled: false\n";

    static void run(Path kit) throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-hook-start");
            registered();
            Path launcher = kit.resolve(".agent/bin/sdlc");
            if (Proc.WINDOWS || !Files.isRegularFile(launcher)) return;
            Files.createDirectories(repo.resolve(".agent/bin"));
            Files.copy(launcher, repo.resolve(".agent/bin/sdlc"));
            write(repo, ".agent/.build/.stamp", "1");
            write(repo, ".agent/.build/sdlc/Main.class", "");
            // in place of Java: says with which words it was started, and what it was given to read
            write(repo, "stub/java", "#!/bin/sh\nshift 3\necho \"$*\"\ncat\n");
            repo.resolve("stub/java").toFile().setExecutable(true);
            started(repo);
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
