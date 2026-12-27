package sdlc.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.core.Console;
import sdlc.core.Ctx;
import sdlc.core.Git;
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
    private final Ci.Gh gh;

    Sync(IssueTracker issues, Console console, java.time.Clock clock) {
        this(issues, console, clock, Ci::gh);
    }

    /** gh: the self tests pass their own. */
    public Sync(IssueTracker issues, Console console, java.time.Clock clock, Ci.Gh gh) {
        this.gh = gh;
        this.clock = clock;
        this.console = console;
        this.issues = issues;
    }

    // The story's pull request, from whichever branch: the one of this branch when it is the story's, else by the number that an earlier sync
    // recorded, else by the story's own branch, else that of a branch without any issue key which took the place of the story's own (renamed).
    // Null when gh gives none.
    private Map<String, Object> pr(String story, Map<String, Object> state) {
        String fields = "number,url,state", here = Git.branch(), own = Json.str(state, "branch"), number = Json.str(state, "pr.number");
        Map<String, Object> pr = null;
        if (here.equals(own) || Tasks.names(here, story)) pr = ofHere(state, here, fields);
        if (pr == null && !number.isEmpty()) pr = of(Json.str(state, "pr.branch"), view(gh, number, fields));
        // A pull request that was closed may have a successor from the same branch, and one that was merged may have one from the next branch.
        if ((pr == null || "CLOSED".equals(pr.get("state")) || past(pr, own)) && !own.isEmpty() && !here.equals(own)) {
            Map<String, Object> next = of(own, view(gh, own, fields));
            if (next != null) pr = next;
        }
        boolean renamed = pr == null && !here.isEmpty() && !Ctx.cfg.isProtectedBranch(here) && !Ctx.cfg.keyPattern().matcher(here).find()
                && !Proc.run(Ctx.root, "git", "show-ref", "--verify", "--quiet", "refs/heads/" + own).ok();
        return renamed ? ofHere(state, here, fields) : pr;
    }

    private Map<String, Object> ofHere(Map<String, Object> state, String here, String fields) {
        Map<String, Object> pr = of(here, view(gh, "", fields));
        if (pr != null) state.put("branch", here);
        return pr;
    }

    // A pull request with the local branch it was found for: on the host the branch may have another name.
    private static Map<String, Object> of(String branch, Map<String, Object> pr) {
        if (pr != null) pr.put("branch", branch);
        return pr;
    }

    // Merged from an earlier branch of the story, while its work goes on in another one.
    private static boolean past(Map<String, Object> pr, String own) {
        String branch = Json.str(pr, "branch");
        return "MERGED".equals(pr.get("state")) && !own.isEmpty() && !branch.isEmpty() && !branch.equals(own);
    }

    /** Whether the story's present work is merged. */
    static boolean merged(Map<String, Object> state) {
        return "MERGED".equals(Json.str(state, "pr.state")) && !past(Json.map(state.get("pr")), Json.str(state, "branch"));
    }

    /** What gh sees now for this branch, or null if no pull request could be read. */
    public static Map<String, Object> currentPr(String fields) {
        return view(Ci::gh, "", fields);
    }

    // which: a number, a branch, or empty for the branch checked out here.
    private static Map<String, Object> view(Ci.Gh gh, String which, String fields) {
        Proc p = which.isEmpty() ? gh.run("pr", "view", "--json", fields) : gh.run("pr", "view", which, "--json", fields);
        if (!p.ok() || p.out().isBlank()) return null;
        try {
            return Json.obj(Json.parse(p.out()));
        } catch (RuntimeException e) {
            return null;
        }
    }

    // moved: what this sync changed. notes: what a person is told now, once for each cause. left: every issue that is not where the work is.
    // refused: those of them that Jira answered with an error.
    // ready: said before, that work which a person moved back is ready for another look.
    // pr: what the sync command says of a pull request that is closed or could not be read.
    public record Result(List<String> moved, List<String> notes, List<String> left, List<String> refused, List<String> ready, List<String> pr) {
        public Result() {
            this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }

        /** One text for a person or an agent; empty when nothing moved and nothing was left. */
        public String text() {
            List<String> out = new ArrayList<>();
            if (!moved.isEmpty()) out.add("Jira: " + String.join(", ", moved) + ".");
            out.addAll(notes);
            List<String> still = left.stream().filter(l -> notes.stream().noneMatch(n -> n.startsWith(l.substring(0, l.indexOf(' ') + 1)))).toList();
            if (!still.isEmpty()) out.add("Still not moved in Jira: " + String.join(", ", still) + ".");
            out.addAll(ready);
            return String.join("\n", out);
        }
    }

    public int run(String story) {
        if (story.isBlank()) story = Work.currentStory();
        Result r = update(story);
        r.pr().forEach(console::out);
        String text = r.text();
        if (!text.isEmpty()) console.out(text);
        else if (r.pr().isEmpty()) console.out("Jira is up to date for " + story + ".");
        return r.refused().isEmpty() ? 0 : 4;
    }

    // Asked on the host, as another copy of the repository may have opened it: any open pull request that names the story, or a task of it, in its branch or title.
    public IssueTracker.Pull pull(String story, Map<String, Object> state) {
        Proc p = gh.run("pr", "list", "--state", "open", "--limit", "200", "--json", "title,headRefName");
        List<String> keys = new ArrayList<>(Work.tasks(state).keySet());
        keys.add(story);
        try {
            if (!p.ok()) return IssueTracker.Pull.UNKNOWN;
            return Json.list(Json.parse(p.out())).stream().map(o -> Json.str(o, "headRefName") + " " + Json.str(o, "title")).anyMatch(text -> keys.stream().anyMatch(k -> Tasks.names(text, k)))
                    ? IssueTracker.Pull.OPEN : IssueTracker.Pull.NONE;
        } catch (RuntimeException e) {
            return IssueTracker.Pull.UNKNOWN;
        }
    }

    // Moves one issue on and says what a person must know. state keeps what was said, so that the next command does not say it again.
    // start: at a task start, how to learn of the pull request; else null.
    void move(Map<String, Object> state, String key, String target, java.util.function.Supplier<IssueTracker.Pull> start, Result r) {
        Map<String, Object> said = new LinkedHashMap<>(Json.map(state.get("left")));
        IssueTracker.Move m;
        try {
            m = start == null ? issues.forward(key, target) : issues.start(key, target, start);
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
        if (start == null) Stops.keep(state, key, m.back());
    }

    // The issues whose work has begun: the started tasks, and with them or a pull request the story.
    static List<String> keys(String story, Map<String, Object> state, boolean pr) {
        List<String> keys = new ArrayList<>();
        var key = Ctx.cfg.keyPattern().matcher("");
        for (Map.Entry<String, Object> e : Work.tasks(state).entrySet()) {
            String status = String.valueOf(Json.obj(e.getValue()).get("status"));
            if (!key.reset(e.getKey()).matches() || status.equals("new") || status.equals("null")) continue;
            keys.add(e.getKey());
        }
        if (key.reset(story).matches() && (!keys.isEmpty() || pr)) keys.add(story);
        return keys;
    }

    /** What this sync changed and left, including when the audit log is unavailable. */
    public Result update(String story) {
        if (story.isBlank()) throw new UsageException("usage: sdlc sync <STORY>");
        Map<String, Object> state = Work.state(story);
        String done = Ctx.cfg.str("jira.statuses.done");
        Result r = new Result();
        List<String> moved = r.moved();
        Map<String, Object> pr = pr(story, state);
        String prState = pr == null ? "" : String.valueOf(pr.get("state")), known = Json.str(state, "pr.number");
        if (pr != null) {
            boolean same = known.isEmpty() || known.equals(Json.str(pr, "number"));
            if (!same) state.remove("mergedNoted");
            state.put("pr", Store.map("number", Json.str(pr, "number"), "url", pr.get("url"), "state", prState, "branch", Json.str(pr, "branch"), "linked", same && Json.str(state, "pr.linked").equals("true")));
            if (prState.equals("CLOSED")) r.pr().add("Pull request #" + Json.str(pr, "number") + " was closed without a merge, so nothing moves in Jira for it.");
        } else if (!known.isEmpty()) {
            r.pr().add("Pull request #" + known + " could not be read with gh (is it installed and logged in?), so Jira does not hear whether it is merged.");
        }
        boolean merged = prState.equals("MERGED"), over = merged && merged(state), close = over && Ctx.cfg.bool("jira.agentMayClose", false);
        String target = close ? done : Ctx.cfg.str(over || prState.equals("OPEN") ? "jira.statuses.inReview" : "jira.statuses.inProgress");
        for (String k : keys(story, state, pr != null)) move(state, k, target, null, r);
        String before = Stops.saidReady(state);
        moved.addAll(Stops.tell(issues, story, state, clock.instant()));
        Stops.Ready ready = Stops.ready(story, state);
        // Its line says more than that the issue is left, and also who moved it back.
        if (ready != null) {
            for (String k : ready.keys()) {
                r.left().removeIf(l -> l.startsWith(k + " "));
                r.notes().removeIf(n -> n.startsWith(k + " "));
            }
            (before.equals(Stops.saidReady(state)) ? r.ready() : r.notes()).add(ready.line());
        }
        if (pr != null && prState.equals("OPEN") && !Json.str(state, "pr.linked").equals("true")) {
            issues.link(story, String.valueOf(pr.get("url")), "Pull request #" + Json.str(pr, "number"));
            issues.commentOnce(story, Approvals.BOT_MARK + " Pull request opened: " + pr.get("url") + "\nA person reviews and merges it.");
            Json.obj(state.get("pr")).put("linked", "true");
            moved.add("linked PR #" + Json.str(pr, "number"));
        }
        if (merged && !Json.str(state, "mergedNoted").equals("true")) {
            if (!close && issues.commentOnce(story, Approvals.BOT_MARK + " Pull request merged: " + pr.get("url") + ". Please move the tickets to " + done + ".")) moved.add("commented on " + story + " that PR #" + Json.str(pr, "number") + " is merged");
            state.put("mergedNoted", "true");
        }
        Work.save(story, state);
        Store.log("sync", Store.map("story", story, "moved", moved, "left", r.left()));
        return r;
    }
}
