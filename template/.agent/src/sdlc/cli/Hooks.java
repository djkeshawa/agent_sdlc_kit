package sdlc.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import sdlc.core.AgentRun;
import sdlc.core.BranchRule;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.guard.Decision;
import sdlc.guard.FileRules;
import sdlc.guard.Guard;
import sdlc.util.Glob;
import sdlc.util.Json;
import sdlc.util.ShellWords;
import sdlc.workflow.Checks;
import sdlc.workflow.Gates;
import sdlc.workflow.Sync;
import sdlc.workflow.Verify;

public final class Hooks {
    private Hooks() {}

    public static int run(String event, String stdin, HookFormat format, Sync sync) {
        if (Files.exists(Ctx.work("hook-debug"))) Store.log("hook-payloads", Store.map("event", event, "stdin", stdin));
        Map<String, Object> input = stdin.isBlank() ? new LinkedHashMap<>() : Json.obj(Json.parse(stdin));
        return switch (event) {
            case "pre-tool-use" -> preToolUse(input, format);
            case "post-tool-use" -> postToolUse(input, format, sync);
            case "stop" -> stop(format, sync);
            case "session-start" -> sessionStart(input, format);
            case "session-end" -> {
                OwnBranch.end(input);
                yield 0;
            }
            case "subagent-start" -> subagentStart(input, format);
            default -> 0;
        };
    }

    private static Path shellFolder(Map<String, Object> input) {
        return Guard.folder(Ctx.root, Ctx.root, input.get("cwd"));
    }

    public static String toolName(Map<String, Object> input) {
        Object n = input.getOrDefault("tool_name", input.get("toolName"));
        return n == null ? "" : n.toString();
    }

    public static Map<String, Object> toolArgs(Map<String, Object> input) {
        Object a = input.getOrDefault("tool_input", input.get("toolArgs"));
        if (a instanceof String s) {
            try {
                a = Json.parse(s);
            } catch (RuntimeException e) {
                return new LinkedHashMap<>(Map.of("raw", s));
            }
        }
        return a instanceof Map ? Json.obj(a) : new LinkedHashMap<>();
    }

    static int preToolUse(Map<String, Object> input, HookFormat format) {
        String tool = toolName(input);
        Map<String, Object> args = toolArgs(input);
        List<Guard> judged = new ArrayList<>();
        Supplier<Guard> fresh = () -> {
            Guard made = guard(args, shellFolder(input));
            made.session(input);
            judged.add(made);
            return made;
        };
        Guard guard = fresh.get();
        Decision d = decide(guard, fresh, tool, args);
        // a script of the agent's scratch folder that may run (or that a person may approve): its text is kept, so what ran can be
        // read. A script whose copy cannot be kept does not run unasked.
        // of either judgement, where there were two
        Map<Object, Map<String, String>> runs = new LinkedHashMap<>();
        for (Guard one : d.denied() ? List.<Guard>of() : judged) {
            for (Map<String, String> k : one.keepScratchRuns(Ctx.work("logs", "scratch"))) runs.putIfAbsent(k.get("file"), k);
        }
        List<Map<String, String>> kept = List.copyOf(runs.values());
        for (Map<String, String> k : kept) {
            if (k.containsKey("problem")) {
                d = d.strictest(new Decision(Decision.Kind.ASK, "the guard could not keep a copy of `" + sdlc.util.SafeOut.oneLine(k.get("file")) + "` in .sdlc/logs/scratch ("
                        + sdlc.util.SafeOut.oneLine(k.get("problem")) + "), and a script from the scratch folder runs only with a copy kept. Approve only if you read the script."));
            }
        }
        if (d.kind() == Decision.Kind.ALLOW && kept.isEmpty()) {
            CommitRecord.seen(input, "ALLOW", "");
            return 0;
        }
        // the logs call a question nobody could answer UNANSWERED, with the question as its reason; the agent gets a refusal
        Decision answer = d.kind() == Decision.Kind.ASK ? unanswered(d, AgentRun.nobodyThere(input.get("permission_mode")), format) : d;
        String decision = answer == d ? d.kind().name() : "UNANSWERED";
        CommitRecord.seen(input, decision, d.reason());
        String story = Work.currentStory(), branch = Git.branch();
        if (d.kind() != Decision.Kind.ALLOW) {
            Store.log("guard-decisions", Store.map("tool", tool, "decision", decision, "reason", d.reason(), "story", story, "branch", branch));
        }
        for (Map<String, String> k : kept) {
            Store.log("scratch-runs", Store.map("file", k.get("file"), "sha256", k.get("sha256"), "copy", k.containsKey("problem") ? "not kept: " + k.get("problem") : k.get("copy"),
                    "decision", decision, "story", story, "branch", branch));
        }
        return emit(answer, format);
    }

