package sdlc.check;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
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

// Files that a file of the list names, which the test run reads with it: the setup files a Vitest or Vite configuration names with setupFiles or
// globalSetup, and the parent and module POMs a pom.xml names under another name, parent after parent. Read from the trees before and after the
// change; a named file is also read under the names links give it, as LinkedNames reads a name of the list.
final class NamedFiles {
    private NamedFiles() {}

    // How many POMs of other names deep a pom.xml's parents and modules are followed.
    static final int PARENTS = 16;

    private static final Pattern CONFIG = Pattern.compile("(?:.*/)?(?:vite\\.config\\.[^/]+|vitest\\.config\\.[^/]+|vitest\\.workspace\\.[^/]+)");
    private static final Pattern POM = Pattern.compile("(?:.*/)?pom\\.xml");
    private static final List<String> KEYS = List.of("setupFiles", "globalSetup");
    private static final Pattern WORD = Pattern.compile("(?<![\\w$])(setupFiles|globalSetup)(?![\\w$])");
    private static final Pattern ROOT = Pattern.compile("(?<![\\w$])root(?![\\w$])");
    // Vite's resolve.extensions, which it tries for a name that is not a file.
    private static final List<String> EXTENSIONS = List.of(".mjs", ".js", ".mts", ".ts", ".jsx", ".tsx", ".json");
    private static final Pattern CALL = Pattern.compile("(?:new\\s+)?[\\w$]+(?:\\s*\\.\\s*[\\w$]+)*\\s*\\([\\w$.\\s(),\u0001]*\\)");
    private static final Set<String> HERE = Set.of("__dirname", "import.meta.dirname", "process.cwd()");
    private static final Set<String> BEFORE_REGEX = Set.of("return", "typeof", "case", "do", "else", "in", "of", "new", "delete", "void", "throw", "instanceof", "yield", "await");

    // A key whose value this check cannot read, in a configuration whose project is folders.
    private record Unread(String config, String key, List<String> folders) {}

    private static final class Found {
        final Map<String, String> named = new LinkedHashMap<>(), hidden = new LinkedHashMap<>();
        final List<Unread> unread = new ArrayList<>();
        String deep;
    }

