package sdlc.guard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Locks;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.util.Fs;
import sdlc.util.GitQuote;
import sdlc.util.Glob;
import sdlc.util.SafeOut;
import sdlc.util.ShellWords;

public final class FileRules {
    private static final Set<String> PATH_KEYS = Set.of("filePath", "file_path", "path", "filename", "file", "target_file", "targetFile", "uri", "dirPath", "directory", "notebook_path", "notebookPath");
    // Codex trims a header line before it reads it, by Unicode's white space: an indented "*** Add File:" names a file too.
    private static final int PATCH_LINES = Pattern.MULTILINE | Pattern.UNIX_LINES | Pattern.UNICODE_CHARACTER_CLASS;
    private static final Pattern PATCH_FILE = Pattern.compile("^[\\s&&[^\n]]*\\*\\*\\* (?:Update|Add|Delete) File: (.+?)[\\s&&[^\n]]*$", PATCH_LINES);
    private static final Pattern MOVE_FILE = Pattern.compile("^[\\s&&[^\n]]*\\*\\*\\* Move to: (.+?)[\\s&&[^\n]]*$", PATCH_LINES);
    // What Codex's apply_patch takes: the patch, or the patch in a heredoc.
    private static final Pattern PATCH = Pattern.compile("\\s*(?:<<\\S+[^\\S\n]*\n\\s*)?\\*\\*\\* Begin Patch\\s*\n.*", Pattern.DOTALL | Pattern.UNICODE_CHARACTER_CLASS);

    private final Guard g;
    private final Predicate<String> credential, secret;

    FileRules(Guard g) {
        this.g = g;
        credential = anyCase(g.cfg.list("paths.secret"));
        secret = credential.or(anyCase(g.cfg.list("paths.hidden")));
    }

    // Where the disk ignores letter case (macOS, Windows), .ENV is .env and agents.md is AGENTS.md: a list of names is read in small
    // letters too.
    Predicate<String> anyCase(List<String> globs) {
        // a folder Secrets is often a package or a page of a project's own, so that one folder pattern keeps its case
        Predicate<String> typed = Glob.matching(globs), small = Glob.matching(globs.stream().filter(s -> !s.equals("**/secrets/**")).map(s -> s.toLowerCase(Locale.ROOT)).toList());
        return path -> typed.test(path) || ignoresCase() && small.test(path.toLowerCase(Locale.ROOT));
    }

    List<String> otherReadings(String path) {
        List<String> out = new ArrayList<>();
        try {
            String clean = path.replace('\\', '/');
            if (clean.isBlank() || clean.startsWith("~") || clean.startsWith("-") || Path.of(clean).isAbsolute()) return out;
            List<Path> bases = g.folders.bases();
            if (bases.size() == 1 && !clean.startsWith("../")) return out;
            String primary = relative(path);
            List<Path> candidates = new ArrayList<>();
            for (Path dir : bases) candidates.add(dir.resolve(clean).normalize());
            for (String s = clean; s.startsWith("../"); ) {
                s = s.substring(3);
                if (!s.isEmpty() && !s.equals("..")) candidates.add(g.root.resolve(s).normalize());
            }
            for (Path abs : candidates) {
                if (!abs.startsWith(g.root)) continue;
                String rel = Fs.relative(g.root, abs);
                if (!rel.isEmpty() && !rel.equals(primary) && !out.contains(rel)) out.add(rel);
            }
        } catch (RuntimeException e) {
        }
        return out;
    }

    public static List<String> paths(Map<String, Object> args) {
        Set<String> out = new LinkedHashSet<>();
        collect(args, out);
        return new ArrayList<>(out);
    }