    // The question itself while a person can answer it. guard.unattended: never does not change what Codex can do.
    private static Decision unanswered(Decision question, String nobody, HookFormat format) {
        if (nobody == null && format.asks()) return question;
        String why = nobody != null ? "nobody is there to give it (" + nobody + ")" : "the agent's program cannot ask for it (Codex runs a call that a hook asks about)";
        String open = nobody != null ? "go on without it and report it to the person as an open point." : "ask the person to do this step themselves, outside the agent, or go on without it and report it as an open point.";
        return Decision.deny("this needs a person's approval, and " + why + ". The question was: " + question.reason()
                + " Agent: if the question names a way that needs no approval, take that way. Else do not try this again: " + open);
    }

    public static Decision decide(String tool, Map<String, Object> args) {
        return decide(tool, args, null);
    }

    public static Decision decide(String tool, Map<String, Object> args, Path shellFolder) {
        return decide(guard(args, shellFolder), () -> guard(args, shellFolder), tool, args);
    }

    private static Guard guard(Map<String, Object> args, Path shellFolder) {
        Path base = shellFolder == null ? Ctx.root : shellFolder;
        Path workdir = Guard.folder(Ctx.root, base, args.containsKey("workdir") ? args.get("workdir") : args.get("cwd"));
        return Gates.guard(workdir != null ? workdir : shellFolder);
    }

    // A ".." behind a link: the words of a path name one place and the system reaches another, and a program may go by either. Where
    // that happens the call is judged both ways and the stricter answer counts.
    private static Decision decide(Guard guard, Supplier<Guard> again, String tool, Map<String, Object> args) {
        Decision d = decide(guard, tool, args);
        if (d.denied() || !guard.folders.leftTheWords()) return d;
        Guard words = again.get();
        words.folders.goByWords();
        return d.strictest(decide(words, tool, args));
    }

    private static Decision decide(Guard guard, String tool, Map<String, Object> args) {
        Decision sub = guard.mcp.subagent(tool, args);
        if (sub != null) return sub;
        if (guard.mcp.isExternal(tool)) return guard.mcp.check(tool).strictest(guard.mcp.files(args));
        Object command = args.get("command");
        if (command instanceof List<?> argv) command = ShellWords.join(argv.stream().map(String::valueOf).toList());
        if (command instanceof String cmd) {
            // Codex sends a file edit as {"command": "*** Begin Patch..."}: only its file names count, as for any edit. Its lines are text, not commands.
            if (tool.equals("apply_patch") && FileRules.isPatch(cmd)) {
                List<String> patched = FileRules.paths(Map.of("input", cmd));
                return patched.isEmpty() ? new Decision(Decision.Kind.ASK, "this patch names no file the guard can read. Approve only if every file it changes is inside the task scope.") : guard.files.checkEdit(patched, tool, args);
            }
            Decision d = guard.shell.check(cmd, tool.equals("Bash"));
            if (d.denied()) return d;
            if (cmd.contains("*** ")) d = d.strictest(guard.files.checkEdit(FileRules.paths(Map.of("input", cmd))));
            // str_replace_editor {"command": "insert", "path": ...}: the word says what the editor does with the file it names
            List<String> named = SHELL_TOOL.matcher(tool).find() ? List.of() : FileRules.paths(args);
            return named.isEmpty() ? d : d.strictest(cmd.equals("view") && VIEWERS.contains(tool) || isReadTool(tool) ? guard.files.checkRead(named) : guard.files.checkEdit(named, tool, args));
        }
        List<String> paths = FileRules.paths(args);
        if (!paths.isEmpty()) return isReadTool(tool) ? guard.files.checkRead(paths) : guard.files.checkEdit(paths, tool, args);
        return Decision.allow();
    }

