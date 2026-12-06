package sdlc.check;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;

import sdlc.check.GradleBuilds.Link;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;

// What a build that follows links reads at each name: the names the links of a tree give a changed file, and the files a changed link puts at
// names below it. Read from the trees before and after the change.
final class LinkedNames {
    private LinkedNames() {}

    // How many links deep the names of a path are followed, how many names a path has with its own, and how many entries below a changed link are
    // looked at, before the answer is unknown.
    static final int ROUNDS = 8, NAMES = 256, ENTRIES = 10_000;

    // listed: changed paths that a name of the list reaches, with what the verdict says of them; maybe: changed paths that one may reach; moved:
    // what the verdict says of links the change changes though their own entries stay the same, by whether it is certain; unread: links of a tree
    // this check cannot read, which leave every change unknown.
    record Found(Map<String, String> listed, Map<String, String> maybe, List<String> moved, List<String> unread) {
        // What the verdict says beside the changed files: violations, and doubts.
        List<String> others(boolean certain) {
            List<String> out = new ArrayList<>();
            for (String m : moved) if (m.startsWith("!") == certain) out.add(m.substring(1));
            if (!certain) out.addAll(unread);
            return out;
        }
    }

    // A file a link puts at a name: the part of the name below the link, the file, and the links on the way.
    private record Put(String rest, String file, List<String> links) {}

    // How a name is reached: the links on the way, and whether one of them leads below the folder a test run starts in, so that it may not be.
    private record Via(List<String> links, boolean may) {}

    private record Names(Map<String, Via> vias, boolean bounded) {}

    // The files a changed link puts at names below it, and why that may not be all of them (null where it is).
    private record Walk(List<Put> put, String stop) {}

    private static final class Side {
        final String tree;
        final List<Link> all;
        final Map<String, Link> links = new LinkedHashMap<>();
        private NavigableMap<String, String> modes;

        Side(String tree) {
            this.tree = tree;
            all = GradleBuilds.links(tree);
            for (Link l : all) links.put(l.path(), l);
        }

        // Every entry of the tree, folders too, with its mode.
        NavigableMap<String, String> modes() {
            if (modes != null) return modes;
            Proc ls = Proc.run(Ctx.root, "git", "ls-tree", "-r", "-t", "-z", "--full-tree", tree);
            if (!ls.ok()) throw new UsageException("git ls-tree failed: " + ls.err().strip());
            modes = new TreeMap<>();
            for (String entry : ls.out().split("\0")) {
                int tab = entry.indexOf('\t'), space = entry.indexOf(' ');
                if (tab > 0 && space > 0) modes.put(entry.substring(tab + 1), entry.substring(0, space));
            }
            return modes;
        }
    }

    // listed: whether a name is one of the list; folder: the folder of the list a name is the place of, or null.
    static Found of(Change change, Predicate<String> listed, Function<String, String> folder) {
        Map<String, String> hits = new LinkedHashMap<>(), maybe = new LinkedHashMap<>();
        Side base = new Side(change.base), head = new Side(change.head);
        List<String> moved = new ArrayList<>(), unread = new ArrayList<>();
        if (base.links.isEmpty() && head.links.isEmpty()) return new Found(hits, maybe, moved, unread);
        for (Change.File f : change.files) {
            String[] said = judge(f.path(), f.status(), base, head, listed, folder);
            if (said[0] != null) hits.put(f.path(), said[0]);
            else if (said[1] != null) maybe.put(f.path(), said[1]);
        }
        for (Map.Entry<String, List<String>> e : GradleBuilds.moved(change, base.all, head.all).entrySet()) {
            String[] said = judge(e.getKey(), "M", base, head, listed, folder);
            String why = said[0] != null ? said[0] : said[1];
            if (why == null) continue;
            String how = e.getValue().isEmpty() ? "" : " through " + String.join(", ", e.getValue());
            moved.add((said[0] != null ? "!" : "?") + why.substring(0, why.length() - 1) + "; the change moves where it leads" + how + ")");
        }
        Set<String> changed = new HashSet<>();
        for (Change.File f : change.files) changed.add(f.path());
        Set<String> seen = new HashSet<>();
        for (Side s : List.of(base, head)) {
            for (Link l : s.all) if (l.unread() != null && !changed.contains(l.path()) && seen.add(l.path() + "\n" + l.unread())) unread.add(l.path() + " (" + l.unread() + ")");
        }
        return new Found(hits, maybe, moved, unread);
    }

