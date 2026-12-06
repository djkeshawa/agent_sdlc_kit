package sdlc.check;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.check.GradleBuilds.Link;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;

// Files that a file of the list names, which the test run reads with it: the files a Vitest or Vite configuration reads (what it imports, what
// it extends, the configurations it names as projects, in turn) and the setup files these name with setupFiles or globalSetup, and the parent
// and module POMs a pom.xml names under another name, parent after parent, and the POM and other files a .mvn/maven.config names. Read from the trees before and after the change; a named file is also
// read under the names links give it, as LinkedNames reads a name of the list.
final class NamedFiles {
    private NamedFiles() {}

    // How many POMs of other names deep a pom.xml's parents and modules are followed.
    static final int PARENTS = 16;
    // How many files deep a Vitest configuration's imports, extends and projects are followed.
    static final int REACH = 16;

    private static final Pattern CONFIG = Pattern.compile("(?:.*/)?(?:vite\\.config\\.[^/]+|vitest\\.config\\.[^/]+|vitest\\.(?:workspace|projects)\\.[^/]+)");
    private static final Pattern WORKSPACE = Pattern.compile("(?:.*/)?vitest\\.(?:workspace|projects)\\.[^/]+");
    private static final Pattern SCRIPT = Pattern.compile(".*\\.(?:[cm]?[jt]sx?|json)");
    private static final Pattern POM = Pattern.compile("(?:.*/)?pom\\.xml");
    private static final Pattern MAVEN_CONFIG = Pattern.compile("(?:.*/)?\\.mvn/maven\\.config");
    private static final Pattern UNSURE = Pattern.compile(".*[\"'`$\\\\].*");
    private static final Set<String> NOT_F = Set.of("-fae", "-ff", "-fn", "-fos");
    private static final Set<String> NO_PATH = Set.of("-P", "--activate-profiles", "-T", "--threads", "-pl", "--projects", "-rf", "--resume-from", "-b", "--builder");
    private static final List<String> FILE_OPTIONS = List.of("-gs", "-gt", "-s", "-t");
    private static final List<String> KEYS = List.of("setupFiles", "globalSetup");
    private static final Pattern WORD = Pattern.compile("(?<![\\w$])(setupFiles|globalSetup)(?![\\w$])");
    private static final Pattern ROOT = Pattern.compile("(?<![\\w$])root(?![\\w$])");
    private static final Pattern PROJECTS = Pattern.compile("(?<![\\w$])(?:projects|workspace)(?![\\w$])");
    private static final Pattern EXTENDS = Pattern.compile("(?<![\\w$])extends(?![\\w$])");
    // Vite's resolve.extensions, which it tries for a name that is not a file.
    private static final List<String> EXTENSIONS = List.of(".mjs", ".js", ".mts", ".ts", ".jsx", ".tsx", ".json");
    private static final Pattern CALL = Pattern.compile("(?:new\\s+)?[\\w$]+(?:\\s*\\.\\s*[\\w$]+)*\\s*\\([\\w$.\\s(),\u0001]*\\)");
    private static final Set<String> HERE = Set.of("__dirname", "import.meta.dirname", "process.cwd()");
    private static final Set<String> BEFORE_REGEX = Set.of("return", "typeof", "case", "do", "else", "in", "of", "new", "delete", "void", "throw", "instanceof", "yield", "await");

    // A value this check cannot read in a file Vitest reads as configuration; it may name any file of the change.
    private record Unread(String config, String key) {}

    private static final class Found {
        final Map<String, String> named = new LinkedHashMap<>(), hidden = new LinkedHashMap<>();
        final List<Unread> unread = new ArrayList<>();
        String deep, doubt;
    }

    // listed: changed paths that a file of the list names; maybe: changed paths it may name; violated: links the change moves that put a named
    // file somewhere else, as LinkedNames says them; unknown: the values of Vitest configurations this check cannot read, each said once, as any
    // changed file may be one they name. What LinkedNames doubts of links (a changed link, a link whose target the commit does not hold for sure,
    // more names than it follows) does not hang on the names, so the call of LinkedNames for the names of the list says it, once.
    static LinkedNames.Found of(Change change) {
        Found found = new Found();
        for (String tree : List.of(change.base, change.head)) {
            Tree t = new Tree(tree);
            vitest(t, found);
            maven(t, found);
        }
        Map<String, String> hits = new LinkedHashMap<>(), maybe = new LinkedHashMap<>();
        List<String> violated = new ArrayList<>();
        if (found.named.isEmpty() && found.hidden.isEmpty() && found.unread.isEmpty() && found.deep == null && found.doubt == null) return new LinkedNames.Found(hits, maybe, violated, List.of());
        LinkedNames.Found linked = found.named.isEmpty() ? new LinkedNames.Found(Map.of(), Map.of(), List.of(), List.of())
                : LinkedNames.of(change, found.named::containsKey, n -> null);
        for (String m : linked.violated()) violated.add(why(m, found.named));
        for (Change.File f : change.files) {
            String p = f.path();
            if (found.named.containsKey(p)) hits.put(p, p + " (" + found.named.get(p) + ")");
            else if (linked.listed().containsKey(p)) hits.put(p, why(linked.listed().get(p), found.named));
            else if (found.hidden.containsKey(p)) maybe.put(p, p + " (" + found.hidden.get(p) + ")");
            else if (found.deep != null) maybe.put(p, p + " (" + found.deep + ": this check does not read past that, and one it does not read may name this file)");
            else if (found.doubt != null) maybe.put(p, p + " (" + found.doubt + ": it may name this file)");
        }
        Set<String> unread = new LinkedHashSet<>();
        for (Unread u : found.unread) unread.add(unread(u.config(), u.key()));
        return new LinkedNames.Found(hits, maybe, violated, List.copyOf(unread));
    }

    // The line of obligation 2 for a value of a Vitest configuration that this check cannot read.
    static String unread(String config, String key) {
        return config + " (this check cannot read its " + key + ", which may name any file of the change)";
    }

