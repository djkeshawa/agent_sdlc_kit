package sdlc.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.core.Console;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.util.Http;
import sdlc.util.Json;
import sdlc.util.Proc;

public final class Sync {
    private final IssueTracker issues;
    private final Console console;
    private final java.time.Clock clock;

    Sync(IssueTracker issues, Console console, java.time.Clock clock) {
        this.clock = clock;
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

    // moved: what this sync changed. notes: what a person is told now, once for each cause. left: every issue that is not where the work is.
    // refused: those of them that Jira answered with an error.
    public record Result(List<String> moved, List<String> notes, List<String> left, List<String> refused) {
        public Result() {
            this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }

        /** One text for a person or an agent; empty when nothing moved and nothing was left. */
        public String text() {
            List<String> out = new ArrayList<>();
            if (!moved.isEmpty()) out.add("Jira: " + String.join(", ", moved) + ".");
            out.addAll(notes);
            if (notes.size() < left.size()) out.add("Still not moved in Jira: " + String.join(", ", left) + ".");
            return String.join("\n", out);
        }
    }

    public int run(String story) {
        if (story.isBlank()) story = Work.currentStory();
        Result r = update(story);
        String text = r.text();
        console.out(text.isEmpty() ? "Jira is up to date for " + story + "." : text);
        return r.refused().isEmpty() ? 0 : 4;
    }

    // Moves one issue on and says what a person must know. state keeps what was said, so that the next command does not say it again.
    void move(Map<String, Object> state, String key, String target, Result r) {
        Map<String, Object> said = new LinkedHashMap<>(Json.map(state.get("left")));
        IssueTracker.Move m;
        try {
            m = issues.forward(key, target);
        } catch (Http.ApiException e) {
            // Jira answered for this issue only (a required field, a permission, an issue that is gone): the others still move.
            if (!List.of(400, 403, 404, 409).contains(e.status)) throw e;
            m = new IssueTracker.Move(false, key + " could not be moved to " + target + " in Jira: " + e.getMessage(), "error " + e.status + ", wanted: " + target);
            r.refused().add(key);
        }
        if (m.moved()) r.moved().add(key + " -> " + target);
        if (m.note().isEmpty()) {
            said.remove(key);
        } else {
            r.left().add(key + " (" + m.where() + ")");
            if (!m.where().equals(said.put(key, m.where()))) r.notes().add(m.note());
        }
        if (said.isEmpty()) state.remove("left");
        else state.put("left", said);
    }

    /** What this sync changed and left, including when the audit log is unavailable. */
    public Result update(String story) {
        if (story.isBlank()) throw new UsageException("usage: sdlc sync <STORY>");
        Map<String, Object> state = Work.state(story);
        String done = Ctx.cfg.str("jira.statuses.done");
        Result r = new Result();
        List<String> moved = r.moved();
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
        for (String k : keys) move(state, k, target, r);
        moved.addAll(Stops.tell(issues, story, state, clock.instant()));
        if (pr != null && prState.equals("OPEN") && !Json.str(state, "pr.linked").equals("true")) {
            issues.link(story, String.valueOf(pr.get("url")), "Pull request #" + Json.str(pr, "number"));
            issues.commentOnce(story, Approvals.BOT_MARK + " Pull request opened: " + pr.get("url") + "\nA person reviews and merges it.");
            Json.obj(state.get("pr")).put("linked", "true");
            moved.add("linked PR #" + Json.str(pr, "number"));
        }
        if (merged && !close && !Json.str(state, "mergedNoted").equals("true")) {
            if (issues.commentOnce(story, Approvals.BOT_MARK + " Pull request merged: " + pr.get("url") + ". Please move the tickets to " + done + ".")) moved.add("commented on " + story + " that PR #" + Json.str(pr, "number") + " is merged");
            state.put("mergedNoted", "true");
        }
        Work.save(story, state);
        Store.log("sync", Store.map("story", story, "moved", moved, "left", r.left()));
        return r;
    }
}
