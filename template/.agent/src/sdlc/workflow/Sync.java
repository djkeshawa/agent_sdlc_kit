package sdlc.workflow;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sdlc.core.Console;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.util.Json;
import sdlc.util.Proc;

public final class Sync {
    private final IssueTracker issues;
    private final Console console;

    Sync(IssueTracker issues, Console console) {
        this.console = console;
        this.issues = issues;
    }

    static Map<String, Object> pr() {
        return currentPr("number,url,state,headRefOid,title,isDraft");
    }

    /** What gh sees now, or null if no pull request could be read. */
    public static Map<String, Object> currentPr(String fields) {
        Proc p = Proc.run(Ctx.root, "gh", "pr", "view", "--json", fields);
        if (!p.ok() || p.out().isBlank()) return null;
        try {
            return Json.obj(Json.parse(p.out()));
        } catch (RuntimeException e) {
            return null;
        }
    }

    public int run(String story, boolean quiet) {
        if (story.isBlank()) story = Work.currentStory();
        List<String> moved = update(story);
        if (!quiet) console.out(moved.isEmpty() ? "Jira is up to date for " + story + "." : "Jira: " + String.join(", ", moved));
        return 0;
    }

    /** Return the changes made by this sync, including when the audit log is unavailable. */
    public List<String> update(String story) {
        if (story.isBlank()) throw new UsageException("usage: sdlc sync <STORY>");
        Map<String, Object> state = Work.state(story);
        String done = Ctx.cfg.str("jira.statuses.done");
        List<String> moved = new ArrayList<>();
        Map<String, Object> pr = pr();
        String prState = pr == null ? "" : String.valueOf(pr.get("state"));
        if (pr != null) state.put("pr", Store.map("number", Json.str(pr, "number"), "url", pr.get("url"), "state", prState, "linked", Json.str(state, "pr.linked").equals("true")));
        List<String> keys = new ArrayList<>();
        var key = Ctx.cfg.keyPattern().matcher("");
        for (Map.Entry<String, Object> e : Work.tasks(state).entrySet()) {
            String status = String.valueOf(Json.obj(e.getValue()).get("status"));
            if (!key.reset(e.getKey()).matches() || status.equals("new") || status.equals("null")) continue;
            keys.add(e.getKey());
        }
        if (key.reset(story).matches() && (!keys.isEmpty() || pr != null)) keys.add(story);
        boolean merged = prState.equals("MERGED"), close = merged && Ctx.cfg.bool("jira.agentMayClose", false);
        String target = close ? done : Ctx.cfg.str(merged || prState.equals("OPEN") ? "jira.statuses.inReview" : "jira.statuses.inProgress");
        for (String k : keys) if (issues.forward(k, target)) moved.add(k + " -> " + target);
        if (pr != null && prState.equals("OPEN") && !Json.str(state, "pr.linked").equals("true")) {
            issues.link(story, String.valueOf(pr.get("url")), "Pull request #" + Json.str(pr, "number"));
            issues.comment(story, Approvals.BOT_MARK + " Pull request opened: " + pr.get("url") + "\nCI results will follow. Human review and merge required.", false);
            Json.obj(state.get("pr")).put("linked", "true");
            moved.add("linked PR #" + Json.str(pr, "number"));
        }
        if (merged && !close && !Json.str(state, "mergedNoted").equals("true")) {
            issues.comment(story, Approvals.BOT_MARK + " Pull request merged: " + pr.get("url") + ". Please move the tickets to " + done + ".", false);
            state.put("mergedNoted", "true");
        }
        Work.save(story, state);
        Store.log("sync", Store.map("story", story, "moved", moved));
        return moved;
    }

    public void prOpened() {
        String story = Work.currentStory();
        if (!story.isEmpty()) run(story, true);
    }
}
