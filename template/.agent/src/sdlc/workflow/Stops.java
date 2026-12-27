package sdlc.workflow;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.Work;
import sdlc.util.Http;
import sdlc.util.Json;

// Where the work of a story waits for a person, and that Jira says so: one comment for each stop, and a short one when the work goes on.
// The recorded rounds say what is stopped. The story's state keeps what Jira was told, so a second sync does not say it again.
public final class Stops {
    private static final String FIELD = "stops", CI = "ciSaid", BACK = "back", READY = "readySaid", LOOK = "ready for another look";

    // id: the kind and the time, so that a later stop of the same kind is a new one.
    record Stop(String kind, String since, String text) {
        String id() {
            return kind + " " + since;
        }
    }

    private Stops() {}

    // Waits for the merge are no stop: the comment on a green CI says that.
    static List<Stop> open(String story, Map<String, Object> state, Instant now) {
        List<Stop> out = new ArrayList<>();
        if (Sync.merged(state)) return out;
        // One review of the story is a round of each of its tasks: that is one stop.
        Map<String, List<String>> reviews = new LinkedHashMap<>();
        List<String> waiting = new ArrayList<>();
        for (Map.Entry<String, Object> e : Work.tasks(state).entrySet()) {
            Map<String, Object> task = Json.obj(e.getValue());
            List<Object> rounds = Work.list(task, "reviews");
            if (!Loops.stop(story, rounds).isEmpty()) reviews.computeIfAbsent(Json.str(Gates.last(rounds), "at"), k -> new ArrayList<>()).add(e.getKey());
            if ("new".equals(task.get("status"))) waiting.add(e.getKey());
        }
        reviews.forEach((at, tasks) -> out.add(new Stop("review", at, "the review of " + String.join(", ", tasks) + " ended without an approval, and the agent may not try again."
                + "\nNeeded: a developer or the tech lead reads the findings and decides how to go on.")));
        List<Object> qa = Work.list(state, "qa"), ci = Work.list(state, "ci");
        long failedQa = qa.stream().filter(r -> "FAIL".equals(Json.obj(r).get("verdict"))).count(), failedCi = Gates.failedCi(ci);
        if (failedQa >= Ctx.cfg.num("loops.qa.max", 3) && "FAIL".equals(Gates.last(qa).get("verdict"))) {
            out.add(new Stop("QA", Json.str(Gates.last(qa), "at"), "the QA scenarios failed " + failedQa + " time(s), and the agent may not try again."
                    + "\nNeeded: a developer or QE looks at the failed scenarios and decides how to go on."));
        }
        if (failedCi >= Ctx.cfg.num("loops.ci.max", 3) && "failed".equals(Gates.last(ci).get("result"))) {
            out.add(new Stop("CI", Json.str(Gates.last(ci), "at"), "CI failed " + failedCi + " time(s) for pull request #" + Json.str(Gates.last(ci), "pr") + ", and the agent may not try again."
                    + "\nNeeded: a developer looks at the failed checks and decides how to go on."));
        }
        TimeBudget.View time = TimeBudget.of(Ctx.cfg, state, now);
        if (time.spent() && !waiting.isEmpty()) {
            out.add(new Stop("time", time.start().plus(Duration.ofMinutes(time.budget())).toString(), "the work used its time budget of " + time.budget() + " minutes. Not started: " + String.join(", ", waiting) + "."
                    + "\nNeeded: the tech lead gives it more time (" + TimeBudget.KEY + " in .agent/sdlc.yml) or decides what to leave out."));
        }
        return out;
    }

    // What a reader must know of the CI: that it is green, and when that is no longer so. id: the round that turned it.
    // Empty while no round was green: the agent's own tries tell a reader nothing to act on.
    private static Map.Entry<String, String> ci(Map<String, Object> state) {
        Map<String, Object> last = Gates.last(Work.list(state, "ci")), turn = Map.of();
        String pr = Json.str(last, "pr");
        int greens = 0;
        boolean green = false;
        for (Object o : Work.list(state, "ci")) {
            Map<String, Object> round = Json.obj(o);
            boolean now = "green".equals(round.get("result"));
            if (!Json.str(round, "pr").equals(pr) || now == green) continue;
            green = now;
            turn = round;
            if (now) greens++;
        }
        if (turn.isEmpty() || Sync.merged(state)) return Map.entry("", "");
        String of = " for pull request #" + pr, commit = " (commit " + Json.str(turn, "commit") + ", " + time(Json.str(turn, "at")) + ").";
        return Map.entry("#" + pr + " round " + Json.str(turn, "round"), !green ? "CI was green and has failed since" + of + commit + " Please do not merge it yet."
                : greens == 1 ? "CI is green" + of + ". Waiting for a person: review and merge it." : "CI is green again" + of + commit + " Waiting for a person: review and merge it.");
    }

