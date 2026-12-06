package sdlc.check;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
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

    // How many links deep the names of a path are followed, and how many names and entries below a link are taken, before the answer is unknown.
    static final int ROUNDS = 8, NAMES = 256, ENTRIES = 10_000;

    // listed: changed paths that a name of the list reaches, with what the verdict says of them; maybe: changed paths past the bound.
    record Found(Map<String, String> listed, Map<String, String> maybe) {}

    // A file a link puts at a name: the part of the name below the link, the file, and the links on the way.
    private record Put(String rest, String file, List<String> links) {}

    private record Names(Map<String, List<String>> chains, boolean bounded) {}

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
        if (base.links.isEmpty() && head.links.isEmpty()) return new Found(hits, maybe);
        for (Change.File f : change.files) {
            String p = f.path(), why = null, unread = null;
            for (Side s : List.of(base, head)) {
                if (s == base && f.status().equals("A") || s == head && f.status().equals("D")) continue;
                Names names = names(p, s);
                why = named(p, names, listed);
                Link link = s.links.get(p);
                boolean far = false;
                if (why == null && link != null) why = inPlace(p, names, folder);
                if (why == null && link != null && link.target() != null) {
                    List<Put> put = new ArrayList<>();
                    far = walk(s, "", link.target(), List.of(), 0, put, new int[1]);
                    why = placed(p, put, names, listed);
                }
                if (why != null) break;
                if (names.bounded()) unread = p + " (read under more names through links than this check follows, " + ROUNDS + " links deep or " + NAMES
                        + " names: one of them may be a name of the list)";
                else if (far) unread = p + " (a link that puts more files at names below it than this check follows, " + ROUNDS + " links deep or " + ENTRIES
                        + " entries: one of them may be at a name of the list)";
            }
            if (why != null) hits.put(p, why);
            else if (unread != null) maybe.put(p, unread);
        }
        return new Found(hits, maybe);
    }

    // The names a path has where the links of a tree are followed back, round by round: a link L that leads to D gives D/x the name L/x.
    private static Names names(String path, Side s) {
        Map<String, List<String>> chains = new LinkedHashMap<>();
        chains.put(path, List.of());
        List<String> frontier = List.of(path);
        for (int round = 0; !frontier.isEmpty(); round++) {
            if (round == ROUNDS || chains.size() > NAMES) return new Names(chains, true);
            List<String> next = new ArrayList<>();
            for (String n : frontier) {
                for (Link l : s.all) {
                    String t = l.target();
                    if (t == null) continue;
                    String rest = t.isEmpty() ? "/" + n : n.equals(t) ? "" : n.startsWith(t + "/") ? n.substring(t.length()) : null;
                    if (rest == null || chains.containsKey(l.path() + rest)) continue;
                    List<String> chain = new ArrayList<>(chains.get(n));
                    chain.add(l.path());
                    chains.put(l.path() + rest, chain);
                    next.add(l.path() + rest);
                }
            }
            frontier = next;
        }
        return new Names(chains, false);
    }

    private static String named(String path, Names names, Predicate<String> listed) {
        for (Map.Entry<String, List<String>> e : names.chains().entrySet()) {
            if (!e.getKey().equals(path) && listed.test(e.getKey())) return path + " (read as " + e.getKey() + through(e.getValue()) + ")";
        }
        return null;
    }

    // A changed link in the place of a folder of the list, wherever it leads.
    private static String inPlace(String path, Names names, Function<String, String> folder) {
        for (Map.Entry<String, List<String>> e : names.chains().entrySet()) {
            String name = folder.apply(e.getKey());
            if (name != null) return path + " (a link in the place of the folder " + name + (e.getKey().equals(path) ? "" : ", read as " + e.getKey() + through(e.getValue())) + ")";
        }
        return null;
    }

    // A changed link that puts a file at a name of the list.
    private static String placed(String path, List<Put> put, Names names, Predicate<String> listed) {
        for (Put x : put) {
            for (Map.Entry<String, List<String>> e : names.chains().entrySet()) {
                String at = e.getKey() + x.rest();
                if (!listed.test(at)) continue;
                List<String> via = new ArrayList<>(e.getValue());
                via.addAll(x.links());
                return path + " (a link: it puts " + x.file() + " at " + at + (via.isEmpty() ? "" : "," + through(via)) + ")";
            }
        }
        return null;
    }

    // The files at the names below a link that leads to target, link after link; true where the bound was reached (seen counts the entries looked
    // at). A target that leaves the repository, does not end or holds nothing puts no file.
    private static boolean walk(Side s, String at, String target, List<String> links, int depth, List<Put> out, int[] seen) {
        String real = GradleBuilds.resolve(target, s.all);
        if (real == null) return false;
        String mode = real.isEmpty() ? "040000" : s.modes().get(real);
        if (mode == null) return false;
        if (!mode.equals("040000")) {
            if (file(mode)) out.add(new Put(at, real, links));
            return ++seen[0] > ENTRIES;
        }
        String from = real.isEmpty() ? "" : real + "/";
        for (Map.Entry<String, String> e : s.modes().tailMap(from, true).entrySet()) {
            if (!e.getKey().startsWith(from)) break;
            if (++seen[0] > ENTRIES) return true;
            String rest = at + "/" + e.getKey().substring(from.length());
            Link inner = e.getValue().equals("120000") ? s.links.get(e.getKey()) : null;
            if (inner != null && inner.target() != null) {
                if (depth == ROUNDS) return true;
                List<String> more = new ArrayList<>(links);
                more.add(inner.path());
                if (walk(s, rest, inner.target(), more, depth + 1, out, seen)) return true;
            } else if (file(e.getValue())) out.add(new Put(rest, e.getKey(), links));
        }
        return false;
    }

    private static boolean file(String mode) {
        return mode.equals("100644") || mode.equals("100755");
    }

    private static String through(List<String> links) {
        return links.isEmpty() ? "" : " through the link" + (links.size() == 1 ? " " : "s ") + String.join(", ", links);
    }
}
