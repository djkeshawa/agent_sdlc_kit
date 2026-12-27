package sdlc.workflow;

import java.util.List;

public interface IssueTracker {
    record Comment(String body, String authorId, String authorName, String created, String updated) {
        boolean edited() {
            return !created.equals(updated);
        }
    }

    // parent: the issue it is under, blank when the tracker did not say.
    record Issue(String key, String summary, String status, String type, String parent) {}

    record Transition(String id, String name, String to, String toId) {}

    // What a move forward came to. note: for a person, why the issue was not moved although the work is further; else empty.
    // where: the status it was left in (and the wanted one it cannot reach), so that a note is new only when that changes.
    record Move(boolean moved, String note, String where, Back back) {
        public static final Move DONE = new Move(true, "", ""), NOTHING = new Move(false, "", "");

        public Move(boolean moved, String note, String where) {
            this(moved, note, where, null);
        }
    }

    // A person's move back that an issue still has. at: when, as an instant. mention: how a comment addresses that person; empty for nobody and for the kit's own account.
    record Back(String at, String who, String mention) {}

    /** The move back by a person that keeps this issue where it is; null for none. */
    default Back back(String key) {
        return null;
    }

    String text(String key, int maxComments);

    List<String> parents(String key);

    // The issue type's name, as `jira get KEY` prints it under Type.
    String type(String key);

    List<Comment> comments(String key);

    void comment(String key, String body, boolean fromAgent);

    /** Comments unless the issue has a comment with the same words, for example from a second copy of the repository. */
    default boolean commentOnce(String key, String body) {
        if (comments(key).stream().anyMatch(c -> words(c.body()).equals(words(body)))) return false;
        comment(key, body, false);
        return true;
    }

    /** The letters and digits of a comment, a link by its address: Jira may give a text back with other marks than it got. */
    static String words(String body) {
        return body.replaceAll("\\[([^|\\]]*)\\|([^|\\]]*)(\\|[^\\]]*)?\\]", "$2").replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    /** A time as Jira writes it; null if it is none. */
    static java.time.Instant instant(String created) {
        try {
            return java.time.OffsetDateTime.parse(created.replaceFirst("([+-]\\d\\d)(\\d\\d)$", "$1:$2")).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    List<Transition> transitions(String key);

    // Moves an issue as asked; a UsageException says why it was not.
    void transition(String key, String status, boolean fromAgent);

    // Moves an issue on to target, unless it is there or further, or a person put it elsewhere.
    Move forward(String key, String target);

    // Whether the story has an open pull request on the host; UNKNOWN when the host gives no answer.
    enum Pull { OPEN, NONE, UNKNOWN }

    // As forward(), when the work on the issue starts now: what people did to it before is where it starts from. Only when a person moved it back from
    // the review it matters whether the pull request is still open: then the reviewer waits for changes, and the issue does not return to the review.
    Move start(String key, String target, java.util.function.Supplier<Pull> pull);

    // Every child of an issue. A read that cannot get all of them throws: nothing is decided on a part.
    List<Issue> children(String parent);

    // One issue with its parent, read directly rather than through a search; null when the tracker has no such issue.
    Issue find(String key);

    String createSubtask(String parent, String summary, String description);

    String createChild(String parent, String type, String summary, String description);

    List<Issue> search(String query, int max);

    void link(String key, String url, String title);

    String login();
}
