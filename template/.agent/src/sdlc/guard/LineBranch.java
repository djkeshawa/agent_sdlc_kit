package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

// The branch a line is on after its own git switch: git switch -c feature/x && git commit commits on feature/x, not on the branch
// checked out before. Only && proves that the switch went well, so every other sign between two commands forgets the branch, and so
// does a git command that may change it.
final class LineBranch {
    private static final Set<String> MAKES = Set.of("-c", "-C", "--create", "--force-create", "-b", "-B"), QUIET = Set.of("-q", "--quiet", "--no-track", "-t", "--track");
    private static final Set<String> STAYS = Set.of("add", "commit", "diff", "log", "mv", "push", "restore", "rm", "show", "status");

    private String name;
    private Path folder;
    private boolean sure = true; // every command of this list so far ran: only && stands between them

    // The signs before the next command
    void between(String signs) {
        if (signs.matches("&&\\n*")) return;
        name = null;
        sure = signs.matches("[;\\n]*");
    }

    // A command that ran, and the folder it ran in
    void ran(List<String> words, Path in) {
        String sub = words.size() > 1 && words.get(0).equals("git") ? words.get(1) : "";
        String to = sure ? switchedTo(words, sub) : null;
        if (to != null) {
            name = to;
            folder = in;
        } else if (!STAYS.contains(sub) && words.stream().anyMatch(w -> w.contains("git"))) {
            name = null;
        }
    }

    // The branch of the repository of this folder, as far as the line itself says
    String in(Path here) {
        return name != null && here.equals(folder) ? name : null;
    }

    private static String switchedTo(List<String> words, String sub) {
        if (!sub.equals("switch") && !sub.equals("checkout")) return null;
        List<String> rest = new ArrayList<>(words.subList(2, words.size()));
        rest.removeIf(QUIET::contains);
        boolean makes = !rest.isEmpty() && MAKES.contains(rest.get(0));
        if (makes) rest.remove(0);
        else if (sub.equals("checkout")) return null; // git checkout x may name a file
        boolean one = rest.size() == 1 || makes && rest.size() == 2 && !rest.get(1).startsWith("-");
        return one && rest.get(0).matches("[A-Za-z0-9][A-Za-z0-9._/-]*") ? rest.get(0) : null;
    }
}