    private static void collect(Object node, Set<String> out) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                Object v = e.getValue();
                if (PATH_KEYS.contains(String.valueOf(e.getKey())) && v instanceof String s && (!s.isBlank() || SafeOut.breaksLine(s))) out.add(s.startsWith("file://") ? s.substring(7) : s);
                else if (v instanceof String s && s.contains("*** ")) patchPaths(s, out);
                else collect(v, out);
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) collect(item, out);
        }
    }

    /** Whether the text is a patch for the apply_patch tool, which writes files and runs nothing. */
    public static boolean isPatch(String text) {
        return PATCH.matcher(text).matches();
    }

    private static void patchPaths(String patch, Set<String> out) {
        for (Pattern p : List.of(PATCH_FILE, MOVE_FILE)) {
            Matcher m = p.matcher(patch);
            while (m.find()) out.add(m.group(1).strip());
        }
    }

    public String relative(String path) {
        try {
            try {
                return below(path);
            } catch (java.nio.file.InvalidPathException e) { // *.ts after cd src names files of src on Windows too
                return Folders.typed(below(Folders.valid(path)));
            }
        } catch (RuntimeException e) {
            return path.replace('\\', '/');
        }
    }

    private String below(String path) {
        Path abs = g.folders.resolve(path).normalize();
        if (!abs.startsWith(g.root)) {
            Path real = realish(abs, 0);
            if (real.startsWith(g.root)) abs = real;
        }
        return Fs.relative(g.root, abs);
    }

    private Path realish(Path abs, int depth) {
        for (var link : g.folders.links().entrySet()) {
            if (depth < 8 && abs.startsWith(link.getKey())) return realish(g.folders.physical(link.getValue().resolve(link.getKey().relativize(abs))).normalize(), depth + 1);
        }
        Path existing = Folders.existing(abs);
        if (existing == null) return abs;
        try {
            Path rest = existing.relativize(abs);
            if (Files.isSymbolicLink(existing) && !Files.exists(existing) && depth < 8) {
                Path up = existing.getParent();
                Path parent = up == null ? existing : up.toRealPath();
                return realish(g.folders.physical(parent.resolve(Files.readSymbolicLink(existing))).normalize(), depth + 1).resolve(rest).normalize();
            }
            return existing.toRealPath().resolve(rest).normalize();
        } catch (IOException e) {
            return abs;
        }
    }

    List<String> writeTargets(String path) {
        String rel = relative(path);
        List<String> out = new ArrayList<>(List.of(rel));
        try {
            Path abs = g.folders.resolve(path).normalize(), written = g.folders.asWritten(path).normalize();
            Path realRoot = g.root.toRealPath();
            // Write and Edit may go by the words alone, over no link: that place is judged as well. The one reached stays last.
            if (!written.equals(abs)) {
                out.add(Fs.relative(g.root, written));
                out.add(fromRoot(realish(written, 0), realRoot));
            }
            String real = fromRoot(realish(abs, 0), realRoot);
            if (out.size() > 1 || !real.equals(rel)) out.add(real);
        } catch (IOException | RuntimeException e) {
        }
        return out;
    }

    private String fromRoot(Path real, Path realRoot) {
        return Fs.relative(real.startsWith(realRoot) ? realRoot : g.root, real);
    }

    private static final Pattern DIFF_PAIR = Pattern.compile("^--- ([^\\t\\n]+)[^\\n]*\\n\\+\\+\\+ ([^\\t\\n]+)", Pattern.MULTILINE);
    private static final Pattern DIFF_RENAME = Pattern.compile("^(?:rename (?:from|to|old|new)|copy (?:from|to)) (.+)$", Pattern.MULTILINE | Pattern.UNIX_LINES);
    // The lines git reads after "diff --git" until the first line it does not know (apply.c, parse_git_diff_header).
    private static final List<String> GIT_HEADER = List.of("--- ", "+++ ", "old mode ", "new mode ", "deleted file mode ", "new file mode ", "copy from ", "copy to ",
            "rename old ", "rename new ", "rename from ", "rename to ", "similarity index ", "dissimilarity index ", "index ");

    // Every name a patch may write: each name as git reads it (quoted names decoded, a CR at the line end dropped), and as the guard read it before.
    public static List<String> diffTargets(String patch, int strip) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = DIFF_PAIR.matcher(patch);
        while (m.find()) {
            for (int g = 1; g <= 2; g++) out.addAll(diffNames(m.group(g), strip, true));
        }
        Matcher r = DIFF_RENAME.matcher(patch);
        while (r.find()) {
            out.addAll(diffNames(r.group(1), 0, false));
            if (strip > 1) out.addAll(diffNames(r.group(1), strip - 1, false));
        }
        String[] lines = patch.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].startsWith("diff --git ")) continue;
            out.addAll(headerNames(noCr(lines[i].substring("diff --git ".length())), strip >= 0 ? strip : 1));
            for (int j = i + 1; j < lines.length; j++) {
                String line = noCr(lines[j]);
                String key = GIT_HEADER.stream().filter(line::startsWith).findFirst().orElse(null);
                if (key == null) break;
                String value = line.substring(key.length());
                if (key.startsWith("---") || key.startsWith("+++")) out.addAll(diffNames(value.startsWith("\"") || !value.contains("\t") ? value : value.substring(0, value.indexOf('\t')), strip, true));
                else if (key.startsWith("rename") || key.startsWith("copy")) out.addAll(diffNames(value, strip > 0 ? strip - 1 : 0, false));
            }
        }
        return new ArrayList<>(out);
    }

    private static List<String> diffNames(String raw, int strip, boolean prefixed) {
        List<String> names = new ArrayList<>();
        if (raw.startsWith("\"")) {
            String name = GitQuote.unquote(raw);
            names.add(name == null ? raw.trim() : name);
        } else {
            names.add(noCr(raw));
            names.add(raw.trim());
        }
        List<String> out = new ArrayList<>();
        for (String f : names) {
            if (f.equals("/dev/null")) continue;
            int n = strip >= 0 ? strip : prefixed && (f.startsWith("a/") || f.startsWith("b/")) ? 1 : 0;
            for (int i = 0; i < n && f.contains("/"); i++) f = f.substring(f.indexOf('/') + 1);
            out.add(f);
        }
        return out;
    }

    // The name of "diff --git A B", read as git reads it (apply.c, git_header_name): both sides must name one path.
    private static List<String> headerNames(String rest, int strip) {
        List<String> out = new ArrayList<>();
        if (rest.startsWith("\"")) {
            int end = GitQuote.end(rest);
            String first = treePath(GitQuote.unquote(rest), strip);
            if (end < 0 || first == null) return out;
            out.add(first);
            String second = rest.substring(end).stripLeading();
            String other = treePath(second.startsWith("\"") ? GitQuote.unquote(second) : second, strip);
            if (other != null) out.add(other);
            return out;
        }
        String name = treePath(rest, strip);
        if (name == null) return out;
        int quote = name.indexOf('"');
        if (quote >= 0) {
            String other = treePath(GitQuote.unquote(name.substring(quote)), strip);
            if (other != null) out.add(other);
            return out;
        }
        for (int len = 0; len < name.length(); len++) {
            if (name.charAt(len) != ' ' && name.charAt(len) != '\t') continue;
            int slash = name.indexOf('/', len);
            for (int k = 1; slash >= 0 && k < strip; k++) slash = name.indexOf('/', slash + 1);
            if (slash >= 0 && name.substring(slash + 1).equals(name.substring(0, len))) out.add(name.substring(0, len));
        }
        return out;
    }

    private static String treePath(String path, int strip) {
        if (path == null) return null;
        if (strip == 0) return path.startsWith("/") ? null : path;
        int at = -1;
        for (int k = 0; k < strip; k++) {
            at = path.indexOf('/', at + 1);
            if (at <= 0) return null;
        }
        return path.substring(at + 1);
    }

    private static String noCr(String line) {
        int end = line.length();
        while (end > 0 && line.charAt(end - 1) == '\r') end--;
        return line.substring(0, end);
    }

    public synchronized boolean isCredential(String path) {
        return matches(credential, path);
    }

    public synchronized boolean isSecret(String path) {
        return matches(secret, path) || otherReadings(path).stream().anyMatch(secret);
    }

    // Each guard owns its matchers. Check other possible working directories only for the full secret policy.
    private boolean matches(Predicate<String> test, String path) {
        String clean = path.replace('\\', '/'), rel = relative(path);
        return test.test(rel) || !clean.equals(rel) && test.test(clean) || test.test("x/" + Fs.fileName(clean));
    }

    boolean isSecretWord(String word, boolean opened) {
        if (word.startsWith("-") && !word.contains("=")) return false;
        String v = word.contains("=") ? word.substring(word.indexOf('=') + 1) : word;
        if (v.isBlank()) return false;
        List<String> variants = ShellWords.braces(v);
        if (variants.size() > 1) return variants.stream().anyMatch(w -> isSecretWord(w, opened));
        String path = v.replace("~", System.getProperty("user.home"));
        if (isGlob(path)) {
            List<Path> hits = expandGlob(path);
            return hits == null || hits.stream().anyMatch(h -> !Files.isDirectory(h) && isSecret(h.toString()));
        }
        boolean link = isLink(path);
        if (!(v.contains("/") || v.contains("\\") || v.contains(".") || link || opened && isFileHere(path))) return false;
        return isSecret(path) || writeTargets(path).stream().anyMatch(this::isSecret);
    }

    // cat id_rsa, or cd /etc && cat shadow: a bare word that is opened and is a file where the line stands names that file.
    private boolean isFileHere(String word) {
        try {
            return Files.isRegularFile(g.folders.standIn(word));
        } catch (RuntimeException e) {
            return false;
        }
    }

    // A link that is on the disk, or one the line makes.
    boolean isLink(String word) {
        try {
            Path at = g.folders.standIn(word).normalize();
            return g.folders.links().containsKey(at) || Files.isSymbolicLink(at);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static final Pattern WILDCARDS = Pattern.compile("[*?\\[\\]]");
    private static final Set<String> WALK_SKIP = Set.of(".git", "node_modules", "target", "build", "dist", "coverage", ".next");
    private static final int WALK_LIMIT = 50_000;

    public static boolean isGlob(String word) {
        return firstGlob(word) >= 0;
    }

    static int firstGlob(String word) {
        for (int i = 0; i < word.length(); i++) if ("*?[".indexOf(word.charAt(i)) >= 0) return i;
        return -1;
    }

    // Literal paths and shell globs use the same possible working folders. Only a
    // glob treats backslashes as separators and skips hidden files unless the pattern starts with a dot.
    // expandGlob reads a pattern in every folder the line visits, so that a cd hides no file from a refusal. Whether the shell, standing
    // where it is, finds this match is what a question goes by.
    boolean matchedHere(String pattern, Path hit) {
        String path = pattern.replace('\\', '/');
        int wildcard = firstGlob(path);
        return wildcard < 0 || hit.startsWith(g.folders.resolve(path.substring(0, Math.max(0, path.lastIndexOf('/', wildcard)))).normalize());
    }

    List<Path> expandGlob(String word) {
        int wildcard = firstGlob(word);
        boolean glob = wildcard >= 0;
        String path = glob ? word.replace('\\', '/') : word;
        int slash = glob ? path.lastIndexOf('/', wildcard) : -1;
        String fixed = glob ? path.substring(0, Math.max(0, slash)) : path;
        List<Path> roots;
        try {
            boolean absolute = path.startsWith("/") || Path.of(glob ? WILDCARDS.matcher(path).replaceAll("x") : path).isAbsolute();
            if (absolute) roots = List.of(Path.of(fixed.isEmpty() ? "/" : fixed));
            else roots = g.folders.bases().stream().map(dir -> g.folders.physical(dir.resolve(fixed)).normalize()).toList();
        } catch (RuntimeException e) {
            return List.of();
        }
        if (!glob) return roots;
        String rest = path.substring(slash + 1);
        String[] parts = (rest.contains("**") ? rest.replaceAll("\\*+", "*") : rest).split("/");
        // Compile lazily: an invalid later segment must not hide an earlier overflow.
        PathMatcher[] matchers = new PathMatcher[parts.length];
        Set<Path> out = new LinkedHashSet<>();
        folders: for (Path base : roots) {
            List<Path> current = List.of(base);
            for (int i = 0; i < parts.length && !current.isEmpty(); i++) {
                String part = parts[i];
                if (part.isEmpty() || part.equals(".")) continue;
                if (part.equals("..")) {
                    current = current.stream().map(dir -> g.folders.physical(dir.resolve(part)).normalize()).toList();
                    continue;
                }
                try {
                    if (matchers[i] == null) matchers[i] = base.getFileSystem().getPathMatcher("glob:" + part);
                } catch (RuntimeException e) {
                    continue folders;
                }
                PathMatcher matcher = matchers[i];
                boolean dot = part.startsWith(".");
                List<Path> next = new ArrayList<>();
                for (Path dir : current) {
                    if (!Files.isDirectory(dir)) continue;
                    try (var files = Files.list(dir)) {
                        files.filter(f -> {
                            Path name = f.getFileName();
                            return name != null && (dot || !name.toString().startsWith(".")) && matcher.matches(name);
                        }).limit(WALK_LIMIT + 1L - next.size()).forEach(next::add);
                    } catch (IOException ignored) {
                    }
                    if (next.size() > WALK_LIMIT) return null;
                }
                current = next;
            }
            if (roots.size() == 1) return current;
            out.addAll(current);
        }
        return new ArrayList<>(out);
    }

    boolean dirHoldsSecret(Path dir) {
        if (!Files.isDirectory(dir)) return false;
        boolean[] found = {false};
        int[] seen = {0};
        try {
            Files.walkFileTree(dir, new java.nio.file.SimpleFileVisitor<>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(Path d, java.nio.file.attribute.BasicFileAttributes a) {
                    if (!d.equals(dir) && WALK_SKIP.contains(String.valueOf(d.getFileName()))) return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes a) {
                    if (++seen[0] > WALK_LIMIT || isSecret(f.toString())) {
                        found[0] = true;
                        return java.nio.file.FileVisitResult.TERMINATE;
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(Path f, IOException e) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            return true;
        }
        return found[0];
    }

    public Path safeInput(String file) {
        Path p = Path.of(file);
        if (!Files.isRegularFile(p)) throw new UsageException("no such file: " + file);
        Path real;
        try {
            real = p.toRealPath();
        } catch (IOException e) {
            throw new UsageException("cannot read " + file + ": " + e.getMessage());
        }
        if (isSecret(file) || isSecret(p.toAbsolutePath().normalize().toString()) || isSecret(real.toString())) {
            throw new UsageException("Refused: " + file + " holds credentials; the tool never sends secrets anywhere.");
        }
        return p;
    }

    boolean isProtected(String rel, Locks.Snapshot locks) {
        if (listed(rel, locks)) return true;
        if (otherGitSettings(rel)) return true;
        String inGit = inGitFolder(rel);
        if (inGit != null) return otherGitSettings(inGit) || Glob.any(g.cfg.list("paths.protected"), inGit);
        String[] parts = Glob.normalize(rel).split("/", 2); // .GIT/config is .git/config on macOS and Windows
        return !parts[0].equals(".git") && dotGit(parts[0]) && Glob.any(g.cfg.list("paths.protected"), ".git" + (parts.length > 1 ? "/" + parts[1] : ""));
    }

    /** Beside the project or in the home folder, and nothing hidden on the way. Beside comes first: a work tree of Claude Code lies in PROJECT/.claude/worktrees, a hidden place when seen from home. */
    public static boolean openPlace(Path file, Path root, Path home) {
        Path beside = root.getParent();
        Path base = beside != null && beside.getNameCount() > 0 && file.startsWith(beside) ? beside : file.startsWith(home) ? home : null;
        return base != null && java.util.stream.StreamSupport.stream(base.relativize(file).spliterator(), false).noneMatch(p -> p.toString().startsWith("."));
    }

    // By the name as it was typed: report[1].tgz and [id].tsx are names of files too.
    public static boolean isFile(Path root, List<String> rels) {
        return rels.stream().map(rel -> place(root, rel)).anyMatch(file -> file != null && Files.isRegularFile(file));
    }

    static Path place(Path root, String rel) {
        try {
            return root.resolve(rel).normalize();
        } catch (java.nio.file.InvalidPathException e) { // a name Windows holds no file of
            return null;
        }
    }

    // Locked, or a protected path of the settings.
    boolean listed(String rel, Locks.Snapshot locks) {
        return locks.isLocked(rel) || named("paths.protected", rel) && !named("paths.agentWritable", rel);
    }

    private boolean named(String list, String rel) {
        return anyCase(g.cfg.list(list)).test(rel);
    }

    private Boolean ignoresCase;

    private boolean ignoresCase() {
        if (ignoresCase == null) {
            try {
                ignoresCase = Files.isSameFile(g.root.resolve(".agent"), g.root.resolve(".AGENT"));
            } catch (IOException e) {
                ignoresCase = false; // no .AGENT: the disk keeps the two apart
            }
        }
        return ignoresCase;
    }

    // For another reading of a path (y/.git after a cd, read from the root): the git folder of another repository counts only where there is one.
    boolean mayBeProtected(String rel, Locks.Snapshot locks) {
        if (!isProtected(rel, locks)) return false;
        if (listed(rel, locks) || !otherGitSettings(rel)) return true;
        String[] parts = rel.split("/");
        int git = 0;
        while (git < parts.length - 1 && !dotGit(parts[git])) git++;
        return Files.exists(g.root.resolve(String.join("/", List.of(parts).subList(0, git + 1))), java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    boolean otherRepository(String rel) {
        if (otherGitSettings(rel)) return true;
        String inGit = inGitFolder(rel);
        return inGit != null && otherGitSettings(inGit);
    }

    // The git folder of a repository below the project's root, not a file in it.
    static boolean gitFolder(String rel) {
        String name = Glob.normalize(rel);
        return name.indexOf('/') > 0 && dotGit(name.substring(name.lastIndexOf('/') + 1)) && !dotGit(name.substring(0, name.indexOf('/')));
    }

    static String otherRepositoryReason(String rel) {
        return "`" + rel + "` is the git folder or gitfile of another repository in the work tree (a submodule or a repository inside this one). "
                + "git status of this repository can run the programs its settings name, so only a human changes it. Edit the files of the submodule instead, "
                + "and use git submodule to change where it points.";
    }

    // The git folder or gitfile of another repository anywhere in the work tree (a submodule, a repository inside this one) and
    // the submodules' git folders under .git/modules: git status of this repository reads the submodules with their own settings,
    // and runs the programs they name (a clean filter, core.fsmonitor). Not a setting of sdlc.yml, so no list of protected paths drops it.
    static boolean otherGitSettings(String rel) {
        String[] parts = Glob.normalize(rel).split("/");
        if (parts.length == 0 || parts[0].equals("..")) return false;
        for (int i = 0; i < parts.length; i++) {
            if (dotGit(parts[i]) && (i > 0 || parts.length > 1 && parts[1].equalsIgnoreCase("modules"))) return true;
        }
        return false;
    }

    // As git reads a name on the file systems it guards (is_ntfs_dotgit, is_hfs_dotgit): any letter case, trailing dots and spaces,
    // an alternate data stream, and the short name of Windows.
    static boolean dotGit(String name) {
        if (name.length() < 4 || !name.regionMatches(true, 0, ".git", 0, 4) && !name.regionMatches(true, 0, "git~1", 0, 5)) return false;
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (n.indexOf(':') >= 0) n = n.substring(0, n.indexOf(':'));
        n = n.replaceAll("[. ]+$", "");
        return n.equals(".git") || n.equals("git~1");
    }

    // A folder that brings a git folder or gitfile with it when it is copied or moved: itself named so, or one anywhere inside it.
    // UNKNOWN where the guard cannot tell: too many files to look through, or a folder it cannot read.
    enum Brings { NO, YES, UNKNOWN }

    // follow: a copy takes what a link names, a move takes the link itself.
    Brings bringsGit(Path named, boolean follow) {
        Path name = named.normalize().getFileName();
        if (name != null && dotGit(name.toString())) return Brings.YES;
        Path dir = follow ? realish(named.toAbsolutePath().normalize(), 0) : named;
        if (!Files.isDirectory(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return Brings.NO;
        Brings[] found = {Brings.NO};
        int[] seen = {0};
        try {
            Files.walkFileTree(dir, new java.nio.file.SimpleFileVisitor<>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(Path d, java.nio.file.attribute.BasicFileAttributes a) {
                    return visit(d);
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes a) {
                    return visit(f);
                }

                private java.nio.file.FileVisitResult visit(Path p) {
                    if (!p.equals(dir) && dotGit(String.valueOf(p.getFileName()))) found[0] = Brings.YES;
                    else if (++seen[0] > WALK_LIMIT) found[0] = Brings.UNKNOWN;
                    else return java.nio.file.FileVisitResult.CONTINUE;
                    return java.nio.file.FileVisitResult.TERMINATE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(Path f, IOException e) {
                    found[0] = Brings.UNKNOWN;
                    return java.nio.file.FileVisitResult.TERMINATE;
                }
            });
        } catch (IOException e) {
            return Brings.UNKNOWN;
        }
        return found[0];
    }

    String inGitFolder(String rel) {
        try {
            Path abs = g.root.resolve(rel).normalize();
            for (Path git : gitFolders()) {
                if (abs.equals(git) || git.startsWith(abs)) return ".git";
                if (abs.startsWith(git)) return ".git/" + Fs.relative(git, abs);
            }
        } catch (RuntimeException e) {
        }
        return null;
    }

    private List<Path> gitFolders;

    private List<Path> gitFolders() {
        if (gitFolders != null) return gitFolders;
        List<Path> out = new ArrayList<>();
        try {
            Path dot = g.root.resolve(".git");
            if (Files.isRegularFile(dot)) {
                String first = Files.readString(dot).lines().findFirst().orElse("").strip();
                if (first.startsWith("gitdir:")) {
                    Path own = g.root.resolve(first.substring("gitdir:".length()).strip()).normalize();
                    Path shared = own;
                    Path pointer = own.resolve("commondir");
                    if (Files.isRegularFile(pointer)) shared = own.resolve(Files.readString(pointer).strip()).normalize();
                    for (Path p : List.of(shared, own)) {
                        if (out.stream().anyMatch(p::startsWith)) continue;
                        out.add(p);
                        Path real = realish(p, 0);
                        if (!real.equals(p)) out.add(real);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
        }
        gitFolders = out;
        return out;
    }

    // A name with a line break or a control character is refused before any rule reads it: git output read by lines, a message and
    // a list of names cut it in two, so no rule could be sure which file it names.
    Decision oddName(List<String> paths) {
        String root = g.root.toString();
        String rule = "has a line break or a control character in its name (shown as ?). Agents never write, move or delete such a file: give it a name of printable characters.";
        for (String path : paths) {
            if (SafeOut.breaksLine(path.startsWith(root) ? path.substring(root.length()) : path)) return Decision.deny("`" + SafeOut.oneLine(path) + "` " + rule);
            for (String target : writeTargets(path)) {
                if (SafeOut.breaksLine(target)) return Decision.deny("`" + SafeOut.oneLine(path) + "` is a link to `" + SafeOut.oneLine(target) + "`, which " + rule);
            }
        }
        return null;
    }

    // No file name and no argument can hold a NUL: a program cuts the text there or drops the sign, so .agent/local.env<NUL> may read
    // .agent/local.env, and the name that was judged is not the one that is used.
    static final Decision NUL = Decision.deny("it holds a NUL character, which no file name or command can hold, so what would run or be read is not what is written here. Write it without that character.");

    public Decision checkRead(List<String> paths) {
        for (String path : paths) {
            if (path.indexOf('\0') >= 0) return NUL;
            if (isSecret(path) || writeTargets(path).stream().anyMatch(rel -> !path.equals(rel) && isSecret(rel))) return Decision.deny("`" + SafeOut.oneLine(path) + "` holds credentials or hidden test data. Agents never read it.");
        }
        return Decision.allow();
    }

    public Decision checkEdit(List<String> paths) {
        return checkEdit(paths, "", Map.of());
    }

    // With the tool's name and what it was given, an edit of package.json is judged by what it changes.
    public Decision checkEdit(List<String> paths, String tool, Map<String, Object> args) {
        Decision result = Decision.allow();
        String branch = g.branch();
        if (paths.isEmpty()) return result;
        Decision odd = oddName(paths);
        if (odd != null) return odd;
        Locks.Snapshot locks = Locks.current(g.root);
        for (String path : paths) for (String alt : otherReadings(path)) {
            if (isProtected(alt, locks)) return Decision.deny("`" + path + "` may name `" + alt + "`, a guardrail or state file. Use a path from the repository root.");
        }
        for (String path : paths) for (String rel : writeTargets(path)) {
            if (rel.startsWith("..") && g.scratch.below(path) != null) continue; // the agent's own scratch folder
            if (rel.startsWith("..")) {
                String named = g.scratch.named();
                return Decision.deny("`" + path + "` is outside the repository." + (named.isEmpty() ? "" : " Throwaway files belong in the session's scratch folder" + named + "."));
            }
            if (isSecret(path) || !path.equals(rel) && isSecret(rel)) return Decision.deny("`" + rel + "` holds credentials or hidden test data. Agents never touch it.");
            if (otherRepository(rel)) return Decision.deny(otherRepositoryReason(rel));
            if (locks.isLocked(rel)) return Decision.deny("`" + rel + "` is an acceptance test locked by QE (" + Locks.DIR + "). Make the code pass it; if the test is wrong, ask QE to change and lock it again.");
            if (isProtected(rel, locks)) return Decision.deny("`" + rel + "` is a guardrail or state file. Only a human changes it (CODEOWNERS review), or the sdlc tool itself.");
            if (Glob.any(g.cfg.list("paths.agentWritable"), rel)) continue;
            if (g.cfg.isProtectedBranch(branch)) {
                return Decision.deny("you are on protected branch `" + branch + "`. Create a feature branch first: " + g.cfg.ownBranch(" origin/" + g.cfg.baseBranch()));
            }
            result = result.strictest(scope(rel, () -> Manifest.harmless(g, path, rel, tool, args)));
            if (result.denied()) return result;
        }
        return result;
    }

    Decision scope(String rel) {
        return scope(rel, () -> false);
    }

    private Decision scope(String rel, java.util.function.BooleanSupplier harmless) {
        Work.Task task = g.task();
        boolean ask = Glob.any(g.cfg.list("paths.ask"), rel);
        if (!Glob.any(g.cfg.list("paths.doc"), rel)) {
            if (task == null && Glob.any(g.cfg.list("paths.code"), rel) && g.cfg.codeNeedsTask()) {
                return Decision.deny("no active task on branch `" + (g.branch().isEmpty() ? "(detached)" : g.branch()) + "`. Run java .agent/Sdlc.java tasks list <KEY>, then java .agent/Sdlc.java task start <TASK-KEY>."
                        + " With no tasks, tasks list names the next step. A yes in the chat does not open an edit.");
            }
            if (task != null && !ask && !Glob.any(task.scope(), rel)) {
                return Decision.deny("`" + rel + "` is outside the scope of task " + task.key() + " of story " + task.story() + " (" + String.join(", ", task.scope())
                        + "). If the work truly needs it, stop this edit: a new version of the LLD must name it, and a person approves that version. The implementer reports BLOCKED; the author of a one-page ticket corrects the page itself.");
            }
        }
        // The approved design can give this very file to the task by name.
        if (ask && (task == null || !task.scope().contains(rel)) && !harmless.getAsBoolean()) {
            return Decision.ask("`" + rel + "` changes the build, dependencies, lint/test configuration or the database. Approve only if the task needs it."
                    + (rel.equals("package.json") ? " An edit of only its version or of a text such as its description needs no question." : ""));
        }
        return Decision.allow();
    }
}