    // What LinkedNames says of a changed file, and why the name it is read under counts.
    private static String why(String said, Map<String, String> named) {
        for (Map.Entry<String, String> e : named.entrySet()) {
            String n = e.getKey();
            if (said.contains(" " + n + " ") || said.contains(" " + n + ")") || said.contains(" " + n + ",") || said.contains(" " + n + ":") || said.contains(" " + n + ";"))
                return said + ": " + n + " is " + e.getValue();
        }
        return said;
    }

    // A tree: its links, and its entries with their modes, read once and only where needed.
    private static final class Tree {
        final String id;
        final List<Link> links;
        private Map<String, String> modes;
        private List<String> files;

        Tree(String id) {
            this.id = id;
            links = GradleBuilds.links(id);
        }

        // The mode of what a path leads to through the links of the tree, or null where it leaves the repository or names nothing.
        String mode(String path) {
            String real = GradleBuilds.resolve(path, links);
            if (real == null) return null;
            if (real.isEmpty()) return "040000";
            return modes().get(real);
        }

        private Map<String, String> modes() {
            if (modes == null) {
                Proc ls = Proc.run(Ctx.root, "git", "ls-tree", "-r", "-t", "-z", "--full-tree", id);
                if (!ls.ok()) throw new UsageException("git ls-tree failed: " + ls.err().strip());
                modes = new LinkedHashMap<>();
                for (String entry : ls.out().split("\0")) {
                    int tab = entry.indexOf('\t'), space = entry.indexOf(' ');
                    if (tab > 0 && space > 0) modes.put(entry.substring(tab + 1), entry.substring(0, space));
                }
            }
            return modes;
        }

        // The paths of the tree that are not folders: its files and its links.
        List<String> files() {
            if (files == null) {
                files = new ArrayList<>();
                for (Map.Entry<String, String> e : modes().entrySet()) if (!e.getValue().equals("040000") && !e.getValue().equals("160000")) files.add(e.getKey());
            }
            return files;
        }

        boolean file(String path) {
            String m = mode(path);
            return m != null && (m.equals("100644") || m.equals("100755"));
        }

        boolean folder(String path) {
            return "040000".equals(mode(path));
        }

        // The text of the file a path leads to, or null.
        String text(String path) {
            if (!file(path)) return null;
            Proc p = Proc.run(Ctx.root, "git", "cat-file", "-p", id + ":" + GradleBuilds.resolve(path, links));
            return p.ok() ? p.out() : null;
        }

        // The texts of the files paths lead to, read with one git cat-file --batch by its byte counts; a path past a place where that reading does
        // not hold is read alone.
        Map<String, String> texts(List<String> paths) {
            Map<String, String> out = new HashMap<>();
            List<String> real = new ArrayList<>(), asked = new ArrayList<>();
            for (String p : paths) {
                if (!file(p)) continue;
                String r = GradleBuilds.resolve(p, links);
                if (r.indexOf('\n') >= 0) out.put(p, text(p));
                else {
                    asked.add(p);
                    real.add(id + ":" + r);
                }
            }
            if (asked.isEmpty()) return out;
            Proc batch = Proc.runWithInput(Ctx.root, String.join("\n", real) + "\n", 120, "git", "cat-file", "--batch");
            byte[] all = batch.ok() && batch.out().indexOf('�') < 0 ? batch.out().getBytes(StandardCharsets.UTF_8) : new byte[0];
            int at = 0;
            for (String p : asked) {
                int end = at;
                while (end < all.length && all[end] != '\n') end++;
                String[] head = end < all.length ? new String(all, at, end - at, StandardCharsets.UTF_8).split(" ") : new String[0];
                int size = head.length == 3 && head[1].equals("blob") && head[2].matches("[0-9]{1,9}") ? Integer.parseInt(head[2]) : -1;
                if (size >= 0 && end + 1 + size < all.length) {
                    out.put(p, new String(all, end + 1, size, StandardCharsets.UTF_8));
                    at = end + 2 + size;
                } else {
                    at = all.length;
                    out.put(p, text(p));
                }
            }
            return out;
        }

        // The files of the tree that hold a word, among the paths of a pattern, and the links of the tree with such a name.
        List<String> holding(Pattern name, List<String> words, String... pathspecs) {
            List<String> cmd = new ArrayList<>(List.of("git", "grep", "-l", "-z", "-F"));
            for (String w : words) cmd.addAll(List.of("-e", w));
            cmd.add(id);
            cmd.add("--");
            cmd.addAll(List.of(pathspecs));
            Proc grep = Proc.run(Ctx.root, cmd.toArray(new String[0]));
            if (!grep.ok() && grep.code() != 1) throw new UsageException("git grep failed: " + grep.err().strip());
            Set<String> out = new LinkedHashSet<>();
            for (String hit : grep.out().split("\0")) if (hit.startsWith(id + ":") && name.matcher(hit.substring(id.length() + 1)).matches()) out.add(hit.substring(id.length() + 1));
            for (Link l : links) if (name.matcher(l.path()).matches()) out.add(l.path());
            return List.copyOf(out);
        }
    }

    // A file Vitest reads as configuration: one of the list, or one that a configuration names as a project (each read from its own folder), or a
    // module, a file that a configuration imports or extends (whose paths may be read from its own folder or from the folders of the
    // configurations that reach it: from: those folders).
    private static final class Node {
        final String path, top;
        final boolean config;
        final int depth;
        final Set<String> from = new LinkedHashSet<>();
        Js js;
        Bases bases;
        boolean sure;
        String why;

        Node(String path, boolean config, String top, int depth) {
            this.path = path;
            this.config = config;
            this.top = top;
            this.depth = depth;
        }
    }

    // A file a node reaches: as a configuration or as a module, read from the folder base; sure where the node reads it from one folder only.
    private record Edge(String path, boolean config, boolean sure, String why, String base) {}

    // The folders a node reads its paths from: first, those of its root where it gives one, else its own; also, its own where it gives a root;
    // all, these and the folders its roots are read from.
    private record Bases(List<String> first, List<String> also, List<String> all) {}