    // What the verdict says of a changed path, or of a link the change changes: [certain, doubt], null where it says nothing.
    private static String[] judge(String p, String status, Side base, Side head, Predicate<String> listed, Function<String, String> folder) {
        String why = null, unread = null;
        for (Side s : List.of(base, head)) {
            if (s == base && status.equals("A") || s == head && status.equals("D")) continue;
            Names names = names(p, s);
            Link link = s.links.get(p);
            Function<String, String> place = link == null ? n -> null : folder;
            why = named(p, names, listed, place, s, false);
            Walk walk = why == null && link != null && link.target() != null ? walk(s, link.target()) : null;
            if (walk != null) why = placed(p, walk.put(), names, listed, s, false);
            if (why != null) break;
            String doubt = named(p, names, listed, place, s, true);
            if (doubt == null && walk != null) doubt = placed(p, walk.put(), names, listed, s, true);
            if (doubt == null && names.bounded()) doubt = p + " (read under more names through links than this check follows, " + ROUNDS + " links deep or " + NAMES
                    + " names: one of them may be a name of the list)";
            if (doubt == null && link != null && link.target() == null) doubt = p + " (" + (link.unread() != null ? link.unread() : "a link to " + link.written()
                    + ": this check cannot read where it leads on the machine that runs the tests") + ")";
            if (doubt == null && walk != null && walk.stop() != null) doubt = p + " (a link that " + walk.stop() + ")";
            if (unread == null) unread = doubt;
        }
        return new String[] {why, why == null ? unread : null};
    }

    // The names a path has where the links of a tree are followed back, link after link up to ROUNDS deep: a link L that leads to D gives D/x the
    // name L/x; a link L to /proc/self/cwd/D may give it, and gives F/D/x the name L/x for every folder F, as a name it may have.
    private static Names names(String path, Side s) {
        Map<String, Via> vias = new LinkedHashMap<>();
        vias.put(path, new Via(List.of(), false));
        List<String> frontier = List.of(path);
        for (int depth = 1; !frontier.isEmpty(); depth++) {
            List<String> next = new ArrayList<>();
            for (String n : frontier) {
                for (Link l : s.all) {
                    for (String rest : rests(n, l)) {
                        String m = l.path() + rest;
                        if (vias.containsKey(m)) continue;
                        if (depth > ROUNDS || vias.size() >= NAMES) return new Names(vias, true);
                        List<String> chain = new ArrayList<>(vias.get(n).links());
                        chain.add(l.path());
                        vias.put(m, new Via(chain, vias.get(n).may() || l.below() != null));
                        next.add(m);
                    }
                }
            }
            frontier = next;
        }
        return new Names(vias, false);
    }

    // What follows the link's path in each name the link gives n ("" where it names n itself).
    private static List<String> rests(String n, Link l) {
        String t = l.target();
        if (t != null) return t.isEmpty() ? List.of("/" + n) : n.equals(t) ? List.of("") : n.startsWith(t + "/") ? List.of(n.substring(t.length())) : List.of();
        if (l.below() == null) return List.of();
        List<String> out = new ArrayList<>();
        String b = l.below();
        for (int i = 0; ; i = n.indexOf('/', i) + 1) {
            String tail = n.substring(i);
            if (b.isEmpty()) out.add("/" + tail);
            else if (tail.equals(b)) out.add("");
            else if (tail.startsWith(b + "/")) out.add(tail.substring(b.length()));
            if (n.indexOf('/', i) < 0) return out;
        }
    }

