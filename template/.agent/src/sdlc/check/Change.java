package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.util.Proc;

public final class Change {
    static String emptyTree() {
        Proc p = Proc.runWithInput(Ctx.root, "", 30, "git", "hash-object", "-t", "tree", "--stdin");
        if (!p.ok() || p.out().isBlank()) throw new UsageException("git hash-object failed: " + p.err().strip());
        return p.out().strip();
    }

    public record File(String status, String path) {}
    final Map<String, Entry> entries;

    public final String base;
    public final String baseName;
    public final String head;
    public final List<File> files;
    // The changed paths that are a submodule entry before or after the change.
    public final Set<String> submodules;

    // Two trees can differ only in the executable bit on a path. Keep those paths
    // in the ordinary change, but do not spend a source replay on identical blobs.
    final Set<String> modeOnly;

    public static Change of(String baseOption) {
        return of(baseOption, Trusted.eventBase());
    }

    // Against the project's base branch, SDLC_BASE_BRANCH or else delivery.baseBranch (GITHUB_BASE_REF and CHANGE_TARGET do not count), read only from
    // refs/remotes/origin: a local branch, also one named origin/<base>, is never the base, and with no such ref here it is a usage error.
    public static Change ofProjectBase() {
        return of(null, projectBranch());
    }

    // The name ofProjectBase gives its base where there is a commit: origin/<branch>.
    public static String projectBaseName() {
        return Trusted.shortName("refs/remotes/origin/" + projectBranch());
    }

    private static String projectBranch() {
        String person = Trusted.personBase();
        return person.isEmpty() ? Ctx.cfg.baseBranch() : person;
    }

    private static Change of(String baseOption, String event) {
        Proc where = Proc.run(Ctx.root, "git", "rev-parse", "--git-path", "index");
        if (!where.ok()) throw new UsageException("sdlc check needs a git repository: " + Ctx.root + " is not one");
        Base base = base(baseOption, event);
        return between(base.commit, base.name, snapshot(Ctx.root.resolve(where.out().strip())));
    }

    static final Map<String, String> NO_REPLACE = Map.of("GIT_NO_REPLACE_OBJECTS", "1");

    record Revision(String id, String parent) {
        String base() {
            return parent == null ? emptyTree() : parent;
        }

        Change change(String text, String diff) {
            if (text == null || diff == null || !text.startsWith("tree ")) return ofCommit(id);
            int end = text.indexOf('\n');
            String tree = end < 0 ? "" : text.substring(5, end);
            return HostFiles.sha(tree) ? new Change(base(), "its parent", tree, diff) : ofCommit(id);
        }
    }

    static List<Revision> parents(String listing) {
        return listing.lines().filter(l -> !l.isBlank()).map(l -> l.strip().split(" ", 3))
                .map(ids -> new Revision(ids[0], ids.length > 1 ? ids[1] : null)).toList();
    }

    // Compare each commit with just its first parent, including merges. An empty path
    // separates records and cannot appear in a name. Retry individually on limits or incomplete output.
    static Map<String, String> firstParentDiffs(List<Revision> commits, boolean raw) {
        if (commits.size() < 2) return Map.of();
        StringBuilder pairs = new StringBuilder();
        for (Revision c : commits) pairs.append(c.id).append(c.parent == null ? "" : " " + c.parent).append('\n');
        Proc diff = Proc.exec(Ctx.root, NO_REPLACE, pairs.toString(), 120, Git.batchLimit(), 0, null, null,
                "git", "diff-tree", "--stdin", "-r", "--root", "--always", raw ? "--raw" : "--name-only", "--no-abbrev", "-z",
                "--format=tformat:%x00%H", "--no-renames", "--ignore-submodules=none", "--no-ext-diff", "--no-textconv");
        String s = diff.out();
        if (!diff.ok() || !diff.err().isEmpty() || s.length() < 2 || !s.startsWith("\0") || !s.endsWith("\0")) return Map.of();
        String[] rows = s.substring(1, s.length() - 1).split("\0\0", -1);
        if (rows.length != commits.size()) return Map.of();
        Map<String, String> changes = new HashMap<>();
        for (int i = 0; i < rows.length; i++) {
            String id = commits.get(i).id;
            if (rows[i].equals(id)) changes.put(id, "");
            else if (rows[i].startsWith(id + "\0\n")) changes.put(id, rows[i].substring(id.length() + 2));
            else return Map.of();
        }
        return changes;
    }