    // the editors whose argument `command` can be `view`; with any other tool the word makes no call a read
    private static final java.util.Set<String> VIEWERS = java.util.Set.of("str_replace_editor", "str_replace_based_edit_tool");
    private static final java.util.regex.Pattern SHELL_TOOL = java.util.regex.Pattern.compile("(?i)bash|shell|terminal|exec");

    private static boolean isReadTool(String tool) {
        String t = tool.toLowerCase(Locale.ROOT);
        return t.matches(".*(read|view|open|get_file|list_dir|search|grep|glob|find|errors|usages).*")
                && !t.matches(".*(edit|write|create|replace|insert|patch|delete|rename|move).*");
    }

    public static int emit(Decision d, HookFormat format) {
        if (d.kind() == Decision.Kind.ALLOW) return 0;
        String reason = sdlc.util.SafeOut.clean((d.denied() ? "Refused by project guardrail: " : "Needs human approval: ") + d.reason());
        System.out.println(Json.write(format.permission(d.denied() ? "deny" : "ask", reason)));
        if (d.denied()) {
            System.err.println(reason);
            return 2; // exit 2 = deny in VS Code and the Copilot CLI
        }
        return 0;
    }

    static int postToolUse(Map<String, Object> input, HookFormat format, Sync sync) {
        String tool = toolName(input);
        Map<String, Object> args = toolArgs(input);
        List<String> paths = FileRules.paths(args);
        String story = Work.currentStory();
        Store.log("tool-use", Store.map("tool", tool, "paths", String.join(",", paths), "story", story));
        List<String> notes = new ArrayList<>();
        if (args.get("command") instanceof String cmd && (cmd.contains("gh pr create") || cmd.contains("gh pr new"))) notes.add(prNote(sync, story));
        FileRules files = Gates.guard(shellFolder(input)).files;
        var main = Checks.mainCode();
        var tests = Glob.matching(Ctx.cfg.list("paths.test"));
        for (String path : isReadTool(tool) ? List.<String>of() : paths) {
            String rel = files.relative(path);
            if (Ctx.cfg.workflow() && main.test(rel)) notes.add("You changed main code (" + rel + "). Add or update the test that proves it, then run: java .agent/Sdlc.java verify");
            try {
                if (tests.test(rel) && Files.isRegularFile(Ctx.root.resolve(rel)) && Checks.containsDisabled(Files.readString(Ctx.root.resolve(rel)))) {
                    notes.add("Test file " + rel + " contains a disabled or focused test. The git hook refuses it. Fix the test instead.");
                }
            } catch (java.io.IOException ignored) {
            }
        }
        if (!isReadTool(tool)) notes.addAll(sdlc.lesson.Reminder.afterEdit(paths.stream().map(files::relative).distinct().toList(), input.getOrDefault("session_id", input.get("sessionId"))));
        if (!Ctx.cfg.workflow() && args.get("command") instanceof String cmd && Verify.isTest(cmd) && ended(input, args)) Verify.testsRan();
        String time = sdlc.workflow.TimeBudget.hookNote(Instant.now());
        if (!time.isEmpty()) notes.add(time);
        if (notes.isEmpty()) return 0;
        String text = String.join("\n", notes);
        System.out.println(Json.write(format.context("PostToolUse", text)));
        return 0;
    }

    // Whether the command ran to its end, as far as the agent's program says: not in the background, not stopped, no exit code but 0.
    private static boolean ended(Map<String, Object> input, Map<String, Object> args) {
        Map<String, Object> said = input.get("tool_response") instanceof Map<?, ?> r ? Json.obj(r) : Map.of();
        boolean failed = java.util.stream.Stream.of("exit_code", "exitCode").anyMatch(k -> said.get(k) instanceof Number n && n.intValue() != 0);
        return !failed && !Boolean.TRUE.equals(args.get("run_in_background")) && !Boolean.TRUE.equals(said.get("interrupted"));
    }