    // Vitest reads a configuration of the list, the files it imports and extends, and the configurations its projects name, in turn; each reads
    // setupFiles and globalSetup from its project's folder (its root): the configuration's folder, or the folder its root key names. Node and
    // Maven join a path to a folder as text and take out . and .. so; the file at the path is then read through the links of the system.
    private static void vitest(Tree t, Found found) {
        List<String> tops = t.holding(CONFIG, List.of(""), "*vite.config.*", "*vitest.config.*", "*vitest.workspace.*", "*vitest.projects.*");
        if (tops.isEmpty()) return;
        Map<String, String> read = t.texts(tops);
        Map<String, Node> nodes = new LinkedHashMap<>();
        Deque<Node> todo = new ArrayDeque<>();
        Set<Node> queued = new HashSet<>();
        for (String top : tops) {
            Node n = new Node(top, true, top, 0);
            n.js = Js.scan(read.get(top) == null ? "" : read.get(top));
            nodes.put("c" + top, n);
            todo.add(n);
            queued.add(n);
        }
        List<Unread> none = new ArrayList<>();
        while (!todo.isEmpty()) {
            Node n = todo.poll();
            queued.remove(n);
            if (n.js == null) {
                String text = SCRIPT.matcher(n.path).matches() ? t.text(n.path) : null;
                n.js = Js.scan(text == null ? "" : text);
            }
            Bases b = bases(n, none);
            for (Edge e : edges(t, n, b, none)) {
                Node m = nodes.get((e.config() ? "c" : "m") + e.path());
                if (m == null) {
                    if (n.depth + 1 > REACH) {
                        if (found.deep == null) found.deep = n.top + " reaches files by imports, extends and projects more than " + REACH + " deep";
                        continue;
                    }
                    m = new Node(e.path(), e.config(), n.top, n.depth + 1);
                    nodes.put((e.config() ? "c" : "m") + e.path(), m);
                }
                boolean grown = !m.config && m.from.addAll(n.config ? b.all() : n.from);
                if ((m.js == null || grown) && queued.add(m)) todo.add(m);
            }
        }
        Map<Node, List<Edge>> edges = new HashMap<>();
        for (Node n : nodes.values()) {
            n.bases = bases(n, found.unread);
            edges.put(n, edges(t, n, n.bases, found.unread));
        }
        for (Node n : nodes.values()) {
            if (n.depth > 0) continue;
            n.sure = true;
            todo.add(n);
        }
        while (!todo.isEmpty()) {
            Node n = todo.poll();
            for (Edge e : edges.get(n)) {
                Node m = nodes.get((e.config() ? "c" : "m") + e.path());
                if (m == null) continue;
                boolean first = m.why == null && m.depth > 0;
                if (first) m.why = e.why() + (n.sure && e.sure() ? "" : n.sure ? may(e.base()) : ", and this check is not certain that Vitest reads " + n.path);
                if (n.sure && e.sure() && !m.sure) {
                    m.sure = true;
                    m.why = e.why();
                    todo.add(m);
                } else if (first) todo.add(m);
            }
        }
        for (Node n : nodes.values()) {
            if (n.depth > 0 && !CONFIG.matcher(n.path).matches()) (n.sure ? found.named : found.hidden).putIfAbsent(n.path, n.why);
            setup(n, found);
        }
    }

    // The folders of a node, with its roots read; a root it cannot read goes to unread.
    private static Bases bases(Node n, List<Unread> unread) {
        Js js = n.js;
        Set<String> own = new LinkedHashSet<>();
        if (n.config || !n.path.endsWith(".json") || n.from.isEmpty()) own.add(GradleBuilds.folder(n.path));
        if (!n.config) own.addAll(n.from);
        boolean set = KEYS.stream().anyMatch(k -> !js.keys(key(k), true).isEmpty()) || !js.keys(PROJECTS, true).isEmpty() || !js.keys(EXTENDS, false).isEmpty();
        Set<String> roots = new LinkedHashSet<>(), all = new LinkedHashSet<>(own);
        for (int at : set ? js.keys(ROOT, false) : List.<Integer>of()) {
            List<String> rs = js.value(at);
            for (String r : rs == null ? List.<String>of() : rs) {
                for (String o : own) {
                    String b = r.startsWith("/") ? null : normal(join(o, r));
                    if (b == null) rs = null;
                    else {
                        roots.add(b);
                        all.add(b);
                    }
                }
            }
            if (rs == null) {
                unread.add(new Unread(n.path, "root"));
                break;
            }
        }
        return roots.isEmpty() ? new Bases(List.copyOf(own), List.of(), List.copyOf(all)) : new Bases(List.copyOf(roots), List.copyOf(own), List.copyOf(all));
    }

    private static Pattern key(String k) {
        return Pattern.compile("(?<![\\w$])" + k + "(?![\\w$])");
    }

    // The paths a path names from a node's folders, each with the folder it is read from: certain where the node is, and its first folders give
    // one path; may otherwise.
    private static void targets(String p, Bases b, boolean sure, Map<String, String> certain, Map<String, String> may) {
        Map<String, String> first = new LinkedHashMap<>();
        for (String f : b.first()) {
            String n = normal(join(f, p));
            if (n != null) first.putIfAbsent(n, f);
        }
        if (sure && first.size() == 1) certain.putAll(first);
        else first.forEach(may::putIfAbsent);
        for (String f : b.also()) {
            String n = normal(join(f, p));
            if (n != null && !certain.containsKey(n)) may.putIfAbsent(n, f);
        }
    }

