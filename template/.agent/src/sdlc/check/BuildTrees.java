package sdlc.check;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.check.MandateVerdict.Entry;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.UsageException;
import sdlc.util.Proc;

/** One view of the two Git trees for a build-file check. No checkout data survives the check. */
final class BuildTrees {
    final Change change;
    final Tree base, head;
    final Set<String> changed = new HashSet<>();
    final Map<String, List<String>> moved;

    BuildTrees(Change change, Set<String> inspect) {
        this.change = change;
        base = new Tree(change.base, inspect);
        head = new Tree(change.head, inspect);
        for (Change.File file : change.files) changed.add(file.path());
        moved = moved();
    }

    // A link of the repository: the path it leads to in the repository, read as the system reads it (null where it leads to nothing this check can
    // place); its target as written; why the commit does not hold its target for sure, else null; and the paths of the links followed when it is
    // read to the end.
    record Link(String path, String target, String written, String unread, List<String> way) {}

    // Not UTF-8: git's bytes decoded, with a byte that is not UTF-8 read as this character, so that two names can read the same.
    static final char NOT_UTF8 = '�';

    // Preserve Git order for build discovery. A sorted index is only needed for link walks.
    static final class Tree {
        final String id;
        final List<Link> links;
        final Map<String, Link> byPath = new HashMap<>();
        final Map<String, String> modes = new LinkedHashMap<>();
        private final Map<String, Entry> inspected = new HashMap<>();
        private NavigableMap<String, String> sorted;
        private List<String> files;

        Tree(String id, Set<String> inspect) {
            this.id = id;
            links = readLinks(inspect);
        }

        // Keep full object IDs only for the paths the caller requested. Ambiguous names need the exact Git query.
        Entry inspected(String path) {
            if (path.startsWith(":") || path.indexOf(NOT_UTF8) >= 0) return MandateVerdict.entryAt(id, path);
            return inspected.get(path);
        }

        // The mode of what a path leads to through the links of the tree, or null where it leaves the repository or names nothing.
        String mode(String path) {
            String real = resolve(path);
            if (real == null) return null;
            if (real.isEmpty()) return "040000";
            return modes.get(real);
        }

        // Only a walk below a changed link needs prefix ranges in lexicographic order.
        NavigableMap<String, String> sorted() {
            if (sorted == null) sorted = new TreeMap<>(modes);
            return sorted;
        }

        // The paths of the tree that are not folders: its files and its links.
        List<String> files() {
            if (files == null) {
                files = new ArrayList<>();
                for (Map.Entry<String, String> e : modes.entrySet()) if (!e.getValue().equals("040000") && !e.getValue().equals("160000")) files.add(e.getKey());
            }
            return files;
        }

        boolean file(String path) {
            return regular(mode(path));
        }

        boolean folder(String path) {
            return "040000".equals(mode(path));
        }

        // Only regular files have text. Several names may reach the same file through links.
        private String object(String path) {
            String real = resolve(path);
            return real != null && regular(modes.get(real)) ? id + ":" + real : null;
        }

        String text(String path) {
            String object = object(path);
            return object == null ? null : blob(object);
        }

        static String blob(String object) {
            Proc p = Proc.run(Ctx.root, "git", "cat-file", "-p", object);
            return p.ok() ? p.out() : null;
        }

        Map<String, String> texts(List<String> paths) {
            if (paths.isEmpty()) return Map.of();
            Map<String, String> objects = new LinkedHashMap<>();
            for (String path : paths) {
                String object = object(path);
                if (object != null) objects.put(path, object);
            }
            Map<String, String> blobs = Git.blobs(objects.values()).texts();
            // A path can contain a newline, or the combined contents can exceed the output limit.
            objects.replaceAll((path, object) -> blobs.containsKey(object) ? blobs.get(object) : blob(object));
            return objects;
        }

        // The files of the tree that hold a word, among the paths of a pattern, and the links of the tree with such a name.
        List<String> holding(Pattern name, List<String> words, String... pathspecs) {
            Set<String> out = new LinkedHashSet<>();
            for (String path : grep(name, words, pathspecs)) if (name.matcher(path).matches()) out.add(path);
            for (Link l : links) if (name.matcher(l.path()).matches()) out.add(l.path());
            return List.copyOf(out);
        }

        List<String> grep(Pattern name, List<String> words, String... pathspecs) {
            Matcher candidate = name.matcher("");
            if (modes.keySet().stream().noneMatch(p -> candidate.reset(p).matches())) return List.of();
            List<String> cmd = new ArrayList<>(List.of("git", "grep", "-l", "-z", "-F"));
            for (String w : words) cmd.addAll(List.of("-e", w));
            cmd.add(id);
            cmd.add("--");
            cmd.addAll(List.of(pathspecs));
            Proc grep = Proc.run(Ctx.root, cmd.toArray(new String[0]));
            if (!grep.ok() && grep.code() != 1) throw new UsageException("git grep failed: " + grep.err().strip());
            List<String> out = new ArrayList<>();
            String prefix = id + ":";
            for (String hit : grep.out().split("\0")) if (hit.startsWith(prefix)) out.add(hit.substring(prefix.length()));
            return out;
        }