    /** Without the workflow: only what gh says about the pull request; null when it knows none. */
    public static String prNote(Map<String, Object> pr) {
        return pr != null && "OPEN".equals(pr.get("state")) ? "Pull request #" + Json.str(pr, "number") + " is open. Now wait for CI: java .agent/Sdlc.java ci wait"
                : "No open pull request was found for this branch. Read the output of gh pr create, fix the cause, then run it again.";
    }

    // Report this sync's changes, and ask gh again in case the pull request has changed since then.
    private static String prNote(Sync sync, String story) {
        if (!Ctx.cfg.workflow()) return prNote(Sync.currentPr("number,state"));
        if (story.isEmpty()) return "No story is in progress, so nothing moved in Jira. Run: java .agent/Sdlc.java sync <STORY>";
        String jira;
        try {
            jira = sync.update(story).text();
        } catch (RuntimeException e) {
            return "Could not update Jira (" + e.getMessage() + "). Whether gh pr create made a pull request is not known: check with gh pr view. Then run: java .agent/Sdlc.java sync";
        }
        Map<String, Object> pr = Sync.currentPr("number,state");
        if (pr != null && "OPEN".equals(pr.get("state"))) {
            return "Pull request #" + Json.str(pr, "number") + " is open. " + (jira.isEmpty() ? "Jira was already up to date." : jira) + " Now wait for CI: java .agent/Sdlc.java ci wait";
        }
        return "No open pull request was found for this branch" + (jira.isEmpty() ? ", so nothing moved in Jira." : ". " + jira)
                + " Read the output of gh pr create, fix the cause, then run it again.";
    }

    static int stop(HookFormat format, Sync sync) {
        String notes = String.join("\n", syncQuietly(sync));
        String reason = unverified();
        Map<String, Object> output = HookFormat.tell(reason.isEmpty() ? Store.map() : format.block(reason), notes);
        if (!output.isEmpty()) System.out.println(Json.write(output));
        return 0;
    }

    // Why the agent may not finish yet; empty when it may.
    private static String unverified() {
        if (Git.branchFiles().stream().noneMatch(Glob.matching(Verify.sources()))) return "";
        String fp = Verify.fingerprint();
        if (!fp.isEmpty() && fp.equals(String.valueOf(Verify.last().get("fingerprint")))) return "";
        Map<String, Object> blocks = Store.read(Ctx.work("stop-blocks.json"));
        int count = blocks.get(fp) instanceof Double d ? d.intValue() : 0;
        boolean failed = !fp.isEmpty() && fp.equals(Verify.lastFailed().get("fingerprint")), free = !Ctx.cfg.workflow();
        // without the workflow the project's own tests on this code are enough here: the hook before a push runs verify
        if (free && !failed && Verify.testsCurrent()) return "";
        int most = Ctx.cfg.num("guard.maxStopBlocks", 3);
        if (count >= (failed ? Math.min(1, most) : most)) return ""; // asking again for a build that failed on these files brings nothing new
        blocks.clear();
        blocks.put(fp, count + 1);
        Store.write(Ctx.work("stop-blocks.json"), blocks);
        return (failed ? "verify failed on the files as they are now. Fix every failure and run `java .agent/Sdlc.java verify` again. "
                : free ? "The code changed since its tests last ran. Run `java .agent/Sdlc.java verify` now, fix every failure, and only then finish. "
                : "The code changed since the last passing build. Run `java .agent/Sdlc.java verify` now, fix every failure, and only then finish. ")
                + "Report the result with the command output. If you cannot repair a failure, do not call the work finished: say " + (free ? "what fails" : "that verify fails") + ", and why.";
    }

    // What a person must know of Jira, once for each cause.
    private static List<String> syncQuietly(Sync sync) {
        String story = Work.currentStory();
        if (story.isEmpty()) return List.of();
        Map<String, Object> stamp = Store.read(Ctx.work("sync-stamp.json"));
        Object last = stamp.get("at");
        if (last != null && Duration.between(Instant.parse(last.toString()), Instant.now()).toSeconds() < 60) return List.of();
        Store.write(Ctx.work("sync-stamp.json"), Store.map("at", Instant.now().toString()));
        try {
            return sync.update(story).notes();
        } catch (RuntimeException e) {
            Store.log("sync", Store.map("story", story, "error", e.getMessage()));
            return List.of();
        }
    }

