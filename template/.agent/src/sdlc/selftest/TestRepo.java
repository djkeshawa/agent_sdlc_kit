package sdlc.selftest;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Fs;
import sdlc.util.Proc;

/** Restore the caller's checkout and remove all the suite's temporary folders, even if setup failed. */
final class TestRepo implements AutoCloseable {
    private final List<Path> folders = new ArrayList<>();

    private TestRepo() {}

    interface Suite {
        void run(TestRepo repos) throws IOException;
    }

    static void run(Suite suite) throws IOException {
        Path root = Ctx.root;
        Config config = Ctx.cfg;
        Function<String, String> env = Trusted.env;
        PrintStream out = System.out;
        try (TestRepo repos = new TestRepo()) {
            suite.run(repos);
        } finally {
            Trusted.env = env;
            Ctx.root = root;
            Ctx.cfg = config;
            if (System.out != out) System.setOut(out);
        }
    }

    Path temp(String prefix) throws IOException {
        Path dir = Files.createTempDirectory(prefix);
        folders.add(dir);
        return dir.toRealPath();
    }

    @Override
    public void close() throws IOException {
        List<Path> left = new ArrayList<>();
        for (Path dir : folders) if (!Fs.removeTree(dir)) left.add(dir);
        if (!left.isEmpty()) throw new IOException("cannot remove test folders " + left);
    }

    static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        Fs.makeParent(f);
        Files.writeString(f, text);
    }

    static void link(Path repo, String rel, String target) throws IOException {
        Path at = repo.resolve(rel);
        Fs.makeParent(at);
        Files.createSymbolicLink(at, Path.of(target));
    }

    static boolean linksMade(Path repo, String tests) {
        try {
            link(repo, "probe", "x");
            Files.delete(repo.resolve("probe"));
            return true;
        } catch (UnsupportedOperationException | IOException e) {
            if (tests != null) System.out.println("(the self tests of " + tests + " were not run: this file system makes no link: " + e.getMessage() + ")");
            return false;
        }
    }

    static void git(Path repo, String... args) {
        List<String> cmd = new ArrayList<>(List.of("git"));
        // a computer may have no name and e-mail set for git, or sign each commit
        if (args[0].equals("commit")) cmd.addAll(List.of("-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false"));
        cmd.addAll(List.of(args));
        Proc p = Proc.run(repo, cmd.toArray(new String[0]));
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
    }

    static void commit(Path repo, String subject) {
        git(repo, "add", "-A");
        commitStaged(repo, subject);
    }

    static void commitStaged(Path repo, String subject) {
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
    }

    static void reset(Path repo) {
        git(repo, "reset", "-q", "--hard");
        git(repo, "clean", "-fdq");
    }

    static void delete(Path dir) throws IOException {
        if (!Fs.removeTree(dir)) throw new IOException("cannot remove test folder " + dir);
    }
}
