package sdlc.workflow;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

import sdlc.core.Ctx;
import sdlc.util.GitQuote;
import sdlc.util.Glob;
import sdlc.util.Proc;

// The files a build reads, as git would store them. git puts each into an index of a git folder of our own (--info-only stores no
// object), and the print is the mode, hash and name that index holds. That folder's config and info/attributes are ours, and git
// reads no config of the user or the system, so no setting (stat trust, a filter, autocrlf, ident, file mode) changes what is read.
// The index of the last print is kept in .sdlc and only its stat data is reused, under our own config; an entry whose file changed
// in the second the print was made is spoiled first, so a same-size edit with the old file time is read again. Java keeps every
// name as git's bytes and decides how each is read before git runs: where it cannot spell a name, git reads it alone and says
// why it stopped. On any failure, or when unsure, no print matches: no build counts as current for files git did not see.
public final class Fingerprint {
    // The kit's own state and output: never part of the print.
    // The kit's own state and build, and the checkouts Claude Code makes for its agents (git worktrees of this repository, each with its
    // own verify), which no build here reads.
    private static final List<String> ALWAYS = List.of(".sdlc/**", ".agent/.build/**", ".claude/worktrees/**");
    // Build output and logs: left out when untracked; a tracked file there is code like any other.
    private static final List<String> UNTRACKED = List.of("**/target/**", "**/build/**", "**/.gradle/**", "**/out/**", "**/node_modules/**", "**/dist/**",
            "**/coverage/**", "**/.next/**", ".idea/**", "**/*.log", "**/*.iml");
    // The folders of UNTRACKED that a build writes, and the build files beside which such a folder is a build's output. A folder of
    // that name elsewhere (a package demo/build or demo/out) holds code: an untracked source file there counts.
    private static final Set<String> OUTPUT = Set.of("target", "build", ".gradle", "out", "node_modules", "dist", "coverage", ".next");
    private static final List<String> BESIDE = List.of("pom.xml", "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts", "package.json",
            "build.xml");
    // What the build reads whatever excludes of the user say: build files, and code where it is no editor or tool litter.
    private static final List<String> BUILD = List.of("**/pom.xml", ".mvn/**", "mvnw", "mvnw.cmd", "**/build.gradle", "**/build.gradle.kts", "**/settings.gradle",
            "**/settings.gradle.kts", "**/gradle.properties", "gradle/**", "gradlew", "gradlew.bat", "**/package.json", "**/package-lock.json", "**/yarn.lock",
            "**/pnpm-lock.yaml", "**/tsconfig*.json", "**/Makefile", "**/Dockerfile", "**/requirements*.txt", "**/pyproject.toml", "**/setup.py", "**/setup.cfg",
            "**/go.mod", "**/go.sum", "**/Cargo.toml", "**/Cargo.lock", "**/*.csproj", "**/*.sln");
    private static final List<String> SOURCES = List.of("**/*.{java,kt,kts,groovy,scala,clj,js,jsx,ts,tsx,mjs,cjs,vue,svelte,py,go,rs,cs,c,h,cc,cpp,hpp,rb,php,swift,sql}");
    private static final List<String> LITTER_SUFFIXES = List.of("~", ".swp", ".swo", ".swn", ".swx", ".tmp", ".bak", ".orig", ".rej");
    private static final Set<String> LITTER_NAMES = Set.of(".DS_Store", "Thumbs.db", "desktop.ini");
    // The folders python -m venv makes at a venv's top, and pip fills.
    private static final Set<String> VENV_FOLDERS = Set.of("bin", "Scripts", "include", "Include", "lib", "lib64", "Lib", "share");
    private static final Set<String> LITTER_FOLDERS = Set.of("__pycache__", ".venv", "venv", ".tox", ".mypy_cache", ".pytest_cache");
    private static final String PREFIX = "sdlc-verify-git";
    // Whether the index is kept between prints. Not on Windows: git there reads no time that every edit changes (its ctime is
    // the time the file was made), so a same-size edit with the old file time put back would pass for the kept entry.
    public static final boolean KEEPS = java.io.File.separatorChar != '\\';
    private static final int MAX_ALONE = 200;
    private static final long STALE_MILLIS = 60 * 60 * 1000L;
    private static final String OWN_CONFIG = "[core]\n\trepositoryformatversion = 0\n\tbare = false\n\tfileMode = true\n\tsymlinks = true\n\tignoreCase = false\n"
            + "\tprecomposeUnicode = false\n\tprotectNTFS = false\n\tprotectHFS = false\n\tautocrlf = false\n\tsafecrlf = false\n\tfsmonitor = false\n"
            + "\tuntrackedCache = false\n\tsplitIndex = false\n\tcheckStat = default\n\ttrustctime = true\n\tignoreStat = false\n\tsparseCheckout = false\n"
            + "\tbigFileThreshold = 2000m\n[index]\n\tversion = 2\n\tsparse = false\n\tskipHash = false\n\trecordEndOfIndexEntries = false\n"
            + "\trecordOffsetTable = false\n[feature]\n\tmanyFiles = false\n";
    private static final java.nio.charset.Charset NAMES = names();
    // The most files read from an untracked git repository in the work tree.
    private static final int NESTED_FILES = 200_000;

    // Where the throwaway git folders go; null: the system's temporary folder. The self tests set it.
    public static volatile Path tempRoot;

    private Fingerprint() {}

    // hash: the print; built: the names a commit must hold, as they are, to be what was built (the tracked files and the untracked
    // ones the build reads); lines: each name's line; problem: why no print could be made (hash is then random).
    // hidden: what Stop looks at though git status names no code: the untracked code files the user's excludes hide from their own
    // git status, which the print still counts, and each submodule with changes in its work tree or another commit checked out.
    public record Print(String hash, SortedSet<byte[]> built, SortedMap<byte[], String> lines, String problem, SortedSet<byte[]> hidden) {
        public boolean known() {
            return problem == null;
        }
    }

    private record Run(Path own, Map<String, String> mine, Map<String, String> real, long deadline, int budget) {}

    private interface Body<T> {
        T apply(Run run) throws IOException;
    }

    public static Print make(int budgetSeconds) {
        return own(budgetSeconds, Fingerprint::print, e -> unknown("the fingerprint could not be made (" + e + ")"));
    }

    // Which of the print's built files the commit does not hold as they are: up to five names and how many more, "" for none, null
    // when git cannot say. A file whose bytes are not the commit's blob still matches where git would store it so: its line ends
    // turned by the work tree's .gitattributes (text, eol; no filter, ident or encoding), or a Git LFS pointer to exactly its bytes.
    public static String differs(String commit, Print p, int budgetSeconds) {
        return own(budgetSeconds, run -> compare(run, commit, p), e -> null);
    }

    // A throwaway git folder for the body, removed after it, also when the JVM is stopped; old ones of a killed run are swept.
    private static <T> T own(int budgetSeconds, Body<T> body, java.util.function.Function<Exception, T> failed) {
        long deadline = System.nanoTime() + budgetSeconds * 1_000_000_000L;
        Path own = null;
        Thread cleanup = null;
        try {
            Path temp = tempRoot != null ? tempRoot : Path.of(System.getProperty("java.io.tmpdir"));
            own = Files.createTempDirectory(temp, PREFIX);
            sweep(temp, own);
            Path dir = own;
            cleanup = new Thread(() -> {
                ProcessHandle.current().descendants().forEach(ProcessHandle::destroyForcibly);
                remove(dir);
            });
            Runtime.getRuntime().addShutdownHook(cleanup);
            Files.createDirectories(own.resolve("objects"));
            Files.createDirectories(own.resolve("refs"));
            Files.createDirectories(own.resolve("info"));
            Files.writeString(own.resolve("HEAD"), "ref: refs/heads/fingerprint\n");
            Files.writeString(own.resolve("config"), OWN_CONFIG);
            return body.apply(new Run(own, ownEnv(own), env(Map.of("GIT_INDEX_FILE", "", "GIT_NO_REPLACE_OBJECTS", "1")), deadline, budgetSeconds));
        } catch (IOException | RuntimeException e) {
            return failed.apply(e);
        } finally {
            if (cleanup != null) {
                try {
                    Runtime.getRuntime().removeShutdownHook(cleanup);
                } catch (IllegalStateException ignored) {
                }
            }
            if (own != null) remove(own);
        }
    }

    // The environment git runs in for our own folder: its config and index, no other config, messages in English.
    public static Map<String, String> ownEnv(Path own) {
        Map<String, String> mine = env(Map.of("GIT_DIR", own.toString(), "GIT_INDEX_FILE", own.resolve("index").toString(), "GIT_WORK_TREE", "",
                "GIT_COMMON_DIR", "", "GIT_OBJECT_DIRECTORY", "", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "", "GIT_ATTR_SOURCE", "", "GIT_CONFIG_NOSYSTEM", "1",
                "GIT_ATTR_NOSYSTEM", "1"));
        mine.put("LC_ALL", "C");
        mine.put("LANGUAGE", "");
        mine.put("HOME", own.toString());
        mine.put("XDG_CONFIG_HOME", own.toString());
        return mine;
    }

    // The config of the own folder: git reads no other.
    public static String config() {
        return OWN_CONFIG;
    }