    // The files a node reads: what it imports, from its own folder; what it extends, and the configurations its projects name, from its folders.
    private static List<Edge> edges(Tree t, Node n, Bases b, List<Unread> unread) {
        List<Edge> out = new ArrayList<>();
        Js js = n.js;
        String home = GradleBuilds.folder(n.path);
        for (String spec : js.imports()) {
            if (spec == null) unread.add(new Unread(n.path, "import"));
            else if (spec.equals(".") || spec.equals("..") || spec.startsWith("./") || spec.startsWith("../")) {
                for (String m : module(t, normal(join(home, spec)))) out.add(new Edge(m, false, true, "a file that " + n.path + " imports", home));
            }
        }
        for (int at : js.keys(EXTENDS, false)) {
            if (js.word(js.next(at), "true") || js.word(js.next(at), "false")) continue;
            List<String> v = js.value(at);
            if (v == null) unread.add(new Unread(n.path, "extends"));
            else for (String s : v) reach(t, s, b, false, "a configuration that " + n.path + " names with extends", out);
        }
        List<List<String>> lists = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        if (WORKSPACE.matcher(n.path).matches()) {
            lists.add(js.entries(n.path.endsWith(".json") ? 0 : js.defaultExport()));
            keys.add("list of projects");
        }
        for (String w : List.of("projects", "workspace")) {
            for (int at : js.keys(key(w), true)) {
                lists.add(js.entries(at));
                keys.add(w);
            }
        }
        for (int i = 0; i < lists.size(); i++) {
            String why = "a configuration that " + n.path + (keys.get(i).equals("list of projects") ? " names as a project" : " names with " + keys.get(i));
            if (lists.get(i) == null) {
                unread.add(new Unread(n.path, keys.get(i)));
                continue;
            }
            for (String s : lists.get(i)) {
                String e = s.startsWith("<rootDir>") ? "." + s.substring(9) : s;
                if (e.startsWith("!")) continue;
                if (e.chars().noneMatch(c -> "*?[]{}()!".indexOf(c) >= 0)) {
                    reach(t, e, b, true, why, out);
                    continue;
                }
                Map<String, String> certain = new LinkedHashMap<>(), may = new LinkedHashMap<>();
                targets(e, b, true, certain, may);
                for (String g : List.copyOf(new LinkedHashSet<>(concat(certain.keySet(), may.keySet())))) {
                    Pattern glob = glob(g);
                    if (glob == null) {
                        unread.add(new Unread(n.path, keys.get(i)));
                        break;
                    }
                    String base = certain.containsKey(g) ? certain.get(g) : may.get(g);
                    for (String f : t.files()) if (glob.matcher(f).matches() && !("/" + f).contains("/node_modules/")) out.add(new Edge(f, true, certain.containsKey(g), why, base));
                }
            }
        }
        return out;
    }

