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
import sdlc.core.Work;
import sdlc.util.Json;

// Where the work of a story waits for a person, and that Jira says so: one comment for each stop, and a short one when the work goes on.
// The recorded rounds say what is stopped. The story's state keeps what Jira was told, so a second sync does not say it again.
public final class Stops {
    private static final String FIELD = "stops";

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
        if ("MERGED".equals(Json.str(state, "pr.state"))) return out;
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

    /** Whether Jira must be told of a stop, or that one is over. */
    static boolean news(String story, Map<String, Object> state, Instant now) {
        return !List.copyOf(Json.map(state.get(FIELD)).keySet()).equals(open(story, state, now).stream().map(Stop::id).toList());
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
        boolean merged = "MERGED".equals(Json.str(state, "pr.state"));
        for (Map.Entry<String, Object> e : before.entrySet()) {
            // A newer stop of the same kind says more than that the older one is over, and so does a merge.
            if (merged || after.containsKey(e.getKey()) || after.containsValue(e.getValue())) continue;
            String since = time(e.getKey().substring(e.getKey().indexOf(' ') + 1));
            if (issues.commentOnce(story, Approvals.BOT_MARK + " Work goes on. The wait for a person since " + since + " (" + e.getValue() + ") is over.")) told.add("commented on " + story + " that the work goes on (" + e.getValue() + ")");
        }
        if (after.isEmpty()) state.remove(FIELD);
        else state.put(FIELD, after);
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