    private static String compare(Run run, String commit, Print p) throws IOException {
        Proc.Raw r = git(run, run.real(), null, "ls-tree", "-r", "-z", "--full-tree", commit);
        if (r.code() != 0) return null;
        List<String> user = Ctx.cfg.list("verify.ignore");
        TreeMap<byte[], String[]> tree = new TreeMap<>(Arrays::compareUnsigned);
        for (byte[] entry : split(r.out())) {
            int tab = indexOf(entry, (byte) '\t', 0);
            if (tab < 0) return null;
            String[] f = new String(entry, 0, tab, StandardCharsets.US_ASCII).split(" ");
            if (f.length != 3) continue;
            byte[] name = Arrays.copyOfRange(entry, tab + 1, entry.length);
            String text = GitQuote.name(name);
            if (!Glob.any(ALWAYS, text) && !Glob.any(user, text)) tree.put(name, f);
        }
        // What the user's own git does with the bytes on git add: its line ends (core.autocrlf, core.eol) and, with core.fileMode
        // false, no executable bit read from the work tree (Windows, a mount of NTFS or vfat): a commit made so is the build's.
        Map<String, String> core = core(run);
        boolean modeless = "false".equals(core.get("core.filemode"));
        TreeSet<byte[]> names = new TreeSet<>(p.built());
        names.addAll(tree.keySet());
        List<String> differ = new ArrayList<>();
        List<byte[]> odd = new ArrayList<>();
        for (byte[] name : names) {
            String[] t = tree.get(name);
            String w = p.built().contains(name) ? p.lines().get(name) : null;
            if (t == null || w == null) {
                differ.add(GitQuote.name(name));
                continue;
            }
            String[] f = w.split(" ");
            boolean file = t[0].startsWith("100");
            boolean mode = f.length == 3 && (f[0].equals(t[0]) || modeless && file && f[0].startsWith("100") && !f[0].equals("100000"));
            if (w.equals(t[0] + " " + t[2] + " 0") || mode && f[1].equals(t[2]) && f[2].equals("0") || file && f[0].equals("read") && f[1].equals(t[2])
                    || w.equals("sparse " + t[2] + " " + t[0])) continue;
            if (file && (mode || f[0].equals("read"))) odd.add(name);
            else differ.add(GitQuote.name(name));
        }
        if (!odd.isEmpty()) {
            Map<byte[], String> filters = attribute(run, odd, "filter");
            Map<byte[], String> idents = attribute(run, odd, "ident");
            if (filters == null || idents == null) return null;
            // A .gitattributes in the work tree that the commit does not hold would turn the bytes another way than the commit's own.
            List<String> stray = stray(run, tree);
            if (stray == null) return null;
            if (!stray.isEmpty()) {
                for (byte[] name : odd) differ.add(GitQuote.name(name) + " (read with " + String.join(", ", stray) + ", which the commit does not hold)");
                odd.clear();
            }
            // git's own conversions only (line ends, ident, working-tree-encoding): a clean filter is a program the fingerprint never runs.
            Files.writeString(run.own().resolve("info/attributes"), "* -filter\n");
            ByteArrayOutputStream in = new ByteArrayOutputStream();
            for (byte[] name : odd) {
                in.writeBytes(GitQuote.line(name));
                in.write('\n');
            }
            List<String> args = new ArrayList<>();
            String crlf = core.get("core.autocrlf");
            if (crlf != null && crlf.matches("true|false|input")) args.addAll(List.of("-c", "core.autocrlf=" + crlf));
            String eol = core.get("core.eol");
            if (eol != null && eol.matches("lf|crlf|native")) args.addAll(List.of("-c", "core.eol=" + eol));
            args.addAll(List.of("hash-object", "--stdin-paths"));
            Proc.Raw h = odd.isEmpty() ? new Proc.Raw(0, new byte[0], new byte[0]) : git(run, run.mine(), in.toByteArray(), args.toArray(new String[0]));
            String[] hashes = new String(h.out(), StandardCharsets.US_ASCII).split("\n");
            if (h.code() != 0 || !odd.isEmpty() && hashes.length != odd.size()) return null;
            List<Integer> lfsAt = new ArrayList<>();
            List<String> lfsBlobs = new ArrayList<>();
            List<Path> lfsFiles = new ArrayList<>();
            for (int k = 0; k < odd.size(); k++) {
                if (!filters.getOrDefault(odd.get(k), "unspecified").equals("lfs") || hashes[k].equals(tree.get(odd.get(k))[2])) continue;
                lfsAt.add(k);
                lfsBlobs.add(tree.get(odd.get(k))[2]);
                lfsFiles.add(path(odd.get(k)));
            }
            Set<Integer> held = pointers(run, run.real(), lfsBlobs, lfsFiles);
            if (held == null) return null;
            Set<Integer> pointed = new HashSet<>();
            for (int j : held) pointed.add(lfsAt.get(j));
            for (int k = 0; k < odd.size(); k++) {
                byte[] name = odd.get(k);
                String blob = tree.get(name)[2];
                String filter = filters.getOrDefault(name, "unspecified");
                if (hashes[k].equals(blob) && !"set".equals(idents.get(name)) || pointed.contains(k)) continue;
                if (hashes[k].equals(blob)) {
                    if (gitIds(run, path(name), blob)) continue;
                    differ.add(GitQuote.name(name) + " (git drops the text in its $Id$ on commit)");
                    continue;
                }
                boolean program = !filter.equals("unspecified") && !filter.equals("unset") && !filter.equals("set") && !filter.equals("lfs");
                differ.add(GitQuote.name(name) + (program ? " (its clean filter " + filter + " is a program pre-push does not run: name such files in verify.ignore)" : ""));
            }
        }
        return differ.isEmpty() ? "" : String.join(", ", differ.subList(0, Math.min(5, differ.size()))) + (differ.size() > 5 ? " and " + (differ.size() - 5) + " more" : "");
    }

    // The user's core.autocrlf, core.eol and core.filemode, as their own git reads them (lower case), or none.
    private static Map<String, String> core(Run run) {
        Proc.Raw c = git(run, run.real(), null, "config", "-z", "--get-regexp", "^core\\.(autocrlf|eol|filemode)$");
        return c.code() != 0 ? new HashMap<>() : settings(c.out());
    }

    // core.autocrlf, core.eol and core.filemode as git reads them from git config --get-regexp -z, which lists the levels in the
    // order git reads them: the last that sets one wins, a key with no value or a number is a boolean (true, or not 0), and a value
    // git refuses or does not know leaves the key unset.
    static Map<String, String> settings(byte[] out) {
        Map<String, String> read = new HashMap<>();
        for (byte[] entry : split(out)) {
            String e = new String(entry, StandardCharsets.UTF_8);
            int nl = e.indexOf('\n');
            String key = (nl < 0 ? e : e.substring(0, nl)).toLowerCase(Locale.ROOT);
            String value = nl < 0 ? null : e.substring(nl + 1).strip().toLowerCase(Locale.ROOT);
            String setting = switch (key) {
                case "core.autocrlf" -> "input".equals(value) ? "input" : bool(value);
                case "core.filemode" -> bool(value);
                case "core.eol" -> value != null && value.matches("lf|crlf|native") ? value : null;
                default -> null;
            };
            if (setting == null) read.remove(key);
            else read.put(key, setting);
        }
        return read;
    }

    // Whether the folder has the shape of a Python virtual environment as python -m venv makes it: a pyvenv.cfg, its python
    // (bin/python, or Scripts/python.exe on Windows), its site-packages (lib/python*/site-packages, or Lib/site-packages), and a
    // .gitignore whose every rule is *, so that it hides the folder and nothing else (git skips a UTF-8 BOM at its start).
    private static boolean venv(Path folder) {
        java.nio.file.LinkOption here = java.nio.file.LinkOption.NOFOLLOW_LINKS;
        if (folder == null || !Files.isDirectory(folder, here) || !Files.isRegularFile(folder.resolve("pyvenv.cfg"), here)
                || !Files.isRegularFile(folder.resolve(".gitignore"), here)) return false;
        if (!Files.exists(folder.resolve("bin/python"), here) && !Files.isRegularFile(folder.resolve("Scripts/python.exe"), here)) return false;
        try {
            boolean packages = Files.isDirectory(folder.resolve("Lib/site-packages"), here);
            if (!packages && Files.isDirectory(folder.resolve("lib"), here)) {
                try (java.util.stream.Stream<Path> libs = Files.list(folder.resolve("lib"))) {
                    packages = libs.anyMatch(l -> String.valueOf(l.getFileName()).startsWith("python")
                            && Files.isDirectory(l.resolve("site-packages"), here));
                }
            }
            if (!packages || Files.size(folder.resolve(".gitignore")) > 4096) return false;
            boolean star = false;
            boolean first = true;
            for (String line : Files.readAllLines(folder.resolve(".gitignore"), StandardCharsets.ISO_8859_1)) {
                if (first && line.startsWith("\u00ef\u00bb\u00bf")) line = line.substring(3);
                first = false;
                String rule = line.strip();
                if (rule.isEmpty() || rule.startsWith("#")) continue;
                if (!rule.equals("*")) return false;
                star = true;
            }
            return star;
        } catch (IOException e) {
            return false;
        }
    }

