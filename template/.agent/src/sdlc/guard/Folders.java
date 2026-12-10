package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class Folders {
    private final Path root;
    private final Path start;
    private Path cd;
    private final List<Path> visited = new ArrayList<>();
    private final Set<Path> written = new LinkedHashSet<>();

    Folders(Path root, Path start) {
        this.root = root;
        this.start = start;
    }

    Path base() {
        return cd != null ? cd : start != null ? start : root;
    }

    public List<Path> bases() {
        Set<Path> out = new LinkedHashSet<>();
        out.add(base());
        out.add(root);
        if (start != null) out.add(start);
        out.addAll(visited);
        return new ArrayList<>(out);
    }

    public Path cd() {
        return cd;
    }

    void enter(Path to) {
        cd = to;
        if (!visited.contains(to)) visited.add(to);
    }

    void returnTo(Path earlier) {
        cd = earlier;
    }

    void forgetLine() {
        cd = null;
        previous = null;
        stack.clear();
        visited.clear();
        written.clear();
        forgetGit();
    }

    // What the earlier git commands of the line change (pending: the command being read): a fetch only the remote-tracking
    // branches and FETCH_HEAD; a stash push the working tree back to HEAD and a new stash entry, holding the files listed; any other
    // command what a commit's name means, HEAD, the index or the working tree (other), the stash too when it is a stash command.
    // A reset without --hard, --keep or --merge to another commit (git reset HEAD~1, --soft) changes no file but leaves HEAD or the
    // index where the guard did not read them (UNSETTLED): a later move of the line, which the guard reads from what it read, asks.
    enum GitChange { FETCH, STASH_PUSH, STASH_OTHER, OTHER, UNSETTLED }

    private boolean fetched, moved, stashed, pushes, pendingFetch, pendingOther, pendingStash, unsettled, pendingUnsettled;
    private List<String> pendingPush, pushed = new ArrayList<>();

    // stashPush: the files a stash push takes (null: the guard cannot list them).
    void gitWillChange(GitChange change, List<String> stashPush) {
        switch (change) {
            case FETCH -> pendingFetch = true;
            case STASH_PUSH -> {
                if (stashPush == null) pendingStash = true;
                else pendingPush = stashPush;
            }
            case STASH_OTHER -> {
                pendingStash = true;
                pendingOther = true;
            }
            case OTHER -> pendingOther = true;
            case UNSETTLED -> pendingUnsettled = true;
        }
    }

    boolean gitUnsettled() {
        return unsettled;
    }

    // An earlier git command of the line changed HEAD, a branch, the index or the working tree.
    boolean gitMoved() {
        return moved;
    }

    // An earlier git command of the line changed anything: a name it made may be one a later command reads.
    boolean gitChanged() {
        return moved || fetched || stashed || pushes;
    }

    boolean gitFetched() {
        return fetched;
    }

    // The files the stash pushes of the line took, when the stash changed only by those (an empty list: it did not change);
    // null when another stash command of the line changed it.
    List<String> onlyStashed() {
        return stashed ? null : pushed;
    }

    // Whether a stash push of the line came before (one that found nothing to keep too).
    boolean stashPushed() {
        return pushes;
    }

    void commandDone() {
        fetched |= pendingFetch;
        moved |= pendingOther;
        stashed |= pendingStash;
        unsettled |= pendingUnsettled;
        if (pendingPush != null) {
            pushed.addAll(pendingPush);
            pushes = true;
        }
        pendingFetch = pendingOther = pendingStash = pendingUnsettled = false;
        pendingPush = null;
    }

    void forgetGit() {
        fetched = moved = stashed = pushes = pendingFetch = pendingOther = pendingStash = unsettled = pendingUnsettled = false;
        pendingPush = null;
        pushed = new ArrayList<>();
    }

    // Where cd - goes (the folder before the last cd of the line; null: one from before the line) and the folders pushd keeps.
    private Path previous;
    private final java.util.ArrayDeque<Path> stack = new java.util.ArrayDeque<>();

    Path previous() {
        return previous;
    }

    java.util.ArrayDeque<Path> stack() {
        return stack;
    }

    void restoreCds(Path before, List<Path> kept) {
        previous = before;
        stack.clear();
        stack.addAll(kept);
    }

    // A cd of the line: what cd - then goes back to is where the shell was.
    void change(Path to) {
        previous = base();
        enter(to);
    }

    // The files an earlier command of the line writes: a patch read now may not be the one that runs.
    void wrote(Path file) {
        written.add(file);
    }

    Set<Path> written() {
        return written;
    }
}