        // No link can have children in the tree. Look up the path and its parents instead of scanning all links.
        String resolve(String path) {
            return resolve(path, null);
        }

        private String resolve(String path, List<String> through) {
            if (byPath.isEmpty()) return path;
            for (int turn = 0; turn <= TURNS; turn++) {
                Link at = byPath.get(path);
                for (int end = path.lastIndexOf('/'); at == null && end > 0; end = path.lastIndexOf('/', end - 1)) {
                    at = byPath.get(path.substring(0, end));
                }
                if (at == null) return path;
                if (through != null) through.add(at.path());
                if (at.target() == null) return null;
                String rest = path.substring(at.path().length());
                path = at.target().isEmpty() && !rest.isEmpty() ? rest.substring(1) : at.target() + rest;
            }
            return null;
        }

        // One listing provides the mode of each entry and the object IDs of all symbolic links.
        private List<Link> readLinks(Set<String> inspect) {
            Proc ls = Proc.run(Ctx.root, "git", "ls-tree", "-r", "-t", "-z", "--full-tree", id);
            if (!ls.ok()) throw new UsageException("git ls-tree failed: " + ls.err().strip());
            List<String> paths = new ArrayList<>(), ids = new ArrayList<>();
            for (String entry : ls.out().split("\0")) {
                int tab = entry.indexOf('\t'), space = entry.indexOf(' ');
                if (tab < 0 || space < 0) continue;
                String path = entry.substring(tab + 1);
                modes.put(path, entry.startsWith("100644 ") ? "100644" : entry.substring(0, space));
                if (inspect.contains(path)) inspected.putIfAbsent(path, Entry.parse(entry, tab));
                if (!entry.startsWith("120000 ")) continue;
                paths.add(path);
                ids.add(entry.substring(entry.lastIndexOf(' ', tab) + 1, tab));
            }
            Map<String, String> blobs = Git.blobs(ids).texts();
            List<String> texts = new ArrayList<>(ids.size());
            for (String object : ids) {
                String text = blobs.get(object);
                if (text == null) {
                    Proc one = Proc.run(Ctx.root, "git", "cat-file", "blob", object);
                    text = one.ok() ? one.out() : "";
                }
                texts.add(text);
            }
            Map<String, String> written = new LinkedHashMap<>();
            for (int i = 0; i < paths.size(); i++) if (paths.get(i).indexOf(NOT_UTF8) < 0) written.put(paths.get(i), texts.get(i));
            List<Link> read = new ArrayList<>();
            for (int i = 0; i < paths.size(); i++) {
                String p = paths.get(i), text = texts.get(i);
                String[] why = new String[1];
                List<String> way = new ArrayList<>();
                boolean named = p.indexOf(NOT_UTF8) < 0 && text.indexOf(NOT_UTF8) < 0;
                String to = named ? leads(p, written, modes, way, why) : null;
                read.add(new Link(p, to, text, !named ? UNREADABLE : why[0] == null ? null : "a link to " + text + ": " + why[0], way));
            }
            for (Link l : read) byPath.put(l.path(), l);
            List<Link> out = new ArrayList<>();
            for (Link l : read) {
                List<String> way = new ArrayList<>(l.way());
                if (l.target() != null) resolve(l.target(), way);
                Link link = new Link(l.path(), l.target(), l.written(), l.unread(), List.copyOf(way));
                out.add(link);
                byPath.put(link.path(), link);
            }
            return List.copyOf(out);
        }
    }

    // How many links a path is followed through before this check gives up on it.
    static final int TURNS = 40;

    private static final String UNREADABLE = "a link whose name or target is not UTF-8: this check cannot tell it from other names, so it cannot read where it leads";