    // The files of an untracked git repository in the work tree (its folder's name, with the / at its end), read by Java: git lists
    // the folder alone. Its .git is left out and links are not followed; null where they cannot be read, or there are too many.
    private static List<byte[]> nested(Path base, byte[] folder) {
        Path top = path(base, Arrays.copyOf(folder, folder.length - 1));
        if (top == null || NAMES == null) return null;
        List<byte[]> out = new ArrayList<>();
        try {
            Files.walkFileTree(top, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), Integer.MAX_VALUE, new java.nio.file.SimpleFileVisitor<>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(Path d, java.nio.file.attribute.BasicFileAttributes a) {
                    Path last = d.getFileName();
                    return last != null && last.toString().equals(".git") ? java.nio.file.FileVisitResult.SKIP_SUBTREE
                            : java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes a) throws IOException {
                    Path last = f.getFileName();
                    if (last != null && last.toString().equals(".git")) return java.nio.file.FileVisitResult.CONTINUE;
                    if (out.size() >= NESTED_FILES) throw new IOException("too many files");
                    byte[] rest = top.relativize(f).toString().replace(java.io.File.separatorChar, '/').getBytes(NAMES);
                    byte[] name = Arrays.copyOf(folder, folder.length + rest.length);
                    System.arraycopy(rest, 0, name, folder.length, rest.length);
                    out.add(name);
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(Path f, IOException e) throws IOException {
                    throw e;
                }
            });
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return out;
    }

    // A boolean of git config as git reads it (yes, on, 1; no, off, 0, and an empty value as false), any other value as it is.
    private static String bool(String value) {
        if (value == null || value.matches("yes|on|true")) return "true";
        if (value.matches("no|off|false|")) return "false";
        // A number, with git's unit suffix k, m or g allowed.
        if (value.matches("[-+]?[0-9]{1,9}[kmg]?")) return Integer.parseInt(value.replaceAll("[kmg]$", "")) != 0 ? "true" : "false";
        return null;
    }

    // Whether every expanded $Id$ in the file is one git writes on checkout (" <hash> ", of this blob or of a blob git holds, as an
    // edit before a commit leaves it): ident turns any text in it back into $Id$ on commit, so the build could read text the commit
    // does not hold.
    private static boolean gitIds(Run run, Path file, String blob) {
        return gitIds(run, run.real(), file, blob);
    }

    private static boolean gitIds(Run run, Map<String, String> env, Path file, String blob) {
        if (file == null) return false;
        byte[] b;
        try {
            b = Files.readAllBytes(file);
        } catch (IOException | OutOfMemoryError e) {
            return false;
        }
        byte[] tag = ("$" + "Id:").getBytes(StandardCharsets.US_ASCII);
        TreeSet<String> other = new TreeSet<>();
        for (int at = indexOf(b, tag, 0); at >= 0; at = indexOf(b, tag, at + 1)) {
            int end = at + tag.length;
            while (end < b.length && b[end] != '$' && b[end] != '\n') end++;
            if (end >= b.length || b[end] != '$') continue;
            String id = new String(b, at + tag.length, end - at - tag.length, StandardCharsets.ISO_8859_1);
            if (id.equals(" " + blob + " ")) continue;
            if (!id.matches(" [0-9a-f]{" + blob.length() + "} ")) return false;
            other.add(id.strip());
        }
        if (other.isEmpty()) return true;
        if (other.size() > 64) return false;
        Proc.Raw c = git(run, env, (String.join("\n", other) + "\n").getBytes(StandardCharsets.US_ASCII), "cat-file", "--batch-check");
        if (c.code() != 0) return false;
        String[] lines = new String(c.out(), StandardCharsets.US_ASCII).split("\n");
        if (lines.length != other.size()) return false;
        for (String line : lines) if (!line.matches("[0-9a-f]+ blob [0-9]+")) return false;
        return true;
    }

    private static int indexOf(byte[] b, byte[] tag, int from) {
        outer:
        for (int i = from; i + tag.length <= b.length; i++) {
            for (int j = 0; j < tag.length; j++) if (b[i + j] != tag[j]) continue outer;
            return i;
        }
        return -1;
    }

    // An attribute of each name, as the work tree's .gitattributes give it (none of the user's or the system's), or null.
    private static Map<byte[], String> attribute(Run run, List<byte[]> names, String attr) throws IOException {
        Files.writeString(run.own().resolve("info/attributes"), "");
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        for (byte[] name : names) {
            in.writeBytes(name);
            in.write(0);
        }
        Proc.Raw a = git(run, run.mine(), in.toByteArray(), "check-attr", "-z", "--stdin", attr);
        if (a.code() != 0) return null;
        List<byte[]> parts = split0(a.out());
        if (parts.size() != 3 * names.size()) return null;
        Map<byte[], String> filters = new TreeMap<>(Arrays::compareUnsigned);
        for (int k = 0; k < parts.size(); k += 3) filters.put(parts.get(k), new String(parts.get(k + 2), StandardCharsets.UTF_8));
        return filters;
    }

    // The .gitattributes files of the work tree, ignored ones too, that the commit does not hold; null when git cannot say.
    private static List<String> stray(Run run, Map<byte[], String[]> tree) {
        Map<String, String> empty = new HashMap<>(run.mine());
        empty.put("GIT_INDEX_FILE", run.own().resolve("none").toString());
        Proc.Raw a = git(run, empty, null, "ls-files", "-z", "-o", "--", ":(glob).gitattributes", ":(glob)**/.gitattributes");
        if (a.code() != 0) return null;
        List<String> stray = new ArrayList<>();
        for (byte[] name : split(a.out())) if (!tree.containsKey(name)) stray.add(GitQuote.name(name));
        return stray;
    }

    // NUL-separated fields, empty ones kept.
    private static List<byte[]> split0(byte[] out) {
        List<byte[]> parts = new ArrayList<>();
        for (int from = 0, end; from < out.length; from = end + 1) {
            end = indexOf(out, (byte) 0, from);
            if (end < 0) end = out.length;
            parts.add(Arrays.copyOfRange(out, from, end));
        }
        return parts;
    }

    private static final java.util.regex.Pattern LFS = java.util.regex.Pattern.compile(
            "version https://git-lfs\\.github\\.com/spec/v1\noid sha256:([0-9a-f]{64})\nsize ([0-9]{1,18})\n");

    // Which blobs are Git LFS pointers to exactly the bytes of their file (sha256 and size): two git processes for all of them, as
    // a submodule or a work tree can hold thousands of LFS files with their real bytes; null where git could not say.
    private static Set<Integer> pointers(Run run, Map<String, String> env, List<String> blobs, List<Path> files) {
        Set<Integer> ok = new HashSet<>();
        if (blobs.isEmpty()) return ok;
        Proc.Raw c = git(run, env, (String.join("\n", blobs) + "\n").getBytes(StandardCharsets.US_ASCII), "cat-file", "--batch-check");
        String[] heads = new String(c.out(), StandardCharsets.US_ASCII).split("\n");
        if (c.code() != 0 || heads.length != blobs.size()) return null;
        LinkedHashSet<String> small = new LinkedHashSet<>();
        for (String h : heads) if (h.matches("[0-9a-f]{40,64} blob [0-9]{1,3}")) small.add(h.substring(0, h.indexOf(' ')));
        Map<String, java.util.regex.Matcher> lfs = new HashMap<>();
        if (!small.isEmpty()) {
            Proc.Raw b = git(run, env, (String.join("\n", small) + "\n").getBytes(StandardCharsets.US_ASCII), "cat-file", "--batch");
            if (b.code() != 0) return null;
            byte[] out = b.out();
            int at = 0;
            for (String want : small) {
                int nl = indexOf(out, (byte) '\n', at);
                if (nl < 0) return null;
                String[] h = new String(out, at, nl - at, StandardCharsets.US_ASCII).split(" ");
                if (h.length != 3 || !h[0].equals(want)) return null;
                int n = Integer.parseInt(h[2]);
                if (nl + 1 + n > out.length) return null;
                java.util.regex.Matcher m = LFS.matcher(new String(out, nl + 1, n, StandardCharsets.US_ASCII));
                if (m.matches()) lfs.put(want, m);
                at = nl + 1 + n + 1;
            }
        }
        for (int k = 0; k < blobs.size(); k++) {
            java.util.regex.Matcher m = lfs.get(blobs.get(k));
            if (m != null && matches(files.get(k), m)) ok.add(k);
        }
        return ok;
    }