    public static Change ofCommit(String commit) {
        // For a history walk, read both ids at once. At a root or shallow boundary
        // --revs-only omits the absent first parent. Resolve refs and oversized replies separately.
        if (HostFiles.sha(commit)) {
            Proc p = Proc.run(Ctx.root, "git", "rev-parse", "--revs-only", commit + "^{commit}^{tree}", commit + "^1^{commit}");
            String[] ids = p.out().strip().split("\\R");
            if (p.ok() && HostFiles.sha(ids[0])) return between(ids.length == 1 ? emptyTree() : ids[1], "its parent", ids[0]);
        }
        String sha = Git.commitId(commit);
        if (sha.isEmpty()) throw new UsageException(commit + " is not a commit of this repository");
        String parent = Git.commitId(sha + "^1");
        String head = Proc.run(Ctx.root, "git", "rev-parse", sha + "^{tree}").out().strip();
        return between(parent.isEmpty() ? emptyTree() : parent, "its parent", head);
    }

    // A path's entry in a tree: its mode, its type and its object id. A link, a submodule entry or a folder can carry the id of a file's bytes; only
    // a regular file (100644, or 100755: the same bytes, run or not) is that file.
    record Entry(String mode, String type, String id) {
        boolean file() {
            return type.equals("blob") && regular(mode);
        }

        String kind() {
            if (mode.equals("120000")) return "a link";
            if (mode.equals("160000")) return "a submodule entry";
            if (type.equals("tree")) return "a folder";
            return file() ? "a file" : "an entry of mode " + mode;
        }

        static Entry parse(String line, int tab) {
            String[] fields = line.substring(0, tab).split(" ");
            return fields.length == 3 ? new Entry(fields[0], fields[1], fields[2]) : null;
        }

        static Entry find(Proc listing, String path) {
            if (!listing.ok()) return null;
            for (String line : listing.out().split("\0")) {
                int tab = line.indexOf('\t');
                if (tab >= 0 && line.substring(tab + 1).equals(path)) return parse(line, tab);
            }
            return null;
        }
    }

    static boolean regular(String mode) {
        return "100644".equals(mode) || "100755".equals(mode);
    }

    // Special pathspecs and names decoded with replacement still need their exact Git query.
    static boolean literal(String path) {
        return !path.startsWith(":") && path.indexOf('\uFFFD') < 0;
    }

    static Entry entryAt(String tree, String path) {
        return Entry.find(Proc.run(Ctx.root, "git", "ls-tree", "-z", "--full-tree", tree, "--", path), path);
    }

    // A raw diff names the head entry for additions and edits. An absent entry may be an unchanged path or a new folder.
    Entry headEntry(String path) {
        Entry entry = entries.get(path);
        return entry != null && literal(path) ? entry : entryAt(head, path);
    }

    // --ignore-submodules=none: a submodule entry counts whatever .gitmodules, which the change itself can write, or git's settings say of it.
    // --raw gives the status and path that --name-status gives, after the modes before and after: ":100644 160000 <id> <id> T".
    static Change between(String base, String baseName, String head) {
        Proc diff = Proc.run(Ctx.root, "git", "diff", "--raw", "--no-abbrev", "--no-renames", "--ignore-submodules=none", "-z", base, head);
        if (!diff.ok()) throw new UsageException("git diff failed: " + diff.err().strip());
        return new Change(base, baseName, head, diff.out());
    }

