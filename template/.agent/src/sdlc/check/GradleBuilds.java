package sdlc.check;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;

// Gradle build logic that a file's name does not show: the builds that settings files include with includeBuild.
final class GradleBuilds {
    private GradleBuilds() {}

    // Build logic by its name, at any depth: buildSrc, Gradle scripts (script plugins, precompiled script plugins, init scripts), version catalogs.
    static final Pattern NAMED = Pattern.compile("(?:.*/)?(?:buildSrc/.*|[^/]*\\.gradle(?:\\.kts|\\.dcl)?|[^/]*\\.versions\\.toml)");

    private static final Pattern SETTINGS = Pattern.compile("(?:.*/)?settings\\.gradle(?:\\.kts|\\.dcl)?");
    private static final Pattern SCRIPT = Pattern.compile("(?:.*/)?(?:build|settings)\\.gradle[^/]*");
    private static final Pattern ROOT = Pattern.compile("^\\$(?:\\{(?:rootDir|settingsDir)}|rootDir|settingsDir)/");

    // A folder a settings file includes, by the path of that settings file.
    record Included(String folder, String settings) {}

    // A settings file that includes a build at a place the check cannot read as a folder, with the call as written.
    record Unread(String settings, String call) {}

    record Logic(List<Included> included, List<Unread> unread, Set<String> builds) {
        Included including(String path) {
            for (Included i : included) if (path.startsWith(i.folder() + "/")) return i;
            return null;
        }

        // The settings file whose unread build may hold the file: the file is in a folder with a build or settings script of its own, other than the
        // folder of that settings file and the folders above it, which are the build that does the including.
        Unread mayHold(String path) {
            for (Unread u : unread) {
                String home = settingsFile(u.settings()) ? folder(u.settings()) : "";
                for (String b : builds) if (!b.isEmpty() && path.startsWith(b + "/") && !b.equals(home) && !home.startsWith(b + "/")) return u;
            }
            return null;
        }
    }

    static boolean settingsFile(String path) {
        return SETTINGS.matcher(path).matches();
    }

    // The settings files and other Gradle scripts that name includeBuild, as they are before the change and after it. A script that is not a
    // settings file includes a build for the settings file that applies it, from that file's folder, which is not followed: what it includes is unread.
    static Logic of(Change change) {
        Set<Included> included = new LinkedHashSet<>();
        Set<Unread> unread = new LinkedHashSet<>();
        for (String tree : List.of(change.base, change.head)) {
            Proc grep = Proc.run(Ctx.root, "git", "grep", "-l", "-z", "-F", "-e", "includeBuild", tree, "--", "*.gradle", "*.gradle.kts", "*.gradle.dcl");
            if (!grep.ok() && grep.code() != 1) throw new UsageException("git grep failed: " + grep.err().strip());
            for (String hit : grep.out().split("\0")) {
                if (!hit.startsWith(tree + ":")) continue;
                String script = hit.substring(tree.length() + 1);
                Proc p = Proc.run(Ctx.root, "git", "cat-file", "blob", tree + ":" + script);
                if (!p.ok()) throw new UsageException("cannot read " + script + " (git cat-file: " + p.err().strip() + ")");
                read(script, p.out(), included, unread);
            }
        }
        Set<String> builds = new LinkedHashSet<>();
        if (!unread.isEmpty()) {
            for (String tree : List.of(change.base, change.head)) {
                for (String script : files(tree, "*build.gradle*", "*settings.gradle*")) if (SCRIPT.matcher(script).matches()) builds.add(folder(script));
            }
        }
        return new Logic(List.copyOf(included), List.copyOf(unread), builds);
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

    // Every includeBuild call of a script, outside comments and strings. In a settings file, an argument that is a plain relative path, or file() of
    // one, names a folder taken from the settings file's folder; any other argument (a variable, a call, a string with a template, an absolute path)
    // is unread, and so is every call in another script. A folder outside the repository, and the folder of the settings file or one above it (a
    // sample that includes the build it shows), are not taken.
    static void read(String settings, String text, Set<Included> included, Set<Unread> unread) {
        int n = text.length();
        for (int i = 0; i < n;) {
            char c = text.charAt(i);
            if (text.startsWith("//", i)) i = lineEnd(text, i);
            else if (text.startsWith("/*", i)) {
                int end = text.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
            } else if (text.startsWith("'''", i) || text.startsWith("\"\"\"", i)) {
                int end = text.indexOf(text.substring(i, i + 3), i + 3);
                i = end < 0 ? n : end + 3;
            } else if (c == '\'' || c == '"') i = stringEnd(text, i);
            else if (Character.isJavaIdentifierStart(c)) {
                int end = i;
                while (end < n && Character.isJavaIdentifierPart(text.charAt(end))) end++;
                if (text.substring(i, end).equals("includeBuild")) {
                    String folder = argument(text, end);
                    String call = text.substring(i, lineEnd(text, i)).strip();
                    if (folder == null || !settingsFile(settings)) unread.add(new Unread(settings, call.length() > 80 ? call.substring(0, 77) + "..." : call));
                    else {
                        String home = folder(settings);
                        String at = normal(home.isEmpty() ? folder : home + "/" + folder);
                        if (at != null && !at.isEmpty() && !at.equals(home) && !home.startsWith(at + "/")) included.add(new Included(at, settings));
                    }
                }
                i = end;
            } else i++;
        }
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
        return i >= text.length() || "\n\r;}".indexOf(text.charAt(i)) >= 0 || text.startsWith("//", i) || text.startsWith("/*", i) ? value : null;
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
