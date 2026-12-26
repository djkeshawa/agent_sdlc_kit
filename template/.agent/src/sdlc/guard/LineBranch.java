package sdlc.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

// The branch a line is on after its own git switch: git switch -c feature/x && git commit commits on feature/x, not on the branch
// checked out before. Only && proves that the switch went well, so every other sign between two commands forgets the branch, and so
// does a command after the switch that may change the branch or the folder: the commit may then land in another repository.
final class LineBranch {
    private record Switch(String name, boolean perhaps) {} // perhaps: git checkout x, where x may be a file as well

    private static final Set<String> MAKES = Set.of("-c", "-C", "--create", "--force-create", "-b", "-B"), TRACKS = Set.of("-t", "--track"), QUIET = Set.of("-q", "--quiet", "--no-track");
    private static final Set<String> STAYS = Set.of("add", "commit", "diff", "fetch", "log", "ls-files", "mv", "push", "restore", "rev-parse", "rm", "show", "status");
    private static final Set<String> STASH = Set.of("push", "pop", "apply", "list", "show");
    private static final Set<String> MOVES = Set.of("cd", "pushd", "popd", "chdir", "set-location", "sl", "push-location", "pop-location", "eval", "source", "iex", "invoke-expression");
    private static final Pattern GIT = Pattern.compile("(?i)(?<![\\w.-])git(?!\\w)"); // also git-switch, not .gitignore, .github or digital
    private static final Pattern SETTING = Pattern.compile("(?:HUSKY|TZ|LANG|LC_\\w+|GIT_(?:AUTHOR|COMMITTER)_(?:NAME|EMAIL|DATE)|GIT_EDITOR)=(?s:.*)");

    private final Path root;
    private final Set<String> functions = new HashSet<>(); // made in this line: what one does is not looked up where it is called
    private List<String> before = List.of();
    private Switch last; // null: the line says nothing about the branch
    private Path folder;
    private boolean called; // a function of this line ran after the switch: it may have left the branch, and nothing says for which
    private boolean switches; // the line has a switch, counted or not
    private boolean sure = true; // every command of this list so far ran: only && stands between them
    private boolean plain; // the command is git itself: env -C ../other git commit runs in a folder of its own

    LineBranch(Path root) {
        this.root = root;
    }

    // The next command, and the signs before it
    void next(String signs, List<String> words) {
        if (words.size() > 1 && words.get(0).equals("function")) functions.add(words.get(1));
        else if (before.size() == 1 && signs.matches("\\(\\s*\\).*")) functions.add(before.get(0));
        before = words;
        plain = words.stream().filter(w -> !SETTING.matcher(w).matches()).findFirst().orElse("").equals("git");
        if (signs.matches("&&\\n*")) return;
        last = null;
        sure = signs.matches("[;\\n]*");
    }

    // A command that ran, and the folder it ran in
    void ran(List<String> words, Path in) {
        String sub = words.size() > 1 && words.get(0).equals("git") ? words.get(1) : "";
        Switch to = switchedTo(words, sub, in);
        switches |= to != null && !to.perhaps;
        if (sure && to != null) {
            last = to;
            folder = in;
            called = false;
        } else if (!stays(words, sub) && moves(words)) {
            last = null;
        } else {
            called |= functions.contains(first(words));
        }
    }

    // The branch of the repository of this folder, as far as the line itself says. A protected one counts for every command, but
    // only in this repository: git init && git checkout -b main in a folder of its own is no commit on this one's main. A function
    // called after the switch takes away the trust in a branch of one's own, never the refusal on a protected one.
    String in(Path here, Predicate<String> isProtected) {
        if (last == null || !here.equals(folder)) return null;
        return (isProtected.test(last.name) ? !elsewhere(here) : plain && !last.perhaps && !called) ? last.name : null;
    }

    // For a refusal on the branch from before the line, although the line has a switch
    String hint() {
        return switches ? " The switch in this line does not count here: join it to this command with && only, with no cd in between, or run it first by itself." : "";
    }

    // Outside the project, and no second work tree: that one has a file .git and shares its branches with the first
    private boolean elsewhere(Path here) {
        try {
            Path at = Folders.real(here.toAbsolutePath());
            if (at == null || at.startsWith(root.toRealPath())) return false;
            while (at != null && !Files.exists(at.resolve(".git"))) at = at.getParent();
            return at == null || Files.isDirectory(at.resolve(".git"));
        } catch (IOException e) {
            return false;
        }
    }

    private static String first(List<String> words) {
        return words.stream().filter(w -> !w.contains("=") && !Set.of("command", "builtin", "time").contains(w)).findFirst().orElse("");
    }

    private static boolean moves(List<String> words) {
        boolean gh = words.contains("gh") && (words.contains("checkout") || words.contains("co") || words.contains("issue") && words.contains("develop"));
        return gh || first(words).equals(".") || words.stream().anyMatch(w -> MOVES.contains(w.toLowerCase(java.util.Locale.ROOT)) || GIT.matcher(w).find());
    }

    private static boolean stays(List<String> words, String sub) {
        return STAYS.contains(sub) || sub.equals("stash") && (words.size() == 2 || STASH.contains(words.get(2)) || words.get(2).startsWith("-"))
                || words.equals(List.of("git", "branch", "--show-current"));
    }

    private static Switch switchedTo(List<String> words, String sub, Path in) {
        if (!sub.equals("switch") && !sub.equals("checkout")) return null;
        List<String> rest = new ArrayList<>(words.subList(2, words.size()));
        for (int i = rest.size() - 2; i > 0; i--) if (rest.get(i).matches("[12&]?>>?") && rest.get(i + 1).equals("/dev/null")) rest.subList(i, i + 2).clear();
        rest.removeIf(QUIET::contains);
        boolean tracks = rest.removeIf(TRACKS::contains), makes = !rest.isEmpty() && MAKES.contains(rest.get(0));
        boolean perhaps = !makes && !tracks && sub.equals("checkout");
        if (makes) rest.remove(0);
        boolean one = rest.size() == 1 || makes && rest.size() == 2 && !rest.get(1).startsWith("-");
        if (!one || !rest.get(0).matches("[A-Za-z0-9][A-Za-z0-9._/-]*") || perhaps && Files.exists(in.resolve(rest.get(0)))) return null;
        // -t remotes/origin/develop makes develop: git leaves out refs/, then remotes/, then the remote
        if (tracks && !makes) return rest.get(0).contains("/") ? new Switch(rest.get(0).replaceFirst("^(?:refs/)?(?:remotes/)?[^/]*/", ""), false) : null;
        return new Switch(rest.get(0), perhaps);
    }
}