    // Work that a person moved back and whose changes are in, with a green CI. at: the move back of the first key: the story, else the task that was moved back first.
    record Ready(List<String> keys, String at, String who, String mention) {
        String line() {
            String all = String.join(", ", keys);
            return all + (keys.size() > 1 ? " were" : " was") + " moved back in Jira" + (who.isEmpty() ? "" : " by " + who) + ". The changes are in and CI is green: " + LOOK + ". The kit leaves the status to a person: move "
                    + all + " to " + Ctx.cfg.str("jira.statuses.inReview") + ".";
        }
    }

    /** One line for status and ci wait: work that waits for another look; empty for none. */
    public static String readyLine(String story, Map<String, Object> state) {
        Ready r = ready(story, state);
        return r == null ? "" : r.line();
    }

    static String saidReady(Map<String, Object> state) {
        return Json.str(state, READY);
    }

    // Keeps when and by whom an issue was moved back, as Jira showed it last; null when no move back holds it.
    static void keep(Map<String, Object> state, String key, IssueTracker.Back back) {
        Map<String, Object> all = new LinkedHashMap<>(Json.map(state.get(BACK)));
        if (back == null) all.remove(key);
        else all.put(key, Store.map("at", back.at(), "who", back.who(), "mention", back.mention()));
        if (all.isEmpty()) state.remove(BACK);
        else state.put(BACK, all);
    }