    // core.hooksPath is local to a clone: a fresh clone has no git hooks until a person runs setup. A warning, no refusal.
    static int sessionStart(Map<String, Object> input, HookFormat format) {
        String from = OwnBranch.make(input, format), scratch = scratchFolder(input);
        String status = Status.text();
        if (!from.isEmpty()) status = new StringBuilder(status).insert(status.indexOf('\n'), " (your own, made from " + from + " at this start and switched to)").toString();
        String text = (GitHooks.active() ? "" : "Warning: git hooks are not active in this clone, so commits and pushes are not checked. Ask a person to run: java .agent/Sdlc.java setup\n")
                + status + (Ctx.cfg.workflow() ? workflowRules() : RulesText.isShort("AGENTS.md") ? "" : RULES + FULL_TEXT + " People merge pull requests.") + lessons() + (scratch.isEmpty() ? "" : "\n" + scratch);
        System.out.println(Json.write(format.context("SessionStart", text)));
        QuickStart.refresh(false);
        return 0;
    }

    // A subagent gets none of the text of the session's start.
    static int subagentStart(Map<String, Object> input, HookFormat format) {
        String scratch = scratchFolder(input), text = (lessons() + (scratch.isEmpty() ? "" : "\n" + scratch)).strip();
        if (!text.isEmpty()) System.out.println(Json.write(format.context("SubagentStart", text)));
        return 0;
    }

    private static final int LESSONS_SHOWN = 4000;

    // Without the workflow the team's lessons come with the start, so that no agent has to open the file: the lines added to the one that
    // setup writes, the newest of a long one. Never through a link, which could show a file that no agent reads.
    private static String lessons() {
        if (Ctx.cfg.workflow()) return "";
        String text;
        try {
            Path file = Links.none(Ctx.root.resolve(Setup.LESSONS));
            if (!Files.isRegularFile(file) || Files.size(file) > 1 << 20) return "";
            List<String> seed = (Setup.LESSONS_TEXT + Setup.LESSONS_ALONE).lines().toList();
            text = String.join("\n", new String(Files.readAllBytes(file), StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank() && !seed.contains(l)).toList());
        } catch (IOException | UsageException e) {
            return "";
        }
        if (text.isEmpty()) return "";
        if (text.length() > LESSONS_SHOWN) {
            int from = text.length() - LESSONS_SHOWN, line = text.indexOf('\n', from);
            text = "(older lines are in " + Setup.LESSONS + ")\n" + text.substring(line < 0 ? from : line + 1);
        }
        return "\nThe lessons of this team (" + Setup.LESSONS + "):\n" + text;
    }

    private static String scratchFolder(Map<String, Object> input) {
        Guard guard = Gates.guard(null);
        guard.session(input);
        return guard.scratchTold();
    }

    // Without the workflow and without the short text in AGENTS.md, which says the same
    private static final String RULES = "\nRules: work on a branch of its own; never skip tests or checks; test single files, not the whole suite: your commit runs the build and says the result; "
            + "never merge, tag or push to protected branches. This project works without the kit's workflow: no test design, no LLD, no story and no `task start`.";
    private static final String FULL_TEXT = " Of AGENTS.md only what the team has learned and the hard rules on checks, secrets, guardrail files, verify and honest reports hold.";

    private static String workflowRules() {
        return "\nRules: read docs/agent/project-profile.md and docs/agent/lessons.md before coding; work only on " + branches() + "; edit code only inside "
                + "the task scope; never skip tests or checks; run `java .agent/Sdlc.java verify` before you finish; never merge, tag or push to protected "
                + "branches. Humans approve the test design and the LLD and merge pull requests.";
    }

    // The names git.branchPattern takes, so that a bug's bugfix/ branch reads as allowed as a story's feature/ one.
    private static String branches() {
        if (!BranchRule.compiles()) return "a branch that git.branchPattern takes, once a person fixes it";
        String story = Work.currentStory();
        String forms = BranchRule.formsFor(story);
        return forms.isEmpty() ? "a branch that matches git.branchPattern " + BranchRule.pattern() : "a branch named like " + forms;
    }
}
