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

    record Transition(String id, String name, String to) {}

    // What a move forward came to. note: for a person, why the issue was not moved although the work is further; else empty.
    // where: the status it was left in (and the wanted one it cannot reach), so that a note is new only when that changes.
    record Move(boolean moved, String note, String where) {
        public static final Move DONE = new Move(true, "", ""), NOTHING = new Move(false, "", "");
    }

    String text(String key, int maxComments);

    List<String> parents(String key);

    // The issue type's name, as `jira get KEY` prints it under Type.
    String type(String key);

    List<Comment> comments(String key);

    void comment(String key, String body, boolean fromAgent);

    List<Transition> transitions(String key);

    // Moves an issue as asked; a UsageException says why it was not.
    void transition(String key, String status, boolean fromAgent);

    // Moves an issue on to target, unless it is there or further, or in a status that the kit did not set.
    Move forward(String key, String target);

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
