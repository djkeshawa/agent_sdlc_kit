package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import sdlc.core.Locks;
import sdlc.util.Glob;

record CdRules(Guard g) {
    private static final Set<String> CD = Set.of("cd", "pushd", "chdir", "set-location", "sl", "push-location");
    private static final Set<String> PUSH = Set.of("pushd", "push-location"), POP = Set.of("popd", "pop-location");
    private static final Set<String> BEFORE_COMMAND = Set.of("{", "then", "do", "else", "elif", "if", "while", "until", "!", "builtin", "command", "time");

    // What only shows a file or a list of files: after a cd into a story's state folder these change nothing there.
    private static final Set<String> READERS = Set.of("cat", "head", "tail", "ls", "wc");

    // The folder each shell of a line is in: a cd in a subshell, in a pipe or in the background leaves the others where they are.
    static final class Shells {
        private record State(Path cd, Path list, Path old, List<Path> pushed, int cases) {}

        private final Guard g;
        private final boolean visits; // false: only to see where the line goes, before it is judged
        private final List<State> outer = new ArrayList<>();
        private Path list, old; // where the shell was when the list of commands it is in began (a && b &), and before its last cd
        private List<Path> pushed = new ArrayList<>();
        private int cases; // the case ... esac open in this shell
        private int pattern = -1; // the brackets open in a pattern of the case; -1 outside one. Its ) ends no subshell.

        Shells(Guard g, boolean visits) {
            this.g = g;
            this.visits = visits;
            list = old = g.folders.cd();
        }

        // The signs between two commands, and the words before them
        void between(String signs, List<String> before) {
            int first = 0;
            while (first < before.size() && ShellRules.KEYWORDS.contains(before.get(first))) first++;
            String word = first < before.size() ? before.get(first) : "";
            if (word.equals("case")) {
                cases++;
                pattern = 0;
            } else if (word.equals("esac") && cases > 0) {
                cases--;
                pattern = -1;
            }
            boolean leads = !before.isEmpty() && before.get(before.size() - 1).equals("in"); // case x in (a) echo;;
            for (int i = 0; i < signs.length(); i++) {
                char c = signs.charAt(i);
                boolean single = (i == 0 || "&|".indexOf(signs.charAt(i - 1)) < 0) && (i + 1 == signs.length() || signs.charAt(i + 1) != '&');
                if (cases > 0 && c == ';' && i > 0 && signs.charAt(i - 1) == ';' || cases > 0 && c == '&' && i > 0 && signs.charAt(i - 1) == ';') {
                    pattern = 0;
                    leads = true;
                }
                if (pattern >= 0 && (c == '(' || c == ')')) {
                    if (c == '(' && !leads) pattern++;
                    else if (c == ')') pattern--;
                    leads = false;
                } else if (c == '(') {
                    outer.add(new State(g.folders.cd(), list, old, new ArrayList<>(pushed), cases));
                    list = g.folders.cd();
                    cases = 0;
                } else if (c == ')' && !outer.isEmpty()) {
                    State s = outer.remove(outer.size() - 1);
                    g.folders.returnTo(s.cd());
                    list = s.list();
                    old = s.old();
                    pushed = s.pushed();
                    cases = s.cases();
                } else if (c == '&' && single) {
                    g.folders.returnTo(list);
                } else if (c == ';' || c == '\n') {
                    list = g.folders.cd();
                }
            }
        }
    }

    // One | before or after command n: it runs in a shell of its own
    static boolean piped(List<String> between, int n) {
        return PIPE.matcher(between.get(n)).find() || between.get(n + 1).matches("\\|(?!\\|)(?s:.*)");
    }

    private static final java.util.regex.Pattern PIPE = java.util.regex.Pattern.compile("(?<!\\|)\\|&?\\n*$");

    void follow(List<String> words, Shells shells, boolean piped) {
        if (piped || words.isEmpty()) return;
        Path from = g.folders.cd();
        int i = index(words);
        String name = i < 0 ? words.get(0) : ShellRules.baseName(words.get(i));
        if (back(words)) {
            g.folders.returnTo(shells.old);
        } else if (name.equals("dirs") && words.contains("-c")) {
            shells.pushed.clear();
            return;
        } else if (POP.contains(name)) {
            if (shells.pushed.isEmpty()) return;
            int entry = entry(words, i, shells.pushed.size());
            if (entry > shells.pushed.size()) return;
            Path to = shells.pushed.remove(shells.pushed.size() - Math.max(1, entry));
            if (entry > 0) return; // another folder than the first leaves the list, and the shell stays
            g.folders.returnTo(to);
        } else if (PUSH.contains(name) && i + 2 == words.size() && words.get(i + 1).matches("[+-]\\d{1,6}")) { // the list turns until that folder is the first
            int entry = entry(words, i, shells.pushed.size());
            if (entry > shells.pushed.size() || entry == 0) return;
            List<Path> all = new ArrayList<>(shells.pushed);
            all.add(from);
            java.util.Collections.rotate(all, entry);
            g.folders.returnTo(all.remove(all.size() - 1));
            shells.pushed = all;
        } else if (PUSH.contains(name) && words.contains("-n")) {
            Path to = target(words);
            if (to != null) shells.pushed.add(to);
            return;
        } else if (PUSH.contains(name) && i + 1 == words.size()) { // the last two folders change places
            if (shells.pushed.isEmpty()) return;
            g.folders.returnTo(shells.pushed.set(shells.pushed.size() - 1, from));
        } else {
            Path to = target(words);
            if (to == null) return;
            if (PUSH.contains(name)) shells.pushed.add(from);
            if (shells.visits) g.folders.enter(to);
            else g.folders.returnTo(to);
        }
        shells.old = from;
    }

