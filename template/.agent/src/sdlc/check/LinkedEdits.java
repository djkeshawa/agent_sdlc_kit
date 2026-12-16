package sdlc.check;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.check.Isolation.Edit;

/** Look for a changed declaration and a call in another edit of the same file.
 * This is a bounded lexical hint for choosing a trial, never a dependency proof. */
final class LinkedEdits {
    private LinkedEdits() {}

    static final int WINDOW = 8;
    private static final int LIMIT = 4;
    private static final String NAME = "[a-zA-Z_$][a-zA-Z0-9_$]{0,63}";
    private static final Pattern JAVA = Pattern.compile(
            "\\b(?:static|public|protected|private)\\s+(?:(?:static|final|synchronized)\\s+){0,3}(?!record\\b)[\\w.$\\[\\]]++(?:<[^;{}()]{1,128}>)?\\s+(" + NAME + ")\\s*\\(");
    private static final Pattern JS = Pattern.compile("\\bfunction\\s+(" + NAME + ")\\s*\\(");
    private static final Pattern ARROW = Pattern.compile(
            "\\b(?:const|let|var)\\s+(" + NAME + ")\\s*=\\s*(?:async\\s+)?(?:\\([^()]{0,512}\\)|" + NAME + ")\\s*=>");
    private static final Pattern CALL = Pattern.compile("(?<![\\w$])(" + NAME + ")\\s*\\(");

    record Pair(Edit left, Edit right, String name) {
        // The gap, including every unselected edit and line ending, stays exactly
        // as in the candidate. Edit.restore checks the entire file before writing.
        Edit together() {
            String gap = left.candidate().substring(left.to(), right.from());
            return new Edit(left.path(), left.candidate(), left.from(), right.to(),
                    left.original() + gap + right.original(), left.location() + " + " + right.location() + " (" + name + ")");
        }
    }

    private record Site(Set<String> declarations, Set<String> calls) {
        static Site read(String code, boolean java) {
            Set<String> names = new LinkedHashSet<>(), calls = new HashSet<>();
            var declaration = (java ? JAVA : JS).matcher(code);
            while (declaration.find()) names.add(declaration.group(1));
            if (!java) {
                var arrow = ARROW.matcher(code);
                while (arrow.find()) names.add(arrow.group(1));
            }
            var call = CALL.matcher(code);
            while (call.find()) calls.add(call.group(1));
            calls.removeAll(names);
            return new Site(names, calls);
        }

        // A pair cannot restore a declaration and two different caller
        // edits. Avoid spending the bounded trial budget on a partial group.
        String oneCaller(List<Site> sites, int caller) {
            String match = null;
            for (String name : declarations) {
                for (int i = 0; i < sites.size(); i++) {
                    if (!sites.get(i).calls.contains(name)) continue;
                    if (i != caller) return null;
                    if (match == null) match = name;
                }
            }
            return match;
        }
    }

    static List<Pair> find(List<Edit> edits, String code, boolean java) {
        if (code == null || edits.size() < 2) return List.of();
        List<Site> sites = edits.stream().map(e -> Site.read(code.substring(e.from(), e.to()), java)).toList();
        List<Pair> pairs = new ArrayList<>();
        for (int i = 0; i < sites.size(); i++) {
            for (int j = i + 1; j < sites.size(); j++) {
                String name = sites.get(i).oneCaller(sites, j);
                if (name == null) name = sites.get(j).oneCaller(sites, i);
                if (name != null) pairs.add(new Pair(edits.get(i), edits.get(j), name));
            }
        }
        return pairs;
    }

    static List<Edit> select(List<Pair> pairs, List<Edit> sample, List<Edit> pending, int repeats, PrintStream out) {
        out.println("Linked review (advisory) | Results apply to both edits together only. Individual findings stay unchanged.");
        if (repeats < 2) {
            out.println("Linked review skipped | Need at least two runs.");
            return List.of();
        }
        List<Edit> trials = new ArrayList<>();
        for (Pair pair : pairs) {
            boolean left = pending.contains(pair.left()), right = pending.contains(pair.right());
            if (!left && !right) continue;
            if (!left && sample.contains(pair.left()) || !right && sample.contains(pair.right())) continue;
            trials.add(pair.together());
            if (trials.size() == LIMIT) break;
        }
        if (trials.isEmpty()) out.println("Linked review | No eligible declaration and call among the first eight edits per file.");
        return trials;
    }
}
