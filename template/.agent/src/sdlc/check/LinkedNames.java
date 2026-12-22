package sdlc.check;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import sdlc.check.BuildTrees.Link;
import sdlc.check.BuildTrees.Tree;

// What a build that follows links reads at each name: the names the links of a tree give a changed file, and the files a changed link puts at
// names below it. Read from the trees before and after the change.
final class LinkedNames {
    // How many links deep the names of a path are followed, how many names a path has with its own, and how many entries below a changed link are
    // looked at, before the answer is unknown.
    static final int ROUNDS = 8, NAMES = 256, ENTRIES = 10_000;

    // How many links a line of the verdict names before it says how many more there are.
    static final int SHOWN = 5;

    static final String WHY_LINKS = "a test run follows a link to its real path and through folders that the run itself puts in place (node_modules), which "
            + "this check does not read";

    // listed: changed paths that a name of the list reaches, with what the verdict says of them; maybe: changed paths that one may reach;
    // violated and unknown: what the verdict says beside the changed files (links the change moves, other changed links, links of a tree whose
    // targets the commit does not hold for sure).
    record Found(Map<String, String> listed, Map<String, String> maybe, List<String> violated, List<String> unknown) {
        List<String> others(boolean certain) {
            return certain ? violated : unknown;
        }
    }

    // Search one side of one change. The first certain name wins over any doubt on either side.
    private record Said(boolean certain, String text) {}

    private final String path;
    private final Tree tree;
    private final Predicate<String> listed;
    private final Map<String, List<String>> vias = new LinkedHashMap<>();
    private final List<String> links = new ArrayList<>();
    private int seen;
    private String hit, stop;

    private LinkedNames(String path, Tree tree, Predicate<String> listed) {
        this.path = path;
        this.tree = tree;
        this.listed = listed;
    }

    // listed: whether a name is one of the list; folder: the folder of the list a name is the place of, or null.
    static Found of(BuildTrees trees, Predicate<String> listed, Function<String, String> folder) {
        Map<String, String> hits = new LinkedHashMap<>(), maybe = new LinkedHashMap<>();
        Tree base = trees.base, head = trees.head;
        List<String> violated = new ArrayList<>(), unknown = new ArrayList<>(), other = new ArrayList<>();
        if (base.links.isEmpty() && head.links.isEmpty()) return new Found(hits, maybe, violated, unknown);
        for (Change.File f : trees.change.files) {
            String p = f.path();
            Said said = judge(p, f.status(), base, head, listed, folder);
            if (said != null) (said.certain ? hits : maybe).put(p, said.text);
            else if (base.byPath.containsKey(p) || head.byPath.containsKey(p)) other.add(p);
        }
        trees.moved.forEach((p, via) -> {
            Said said = judge(p, "M", base, head, listed, folder);
            String how = via.isEmpty() ? "" : " through " + String.join(", ", via);
            if (said == null) other.add(p + " (moved" + how + ")");
            else (said.certain ? violated : unknown).add(said.text.substring(0, said.text.length() - 1) + "; the change moves where it leads" + how + ")");
        });
        if (!other.isEmpty()) unknown.add("links the change adds, edits, deletes or moves: " + Check.shortList(other, SHOWN) + " (" + WHY_LINKS + ")");
        Map<String, String> unread = new LinkedHashMap<>();
        for (Tree s : List.of(base, head)) {
            for (Link l : s.links) if (l.unread() != null && !trees.changed.contains(l.path())) unread.putIfAbsent(l.path(), l.path() + " (" + l.unread() + ")");
        }
        List<String> lines = new ArrayList<>(unread.values());
        unknown.addAll(lines.subList(0, Math.min(SHOWN, lines.size())));
        int more = lines.size() - SHOWN;
        if (more > 0) unknown.add("and " + more + " more " + (more == 1 ? "link whose target" : "links whose targets") + " the commit does not hold for sure");
        return new Found(hits, maybe, violated, unknown);
    }

    private static Said judge(String p, String status, Tree base, Tree head, Predicate<String> listed, Function<String, String> folder) {
        Said doubt = null;
        for (Tree s : List.of(base, head)) {
            if (s.links.isEmpty() || s == base && status.equals("A") || s == head && status.equals("D")) continue;
            LinkedNames search = new LinkedNames(p, s, listed);
            boolean bounded = search.names();
            Link link = s.byPath.get(p);
            if (search.hit == null && link != null) {
                search.hit = search.inPlace(folder);
                if (search.hit == null && link.target() != null) search.walk("", link.target(), null);
            }
            if (search.hit != null) return new Said(true, search.hit);
            if (doubt != null) continue;
            if (bounded) doubt = new Said(false, p + " (read under more names through links than this check follows, " + ROUNDS + " links deep or " + NAMES
                    + " names: one of them may be a name of the list)");
            else if (link != null && link.target() == null) doubt = new Said(false, p + " (" + (link.unread() != null ? link.unread() : "a link to " + link.written()
                    + ": this check cannot read where it leads on the machine that runs the tests") + ")");
            else if (search.stop != null) doubt = new Said(false, p + " (a link that " + search.stop + ")");
        }
        return doubt;
    }

