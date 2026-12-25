package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

// The branch a line is on after its own git switch: git switch -c feature/x && git commit commits on feature/x, not on the branch
// checked out before. Only && proves that the switch went well, so every other sign between two commands forgets the branch, and so
// does a git command that may change it.
final class LineBranch {
    private static final Set<String> MAKES = Set.of("-c", "-C", "--create", "--force-create", "-b", "-B"), TRACKS = Set.of("-t", "--track"), QUIET = Set.of("-q", "--quiet", "--no-track");
    private static final Set<String> STAYS = Set.of("add", "commit", "diff", "fetch", "log", "ls-files", "mv", "push", "restore", "rev-parse", "rm", "show", "status");
    private static final Set<String> CD = Set.of("cd", "pushd", "popd", "chdir", "set-location", "sl", "push-location", "pop-location");
    private static final Pattern GIT = Pattern.compile("(?<![\\w.-])git(?![\\w-])"); // not .gitignore, .github or digital

    private String name;
    private Path folder;
    private boolean sure = true; // every command of this list so far ran: only && stands between them
    private boolean plain; // the command begins with git: env -C ../other git commit runs in a folder of its own

    // The next command, and the signs before it
    void next(String signs, List<String> words) {
        plain = !words.isEmpty() && words.get(0).equals("git");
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
        } else if (elsewhere(words) || !stays(words, sub) && words.stream().anyMatch(w -> GIT.matcher(w).find())) {
            name = null;
        }
    }

    // The branch of the repository of this folder, as far as the line itself says
    String in(Path here) {
        return plain && name != null && here.equals(folder) ? name : null;
    }

    // cd "$OLDPWD": the guard cannot tell the folder, so it may be another repository
    private static boolean elsewhere(List<String> words) {
        return !words.isEmpty() && CD.contains(ShellRules.baseName(words.get(0))) && words.stream().anyMatch(w -> !w.matches("[\\w./~:@+ -]*"));
    }

    private static boolean stays(List<String> words, String sub) {
        return STAYS.contains(sub) || sub.equals("stash") && !words.contains("branch") || words.equals(List.of("git", "branch", "--show-current"));
    }

    private static String switchedTo(List<String> words, String sub) {
        if (!sub.equals("switch") && !sub.equals("checkout")) return null;
        List<String> rest = new ArrayList<>(words.subList(2, words.size()));
        for (int i = rest.size() - 2; i > 0; i--) if (rest.get(i).matches("[12&]?>>?") && rest.get(i + 1).equals("/dev/null")) rest.subList(i, i + 2).clear();
        rest.removeIf(QUIET::contains);
        boolean tracks = rest.removeIf(TRACKS::contains), makes = !rest.isEmpty() && MAKES.contains(rest.get(0));
        if (makes) rest.remove(0);
        else if (tracks) return rest.size() == 1 && rest.get(0).matches("[\\w.-]+/[\\w.-][\\w./-]*") ? rest.get(0).substring(rest.get(0).indexOf('/') + 1) : null; // -t origin/develop makes develop
        else if (sub.equals("checkout")) return null; // git checkout x may name a file
        boolean one = rest.size() == 1 || makes && rest.size() == 2 && !rest.get(1).startsWith("-");
        return one && rest.get(0).matches("[A-Za-z0-9][A-Za-z0-9._/-]*") ? rest.get(0) : null;
    }
}
