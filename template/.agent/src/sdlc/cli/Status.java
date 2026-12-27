package sdlc.cli;

import java.util.Map;

import sdlc.core.BranchRule;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Work;
import sdlc.util.Json;
import sdlc.workflow.Gates;
import sdlc.workflow.Verify;

public final class Status {
    private Status() {}

    static String text() {
        StringBuilder sb = new StringBuilder();
        String branch = Git.branch(), story = Work.currentStory();
        sb.append("Branch: ").append(branch.isEmpty() ? "(detached)" : branch);
        if (Ctx.cfg.isProtectedBranch(branch) && !BranchRule.compiles()) sb.append(" (PROTECTED - no branch is allowed until a person fixes git.branchPattern)");
        else if (Ctx.cfg.isProtectedBranch(branch)) {
            String forms = BranchRule.formsFor(story);
            sb.append(" (PROTECTED - before editing, create a branch ").append(forms.isEmpty() ? "that matches git.branchPattern " + BranchRule.pattern() : "named like " + forms).append(')');
        }
        if (!BranchRule.compiles()) sb.append('\n').append(BranchRule.broken());
        sb.append("\nStack: ").append(Ctx.cfg.stack());
        if (!Ctx.cfg.workflow()) return sb.toString();
        if (story.isEmpty()) {
            sb.append("\nStory: none. Code edits are blocked until a task is started (java .agent/Sdlc.java task start <TASK>).");
            return sb.toString();
        }
        sb.append("\nStory: ").append(story);
        Map<String, Object> state = Work.state(story);
        String time = sdlc.workflow.TimeBudget.of(Ctx.cfg, story, state, java.time.Instant.now()).line();
        if (!time.isEmpty()) sb.append('\n').append(time);
        Work.Task t = Work.currentTask();
        String elsewhere = t == null ? Work.savedOnOtherBranch() : "";
        String task = elsewhere.isEmpty() ? "" : Work.str(Work.current().get("task"));
        // git switch takes a local branch, or one of origin's, which it then makes local; a branch deleted after its merge is neither.
        boolean there = !elsewhere.isEmpty() && (Git.refExists("refs/heads/" + elsewhere) || Git.refExists("refs/remotes/origin/" + elsewhere));
        if (!elsewhere.isEmpty()) sb.append("\nStory ").append(story).append(task.isEmpty() ? "" : ": its task " + task).append(" belongs to branch ")
                .append(elsewhere).append(there ? "" : ", which is gone (neither here nor on origin)").append("; this branch has no active task (code edits blocked). ")
                .append(there ? "To go on with it: git switch " + elsewhere + "." : "To see what is left of the story: java .agent/Sdlc.java tasks list " + story + ".");
        else if (t == null) sb.append("\nActive task: none (code edits blocked)");
        else sb.append("\nActive task: ").append(t.key()).append(" [").append(t.id()).append("] ").append(t.title()).append("\nScope: ").append(String.join(", ", t.scope()));
        if (state.get("lld") instanceof Map<?, ?> lld) sb.append("\nLLD: v").append(Json.str(lld, "version")).append(" ").append(lld.get("url"));
        for (String line : Gates.summaryOf(state, t)) sb.append("\n  ").append(line);
        String ready = sdlc.workflow.Stops.readyLine(story, state);
        if (!ready.isEmpty()) sb.append("\nJira: ").append(ready);
        return sb.toString();
    }

    public static int run() {
        System.out.println(text());
        String story = Work.currentStory();
        var gate = story.isEmpty() ? null : Gates.readiness(story, null);
        boolean verified = gate == null ? Verify.current() : gate.build().current();
        System.out.println("Build verified for the current files: " + (verified ? "yes" : "no (java .agent/Sdlc.java verify)"));
        if (!Ctx.cfg.workflow()) {
            var open = Gates.changeProblems();
            System.out.println(open.isEmpty() ? "Pull request: READY" : "Pull request: not ready\n  - " + String.join("\n  - ", open));
        }
        if (gate != null) {
            var problems = gate.problems();
            System.out.println(problems.isEmpty() ? "PR gate: READY" : "PR gate: not ready\n  - " + String.join("\n  - ", problems));
            String warning = gate.build().warning();
            if (warning != null) System.out.println("WARN  " + warning);
        }
        return 0;
    }
}
