package sdlc.workflow;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Work;
import sdlc.guard.Decision;
import sdlc.guard.Gate;
import sdlc.guard.GitCli;
import sdlc.guard.Guard;
import sdlc.util.Json;

public final class Gates {
    private Gates() {}

    static final Gate FOR_GUARD = new Gate() {
        @Override
        public Decision push() {
            return Gates.push();
        }

        @Override
        public Decision openPullRequest() {
            return prCreate();
        }

        @Override
        public Decision anotherFixRound() {
            return moreFixRounds();
        }

        @Override
        public Decision recordReview() {
            return reviewRecordAllowed();
        }
    };

    public static Guard guard(java.nio.file.Path shellFolder) {
        return new Guard(Ctx.root, Ctx.cfg, shellFolder, new GitCli(Ctx.root), Work::currentTask, FOR_GUARD);
    }

    static Decision prCreate() {
        String story = Work.currentStory();
        if (story.isEmpty()) return Decision.deny("no story in progress. Pull requests are opened by /feature after the task loops: java .agent/Sdlc.java status");
        List<String> missing = prProblems(story, null);
        return missing.isEmpty() ? Decision.allow() : Decision.deny("the pull request gate is not met yet:\n- " + String.join("\n- ", missing));
    }

    public static List<String> prProblems(String story, String title) {
        List<String> out = new ArrayList<>();
        Map<String, Object> state = Work.state(story);
        Map<String, Object> tasks = Work.tasks(state);
        int min = Ctx.cfg.num("loops.review.min", 1);
        if (tasks.isEmpty()) out.add("the story has no tasks (java .agent/Sdlc.java tasks create " + story + ")");
        String head = Git.head();
        for (Map.Entry<String, Object> e : tasks.entrySet()) {
            Map<String, Object> t = Json.obj(e.getValue());
            List<Object> reviews = Work.list(t, "reviews");
            if (reviews.size() < min) out.add(e.getKey() + ": " + reviews.size() + " review round(s), at least " + min + " needed");
            if (reviews.isEmpty() || !"APPROVE".equals(Json.obj(reviews.get(reviews.size() - 1)).get("verdict"))) out.add(e.getKey() + ": the last review did not approve");
        }
        Map<String, Object> lastReview = lastReview(state);
        if (lastReview != null && !head.startsWith(String.valueOf(lastReview.get("commit")))) {
            out.add("commits were added after the last review (" + lastReview.get("commit") + "); review the current HEAD");
        }
        if (qaRequired(state)) {
            List<Object> qa = Work.list(state, "qa");
            Map<String, Object> last = qa.isEmpty() ? null : Json.obj(qa.get(qa.size() - 1));
            if (last == null || !"PASS".equals(last.get("verdict")) || !head.startsWith(String.valueOf(last.get("commit")))) {
                out.add("QA has not passed at the current HEAD (qa-verifier, then java .agent/Sdlc.java qa record " + story + " --file ...)");
            }
        }
        if (!Git.dirtyFiles().isEmpty()) out.add("uncommitted changes: commit or discard them");
        if (!Verify.current()) out.add("the build was not verified for the current files (java .agent/Sdlc.java verify)");
        String unproved = Verify.proof(story).refusal();
        if (unproved != null) out.add(unproved);
        Checks.Result policy = Checks.prPolicy(title, true);
        out.addAll(policy.fails());
        return out;
    }

    static Map<String, Object> lastReview(Map<String, Object> state) {
        Map<String, Object> last = null;
        String lastTs = "";
        for (Object t : Work.tasks(state).values()) {
            for (Object r : Work.list(Json.obj(t), "reviews")) {
                Map<String, Object> m = Json.obj(r);
                String ts = String.valueOf(m.get("at"));
                if (ts.compareTo(lastTs) > 0) {
                    lastTs = ts;
                    last = m;
                }
            }
        }
        return last;
    }

    static boolean qaRequired(Map<String, Object> state) {
        String mode = Ctx.cfg.str("delivery.qa", "auto");
        if (mode.equals("always")) return true;
        if (mode.equals("never")) return false;
        return !Work.strings(state.get("qaScenarios")).isEmpty();
    }

    static Decision push() {
        String story = Work.currentStory();
        if (story.isEmpty()) return Decision.allow();
        Map<String, Object> state = Work.state(story);
        List<Object> ci = Work.list(state, "ci");
        int max = Ctx.cfg.num("loops.ci.max", 3);
        long failed = ci.stream().filter(r -> "failed".equals(Json.obj(r).get("result"))).count();
        if (failed >= max) return Decision.deny("the CI fix loop reached its limit (" + max + " failed rounds). Stop and hand over to the human with: java .agent/Sdlc.java retro " + story);
        if (state.get("pr") instanceof Map<?, ?>) {
            Map<String, Object> last = lastReview(state);
            if (last == null || !"APPROVE".equals(last.get("verdict")) || !Git.head().startsWith(String.valueOf(last.get("commit")))) {
                return Decision.deny("this branch has an open pull request: every fix is reviewed before it is pushed. Run the reviewer on the current HEAD first.");
            }
            if (!Verify.current()) return Decision.deny("run java .agent/Sdlc.java verify before pushing a fix.");
        }
        return Decision.allow();
    }