    private Change(String base, String baseName, String head, String raw) {
        this.base = base;
        this.baseName = baseName;
        this.head = head;
        List<File> files = new ArrayList<>();
        Map<String, Entry> entries = new HashMap<>();
        Set<String> submodules = new HashSet<>(), modeOnly = new HashSet<>();
        String[] parts = raw.split("\0");
        for (int i = 0; i + 1 < parts.length; i += 2) {
            String[] meta = parts[i].split(" ");
            String status = meta[meta.length - 1].substring(0, 1), path = parts[i + 1];
            files.add(new File(status, path));
            if (!status.equals("D")) {
                String type = meta[1].equals("160000") ? "commit" : meta[1].equals("040000") ? "tree" : "blob";
                entries.put(path, new Entry(meta[1], type, meta[3]));
            }
            if (status.equals("M") && meta[2].equals(meta[3])) modeOnly.add(path);
            if (meta[0].equals(":160000") || meta[1].equals("160000")) submodules.add(path);
        }
        this.files = List.copyOf(files);
        this.entries = java.util.Collections.unmodifiableMap(entries);
        this.submodules = Set.copyOf(submodules);
        this.modeOnly = Set.copyOf(modeOnly);
    }

    private record Base(String commit, String name) {}

    private static Base base(String option, String event) {
        if (option != null && !option.isBlank()) {
            String commit = option.startsWith("-") ? "" : Git.commitId(option);
            if (commit.isEmpty()) throw new UsageException("--base " + option + " is not a commit of this repository");
            return new Base(option.equals("HEAD") || !Git.refExists("HEAD") ? commit : mergeBase(option, false), "--base " + option);
        }
        if (!Git.refExists("HEAD")) return new Base(emptyTree(), "an empty repository (no commit yet)");
        if (!event.isEmpty()) {
            String ref = "refs/remotes/origin/" + event;
            baseTip(ref, "");
            return new Base(mergeBase(ref, true), Trusted.shortName(ref));
        }
        String ref = baseRef();
        if (ref != null) return new Base(mergeBase(ref, false), shortName(ref));
        return new Base(Git.commitId("HEAD"), "HEAD (no base branch found: only uncommitted changes are checked)");
    }

    // The base branch of a checkout where none is named, by its full name; null where there is none.
    public static String baseRef() {
        // Full names: a short origin/main resolves first to a local branch of that name.
        List<String> candidates = new ArrayList<>();
        if (Files.isRegularFile(Ctx.root.resolve(".agent/sdlc.yml"))) candidates.add("refs/remotes/origin/" + Ctx.cfg.baseBranch());
        Proc remoteHead = Proc.run(Ctx.root, "git", "symbolic-ref", "-q", "refs/remotes/origin/HEAD");
        if (remoteHead.ok() && !remoteHead.out().isBlank()) candidates.add(remoteHead.out().strip());
        for (String prefix : List.of("refs/remotes/origin/", "refs/heads/")) {
            for (String b : List.of("main", "master", "develop")) candidates.add(prefix + b);
        }
        return Git.firstCommit(candidates);
    }

    private static String shortName(String ref) {
        return ref.startsWith("refs/heads/") ? ref.substring("refs/heads/".length()) : Trusted.shortName(ref);
    }

    static String mergeBase(String ref, boolean requireCommon) {
        Proc p = Proc.run(Ctx.root, "git", "merge-base", ref, "HEAD");
        if (p.ok() && !p.out().isBlank()) return p.out().strip();
        if (requireCommon) throw new UsageException("this checkout has no commit in common with " + Trusted.shortName(ref) + " (a shallow clone?): fetch more history");
        return Git.commitId(ref);
    }

