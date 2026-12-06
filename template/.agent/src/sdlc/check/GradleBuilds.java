package sdlc.check;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;

// Gradle build logic that a file's name does not show: the builds that settings files include with includeBuild, and where links lead.
final class GradleBuilds {
    private GradleBuilds() {}

    // Build logic by its name, at any depth and without regard to case: buildSrc, gradle/, Gradle scripts (script plugins, precompiled script
    // plugins, init scripts), version catalogs, gradle.properties and the wrapper.
    static final Pattern NAMED = Pattern.compile(
            "(?:.*/)?(?:buildSrc/.*|gradle/.*|[^/]*\\.gradle(?:\\.kts|\\.dcl)?|[^/]*\\.versions\\.toml|gradle\\.properties|gradlew[^/]*)", Pattern.CASE_INSENSITIVE);

    private static final Pattern SETTINGS = Pattern.compile("(?:.*/)?settings\\.gradle(?:\\.kts|\\.dcl)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCRIPT = Pattern.compile("(?:.*/)?(?:build|settings)\\.gradle[^/]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern IN_BUILDSRC = Pattern.compile("(?:.*/)?buildSrc/.*", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROOT = Pattern.compile("^\\$(?:\\{(?:rootDir|settingsDir)}|rootDir|settingsDir)/");
    private static final Pattern WORD = Pattern.compile("(?<![\\w$])includeBuild(?![\\w$])");
    private static final int MAX_LINKS = 1000;

    // A folder (or file) that counts as build logic, and why, as the verdict says it.
    record Included(String folder, String why) {}

    // A script that includes a build at a place the check cannot read as a folder, with the call as written.
    record Unread(String settings, String call) {}

    // A link of the repository: the path it leads to in the repository, read as the system reads it (null where this check cannot place it: out of
    // the repository, an absolute path, links that do not end); for a link to /proc/self/cwd/..., the path below the folder a test run starts in,
    // which this check cannot tell; its target as written; and why the check cannot read it at all, where that holds even when the change leaves
    // it as it is (its name or target is not UTF-8, or it leads into the working folder), else null.
    record Link(String path, String target, String below, String written, String unread) {}

    // Not UTF-8: git's bytes decoded, with a byte that is not UTF-8 read as this character, so that two names can read the same.
    static final char NOT_UTF8 = '�';

    private static final Pattern PROC_ROOT = Pattern.compile("^/proc/(?:self|thread-self|[0-9]+)/root(?=/)");
    private static final Pattern RUN_FOLDER = Pattern.compile("/proc/(?:self|thread-self|[0-9]+)/cwd(?:/(.*))?");
    private static final Map<String, List<Link>> LINKS = new ConcurrentHashMap<>();

    // included: build logic; maybe: folders a settings file names with includeBuild where the check took the call for a comment or a string.
    record Logic(List<Included> included, List<Included> maybe, List<Unread> unread, Set<String> builds) {
        Included including(String path) {
            return within(included, path);
        }

        Included perhaps(String path) {
            return within(maybe, path);
        }

        // The script whose unread build may hold the file: the file is in a folder with a build or settings script of its own, other than the
        // repository's root and, for a settings file, its own folder and the folders above it, which are the build that does the including.
        Unread mayHold(String path) {
            String p = lower(path);
            for (Unread u : unread) {
                String home = settingsFile(u.settings()) ? lower(folder(u.settings())) : "";
                for (String b : builds) {
                    String f = lower(b);
                    if (!f.isEmpty() && p.startsWith(f + "/") && !under(home, f)) return u;
                }
            }
            return null;
        }
    }

    private static Included within(List<Included> list, String path) {
        for (Included i : list) if (under(lower(path), lower(i.folder()))) return i;
        return null;
    }

    // Whether path is folder or below it.
    private static boolean under(String path, String folder) {
        return path.equals(folder) || folder.isEmpty() || path.startsWith(folder + "/");
    }

    private static String lower(String path) {
        return path.toLowerCase(Locale.ROOT);
    }

    static boolean settingsFile(String path) {
        return SETTINGS.matcher(path).matches();
    }

    // The scripts that name includeBuild, as they are before the change and after it, the settings files that links named settings.gradle* lead to,
    // read from the link's folder, and the links of both trees. A script that is not a settings file includes a build for the settings file that
    // applies it, from that file's folder, which is not followed: what it includes is unread.
    static Logic of(Change change) {
        Set<Included> included = new LinkedHashSet<>(), maybe = new LinkedHashSet<>();
        Set<Unread> unread = new LinkedHashSet<>();
        List<Link> links = new ArrayList<>();
        for (String tree : List.of(change.base, change.head)) {
            List<Link> here = links(tree);
            for (Link l : here) if (!links.contains(l)) links.add(l);
            Proc grep = Proc.run(Ctx.root, "git", "grep", "-l", "-z", "-F", "-e", "includeBuild", tree, "--", ":(icase)*.gradle", ":(icase)*.gradle.kts", ":(icase)*.gradle.dcl");
            if (!grep.ok() && grep.code() != 1) throw new UsageException("git grep failed: " + grep.err().strip());
            for (String hit : grep.out().split("\0")) {
                if (!hit.startsWith(tree + ":")) continue;
                String script = hit.substring(tree.length() + 1);
                read(script, blob(tree, script), included, maybe, unread);
            }
            for (Link l : here) {
                if (!settingsFile(l.path()) || l.target() == null) continue;
                String to = resolve(l.target(), here);
                String text = to == null ? null : blob(tree, to);
                if (text != null && text.contains("includeBuild")) read(l.path(), text, included, maybe, unread);
            }
        }
        for (Link l : links) {
            String name = lower(l.path().substring(l.path().lastIndexOf('/') + 1));
            if (name.equals("buildsrc") || name.equals("gradle")) included.add(new Included(l.path(), l.path() + ", a link in the place of the folder " + name.replace("buildsrc", "buildSrc")));
            if (l.target() == null || l.target().isEmpty()) continue;
            if (IN_BUILDSRC.matcher(l.path()).matches()) included.add(new Included(l.target(), "where the link " + l.path() + " in buildSrc leads"));
            else if (NAMED.matcher(l.path()).matches() || SCRIPT.matcher(l.path()).matches()) included.add(new Included(l.target(), "the file the link " + l.path() + " leads to"));
        }
        follow(included, links);
        follow(maybe, links);
        for (Map.Entry<String, List<String>> e : moved(change, links(change.base), links(change.head)).entrySet()) {
            String p = e.getKey(), name = lower(p.substring(p.lastIndexOf('/') + 1));
            boolean logic = name.equals("buildsrc") || name.equals("gradle") || IN_BUILDSRC.matcher(p).matches() || NAMED.matcher(p).matches()
                    || SCRIPT.matcher(p).matches() || within(List.copyOf(included), p) != null;
            if (logic) for (String via : e.getValue()) included.add(new Included(via, "on the way of the link " + p + ", build logic, which leads elsewhere after the change"));
        }
        Set<String> builds = new LinkedHashSet<>();
        if (!unread.isEmpty()) {
            for (String tree : List.of(change.base, change.head)) {
                for (String script : files(tree, ":(icase)*build.gradle*", ":(icase)*settings.gradle*")) if (SCRIPT.matcher(script).matches()) builds.add(folder(script));
            }
        }
        return new Logic(List.copyOf(included), List.copyOf(maybe), List.copyOf(unread), builds);
    }

    // Where links lead from the folders found: a folder whose path, or a part of it, is a link counts where the link leads too; a link inside such a
    // folder leads to a folder or a file that counts as well.
    private static void follow(Set<Included> found, List<Link> links) {
        List<Included> todo = new ArrayList<>(found);
        Set<String> seen = new HashSet<>();
        for (Included i : found) seen.add(lower(i.folder()));
        while (!todo.isEmpty() && seen.size() < MAX_LINKS) {
            Included i = todo.remove(todo.size() - 1);
            String f = lower(i.folder());
            for (Link l : links) {
                if (l.target() == null) continue;
                String p = lower(l.path());
                String to = null, why = null;
                if (f.equals(p) || f.startsWith(p + "/")) {
                    to = l.target() + i.folder().substring(l.path().length());
                    why = "where the link " + l.path() + " leads; " + i.why();
                } else if (p.startsWith(f + "/")) {
                    to = l.target();
                    why = "where the link " + l.path() + " leads; " + i.why();
                }
                if (to != null && !to.isEmpty() && seen.add(lower(to))) {
                    Included next = new Included(to, why);
                    found.add(next);
                    todo.add(next);
                }
            }
        }
    }

    // Where a path leads when the links of its tree are followed, link after link and part by part; null where it leaves the repository or does not end.
    static String resolve(String path, List<Link> links) {
        return resolve(path, links, null);
    }

    // through: where given, gets the path of each link followed.
    static String resolve(String path, List<Link> links, List<String> through) {
        for (int turn = 0; turn <= TURNS; turn++) {
            Link at = null;
            for (Link l : links) if (path.equals(l.path()) || path.startsWith(l.path() + "/")) at = l;
            if (at == null) return path;
            if (through != null) through.add(at.path());
            if (at.target() == null) return null;
            String rest = path.substring(at.path().length());
            path = at.target().isEmpty() ? rest.replaceFirst("^/", "") : at.target() + rest;
        }
        return null;
    }

    // How many links a path is followed through before this check gives up on it.
    static final int TURNS = 40;

    // Every link of a tree (mode 120000), with where it leads; one listing of the tree and one reading of its links, kept for the tree.
    static List<Link> links(String tree) {
        String key = Ctx.root + "\n" + tree;
        List<Link> known = LINKS.get(key);
        if (known != null) return known;
        Proc ls = Proc.run(Ctx.root, "git", "ls-tree", "-r", "-z", tree);
        if (!ls.ok()) throw new UsageException("git ls-tree failed: " + ls.err().strip());
        List<String> paths = new ArrayList<>(), ids = new ArrayList<>();
        for (String entry : ls.out().split("\0")) {
            if (!entry.startsWith("120000 ")) continue;
            int tab = entry.indexOf('\t');
            paths.add(entry.substring(tab + 1));
            ids.add(entry.substring(entry.lastIndexOf(' ', tab) + 1, tab));
        }
        List<String> texts = texts(ids);
        Map<String, String> written = new LinkedHashMap<>();
        for (int i = 0; i < paths.size(); i++) if (paths.get(i).indexOf(NOT_UTF8) < 0) written.put(paths.get(i), texts.get(i));
        List<String> roots = roots();
        List<Link> out = new ArrayList<>();
        for (int i = 0; i < paths.size(); i++) {
            String p = paths.get(i), text = texts.get(i);
            boolean named = p.indexOf(NOT_UTF8) < 0 && text.indexOf(NOT_UTF8) < 0;
            String below = named ? below(text) : null;
            String unread = !named ? "a link whose name or target is not UTF-8: this check cannot tell it from other names, so it cannot read where it leads"
                    : below == null && RUN_FOLDER.matcher(PROC_ROOT.matcher(text).replaceFirst("")).matches() ? "a link to " + text + ", which leads from the folder "
                            + "a test run starts in by a way this check cannot read"
                    : text.startsWith("/") && inCheckout(text, roots) ? "a link to " + text + ", in the working folder: the test runs read the working folder through it, "
                            + "not the commit" : null;
            out.add(new Link(p, named ? leads(p, written, null) : null, below, text, unread));
        }
        LINKS.put(key, List.copyOf(out));
        return LINKS.get(key);
    }

    // The targets of links as written, by their blob ids, in their order: one git cat-file --batch, read by its byte counts, and one git cat-file
    // for each link past a place where that reading does not hold (a target that is not UTF-8 is one).
    static List<String> texts(List<String> ids) {
        List<String> out = new ArrayList<>();
        if (ids.isEmpty()) return out;
        Proc batch = Proc.runWithInput(Ctx.root, String.join("\n", ids) + "\n", 120, "git", "cat-file", "--batch");
        byte[] all = batch.ok() && batch.out().indexOf(NOT_UTF8) < 0 ? batch.out().getBytes(StandardCharsets.UTF_8) : new byte[0];
        int at = 0;
        for (String id : ids) {
            int end = at;
            while (end < all.length && all[end] != '\n') end++;
            String[] head = end < all.length ? new String(all, at, end - at, StandardCharsets.UTF_8).split(" ") : new String[0];
            int size = head.length == 3 && head[0].equals(id) && head[1].equals("blob") && head[2].matches("[0-9]{1,9}") ? Integer.parseInt(head[2]) : -1;
            if (size >= 0 && end + 1 + size < all.length) {
                out.add(new String(all, end + 1, size, StandardCharsets.UTF_8));
                at = end + 2 + size;
            } else {
                at = all.length;
                Proc one = Proc.run(Ctx.root, "git", "cat-file", "blob", id);
                out.add(one.ok() ? one.out() : "");
            }
        }
        return out;
    }

    // Where a link leads in the repository, read as the system reads it: part by part from the link's folder, a part that is a link replaced by
    // where that link leads before the next part is read (so a .. after it goes up from there). Null where it leaves the repository, is absolute
    // (the test runs read it on the machine, not in the commit), is empty or not UTF-8, or does not end within TURNS links; its last part may be a
    // link. through: where given, gets the path of each link followed.
    static String leads(String link, Map<String, String> written, List<String> through) {
        List<String> at = new ArrayList<>();
        Deque<String> parts = new ArrayDeque<>();
        if (!enter(written.get(link), folder(link), at, parts)) return null;
        int turns = 0;
        while (!parts.isEmpty()) {
            String part = parts.pop();
            if (part.isEmpty() || part.equals(".")) continue;
            String here = String.join("/", at);
            if (!at.isEmpty() && written.containsKey(here)) {
                if (++turns > TURNS) return null;
                if (through != null) through.add(here);
                parts.push(part);
                at.remove(at.size() - 1);
                if (!enter(written.get(here), String.join("/", at), at, parts)) return null;
            } else if (part.equals("..")) {
                if (at.isEmpty()) return null;
                at.remove(at.size() - 1);
            } else at.add(part);
        }
        return String.join("/", at);
    }

    // Where a target is read from, and its parts put before those still to be read: from the folder. False where it cannot be placed.
    private static boolean enter(String text, String from, List<String> at, Deque<String> parts) {
        if (text == null || text.isEmpty() || text.indexOf(NOT_UTF8) >= 0 || text.startsWith("/") || text.startsWith("\\") || text.matches("[A-Za-z]:.*")) return false;
        at.clear();
        if (!from.isEmpty()) at.addAll(List.of(from.split("/")));
        String[] mine = text.split("/", -1);
        for (int i = mine.length - 1; i >= 0; i--) parts.push(mine[i]);
        return true;
    }

    // Whether an absolute path leads into the checkout: its path as given or its real path, also behind /proc/self/root.
    private static boolean inCheckout(String text, List<String> roots) {
        String t = PROC_ROOT.matcher(text).replaceFirst("");
        for (String r : roots) if (t.equals(r) || t.startsWith(r + "/")) return true;
        return false;
    }

    // Where a link of a tree leads, read to the end: "=" and a path of the repository, or "?" and the target as written where this check cannot
    // read it. A link whose entry the change leaves as it is but whose place is not the same in the two trees is a link the change changes.
    static String place(Link l, List<Link> all) {
        String to = l.target() == null ? null : resolve(l.target(), all);
        return to == null ? "?" + l.written() : "=" + to;
    }

    // The paths of the links followed when a link of a tree is read to the end.
    static List<String> route(Link l, List<Link> all) {
        Map<String, String> written = new LinkedHashMap<>();
        for (Link x : all) if (x.path().indexOf(NOT_UTF8) < 0) written.put(x.path(), x.written());
        List<String> through = new ArrayList<>();
        String to = leads(l.path(), written, through);
        if (to != null) resolve(to, all, through);
        return through;
    }

    // The links whose entries the change leaves as they are while where they lead changes, each with the changed paths on its way in either tree
    // (the links followed, and the folders above them, that the change adds, edits or deletes).
    static Map<String, List<String>> moved(Change change, List<Link> before, List<Link> after) {
        Set<String> changed = new HashSet<>();
        for (Change.File f : change.files) changed.add(f.path());
        Map<String, Link> then = new LinkedHashMap<>();
        for (Link l : before) then.put(l.path(), l);
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Link now : after) {
            Link was = then.get(now.path());
            if (was == null || changed.contains(now.path()) || !was.written().equals(now.written()) || place(was, before).equals(place(now, after))) continue;
            Set<String> via = new LinkedHashSet<>();
            for (List<String> way : List.of(route(was, before), route(now, after))) {
                for (String p : way) {
                    for (String up = p; !up.isEmpty(); up = folder(up)) if (changed.contains(up)) via.add(up);
                }
            }
            out.put(now.path(), List.copyOf(via));
        }
        return out;
    }

    // The path below a folder a test run starts in, or a folder above it, that a target /proc/self/cwd/... names: as a run may start in any folder,
    // a .. before the first name goes to another such folder and is left out, and so is a "."; null where it is no such target or a .. follows a
    // name.
    static String below(String text) {
        Matcher m = RUN_FOLDER.matcher(PROC_ROOT.matcher(text).replaceFirst(""));
        if (!m.matches()) return null;
        List<String> out = new ArrayList<>();
        for (String part : (m.group(1) == null ? "" : m.group(1)).split("/")) {
            if (part.equals("..") && !out.isEmpty()) return null;
            if (!part.isEmpty() && !part.equals(".") && !part.equals("..")) out.add(part);
        }
        return String.join("/", out);
    }

    // The checkout's path as given and its real path, as the system writes them.
    private static List<String> roots() {
        Set<String> out = new LinkedHashSet<>();
        out.add(Ctx.root.toAbsolutePath().normalize().toString().replace('\\', '/'));
        try {
            out.add(Ctx.root.toRealPath().toString().replace('\\', '/'));
        } catch (IOException e) {
            // the path as given is enough
        }
        out.removeIf(r -> !r.startsWith("/") || r.equals("/"));
        return List.copyOf(out);
    }

    private static String blob(String tree, String path) {
        Proc p = Proc.run(Ctx.root, "git", "cat-file", "-p", tree + ":" + path);
        return p.ok() ? p.out() : null;
    }

    private static List<String> files(String tree, String... patterns) {
        List<String> cmd = new ArrayList<>(List.of("git", "diff-tree", "-r", "-z", "--name-only", "--no-renames", Change.emptyTree(), tree, "--"));
        cmd.addAll(List.of(patterns));
        Proc p = Proc.run(Ctx.root, cmd.toArray(new String[0]));
        if (!p.ok()) throw new UsageException("git diff-tree failed: " + p.err().strip());
        List<String> out = new ArrayList<>();
        for (String name : p.out().split("\0")) if (!name.isEmpty()) out.add(name);
        return out;
    }

    static String folder(String path) {
        int at = path.lastIndexOf('/');
        return at < 0 ? "" : path.substring(0, at);
    }

    // Every includeBuild call of a script, outside comments and strings (Groovy's slashy strings and Kotlin's nested comments taken as such). In a
    // settings file, an argument that is a plain relative path, or file() of one, names a folder taken from the settings file's folder; any other
    // argument (a variable, a call, a string with a template, an absolute path) is unread, and so is every call in another script. A folder outside
    // the repository, and the folder of the settings file or one above it (a sample that includes the build it shows), are not taken. Then every
    // includeBuild the reading passed over, in what it took for a comment or a string, that looks like a call: its plain path may be a build.
    static void read(String settings, String text, Set<Included> included, Set<Included> maybe, Set<Unread> unread) {
        boolean kts = lower(settings).endsWith(".kts");
        Set<Integer> code = new HashSet<>();
        int n = text.length();
        for (int i = 0; i < n;) {
            char c = text.charAt(i);
            if (text.startsWith("//", i)) i = lineEnd(text, i);
            else if (text.startsWith("/*", i)) i = commentEnd(text, i, kts);
            else if (!kts && text.startsWith("$/", i)) i = dollarSlashyEnd(text, i);
            else if (text.startsWith("'''", i) || text.startsWith("\"\"\"", i)) {
                int end = text.indexOf(text.substring(i, i + 3), i + 3);
                i = end < 0 ? n : end + 3;
            } else if (c == '\'' || c == '"') i = stringEnd(text, i);
            else if (Character.isJavaIdentifierStart(c)) {
                int end = i;
                while (end < n && Character.isJavaIdentifierPart(text.charAt(end))) end++;
                if (text.substring(i, end).equals("includeBuild")) {
                    code.add(i);
                    take(settings, text, i, end, included, unread, null);
                }
                i = end;
            } else i++;
        }
        for (Matcher w = WORD.matcher(text); w.find();) {
            if (code.contains(w.start())) continue;
            int j = w.end();
            if (j < n && (text.charAt(j) == '\'' || text.charAt(j) == '"')) {
                int k = spaces(text, j + 1, false);
                if (k < n && text.charAt(k) == '(') j = k;
            }
            int k = spaces(text, j, false);
            if (k < n && "('\"".indexOf(text.charAt(k)) >= 0) take(settings, text, w.start(), j, maybe, unread, "which " + settings + " names with includeBuild where this check reads a comment or a string");
        }
    }

    private static void take(String settings, String text, int start, int end, Set<Included> into, Set<Unread> unread, String hidden) {
        String folder = argument(text, end);
        String call = text.substring(start, lineEnd(text, start)).strip();
        if (folder == null || !settingsFile(settings)) {
            unread.add(new Unread(settings, call.length() > 80 ? call.substring(0, 77) + "..." : call));
            return;
        }
        String home = folder(settings);
        String at = normal(home.isEmpty() ? folder : home + "/" + folder);
        if (at == null || under(lower(home), lower(at))) return;
        into.add(new Included(at, "in " + at + ", " + (hidden != null ? hidden : "a build that " + settings + " includes")));
    }

    // The end of a block comment that begins at i; in Kotlin block comments nest.
    private static int commentEnd(String text, int i, boolean nest) {
        int depth = 0;
        for (int j = i; j < text.length() - 1; j++) {
            if (text.startsWith("/*", j) && (nest || depth == 0)) {
                depth++;
                j++;
            } else if (text.startsWith("*/", j)) {
                if (--depth == 0) return j + 2;
                j++;
            }
        }
        return text.length();
    }

    // The end of a Groovy dollar-slashy string $/ ... /$, in which $$ and $/ are escapes.
    private static int dollarSlashyEnd(String text, int i) {
        for (int j = i + 2; j < text.length() - 1; j++) {
            if (text.startsWith("$$", j) || text.startsWith("$/", j)) j++;
            else if (text.startsWith("/$", j)) return j + 2;
        }
        return text.length();
    }

    // The folder an includeBuild call names, or null where its argument is not plain text: includeBuild 'x', includeBuild('x'), includeBuild(file("x")).
    private static String argument(String text, int i) {
        i = spaces(text, i, false);
        boolean paren = i < text.length() && text.charAt(i) == '(';
        if (paren) i = spaces(text, i + 1, true);
        boolean file = text.startsWith("file", i) && !(i + 4 < text.length() && Character.isJavaIdentifierPart(text.charAt(i + 4)));
        if (file) {
            i = spaces(text, i + 4, false);
            if (i >= text.length() || text.charAt(i) != '(') return null;
            i = spaces(text, i + 1, true);
        }
        int end = i < text.length() && (text.charAt(i) == '\'' || text.charAt(i) == '"') && !text.startsWith("'''", i) && !text.startsWith("\"\"\"", i) ? stringEnd(text, i) : -1;
        if (end < 0 || text.charAt(end - 1) != text.charAt(i) || end - 1 == i) return null;
        String value = text.substring(i + 1, end - 1);
        if (text.charAt(i) == '"') value = ROOT.matcher(value).replaceFirst("");
        if (value.contains("\\") || value.contains("$") || value.isBlank() || value.startsWith("/") || value.matches("[A-Za-z]:.*")) return null;
        i = end;
        if (file) {
            i = spaces(text, i, true);
            if (i >= text.length() || text.charAt(i) != ')') return null;
            i++;
        }
        if (paren) {
            i = spaces(text, i, true);
            return i < text.length() && text.charAt(i) == ')' ? value : null;
        }
        i = spaces(text, i, false);
        return i >= text.length() || "\n\r;}".indexOf(text.charAt(i)) >= 0 || text.startsWith("//", i) || text.startsWith("/*", i) || text.startsWith("*/", i) ? value : null;
    }

    private static int spaces(String text, int i, boolean lines) {
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t' || lines && (text.charAt(i) == '\n' || text.charAt(i) == '\r'))) i++;
        return i;
    }

    private static int lineEnd(String text, int i) {
        int end = text.indexOf('\n', i);
        return end < 0 ? text.length() : end;
    }

    // The end of a one-line string that begins at i: after its closing quote, or at the end of its line where it does not close there.
    private static int stringEnd(String text, int i) {
        char q = text.charAt(i);
        for (int j = i + 1; j < text.length(); j++) {
            char c = text.charAt(j);
            if (c == '\\') j++;
            else if (c == q) return j + 1;
            else if (c == '\n') return j;
        }
        return text.length();
    }

    // A path of the repository with . and .. taken out, or null where it leaves the repository.
    private static String normal(String path) {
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