    // Try names in breadth-first order, returning true only on exhaustion of a bound. A link L to D gives D/x the name L/x.
    private boolean names() {
        vias.put(path, List.of());
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(path);
        List<Integer> matches = new ArrayList<>();
        while (!pending.isEmpty()) {
            String n = pending.remove();
            List<String> via = vias.get(n);
            // A link may point at the name or any parent, including the root. The first matching chain in Git order wins.
            matches.clear();
            for (String at = n; ; at = BuildTrees.folder(at)) {
                List<Integer> group = tree.byTarget.get(at);
                // Distinct paths to the same target give distinct names. One beyond the limit proves exhaustion even for a self-link.
                if (group != null) matches.addAll(group.size() > NAMES && tree.byPath.size() == tree.links.size() ? group.subList(0, NAMES + 1) : group);
                if (at.isEmpty()) break;
            }
            matches.sort(null);
            for (int i : matches) {
                Link l = tree.links.get(i);
                String m = l.path() + (l.target().isEmpty() ? "/" + n : n.substring(l.target().length()));
                if (vias.containsKey(m)) continue;
                if (via.size() == ROUNDS || vias.size() >= NAMES) return true;
                List<String> chain = new ArrayList<>(via);
                chain.add(l.path());
                if (listed.test(m)) {
                    hit = path + " (read as " + m + through(chain) + ")";
                    return false;
                }
                vias.put(m, chain);
                pending.add(m);
            }
        }
        return false;
    }

    // A link itself may stand in for a folder of the list.
    private String inPlace(Function<String, String> place) {
        for (Map.Entry<String, List<String>> e : vias.entrySet()) {
            String name = place.apply(e.getKey());
            if (name != null) return path + " (a link in the place of the folder " + name + (e.getKey().equals(path) ? "" : ", read as " + e.getKey() + through(e.getValue())) + ")";
        }
        return null;
    }

    // Test each file as the walk reaches it, preserving both tree order and the order of the names of the link.
    private boolean placed(String rest, String file) {
        for (Map.Entry<String, List<String>> e : vias.entrySet()) {
            String at = e.getKey() + rest;
            if (!listed.test(at)) continue;
            List<String> via = new ArrayList<>(e.getValue());
            via.addAll(links);
            hit = path + " (a link: it puts " + file + " at " + at + (via.isEmpty() ? "" : "," + through(via)) + ")";
            return true;
        }
        return false;
    }

    // Stop on a hit or a bound. Keep the first unreadable target in case the walk finds neither.
    private boolean walk(String at, String target, Link by) {
        String real = tree.resolve(target);
        if (real == null) {
            if (stop == null) stop = by == null ? "leads to " + target + " through a link that this check cannot read on the machine that runs the tests"
                    : "puts files at names below it through the link " + by.path() + ", which leads to " + by.written() + ": this check cannot read where that leads "
                            + "on the machine that runs the tests";
            return false;
        }
        String mode = real.isEmpty() ? "040000" : tree.modes.get(real);
        if (mode == null) return false;
        if (!mode.equals("040000")) {
            if (Change.regular(mode) && placed(at, real)) return true;
            return bound(++seen > ENTRIES);
        }
        String from = real.isEmpty() ? "" : real + "/";
        for (Map.Entry<String, String> e : tree.sorted().tailMap(from, true).entrySet()) {
            if (!e.getKey().startsWith(from)) break;
            if (bound(++seen > ENTRIES)) return true;
            String rest = at + "/" + e.getKey().substring(from.length());
            Link inner = e.getValue().equals("120000") ? tree.byPath.get(e.getKey()) : null;
            if (inner != null) {
                if (bound(links.size() == ROUNDS)) return true;
                links.add(inner.path());
                if (walk(rest, inner.target(), inner)) return true;
                links.remove(links.size() - 1);
            } else if (Change.regular(e.getValue()) && placed(rest, e.getKey())) return true;
        }
        return false;
    }

    private boolean bound(boolean reached) {
        if (reached) stop = "puts more files at names below it than this check follows, " + ROUNDS + " links deep or " + ENTRIES
                + " entries: one of them may be at a name of the list";
        return reached;
    }

    private static String through(List<String> links) {
        return links.isEmpty() ? "" : " through the link" + (links.size() == 1 ? " " : "s ") + String.join(", ", links);
    }
}
