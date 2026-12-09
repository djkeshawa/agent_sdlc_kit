package sdlc.guard;

import java.util.List;

public interface Repo {
    String branch();

    boolean inHead(String rel);

    boolean changedSinceHead(String rel);

    String alias(String name);

    // What git says about commits, for the commands that move the working tree to another one. Null: git cannot tell (or this is
    // no git repository), which the guard reads as "may change any file".

    // The full id of the commit a word names, or null when it names none.
    default String commit(String rev) {
        return null;
    }

    // The files that differ between two commits (full ids).
    default List<String> between(String from, String to) {
        return null;
    }

    // Every file of a commit (a full id).
    default List<String> files(String commit) {
        return null;
    }

    // A commit's parents (full ids): none for a root commit.
    default List<String> parents(String commit) {
        return null;
    }

    // Where two commits (full ids) part.
    default String mergeBase(String a, String b) {
        return null;
    }

    // The commits a list of revisions takes (A..B, ^A B), at most limit of them; null when there are more.
    default List<String> commits(List<String> revisions, int limit) {
        return null;
    }

    // The commits of the remote-tracking branches named name (origin/name, upstream/name), which checkout and switch take a branch
    // name for when no branch has it.
    default List<String> remoteBranches(String name) {
        return null;
    }

    // The files that differ from HEAD in the index or the working tree; with untracked, the files git does not track and does not
    // ignore too; with ignored, the ignored ones as well.
    default List<String> dirty(boolean untracked, boolean ignored) {
        return null;
    }
}
