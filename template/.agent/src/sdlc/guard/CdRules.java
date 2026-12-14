package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import sdlc.util.Glob;

final class CdRules {
    private static final Set<String> CD = Set.of("cd", "pushd", "chdir", "set-location", "sl");
    private static final Set<String> BEFORE_COMMAND = Set.of("{", "then", "do", "else", "elif", "if", "while", "until", "!", "builtin", "command", "time");

    // What only shows a file or a list of files: after a cd into a story's state folder these change nothing there.
    private static final Set<String> READERS = Set.of("cat", "head", "tail", "ls", "wc");

    private final Guard g;
    // Set by ShellRules for the command it checks: every command after it on the line only reads (see readsOnly).
    boolean onlyReadsFollow;

    CdRules(Guard g) {
        this.g = g;
    }

    void follow(List<String> words, Path lineStart) {
        if (back(words)) {
            g.folders.returnTo(lineStart);
            return;
        }
        Path to = target(words);
        if (to != null) g.folders.enter(to);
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
            Path p = Path.of(ShellRules.expandHome(arg).replace('\\', '/'));
            return (p.isAbsolute() ? p : g.folders.base().resolve(p)).normalize();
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

    Decision check(ShellCommand c) {
        if (!CD.contains(c.name())) return null;
        Path to = target(c.words());
        String arg = arg(c.words());
        // No path is made of a name with a NUL, nor on Windows of one with a line break: what such a folder holds is not known, so the guard fails closed.
        if (to == null && arg != null) return Decision.deny("`" + sdlc.util.SafeOut.oneLine(arg) + "` is no folder name this system takes, so the guard cannot tell"
                + " whether it holds guardrail or state files. Run commands from the repository root and name the file's full path.");
        List<String> readings = new ArrayList<>();
        if (to != null && to.startsWith(g.root)) readings.add(g.root.relativize(to).toString().replace('\\', '/'));
        for (String a : c.args()) if (!a.startsWith("-")) readings.addAll(g.files.otherReadings(a));
        for (String rel : readings) {
            // a story's own folder below .sdlc may be entered to read there: the agent reads its sources and tasks this way
            if (onlyReadsFollow && c.name().equals("cd") && rel.matches("\\.sdlc/[A-Za-z0-9._-]+(/sources)?")) continue;
            if (guardFolder(rel)) return Decision.deny("`" + sdlc.util.SafeOut.oneLine(rel) + "` holds guardrail or state files and is not a working folder. Run commands from the repository root and name the file's full path.");
        }
        return Decision.allow();
    }

    private boolean guardFolder(String rel) {
        if (rel.isEmpty() || rel.startsWith("..")) return false;
        if (rel.equals(".git") || rel.startsWith(".git/") || g.files.isProtected(rel)) return true;
        return g.cfg.list("paths.protected").stream().anyMatch(glob -> Glob.normalize(glob).startsWith(rel + "/"));
    }
}
