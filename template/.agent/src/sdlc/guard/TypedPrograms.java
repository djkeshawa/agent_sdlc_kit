package sdlc.guard;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.util.ShellScript;
import sdlc.util.ShellScript.Typed;
import sdlc.util.ShellWords;

// The programs a line types into python3 and node: python3 - <<'EOF'. Only without the workflow, only where a POSIX shell reads the whole line, and only
// where nothing in the line before a program could change what python3 is, where it runs or what it is given. TypedCode reads the program itself.
// A program that may run without a question is no command text any more, and a copy of it is kept.
final class TypedPrograms {
    // What the line does before a program: nothing that makes a file, something that may, or something that may change what the program is or where it runs
    private enum Before { MAKES_NOTHING, MAY_MAKE, MAY_CHANGE }

    private record Program(String text, boolean js, boolean alone, boolean quiet) {}

    private static final char MARK = '\uE100'; // stands in the line for the end word of a program, one letter for each
    private static final int MOST = 200;
    private static final Pattern RUNS = Pattern.compile("[ \\t]*(?:(python3)([ \\t]+-I)?|node)[ \\t]+-[ \\t]*");
    private static final Pattern BEFORE = Pattern.compile("(?s)(?:.*(?:;|\\n|&&|\\|\\|))?[ \\t]*");
    private static final Pattern AFTER = Pattern.compile("(?:[ \\t]*(?:[12]?>>?[ \\t]*[A-Za-z0-9_./-]+|2>&1))*[ \\t]*(?=$|[;\\n]|&&|\\|)");
    private static final Pattern PLAIN = Pattern.compile("[A-Za-z0-9_./@+-]+"), SIGNS = Pattern.compile("(?:[;\\n]|&&|\\|\\|?)?\\s*");
    private static final Pattern SETS = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)=.*", Pattern.DOTALL);
    private static final Pattern MATTERS = Pattern.compile(".*PATH|HOME|ENV|IFS|(?:PYTHON|NODE|LD_|DYLD_|BASH|ZSH|SSL|OPENSSL|LC_|PROMPT|PS|SHELL|POSIX|GLIBC|MALLOC).*|LANG.*|ZDOTDIR");
    // Words of the shell that may change what a later word means, or that run a part of the line more than once or not at all
    private static final Set<String> CHANGES = Set.of((". [[ (( alias autoload bg bind bindkey break builtin caller case command compgen complete compopt continue coproc declare dirs disable disown do done "
            + "elif else emulate enable esac eval exec exit export fc fg fi float for foreach function functions getopts hash history if integer jobs let local logout mapfile noglob "
            + "popd pushd read readarray readonly repeat return select setopt shift shopt source suspend then time trap typeset ulimit umask unalias unfunction unhash unset "
            + "unsetopt until wait while zmodload zstyle { } !").split(" "));
    private static final Set<String> LINKS = Set.of("ln", "link", "mv", "rsync", "tar", "bsdtar", "unzip", "7z", "cpio", "pax", "patch");
    private static final Set<String> GIT_LINKS_NOTHING = Set.of("add", "commit", "status", "diff", "log", "show", "branch", "fetch", "push", "ls-files", "grep", "rev-parse", "blame", "tag", "config");
    private static final Set<String> ONLY_SHOWS = Set.of("cd", "set", "pwd", "ls", "cat", "head", "tail", "grep", "rg", "wc", "echo", "mkdir");
    private static final Pattern MAKES = Pattern.compile(">(?!>?[ \\t]*[A-Za-z0-9_./-]*(?<!\\.(?:py|so|pyc|pyd))(?=[ \\t]*(?:[\\n;|&<]|$)))(?!&1)"); // > x.py, > "$f"

    private final Guard g;
    private final Map<Integer, Program> marked = new java.util.TreeMap<>();
    private final Map<String, Boolean> judged = new IdentityHashMap<>(); // by the text of the program itself, not by what it says
    private final Set<String> wrote = new HashSet<>();

    TypedPrograms(Guard g) {
        this.g = g;
    }

    void forget() {
        marked.clear();
        judged.clear();
        wrote.clear();
    }

    boolean wrote(String rel) {
        return wrote.contains(rel);
    }

    /** The line with a mark for each program that may be read as one. */
    String marked(ShellScript script) {
        String line = script.line();
        if (g.cfg.workflow() || script.typed().isEmpty() || script.unsure() || java.io.File.separatorChar != '/' || line.chars().anyMatch(c -> c >= MARK && c <= MARK + MOST)) return line;
        StringBuilder out = new StringBuilder(line);
        for (int k = Math.min(MOST, script.typed().size()) - 1; k >= 0; k--) { // from the last on, so that the places before it stay
            Typed t = script.typed().get(k);
            Matcher runs = RUNS.matcher(line.substring(t.command(), t.sign()));
            String before = line.substring(0, t.command());
            if (!runs.matches() || !BEFORE.matcher(before).matches() || !AFTER.matcher(line).region(t.after(), line.length()).lookingAt()) continue;
            Before does = does(before);
            if (does == Before.MAY_CHANGE) continue;
            marked.put(k, new Program(t.text(), runs.group(1) == null, runs.group(2) != null, does == Before.MAKES_NOTHING));
            out.replace(t.sign(), t.after(), "<<'" + (char) (MARK + k) + "'");
        }
        return out.toString();
    }

    private static Before does(String before) {
        List<String> signs = new ArrayList<>();
        List<List<String>> commands = ShellWords.commands(before + "x", false, true, signs); // x: the program itself
        boolean quiet = !MAKES.matcher(before).find(), first = true;
        for (int n = 0; n < commands.size(); n++) {
            List<String> c = commands.get(n);
            String name = c.isEmpty() ? "" : c.get(0);
            if (n > 0 && !SIGNS.matcher(signs.get(n)).matches()) return Before.MAY_CHANGE;
            if (n == commands.size() - 1) break;
            Matcher sets = SETS.matcher(name);
            if (sets.matches() ? c.size() > 1 || MATTERS.matcher(sets.group(1)).matches() : !PLAIN.matcher(name).matches() || CHANGES.contains(name)) return Before.MAY_CHANGE;
            if (links(c)) return Before.MAY_CHANGE; // a name in the program may then be a file somewhere else, and the link is not there yet to look at
            if (name.equals("printf") && c.stream().anyMatch(w -> w.startsWith("-v"))) return Before.MAY_CHANGE;
            if (name.equals("set")) {
                if (!c.subList(1, c.size()).stream().allMatch(w -> w.matches("-[eux]+o?|pipefail"))) return Before.MAY_CHANGE;
                continue;
            }
            if (name.equals("cd")) { // the first command, so that it runs, and not in a pipe, so that the rest of the line is in that folder
                if (!first || c.size() != 2 || !PLAIN.matcher(c.get(1)).matches() || c.get(1).startsWith("-") || signs.get(n + 1).matches("\\|(?!\\|)(?s:.*)")) return Before.MAY_CHANGE;
            }
            first = false;
            quiet &= ONLY_SHOWS.contains(name) || makesNoModule(name, c);
        }
        return quiet ? Before.MAKES_NOTHING : Before.MAY_MAKE;
    }

    // git switch -c NAME, git status, sed -i 's/a/b/' x.js. sed's w makes a file, and its name stands in the words.
    private static boolean makesNoModule(String name, List<String> c) {
        List<String> words = c.subList(1, c.size());
        if (name.equals("sed")) return words.stream().allMatch(w -> !w.startsWith("-") || w.matches("-[iEnre]")) && words.stream().noneMatch(w -> w.matches("(?s).*\\.(?:py|so).*"));
        if (!name.equals("git") || words.isEmpty()) return false;
        boolean branch = words.size() == 3 && (words.get(0).equals("switch") && words.get(1).equals("-c") || words.get(0).equals("checkout") && words.get(1).equals("-b"));
        return branch || words.equals(List.of("status")) || words.equals(List.of("status", "--short")) || words.equals(List.of("branch", "--show-current"));
    }

    // Behind timeout, xargs or find too: any word counts. git brings the links that a commit or a patch holds.
    private static boolean links(List<String> c) {
        List<String> names = c.stream().map(w -> w.substring(w.lastIndexOf('/') + 1)).toList();
        int git = names.indexOf("git");
        boolean branch = c.size() == 4 && (c.get(1).equals("switch") && c.get(2).equals("-c") || c.get(1).equals("checkout") && c.get(2).equals("-b"));
        return names.stream().anyMatch(LINKS::contains) || names.contains("cp") && c.stream().anyMatch(w -> w.matches("-[A-Za-z]*[adPRr].*|--.*"))
                || git >= 0 && !branch && !(git + 1 < c.size() && GIT_LINKS_NOTHING.contains(c.get(git + 1)));
    }

    /** The texts that are read as commands: all but those of the programs that run without a question. */
    List<String> others(List<String> texts) {
        return texts.stream().filter(t -> !judged.getOrDefault(t, false)).toList();
    }

    /** The answer for a command that is one of the marked programs, else null. */
    Decision check(ShellCommand c, RunRules run) {
        if (marked.isEmpty()) return null;
        for (String word : c.args()) {
            Program p = word.length() == 1 ? marked.get(word.charAt(0) - MARK) : null;
            if (p == null) continue;
            String name = p.js() ? "node" : "python3";
            if (!c.cmd().equals(name) || !c.args().subList(0, p.alone() ? 2 : 1).equals(p.alone() ? List.of("-I", "-") : List.of("-"))) return null;
            String why = TypedCode.question(g, p.js(), p.alone(), p.quiet(), p.text(), wrote);
            if (why == null && !g.scratch.typed("typed-" + (word.charAt(0) - MARK + 1) + (p.js() ? ".js" : ".py"), p.text())) why = "is too long to keep a copy of";
            judged.merge(p.text(), why == null, Boolean::logicalAnd);
            return why == null ? Decision.allow() : run.inline(name, ": it " + why);
        }
        return null;
    }
}