    // The folder of the list (0 is where the shell is) that popd or pushd names: +N counts from there, -N from the other end, -n
    // leaves the first
    private static int entry(List<String> words, int i, int last) {
        String arg = words.stream().skip(Math.max(0, i) + 1).filter(w -> w.matches("[+-]\\d{1,6}")).findFirst().orElse("");
        if (arg.isEmpty()) return words.contains("-n") ? 1 : 0;
        int n = Integer.parseInt(arg.substring(1));
        return arg.startsWith("+") ? n : n > last ? last + 1 : last - n;
    }

    private static int index(List<String> words) {
        int i = 0;
        while (i < words.size() && BEFORE_COMMAND.contains(words.get(i))) i++;
        return i < words.size() && CD.contains(ShellRules.baseName(words.get(i))) ? i : -1;
    }

    private static boolean back(List<String> words) {
        int i = index(words);
        return i >= 0 && i + 1 < words.size() && words.get(i + 1).equals("-");
    }

    // The folder cd names, as written; null where this is no cd, or the folder is in a variable or a command's output. The
    // current folder ($(pwd), `pwd`), the repository's root ($(git rev-parse --show-toplevel)) and a new temp folder
    // ($(mktemp -d)) at its start are read as the folder they name: cd "$(pwd)/.agent" is cd .agent.
    private String arg(List<String> words) {
        int i = index(words);
        if (i < 0) return null;
        String arg = null;
        for (int k = i + 1; k < words.size() && arg == null; k++) {
            if (!words.get(k).startsWith("-") && !words.get(k).equalsIgnoreCase("/d")) arg = words.get(k);
        }
        if (arg == null) arg = "~";
        arg = known(arg);
        return arg.contains("$") || arg.contains("`") ? null : arg;
    }

    private static final java.util.regex.Pattern HERE = java.util.regex.Pattern.compile("^(?:\\$\\(pwd(?: -[LP])?\\)|`pwd(?: -[LP])?`|(\\$\\(git rev-parse --show-toplevel\\))"
            + "|(\\$\\(mktemp(?: -d| -q| -t| -dq| -qd| --directory| --tmpdir)*\\)))(.*)$", java.util.regex.Pattern.DOTALL);

    private String known(String arg) {
        java.util.regex.Matcher m = HERE.matcher(arg.replace('\uE000', '$'));
        if (!m.matches() || !m.group(3).isEmpty() && "/\\".indexOf(m.group(3).charAt(0)) < 0) return arg;
        Path folder = m.group(1) != null ? g.root : m.group(2) != null ? Path.of(System.getProperty("java.io.tmpdir"), "tmp.new-folder") : g.folders.base();
        return folder.toString().replace('\\', '/') + m.group(3);
    }

    Path target(List<String> words) {
        String arg = arg(words);
        if (arg == null) return null;
        try {
            String folder = ShellRules.expandHome(arg);
            Path written = g.folders.asWritten(folder).normalize(), reached = g.folders.resolve(folder).normalize();
            // bash's cd goes by the words: cd LINK/.. stays here. With -P, or where the words name no folder, it goes where the link leads.
            return words.contains("-P") || !java.nio.file.Files.isDirectory(written) && java.nio.file.Files.isDirectory(reached) ? reached : written;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // True where command n is the first of the line, the line goes on after it with one command at least, and each is a plain
    // reader with no redirect, no variable and no command's output in its words. The first: a function or an alias made
    // earlier on the line could carry a reader's name (cat() { ...; }; cd ... && cat). The readers are still checked by
    // every other rule, from the new folder.
    static boolean readsOnly(List<List<String>> commands, int n) {
        if (n != 0 || commands.size() < 2) return false;
        for (List<String> words : commands.subList(n + 1, commands.size())) {
            if (words.isEmpty() || !READERS.contains(words.get(0))) return false;
            for (String w : words) if (w.contains(">") || w.contains("<") || w.contains("$") || w.contains("`")) return false;
        }
        return true;
    }

    Decision check(ShellCommand c, boolean onlyReadsFollow) {
        if (!CD.contains(c.name())) return null;
        Path to = target(c.words());
        String arg = arg(c.words());
        // No path is made of a name with a NUL, nor on Windows of one with a line break: what such a folder holds is not known, so the guard fails closed.
        if (to == null && arg != null) return Decision.deny("`" + sdlc.util.SafeOut.oneLine(arg) + "` is no folder name this system takes, so the guard cannot tell"
                + " whether it holds guardrail or state files. Run commands from the repository root and name the file's full path.");
        List<String> readings = new ArrayList<>();
        if (to != null && to.startsWith(g.root)) readings.add(sdlc.util.Fs.relative(g.root, to));
        for (String a : c.args()) if (!a.startsWith("-")) readings.addAll(g.files.otherReadings(a));
        if (readings.isEmpty()) return Decision.allow();
        Locks.Snapshot locks = Locks.current(g.root);
        for (String rel : readings) {
            if (rel.isEmpty() || rel.startsWith("..")) continue;
            // a story's own folder below .sdlc may be entered to read there: the agent reads its sources and tasks this way
            if (onlyReadsFollow && c.name().equals("cd") && rel.matches("\\.sdlc/[A-Za-z0-9._-]+(/sources)?")) continue;
            if (rel.equals(".git") || rel.startsWith(".git/") || g.files.isProtected(rel, locks)
                    || g.cfg.list("paths.protected").stream().anyMatch(glob -> Glob.normalize(glob).startsWith(rel + "/"))) {
                return Decision.deny("`" + sdlc.util.SafeOut.oneLine(rel) + "` holds guardrail or state files and is not a working folder. Run commands from the repository root and name the file's full path.");
            }
        }
        return Decision.allow();
    }
}
