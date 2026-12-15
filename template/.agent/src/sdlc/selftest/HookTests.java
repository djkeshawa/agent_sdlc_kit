package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.stream.Stream;

import sdlc.Main;
import sdlc.cli.HookFormat;
import sdlc.cli.Hooks;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.workflow.IssueTracker;
import sdlc.workflow.Sync;
import sdlc.workflow.Workflow;

// What the hooks after a tool use and at a session's start tell the agent: only what is true.
final class HookTests {
    private HookTests() {}

    private static int code;
    private static String out = "";

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-hooktest").toRealPath();
        try {
            Proc.run(repo, "git", "init", "-q", "-b", "develop");
            Files.createDirectories(repo.resolve(".agent"));
            Files.writeString(repo.resolve(".agent/sdlc.yml"), "stack: java-maven\n");
            Files.createDirectories(repo.resolve("src/main/java/a"));
            Files.createDirectories(repo.resolve("src/test/java/a"));
            Files.writeString(repo.resolve("src/main/java/a/A.java"), "package a;\nclass A {}\n");
            Files.writeString(repo.resolve("src/test/java/a/ATest.java"), "package a;\nclass ATest {\n    @org.junit.jupiter.api.Disabled\n    @org.junit.jupiter.api.Test\n    void t() {}\n}\n");
            fileNotes(repo);
            prNotes(repo);
            registered(repo);
            gitHooks(repo);
        } finally {
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            try (Stream<Path> s = Files.walk(repo)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    // A tool that only read a file changed nothing: no note says it did.
    private static void fileNotes(Path repo) {
        String main = repo.resolve("src/main/java/a/A.java").toString(), test = repo.resolve("src/test/java/a/ATest.java").toString();
        boolean quiet = true;
        for (String read : List.of("Read", "read_file", "view")) {
            for (String file : List.of(main, test)) {
                post(repo, read, "{\"file_path\":" + Json.quote(file) + "}");
                quiet &= code == 0 && !out.contains("You changed main code") && !out.contains("contains a disabled or focused test");
            }
        }
        check("hooks: after a tool that only read a file, no note says the file was changed" + (quiet ? "" : " (said " + out.strip() + ")"), quiet);
        post(repo, "Edit", "{\"file_path\":" + Json.quote(main) + "}");
        check("hooks: after an edit of main code, the note asks for its test", code == 0 && out.contains("You changed main code (src/main/java/a/A.java)"));
        post(repo, "Write", "{\"file_path\":" + Json.quote(test) + "}");
        check("hooks: after a write of a test file with a disabled test, the note says the git hook refuses it",
                code == 0 && out.contains("Test file src/test/java/a/ATest.java contains a disabled or focused test"));
    }

    // After `gh pr create` the note says what the sync found and moved, not what it hoped for. Here no pull request can be found:
    // the repository has no remote.
    private static void prNotes(Path repo) throws IOException {
        String create = "{\"command\":\"gh pr create --base develop --title x\"}";
        post(repo, "Bash", create);
        check("hooks: after gh pr create with no story in progress, the note says nothing moved in Jira" + (out.contains("No story is in progress") ? "" : " (said " + out.strip() + ")"),
                code == 0 && out.contains("No story is in progress, so nothing moved in Jira.") && !out.contains("In Review") && !out.contains("linked"));
        Files.createDirectories(repo.resolve(".sdlc"));
        Files.writeString(repo.resolve(".sdlc/current.json"), "{\"story\":\"PROJ-1\",\"task\":\"\"}");
        post(repo, "Bash", create);
        check("hooks: after gh pr create that made no pull request, the note says none was found and nothing moved" + (out.contains("No open pull request") ? "" : " (said " + out.strip() + ")"),
                code == 0 && out.contains("No open pull request was found for this branch, so nothing moved in Jira.") && !out.contains("In Review") && !out.contains("linked"));
        Files.writeString(repo.resolve(".sdlc/current.json"), "{\"story\":\"PROJ-1\",\"task\":\"PROJ-2\"}");
        Files.createDirectories(repo.resolve(".sdlc/PROJ-1"));
        Files.writeString(repo.resolve(".sdlc/PROJ-1/state.json"), "{\"story\":\"PROJ-1\",\"tasks\":{\"PROJ-2\":{\"status\":\"in-progress\"}}}");
        IssueTracker down = (IssueTracker) Proxy.newProxyInstance(IssueTracker.class.getClassLoader(), new Class<?>[] {IssueTracker.class}, (p, m, a) -> {
            throw new IllegalStateException("cannot reach jira.test");
        });
        hook(repo, down, "Bash", create);
        check("hooks: after gh pr create while Jira is down, the note does not say a pull request was made" + (out.contains("is not known") ? "" : " (said " + out.strip() + ")"),
                code == 0 && out.contains("Could not update Jira (cannot reach jira.test).") && out.contains("Whether gh pr create made a pull request is not known")
                        && !out.contains("after the PR was created"));
        hook(repo, new Fakes.Tracker(), "Bash", create);
        check("hooks: after gh pr create that made no pull request, the note names each ticket the sync moved" + (out.contains("PROJ-2 -> ") ? "" : " (said " + out.strip() + ")"),
                code == 0 && out.contains("No open pull request was found for this branch. Jira: PROJ-2 -> In Progress, PROJ-1 -> In Progress.")
                        && !out.contains("nothing moved"));
        // an earlier sync saw pull request #7; gh sees none now (logged out, no network)
        Files.writeString(repo.resolve(".sdlc/PROJ-1/state.json"),
                "{\"story\":\"PROJ-1\",\"tasks\":{},\"pr\":{\"number\":\"7\",\"url\":\"https://github.test/pull/7\",\"state\":\"OPEN\",\"linked\":\"true\"}}");
        hook(repo, new Fakes.Tracker(), "Bash", create);
        check("hooks: after gh pr create, the note names the pull request gh sees now, not one an earlier sync saved" + (out.contains("#7") ? " (said " + out.strip() + ")" : ""),
                code == 0 && out.contains("No open pull request was found for this branch") && !out.contains("#7"));
        Files.delete(repo.resolve(".sdlc/PROJ-1/state.json"));
        Files.delete(repo.resolve(".sdlc/current.json"));
    }

    // Claude Code and Codex start the hook after a tool use only for a tool that changes files or runs a command; the guard before
    // every tool use stays registered for every tool. Both read the matcher as a pattern of the whole tool name.
    private static void registered(Path repo) throws IOException {
        Files.writeString(repo.resolve(".agent/sdlc.yml"), "stack: java-maven\ntools: [claude, codex]\n");
        main(repo, "", "config", "apply");
        boolean shaped = code == 0;
        for (String file : List.of(".claude/settings.json", ".codex/hooks.json")) {
            Map<String, Object> hooks = Json.obj(Json.obj(Json.parse(Files.readString(repo.resolve(file)))).get("hooks"));
            String pre = String.valueOf(Json.obj(((List<?>) hooks.get("PreToolUse")).get(0)).get("matcher"));
            String post = String.valueOf(Json.obj(((List<?>) hooks.get("PostToolUse")).get(0)).get("matcher"));
            shaped &= pre.equals("*") && Stream.of("Bash", "PowerShell", "Edit", "MultiEdit", "Write", "NotebookEdit", "apply_patch").allMatch(t -> runs(post, t))
                    && Stream.of("Read", "Grep", "Glob", "LS", "WebFetch", "WebSearch", "Task", "TodoWrite", "mcp__atlassian__getJiraIssue").noneMatch(t -> runs(post, t));
        }
        check("hooks: Claude Code and Codex run the guard before every tool, and the hook after a tool use only after tools that change files or run commands"
                + (shaped ? "" : " (said " + out.strip() + ")"), shaped);
        Files.writeString(repo.resolve(".agent/sdlc.yml"), "stack: java-maven\n");
    }

    // core.hooksPath is local to a clone: a fresh clone has no git hooks until a person runs setup. The session's start says so.
    private static void gitHooks(Path repo) {
        String warning = "Warning: git hooks are not active in this clone, so commits and pushes are not checked. Ask a person to run: java .agent/Sdlc.java setup";
        boolean warned = true;
        for (String path : List.of("", ".custom", ".githooks-old")) {
            if (!path.isEmpty()) Proc.run(repo, "git", "config", "core.hooksPath", path);
            main(repo, "", "hook", "session-start", "--for", "claude");
            warned &= code == 0 && out.contains(warning);
        }
        check("hooks: the session's start warns when the git hooks of the clone are not the kit's" + (warned ? "" : " (said " + out.strip() + ")"), warned);
        boolean quiet = true, doctor = true;
        for (String path : List.of(".githooks", "./.githooks", ".githooks/", repo.resolve(".githooks").toString())) {
            Proc.run(repo, "git", "config", "core.hooksPath", path);
            main(repo, "", "hook", "session-start", "--for", "claude");
            quiet &= code == 0 && out.contains("Rules: ") && !out.contains("git hooks are not active");
            main(repo, "", "doctor");
            doctor &= out.contains("\nOK    git hooks active\n");
        }
        check("hooks: the session's start has no warning when the kit's git hooks are active, also named ./.githooks or by the folder's full path"
                + (quiet ? "" : " (said " + out.strip() + ")"), quiet);
        check("hooks: doctor says OK for git hooks active, also with core.hooksPath ./.githooks, .githooks/ or the folder's full path", doctor);
        Proc.run(repo, "git", "config", "core.hooksPath", ".githooks");
    }

    // "*" or nothing: every tool, as both agents read it
    private static boolean runs(String matcher, String tool) {
        return matcher.equals("*") || matcher.isEmpty() || tool.matches(matcher);
    }

    private static void post(Path repo, String tool, String args) {
        main(repo, "{\"tool_name\":" + Json.quote(tool) + ",\"tool_input\":" + args + ",\"cwd\":" + Json.quote(repo.toString()) + "}", "hook", "post-tool-use", "--for", "claude");
    }

    // The hook after a tool use with this tracker in place of Jira.
    private static void hook(Path repo, IssueTracker jira, String tool, String args) throws IOException {
        Ctx.init(repo);
        Sync sync = new Workflow(jira, new Fakes.Wiki(), new Fakes.Recorder()).sync;
        capture(() -> Hooks.run("post-tool-use", "{\"tool_name\":" + Json.quote(tool) + ",\"tool_input\":" + args + "}", HookFormat.of("claude"), sync));
    }

    private static void main(Path repo, String stdin, String... args) {
        capture(() -> Main.run(args, stdin, repo));
    }

    private static void capture(IntSupplier run) {
        PrintStream so = System.out, se = System.err;
        ByteArrayOutputStream o = new ByteArrayOutputStream(), e = new ByteArrayOutputStream();
        System.setOut(new PrintStream(o, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(e, true, StandardCharsets.UTF_8));
        try {
            code = run.getAsInt();
        } finally {
            System.setOut(so);
            System.setErr(se);
        }
        out = o.toString(StandardCharsets.UTF_8).replace("\r\n", "\n") + e.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
