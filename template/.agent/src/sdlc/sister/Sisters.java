package sdlc.sister;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.guard.FileRules;
import sdlc.sister.Functions.Function;
import sdlc.util.Glob;
import sdlc.workflow.Gates;

// The functions that do a job like the ones a fix changed. Two functions are alike as far as they share words that few others use. Of the fix only
// the code before it is compared, as a sister with the same mistake looks like that.
final class Sisters {
    // like: the changed function it resembles. cured: it already uses a name that the fix brought in.
    record Sister(Function function, Function like, double score, boolean cured) {}

    // added: the words that the fix brought in.
    record Changed(Function before, Set<String> added) {}

    private static final double SAME_NAME = 0.25;
    private static final int FEW = 8;
    private static final Pattern TEST = Pattern.compile("(^|/)(\\w*tests?|__tests__|specs?|e2e)/|(^|/)test_|_test\\.|[.-](test|spec)\\.|Tests?\\.java$");

    final List<Changed> changed = new ArrayList<>();
    final List<Sister> found = new ArrayList<>();
    final Map<String, Integer> uses = new HashMap<>();
    private final Predicate<String> tests = Glob.matching(Ctx.cfg.list("paths.test")).or(p -> TEST.matcher(p).find());
    private final FileRules rules = Gates.guard(null).files;
    private final Set<String> own = new HashSet<>();
    private int functions;

    private Sisters() {}

    // files: the paths of the change. The functions of main code that were there before the change and are there after it, with other code.
    static Sisters changedBy(List<String> files, UnaryOperator<String> beforeText, UnaryOperator<String> afterText) {
        Sisters s = new Sisters();
        for (String path : files) {
            if (!s.mainCode(path)) continue;
            String before = beforeText.apply(path), after = afterText.apply(path);
            if (before == null || after == null) continue;
            List<Function> now = Functions.of(path, after);
            for (Function f : Functions.of(path, before)) now.stream().filter(g -> g.name().equals(f.name())).min(Comparator.comparingInt(g -> Math.abs(g.line() - f.line()))).ifPresent(g -> {
                if (!g.lines().equals(f.lines())) s.add(f, g);
            });
        }
        return s;
    }

    // Code that the kit reads and that is no test. .agent/ is the kit itself, installed in the project. A file the guard keeps from agents is not
    // read, and so not named.
    private boolean mainCode(String path) {
        return Functions.reads(path) && !path.startsWith(".agent/") && !tests.test(path) && !rules.isSecret(path);
    }

    private void add(Function f, Function now) {
        Set<String> added = new HashSet<>(now.words());
        added.removeAll(f.words());
        changed.add(new Changed(f, added));
        own.add(key(now));
    }

    private static String key(Function f) {
        return f.path() + "\0" + f.name() + "\0" + f.line();
    }

    // Every other function of main code in this tree (an empty name: the index), the most alike first.
    Sisters lookIn(String tree) {
        List<Function> all = new ArrayList<>();
        List<String> files = (tree.isEmpty() ? Git.names("ls-files", "-z") : Git.names("ls-tree", "-r", "--name-only", "-z", tree)).stream().filter(this::mainCode).toList();
        Git.readFiles(Ctx.root, tree, files, (path, text) -> {
            if (text != null) all.addAll(Functions.of(path, text));
        });
        functions = all.size();
        Map<String, Integer> names = new HashMap<>();
        for (Function f : all) {
            names.merge(f.name(), 1, Integer::sum);
            for (String w : f.words()) uses.merge(w, 1, Integer::sum);
        }
        for (Function f : all) {
            if (own.contains(key(f))) continue;
            Sister best = null;
            for (Changed c : changed) {
                double score = alike(c, f) + (f.name().equals(c.before.name()) && names.get(f.name()) <= FEW ? SAME_NAME : 0);
                if (best == null || score > best.score) best = new Sister(f, c.before, score, c.added.stream().anyMatch(w -> f.words().contains(w) && uses.get(w) <= Math.max(FEW, functions / 20)));
            }
            if (best != null) found.add(best);
        }
        found.sort(Comparator.comparingDouble((Sister s) -> -s.score));
        return this;
    }

    private double alike(Changed c, Function f) {
        double both = 0, a = 0, b = 0;
        for (String w : c.before.words()) {
            double rare = rare(w) * rare(w);
            a += rare;
            if (f.words().contains(w)) both += rare;
        }
        for (String w : f.words()) b += rare(w) * rare(w);
        return a == 0 || b == 0 ? 0 : both / Math.sqrt(a * b);
    }

    private double rare(String word) {
        return Math.log(1 + (double) functions / uses.getOrDefault(word, 1));
    }
}
