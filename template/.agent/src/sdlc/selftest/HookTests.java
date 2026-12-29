package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.stream.Stream;

import sdlc.Main;
import sdlc.cli.HookFormat;
import sdlc.cli.Hooks;
import sdlc.core.AgentRun;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.guard.Decision;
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
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-hooktest");
            Proc.run(repo, "git", "init", "-q", "-b", "develop");
            Files.createDirectories(repo.resolve(".agent"));
            Files.writeString(repo.resolve(".agent/sdlc.yml"), "stack: java-maven\n");
            Files.createDirectories(repo.resolve("src/main/java/a"));
            Files.createDirectories(repo.resolve("src/test/java/a"));
            Files.writeString(repo.resolve("src/main/java/a/A.java"), "package a;\nclass A {}\n");
            Files.writeString(repo.resolve("src/test/java/a/ATest.java"), "package a;\nclass ATest {\n    @org.junit.jupiter.api.Disabled\n    @org.junit.jupiter.api.Test\n    void t() {}\n}\n");
            fileNotes(repo);
            editorTool(repo);
            prNotes(repo);
            registered(repo);
            questions(repo);
            gitHooks(repo);
        });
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

    // An editor whose argument `command` is what it does, not a shell line: the file it names is judged as with every other edit.
    private static void editorTool(Path repo) {
        for (String verb : List.of("str_replace", "create", "insert", "undo_edit", "delete")) {
            for (String file : List.of(".agent/sdlc.yml", "AGENTS.md", ".agent/local.env", "../elsewhere/a.txt")) {
                Decision d = editor(repo, "str_replace_editor", verb, file);
                check("hooks: the editor's " + verb + " of " + file + " is refused as any edit", d.denied() && d.reason().equals(Hooks.decide("Edit", Map.of("path", repo.resolve(file).normalize().toString()), repo).reason()));
            }
            check("hooks: the editor's " + verb + " of a draft is free, and of a document judged as any edit", editor(repo, "str_replace_editor", verb, ".sdlc/PROJ-1/drafts/tide.md").kind() == Decision.Kind.ALLOW
                    && editor(repo, "str_replace_editor", verb, "docs/tide.md").equals(Hooks.decide("Edit", Map.of("path", repo + "/docs/tide.md"), repo)));
        }
        check("hooks: another editor's edit of a guardrail file is refused", editor(repo, "str_replace_based_edit_tool", "insert", ".agent/sdlc.yml").denied()
                && editor(repo, "text_editor", "write", ".agent/sdlc.yml").denied() && Hooks.decide("editor", Map.of("command", List.of("create"), "path", ".agent/sdlc.yml"), repo).denied());
        check("hooks: the editor may look at a guardrail file, and at no credential file", editor(repo, "str_replace_editor", "view", ".agent/sdlc.yml").kind() == Decision.Kind.ALLOW
                && editor(repo, "str_replace_editor", "view", ".agent/local.env").denied() && editor(repo, "read_lines", "tail", ".agent/sdlc.yml").kind() == Decision.Kind.ALLOW);
        for (String tool : List.of("Edit", "Write", "MultiEdit", "NotebookEdit", "apply_patch", "edit", "create", "create_file", "replace_string_in_file", "insert_edit_into_file", "text_editor", "runner")) {
            check("hooks: an argument `command: view` makes no read of " + tool, editor(repo, tool, "view", ".agent/sdlc.yml").denied()
                    && editor(repo, tool, "view", "docs/tide.md").equals(Hooks.decide(tool, Map.of("path", repo + "/docs/tide.md"), repo)));
        }
        check("hooks: the other editor that has a view looks at a guardrail file too", editor(repo, "str_replace_based_edit_tool", "view", ".agent/sdlc.yml").kind() == Decision.Kind.ALLOW);
        for (String shell : List.of("Bash", "bash", "shell", "local_shell", "run_in_terminal", "PowerShell", "exec_command")) {
            check("hooks: a shell tool is judged by its command: " + shell, Hooks.decide(shell, Map.of("command", "git status", "path", ".agent"), repo).kind() == Decision.Kind.ALLOW
                    && Hooks.decide(shell, Map.of("command", "git push --force", "path", "docs/tide.md"), repo).denied() && Hooks.decide(shell, Map.of("command", "echo x > .agent/sdlc.yml"), repo).denied());
        }
        for (String write : List.of("mcp__editor__str_replace_editor", "mcp__files__edit", "mcp__shell__exec")) {
            check("hooks: an MCP tool that writes is refused, also with a command and a file: " + write, editor(repo, write, "insert", "docs/tide.md").denied());
        }
        check("hooks: an MCP tool with a command and a file keeps the rules of MCP: no credential file, and a question where its name tells no reading",
                editor(repo, "mcp__files__view", "view", ".agent/local.env").denied() && editor(repo, "mcp__editor__text_editor", "view", "docs/tide.md").kind() == Decision.Kind.ASK
                        && editor(repo, "mcp__files__view", "view", "docs/tide.md").kind() == Decision.Kind.ALLOW);
        check("hooks: a command stays judged as one where the tool is not known and names a file too", Hooks.decide("runner", Map.of("command", "git push --force", "path", "docs/tide.md"), repo).denied());
    }

    private static Decision editor(Path repo, String tool, String verb, String file) {
        return Hooks.decide(tool, Map.of("command", verb, "path", repo.resolve(file).normalize().toString()), repo);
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
        // A damaged audit log must not make a successful update look like nothing moved.
        Files.write(repo.resolve(".sdlc/logs/sync.jsonl"), new byte[] { (byte) 0xff }, java.nio.file.StandardOpenOption.APPEND);
        hook(repo, new Fakes.Tracker(), "Bash", create);
        check("hooks: Jira updates come from this sync even if the history is unreadable",
                code == 0 && out.contains("PROJ-2 -> In Progress, PROJ-1 -> In Progress.") && !out.contains("nothing moved"));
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
                    && Files.readString(repo.resolve(file)).contains(" hook pre-tool-use --for " + (file.startsWith(".codex") ? "codex;" : "claude;"))
                    && !Json.obj(((List<?>) hooks.get("SubagentStart")).get(0)).containsKey("matcher") && Files.readString(repo.resolve(file)).contains(" hook subagent-start --for ")
                    && file.startsWith(".codex") == "block".equals(Json.obj(((List<?>) Json.obj(((List<?>) hooks.get("PreToolUse")).get(0)).get("hooks")).get(0)).get("onFailure"))
                    && Stream.of("Read", "Grep", "Glob", "LS", "WebFetch", "WebSearch", "Task", "TodoWrite", "mcp__atlassian__getJiraIssue").noneMatch(t -> runs(post, t));
        }
        check("hooks: Claude Code and Codex run the guard before every tool, and the hook after a tool use only after tools that change files or run commands; each names its program, every subagent hears where its scratch folder is, and in Codex a guard that fails blocks the call"
                + (shaped ? "" : " (said " + out.strip() + ")"), shaped);
        Files.writeString(repo.resolve(".agent/sdlc.yml"), "stack: java-maven\n");
    }

    private static final String FREE = "git status", QUESTION = "curl https://example.com/a", REFUSED = "git push --force origin HEAD";

    // A question of the guard stays a question while a person may be there, and is a refusal with its reason when nobody is.
    private static void questions(Path repo) throws IOException {
        Path rules = repo.resolve(".agent/sdlc.yml"), log = repo.resolve(".sdlc/logs/guard-decisions.jsonl");
        Files.deleteIfExists(log);
        String asked = Hooks.decide("Bash", Map.of("command", QUESTION), repo).reason();
        Map<String, String> before = AgentRun.useEnv(Map.of());
        try {
            for (String format : List.of("claude", "codex", "copilot")) {
                // setting, CI, permission_mode, and whether nobody is there
                for (String[] c : List.of(new String[] {"", "", "default", ""}, new String[] {"auto", "", "", ""}, new String[] {"auto", "false", "acceptEdits", ""},
                        new String[] {"auto", "", "bypassPermissions", ""}, new String[] {"", "true", "default", "CI=true"}, new String[] {"auto", "true", "", "CI=true"},
                        new String[] {"auto", "", "dontAsk", "permission mode dontAsk"}, new String[] {"always", "", "default", "guard.unattended: always"},
                        new String[] {"never", "true", "dontAsk", ""},
                        new String[] {"auto", "TRUE", "", "CI=true"}, new String[] {"yes", "", "", "guard.unattended: yes"})) {
                    Files.writeString(rules, "stack: java-maven\n" + (c[0].isEmpty() ? "" : "guard:\n  unattended: " + c[0] + "\n"));
                    AgentRun.useEnv(c[1].isEmpty() ? Map.of() : Map.of("CI", c[1]));
                    String shown = "questions, " + format + ", guard.unattended '" + c[0] + "', CI '" + c[1] + "', permission_mode '" + c[2] + "': ";
                    pre(repo, format, c[2], QUESTION);
                    if (c[3].isEmpty() && format.equals("codex")) check(shown + "Codex would run what a hook asks about, so the question is a refusal, with a person there too", code == 2 && word("deny")
                            && out.contains(asked) && out.contains("program cannot ask for it") && !out.contains("nobody is there") && out.contains("take that way") && out.contains("ask the person to do this step themselves, outside the agent"));
                    else if (c[3].isEmpty()) check(shown + "a question stays a question", code == 0 && word("ask") && out.contains("Needs human approval: ") && out.contains(asked));
                    else check(shown + "a question is a refusal with its reason, why, and what to do", code == 2 && word("deny") && out.contains(asked)
                            && out.contains("nobody is there to give it (" + c[3] + ")") && out.contains("take that way") && out.contains("report it to the person as an open point"));
                    pre(repo, format, c[2], FREE);
                    boolean free = code == 0 && out.isEmpty();
                    pre(repo, format, c[2], REFUSED);
                    check(shown + "what is allowed and what is refused do not change", free && code == 2 && word("deny") && !out.contains("nobody is there") && !out.contains("cannot ask for it"));
                }
            }
            AgentRun.useEnv(Map.of());
            Files.writeString(rules, "stack: java-maven\n");
            for (String name : List.of("cursor", "Codex", "true")) {
                pre(repo, name, "default", QUESTION);
                check("questions: a hook for the unknown program '" + name + "' gets a refusal, not a question", code == 2 && word("deny") && out.contains("cannot ask for it"));
            }
            AgentRun.useEnv(Map.of("CI", "true"));
            pre(repo, "claude", "default", "CI=false " + QUESTION);
            boolean kept = code == 2 && out.contains("nobody is there");
            pre(repo, "claude", "default", "echo 'guard: {unattended: never}' >> .agent/sdlc.yml");
            check("questions: an agent does not turn the refusal back into a question, by a variable of its command or by the rules file", kept && code == 2 && word("deny"));
            check("questions: config check names a wrong guard.unattended", Config.parse("guard:\n  unattended: yes\n").problems().contains("guard.unattended must be auto, always or never")
                    && Stream.of("auto", "always", "never").noneMatch(v -> Config.parse("guard:\n  unattended: " + v + "\n").problems().toString().contains("guard.unattended")));
            Files.deleteIfExists(log);
            for (String command : List.of(QUESTION, QUESTION, REFUSED)) pre(repo, "claude", "default", command);
            AgentRun.useEnv(Map.of());
            pre(repo, "claude", "default", QUESTION);
            String logged = Files.readString(log);
            check("questions: the log tells a question nobody could answer from a refusal and from a question to a person", logged.lines().filter(l -> l.contains("\"decision\":\"UNANSWERED\"")).count() == 2
                    && logged.lines().filter(l -> l.contains("\"decision\":\"DENY\"")).count() == 1 && logged.lines().filter(l -> l.contains("\"decision\":\"ASK\"")).count() == 1);
            main(repo, "", "retro");
            int refusals = out.indexOf("Hook refusals (what agents tried):\n- 1x "), open = out.indexOf("Questions nobody could answer (refused: no person was there, or the agent's program cannot ask):\n- 2x " + asked.substring(0, 40));
            check("questions: retro counts them and groups them by reason, apart from the refusals" + (open > 0 ? "" : " (said " + out.strip() + ")"),
                    out.contains("hook refusals: 1, questions nobody could answer: 2\n") && refusals > 0 && open > refusals);
            Files.delete(log);
            main(repo, "", "retro");
            check("questions: retro has no such part when every question had a person", out.contains("questions nobody could answer: 0") && !out.contains("Questions nobody could answer"));
        } finally {
            AgentRun.useEnv(before);
            Files.writeString(rules, "stack: java-maven\n");
        }
    }

    private static boolean word(String decision) {
        return out.contains("\"permissionDecision\":\"" + decision + "\"");
    }

    private static void pre(Path repo, String format, String mode, String command) {
        main(repo, "{\"tool_name\":\"Bash\",\"tool_input\":{\"command\":" + Json.quote(command) + "},\"cwd\":" + Json.quote(repo.toString())
                + (mode.isEmpty() ? "" : ",\"permission_mode\":" + Json.quote(mode)) + "}", "hook", "pre-tool-use", "--for", format);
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
        List<List<String>> calls = new java.util.ArrayList<>();
        try {
            Proc.watch(calls::add);
            main(repo, "", "git-hook", "pre-commit");
        } finally {
            Proc.watch(null);
        }
        check("hooks: without locked tests the hook checks staged files and skips the separate query for deletions",
                calls.stream().anyMatch(c -> c.contains("--cached")) && calls.stream().noneMatch(c -> c.contains("--diff-filter=D")));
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
        TestOutput result = TestOutput.both(run::getAsInt);
        code = result.code();
        out = result.out() + result.err();
    }
}