    // listed: changed paths that a file of the list names; maybe: changed paths it may name; moved: links the change moves that put a named file
    // somewhere else, as LinkedNames says them. Its unread stays empty: links of a tree this check cannot read are said once, by the call of
    // LinkedNames for the names of the list, whatever the names.
    static LinkedNames.Found of(Change change) {
        Found found = new Found();
        for (String tree : List.of(change.base, change.head)) {
            Tree t = new Tree(tree);
            vitest(t, found);
            maven(t, found);
        }
        Map<String, String> hits = new LinkedHashMap<>(), maybe = new LinkedHashMap<>();
        List<String> moved = new ArrayList<>();
        if (found.named.isEmpty() && found.hidden.isEmpty() && found.unread.isEmpty() && found.deep == null) return new LinkedNames.Found(hits, maybe, moved, List.of());
        LinkedNames.Found linked = found.named.isEmpty() ? new LinkedNames.Found(Map.of(), Map.of(), List.of(), List.of())
                : LinkedNames.of(change, found.named::containsKey, n -> null);
        for (String m : linked.moved()) moved.add(m.charAt(0) + why(m.substring(1), found.named));
        for (Change.File f : change.files) {
            String p = f.path();
            Unread u = found.unread.stream().filter(x -> x.folders().stream().anyMatch(d -> d.isEmpty() || p.startsWith(d + "/"))).findFirst().orElse(null);
            if (found.named.containsKey(p)) hits.put(p, p + " (" + found.named.get(p) + ")");
            else if (linked.listed().containsKey(p)) hits.put(p, why(linked.listed().get(p), found.named));
            else if (found.hidden.containsKey(p)) maybe.put(p, p + " (" + found.hidden.get(p) + ")");
            else if (linked.maybe().containsKey(p)) maybe.put(p, why(linked.maybe().get(p), found.named));
            else if (u != null) maybe.put(p, p + " (in the folder of " + u.config() + ", whose " + u.key() + " this check cannot read: it may name this file)");
            else if (found.deep != null) maybe.put(p, p + " (" + found.deep + " names parent or module POMs more than " + PARENTS + " deep: this check does not read past that, and "
                    + "one it does not read may name this file)");
        }
        return new LinkedNames.Found(hits, maybe, moved, List.of());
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

        Tree(String id) {
            this.id = id;
            links = GradleBuilds.links(id);
        }

        // The mode of what a path leads to through the links of the tree, or null where it leaves the repository or names nothing.
        String mode(String path) {
            String real = GradleBuilds.resolve(path, links);
            if (real == null) return null;
            if (real.isEmpty()) return "040000";
            if (modes == null) {
                Proc ls = Proc.run(Ctx.root, "git", "ls-tree", "-r", "-t", "-z", "--full-tree", id);
                if (!ls.ok()) throw new UsageException("git ls-tree failed: " + ls.err().strip());
                modes = new HashMap<>();
                for (String entry : ls.out().split("\0")) {
                    int tab = entry.indexOf('\t'), space = entry.indexOf(' ');
                    if (tab > 0 && space > 0) modes.put(entry.substring(tab + 1), entry.substring(0, space));
                }
            }
            return modes.get(real);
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

    // Vitest reads setupFiles and globalSetup from the project's folder (its root): the configuration's folder, or the folder its root key names.
    // Node and Maven join a path to a folder as text and take out . and .. so; the file at the path is then read through the links of the system.
    private static void vitest(Tree t, Found found) {
        for (String config : t.holding(CONFIG, KEYS, "*vite.config.*", "*vitest.config.*", "*vitest.workspace.*")) {
            String text = t.text(config), home = GradleBuilds.folder(config);
            if (text == null) continue;
            Js js = Js.scan(text);
            Map<String, List<Integer>> keys = new LinkedHashMap<>();
            for (String key : KEYS) keys.put(key, js.keys(Pattern.compile("(?<![\\w$])" + key + "(?![\\w$])"), true));
            List<String> bases = new ArrayList<>();
            List<String> folders = new ArrayList<>(List.of(home));
            boolean set = keys.values().stream().anyMatch(l -> !l.isEmpty());
            for (int at : set ? js.keys(ROOT, false) : List.<Integer>of()) {
                List<String> roots = js.value(at);
                for (String r : roots == null ? List.<String>of() : roots) {
                    String b = r.startsWith("/") ? null : normal(join(home, r));
                    if (b == null) roots = null;
                    else {
                        bases.add(b);
                        folders.add(b);
                    }
                }
                if (roots == null) {
                    found.unread.add(new Unread(config, "root (the folder it reads its setup files from)", folders));
                    break;
                }
            }
            if (bases.isEmpty()) bases.add(home);
            for (Map.Entry<String, List<Integer>> e : keys.entrySet()) {
                for (int at : e.getValue()) {
                    List<String> paths = js.value(at);
                    if (paths == null) found.unread.add(new Unread(config, e.getKey(), folders));
                    else name(paths, bases, found.named, "a setup file that " + config + " names with " + e.getKey());
                }
            }
            for (Matcher w = WORD.matcher(text); w.find();) {
                if (js.code(w.start()) || js.quotedKey(w.start(), w.end())) continue;
                int from = w.end(), eol = text.indexOf('\n', from);
                if (from < text.length() && (text.charAt(from) == '\'' || text.charAt(from) == '"')) from++;
                Js line = Js.scan(text.substring(from, Math.max(from, eol < 0 ? text.length() : eol)));
                int k = line.next(0);
                if (!line.assigns(k)) continue;
                List<String> paths = line.value(k + 1);
                if (paths != null) name(paths, bases, found.hidden, config + " names it with " + w.group(1) + " where this check reads a comment or a string");
            }
        }
    }

    // Each path from each base folder, a leading / too (normal drops it); with Vite's endings, and index files with them.
    private static void name(List<String> paths, List<String> bases, Map<String, String> into, String why) {
        for (String p : paths) {
            for (String b : bases) {
                String n = normal(join(b, p));
                if (n == null || n.isEmpty()) continue;
                into.putIfAbsent(n, why);
                for (String ext : EXTENSIONS) {
                    into.putIfAbsent(n + ext, why);
                    into.putIfAbsent(n + "/index" + ext, why);
                }
            }
        }
    }

    // Maven reads a pom.xml's parent from the file or folder its relativePath names, and a module from the file or folder a module names, each from
    // the pom.xml's folder; a folder means its pom.xml, which is a build file by its name. A file of another name is followed in turn.
    private static void maven(Tree t, Found found) {
        Deque<String[]> todo = new ArrayDeque<>();
        Map<String, Integer> depth = new HashMap<>();
        List<String> poms = t.holding(POM, List.of("relativePath", "module", "subproject"), "*pom.xml");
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
                    if (found.deep == null) found.deep = root;
                    continue;
                }
                if (named) found.named.putIfAbsent(next, (ref[0].equals("relativePath") ? "the parent POM that " : "a module POM that ") + pom + " names with " + ref[0]);
                depth.put(next, named ? d + 1 : 0);
                todo.add(new String[] {next, named ? root : next});
            }
        }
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
                int k = next(end + 1);
                if (k < n && ",;)}]".indexOf(text.charAt(k)) < 0 && !text.substring(end + 1, k).contains("\n")) return null;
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
