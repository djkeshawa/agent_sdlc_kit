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

    String text(String key, int maxComments);

    List<String> parents(String key);

    // The issue type's name, as `jira get KEY` prints it under Type.
    String type(String key);

    List<Comment> comments(String key);

    void comment(String key, String body, boolean fromAgent);

    List<Transition> transitions(String key);

    boolean transition(String key, String status, boolean fromAgent);

    boolean forward(String key, String target);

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
