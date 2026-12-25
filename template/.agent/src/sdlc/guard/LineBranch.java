package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

// The branch a line is on after its own git switch: git switch -c feature/x && git commit commits on feature/x, not on the branch
// checked out before. Only && proves that the switch went well, so every other sign between two commands forgets the branch, and so
// does a command after the switch that may change the branch or the folder: the commit may then land in another repository.
final class LineBranch {
    private static final Set<String> MAKES = Set.of("-c", "-C", "--create", "--force-create", "-b", "-B"), TRACKS = Set.of("-t", "--track"), QUIET = Set.of("-q", "--quiet", "--no-track");
    private static final Set<String> STAYS = Set.of("add", "commit", "diff", "fetch", "log", "ls-files", "mv", "push", "restore", "rev-parse", "rm", "show", "status");
    private static final Set<String> STASH = Set.of("push", "pop", "apply", "list", "show");
    private static final Set<String> MOVES = Set.of("cd", "pushd", "popd", "chdir", "set-location", "sl", "push-location", "pop-location", "eval", "source", "iex", "invoke-expression");
    private static final Pattern GIT = Pattern.compile("(?i)(?<![\\w.-])git(?!\\w)"); // also git-switch, not .gitignore, .github or digital
    private static final Pattern SETTING = Pattern.compile("(?:HUSKY|TZ|LANG|LC_\\w+|GIT_(?:AUTHOR|COMMITTER)_(?:NAME|EMAIL|DATE)|GIT_EDITOR)=(?s:.*)");

    private String name;
    private Path folder;
    private boolean sure = true; // every command of this list so far ran: only && stands between them
    private boolean plain; // the command is git itself: env -C ../other git commit runs in a folder of its own

    // The next command, and the signs before it
    void next(String signs, List<String> words) {
        plain = words.stream().filter(w -> !SETTING.matcher(w).matches()).findFirst().orElse("").equals("git");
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
        } else if (!stays(words, sub) && moves(words)) {
            name = null;
        }
    }

    // The branch of the repository of this folder, as far as the line itself says. A protected one counts for every command.
    String in(Path here, Predicate<String> isProtected) {
        return name != null && here.equals(folder) && (plain || isProtected.test(name)) ? name : null;
    }

    private static boolean moves(List<String> words) {
        String first = words.stream().filter(w -> !w.contains("=") && !Set.of("command", "builtin", "time").contains(w)).findFirst().orElse("");
        boolean gh = words.contains("gh") && (words.contains("checkout") || words.contains("co") || words.contains("issue") && words.contains("develop"));
        return gh || first.equals(".") || words.stream().anyMatch(w -> MOVES.contains(w.toLowerCase(java.util.Locale.ROOT)) || GIT.matcher(w).find());
    }

    private static boolean stays(List<String> words, String sub) {
        return STAYS.contains(sub) || sub.equals("stash") && (words.size() == 2 || STASH.contains(words.get(2)) || words.get(2).startsWith("-"))
                || words.equals(List.of("git", "branch", "--show-current"));
    }

    private static String switchedTo(List<String> words, String sub) {
        if (!sub.equals("switch") && !sub.equals("checkout")) return null;
        List<String> rest = new ArrayList<>(words.subList(2, words.size()));
        for (int i = rest.size() - 2; i > 0; i--) if (rest.get(i).matches("[12&]?>>?") && rest.get(i + 1).equals("/dev/null")) rest.subList(i, i + 2).clear();
        rest.removeIf(QUIET::contains);
        boolean tracks = rest.removeIf(TRACKS::contains), makes = !rest.isEmpty() && MAKES.contains(rest.get(0));
        if (makes) rest.remove(0);
        else if (!tracks && sub.equals("checkout")) return null; // git checkout x may name a file
        boolean one = rest.size() == 1 || makes && rest.size() == 2 && !rest.get(1).startsWith("-");
        if (!one || !rest.get(0).matches("[A-Za-z0-9][A-Za-z0-9._/-]*")) return null;
        // -t remotes/origin/develop makes develop: git leaves out refs/, then remotes/, then the remote
        return makes || !tracks ? rest.get(0) : rest.get(0).contains("/") ? rest.get(0).replaceFirst("^(?:refs/)?(?:remotes/)?[^/]*/", "") : null;
    }
}
