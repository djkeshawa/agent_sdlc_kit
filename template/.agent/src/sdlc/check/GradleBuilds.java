package sdlc.check;

import static sdlc.check.BuildTrees.folder;
import static sdlc.check.BuildTrees.lineEnd;
import static sdlc.check.BuildTrees.normal;
import static sdlc.check.BuildTrees.stringEnd;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.check.BuildTrees.Link;
import sdlc.check.BuildTrees.Tree;

// Gradle build logic that a file's name does not show: the builds that settings files include with includeBuild, and where links lead.
final class GradleBuilds {
    private GradleBuilds() {}

    // Build logic by its name, at any depth and without regard to case: buildSrc, gradle/, Gradle scripts (script plugins, precompiled script
    // plugins, init scripts), version catalogs, gradle.properties and the wrapper.
    static final Pattern NAMED = Pattern.compile(
            "(?:.*/)?(?:buildSrc/.*|gradle/.*|[^/]*\\.gradle(?:\\.kts|\\.dcl)?|[^/]*\\.versions\\.toml|gradle\\.properties|gradlew[^/]*)", Pattern.CASE_INSENSITIVE);

    private static final Pattern SETTINGS = Pattern.compile("(?:.*/)?settings\\.gradle(?:\\.kts|\\.dcl)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern GRADLE = Pattern.compile("(?is).*\\.gradle(?:\\.kts|\\.dcl)?");
    private static final Pattern SCRIPT = Pattern.compile("(?:.*/)?(?:build|settings)\\.gradle[^/]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern IN_BUILDSRC = Pattern.compile("(?:.*/)?buildSrc/.*", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROOT = Pattern.compile("^\\$(?:\\{(?:rootDir|settingsDir)}|rootDir|settingsDir)/");
    private static final Pattern WORD = Pattern.compile("(?<![\\w$])includeBuild(?![\\w$])");
    static final int MAX_LINKS = 1000;

    // A folder (or file) that counts as build logic, and why, as the verdict says it.
    record Included(String folder, String why) {}

    // A script that includes a build at a place the check cannot read as a folder, with the call as written.
    record Unread(String settings, String call) {}

    // included: build logic; maybe: folders a settings file names with includeBuild where the check took the call for a comment or a string;
    // bounded: links lead from build logic to more folders than this check follows.
    record Logic(List<Included> included, List<Included> maybe, List<Unread> unread, Set<String> builds, boolean bounded) {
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

    private static Included within(Iterable<Included> list, String path) {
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
    static Logic of(BuildTrees trees) {
        Set<Included> included = new LinkedHashSet<>(), maybe = new LinkedHashSet<>();
        Set<Unread> unread = new LinkedHashSet<>();
        Set<Link> links = new LinkedHashSet<>();
        for (Tree side : List.of(trees.base, trees.head)) {
            links.addAll(side.links);
            List<String> scripts = side.grep(GRADLE, List.of("includeBuild"), ":(icase)*.gradle", ":(icase)*.gradle.kts", ":(icase)*.gradle.dcl");
            Map<String, String> texts = side.texts(scripts);
            for (String script : scripts) read(script, texts.get(script), included, maybe, unread);
            for (Link l : side.links) {
                if (!settingsFile(l.path()) || l.target() == null) continue;
                String to = side.resolve(l.target());
                String text = to == null ? null : Tree.blob(side.id + ":" + to);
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
        boolean bounded = follow(included, links);
        if (follow(maybe, links)) bounded = true;
        for (Map.Entry<String, List<String>> e : trees.moved.entrySet()) {
            String p = e.getKey(), name = lower(p.substring(p.lastIndexOf('/') + 1));
            boolean logic = name.equals("buildsrc") || name.equals("gradle") || IN_BUILDSRC.matcher(p).matches() || NAMED.matcher(p).matches()
                    || SCRIPT.matcher(p).matches() || within(included, p) != null;
            if (logic) for (String via : e.getValue()) included.add(new Included(via, "on the way of the link " + p + ", build logic, which leads elsewhere after the change"));
        }
        Set<String> builds = new LinkedHashSet<>();
        if (!unread.isEmpty()) {
            for (Tree side : List.of(trees.base, trees.head)) {
                side.modes.forEach((path, mode) -> {
                    if (!mode.equals("040000") && SCRIPT.matcher(path).matches()) builds.add(folder(path));
                });
            }
        }
        return new Logic(List.copyOf(included), List.copyOf(maybe), List.copyOf(unread), builds, bounded);
    }

    // Where links lead from the folders found: a folder whose path, or a part of it, is a link counts where the link leads too; a link inside such a
    // folder leads to a folder or a file that counts as well. True where it stopped at MAX_LINKS folders with more to follow.
    private static boolean follow(Set<Included> found, Set<Link> links) {
        List<Included> todo = new ArrayList<>(found);
        Set<String> seen = new HashSet<>();
        for (Included i : found) seen.add(lower(i.folder()));
        while (!todo.isEmpty()) {
            if (seen.size() >= MAX_LINKS) return true;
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
        return false;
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
}
