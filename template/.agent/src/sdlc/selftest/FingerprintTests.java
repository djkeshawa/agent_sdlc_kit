package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.LineBreakNameTests.commit;
import static sdlc.selftest.LineBreakNameTests.delete;
import static sdlc.selftest.LineBreakNameTests.git;
import static sdlc.selftest.LineBreakNameTests.write;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.util.Proc;
import sdlc.workflow.Verify;

// The build fingerprint against what the Stop hook must notice: a rename, a mode, a link's target, a file that is no file (a FIFO,
// or a link to one, which must never be opened), a sparse checkout, a file git is told to trust, and a git that hangs.
final class FingerprintTests {
    private FingerprintTests() {}

    private static final PrintStream NOTE = System.out;
    private static final String PAY = "src/main/java/demo/pay/";

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        int savedSeconds = Verify.gitSeconds;
        Path repo = Files.createTempDirectory("sdlc-fingerprint").toRealPath();
        try {
            write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\ntools: [claude]\nbuild:\n  verify: \"true\"\n");
            write(repo, ".gitignore", ".sdlc/\nignored/\n");
            write(repo, PAY + "In.java", "package demo.pay;\nclass In {}\n");
            write(repo, PAY + "Out.java", "package demo.pay;\nclass Out {}\n");
            write(repo, PAY + "Same.java", "package demo.pay;\nclass In {}\n");
            git(repo, "init", "-q", "-b", "develop");
            boolean posix = !Proc.WINDOWS && sh(repo, "ln -s In.java " + PAY + "Link.java");
            commit(repo, "chore(PROJ-1): the base");
            Ctx.init(repo);
            moves(repo, posix);
            ignored(repo);
            special(repo, posix);
            hangs(repo, posix);
            sparse(repo, posix);
        } finally {
            Verify.gitSeconds = savedSeconds;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            sh(repo, "chmod -R u+rwx .");
            delete(repo);
        }
    }

    // What a build reads besides the bytes of a file: its name, its mode, the target of a link. Each moves the print, and undone gives the first one back.
    private static void moves(Path repo, boolean posix) throws IOException {
        String base = Verify.fingerprint();
        check("fingerprint: the same twice for unchanged files", base.equals(Verify.fingerprint()));
        sh(repo, "mv " + PAY + "In.java " + PAY + "In2.java");
        String renamed = Verify.fingerprint();
        sh(repo, "mv " + PAY + "In2.java " + PAY + "In.java");
        check("fingerprint: a renamed file with the same content moves it (mv In.java In2.java)", !renamed.equals(base) && base.equals(Verify.fingerprint()));
        boolean x = posix && sh(repo, "chmod +x " + PAY + "In.java");
        String mode = Verify.fingerprint();
        sh(repo, "chmod -x " + PAY + "In.java");
        check("fingerprint: a file made executable moves it", !x || !mode.equals(base) && base.equals(Verify.fingerprint()));
        boolean link = posix && sh(repo, "ln -sfn Same.java " + PAY + "Link.java");
        String retarget = Verify.fingerprint();
        sh(repo, "ln -sfn In.java " + PAY + "Link.java");
        check("fingerprint: a link pointed at another file of the same content moves it", !link || !retarget.equals(base) && base.equals(Verify.fingerprint()));
        git(repo, "update-index", "--assume-unchanged", PAY + "Out.java");
        write(repo, PAY + "Out.java", "package demo.pay;\nclass Out { int changed; }\n");
        String trusted = Verify.fingerprint();
        git(repo, "checkout", "-q", "--", PAY + "Out.java");
        write(repo, PAY + "Out.java", "package demo.pay;\nclass Out {}\n");
        git(repo, "update-index", "--no-assume-unchanged", PAY + "Out.java");
        check("fingerprint: a change to a file marked assume-unchanged moves it", !trusted.equals(base) && base.equals(Verify.fingerprint()));
    }

    // Files no build reads: ignored by git, or in a folder the fingerprint leaves out.
    private static void ignored(Path repo) throws IOException {
        String base = Verify.fingerprint();
        write(repo, "ignored/A.java", "x\n");
        write(repo, "target/classes/A.class", "x\n");
        write(repo, PAY + "out/B.java", "x\n");
        write(repo, "debug.log", "x\n");
        check("fingerprint: files ignored by git or left out by the fingerprint do not move it", base.equals(Verify.fingerprint()));
        for (String dir : List.of("ignored", "target", PAY + "out")) delete(repo.resolve(dir));
        Files.delete(repo.resolve("debug.log"));
    }

    // A FIFO, a link to one and a tracked file turned into one: none is opened, so the print comes at once, and a later change still moves it.
    private static void special(Path repo, boolean posix) throws IOException {
        boolean made = posix && sh(repo, "mkfifo fifo1 && ln -s \"$PWD/fifo1\" " + PAY + "A0 && mkfifo " + PAY + "A1");
        if (!made) {
            NOTE.println("  (fingerprint: no FIFO here, so a file that is no file is not checked)");
            for (int i = 0; i < 6; i++) check("fingerprint: a FIFO or a link to one", true);
            return;
        }
        Verify.gitSeconds = 5;
        long start = System.nanoTime();
        String fifo = Verify.fingerprint();
        long millis = (System.nanoTime() - start) / 1_000_000;
        check("fingerprint: a link to a FIFO and a FIFO beside the code give a print without waiting (" + millis + " ms)", millis < 4000 && !fifo.startsWith("unknown")
                && fifo.equals(Verify.fingerprint()));
        write(repo, PAY + "In.java", "package demo.pay;\nclass In { int changed; }\n");
        String changed = Verify.fingerprint();
        check("fingerprint: a change to a file after a link to a FIFO moves it", !changed.equals(fifo) && !changed.startsWith("unknown"));
        sh(repo, "rm " + PAY + "Out.java && mkfifo " + PAY + "Out.java");
        String turned = Verify.fingerprint();
        check("fingerprint: a tracked file turned into a FIFO moves it once, without waiting", !turned.equals(changed) && turned.equals(Verify.fingerprint())
                && !turned.startsWith("unknown"));
        sh(repo, "rm fifo1 " + PAY + "A0 " + PAY + "A1 " + PAY + "Out.java");
        git(repo, "checkout", "-q", "--", "src");
        boolean shut = sh(repo, "chmod 000 " + PAY + "In.java") && !Files.isReadable(repo.resolve(PAY + "In.java"));
        String unread = Verify.fingerprint();
        write(repo, PAY + "Out.java", "package demo.pay;\nclass Out { int changed; }\n");
        String after = Verify.fingerprint();
        sh(repo, "chmod 644 " + PAY + "In.java");
        git(repo, "checkout", "-q", "--", "src");
        check("fingerprint: a tracked file that cannot be read gets a fixed mark, and a change to a file after it still moves the print", !shut
                || !unread.equals(after) && !unread.startsWith("unknown") && !after.startsWith("unknown"));
        // Many such files cost no git run each; one whose name this locale cannot spell (no UTF-8) git stops at and names, and a change
        // to a file before it still moves the print.
        boolean bytes = sh(repo, "mkdir -p many && for i in $(seq 1 60); do echo $i > many/f$i; done && echo x > " + PAY + "AA.java && echo x > \"" + PAY
                + "$(printf 'A\\377.java')\"");
        commit(repo, "chore(PROJ-1): files to turn into FIFOs");
        bytes &= sh(repo, "for i in $(seq 1 60); do rm many/f$i && mkfifo many/f$i; done && rm \"" + PAY + "$(printf 'A\\377.java')\" && mkfifo \"" + PAY
                + "$(printf 'A\\377.java')\"");
        List<List<String>> runs = new ArrayList<>();
        Proc.watch(runs::add);
        String many = Verify.fingerprint();
        Proc.watch(null);
        check("fingerprint: 60 FIFOs cost no git run each (" + runs.size() + " runs), and git names the one this locale cannot spell", !bytes
                || runs.size() <= 8 && !many.startsWith("unknown") && many.equals(Verify.fingerprint()));
        write(repo, PAY + "AA.java", "y\n");
        String before = Verify.fingerprint();
        check("fingerprint: a change to a file that sorts before a FIFO git stopped at moves the print", !bytes || !before.equals(many) && !before.startsWith("unknown"));
        sh(repo, "rm -rf many \"" + PAY + "$(printf 'A\\377.java')\"");
        git(repo, "checkout", "-q", "--", ".");
        Verify.gitSeconds = 120;
    }

    // git that does not answer in time (here a clean filter that sleeps) gives no print that could match: never one that hides a later change.
    private static void hangs(Path repo, boolean posix) throws IOException {
        if (!posix) {
            check("fingerprint: a git that times out gives a print no build matches, and says so", true);
            return;
        }
        git(repo, "config", "filter.slow.clean", "sleep 5; cat");
        write(repo, ".gitattributes", "*.slow filter=slow\n");
        write(repo, "a.slow", "x\n");
        Verify.gitSeconds = 1;
        PrintStream err = System.err;
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        String first;
        String second;
        try {
            System.setErr(new PrintStream(said, true, java.nio.charset.StandardCharsets.UTF_8));
            first = Verify.fingerprint();
            second = Verify.fingerprint();
        } finally {
            System.setErr(err);
            Verify.gitSeconds = 120;
        }
        git(repo, "config", "--unset", "filter.slow.clean");
        Files.delete(repo.resolve(".gitattributes"));
        Files.delete(repo.resolve("a.slow"));
        check("fingerprint: a git that times out gives a print no build matches, and says so", first.startsWith("unknown") && !first.equals(second)
                && said.toString(java.nio.charset.StandardCharsets.UTF_8).contains("git update-index failed (exit 124)"));
    }

    // A sparse checkout: thousands of files left out of the work tree cost no git run each, and a file that comes back moves the print.
    private static void sparse(Path repo, boolean posix) throws IOException {
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 3000; i++) many.append(i).append(' ');
        sh(repo, "mkdir -p mod && for i in " + many + "; do echo $i > mod/f$i.txt; done");
        commit(repo, "chore(PROJ-1): many files");
        List<List<String>> runs = new ArrayList<>();
        Proc.watch(runs::add);
        String full = Verify.fingerprint();
        int fullRuns = runs.size();
        Proc.watch(null);
        boolean thin = sh(repo, "git config core.sparseCheckout true && printf '/*\\n!/mod/\\n' > .git/info/sparse-checkout && git read-tree -mu HEAD")
                && !Files.exists(repo.resolve("mod/f1.txt"));
        if (!thin) {
            NOTE.println("  (fingerprint: this git makes no sparse checkout, so one is not checked)");
            for (int i = 0; i < 3; i++) check("fingerprint: a sparse checkout", true);
            return;
        }
        runs.clear();
        Proc.watch(runs::add);
        long start = System.nanoTime();
        String sparse = Verify.fingerprint();
        long millis = (System.nanoTime() - start) / 1_000_000;
        Proc.watch(null);
        check("fingerprint: 3000 files left out by a sparse checkout cost no git run each (" + runs.size() + " runs, " + fullRuns + " with them there, " + millis
                + " ms)", runs.size() <= fullRuns + 1 && runs.size() <= 8 && millis < 15000 && sparse.equals(Verify.fingerprint()));
        write(repo, PAY + "In.java", "package demo.pay;\nclass In { int sparse; }\n");
        String changed = Verify.fingerprint();
        git(repo, "checkout", "-q", "--", "src");
        check("fingerprint: in a sparse checkout a change to a file moves it", !changed.equals(sparse) && sparse.equals(Verify.fingerprint()));
        write(repo, "mod/f1.txt", "back with other content\n");
        check("fingerprint: in a sparse checkout a left-out file that comes back moves it", !sparse.equals(Verify.fingerprint()) && !full.equals(sparse));
        Files.delete(repo.resolve("mod/f1.txt"));
    }

    private static boolean sh(Path dir, String script) {
        try {
            return new ProcessBuilder("sh", "-c", script).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start().waitFor() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