    static Decision moreFixRounds() {
        String story = Work.currentStory();
        if (story.isEmpty()) return Decision.allow();
        Map<String, Object> state = Work.state(story);
        String task = String.valueOf(Work.current().getOrDefault("task", ""));
        int max = Ctx.cfg.num("loops.review.max", 5);
        if (!task.isEmpty()) {
            List<Object> reviews = Work.list(Work.taskState(state, task), "reviews");
            boolean approved = !reviews.isEmpty() && "APPROVE".equals(Json.obj(reviews.get(reviews.size() - 1)).get("verdict"));
            if (reviews.size() >= max && !approved) return Decision.deny("task " + task + " used all " + max + " review rounds. Stop and hand over to the human.");
        }
        long failed = Work.list(state, "ci").stream().filter(r -> "failed".equals(Json.obj(r).get("result"))).count();
        if (failed >= Ctx.cfg.num("loops.ci.max", 3) && state.get("pr") instanceof Map<?, ?>) return Decision.deny("the CI fix loop reached its limit. Stop and hand over to the human.");
        return Decision.allow();
    }

    static Decision reviewRecordAllowed() {
        return Decision.allow();
    }

    /**
     * What a reviewer of new commits needs: the commit the last review saw. Empty when there is no such review, or no commit since it.
     * With a review per task that is the active task's own last review. With a review per story it is the oldest of the tasks' last
     * reviews, so that no commit a task's review has not seen is left out.
     */
    static String laterRound(Map<String, Object> state) {
        Map<String, Object> seenBy = null;
        List<String> fresh = new ArrayList<>();
        boolean perTask = Ctx.cfg.str("loops.review.each", "story").equals("task");
        Work.Task active = perTask ? Work.currentTask() : null;
        if (perTask && active == null) return "";
        for (Map.Entry<String, Object> e : Work.tasks(state).entrySet()) {
            if (active != null && !active.key().equals(e.getKey())) continue;
            Map<String, Object> t = Json.obj(e.getValue());
            List<Object> reviews = Work.list(t, "reviews");
            if (reviews.isEmpty()) {
                if (List.of("started", "approved").contains(Work.str(t.get("status")))) fresh.add(e.getKey());
                continue;
            }
            Map<String, Object> last = Json.obj(reviews.get(reviews.size() - 1));
            if (seenBy == null || String.valueOf(last.get("at")).compareTo(String.valueOf(seenBy.get("at"))) < 0) seenBy = last;
        }
        if (seenBy == null || Loops.sameCommit(seenBy, Git.head())) return "";
        String seen = String.valueOf(seenBy.get("commit")), was = "the last one (" + seenBy.get("verdict") + ", " + seenBy.get("file") + ") saw " + seen;
        if (!sdlc.util.Proc.run(Ctx.root, "git", "merge-base", "--is-ancestor", seen, "HEAD").ok())
            return "Next review: " + was + ", which is not in this branch's history any more. Review the whole change.";
        return "Next review is a later round: " + was + ". Review `git diff " + seen + "..HEAD` and its BLOCKING findings, not the whole change again."
                + (fresh.isEmpty() ? "" : " No review yet of " + String.join(", ", fresh) + ": review " + (fresh.size() == 1 ? "that task" : "those tasks") + " whole.");
    }

    public static List<String> summary(String story) {
        List<String> out = new ArrayList<>();
        Map<String, Object> state = Work.state(story);
        int min = Ctx.cfg.num("loops.review.min", 1), max = Ctx.cfg.num("loops.review.max", 5);
        for (Map.Entry<String, Object> e : Work.tasks(state).entrySet()) {
            Map<String, Object> t = Json.obj(e.getValue());
            List<Object> reviews = Work.list(t, "reviews");
            String last = reviews.isEmpty() ? "-" : String.valueOf(Json.obj(reviews.get(reviews.size() - 1)).get("verdict"));
            out.add(String.format("%-10s %-9s reviews %d (min %d, max %d), last: %s  %s", e.getKey(), t.getOrDefault("status", "new"), reviews.size(), min, max, last, t.getOrDefault("title", "")));
        }
        String later = laterRound(state);
        if (!later.isEmpty()) out.add(later);
        List<Object> qa = Work.list(state, "qa");
        out.add("QA: " + (qaRequired(state) ? "required" : "not required") + ", rounds " + qa.size() + (qa.isEmpty() ? "" : ", last " + Json.obj(qa.get(qa.size() - 1)).get("verdict")));
        List<Object> ci = Work.list(state, "ci");
        out.add("CI: rounds " + ci.size() + " (max failed " + Ctx.cfg.num("loops.ci.max", 3) + ")" + (ci.isEmpty() ? "" : ", last " + Json.obj(ci.get(ci.size() - 1)).get("result")));
        if (state.get("pr") instanceof Map<?, ?> pr) out.add("PR: " + pr.get("url"));
        return out;
    }
}