    // Null while no commit came after the move back, or the last CI round of the open pull request is not green.
    static Ready ready(String story, Map<String, Object> state) {
        Map<String, Object> backs = Json.map(state.get(BACK)), last = Gates.last(Work.list(state, "ci"));
        if (backs.isEmpty() || !"green".equals(last.get("result")) || !"OPEN".equals(Json.str(state, "pr.state")) || !Json.str(state, "pr.number").equals(Json.str(last, "pr"))) return null;
        Instant committed = Git.committed(Json.str(last, "commitId")), at = Instant.EPOCH;
        if (committed == null) return null;
        List<String> keys = new ArrayList<>();
        java.util.Set<String> who = new java.util.LinkedHashSet<>(), mentions = new java.util.LinkedHashSet<>();
        for (Map.Entry<String, Object> e : backs.entrySet()) {
            Instant back = Instant.parse(Json.str(e.getValue(), "at"));
            // A commit's time has whole seconds.
            if (committed.isBefore(back.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))) continue;
            boolean first = keys.isEmpty() || e.getKey().equals(story) || !keys.get(0).equals(story) && back.isBefore(at);
            keys.add(first ? 0 : keys.size(), e.getKey());
            if (first) at = back;
            who.add(Json.str(e.getValue(), "who"));
            mentions.add(Json.str(e.getValue(), "mention"));
        }
        who.remove("");
        mentions.remove("");
        return keys.isEmpty() ? null : new Ready(keys, at.toString(), String.join(" and ", who), String.join(" ", mentions));
    }

    private static boolean readyIsNew(String story, Map<String, Object> state) {
        Ready r = ready(story, state);
        return r != null && !r.at().equals(saidReady(state));
    }

    // Whether the story or a task of it has this comment since then: whichever issues it named, and also when some are accepted by now.
    private static boolean asked(IssueTracker issues, String story, Map<String, Object> state, Instant since) {
        List<String> keys = new ArrayList<>(Work.tasks(state).keySet());
        keys.add(story);
        for (String key : keys) {
            if (!Ctx.cfg.keyPattern().matcher(key).matches()) continue;
            try {
                for (IssueTracker.Comment c : issues.comments(key)) {
                    Instant at = IssueTracker.instant(c.created());
                    if (c.body().contains(Approvals.BOT_MARK) && c.body().contains(LOOK) && at != null && !at.isBefore(since)) return true;
                }
            } catch (Http.ApiException e) {
                if (e.status != 403 && e.status != 404) throw e;
            }
        }
        return false;
    }

    /** Whether Jira must be told of a stop, that one is over, that the CI turned, or that changes are ready for another look. */
    static boolean news(String story, Map<String, Object> state, Instant now) {
        if (readyIsNew(story, state)) return true;
        String ci = ci(state).getKey();
        return !ci.isEmpty() && !ci.equals(Json.str(state, CI)) || !List.copyOf(Json.map(state.get(FIELD)).keySet()).equals(open(story, state, now).stream().map(Stop::id).toList());
    }

    /** Tells Jira what waits for a person, and what goes on. The caller saves the state. Returns what was told, for the terminal. */
    static List<String> tell(IssueTracker issues, String story, Map<String, Object> state, Instant now) {
        List<String> told = new ArrayList<>();
        if (!Ctx.cfg.keyPattern().matcher(story).matches() || !news(story, state, now)) return told;
        List<Stop> open = open(story, state, now);
        Map<String, Object> before = Json.map(state.get(FIELD)), after = new LinkedHashMap<>();
        for (Stop s : open) {
            if (!before.containsKey(s.id()) && issues.commentOnce(story, Approvals.BOT_MARK + " Waiting for a person since " + time(s.since()) + ": " + s.text())) told.add("commented on " + story + " that a person is needed (" + s.kind() + ")");
            after.put(s.id(), s.kind());
        }
        boolean merged = Sync.merged(state);
        for (Map.Entry<String, Object> e : before.entrySet()) {
            // A newer stop of the same kind says more than that the older one is over, and so does a merge.
            if (merged || after.containsKey(e.getKey()) || after.containsValue(e.getValue())) continue;
            String since = time(e.getKey().substring(e.getKey().indexOf(' ') + 1));
            if (issues.commentOnce(story, Approvals.BOT_MARK + " Work goes on. The wait for a person since " + since + " (" + e.getValue() + ") is over.")) told.add("commented on " + story + " that the work goes on (" + e.getValue() + ")");
        }
        if (after.isEmpty()) state.remove(FIELD);
        else state.put(FIELD, after);
        Map.Entry<String, String> ci = ci(state);
        if (readyIsNew(story, state)) {
            Ready r = ready(story, state);
            String at = r.keys().get(0);
            if (!asked(issues, story, state, Instant.parse(r.at())) && issues.commentOnce(at, Approvals.BOT_MARK + (r.mention().isEmpty() ? "" : " " + r.mention()) + " The changes after the move back of " + time(r.at()) + " are in and CI is green: " + LOOK + ". Pull request: "
                    + Json.str(state, "pr.url") + "\nThe kit leaves the status to you; move " + String.join(", ", r.keys()) + " to " + Ctx.cfg.str("jira.statuses.inReview") + ".")) told.add("commented on " + at + " that the changes are ready for another look");
            state.put(READY, r.at());
            // It says already that the CI is green.
            if (at.equals(story) && !ci.getKey().isEmpty()) state.put(CI, ci.getKey());
        }
        if (!ci.getKey().isEmpty() && !ci.getKey().equals(Json.str(state, CI))) {
            // A stop of the CI says already that it failed.
            if (!after.containsValue("CI") && issues.commentOnce(story, Approvals.BOT_MARK + " " + ci.getValue())) told.add("commented on " + story + " how the CI stands");
            state.put(CI, ci.getKey());
        }
        return told;
    }

    /** As tell(), right after a round was recorded: a Jira that does not answer changes nothing, and the next sync tells it. */
    public static void afterRound(IssueTracker issues, String story) {
        Map<String, Object> state = Work.state(story);
        try {
            if (!Ctx.cfg.workflow() || !news(story, state, Instant.now())) return;
            tell(issues, story, state, Instant.now()).forEach(t -> System.out.println("Jira: " + t + "."));
            Work.save(story, state);
        } catch (RuntimeException e) {
            System.out.println("(Could not comment on Jira: " + e.getMessage() + ". The next sync does it.)");
        }
    }

    /** As afterRound(), for a round of the CI: a green one may answer a move back, also one that no sync saw yet. */
    static void afterCi(IssueTracker issues, String story) {
        Map<String, Object> state = Work.state(story);
        if (Ctx.cfg.workflow() && "green".equals(Gates.last(Work.list(state, "ci")).get("result")) && !Sync.merged(state)) {
            for (String key : Sync.keys(story, state, true)) {
                try {
                    keep(state, key, issues.back(key));
                } catch (RuntimeException e) {
                    Store.log("sync", Store.map("story", story, "error", key + ": " + e.getMessage()));
                }
            }
            Work.save(story, state);
        }
        afterRound(issues, story);
        String ready = Ctx.cfg.workflow() ? readyLine(story, Work.state(story)) : "";
        if (!ready.isEmpty()) System.out.println("Jira: " + ready);
    }

    /** Whom an approval waits for, as Jira shows it: the people of gates.approvers by name, else who may approve. */
    static String approvers(String type) {
        List<String> ids = Ctx.cfg.list("gates.approvers." + type);
        if (ids.isEmpty()) return Ctx.cfg.bool("gates.allowSelfApproval", false) ? "any person" : "any person other than the one who saved this version of the page";
        return String.join(" or ", ids.stream().map(id -> "[~" + (Ctx.cfg.cloud() ? "accountid:" : "") + id + "]").toList());
    }

    /** After an approval: that the wait is over, and what came of it. Said once for each version of the page. */
    static void approved(Workflow w, String key, List<Approvals.Result> approvals, String next) {
        List<String> pages = approvals.stream().filter(a -> a != null && a.approved()).map(a -> Docs.label(a.doc().type()) + " v" + a.page().version()).toList();
        if (pages.isEmpty() || !Ctx.cfg.keyPattern().matcher(key).matches()) return;
        try {
            w.issues.commentOnce(key, Approvals.BOT_MARK + " Work goes on: " + String.join(" and ", pages) + (pages.size() > 1 ? " are" : " is") + " approved. " + next);
        } catch (RuntimeException e) {
            w.console.err("[sdlc] could not comment on " + key + " in Jira: " + e.getMessage());
        }
    }

    static String time(String at) {
        try {
            return time(Instant.parse(at));
        } catch (DateTimeParseException e) {
            return at.isBlank() ? "an unknown time" : at;
        }
    }

    static String time(Instant at) {
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC).format(at) + " UTC";
    }
}