    // Where a link leads in the repository, read as the system reads it: part by part from the link's folder, a part that is a link replaced by
    // where that link leads before the next part is read (so a .. after it goes up from there); its last part may be a link. Null where it leads
    // to nothing this check can place: where why gets the reason, the commit does not hold the target for sure (an absolute target, which the test
    // runs read on their machine; one that climbs above the root; a .. after a part the tree does not hold, which a test run may put in place);
    // else it is empty, does not end within TURNS links or has a .. after a file, and names nothing. through gets the path of each link followed.
    private static String leads(String link, Map<String, String> written, Map<String, String> modes, List<String> through, String[] why) {
        List<String> at = new ArrayList<>();
        Deque<String> parts = new ArrayDeque<>();
        if (!enter(written.get(link), folder(link), at, parts, why)) return null;
        int turns = 0;
        while (!parts.isEmpty()) {
            String part = parts.pop();
            if (part.isEmpty() || part.equals(".")) continue;
            String here = String.join("/", at);
            if (!at.isEmpty() && written.containsKey(here)) {
                if (++turns > TURNS) return null;
                through.add(here);
                parts.push(part);
                at.remove(at.size() - 1);
                if (!enter(written.get(here), String.join("/", at), at, parts, why)) {
                    if (why[0] != null) why[0] = "it leads through the link " + here + " to " + why[0];
                    return null;
                }
            } else if (part.equals("..")) {
                String mode = at.isEmpty() ? null : modes.get(here);
                if (at.isEmpty()) why[0] = "it climbs above the root of the repository, out of the copy the tests run in";
                else if (mode == null || !mode.equals("040000") && !regular(mode)) why[0] = "it has a .. after " + here + ", which the commit does not hold: "
                        + "a test run may put a folder or a link there (node_modules)";
                if (!"040000".equals(mode)) return null;
                at.remove(at.size() - 1);
            } else at.add(part);
        }
        return String.join("/", at);
    }

    // Where a target is read from, and its parts put before those still to be read: from the folder. False where it cannot be placed, with why
    // for an absolute target, one written as a path of Windows, or one that is not UTF-8. A target with a drive letter or a \ is read in one way
    // by Windows (C:/repo/lib is absolute there, and ..\lib goes up) and in another by this check, which reads / as git does: with no reason it
    // would name nothing here, and an unchanged link of that kind would leave the line satisfied, as a run showed.
    private static boolean enter(String text, String from, List<String> at, Deque<String> parts, String[] why) {
        boolean windows = text != null && (text.indexOf('\\') >= 0 || text.matches("(?s)[A-Za-z]:.*"));
        if (text != null && text.startsWith("/")) why[0] = "an absolute target, which the test runs read on their machine, not in the commit";
        else if (windows) why[0] = WINDOWS;
        if (text != null && text.indexOf(NOT_UTF8) >= 0) why[0] = "a target that is not UTF-8";
        if (text == null || text.isEmpty() || text.indexOf(NOT_UTF8) >= 0 || text.startsWith("/") || windows) return false;
        at.clear();
        if (!from.isEmpty()) at.addAll(List.of(from.split("/")));
        String[] mine = text.split("/", -1);
        for (int i = mine.length - 1; i >= 0; i--) parts.push(mine[i]);
        return true;
    }

    private static final String WINDOWS = "a target written as a path of Windows, with a drive letter or a \\, which the test runs read on their machine, "
            + "not in the commit";

    static boolean regular(String mode) {
        return "100644".equals(mode) || "100755".equals(mode);
    }

    // Where a link of a tree leads, read to the end: "=" and a path of the repository, or "?" and the target as written where this check cannot
    // read it. A link whose entry the change leaves as it is but whose place is not the same in the two trees is a link the change changes.
    private static String place(Link l, Tree tree) {
        String to = l.target() == null ? null : tree.resolve(l.target());
        return to == null ? "?" + l.written() : "=" + to;
    }

    // The links whose entries the change leaves as they are while where they lead changes, each with the changed paths on its way in either tree
    // (the links followed, and the folders above them, that the change adds, edits or deletes).
    private Map<String, List<String>> moved() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Link now : head.links) {
            Link was = base.byPath.get(now.path());
            if (was == null || changed.contains(now.path()) || !was.written().equals(now.written()) || place(was, base).equals(place(now, head))) continue;
            Set<String> via = new LinkedHashSet<>();
            for (List<String> way : List.of(was.way(), now.way())) {
                for (String p : way) {
                    for (String up = p; !up.isEmpty(); up = folder(up)) if (changed.contains(up)) via.add(up);
                }
            }
            out.put(now.path(), List.copyOf(via));
        }
        return out;
    }

    static int lineEnd(String text, int i) {
        int end = text.indexOf('\n', i);
        return end < 0 ? text.length() : end;
    }

    // The end of a one-line string that begins at i: after its closing quote, or at the end of its line where it does not close there.
    static int stringEnd(String text, int i) {
        char q = text.charAt(i);
        for (int j = i + 1; j < text.length(); j++) {
            char c = text.charAt(j);
            if (c == '\\') j++;
            else if (c == q) return j + 1;
            else if (c == '\n') return j;
        }
        return text.length();
    }

    static String folder(String path) {
        int at = path.lastIndexOf('/');
        return at < 0 ? "" : path.substring(0, at);
    }

    // A path of the repository with . and .. taken out as text, as Node's path.resolve and Java's URI.normalize do; null where it leaves the repository.
    static String normal(String path) {
        List<String> parts = new ArrayList<>();
        for (String p : path.split("/")) {
            if (p.isEmpty() || p.equals(".")) continue;
            if (!p.equals("..")) parts.add(p);
            else if (parts.isEmpty()) return null;
            else parts.remove(parts.size() - 1);
        }
        return String.join("/", parts);
    }
}
