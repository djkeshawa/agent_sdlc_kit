package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;

final class Scratch implements AutoCloseable {
    final Path dir;
    // how long the copy took to make, in nanoseconds: its removal takes about as long (see Witness.holdBack)
    long made;

    private Scratch(Path dir) {
        this.dir = dir;
    }

    // Short-lived tool directories. Record each one before resolving links or creating the next,
    // so a later setup failure still cleans up everything already created.
    static final class Temps implements AutoCloseable {
        // Those of every Temps that is still open, for a program that is stopped
        static final java.util.Set<Path> OPEN = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final List<Path> made = new ArrayList<>();

        Path dir(String label) throws IOException {
            Path path = Files.createTempDirectory("sdlc-" + label);
            made.add(path);
            OPEN.add(path);
            return path;
        }

        @Override public void close() {
            made.forEach(sdlc.util.Fs::removeTree);
            made.forEach(OPEN::remove);
        }
    }

    static Scratch of(String tree, String label) {
        long start = System.nanoTime();
        try {
            Scratch s = new Scratch(Files.createTempDirectory("sdlc-check-" + label + "-").toRealPath());
            try {
                s.checkout(tree, List.of());
            } catch (IOException | RuntimeException e) {
                s.close();
                throw e;
            }
            s.made = System.nanoTime() - start;
            if (logged) LOG.add(s.dir);
            return s;
        } catch (IOException e) {
            throw new UsageException("cannot create a scratch folder: " + e.getMessage());
        }
    }

    // The copies left, said or not, removed now without a time limit (the clocks of the self tests stop a removal early); how many there were.
    static int removeLeft() {
        int n = 0;
        for (java.util.Queue<Path> q : List.of(LEFT, SAID)) {
            for (Path p; (p = q.poll()) != null; n++) sdlc.util.Fs.removeTree(p);
        }
        return n;
    }

    void write(String tree, List<String> paths) throws IOException {
        if (paths.isEmpty()) return;
        for (String path : paths) prepare(path, false);
        checkout(tree, paths);
    }

    // Everything in the copy now, as the file system names it: a name in a tree may have no form in the encoding of this computer
    java.util.Set<Path> entries() throws IOException {
        try (var all = Files.walk(dir)) {
            return all.collect(java.util.stream.Collectors.toSet());
        }
    }

    // Takes the copy back to the tree, and to the entries it had then. The packages stay as they are.
    void clean(String tree, java.util.Set<Path> keep) throws IOException {
        clean(dir, keep);
        checkout(tree, List.of());
    }

    private static void clean(Path folder, java.util.Set<Path> keep) throws IOException {
        for (Path p : sdlc.util.Fs.children(folder)) {
            boolean real = Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (real && sdlc.util.Fs.name(p).equals("node_modules")) continue;
            if (!keep.contains(p)) sdlc.util.Fs.removeTree(p);
            else if (real) clean(p, keep);
        }
    }

    // A deletion must not follow a link left by a build in the temporary tree either.
    void remove(String path) throws IOException {
        prepare(path, true);
    }

    private void prepare(String path, boolean remove) throws IOException {
        Path target = dir.resolve(path).normalize();
        if (target.equals(dir) || !target.startsWith(dir)) throw new UsageException("a path that leaves the checkout: " + path);
        // Never through a link: a link on the way may lead out of the checkout.
        Path at = dir;
        Path rest = dir.relativize(target);
        for (int i = 0; i < rest.getNameCount() - 1; i++) {
            at = at.resolve(rest.getName(i));
            if (Files.isSymbolicLink(at) || Files.isRegularFile(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                if (remove) throw new IOException("cannot remove " + path + " through " + at);
                Files.delete(at);
            }
            if (!Files.exists(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        }
        if (remove || Files.isSymbolicLink(target)) Files.deleteIfExists(target);
        else if (Files.isDirectory(target, java.nio.file.LinkOption.NOFOLLOW_LINKS) && !sdlc.util.Fs.removeTree(target)) throw new IOException("cannot remove " + path);
    }

    private void checkout(String tree, List<String> paths) throws IOException {
        Path index = Files.createTempFile("sdlc-index", "");
        Files.delete(index);
        try {
            Map<String, String> env = Map.of("GIT_INDEX_FILE", index.toString());
            Proc read = Proc.runWithEnv(Ctx.root, env, null, 300, "git", "read-tree", tree);
            if (!read.ok()) throw new UsageException("git read-tree " + tree + ": " + read.err().strip());
            String prefix = "--prefix=" + dir.toString().replace('\\', '/') + "/";
            Proc out = paths.isEmpty()
                    ? Proc.runWithEnv(Ctx.root, env, null, 600, "git", "checkout-index", "-f", prefix, "-a")
                    : Proc.runWithEnv(Ctx.root, env, String.join("\0", paths) + "\0", 600, "git", "checkout-index", "-f", prefix, "-z", "--stdin");
            if (!out.ok()) throw new UsageException("git checkout-index: " + out.err().strip());
        } finally {
            Files.deleteIfExists(index);
            Files.deleteIfExists(Path.of(index + ".lock"));
        }
    }

    @Override
    public void close() {
        close(Long.MAX_VALUE, System::nanoTime);
    }

    // Removes the copy, until the deadline on the clock: what is left of it is kept for the one line the check says after its report.
    void close(long deadline, java.util.function.LongSupplier clock) {
        if (!sdlc.util.Fs.removeTree(dir, deadline, clock)) LEFT.add(dir);
    }

    // A seam of the self tests: where on, every copy made is kept in LOG, so that a test can look at the copies of its own process only.
    static volatile boolean logged;
    private static final java.util.Queue<Path> LOG = new java.util.concurrent.ConcurrentLinkedQueue<>();

    // The copies made since this was last asked, as the seam kept them.
    static List<Path> made() {
        List<Path> out = new ArrayList<>();
        for (Path p; (p = LOG.poll()) != null; ) out.add(p);
        return out;
    }

    // The copies not removed whole, since the line was last said; and those it said.
    private static final java.util.Queue<Path> LEFT = new java.util.concurrent.ConcurrentLinkedQueue<>(), SAID = new java.util.concurrent.ConcurrentLinkedQueue<>();

    // The one line that names every copy not removed whole since it was last said, or null where there is none.
    static String leftLine() {
        List<String> left = new ArrayList<>();
        for (Path p; (p = LEFT.poll()) != null; ) {
            left.add(p.toString());
            SAID.add(p);
        }
        if (left.isEmpty()) return null;
        java.util.Collections.sort(left);
        return sdlc.util.SafeOut.clean("[sdlc] could not remove all of " + (left.size() == 1 ? "a copy" : left.size() + " copies") + " the check made of the repository; "
                + "what is left is in the temporary folder: " + String.join(", ", left));
    }
}
