package sdlc.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Shared file operations. Name and parent are non-null even for roots and single-component relative paths. */
public final class Fs {
    private Fs() {}

    // The next LF or the end of the file. A bare CR stays in the line.
    public static int lineEnd(String text, int i) {
        int end = text.indexOf('\n', i);
        return end < 0 ? text.length() : end;
    }

    // Like /+$, including its match just before a final line break. Scan the suffix only once.
    public static String stripTrailingSlashes(String path) {
        int end = path.length();
        if (path.endsWith("\r\n")) end -= 2;
        else if (end > 0 && "\n\r\u0085\u2028\u2029".indexOf(path.charAt(end - 1)) >= 0) end--;
        int at = end;
        while (at > 0 && path.charAt(at - 1) == '/') at--;
        return at == end ? path : path.substring(0, at).concat(path.substring(end));
    }

    /** The last component of a slash-delimited string. Backslashes here are part of the name. */
    public static String fileName(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    public static String relative(Path root, Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }

    public static String name(Path p) {
        Path n = p.getFileName();
        return n == null ? "" : n.toString();
    }

    public static Path parent(Path p) {
        Path a = p.toAbsolutePath();
        Path up = a.getParent();
        return up == null ? a : up;
    }

    public static void makeParent(Path p) throws IOException {
        Files.createDirectories(parent(p));
    }

    private static final java.nio.file.LinkOption NOFOLLOW = java.nio.file.LinkOption.NOFOLLOW_LINKS;

    /** Read strict UTF-8 without following a link at the file. Null if it exceeds the byte limit. */
    public static String utf8(Path file, int limit) throws IOException {
        try (var in = Files.newInputStream(file, NOFOLLOW)) {
            byte[] bytes = in.readNBytes(limit + 1);
            return bytes.length > limit ? null : StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        }
    }

    // Removes the tree at root and says whether nothing of it is left. It does not throw, and it ends: it walks the tree once, depth first, with a
    // stack of its own. Each entry is read once; a folder is given rights at most twice and listed at most twice, and is never gone down again;
    // each entry is deleted at most three times (once more after a read-only file is made writable, once more after its folder, inside root, is
    // opened). So it makes at most 16 calls of the file system for each entry, and looks at the clock once for each: past the deadline it stops
    // and leaves the rest. It never follows a link: a link is removed as a file, and rights are never changed through one. A folder inside root (root
    // too) whose owner lacks the right to read, write or enter it is given those rights before it is listed. A path that is not there is gone.
    public static boolean removeTree(Path root) {
        return removeTree(root, Long.MAX_VALUE, System::nanoTime);
    }

    public static boolean removeTree(Path root, long deadline, java.util.function.LongSupplier clock) {
        try {
            MADE.get()[0] = 0;
            java.util.Deque<Folder> down = new java.util.ArrayDeque<>();
            enter(root, root, down);
            while (!down.isEmpty()) {
                if (clock.getAsLong() >= deadline) return false;
                Folder f = down.peek();
                if (f.kids.hasNext()) enter(f.kids.next(), root, down);
                else {
                    down.pop();
                    gone(f.path, true, root);
                }
            }
            return Files.notExists(root, NOFOLLOW);
        } catch (RuntimeException | Error e) {
            return false;
        }
    }

    private record Folder(Path path, java.util.Iterator<Path> kids) {}

    // A folder is opened where its owner lacks a right, listed and put on the stack; anything else is deleted now. What cannot be read is left.
    private static void enter(Path p, Path root, java.util.Deque<Folder> down) {
        java.nio.file.attribute.BasicFileAttributes a;
        try {
            a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class, NOFOLLOW);
        } catch (IOException | RuntimeException e) {
            return;
        }
        if (!a.isDirectory()) {
            gone(p, false, root);
            return;
        }
        open(p, false);
        List<Path> kids = list(p);
        if (kids == null && open(p, true)) kids = list(p);
        down.push(new Folder(p, kids == null ? java.util.Collections.emptyIterator() : kids.iterator()));
    }