    // Whether the file holds exactly the bytes the pointer names.
    private static boolean matches(Path file, java.util.regex.Matcher m) {
        if (file == null) return false;
        try (java.io.InputStream s = Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.size(file) != Long.parseLong(m.group(2))) return false;
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = s.read(buf)) > 0;) d.update(buf, 0, n);
            return HexFormat.of().formatHex(d.digest()).equals(m.group(1));
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            return false;
        }
    }

    private static Print print(Run run) throws IOException {
        Path own = run.own();
        Files.writeString(own.resolve("info/attributes"), "* -text -eol -crlf -filter -ident -working-tree-encoding\n");
        String inside = inside(own);
        List<String> user = Ctx.cfg.list("verify.ignore");
        Proc.Raw listed = git(run, run.real(), null, "ls-files", "-z", "-s", "-t");
        if (listed.code() != 0) return failed(run, "git ls-files", listed);
        TreeMap<byte[], String> gitlinks = new TreeMap<>(Arrays::compareUnsigned);
        // Files a sparse checkout leaves out of the work tree (skip-worktree): the build saw none of them, and the commit holds the
        // index's blob of each.
        TreeMap<byte[], String> skipped = new TreeMap<>(Arrays::compareUnsigned);
        TreeSet<byte[]> tracked = new TreeSet<>(Arrays::compareUnsigned);
        for (byte[] entry : split(listed.out())) {
            int tab = indexOf(entry, (byte) '\t', 0);
            if (tab < 2) continue;
            byte[] name = Arrays.copyOfRange(entry, tab + 1, entry.length);
            String text = GitQuote.name(name);
            if (Glob.any(ALWAYS, text) || Glob.any(user, text)) continue;
            String stage = new String(entry, 2, tab - 2, StandardCharsets.US_ASCII);
            if (stage.startsWith("160000 ")) gitlinks.put(name, stage.split(" ")[1]);
            else {
                tracked.add(name);
                if (entry[0] == 'S') skipped.put(name, stage);
            }
        }
        if (!sparse(run, run.real(), Ctx.root, skipped)) return unknown("git could not say which files the sparse checkout leaves out");
        Map<String, String> empty = new HashMap<>(run.mine());
        empty.put("GIT_INDEX_FILE", own.resolve("none").toString());
        Proc.Raw all = git(run, empty, null, "ls-files", "-z", "-o", "--exclude-per-directory=.gitignore");
        if (all.code() != 0) return failed(run, "git ls-files", all);
        // git only warns of a folder it cannot open and goes on: a file the build reads there by name would go unseen.
        String warned = new String(all.err(), StandardCharsets.UTF_8);
        int shut = warned.indexOf("could not open directory");
        if (shut >= 0) {
            int nl = warned.indexOf('\n', shut);
            String line = warned.substring(shut, nl < 0 ? warned.length() : nl).replaceAll("[\\p{Cntrl}]", "?");
            return unknown("git " + line + "; make the folder readable, or name it in .gitignore");
        }
        TreeSet<byte[]> untracked = new TreeSet<>(Arrays::compareUnsigned);
        TreeSet<byte[]> hidden = new TreeSet<>(Arrays::compareUnsigned);
        List<byte[]> listedNames = split(all.out());
        List<byte[]> veiled = veiled(run, empty, tracked, Ctx.root, "");
        if (veiled == null) return failed(run, "git check-ignore", new Proc.Raw(1, new byte[0], "it could not say which .gitignore hides a file".getBytes(StandardCharsets.US_ASCII)));
        listedNames.addAll(veiled);
        // An untracked git repository in the work tree: git lists its folder alone, and the build reads the files in it.
        for (byte[] name : List.copyOf(listedNames)) {
            if (name.length < 2 || name[name.length - 1] != '/') continue;
            byte[] bare = Arrays.copyOf(name, name.length - 1);
            String text = GitQuote.name(bare);
            if (gitlinks.containsKey(bare) || tracked.contains(bare) || Glob.any(ALWAYS, text + "/") || Glob.any(user, text + "/")) continue;
            if (inside != null && (text + "/").startsWith(inside)) continue;
            List<byte[]> in = nested(Ctx.root, name);
            if (in == null) return unknown("the files of the git repository " + text + " in the work tree could not be read, or are more than " + NESTED_FILES + "; name it in verify.ignore or .gitignore, or make it a submodule");
            listedNames.addAll(in);
        }
        for (byte[] name : listedNames) {
            String text = GitQuote.name(name);
            if (name[name.length - 1] == '/' || tracked.contains(name) || Glob.any(ALWAYS, text) || Glob.any(user, text) || output(name, text)) continue;
            if (inside == null || !text.startsWith(inside)) untracked.add(name);
        }
        if (!untracked.isEmpty()) {
            Proc.Raw seen = git(run, run.real(), null, "ls-files", "-z", "-o", "--exclude-standard");
            if (seen.code() != 0) return failed(run, "git ls-files", seen);
            TreeSet<byte[]> visible = new TreeSet<>(Arrays::compareUnsigned);
            visible.addAll(split(seen.out()));
            untracked.removeIf(name -> !visible.contains(name) && !read(GitQuote.name(name)));
            for (byte[] name : untracked) if (!visible.contains(name)) hidden.add(name);
        }
        TreeSet<byte[]> names = new TreeSet<>(Arrays::compareUnsigned);
        names.addAll(tracked);
        names.addAll(untracked);
        TreeMap<byte[], String> lines = new TreeMap<>(Arrays::compareUnsigned);
        List<byte[]> pass = new ArrayList<>();
        List<byte[]> side = new ArrayList<>();
        List<byte[]> alone = new ArrayList<>();
        Map<String, Boolean> links = new HashMap<>();
        for (byte[] name : names) {
            String kind = kind(name, links);
            if (kind == null) pass.add(name);
            else if (kind.equals("alone")) alone.add(name);
            else if (kind.equals("side")) side.add(name);
            else if (!kind.equals("gone")) lines.put(name, kind);
            else if (skipped.containsKey(name)) {
                String[] stage = skipped.get(name).split(" ");
                lines.put(name, "sparse " + stage[1] + " " + stage[0]);
            }
        }
        Path index = own.resolve("index");
        Path cache = Ctx.work("fingerprint.index");
        TreeSet<byte[]> given = new TreeSet<>(Arrays::compareUnsigned);
        given.addAll(pass);
        given.addAll(alone);
        seed(cache, index, given);
        Path mark = own.resolve("start");
        Files.writeString(mark, "");
        long start = Files.getLastModifiedTime(mark).toMillis() / 1000 - 1;
        TreeSet<byte[]> took = new TreeSet<>(Arrays::compareUnsigned);
        if (!pass.isEmpty()) {
            Proc.Raw r = update(run, pass);
            if (r.code() != 0) return failed(run, "git update-index", r);
            boolean[] said = said(r.out(), pass);
            for (int k = 0; k < pass.size(); k++) {
                if (said[k]) took.add(pass.get(k));
                else side.add(pass.get(k));
            }
        }
        List<byte[]> blind = new ArrayList<>();
        if (!alone.isEmpty()) {
            Print stopped = alone(run, alone, took, blind, lines);
            if (stopped != null) return stopped;
        }
        Print sided = sided(run, side, blind, lines);
        if (sided != null) return sided;
        if (Files.exists(index)) {
            Proc.Raw held = git(run, run.mine(), null, "ls-files", "-z", "-s");
            if (held.code() != 0) return failed(run, "git ls-files", held);
            for (byte[] entry : split(held.out())) {
                int tab = indexOf(entry, (byte) '\t', 0);
                if (tab < 0) continue;
                byte[] name = Arrays.copyOfRange(entry, tab + 1, entry.length);
                if (took.contains(name) && !lines.containsKey(name)) lines.put(name, new String(entry, 0, tab, StandardCharsets.US_ASCII));
            }
            keep(index, cache, start);
        }
        // A submodule is the commit checked out in it (one not checked out: the commit the index names), so a pushed pointer must be it,
        // and what its work tree holds beyond that commit. One that is not as the index has it is a change Stop looks at, whatever
        // paths.code says.
        TreeSet<byte[]> stirred = new TreeSet<>(Arrays::compareUnsigned);
        for (Map.Entry<byte[], String> g : gitlinks.entrySet()) {
            Path dir = path(g.getKey());
            String commit = dir == null ? "unknown" : checkedOut(run, dir, g.getValue());
            String dirt = dir == null ? "unknown" : dirt(run, dir, commit, GitQuote.name(g.getKey()) + "/", 0);
            if (dirt.startsWith("unknown")) {
                return unknown(dirt.startsWith("unknown: ") ? dirt.substring("unknown: ".length()) : "git could not read the work tree of the submodule " + GitQuote.name(g.getKey()));
            }
            lines.put(g.getKey(), "160000 " + commit + " " + dirt);
            if (!commit.equals(g.getValue()) || !dirt.equals("0")) stirred.add(g.getKey());
        }
        TreeSet<byte[]> built = new TreeSet<>(tracked);
        built.addAll(gitlinks.keySet());
        for (byte[] name : untracked) if (lines.containsKey(name) && read(GitQuote.name(name))) built.add(name);
        hidden.retainAll(built);
        hidden.addAll(stirred);
        return new Print(hash(lines, null), built, lines, null, hidden);
    }

    // Keeps of the skip-worktree files only those a sparse checkout leaves out: the bit alone (git update-index --skip-worktree) is
    // no sparse checkout, and a file its rules take in was in the work tree for the build. git 2.41 and newer say which by the rules;
    // an older git keeps them all while the sparse checkout is on. False where git cannot say.
    private static boolean sparse(Run run, Map<String, String> env, Path base, TreeMap<byte[], String> skipped) {
        if (skipped.isEmpty()) return true;
        Proc.Raw c = git(run, env, null, "config", "-z", "--type=bool", "--get-regexp", "^core\\.sparsecheckout(cone)?$");
        Map<String, String> on = new HashMap<>();
        for (byte[] entry : split(c.out())) {
            String e = new String(entry, StandardCharsets.UTF_8);
            int nl = e.indexOf('\n');
            if (nl > 0) on.put(e.substring(0, nl).toLowerCase(Locale.ROOT), e.substring(nl + 1).strip());
        }
        if (c.code() != 0 && c.code() != 1) return false;
        if (!"true".equals(on.get("core.sparsecheckout"))) {
            skipped.clear();
            return true;
        }
        Proc.Raw f = git(run, env, null, "rev-parse", "--git-path", "info/sparse-checkout");
        String rules = new String(f.out(), StandardCharsets.UTF_8).strip();
        if (f.code() != 0 || rules.isEmpty() || rules.contains("\n")) return false;
        Path file;
        try {
            file = base.resolve(rules).toAbsolutePath();
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
        if (!Files.isRegularFile(file)) {
            skipped.clear();
            return true;
        }
        // The rules as git sparse-checkout list gives them: in cone mode the folders, which is what check-rules --cone reads.
        Proc.Raw listed = git(run, env, null, "sparse-checkout", "list");
        if (listed.code() != 0) return false;
        Path given;
        try {
            given = Files.createTempFile(run.own(), "sparse", ".rules");
            Files.write(given, listed.out());
        } catch (IOException e) {
            return false;
        }
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        for (byte[] name : skipped.keySet()) {
            in.writeBytes(name);
            in.write(0);
        }
        Proc.Raw r = git(run, run.mine(), in.toByteArray(), "sparse-checkout", "check-rules", "-z", "true".equals(on.get("core.sparsecheckoutcone")) ? "--cone" : "--no-cone",
                "--rules-file", given.toString());
        // An older git has no check-rules (exit 129 and its usage).
        if (r.code() == 129) return true;
        if (r.code() != 0) return false;
        for (byte[] name : split(r.out())) skipped.remove(name);
        return true;
    }

    // The commit checked out in a submodule, read by its own git folder only (never the repository around it); the index's commit
    // where none is checked out; "unknown" (no commit matches it) where git cannot say.
    private static String checkedOut(Run run, Path dir, String indexed) {
        Path dotGit = dir.resolve(".git");
        if (!Files.exists(dotGit, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return indexed.matches("[0-9a-f]{40,64}") ? indexed : "unknown";
        Proc.Raw r = git(run, sub(dir, ""), null, "rev-parse", "--verify", "-q", "HEAD^{commit}");
        String head = new String(r.out(), StandardCharsets.US_ASCII).strip();
        return r.code() == 0 && head.matches("[0-9a-f]{40,64}") ? head : "unknown";
    }

    // The environment of a submodule's own git folder (by its .git, never the repository around it), work tree as given.
    private static Map<String, String> sub(Path dir, String work) {
        return env(Map.of("GIT_DIR", dir.resolve(".git").toAbsolutePath().toString(), "GIT_WORK_TREE", work, "GIT_INDEX_FILE", "", "GIT_COMMON_DIR", "",
                "GIT_OBJECT_DIRECTORY", "", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "", "GIT_NO_REPLACE_OBJECTS", "1", "GIT_ATTR_SOURCE", "", "GIT_OPTIONAL_LOCKS", "0"));
    }

    // What a submodule's work tree holds beyond the commit checked out in it: "0" for nothing, else "changed-" and a hash of the
    // names and contents that differ, so an edit inside it moves the print and a pushed pointer never matches it; "unknown" where
    // git cannot say. It is read as the print reads the repository: by a throwaway git folder of our own that reaches the
    // submodule's objects, with an index made from that commit, never the submodule's own index (whose assume-unchanged and
    // skip-worktree bits hide edits), config, attributes or excludes, so no program of the repository runs. Only a .gitignore the
    // commit holds hides a file; a file the user's excludes hide counts if the build reads it; a nested submodule is read the same way.
    // Line ends turn as the submodule's core.autocrlf and core.eol and the commit's .gitattributes say (git 2.40 and newer).
    private static String dirt(Run run, Path dir, String commit, String prefix, int depth) {
        if (!Files.exists(dir.resolve(".git"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return "0";
        if (!commit.matches("[0-9a-f]{40,64}") || depth > 8) return "unknown";
        Map<String, String> sub = sub(dir, dir.toAbsolutePath().toString());
        Proc.Raw o = git(run, sub, null, "rev-parse", "--git-path", "objects");
        String objects = new String(o.out(), StandardCharsets.UTF_8).strip();
        if (o.code() != 0 || objects.isEmpty() || objects.contains("\n")) return "unknown";
        Path g;
        Map<String, String> mine;
        try {
            g = Files.createTempDirectory(run.own(), "sub");
            Files.createDirectories(g.resolve("objects/info"));
            Files.createDirectories(g.resolve("refs"));
            Files.createDirectories(g.resolve("info"));
            Files.writeString(g.resolve("objects/info/alternates"), Ctx.root.resolve(objects).toAbsolutePath() + "\n");
            Files.writeString(g.resolve("HEAD"), "ref: refs/heads/fingerprint\n");
            Files.writeString(g.resolve("config"), OWN_CONFIG);
            // git's own conversions (ident, working-tree-encoding) as the commit's .gitattributes give them; no filter program.
            Files.writeString(g.resolve("info/attributes"), "* -filter\n");
            mine = ownEnv(g);
        } catch (IOException | RuntimeException e) {
            return "unknown";
        }
        mine.put("GIT_WORK_TREE", dir.toAbsolutePath().toString());
        mine.put("GIT_ATTR_SOURCE", commit);
        List<String> turn = new ArrayList<>();
        Proc.Raw c = git(run, sub, null, "config", "-z", "--get-regexp", "^core\\.(autocrlf|eol|filemode)$");
        if (c.code() != 0 && c.code() != 1) return "unknown";
        for (Map.Entry<String, String> e : new TreeMap<>(settings(c.out())).entrySet()) turn.addAll(List.of("-c", e.getKey() + "=" + e.getValue()));
        if (git(run, mine, null, "read-tree", commit).code() != 0) return "unknown";
        List<String> refresh = new ArrayList<>(turn);
        refresh.addAll(List.of("update-index", "-q", "--refresh"));
        Proc.Raw r = git(run, mine, null, refresh.toArray(new String[0]));
        if (r.code() != 0 && r.code() != 1) return "unknown";
        // diff-files reads the work tree as the refresh did: a racily clean entry is hashed again, with the same conversions.
        List<String> diff = new ArrayList<>(turn);
        diff.addAll(List.of("diff-files", "-z", "--name-only", "--ignore-submodules=all"));
        Proc.Raw d = git(run, mine, null, diff.toArray(new String[0]));
        if (d.code() != 0) return "unknown";
        TreeSet<byte[]> changed = new TreeSet<>(Arrays::compareUnsigned);
        changed.addAll(split(d.out()));
        Proc.Raw held = git(run, mine, null, "ls-files", "-z", "-s");
        if (held.code() != 0) return "unknown";
        TreeSet<byte[]> tracked = new TreeSet<>(Arrays::compareUnsigned);
        List<String> nested = new ArrayList<>();
        for (byte[] entry : split(held.out())) {
            int tab = indexOf(entry, (byte) '\t', 0);
            if (tab < 0) return "unknown";
            byte[] name = Arrays.copyOfRange(entry, tab + 1, entry.length);
            String[] f = new String(entry, 0, tab, StandardCharsets.US_ASCII).split(" ");
            tracked.add(name);
            if (!f[0].equals("160000")) continue;
            Path inner = path(dir, name);
            String at = inner == null ? "unknown" : checkedOut(run, inner, f[1]);
            String dirt = inner == null ? "unknown" : dirt(run, inner, at, prefix + GitQuote.name(name) + "/", depth + 1);
            if (dirt.startsWith("unknown")) return dirt;
            if (!at.equals(f[1]) || !dirt.equals("0")) nested.add(at + " " + dirt + "\t" + GitQuote.name(name));
        }
        Map<byte[], String> blobs = new TreeMap<>(Arrays::compareUnsigned);
        for (byte[] entry : split(held.out())) {
            int tab = indexOf(entry, (byte) '\t', 0);
            String[] f = new String(entry, 0, tab, StandardCharsets.US_ASCII).split(" ");
            if (f[0].startsWith("100")) blobs.put(Arrays.copyOfRange(entry, tab + 1, entry.length), f[1]);
        }
        // A file the submodule's own sparse checkout leaves out of its work tree counts as its commit holds it, as in the repository.
        TreeSet<byte[]> leftOut = new TreeSet<>(Arrays::compareUnsigned);
        if (!changed.isEmpty()) {
            Proc.Raw own = git(run, sub, null, "ls-files", "-z", "-s", "-t");
            if (own.code() != 0) return "unknown";
            TreeMap<byte[], String> skipped = new TreeMap<>(Arrays::compareUnsigned);
            for (byte[] entry : split(own.out())) {
                int tab = indexOf(entry, (byte) '\t', 0);
                if (tab < 2 || entry[0] != 'S') continue;
                byte[] name = Arrays.copyOfRange(entry, tab + 1, entry.length);
                if (changed.contains(name)) skipped.put(name, new String(entry, 2, tab - 2, StandardCharsets.US_ASCII));
            }
            if (!skipped.isEmpty() && !sparse(run, sub, dir, skipped)) return "unknown";
            for (Map.Entry<byte[], String> e : skipped.entrySet()) {
                String[] stage = e.getValue().split(" ");
                Path file = path(dir, e.getKey());
                if (stage.length > 1 && stage[1].equals(blobs.get(e.getKey())) && file != null
                        && !Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) && changed.remove(e.getKey())) leftOut.add(e.getKey());
            }
        }
        // ident: git takes any text in an expanded $Id$ for $Id$, so each must be one a checkout writes, as in the repository (a file
        // the sparse checkout left out has no text to read).
        List<byte[]> same = new ArrayList<>();
        for (byte[] name : blobs.keySet()) if (!changed.contains(name) && !leftOut.contains(name)) same.add(name);
        if (!same.isEmpty()) {
            ByteArrayOutputStream ask = new ByteArrayOutputStream();
            for (byte[] name : same) {
                ask.writeBytes(name);
                ask.write(0);
            }
            Proc.Raw a = git(run, mine, ask.toByteArray(), "check-attr", "-z", "--stdin", "ident");
            List<byte[]> parts = split0(a.out());
            if (a.code() != 0 || parts.size() < 3 * same.size()) return "unknown";
            for (int k = 0; k + 2 < parts.size(); k += 3) {
                byte[] name = parts.get(k);
                if (new String(parts.get(k + 2), StandardCharsets.UTF_8).equals("set") && blobs.containsKey(name)
                        && !gitIds(run, sub, path(dir, name), blobs.get(name))) changed.add(name);
            }
        }
        // A Git LFS file whose commit holds a pointer to exactly its bytes, where the commit's .gitattributes give it filter=lfs.
        if (!changed.isEmpty()) {
            List<byte[]> held2 = new ArrayList<>();
            for (byte[] name : changed) if (blobs.containsKey(name)) held2.add(name);
            if (!held2.isEmpty()) {
                ByteArrayOutputStream ask = new ByteArrayOutputStream();
                for (byte[] name : held2) {
                    ask.writeBytes(name);
                    ask.write(0);
                }
                Proc.Raw a;
                try {
                    Files.writeString(g.resolve("info/attributes"), "");
                    a = git(run, mine, ask.toByteArray(), "check-attr", "-z", "--stdin", "filter");
                    Files.writeString(g.resolve("info/attributes"), "* -filter\n");
                } catch (IOException e) {
                    return "unknown";
                }
                List<byte[]> parts = split0(a.out());
                if (a.code() != 0 || parts.size() < 3 * held2.size()) return "unknown";
                List<byte[]> lfsNames = new ArrayList<>();
                List<String> lfsBlobs = new ArrayList<>();
                List<Path> lfsFiles = new ArrayList<>();
                for (int k = 0; k + 2 < parts.size(); k += 3) {
                    byte[] name = parts.get(k);
                    if (!new String(parts.get(k + 2), StandardCharsets.UTF_8).equals("lfs") || !blobs.containsKey(name)) continue;
                    lfsNames.add(name);
                    lfsBlobs.add(blobs.get(name));
                    lfsFiles.add(path(dir, name));
                }
                Set<Integer> pointed = pointers(run, sub, lfsBlobs, lfsFiles);
                if (pointed == null) return "unknown";
                for (int j : pointed) changed.remove(lfsNames.get(j));
            }
        }
        // Untracked files, as the print finds them in the repository.
        Map<String, String> empty = new HashMap<>(mine);
        empty.put("GIT_INDEX_FILE", g.resolve("none").toString());
        Proc.Raw all = git(run, empty, null, "ls-files", "-z", "-o", "--exclude-per-directory=.gitignore");
        if (all.code() != 0) return "unknown";
        String warned = new String(all.err(), StandardCharsets.UTF_8);
        int shut = warned.indexOf("could not open directory '");
        if (shut >= 0) {
            // The name ends at the last "': " of the line, as the name itself may hold one.
            int nl = warned.indexOf('\n', shut);
            String line = warned.substring(shut + "could not open directory '".length(), nl < 0 ? warned.length() : nl);
            int end = line.lastIndexOf("': ");
            String folder = end < 0 ? "" : prefix + line.substring(0, end);
            return "unknown: git could not open directory '" + folder.replaceAll("[\\p{Cntrl}]", "?") + "'; make the folder readable, or name it in the submodule's .gitignore";
        }
        List<byte[]> found = split(all.out());
        List<byte[]> veiled = veiled(run, empty, tracked, dir, prefix);
        if (veiled == null) return "unknown";
        found.addAll(veiled);
        List<String> user = Ctx.cfg.list("verify.ignore");
        for (byte[] name : List.copyOf(found)) {
            if (name.length < 2 || name[name.length - 1] != '/') continue;
            byte[] bare = Arrays.copyOf(name, name.length - 1);
            if (tracked.contains(bare) || Glob.any(user, prefix + GitQuote.name(bare) + "/")) continue;
            List<byte[]> in = nested(dir, name);
            if (in == null) return "unknown";
            found.addAll(in);
        }
        TreeSet<byte[]> untracked = new TreeSet<>(Arrays::compareUnsigned);
        for (byte[] name : found) {
            String text = GitQuote.name(name);
            if (name[name.length - 1] == '/' || tracked.contains(name) || Glob.any(user, prefix + text) || output(dir, name, text)) continue;
            untracked.add(name);
        }
        if (!untracked.isEmpty()) {
            // The user's excludes (the submodule's info/exclude, core.excludesFile), against the index of the commit, not the
            // submodule's own: a file only staged there is still untracked.
            Map<String, String> excludes = new HashMap<>(sub);
            excludes.put("GIT_INDEX_FILE", g.resolve("index").toString());
            Proc.Raw seen = git(run, excludes, null, "-c", "core.fsmonitor=false", "-c", "core.untrackedCache=false", "ls-files", "-z", "-o", "--exclude-standard");
            if (seen.code() != 0) return "unknown";
            TreeSet<byte[]> visible = new TreeSet<>(Arrays::compareUnsigned);
            visible.addAll(split(seen.out()));
            untracked.removeIf(name -> !visible.contains(name) && !read(prefix + GitQuote.name(name)));
        }
        changed.addAll(untracked);
        if (changed.isEmpty() && nested.isEmpty()) return "0";
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        for (byte[] name : changed) {
            in.writeBytes(name);
            in.write(0);
        }
        List<String> add = new ArrayList<>(turn);
        add.addAll(List.of("update-index", "-z", "--add", "--remove", "--info-only", "--stdin"));
        if (git(run, mine, in.toByteArray(), add.toArray(new String[0])).code() != 0) return "unknown";
        Proc.Raw now = git(run, mine, null, "ls-files", "-z", "-s");
        if (now.code() != 0) return "unknown";
        try {
            MessageDigest m = MessageDigest.getInstance("SHA-256");
            m.update(now.out());
            for (String n : nested) m.update(n.getBytes(StandardCharsets.UTF_8));
            return "changed-" + HexFormat.of().formatHex(m.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            return "unknown";
        }
    }

    // The Python virtual environments whose .gitignore of * (untracked, at their top: f is check-ignore's answer) hides them, as no
    // code the build reads: folders of python -m venv's shape (venv) that hold no git repository and no untracked file paths.code
    // names. A venv is judged by its own files, wherever it sits: under paths.code, its files are code, as the user named them so.
    // A file python or pip put in one of its own folders (bin, lib, include, ...) is judged by its name in the venv's folder, not by
    // the folders pip nests it in (pip's licenses/src/... is no src folder of the project). One git run for all of them. Null where
    // git cannot say.
    private static Set<byte[]> venvs(Run run, Map<String, String> empty, Set<byte[]> tracked, Path base, String prefix, List<byte[]> f) {
        TreeSet<byte[]> tried = new TreeSet<>(Arrays::compareUnsigned);
        TreeSet<byte[]> found = new TreeSet<>(Arrays::compareUnsigned);
        for (int k = 0; k + 3 < f.size(); k += 4) {
            byte[] source = f.get(k);
            int top = source.length - "/.gitignore".length();
            if (top < 1 || !new String(source, StandardCharsets.UTF_8).endsWith("/.gitignore") || tracked.contains(source)) continue;
            byte[] folder = Arrays.copyOf(source, top);
            if (tried.add(folder) && venv(path(base, folder))) found.add(folder);
        }
        if (found.isEmpty()) return found;
        List<String> args = new ArrayList<>(List.of("ls-files", "-z", "-o", "--"));
        for (byte[] folder : found) args.add(":(glob)" + glob(folder) + "/**");
        Proc.Raw inside = git(run, empty, null, args.toArray(new String[0]));
        if (inside.code() != 0) return null;
        List<String> code = Ctx.cfg.list("paths.code");
        for (byte[] name : split(inside.out())) {
            if (tracked.contains(name)) continue;
            // Only a file of the folder itself, not of a neighbour the pattern matched too.
            byte[] folder = null;
            for (byte[] f2 : found) {
                if (name.length > f2.length && name[f2.length] == '/' && Arrays.equals(name, 0, f2.length, f2, 0, f2.length)) folder = f2;
            }
            if (folder == null) continue;
            // A folder git lists alone is a git repository, which python -m venv never makes.
            boolean repository = name[name.length - 1] == '/';
            String rest = new String(name, folder.length + 1, name.length - folder.length - 1, StandardCharsets.ISO_8859_1);
            int slash = rest.indexOf('/');
            String probe = GitQuote.name(name);
            if (!repository && slash > 0 && VENV_FOLDERS.contains(rest.substring(0, slash))) {
                int last = name.length - 1;
                while (name[last] != '/') last--;
                probe = GitQuote.name(folder) + "/" + GitQuote.name(Arrays.copyOfRange(name, last + 1, name.length));
            }
            if (repository || Glob.any(code, prefix + probe)) found.remove(folder);
        }
        return found;
    }

    // Untracked names that only an untracked .gitignore hides: a .gitignore the commit does not hold is no rule anyone reviewed, so
    // what it hides is listed as if it were not there (a folder: every file in it). Null where git cannot say. base: the work tree
    // git lists; prefix: its name in the repository's (a submodule's "lib/"), for the rules of the configuration.
    private static List<byte[]> veiled(Run run, Map<String, String> empty, Set<byte[]> tracked, Path base, String prefix) {
        List<byte[]> out = new ArrayList<>();
        Proc.Raw ign = git(run, empty, null, "ls-files", "-z", "-o", "-i", "--directory", "--exclude-per-directory=.gitignore");
        if (ign.code() != 0) return null;
        List<byte[]> ignored = split(ign.out());
        if (ignored.isEmpty()) return out;
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        for (byte[] name : ignored) {
            in.writeBytes(name);
            in.write(0);
        }
        Proc.Raw why = git(run, empty, in.toByteArray(), "check-ignore", "-z", "-v", "-n", "--no-index", "--stdin");
        if (why.code() != 0 && why.code() != 1) return null;
        List<byte[]> f = split0(why.out());
        if (f.size() % 4 == 1 && f.get(f.size() - 1).length == 0) f = f.subList(0, f.size() - 1);
        if (f.size() % 4 != 0) return null;
        Set<byte[]> venvs = venvs(run, empty, tracked, base, prefix, f);
        if (venvs == null) return null;
        List<byte[]> folders = new ArrayList<>();
        for (int k = 0; k + 3 < f.size(); k += 4) {
            byte[] source = f.get(k);
            byte[] name = f.get(k + 3);
            String src = new String(source, StandardCharsets.UTF_8);
            boolean gitignore = src.equals(".gitignore") || src.endsWith("/.gitignore");
            if (!gitignore || tracked.contains(source)) continue;
            // What the .gitignore at the top of a Python virtual environment hides in it (see venvs).
            int top = source.length - ".gitignore".length();
            if (top > 1 && name.length >= top && Arrays.equals(name, 0, top, source, 0, top) && venvs.contains(Arrays.copyOf(source, top - 1))) continue;
            if (name.length == 0 || name[name.length - 1] != '/') {
                out.add(name);
                continue;
            }
            // A folder of no code the build reads (a .venv or .pytest_cache with its own .gitignore of *, build output) is not listed.
            byte[] folder = Arrays.copyOf(name, name.length - 1);
            String probe = prefix + GitQuote.name(folder) + "/X.java";
            if (Glob.any(ALWAYS, probe) || !read(probe) || output(base, (GitQuote.name(folder) + "/X.java").getBytes(StandardCharsets.UTF_8), GitQuote.name(folder) + "/X.java")) continue;
            folders.add(folder);
        }
        if (!folders.isEmpty()) {
            List<String> args = new ArrayList<>(List.of("ls-files", "-z", "-o", "--"));
            for (byte[] folder : folders) args.add(":(glob)" + glob(folder) + "/**");
            Proc.Raw inside = git(run, empty, null, args.toArray(new String[0]));
            if (inside.code() != 0) return null;
            // Only the files of the folders themselves, not of a neighbour the pattern matched too.
            for (byte[] name : split(inside.out())) {
                for (byte[] folder : folders) {
                    if (name.length > folder.length && name[folder.length] == '/' && Arrays.equals(name, 0, folder.length, folder, 0, folder.length)) {
                        out.add(name);
                        break;
                    }
                }
            }
        }
        return out;
    }

    // A pathspec of glob magic for the bytes of a name, in ASCII only: a byte of any other kind matches as ?, so a name this locale
    // cannot spell (or that is no UTF-8) is still found, with at most a few more of its neighbours (left out after). A glob's own
    // characters match as ? too: git for Windows reads a backslash in a pathspec as a folder's end, not as an escape.
    private static String glob(byte[] name) {
        StringBuilder b = new StringBuilder();
        for (byte c : name) {
            if (c < 0x20 || c > 0x7e || "*?[]\\".indexOf(c) >= 0) b.append('?');
            else b.append((char) c);
        }
        return b.toString();
    }

    // Names this locale cannot spell: Java cannot look at them, so git takes them all at once, and where that fails, one at a time,
    // each with its own answer. Names it ignores or that lie beyond a link go to git hash-object.
    private static Print alone(Run run, List<byte[]> alone, TreeSet<byte[]> took, List<byte[]> blind, Map<byte[], String> lines) {
        Proc.Raw all = update(run, alone);
        if (all.code() == 0) {
            boolean[] said = said(all.out(), alone);
            for (int k = 0; k < alone.size(); k++) {
                if (said[k]) took.add(alone.get(k));
                else blind.add(alone.get(k));
            }
            return null;
        }
        if (all.code() != 128) return failed(run, "git update-index", all);
        if (alone.size() > MAX_ALONE) {
            return unknown("git update-index stopped (exit 128) at one of " + alone.size() + " file names this locale cannot spell; run under a UTF-8 locale");
        }
        for (byte[] name : alone) {
            Proc.Raw one = update(run, List.of(name));
            String err = new String(one.err(), StandardCharsets.ISO_8859_1);
            if (one.code() == 0 && said(one.out(), List.of(name))[0]) took.add(name);
            else if (one.code() == 0 || one.code() == 128 && err.contains("beyond a symbolic link")) blind.add(name);
            else if (one.code() == 128 && err.contains("Permission denied")) lines.put(name, "unreadable");
            else if (one.code() == 128 && err.contains("unsupported file type")) lines.put(name, "not a file");
            else if (one.code() != 128 || !err.contains("is a directory")) return failed(run, "git update-index", one);
        }
        return null;
    }

    // Names git update-index will not take, read by git hash-object: through a link to a folder, or a name such as .Git/x. Where
    // Java can spell the name it says first what is there: a link is the name it points to, anything but a file gets its mark.
    private static Print sided(Run run, List<byte[]> side, List<byte[]> blind, Map<byte[], String> lines) {
        List<byte[]> read = new ArrayList<>(blind);
        for (byte[] name : side) {
            Path p = path(name);
            if (p == null) {
                read.add(name);
                continue;
            }
            try {
                java.nio.file.attribute.BasicFileAttributes a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                if (a.isSymbolicLink()) lines.put(name, "link " + Verify.sha256(Files.readSymbolicLink(p).toString()));
                else if (a.isRegularFile() && Files.isReadable(p)) read.add(name);
                else if (a.isRegularFile()) lines.put(name, "unreadable");
                else if (a.isOther()) lines.put(name, "not a file");
            } catch (java.nio.file.AccessDeniedException e) {
                lines.put(name, "unreadable");
            } catch (IOException e) {
                lines.put(name, "gone");
            }
        }
        if (read.isEmpty()) return null;
        Proc.Raw r = hash(run, read);
        String[] hashes = new String(r.out(), StandardCharsets.US_ASCII).split("\n");
        if (r.code() == 0 && hashes.length == read.size()) {
            for (int k = 0; k < read.size(); k++) lines.put(read.get(k), "read " + hashes[k]);
            return null;
        }
        if (r.code() != 128 || read.size() > MAX_ALONE) return failed(run, "git hash-object", r);
        for (byte[] name : read) {
            Proc.Raw one = hash(run, List.of(name));
            String err = new String(one.err(), StandardCharsets.ISO_8859_1);
            String out = new String(one.out(), StandardCharsets.US_ASCII).strip();
            if (one.code() == 0 && out.length() >= 40) lines.put(name, "read " + out);
            else if (one.code() == 128 && err.contains("Permission denied")) lines.put(name, "unreadable");
            else if (one.code() != 128 || !err.contains("No such file")) return failed(run, "git hash-object", one);
        }
        return null;
    }

    // Whether a name hidden by the user's excludes is still read by the build: a build file, or code that is no editor's or tool's litter.
    public static boolean read(String name) {
        if (Glob.any(BUILD, name) || Glob.any(Ctx.cfg.list("paths.ask"), name)) return true;
        String[] parts = name.split("/");
        String base = parts[parts.length - 1];
        for (int i = 0; i < parts.length - 1; i++) if (LITTER_FOLDERS.contains(parts[i])) return false;
        if (LITTER_NAMES.contains(base) || base.startsWith("#")) return false;
        for (String suffix : LITTER_SUFFIXES) if (base.endsWith(suffix)) return false;
        return Glob.any(SOURCES, name) || Glob.any(Ctx.cfg.list("paths.code"), name);
    }

    // Whether an untracked name is build output: under a folder of UNTRACKED, unless it is code the build reads in a folder of that
    // name that is no build's output, as it is neither at the top nor beside a build file (src/main/java/demo/build/Plan.java).
    static boolean output(byte[] name, String text) {
        return output(Ctx.root, name, text);
    }

    private static boolean output(Path base, byte[] name, String text) {
        if (!Glob.any(UNTRACKED, text)) return false;
        if (!read(text)) return true;
        String last = text.substring(text.lastIndexOf('/') + 1);
        if (last.endsWith(".log") || last.endsWith(".iml") || text.startsWith(".idea/")) return true;
        for (int i = indexOf(name, (byte) '/', 0), from = 0; i > 0; from = i + 1, i = indexOf(name, (byte) '/', i + 1)) {
            if (!OUTPUT.contains(new String(name, from, i - from, StandardCharsets.ISO_8859_1))) continue;
            if (from == 0) return true;
            Path dir = path(base, Arrays.copyOf(name, from - 1));
            if (dir == null) return true;
            for (String file : BESIDE) if (Files.exists(dir.resolve(file), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return true;
            try (java.nio.file.DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*.iml")) {
                if (s.iterator().hasNext()) return true;
            } catch (IOException | RuntimeException e) {
                return true;
            }
        }
        return false;
    }

    // Keeps the index for the next print, after spoiling every entry whose file changed in the second git read it (or later): git
    // compares times in whole seconds, and an edit in that same second would keep the size and could put the old time back.
    private static void keep(Path index, Path cache, long start) {
        try {
            if (!KEEPS) {
                Files.deleteIfExists(cache);
                return;
            }
            byte[] bytes = Files.readAllBytes(index);
            if (!IndexFile.spoil(bytes, start)) {
                Files.deleteIfExists(cache);
                return;
            }
            Path dir = cache.getParent();
            if (dir == null) return;
            Files.createDirectories(dir);
            Path next = Files.createTempFile(dir, "fingerprint", ".index");
            Files.write(next, bytes);
            try {
                Files.move(next, cache, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(next, cache, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(cache);
            } catch (IOException ignored) {
            }
        }
    }

    // The kept index of the last print, with the entries of the names git is given now and no other (an entry of a name now beyond
    // a link would stand in the way of the link), its file time as it was: git reads an entry of a file changed since then again.
    private static void seed(Path cache, Path index, Set<byte[]> given) throws IOException {
        try {
            if (!KEEPS || !Files.isRegularFile(cache)) return;
            byte[] pruned = IndexFile.prune(Files.readAllBytes(cache), given::contains);
            if (pruned == null) return;
            Files.write(index, pruned);
            Files.setLastModifiedTime(index, Files.getLastModifiedTime(cache));
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(index);
        }
    }

    // The throwaway folder seen from the work tree, by real paths (a temporary folder may be reached through a link), or null.
    private static String inside(Path own) throws IOException {
        Path real = own.toRealPath();
        Path root = Ctx.root.toRealPath();
        return real.startsWith(root) ? root.relativize(real).toString().replace('\\', '/') + "/" : null;
    }

    // Throwaway folders left by a fingerprint that was killed: ours, and older than any fingerprint may take.
    private static void sweep(Path temp, Path own) {
        try (java.nio.file.DirectoryStream<Path> s = Files.newDirectoryStream(temp, PREFIX + "*")) {
            long now = System.currentTimeMillis();
            java.nio.file.attribute.UserPrincipal me = Files.getOwner(own);
            for (Path p : s) {
                if (Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS) && now - Files.getLastModifiedTime(p).toMillis() > STALE_MILLIS
                        && me.equals(Files.getOwner(p))) {
                    remove(p);
                }
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static String hash(Map<byte[], String> lines, Set<byte[]> only) {
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        lines.forEach((name, line) -> {
            if (only != null && !only.contains(name)) return;
            text.writeBytes(line.getBytes(StandardCharsets.US_ASCII));
            text.write('\t');
            text.writeBytes(GitQuote.line(name));
            text.write('\n');
        });
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Print failed(Run run, String what, Proc.Raw r) {
        if (r.code() == 124) return unknown(what + " did not finish in the " + run.budget() + " s it may take (exit 124)");
        String err = new String(r.err(), StandardCharsets.UTF_8).strip();
        int nl = err.indexOf('\n');
        String first = (nl < 0 ? err : err.substring(0, nl)).replaceAll("[\\p{Cntrl}]", "?");
        return unknown(what + " failed (exit " + r.code() + ")" + (first.isEmpty() ? "" : ": " + first));
    }

    static Print unknown(String why) {
        System.err.println("[sdlc] the build fingerprint cannot be made: " + why + ", so no build counts as current.");
        return new Print("unknown " + java.util.UUID.randomUUID(), new TreeSet<>(Arrays::compareUnsigned), new TreeMap<>(Arrays::compareUnsigned), why,
                new TreeSet<>(Arrays::compareUnsigned));
    }

    private static void remove(Path dir) {
        try (java.util.stream.Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        } catch (IOException | RuntimeException ignored) {
        }
    }

    // The environment of git: no GIT_CONFIG_* (config given on the command line or by count), and the values given.
    private static Map<String, String> env(Map<String, String> set) {
        Map<String, String> env = new HashMap<>();
        List<String> keys = new ArrayList<>(System.getenv().keySet());
        keys.addAll(Proc.ENV.keySet());
        for (String key : keys) if (key.toUpperCase(Locale.ROOT).startsWith("GIT_CONFIG")) env.put(key, "");
        env.putAll(set);
        return env;
    }

    private static Proc.Raw git(Run run, Map<String, String> env, byte[] stdin, String... args) {
        long left = (run.deadline() - System.nanoTime() + 999_999_999L) / 1_000_000_000L;
        // The time is up: git is not started, as a wait of 0 s would race a git that ends at once.
        if (left <= 0) return new Proc.Raw(124, new byte[0], new byte[0]);
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        return Proc.raw(Ctx.root, env, stdin, (int) Math.max(0, Math.min(left, Integer.MAX_VALUE)), cmd.toArray(new String[0]));
    }

    private static Proc.Raw update(Run run, List<byte[]> names) {
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        for (byte[] name : names) {
            in.writeBytes(name);
            in.write(0);
        }
        return git(run, run.mine(), in.toByteArray(), "update-index", "-z", "--add", "--remove", "--info-only", "--verbose", "--stdin");
    }

    private static Proc.Raw hash(Run run, List<byte[]> names) {
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        for (byte[] name : names) {
            in.writeBytes(GitQuote.line(name));
            in.write('\n');
        }
        return git(run, run.mine(), in.toByteArray(), "hash-object", "--no-filters", "--stdin-paths");
    }

    // git update-index --verbose says add 'name' for each name it took, a gone one too, and nothing for one it ignored. Only a run
    // that ended well is read this way.
    private static boolean[] said(byte[] out, List<byte[]> pass) {
        boolean[] said = new boolean[pass.size()];
        int at = 0;
        for (int k = 0; k < pass.size(); k++) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            line.writeBytes("add '".getBytes(StandardCharsets.US_ASCII));
            line.writeBytes(pass.get(k));
            line.writeBytes("'\n".getBytes(StandardCharsets.US_ASCII));
            byte[] add = line.toByteArray();
            if (at + add.length <= out.length && Arrays.equals(out, at, at + add.length, add, 0, add.length)) {
                said[k] = true;
                at += add.length;
            }
        }
        return said;
    }

    // What Java can tell of a name before git reads it: "alone" where this locale cannot spell it, "side" beyond a link to a folder
    // (git refuses it), "gone", or a mark for a file that cannot be read or is no file, link or folder (a FIFO, a socket, a device).
    // null: git reads it with the others.
    private static String kind(byte[] name, Map<String, Boolean> links) {
        Path p = path(name);
        if (p == null) return "alone";
        for (int i = indexOf(name, (byte) '/', 0); i > 0; i = indexOf(name, (byte) '/', i + 1)) {
            Path dir = path(Arrays.copyOf(name, i));
            if (dir == null) return "alone";
            if (links.computeIfAbsent(dir.toString(), d -> Files.isSymbolicLink(dir))) return "side";
        }
        try {
            java.nio.file.attribute.BasicFileAttributes a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (a.isOther()) return "not a file";
            if (a.isDirectory()) return "gone";
            if (a.isRegularFile() && !Files.isReadable(p)) return "unreadable";
        } catch (java.nio.file.AccessDeniedException e) {
            return "unreadable";
        } catch (IOException e) {
            return "gone";
        }
        return null;
    }

    private static Path path(byte[] name) {
        return path(Ctx.root, name);
    }

    private static Path path(Path base, byte[] name) {
        if (NAMES == null) return null;
        try {
            return base.resolve(NAMES.newDecoder().decode(java.nio.ByteBuffer.wrap(name)).toString());
        } catch (java.nio.charset.CharacterCodingException | java.nio.file.InvalidPathException e) {
            return null;
        }
    }

    private static java.nio.charset.Charset names() {
        try {
            return java.nio.charset.Charset.forName(System.getProperty("sun.jnu.encoding", "UTF-8"));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<byte[]> split(byte[] out) {
        List<byte[]> names = new ArrayList<>();
        for (int from = 0, end; from < out.length; from = end + 1) {
            end = indexOf(out, (byte) 0, from);
            if (end < 0) end = out.length;
            if (end > from) names.add(Arrays.copyOfRange(out, from, end));
        }
        return names;
    }

    private static int indexOf(byte[] bytes, byte b, int from) {
        for (int i = from; i < bytes.length; i++) if (bytes[i] == b) return i;
        return -1;
    }

    private static boolean startsWith(byte[] bytes, int at, String prefix) {
        byte[] p = prefix.getBytes(StandardCharsets.US_ASCII);
        return bytes.length >= at + p.length && Arrays.equals(bytes, at, at + p.length, p, 0, p.length);
    }
}
