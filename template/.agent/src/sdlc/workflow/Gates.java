package sdlc.workflow;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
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

public final class Gates implements Gate {
    private static final Gate FOR_GUARD = new Gates();

    private Gates() {}

    public static Guard guard(java.nio.file.Path shellFolder) {
        return new Guard(Ctx.root, Ctx.cfg, shellFolder, new GitCli(Ctx.root), Work::currentTask, FOR_GUARD);
    }

    @Override
    public Decision openPullRequest() {
        String story = Work.currentStory();
        if (!Ctx.cfg.workflow()) {
            List<String> open = changeProblems();
            return open.isEmpty() ? Decision.allow() : Decision.deny("the change is not ready for a pull request:\n- " + String.join("\n- ", open));
        }
        if (story.isEmpty()) return Decision.deny("no story in progress. Pull requests are opened by /feature after the task loops: java .agent/Sdlc.java status");
        List<String> missing = prProblems(story, null);
        return missing.isEmpty() ? Decision.allow() : Decision.deny("the pull request gate is not met yet:\n- " + String.join("\n- ", missing));
    }

    /** What every pull request needs, with or without the workflow: committed, the build passes, and the rules of check-pr. */
    public static List<String> changeProblems() {
        List<String> out = new ArrayList<>();
        if (!Git.dirtyFiles().isEmpty()) out.add("uncommitted changes: commit or discard them");
        if (!Verify.current()) out.add("the build was not verified for the current files (java .agent/Sdlc.java verify)");
        out.addAll(Checks.prFailures(null, true));
        return out;
    }

    public static List<String> prProblems(String story, String title) {
        return readiness(story, title).problems();
    }

    public record Readiness(Verify.Proof build, List<String> problems) {}

