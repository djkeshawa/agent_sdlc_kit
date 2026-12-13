package sdlc.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import sdlc.core.BranchRule;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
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
            case "session-start" -> sessionStart(format);
            default -> 0;
        };
    }

    private static Path shellFolder(Map<String, Object> input) {
        return Guard.folder(Ctx.root, Ctx.root, input.get("cwd"));
    }

    public static String toolName(Map<String, Object> input) {
        Object n = input.containsKey("tool_name") ? input.get("tool_name") : input.get("toolName");
        return n == null ? "" : n.toString();
    }

    public static Map<String, Object> toolArgs(Map<String, Object> input) {
        Object a = input.containsKey("tool_input") ? input.get("tool_input") : input.get("toolArgs");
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
        Guard guard = guard(args, shellFolder(input));
        Decision d = decide(guard, tool, args);
        // a script of the agent's scratch folder that may run (or that a person may approve): its text is kept, so what ran can be
        // read. A script whose copy cannot be kept does not run unasked.
        List<Map<String, String>> kept = d.denied() ? List.of() : guard.keepScratchRuns(Ctx.work("logs", "scratch"));
        for (Map<String, String> k : kept) {
            if (k.containsKey("problem")) {
                d = d.strictest(new Decision(Decision.Kind.ASK, "the guard could not keep a copy of `" + sdlc.util.SafeOut.oneLine(k.get("file")) + "` in .sdlc/logs/scratch ("
                        + sdlc.util.SafeOut.oneLine(k.get("problem")) + "), and a script from the scratch folder runs only with a copy kept. Approve only if you read the script."));
            }
        }
        if (d.kind() != Decision.Kind.ALLOW) {
            Store.log("guard-decisions", Store.map("tool", tool, "decision", d.kind().name(), "reason", d.reason(), "story", Work.currentStory(), "branch", Git.branch()));
        }
        for (Map<String, String> k : kept) {
            Store.log("scratch-runs", Store.map("file", k.get("file"), "sha256", k.get("sha256"), "copy", k.containsKey("problem") ? "not kept: " + k.get("problem") : k.get("copy"),
                    "decision", d.kind().name(), "story", Work.currentStory(), "branch", Git.branch()));
        }
        return emit(d, format);
    }

    public static Decision decide(String tool, Map<String, Object> args) {
        return decide(tool, args, null);
    }

    public static Decision decide(String tool, Map<String, Object> args, Path shellFolder) {
        return decide(guard(args, shellFolder), tool, args);
    }

    private static Guard guard(Map<String, Object> args, Path shellFolder) {
        Path base = shellFolder == null ? Ctx.root : shellFolder;
        Path workdir = Guard.folder(Ctx.root, base, args.containsKey("workdir") ? args.get("workdir") : args.get("cwd"));
        return Gates.guard(workdir != null ? workdir : shellFolder);
    }

    private static Decision decide(Guard guard, String tool, Map<String, Object> args) {
        Decision sub = guard.mcp.subagent(tool, args);
        if (sub != null) return sub;
        if (guard.mcp.isExternal(tool)) return guard.mcp.check(tool);
        Object command = args.get("command");
        if (command instanceof List<?> argv) command = ShellWords.join(argv.stream().map(String::valueOf).toList());
        if (command instanceof String cmd) {
            Decision d = guard.shell.check(cmd, tool.equals("Bash"));
            if (d.denied() || !cmd.contains("*** ")) return d;
            List<String> patched = FileRules.paths(Map.of("input", cmd));
            return patched.isEmpty() ? d : d.strictest(guard.files.checkEdit(patched));
        }
        List<String> paths = FileRules.paths(args);
        if (!paths.isEmpty()) return isReadTool(tool) ? guard.files.checkRead(paths) : guard.files.checkEdit(paths);
        return Decision.allow();
    }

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
        Store.log("tool-use", Store.map("tool", tool, "paths", String.join(",", paths), "story", Work.currentStory()));
        List<String> notes = new ArrayList<>();
        if (args.get("command") instanceof String cmd && (cmd.contains("gh pr create") || cmd.contains("gh pr new"))) notes.add(prNote(sync));
        FileRules files = Gates.guard(shellFolder(input)).files;
        for (String path : isReadTool(tool) ? List.<String>of() : paths) {
            String rel = files.relative(path);
            if (Checks.isMainCode(rel)) notes.add("You changed main code (" + rel + "). Add or update the test that proves it, then run: java .agent/Sdlc.java verify");
            try {
                if (Glob.any(Ctx.cfg.list("paths.test"), rel) && Files.isRegularFile(Ctx.root.resolve(rel)) && Checks.containsDisabled(Files.readString(Ctx.root.resolve(rel)))) {
                    notes.add("Test file " + rel + " contains a disabled or focused test. The git hook refuses it. Fix the test instead.");
                }
            } catch (java.io.IOException ignored) {
            }
        }
        String time = sdlc.workflow.TimeBudget.hookNote(Instant.now());
        if (!time.isEmpty()) notes.add(time);
        if (notes.isEmpty()) return 0;
        String text = String.join("\n", notes);
        System.out.println(Json.write(format.context("PostToolUse", text)));
        return 0;
    }

    // What the sync after `gh pr create` found and moved, as its own log line says: the command may have made no pull request.
    private static String prNote(Sync sync) {
        String story = Work.currentStory();
        if (story.isEmpty()) return "No story is in progress, so nothing moved in Jira. Run: java .agent/Sdlc.java sync <STORY>";
        Instant start = Instant.now();
        try {
            sync.prOpened();
        } catch (RuntimeException e) {
            return "Could not update Jira (" + e.getMessage() + "). Whether gh pr create made a pull request is not known: check with gh pr view. Then run: java .agent/Sdlc.java sync";
        }
        List<String> moved = List.of();
        for (Map<String, Object> line : Store.readLog("sync")) {
            try {
                if (story.equals(line.get("story")) && !Instant.parse(String.valueOf(line.get("ts"))).isBefore(start)) moved = Work.strings(line.get("moved"));
            } catch (java.time.format.DateTimeParseException ignored) {
            }
        }
        Map<String, Object> pr = prNow();
        String jira = "Jira: " + String.join(", ", moved) + ".";
        if ("OPEN".equals(pr.get("state"))) {
            return "Pull request #" + Json.str(pr, "number") + " is open. " + (moved.isEmpty() ? "Jira was already up to date." : jira) + " Now wait for CI: java .agent/Sdlc.java ci wait";
        }
        return "No open pull request was found for this branch" + (moved.isEmpty() ? ", so nothing moved in Jira." : ". " + jira)
                + " Read the output of gh pr create, fix the cause, then run it again.";
    }

    // What gh sees now, not the pull request an earlier sync saved: gh may fail now (logged out, no network).
    private static Map<String, Object> prNow() {
        sdlc.util.Proc p = sdlc.util.Proc.run(Ctx.root, "gh", "pr", "view", "--json", "number,state");
        try {
            return p.ok() ? Json.obj(Json.parse(p.out())) : Map.of();
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    static int stop(HookFormat format, Sync sync) {
        syncQuietly(sync);
        if (!hasCodeChanges()) return 0;
        String fp = Verify.fingerprint();
        if (fp.equals(String.valueOf(Verify.last().get("fingerprint")))) return 0;
        Map<String, Object> blocks = Store.read(Ctx.work("stop-blocks.json"));
        int count = blocks.get(fp) instanceof Double d ? d.intValue() : 0;
        if (count >= Ctx.cfg.num("guard.maxStopBlocks", 3)) return 0;
        blocks.clear();
        blocks.put(fp, count + 1);
        Store.write(Ctx.work("stop-blocks.json"), blocks);
        String reason = "The code changed since the last passing build. Run `java .agent/Sdlc.java verify` now, fix every failure, "
                + "and only then finish. Report the result with the command output.";
        System.out.println(Json.write(format.block(reason)));
        return 0;
    }

    private static boolean hasCodeChanges() {
        List<String> code = Ctx.cfg.list("paths.code");
        return Git.branchFiles().stream().anyMatch(f -> Glob.any(code, f));
    }

    private static void syncQuietly(Sync sync) {
        String story = Work.currentStory();
        if (story.isEmpty()) return;
        Map<String, Object> stamp = Store.read(Ctx.work("sync-stamp.json"));
        Object last = stamp.get("at");
        if (last != null && Duration.between(Instant.parse(last.toString()), Instant.now()).toSeconds() < 60) return;
        Store.write(Ctx.work("sync-stamp.json"), Store.map("at", Instant.now().toString()));
        try {
            sync.run(story, true);
        } catch (RuntimeException e) {
            Store.log("sync", Store.map("story", story, "error", e.getMessage()));
        }
    }

    // core.hooksPath is local to a clone: a fresh clone has no git hooks until a person runs setup. A warning, no refusal.
    static int sessionStart(HookFormat format) {
        boolean gitHooks = ".githooks".equals(sdlc.util.Proc.run(Ctx.root, "git", "config", "core.hooksPath").out().trim());
        String text = (gitHooks ? "" : "Warning: git hooks are not active in this clone, so commits and pushes are not checked. Ask a person to run: java .agent/Sdlc.java setup\n")
                + Status.text() + "\nRules: read docs/agent/project-profile.md and docs/agent/lessons.md before coding; work only on " + branches() + "; edit code only inside "
                + "the task scope; never skip tests or checks; run `java .agent/Sdlc.java verify` before you finish; never merge, tag or push to protected "
                + "branches. Humans approve the test design and the LLD and merge pull requests.";
        System.out.println(Json.write(format.context("SessionStart", text)));
        return 0;
    }

    // The names git.branchPattern takes, so that a bug's bugfix/ branch reads as allowed as a story's feature/ one.
    private static String branches() {
        String story = Work.currentStory();
        String forms = BranchRule.forms(story.isEmpty() ? BranchRule.sampleKey() : story);
        return forms.isEmpty() ? "a branch that matches git.branchPattern " + BranchRule.pattern() : "a branch named like " + forms;
    }
}