    // Deletes one entry whose folder's entries were dealt with; it never goes down into it again.
    private static boolean gone(Path p, boolean folder, Path root) {
        if (delete(p)) return true;
        if (!folder) {
            writable(p);
            if (delete(p)) return true;
        }
        Path up = p.getParent();
        return up != null && !p.equals(root) && up.startsWith(root) && open(up, true) && delete(p);
    }

    private static final List<java.nio.file.attribute.PosixFilePermission> OWNER = List.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ,
            java.nio.file.attribute.PosixFilePermission.OWNER_WRITE, java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);

    public static List<Path> children(Path dir) throws IOException {
        try (var paths = Files.list(dir)) {
            return paths.toList();
        }
    }

    public static List<Path> sortedChildren(Path dir, java.util.function.Predicate<Path> keep) throws IOException {
        try (var paths = Files.list(dir)) {
            return paths.filter(keep).sorted().toList();
        }
    }

    // As with Files.walk followed by isRegularFile, include file links without descending into directory links.
    public static List<Path> sortedFiles(Path root) throws IOException {
        try (var paths = Files.find(root, Integer.MAX_VALUE, (p, a) -> a.isRegularFile() || a.isSymbolicLink() && Files.isRegularFile(p))) {
            return paths.sorted().toList();
        }
    }

    private static List<Path> list(Path dir) {
        try {
            return children(dir);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // A seam of the self tests: asked before each delete, in its place, it may refuse it (false), or throw, as a file system may.
    private static java.util.function.Predicate<Path> deleting = p -> true;

    public static void deleting(java.util.function.Predicate<Path> seam) {
        deleting = seam == null ? p -> true : seam;
    }

    // A seam of the self tests: where set, a removal that makes more deletes than this stops there (it says the tree is not gone), and is counted in
    // overCap: no removal of theirs comes near it, so a walk that goes down a folder again ends in seconds and is seen.
    private static volatile long cap = Long.MAX_VALUE;
    private static final java.util.concurrent.atomic.AtomicLong OVER = new java.util.concurrent.atomic.AtomicLong();
    private static final ThreadLocal<long[]> MADE = ThreadLocal.withInitial(() -> new long[1]);

    public static void deletesAtMost(long n) {
        cap = n;
    }

    public static long overCap() {
        return OVER.get();
    }

    private static boolean delete(Path p) {
        if (++MADE.get()[0] > cap) {
            OVER.incrementAndGet();
            throw new IllegalStateException("more than " + cap + " deletes in one removal");
        }
        try {
            if (!deleting.test(p)) return false;
            Files.deleteIfExists(p);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Gives the owner the rights to list a folder and to write in it, where one is missing. Nothing happens to a link. */
    public static void open(Path dir) {
        if (!Files.isWritable(dir) || !Files.isReadable(dir) || !Files.isExecutable(dir)) open(dir, true);
    }

    // Gives the owner read, write and enter rights on a folder that is no link; whether it could. The JDK sets rights without following a link only
    // by opening the file, which a folder of no rights does not allow: so the rights are set on the path just found to be a folder, not a link.
    // Before listing, leave accessible directories alone. On a retry, also clear DOS read-only.
    private static boolean open(Path dir, boolean retry) {
        try {
            java.nio.file.attribute.PosixFileAttributeView posix = Files.getFileAttributeView(dir, java.nio.file.attribute.PosixFileAttributeView.class, NOFOLLOW);
            if (posix != null) {
                java.nio.file.attribute.PosixFileAttributes now = posix.readAttributes();
                if (!now.isDirectory()) return false;
                if (!retry && now.permissions().containsAll(OWNER)) return true;
                java.util.Set<java.nio.file.attribute.PosixFilePermission> rights = new java.util.HashSet<>(now.permissions());
                rights.addAll(OWNER);
                Files.setPosixFilePermissions(dir, rights);
                return true;
            }
            return retry && Files.isDirectory(dir, NOFOLLOW) && writable(dir);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // A file marked read-only (which Windows will not delete) is made writable, never through a link.
    private static boolean writable(Path file) {
        try {
            java.nio.file.attribute.DosFileAttributeView dos = Files.getFileAttributeView(file, java.nio.file.attribute.DosFileAttributeView.class, NOFOLLOW);
            if (dos != null) dos.setReadOnly(false);
            return dos != null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