    public static Readiness readiness(String story, String title) {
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
            String report = Json.str(last(reviews), "file");
            if (!lastApproved(reviews)) out.add(e.getKey() + ": the last review did not approve" + (report.isEmpty() ? "" : ": its findings are in " + report));
        }
        Map<String, Object> lastReview = lastReview(state);
        if (lastReview != null && !Loops.sameCommit(lastReview, head)) {
            out.add("commits were added after the last review (" + lastReview.get("commit") + "); review the current HEAD");
        }
        String unread = DesignPage.unread(state);
        if (unread != null) out.add(unread);
        if (qaRequired(state)) {
            Map<String, Object> last = last(Work.list(state, "qa"));
            if (!"PASS".equals(last.get("verdict")) || !Loops.sameCommit(last, head)) {
                out.add("QA has not passed at the current HEAD (qa-verifier, then java .agent/Sdlc.java qa record " + story + " --file ...)");
            }
        }
        if (!Git.dirtyFiles().isEmpty()) out.add("uncommitted changes: commit or discard them");
        Verify.Proof build = Verify.proof(story);
        if (!build.current()) out.add("the build was not verified for the current files (java .agent/Sdlc.java verify)");
        if (build.refusal() != null) out.add(build.refusal());
        String outgrown = SmallStory.refusal(story);
        if (outgrown != null) out.add(outgrown);
        String newer = DesignPage.newer(story, state);
        if (newer != null) out.add(newer);
        out.addAll(Checks.prFailures(title, true));
        return new Readiness(build, out);
    }

    static Map<String, Object> last(List<Object> rounds) {
        return rounds.isEmpty() ? Map.of() : Json.obj(rounds.get(rounds.size() - 1));
    }

    static boolean lastApproved(List<Object> reviews) {
        return "APPROVE".equals(last(reviews).get("verdict"));
    }

    static long failedCi(List<Object> rounds) {
        return rounds.stream().filter(r -> "failed".equals(Json.obj(r).get("result"))).count();
    }

    static Map<String, Object> lastReview(Map<String, Object> state) {
        Map<String, Object> last = null;
        String latest = "";
        for (Object task : Work.tasks(state).values()) {
            for (Object r : Work.list(Json.obj(task), "reviews")) {
                var review = Json.obj(r);
                String at = String.valueOf(review.get("at"));
                if (at.compareTo(latest) <= 0) continue;
                latest = at;
                last = review;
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

    static String qaWarning(Map<String, Object> state, Map<String, Object> round) {
        if (!"PASS".equals(round.get("verdict")) || !qaRequired(state)) return "";
        List<String> missing = Work.strings(state.get("qaScenarios"));
        missing.removeAll(new HashSet<>(Work.strings(round.get("confirmed"))));
        return missing.isEmpty() ? "" : "WARNING: QA evidence incomplete for " + missing
                + ". Record one verdict and one result per required id, e.g. - TS-05 PASS - <command> - <key output>.";
    }

    @Override
    public Decision push() {
        String story = Work.currentStory();
        if (story.isEmpty()) return Decision.allow();
        Map<String, Object> state = Work.state(story);
        int max = Ctx.cfg.num("loops.ci.max", 3);
        if (failedCi(Work.list(state, "ci")) >= max) return Decision.deny("the CI fix loop reached its limit (" + max + " failed rounds). Stop and hand over to the human with: java .agent/Sdlc.java retro " + story);
        if (state.get("pr") instanceof Map<?, ?>) {
            String outgrown = SmallStory.refusal(story);
            if (outgrown != null) return Decision.deny(outgrown);
            String newer = DesignPage.newer(story, state);
            if (newer != null) return Decision.deny(newer);
            String unread = DesignPage.unread(state);
            if (unread != null) return Decision.deny(unread + ".");
            Map<String, Object> last = lastReview(state);
            if (last == null || !"APPROVE".equals(last.get("verdict")) || !Loops.sameCommit(last, Git.head())) {
                return Decision.deny("this branch has an open pull request: every fix is reviewed before it is pushed. Run the reviewer on the current HEAD first.");
            }
            if (!Verify.current()) return Decision.deny("run java .agent/Sdlc.java verify before pushing a fix.");
        }
        return Decision.allow();
    }

    @Override
    public Decision anotherFixRound() {
        String story = Work.currentStory();
        if (story.isEmpty()) return Decision.allow();
        Map<String, Object> state = Work.state(story);
        String task = String.valueOf(Work.current().getOrDefault("task", ""));
        String stop = task.isEmpty() ? "" : Loops.stopRefusal(story, task, Work.list(Work.taskState(state, task), "reviews"));
        if (!stop.isEmpty()) return Decision.deny(stop);
        if (failedCi(Work.list(state, "ci")) >= Ctx.cfg.num("loops.ci.max", 3) && state.get("pr") instanceof Map<?, ?>) return Decision.deny("the CI fix loop reached its limit. Stop and hand over to the human.");
        return Decision.allow();
    }

    @Override
    public Decision recordReview() {
        return Decision.allow();
    }

    /**
     * What a reviewer of new commits needs: the commit the last review saw. Empty when there is no such review, or no commit since it.
     * With a review per task that is the active task's own last review. With a review per story it is the oldest of the tasks' last
     * reviews, so that no commit a task's review has not seen is left out.
     */
    private static String laterRound(Map<String, Object> state, Map<String, Object> seenBy, List<String> fresh) {
        String changed = seenBy == null ? null : DesignPage.changedAfter(state, seenBy);
        if (changed != null) return "Next review: " + changed + ". Review the whole change against it, not only later commits.";
        if (seenBy == null || Loops.sameCommit(seenBy, Git.head())) return "";
        String seen = String.valueOf(seenBy.get("commit")), was = "the last one (" + seenBy.get("verdict") + ", " + seenBy.get("file") + ") saw " + seen;
        if (!sdlc.util.Proc.run(Ctx.root, "git", "merge-base", "--is-ancestor", seen, "HEAD").ok())
            return "Next review: " + was + ", which is not in this branch's history any more. Review the whole change.";
        return "Next review is a later round: " + was + ". Review `git diff " + seen + "..HEAD` and its BLOCKING findings, not the whole change again."
                + (fresh.isEmpty() ? "" : " No review yet of " + String.join(", ", fresh) + ": review " + (fresh.size() == 1 ? "that task" : "those tasks") + " whole.");
    }

    public static List<String> summary(String story) {
        return summaryOf(Work.state(story));
    }

    /** Use one story snapshot for the task list and its review, QA and CI summary. */
    static List<String> summaryOf(Map<String, Object> state) {
        return summaryOf(state, Ctx.cfg.reviewEachTask() ? Work.currentTask() : null);
    }

    public static List<String> summaryOf(Map<String, Object> state, Work.Task active) {
        List<String> out = new ArrayList<>(), fresh = new ArrayList<>();
        int min = Ctx.cfg.num("loops.review.min", 1), max = Ctx.cfg.num("loops.review.max", 3);
        boolean perTask = Ctx.cfg.reviewEachTask();
        Map<String, Object> seenBy = null;
        Map<String, List<String>> stopped = new LinkedHashMap<>(); // one review of the story stops several tasks for the same reason
        for (Map.Entry<String, Object> e : Work.tasks(state).entrySet()) {
            Map<String, Object> t = Json.obj(e.getValue());
            List<Object> reviews = Json.list(t.get("reviews"));
            Map<String, Object> last = last(reviews);
            out.add(String.format("%-10s %-9s reviews %d (min %d, max %d), last: %s  %s", e.getKey(), t.getOrDefault("status", "new"), reviews.size(), min, max,
                    reviews.isEmpty() ? "-" : String.valueOf(last.get("verdict")), t.getOrDefault("title", "")));
            String stop = Loops.stop(Work.str(state.get("story")), reviews);
            if (!stop.isEmpty()) stopped.computeIfAbsent(stop, k -> new ArrayList<>()).add(e.getKey());
            if (perTask && (active == null || !active.key().equals(e.getKey()))) continue;
            if (reviews.isEmpty()) {
                if (List.of("started", "approved").contains(Work.str(t.get("status")))) fresh.add(e.getKey());
            } else if (seenBy == null || String.valueOf(last.get("at")).compareTo(String.valueOf(seenBy.get("at"))) < 0) seenBy = last;
        }
        String later = laterRound(state, seenBy, fresh);
        if (!later.isEmpty() && stopped.isEmpty()) out.add(later);
        stopped.forEach((why, keys) -> out.add("STOP: " + String.join(", ", keys) + " " + why));
        List<Object> qa = Json.list(state.get("qa"));
        out.add("QA: " + (qaRequired(state) ? "required" : "not required") + ", rounds " + qa.size() + (qa.isEmpty() ? "" : ", last " + last(qa).get("verdict")));
        String warning = qaWarning(state, last(qa));
        if (!warning.isEmpty()) out.add(warning);
        List<Object> ci = Json.list(state.get("ci"));
        out.add("CI: rounds " + ci.size() + " (max failed " + Ctx.cfg.num("loops.ci.max", 3) + ")" + (ci.isEmpty() ? "" : ", last " + last(ci).get("result")));
        if (state.get("pr") instanceof Map<?, ?> pr) out.add("PR: " + pr.get("url"));
        return out;
    }
}