    static String baseTip(String ref, String branch) {
        String tip = Git.commitId(ref);
        if (!tip.isEmpty()) return tip;
        String fetch = branch.isEmpty() ? "git fetch origin" : "git fetch origin " + branch;
        throw new UsageException("the base branch " + Trusted.shortName(ref) + " is not in this checkout: fetch it first (" + fetch + ")");
    }

    private static Path objects;
    private static Thread removal;

    private static synchronized Path objects() throws IOException {
        if (objects == null) {
            Path dir = Files.createTempDirectory("sdlc-objects");
            removal = new Thread(() -> sdlc.util.Fs.removeTree(dir));
            Runtime.getRuntime().addShutdownHook(removal);
            String inherited = System.getenv("GIT_ALTERNATE_OBJECT_DIRECTORIES");
            Proc.ENV.merge("GIT_ALTERNATE_OBJECT_DIRECTORIES", (inherited == null || inherited.isBlank() ? "" : inherited + java.io.File.pathSeparator) + dir,
                    (a, b) -> a + java.io.File.pathSeparator + dir);
            objects = dir;
        }
        return objects;
    }

    // Whether the folder of the objects is made and is removed when the process ends (its removal is a hook of the process's end).
    static synchronized boolean objectsRemovedAtExit() {
        if (objects == null || removal == null) return false;
        try {
            if (!Runtime.getRuntime().removeShutdownHook(removal)) return false;
            Runtime.getRuntime().addShutdownHook(removal);
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private static String snapshot(Path index) {
        Path tmp = null;
        try {
            tmp = Files.createTempFile("sdlc-index", "");
            // the copy keeps the index's timestamp: git trusts a file's size and time unless the index is not newer than it
            if (Files.isRegularFile(index)) Files.copy(index, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
            else Files.delete(tmp);
            Proc od = Proc.run(Ctx.root, "git", "rev-parse", "--git-path", "objects");
            if (!od.ok()) throw new UsageException("cannot find the repository's objects: " + od.err().strip());
            String repoObjects = Ctx.root.resolve(od.out().strip()).toString();
            String mine = objects().toString();
            String inherited = System.getenv("GIT_ALTERNATE_OBJECT_DIRECTORIES");
            Map<String, String> env = Map.of("GIT_INDEX_FILE", tmp.toString(), "GIT_OBJECT_DIRECTORY", mine,
                    "GIT_ALTERNATE_OBJECT_DIRECTORIES", repoObjects + (inherited == null || inherited.isBlank() ? "" : java.io.File.pathSeparator + inherited));
            lookAtEveryFile(env);
            Proc add = sdlc.core.Submodules.quiet(Ctx.root, () -> Proc.runWithEnv(Ctx.root, env, null, 300, "git", "add", "-A", "--", "."));
            if (!add.ok()) throw new UsageException("cannot record the working tree (git add): " + add.err().strip());
            Proc tree = Proc.runWithEnv(Ctx.root, env, null, 120, "git", "write-tree");
            if (!tree.ok()) throw new UsageException("cannot record the working tree (git write-tree): " + tree.err().strip());
            return tree.out().strip();
        } catch (IOException e) {
            throw new UsageException("cannot record the working tree: " + e.getMessage());
        } finally {
            try {
                if (tmp != null) {
                    Files.deleteIfExists(tmp);
                    Files.deleteIfExists(Path.of(tmp + ".lock"));
                }
            } catch (IOException ignored) {
            }
        }
    }

    private static void lookAtEveryFile(Map<String, String> env) {
        Proc flagged = Proc.runWithEnv(Ctx.root, env, null, 120, "git", "ls-files", "-v", "-z");
        if (!flagged.ok()) throw new UsageException("cannot record the working tree (git ls-files): " + flagged.err().strip());
        StringBuilder clear = new StringBuilder(), missing = new StringBuilder();
        for (String entry : flagged.out().split("\0")) {
            if (entry.length() < 3) continue;
            char tag = entry.charAt(0);
            boolean skip = tag == 'S' || tag == 's';
            if (!skip && !Character.isLowerCase(tag)) continue;
            String path = entry.substring(2);
            boolean absent = skip && !Files.exists(Ctx.root.resolve(path), java.nio.file.LinkOption.NOFOLLOW_LINKS);
            (absent ? missing : clear).append(path).append('\0');
        }
        if (missing.length() > 0) {
            boolean sparse = Proc.run(Ctx.root, "git", "config", "--bool", "core.sparseCheckout").out().strip().equals("true");
            if (!sparse) {
                clear.append(missing);
            } else {
                Proc inside = Proc.runWithInput(Ctx.root, missing.toString(), 120, "git", "sparse-checkout", "check-rules", "-z");
                if (!inside.ok()) {
                    throw new UsageException("this is a sparse checkout with files that are not on disk, and this git cannot say which of them the sparse rules leave out "
                            + "(git sparse-checkout check-rules needs git 2.41): " + inside.err().strip());
                }
                for (String path : inside.out().split("\0")) if (!path.isEmpty()) clear.append(path).append('\0');
            }
        }
        if (clear.length() == 0) return;
        // one flag per call: given both, git clears only the first
        for (String flag : List.of("--no-assume-unchanged", "--no-skip-worktree")) {
            Proc update = Proc.runWithEnv(Ctx.root, env, clear.toString(), 120, "git", "update-index", flag, "-z", "--stdin");
            if (!update.ok()) throw new UsageException("cannot record the working tree (git update-index): " + update.err().strip());
        }
    }

    public boolean isEmpty() {
        return files.isEmpty();
    }

    public List<String> paths(String statuses) {
        return files.stream().filter(f -> statuses.contains(f.status())).map(File::path).toList();
    }

    // A special pathspec, a name decoded with replacement or a submodule needs the original Git query.
    boolean batchable(String path) {
        return literal(path) && !submodules.contains(path);
    }

    // Changed files already have the id from the measured tree. Inherited tests may be outside the diff.
    String blobId(String path) {
        Entry b = entries.get(path);
        if (b != null && batchable(path)) return b.id();
        Proc p = Proc.run(Ctx.root, "git", "rev-parse", "-q", "--verify", head + ":" + path);
        if (!p.ok() || p.out().isBlank()) throw new UsageException("cannot read " + path + " as verify measured it (git rev-parse): " + p.err().strip());
        return p.out().strip();
    }

    public static java.util.function.Consumer<String> wholeRead = path -> {};

    public String before(String path) {
        wholeRead.accept(path);
        return Trusted.read(base, path);
    }

    public String after(String path) {
        wholeRead.accept(path);
        return Trusted.read(head, path);
    }

    // Only the raw diff can establish absence of a file. A path without a file can still be a directory.
    Map<String, String> prefetch(java.util.function.Predicate<String> needed) {
        Map<String, String> texts = new HashMap<>();
        List<String> objects = new ArrayList<>();
        for (File file : files) {
            String path = file.path();
            if (!needed.test(path) || !batchable(path)) continue;
            wholeRead.accept(path);
            String before = base + ":" + path, after = head + ":" + path;
            if (file.status().equals("A")) texts.put(before, null);
            else objects.add(before);
            if (file.status().equals("D")) texts.put(after, null);
            else objects.add(after);
        }
        texts.putAll(Git.prefetch(objects));
        return texts;
    }

    // Readers that also care about directories retry anything other than a complete blob.
    String read(Map<String, String> texts, String tree, String path) {
        String text = texts.get(tree + ":" + path);
        return text != null ? text : tree.equals(base) ? before(path) : after(path);
    }

    Git.Patch patch() {
        return Git.changedLines(Git.patch(base, head));
    }

    public Map<String, List<String>> addedLines() {
        return Git.addedLines(Git.patch(base, head));
    }

    public Map<String, List<String>> removedLines() {
        return Git.removedLines(Git.patch(base, head));
    }
}
