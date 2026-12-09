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

    // Whether an earlier git command of the line may change a ref, the index or the stash (pending: the command being read does),
    // and the files the line's stash pushes took when those are all it changed (null: something else changed too).
    private boolean gitChanged, pendingOther;
    private List<String> pendingPush, pushed = new ArrayList<>();

    // stashPush: the files a stash push takes; null for any other change.
    void gitWillChange(List<String> stashPush) {
        if (stashPush == null) pendingOther = true;
        else pendingPush = stashPush;
    }

    boolean gitChanged() {
        return gitChanged;
    }

    // The files the stash pushes of the line took, when they are all of git's that changed; null otherwise.
    List<String> onlyStashed() {
        return gitChanged ? pushed : null;
    }

    void commandDone() {
        if (pendingOther || pendingPush != null) {
            gitChanged = true;
            if (pendingOther || pushed == null) pushed = null;
            else pushed.addAll(pendingPush);
        }
        pendingOther = false;
        pendingPush = null;
    }

    void forgetGit() {
        gitChanged = false;
        pendingOther = false;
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