    // A name of the list the path is read under, or, for a changed link, a folder of the list it is in the place of; may: only names it may have.
    private static String named(String path, Names names, Predicate<String> listed, Function<String, String> place, Side s, boolean may) {
        for (Map.Entry<String, Via> e : names.vias().entrySet()) {
            if (e.getValue().may() == may && !e.getKey().equals(path) && listed.test(e.getKey()))
                return path + " (" + (may ? "may be read" : "read") + " as " + e.getKey() + through(e.getValue().links()) + doubt(e.getValue(), s) + ")";
        }
        for (Map.Entry<String, Via> e : names.vias().entrySet()) {
            String name = place.apply(e.getKey());
            if (name != null && e.getValue().may() == may) return path + " (a link " + (may ? "that may be " : "") + "in the place of the folder " + name
                    + (e.getKey().equals(path) ? "" : ", read as " + e.getKey() + through(e.getValue().links())) + doubt(e.getValue(), s) + ")";
        }
        return null;
    }

    // A changed link that puts a file at a name of the list; may: at a name it may have.
    private static String placed(String path, List<Put> put, Names names, Predicate<String> listed, Side s, boolean may) {
        for (Put x : put) {
            for (Map.Entry<String, Via> e : names.vias().entrySet()) {
                String at = e.getKey() + x.rest();
                if (e.getValue().may() != may || !listed.test(at)) continue;
                List<String> via = new ArrayList<>(e.getValue().links());
                via.addAll(x.links());
                return path + " (a link: it " + (may ? "may put " : "puts ") + x.file() + " at " + at + (via.isEmpty() ? "" : "," + through(via)) + doubt(e.getValue(), s) + ")";
            }
        }
        return null;
    }

    private static String doubt(Via via, Side s) {
        if (!via.may()) return "";
        for (String l : via.links()) {
            Link link = s.links.get(l);
            if (link != null && link.below() != null) return ": " + l + " leads to " + link.written() + ", below the folder a test run starts in, which this check cannot tell";
        }
        return "";
    }

    // The files at the names below a changed link that leads to target, link after link up to ROUNDS deep and ENTRIES entries looked at.
    private static Walk walk(Side s, String target) {
        List<Put> put = new ArrayList<>();
        String[] stop = new String[1];
        walk(s, "", target, null, List.of(), 0, put, new int[1], stop);
        return new Walk(put, stop[0]);
    }

    // True where the bound was reached. A target that holds nothing puts no file; one this check cannot read is said in stop.
    private static boolean walk(Side s, String at, String target, Link by, List<String> links, int depth, List<Put> out, int[] seen, String[] stop) {
        String real = target == null ? null : GradleBuilds.resolve(target, s.all);
        if (real == null) {
            if (stop[0] == null) stop[0] = by == null ? "leads to " + target + " through a link that this check cannot read on the machine that runs the tests"
                    : "puts files at names below it through the link " + by.path() + ", which leads to " + by.written() + ": this check cannot read where that leads "
                            + "on the machine that runs the tests";
            return false;
        }
        String mode = real.isEmpty() ? "040000" : s.modes().get(real);
        if (mode == null) return false;
        if (!mode.equals("040000")) {
            if (file(mode)) out.add(new Put(at, real, links));
            return bound(++seen[0] > ENTRIES, stop);
        }
        String from = real.isEmpty() ? "" : real + "/";
        for (Map.Entry<String, String> e : s.modes().tailMap(from, true).entrySet()) {
            if (!e.getKey().startsWith(from)) break;
            if (bound(++seen[0] > ENTRIES, stop)) return true;
            String rest = at + "/" + e.getKey().substring(from.length());
            Link inner = e.getValue().equals("120000") ? s.links.get(e.getKey()) : null;
            if (inner != null) {
                if (bound(depth == ROUNDS, stop)) return true;
                List<String> more = new ArrayList<>(links);
                more.add(inner.path());
                if (walk(s, rest, inner.target(), inner, more, depth + 1, out, seen, stop)) return true;
            } else if (file(e.getValue())) out.add(new Put(rest, e.getKey(), links));
        }
        return false;
    }

    private static boolean bound(boolean reached, String[] stop) {
        if (reached) stop[0] = "puts more files at names below it than this check follows, " + ROUNDS + " links deep or " + ENTRIES
                + " entries: one of them may be at a name of the list";
        return reached;
    }

    private static boolean file(String mode) {
        return mode.equals("100644") || mode.equals("100755");
    }

    private static String through(List<String> links) {
        return links.isEmpty() ? "" : " through the link" + (links.size() == 1 ? " " : "s ") + String.join(", ", links);
    }
}
