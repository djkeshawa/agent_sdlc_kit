package sdlc.guard;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import sdlc.util.Glob;

final class CdRules {
    private static final Set<String> CD = Set.of("cd", "pushd", "chdir", "set-location", "sl");
    private static final Set<String> BEFORE_COMMAND = Set.of("{", "then", "do", "else", "elif", "if", "while", "until", "!", "builtin", "command", "time");

    private final Guard g;

    CdRules(Guard g) {
        this.g = g;
    }

    // cd, pushd and popd as the shell follows them: cd - goes back to where the last cd of the line left (OLDPWD), pushd keeps the
    // folder it leaves and popd goes back to it. Where the folder is one from before the line (cd - first, popd with nothing kept,
    // pushd +N), the guard does not follow, and check asks.
    void follow(List<String> words, Path lineStart) {
        Path to = destination(words);
        int i = index(words);
        if (to == null || to == UNKNOWN || i < 0) return;
        String name = ShellRules.baseName(words.get(i));
        if (name.equals("popd")) {
            g.folders.stack().pop();
        } else if (name.equals("pushd")) {
            if (operands(words, i).isEmpty()) g.folders.stack().pop();
            g.folders.stack().push(g.folders.base());
        }
        g.folders.change(to);
    }

    // compared by reference: a folder of the line the guard does not know
    private static final Path UNKNOWN = Path.of("unknown folder");

    // Where a cd, pushd or popd goes; UNKNOWN: a folder from before the line; null: none (no such command, or cd $X, which the
    // rules for filled-in words read).
    private Path destination(List<String> words) {
        int i = index(words);
        if (i < 0) return null;
        String name = ShellRules.baseName(words.get(i));
        List<String> ops = operands(words, i);
        boolean stackOption = words.subList(i + 1, words.size()).stream().anyMatch(w -> w.matches("^[+-][0-9]+$") || w.equals("-n"));
        if (name.equals("popd")) {
            if (stackOption || !ops.isEmpty()) return UNKNOWN;
            Path kept = g.folders.stack().peek();
            return kept == null ? UNKNOWN : kept;
        }
        if (name.equals("pushd") && stackOption) return UNKNOWN;
        if (name.equals("pushd") && ops.isEmpty()) {
            Path kept = g.folders.stack().peek();
            return kept == null ? UNKNOWN : kept;
        }
        if (!ops.isEmpty() && ops.get(0).equals("-")) return g.folders.previous() == null ? UNKNOWN : g.folders.previous();
        return target(words);
    }

    private static List<String> operands(List<String> words, int i) {
        List<String> out = new ArrayList<>();
        for (int k = i + 1; k < words.size(); k++) {
            String w = words.get(k);
            if (w.equals("-") || !w.startsWith("-") && !w.startsWith("+") && !w.equalsIgnoreCase("/d")) out.add(w);
        }
        return out;
    }

    private static int index(List<String> words) {
        int i = 0;
        while (i < words.size() && BEFORE_COMMAND.contains(words.get(i))) i++;
        if (i >= words.size()) return -1;
        String name = ShellRules.baseName(words.get(i));
        return CD.contains(name) || name.equals("popd") ? i : -1;
    }

    Path target(List<String> words) {
        int i = index(words);
        if (i < 0) return null;
        String arg = null;
        for (int k = i + 1; k < words.size() && arg == null; k++) {
            if (!words.get(k).startsWith("-") && !words.get(k).equalsIgnoreCase("/d")) arg = words.get(k);
        }
        if (arg == null) arg = "~";
        if (arg.contains("$") || arg.contains("`")) return null;
        try {
            Path p = Path.of(ShellRules.expandHome(arg).replace('\\', '/'));
            return (p.isAbsolute() ? p : g.folders.base().resolve(p)).normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    Decision check(ShellCommand c) {
        if (!CD.contains(c.name()) && !c.name().equals("popd")) return null;
        Path to = destination(c.words());
        if (to == UNKNOWN) {
            return Decision.ask("`" + sdlc.util.SafeOut.oneLine(String.join(" ", c.words())) + "` goes back to a folder from before this command line, which the guard "
                    + "does not know, so it cannot tell what the names after it mean. Use cd with the folder's path.");
        }
        List<String> readings = new ArrayList<>();
        if (to != null && to.startsWith(g.root)) readings.add(g.root.relativize(to).toString().replace('\\', '/'));
        for (String a : c.args()) if (!a.startsWith("-")) readings.addAll(g.files.otherReadings(a));
        for (String rel : readings) {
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