    private static List<String> concat(Set<String> a, Set<String> b) {
        List<String> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    // A path from a node's folders, where it names a file of the tree.
    private static void reach(Tree t, String p, Bases b, boolean config, String why, List<Edge> out) {
        Map<String, String> certain = new LinkedHashMap<>(), may = new LinkedHashMap<>();
        targets(p, b, true, certain, may);
        for (String f : concat(certain.keySet(), may.keySet())) if (!f.isEmpty() && t.file(f)) out.add(new Edge(f, config, certain.containsKey(f), why, certain.getOrDefault(f, may.get(f))));
    }

    // The files Vite may read for a path a module imports: the path, the path of a .ts file for one of a .js file, the path with one of its
    // endings, and the file index with one of them in the folder of the path, each where it is a file.
    private static List<String> module(Tree t, String path) {
        if (path == null) return List.of();
        List<String> tries = new ArrayList<>();
        if (!path.isEmpty()) tries.add(path);
        Matcher js = Pattern.compile("(.*)\\.([cm]?)js(x?)").matcher(path);
        if (js.matches()) tries.add(js.group(1) + "." + js.group(2) + "ts" + js.group(3));
        for (String ext : EXTENSIONS) if (!path.isEmpty()) tries.add(path + ext);
        for (String ext : EXTENSIONS) tries.add(join(path, "index" + ext));
        List<String> out = new ArrayList<>();
        for (String p : tries) if (t.file(p) && !out.contains(p)) out.add(p);
        return out;
    }

    // A glob of the signs * (in one part of a path), ** (any parts) and {a,b} as a pattern of paths; null for any other sign.
    static Pattern glob(String g) {
        StringBuilder re = new StringBuilder();
        int braces = 0;
        for (int i = 0; i < g.length(); i++) {
            char c = g.charAt(i);
            if (g.startsWith("**/", i)) {
                re.append("(?:[^/]*/)*");
                i += 2;
            } else if (g.startsWith("**", i)) {
                re.append(".*");
                i++;
            } else if (c == '*') re.append("[^/]*");
            else if (c == '{') {
                braces++;
                re.append("(?:");
            } else if (c == '}' && braces > 0) {
                braces--;
                re.append(')');
            } else if (c == ',' && braces > 0) re.append('|');
            else if ("?[](){}!".indexOf(c) >= 0) return null;
            else re.append(Pattern.quote(String.valueOf(c)));
        }
        return braces == 0 ? Pattern.compile(re.toString()) : null;
    }

    // The setup files a node names, from its folders: certain where the node is certain and its folders give one path, may otherwise. Each
    // other place where setupFiles or globalSetup stands (a key whose value it cannot read, a name, a string, a template, what it takes for a
    // comment or a regular expression) is a value this check cannot read, and so is a \ in code, which may write a name.
    private static void setup(Node n, Found found) {
        Js js = n.js;
        Bases b = n.bases;
        for (Matcher w = WORD.matcher(js.text); w.find();) {
            String k = w.group(1);
            List<String> paths = js.given(w.start(), w.end());
            if (paths == null) {
                found.unread.add(new Unread(n.path, k));
                continue;
            }
            String why = "a setup file that " + n.path + " names with " + k;
            for (String p : paths) {
                Map<String, String> certain = new LinkedHashMap<>(), may = new LinkedHashMap<>();
                targets(p, b, n.sure, certain, may);
                for (String c : certain.keySet()) name(c, found.named, why);
                for (Map.Entry<String, String> m : may.entrySet())
                    name(m.getKey(), found.hidden, why + (n.sure ? "" : ", and this check is not certain that Vitest reads " + n.path) + may(m.getValue()));
            }
        }
        if (js.escaped()) found.unread.add(new Unread(n.path, "names written with a \\ escape"));
    }

    private static String may(String folder) {
        return " if it reads it from " + (folder.isEmpty() ? "the repository's top folder" : folder) + ", one of the folders it may read it from";
    }

    // A path, a leading / too (normal drops it); with Vite's endings, and index files with them.
    private static void name(String n, Map<String, String> into, String why) {
        if (n.isEmpty()) return;
        into.putIfAbsent(n, why);
        for (String ext : EXTENSIONS) {
            into.putIfAbsent(n + ext, why);
            into.putIfAbsent(n + "/index" + ext, why);
        }
    }

    // Maven reads a pom.xml's parent from the file or folder its relativePath names, and a module from the file or folder a module names, each from
    // the pom.xml's folder; a folder means its pom.xml, which is a build file by its name. A file of another name is followed in turn.
    private static void maven(Tree t, Found found) {
        Deque<String[]> todo = new ArrayDeque<>();
        Map<String, Integer> depth = new HashMap<>();
        List<String> poms = new ArrayList<>(t.holding(POM, List.of("relativePath", "module", "subproject"), "*pom.xml"));
        for (String pom : mavenConfig(t, found)) if (!poms.contains(pom)) poms.add(pom);
        Map<String, String> read = t.texts(poms);
        for (String pom : poms) {
            depth.put(pom, 0);
            todo.add(new String[] {pom, pom});
        }
        while (!todo.isEmpty()) {
            String[] at = todo.poll();
            String pom = at[0], root = at[1], text = read.containsKey(pom) ? read.get(pom) : t.text(pom), home = GradleBuilds.folder(pom);
            if (text == null) continue;
            int d = depth.get(pom);
            for (String[] ref : Pom.refs(text)) {
                String n = ref[1].isBlank() ? null : normal(join(home, ref[1]));
                if (n == null) continue;
                String next = t.folder(n) ? (n.isEmpty() ? "" : n + "/") + "pom.xml" : t.file(n) ? n : null;
                if (next == null || depth.containsKey(next)) continue;
                boolean named = !POM.matcher(next).matches();
                if (named && d + 1 > PARENTS) {
                    if (found.deep == null) found.deep = root + " names parent or module POMs more than " + PARENTS + " deep";
                    continue;
                }
                if (named) found.named.putIfAbsent(next, (ref[0].equals("relativePath") ? "the parent POM that " : "a module POM that ") + pom + " names with " + ref[0]);
                depth.put(next, named ? d + 1 : 0);
                todo.add(new String[] {next, named ? root : next});
            }
        }
    }

    // Maven takes the lines of .mvn/maven.config as arguments, read from the folder that holds .mvn: the file it names with -f or --file is the
    // POM (a folder means its pom.xml), returned to be read as a pom.xml is; any other value that names a file of the tree makes that file a build
    // file. What this check cannot be sure of there (an -f the tree does not hold, a folder, quotes, $ or \) is a doubt on every changed file.
    private static List<String> mavenConfig(Tree t, Found found) {
        List<String> configs = new ArrayList<>(t.holding(MAVEN_CONFIG, List.of("-"), "*maven.config"));
        for (Link l : t.links) if ((l.path().equals(".mvn") || l.path().endsWith("/.mvn")) && t.file(l.path() + "/maven.config")) configs.add(l.path() + "/maven.config");
        Map<String, String> texts = t.texts(configs);
        List<String> poms = new ArrayList<>();
        for (String config : configs) {
            String text = texts.containsKey(config) ? texts.get(config) : t.text(config), home = GradleBuilds.folder(GradleBuilds.folder(config));
            if (text == null) continue;
            List<String> args = new ArrayList<>();
            for (String line : text.split("\n")) {
                String l = line.strip();
                if (l.isEmpty() || l.startsWith("#")) continue;
                if (UNSURE.matcher(l).matches()) doubt(found, config + " holds a line this check cannot read for sure");
                else args.addAll(List.of(l.split("\\s+")));
            }
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i), name = a.indexOf('=') < 0 ? a : a.substring(0, a.indexOf('='));
                String option = null, value = null;
                if (name.startsWith("--") && name.length() >= 4 && "--file".startsWith(name)) {
                    option = "--file";
                    value = name.equals(a) ? null : a.substring(name.length() + 1);
                } else if (a.startsWith("-f") && !a.startsWith("--") && !NOT_F.contains(a)) {
                    option = "-f";
                    value = a.length() == 2 ? null : a.substring(a.startsWith("-f=") ? 3 : 2);
                }
                if (option != null) {
                    if (value == null && i + 1 < args.size()) value = args.get(++i);
                    if (value == null) {
                        doubt(found, config + " gives " + option + " no file");
                        continue;
                    }
                    String n = value.startsWith("/") ? null : normal(join(home, value)), pom = n == null ? null : t.folder(n) ? join(n, "pom.xml") : n;
                    if (pom == null || !t.file(pom)) doubt(found, config + " names " + value + " with " + option + ", which the commit does not hold as a file");
                    else {
                        if (!POM.matcher(pom).matches()) found.named.putIfAbsent(pom, "the POM that " + config + " names with " + option);
                        poms.add(pom);
                    }
                    continue;
                }
                if (NO_PATH.contains(a)) {
                    i++;
                    continue;
                }
                List<String> values = new ArrayList<>(List.of(a));
                if (!name.equals(a)) values.add(a.substring(name.length() + 1));
                for (String o : FILE_OPTIONS) if (a.startsWith(o) && a.length() > o.length()) values.add(a.substring(o.length()));
                for (String v : values) {
                    String n = v.isEmpty() || v.startsWith("-") || v.startsWith("/") ? null : normal(join(home, v));
                    if (n == null) continue;
                    if (t.file(n)) found.named.putIfAbsent(n, "a file that " + config + " names");
                    else if (t.folder(n)) doubt(found, config + " names the folder " + (n.isEmpty() ? "at the top of the repository" : n) + ", and this check does not read which of its files the build reads");
                }
            }
        }
        return poms;
    }

    private static void doubt(Found found, String why) {
        if (found.doubt == null) found.doubt = why;
    }

    private static String join(String folder, String path) {
        return folder.isEmpty() ? path : folder + "/" + path;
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

    // The elements of a POM that name other POMs, outside comments: [element, text] for project/parent/relativePath and for each module and
    // subproject of the project and of its profiles. CDATA is text; the entities of XML are read.
    static final class Pom {
        private Pom() {}

        private static final Set<String> WANTED = Set.of("project/parent/relativePath", "project/modules/module", "project/profiles/profile/modules/module",
                "project/subprojects/subproject", "project/profiles/profile/subprojects/subproject");

        static List<String[]> refs(String xml) {
            List<String[]> out = new ArrayList<>();
            List<String> path = new ArrayList<>();
            StringBuilder text = new StringBuilder();
            int n = xml.length();
            for (int i = 0; i < n;) {
                if (xml.startsWith("<!--", i)) i = after(xml, i + 4, "-->");
                else if (xml.startsWith("<![CDATA[", i)) {
                    int end = xml.indexOf("]]>", i + 9);
                    text.append(xml, i + 9, end < 0 ? n : end);
                    i = end < 0 ? n : end + 3;
                } else if (xml.startsWith("<?", i)) i = after(xml, i + 2, "?>");
                else if (xml.startsWith("<!", i)) i = after(xml, i + 2, ">");
                else if (xml.startsWith("</", i)) {
                    if (WANTED.contains(String.join("/", path))) out.add(new String[] {path.get(path.size() - 1), entities(text.toString()).strip()});
                    if (!path.isEmpty()) path.remove(path.size() - 1);
                    text.setLength(0);
                    i = tagEnd(xml, i);
                } else if (xml.charAt(i) == '<') {
                    int end = tagEnd(xml, i);
                    String tag = xml.substring(i + 1, Math.max(i + 1, end - 1));
                    boolean empty = tag.endsWith("/");
                    String name = tag.split("[\\s/>]", 2)[0];
                    name = name.substring(name.indexOf(':') + 1);
                    path.add(name);
                    if (empty) {
                        if (WANTED.contains(String.join("/", path))) out.add(new String[] {name, ""});
                        path.remove(path.size() - 1);
                    }
                    text.setLength(0);
                    i = end;
                } else text.append(xml.charAt(i++));
            }
            return out;
        }

        private static int after(String xml, int from, String end) {
            int at = xml.indexOf(end, from);
            return at < 0 ? xml.length() : at + end.length();
        }

        // After the > that ends a tag, past quoted attribute values.
        private static int tagEnd(String xml, int i) {
            char quote = 0;
            for (int j = i + 1; j < xml.length(); j++) {
                char c = xml.charAt(j);
                if (quote != 0) {
                    if (c == quote) quote = 0;
                } else if (c == '"' || c == '\'') quote = c;
                else if (c == '>') return j + 1;
            }
            return xml.length();
        }

        private static String entities(String s) {
            Matcher m = Pattern.compile("&(#x[0-9A-Fa-f]+|#[0-9]+|amp|lt|gt|quot|apos);").matcher(s);
            StringBuilder out = new StringBuilder();
            while (m.find()) {
                String e = m.group(1);
                String r = switch (e) {
                    case "amp" -> "&";
                    case "lt" -> "<";
                    case "gt" -> ">";
                    case "quot" -> "\"";
                    case "apos" -> "'";
                    default -> {
                        int cp = e.startsWith("#x") ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1));
                        yield Character.isValidCodePoint(cp) ? new String(Character.toChars(cp)) : "";
                    }
                };
                m.appendReplacement(out, Matcher.quoteReplacement(r));
            }
            m.appendTail(out);
            return out.toString();
        }
    }

    // A JavaScript or TypeScript text as code, comments, strings (quotes and templates) and regular expressions; read well enough for a
    // configuration file, not as a parser does.
    static final class Js {
        private static final byte CODE = 0, COMMENT = 1, STRING = 2, REGEX = 3;
        private static final Pattern DYNAMIC = Pattern.compile("(?<![\\w$.])(?:import|require)\\s*\\(");
        private static final Pattern EXPORT = Pattern.compile("(?<![\\w$.])export\\s+default(?![\\w$])|(?<![\\w$.])module\\s*\\.\\s*exports\\s*=(?!=)");
        private static final Pattern CALLEE = Pattern.compile("[\\w$]+(?:\\s*\\.\\s*[\\w$]+)*\\s*\\(");

        // A string: where it starts and ends, its text (null where it holds a \), and whether it is a template with ${ }.
        private record Str(int start, int end, String value, boolean computed) {}

        final String text;
        private final byte[] kind;
        private final Map<Integer, Str> strings = new HashMap<>();

        private Js(String text) {
            this.text = text;
            kind = new byte[text.length()];
        }

        static Js scan(String t) {
            Js js = new Js(t);
            int n = t.length();
            for (int i = 0; i < n;) {
                char c = t.charAt(i);
                int end;
                if (t.startsWith("//", i)) js.mark(i, end = lineEnd(t, i), COMMENT);
                else if (t.startsWith("/*", i)) js.mark(i, end = Pom.after(t, i + 2, "*/"), COMMENT);
                else if (c == '\'' || c == '"') {
                    end = quoted(t, i);
                    js.mark(i, end, STRING);
                    String v = t.substring(i + 1, end > i + 1 && t.charAt(end - 1) == c ? end - 1 : end);
                    js.strings.put(i, new Str(i, end, v.contains("\\") ? null : v, false));
                } else if (c == '`') {
                    boolean[] computed = new boolean[1];
                    end = template(t, i, computed);
                    js.mark(i, end, STRING);
                    String v = t.substring(i + 1, end > i + 1 && t.charAt(end - 1) == '`' ? end - 1 : end);
                    js.strings.put(i, new Str(i, end, v.contains("\\") ? null : v, computed[0]));
                } else if (c == '/' && js.regexAt(i) && (end = regexEnd(t, i)) > 0) js.mark(i, end, REGEX);
                else end = i + 1;
                i = end;
            }
            return js;
        }

        private void mark(int from, int to, byte k) {
            for (int i = from; i < to; i++) kind[i] = k;
        }

        boolean code(int i) {
            return kind[i] == CODE;
        }

        // A key written in quotes: a string whose text is the key, followed by a colon.
        boolean quotedKey(int start, int end) {
            Str s = strings.get(start - 1);
            return s != null && s.end() == end + 1 && next(s.end()) < text.length() && text.charAt(next(s.end())) == ':';
        }

        // The strings given to a key that stands at start, in code or in quotes, with : or =; null where it is not given a value read so.
        List<String> given(int start, int end) {
            int after;
            if (code(start)) after = end;
            else if (quotedKey(start, end)) after = end + 1;
            else return null;
            int k = next(after);
            return assigns(k) ? value(k + 1) : null;
        }

        // Whether a \ stands in code: outside strings, templates, regular expressions and comments, where it writes a character of a name.
        boolean escaped() {
            for (int i = 0; i < text.length(); i++) if (kind[i] == CODE && text.charAt(i) == '\\') return true;
            return false;
        }

        // Whether the code at k gives a value: a : or an = (not ==, not =>).
        boolean assigns(int k) {
            if (k >= text.length() || !code(k)) return false;
            char c = text.charAt(k);
            return c == ':' || c == '=' && !text.startsWith("==", k) && !text.startsWith("=>", k);
        }

        // Where each key is given a value, in code: the key, or the key in quotes, then : or =; the place after it. Where setup, a key in code
        // that is used in another way (a name of the same name, a method called on it) gives -1, whose value is not read.
        List<Integer> keys(Pattern word, boolean setup) {
            List<Integer> out = new ArrayList<>();
            for (Matcher m = word.matcher(text); m.find();) {
                int after;
                if (code(m.start())) after = m.end();
                else if (quotedKey(m.start(), m.end())) after = m.end() + 1;
                else continue;
                int k = next(after);
                if (assigns(k)) out.add(k + 1);
                else if (setup) out.add(-1);
            }
            return out;
        }

        // The strings a value names, or null where it is not read as text: one string, or an array of them; a call is read for its strings, and
        // its strings joined as a path. A name, a spread, a call with no string, a template with ${ } or an operator is not read.
        List<String> value(int at) {
            if (at < 0) return null;
            int i = next(at), n = text.length();
            if (i >= n) return null;
            List<String> out = new ArrayList<>();
            if (text.charAt(i) == '[') {
                int end = close(i);
                if (end < 0) return null;
                if (!ends(end)) return null;
                int from = i + 1, depth = 0;
                for (int j = i + 1; j <= end; j++) {
                    if (!code(j)) continue;
                    char c = text.charAt(j);
                    if ("([{".indexOf(c) >= 0) depth++;
                    else if (")]}".indexOf(c) >= 0 && j < end) depth--;
                    if (j == end || c == ',' && depth == 0) {
                        List<String> one = element(from, j);
                        if (one == null) return null;
                        out.addAll(one);
                        from = j + 1;
                    }
                }
                return out;
            }
            int depth = 0, j = i;
            for (; j < n; j++) {
                if (!code(j)) continue;
                char c = text.charAt(j);
                if ("([{".indexOf(c) >= 0) depth++;
                else if (")]}".indexOf(c) >= 0 && depth-- == 0 || depth == 0 && (c == ',' || c == ';')) break;
            }
            return element(i, j);
        }

        private List<String> element(int from, int to) {
            StringBuilder rest = new StringBuilder();
            List<String> found = new ArrayList<>();
            for (int i = from; i < to;) {
                if (kind[i] == REGEX) return null;
                if (kind[i] == COMMENT) {
                    rest.append(' ');
                    i++;
                } else if (kind[i] == STRING) {
                    Str s = strings.get(i);
                    if (s == null || s.value() == null || s.computed()) return null;
                    found.add(s.value());
                    rest.append('\u0001');
                    i = s.end();
                } else rest.append(text.charAt(i++));
            }
            String r = rest.toString().replaceAll("\\s+", " ").strip();
            if (r.isEmpty()) return List.of();
            if (r.equals("\u0001")) return found;
            if (HERE.contains(r.replace(" ", ""))) return List.of(".");
            if (!found.isEmpty() && CALL.matcher(r).matches()) {
                List<String> out = new ArrayList<>(found);
                if (found.size() > 1) out.add(String.join("/", found));
                return out;
            }
            return null;
        }

        // The paths the text imports: the string after from or import, and the one string import( ) or require( ) is given; null for an import( )
        // or a require( ) given anything else.
        List<String> imports() {
            List<String> out = new ArrayList<>();
            List<Integer> starts = new ArrayList<>(strings.keySet());
            starts.sort(null);
            for (int start : starts) {
                Str s = strings.get(start);
                int p = start - 1;
                while (p >= 0 && (kind[p] == COMMENT || kind[p] == CODE && Character.isWhitespace(text.charAt(p)))) p--;
                if (p < 0 || kind[p] != CODE) continue;
                int w = p;
                while (w >= 0 && kind[w] == CODE && (Character.isLetterOrDigit(text.charAt(w)) || text.charAt(w) == '_' || text.charAt(w) == '$')) w--;
                String word = text.substring(w + 1, p + 1);
                if ((word.equals("from") || word.equals("import")) && (w < 0 || text.charAt(w) != '.')) out.add(s.value() == null || s.computed() ? null : s.value());
            }
            for (Matcher m = DYNAMIC.matcher(text); m.find();) {
                if (!code(m.start())) continue;
                Str s = strings.get(next(m.end()));
                boolean plain = s != null && s.value() != null && !s.computed() && next(s.end()) < text.length() && text.charAt(next(s.end())) == ')';
                out.add(plain ? s.value() : null);
            }
            return out;
        }

        // Whether the code at k is the word w.
        boolean word(int k, String w) {
            int end = k + w.length();
            return k < text.length() && code(k) && text.startsWith(w, k) && (end >= text.length() || !Character.isJavaIdentifierPart(text.charAt(end)));
        }

        // Where the value a file exports by default starts (export default, module.exports =), inside a call it is given to; -1 where there is none.
        int defaultExport() {
            for (Matcher m = EXPORT.matcher(text); m.find();) {
                if (!code(m.start())) continue;
                int k = next(m.end());
                Matcher call = CALLEE.matcher(text).region(k, text.length());
                return call.lookingAt() && code(k) ? call.end() : k;
            }
            return -1;
        }

        // The strings of a list of projects: a value read as value() reads it, or an array whose items are strings and projects written in place
        // (an object, a call given one, a function); null where an item is anything else.
        List<String> entries(int at) {
            if (at < 0) return null;
            int i = next(at);
            if (i >= text.length()) return null;
            if (text.charAt(i) != '[' || !code(i)) return value(at);
            int end = close(i);
            if (end < 0 || !ends(end)) return null;
            List<String> out = new ArrayList<>();
            int from = i + 1, depth = 0;
            for (int j = i + 1; j <= end; j++) {
                if (!code(j)) continue;
                char c = text.charAt(j);
                if ("([{".indexOf(c) >= 0) depth++;
                else if (")]}".indexOf(c) >= 0 && j < end) depth--;
                if (j != end && (c != ',' || depth != 0)) continue;
                int k = next(from);
                Str s = strings.get(k);
                if (k >= j) {
                    from = j + 1;
                    continue;
                }
                if (s != null && s.value() != null && !s.computed() && next(s.end()) >= j) out.add(s.value());
                else if (!inPlace(k, j)) return null;
                from = j + 1;
            }
            return out;
        }

        private boolean inPlace(int k, int j) {
            if (text.charAt(k) == '{') return true;
            StringBuilder code = new StringBuilder();
            for (int i = k; i < j; i++) code.append(kind[i] == CODE ? text.charAt(i) : ' ');
            String c = code.toString().strip();
            return c.matches("(?s)[\\w$.]+\\s*\\(\\s*\\{.*") || c.matches("(?s)(?:async\\s+)?(?:function\\b.*|\\([^)]*\\)\\s*=>.*|[\\w$]+\\s*=>.*)");
        }

        // Whether the value that ends at end ends there: a , ; ) } or ] follows, or the end of the text, or, on a new line, a statement (a word
        // that does not go on with the value, as as, satisfies, in and instanceof do).
        private boolean ends(int end) {
            int k = next(end + 1);
            if (k >= text.length() || ",;)}]".indexOf(text.charAt(k)) >= 0) return true;
            if (!text.substring(end + 1, k).contains("\n") || !Character.isJavaIdentifierStart(text.charAt(k))) return false;
            int w = k;
            while (w < text.length() && Character.isJavaIdentifierPart(text.charAt(w))) w++;
            return !Set.of("as", "satisfies", "in", "instanceof").contains(text.substring(k, w));
        }

        // The place of the bracket that closes the one at i, or -1.
        private int close(int i) {
            int depth = 0;
            for (int j = i; j < text.length(); j++) {
                if (!code(j)) continue;
                char c = text.charAt(j);
                if ("([{".indexOf(c) >= 0) depth++;
                else if (")]}".indexOf(c) >= 0 && --depth == 0) return j;
            }
            return -1;
        }

        // The first place at or after i that is not white space or a comment.
        int next(int i) {
            while (i < text.length() && (kind[i] == COMMENT || kind[i] == CODE && Character.isWhitespace(text.charAt(i)))) i++;
            return i;
        }

        // Whether a / at i starts a regular expression: it follows no value (a name, a number, a string, a closing bracket), or a keyword.
        private boolean regexAt(int i) {
            if (text.startsWith("//", i) || text.startsWith("/*", i)) return false;
            int j = i - 1;
            while (j >= 0 && (kind[j] == COMMENT || kind[j] == CODE && Character.isWhitespace(text.charAt(j)))) j--;
            if (j < 0) return true;
            if (kind[j] != CODE) return false;
            char c = text.charAt(j);
            if ("(,=:[!&|?{};+-*%<>~^".indexOf(c) >= 0) return true;
            if (!Character.isJavaIdentifierPart(c)) return false;
            int k = j;
            while (k >= 0 && Character.isJavaIdentifierPart(text.charAt(k))) k--;
            return BEFORE_REGEX.contains(text.substring(k + 1, j + 1));
        }

        // The end of a regular expression that starts at i, past its flags; -1 where it does not end on its line.
        private static int regexEnd(String t, int i) {
            boolean set = false;
            for (int j = i + 1; j < t.length(); j++) {
                char c = t.charAt(j);
                if (c == '\n') return -1;
                if (c == '\\') j++;
                else if (c == '[') set = true;
                else if (c == ']') set = false;
                else if (c == '/' && !set) {
                    int k = j + 1;
                    while (k < t.length() && Character.isLetter(t.charAt(k))) k++;
                    return k;
                }
            }
            return -1;
        }

        private static int quoted(String t, int i) {
            char q = t.charAt(i);
            for (int j = i + 1; j < t.length(); j++) {
                char c = t.charAt(j);
                if (c == '\\') j++;
                else if (c == q) return j + 1;
                else if (c == '\n') return j;
            }
            return t.length();
        }

        // The end of a template that starts at i; computed: whether it holds a ${ }.
        private static int template(String t, int i, boolean[] computed) {
            for (int j = i + 1; j < t.length(); j++) {
                char c = t.charAt(j);
                if (c == '\\') j++;
                else if (c == '`') return j + 1;
                else if (t.startsWith("${", j)) {
                    computed[0] = true;
                    int depth = 1;
                    for (j += 2; j < t.length() && depth > 0; j++) {
                        char d = t.charAt(j);
                        if (d == '{') depth++;
                        else if (d == '}') depth--;
                        else if (d == '\'' || d == '"') j = quoted(t, j) - 1;
                        else if (d == '`') j = template(t, j, computed) - 1;
                    }
                    j--;
                }
            }
            return t.length();
        }

        private static int lineEnd(String t, int i) {
            int end = t.indexOf('\n', i);
            return end < 0 ? t.length() : end;
        }
    }
}
