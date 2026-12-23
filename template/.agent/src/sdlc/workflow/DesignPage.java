package sdlc.workflow;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.Trusted;
import sdlc.core.Work;
import sdlc.util.Json;
import sdlc.util.SafeOut;

/** The page a story's tasks were made from, against its newer versions: such a version is approved, taken by tasks create, and reviewed before a pull request. */
final class DesignPage {
    private DesignPage() {}

    // In the state's lld: when tasks create took a page with another text than the tasks had. A review before that judged the old text.
    private static final String CHANGED = "changedAt";

    /** What tasks create keeps of the page. */
    static Map<String, Object> taken(Map<String, Object> state, Docs.Doc doc, Wiki.Page page, Instant now) {
        Map<String, Object> lld = Store.map("key", doc.key(), "id", page.id(), "version", page.version(), "hash", Approvals.hash(page.storage()), "url", page.url());
        Object changed = changedBy(state, page).isEmpty() ? Json.map(state.get("lld")).get(CHANGED) : now.toString();
        if (changed != null) lld.put(CHANGED, changed);
        return lld;
    }

    /** What tasks create says when it takes a page with another text than the tasks had; empty when the text is the same or the first. */
    static String changedBy(Map<String, Object> state, Wiki.Page page) {
        Map<String, Object> before = Json.map(state.get("lld"));
        String had = Json.str(before, "hash");
        return had.isEmpty() || had.equals(Approvals.hash(page.storage())) ? "" : "The page changed since the tasks were made: v" + Json.str(before, "version") + " -> v" + page.version()
                + ". Bring the change in line with it, then verify and review again.";
    }

    /** Why the tasks of a story come from an old version of their page, by what docs publish recorded here; null when they do not. It asks no server. */
    static String newer(String story, Map<String, Object> state) {
        Map<String, Object> lld = Json.map(state.get("lld"));
        String key = Json.str(lld, "key");
        if (off() || key.isEmpty()) return null;
        Map<String, Object> published = Store.read(Work.storyDir(key).resolve("published-lld.json"));
        if (!Json.str(published, "id").equals(Json.str(lld, "id")) || !(number(published.get("version")) > number(lld.get("version")))) return null;
        return old(story, lld, Json.str(published, "version"));
    }

    /** Adds to a check-pr on a developer's machine whether the live page is still the one the tasks were made from: an edit saved in Confluence by hand is recorded nowhere here. */
    static void live(Workflow w, Checks.Result result) {
        String story = Trusted.inCi() ? "" : Work.currentStory();
        if (story.isEmpty() || off()) return;
        Map<String, Object> state = Work.state(story), lld = Json.map(state.get("lld"));
        if (Json.str(lld, "id").isEmpty() || newer(story, state) != null) return;
        String made = "v" + Json.str(lld, "version");
        try {
            Wiki.Page now = w.wiki.page(Json.str(lld, "id"));
            // Confluence gives each edit a version of its own. Text that differs within one is a mark it keeps in the page, such as a comment's place.
            if (number(now.version()) == number(lld.get("version")) || Approvals.hash(now.storage()).equals(lld.get("hash"))) result.passes().add("The LLD of " + story + " is still the one its tasks were made from (" + made + ")");
            else result.fails().add(old(story, lld, String.valueOf(now.version())));
        } catch (RuntimeException e) {
            result.warns().add(SafeOut.oneLine("the LLD of " + story + " could not be read, so it is not known whether it changed since its tasks were made from " + made + ": " + e.getMessage()));
        }
    }

    /** Why a review does not cover the page the tasks have now; null when it does. */
    static String changedAfter(Map<String, Object> state, Map<String, Object> review) {
        Map<String, Object> lld = Json.map(state.get("lld"));
        Instant changed = instant(lld.get(CHANGED)), reviewed = instant(review.get("at"));
        if (changed == null || reviewed != null && reviewed.isAfter(changed)) return null;
        return "the page changed to v" + Json.str(lld, "version") + " after the last review (" + review.get("commit") + ")";
    }

    /** Why the tasks' last reviews do not cover the page the tasks have now, with the tasks it holds for when it is not all of them; null when they do.
     *  Each task counts: with loops.review.each: task a review of one task says nothing about another. */
    static String unread(Map<String, Object> state) {
        List<String> behind = new ArrayList<>();
        String why = null;
        for (var task : Work.tasks(state).entrySet()) {
            Map<String, Object> last = Gates.last(Work.list(Json.obj(task.getValue()), "reviews"));
            String changed = last.isEmpty() ? null : changedAfter(state, last);
            if (changed == null) continue;
            behind.add(task.getKey());
            why = changed;
        }
        return why == null ? null : (behind.size() == Work.tasks(state).size() ? "" : String.join(", ", behind) + ": ") + why + ": review the current HEAD against it";
    }

    private static String old(String story, Map<String, Object> lld, String now) {
        return "the LLD of " + story + " is at v" + now + ", but its tasks were made from v" + Json.str(lld, "version") + ". Publishing it again does not help: a person approves v" + now
                + " (java .agent/Sdlc.java approval check " + story + " lld), then run java .agent/Sdlc.java tasks create " + story + " and bring the change in line with it.";
    }

    private static boolean off() {
        return Ctx.cfg.str("gates.lld", "required").equals("off");
    }

    // A version read back from a file may be 2 or 2.0. One that is missing is no number, and newer than nothing.
    private static double number(Object version) {
        try {
            return Double.parseDouble(String.valueOf(version));
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private static Instant instant(Object at) {
        try {
            return Instant.parse(String.valueOf(at));
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
