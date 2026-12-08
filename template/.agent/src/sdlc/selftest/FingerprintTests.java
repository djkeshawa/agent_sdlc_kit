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
import java.util.Arrays;
import java.util.List;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.util.Proc;
import sdlc.workflow.Verify;

// The build fingerprint against what the Stop hook must notice: a rename, a mode, a link's target, a file that is no file (a FIFO,
// or a link to one, which must never be opened), a sparse checkout, a file git is told to trust, a git that hangs, settings
// the agent may change, a folder turned into a link, and names git will not take.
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
            settings(repo, posix);
            writes(repo);
            linked(repo, posix);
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
        write(repo, "target/kept.txt", "x\n");
        git(repo, "add", "target/kept.txt");
        String kept = Verify.fingerprint();
        write(repo, "target/kept.txt", "y\n");
        String edited = Verify.fingerprint();
        git(repo, "rm", "-q", "-f", "--cached", "target/kept.txt");
        delete(repo.resolve("target"));
        check("fingerprint: a tracked file under a folder the fingerprint leaves out (target/) does not move it", kept.equals(edited) && !kept.startsWith("unknown"));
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

    // git that does not answer in time gives no print that could match, never one that hides a later change. A filter of the
    // repository (here a clean filter that sleeps) is never run: the fingerprint reads the bytes of the file.
    private static void hangs(Path repo, boolean posix) throws IOException {
        PrintStream quiet = System.err;
        java.io.ByteArrayOutputStream told = new java.io.ByteArrayOutputStream();
        Config cfg = Ctx.cfg;
        String broken;
        String again;
        try {
            System.setErr(new PrintStream(told, true, java.nio.charset.StandardCharsets.UTF_8));
            Ctx.cfg = null;
            broken = Verify.fingerprint();
            again = Verify.fingerprint();
        } finally {
            Ctx.cfg = cfg;
            System.setErr(quiet);
        }
        check("fingerprint: an error inside it gives a print no build matches, and says so", broken.startsWith("unknown") && !broken.equals(again)
                && told.toString(java.nio.charset.StandardCharsets.UTF_8).contains("could not be made"));
        if (!posix) {
            for (int i = 0; i < 2; i++) check("fingerprint: a git that times out gives a print no build matches, and says so", true);
            return;
        }
        git(repo, "config", "filter.slow.clean", "sleep 5; cat");
        write(repo, ".gitattributes", "*.slow filter=slow\n");
        write(repo, "a.slow", "x\n");
        PrintStream err = System.err;
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        String slow;
        String first;
        String second;
        long millis;
        try {
            System.setErr(new PrintStream(said, true, java.nio.charset.StandardCharsets.UTF_8));
            Verify.gitSeconds = 3;
            long start = System.nanoTime();
            slow = Verify.fingerprint();
            millis = (System.nanoTime() - start) / 1_000_000;
            Verify.gitSeconds = 0;
            first = Verify.fingerprint();
            second = Verify.fingerprint();
        } finally {
            System.setErr(err);
            Verify.gitSeconds = 120;
        }
        git(repo, "config", "--unset", "filter.slow.clean");
        Files.delete(repo.resolve(".gitattributes"));
        Files.delete(repo.resolve("a.slow"));
        check("fingerprint: a clean filter of the repository is not run (" + millis + " ms)", !slow.startsWith("unknown") && millis < 2500);
        check("fingerprint: a git that times out gives a print no build matches, and says so", first.startsWith("unknown") && !first.equals(second)
                && said.toString(java.nio.charset.StandardCharsets.UTF_8).contains("(exit 124)"));
    }

    // Settings the agent may change with git config or the environment: none makes the fingerprint trust a file it did not read,
    // read a file other than its bytes, or leave out a name. Each edit keeps the size and puts the file's time back.
    private static void settings(Path repo, boolean posix) throws IOException {
        Path in = repo.resolve(PAY + "In.java");
        List<String[]> configs = List.of(new String[] {"core.trustctime", "false"}, new String[] {"core.checkStat", "minimal"},
                new String[] {"core.ignoreStat", "true"}, new String[] {"core.autocrlf", "true"});
        for (String[] c : configs) {
            git(repo, "config", c[0], c[1]);
            git(repo, "add", PAY + "In.java");
            String base = Verify.fingerprint();
            java.nio.file.attribute.FileTime time = Files.getLastModifiedTime(in);
            Files.writeString(in, "package demo.pay;\nclass Ix {}\n");
            Files.setLastModifiedTime(in, time);
            String edited = Verify.fingerprint();
            // Not git checkout: with these settings git itself trusts the old file time and would leave the edit in place.
            Files.writeString(in, "package demo.pay;\nclass In {}\n");
            git(repo, "config", "--unset", c[0]);
            check("fingerprint: with " + c[0] + "=" + c[1] + " a same-size edit with the old file time moves it", !edited.equals(base) && !edited.startsWith("unknown"));
        }
        git(repo, "config", "filter.hide.clean", "echo same");
        write(repo, ".gitattributes", "* filter=hide\n");
        String hidden = Verify.fingerprint();
        write(repo, PAY + "In.java", "package demo.pay;\nclass In { int hidden; }\n");
        String shown = Verify.fingerprint();
        git(repo, "checkout", "-q", "--", PAY + "In.java");
        git(repo, "config", "--unset", "filter.hide.clean");
        Files.delete(repo.resolve(".gitattributes"));
        check("fingerprint: a clean filter that gives every file the same text does not hide a change", !hidden.equals(shown));
        write(repo, ".gitattributes", "*.txt ident\n");
        write(repo, "id.txt", "$Id: one $\n");
        String one = Verify.fingerprint();
        write(repo, "id.txt", "$Id: two $\n");
        String two = Verify.fingerprint();
        Files.delete(repo.resolve("id.txt"));
        Files.delete(repo.resolve(".gitattributes"));
        check("fingerprint: ident in .gitattributes does not hide an edit inside $Id: ... $", !one.equals(two) && !one.startsWith("unknown"));
        Path home = Files.createTempDirectory("sdlc-home").toRealPath();
        String user = Proc.ENV.get("HOME");
        try {
            Files.writeString(home.resolve("attributes"), "* filter=hide\n");
            Files.writeString(home.resolve(".gitconfig"), "[filter \"hide\"]\n\tclean = echo same\n[core]\n\tattributesFile = " + home.resolve("attributes").toString().replace('\\', '/') + "\n");
            Proc.ENV.put("HOME", home.toString());
            hidden = Verify.fingerprint();
            write(repo, PAY + "In.java", "package demo.pay;\nclass In { int hidden; }\n");
            shown = Verify.fingerprint();
        } finally {
            if (user == null) Proc.ENV.remove("HOME");
            else Proc.ENV.put("HOME", user);
            git(repo, "checkout", "-q", "--", PAY + "In.java");
            delete(home);
        }
        check("fingerprint: a clean filter in the user's git config does not hide a change", !hidden.equals(shown) && !hidden.startsWith("unknown"));
        Path list = repo.resolve(".git/hide-java");
        Files.writeString(list, "*.java\n");
        git(repo, "config", "core.excludesFile", list.toString());
        Files.writeString(repo.resolve(".git/info/exclude"), "*.kt\n");
        String excluded = Verify.fingerprint();
        write(repo, PAY + "New.java", "package demo.pay;\nclass New {}\n");
        write(repo, PAY + "New.kt", "package demo.pay\n");
        String seen = Verify.fingerprint();
        Files.delete(repo.resolve(PAY + "New.kt"));
        String seenJava = Verify.fingerprint();
        Files.delete(repo.resolve(PAY + "New.java"));
        git(repo, "config", "--unset", "core.excludesFile");
        Files.writeString(repo.resolve(".git/info/exclude"), "");
        check("fingerprint: core.excludesFile and .git/info/exclude leave no new file out, only .gitignore does", !excluded.equals(seen) && !seenJava.equals(seen)
                && !seenJava.equals(excluded));
        if (!posix) {
            for (int i = 0; i < 2; i++) check("fingerprint: core.fileMode=false, in config or in GIT_CONFIG_*, leaves a mode change seen", true);
            return;
        }
        git(repo, "config", "core.fileMode", "false");
        String plain = Verify.fingerprint();
        sh(repo, "chmod +x " + PAY + "In.java");
        String executable = Verify.fingerprint();
        sh(repo, "chmod -x " + PAY + "In.java");
        git(repo, "config", "--unset", "core.fileMode");
        check("fingerprint: core.fileMode=false in the config leaves a mode change seen", !plain.equals(executable));
        Proc.ENV.put("GIT_CONFIG_COUNT", "1");
        Proc.ENV.put("GIT_CONFIG_KEY_0", "core.fileMode");
        Proc.ENV.put("GIT_CONFIG_VALUE_0", "false");
        try {
            plain = Verify.fingerprint();
            sh(repo, "chmod +x " + PAY + "In.java");
            executable = Verify.fingerprint();
            sh(repo, "chmod -x " + PAY + "In.java");
        } finally {
            Proc.ENV.remove("GIT_CONFIG_COUNT");
            Proc.ENV.remove("GIT_CONFIG_KEY_0");
            Proc.ENV.remove("GIT_CONFIG_VALUE_0");
        }
        check("fingerprint: core.fileMode=false in GIT_CONFIG_* leaves a mode change seen", !plain.equals(executable));
    }

    // The fingerprint writes nothing into the repository: no object, and the index stays as it was.
    private static void writes(Path repo) throws IOException {
        write(repo, "notes.txt", "untracked\n");
        write(repo, PAY + "In.java", "package demo.pay;\nclass In { int unstaged; }\n");
        List<String> objects = objects(repo);
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        java.nio.file.attribute.FileTime time = Files.getLastModifiedTime(repo.resolve(".git/index"));
        Verify.fingerprint();
        boolean same = objects.equals(objects(repo)) && Arrays.equals(index, Files.readAllBytes(repo.resolve(".git/index")))
                && time.equals(Files.getLastModifiedTime(repo.resolve(".git/index")));
        Files.delete(repo.resolve("notes.txt"));
        git(repo, "checkout", "-q", "--", PAY + "In.java");
        check("fingerprint: writes no object into .git/objects and leaves the index as it was", same);
    }

    private static List<String> objects(Path repo) throws IOException {
        try (java.util.stream.Stream<Path> s = Files.walk(repo.resolve(".git/objects"))) {
            return s.map(Path::toString).sorted().toList();
        }
    }

    // A tracked folder turned into a link, inside the repository or out of it: git refuses each file beyond the link, so they are read
    // through it in one run, and an edit through the link moves the print. Names git will not take (.Git) are read the same way.
    private static void linked(Path repo, boolean posix) throws IOException {
        if (!posix) {
            for (int i = 0; i < 4; i++) check("fingerprint: files beyond a link to a folder", true);
            return;
        }
        sh(repo, "mkdir -p lots && for i in $(seq 1 400); do echo $i > lots/f$i.txt; done");
        commit(repo, "chore(PROJ-1): lots of files");
        sh(repo, "mv lots real && ln -s real lots");
        List<List<String>> runs = new ArrayList<>();
        Proc.watch(runs::add);
        long start = System.nanoTime();
        String linked = Verify.fingerprint();
        long millis = (System.nanoTime() - start) / 1_000_000;
        Proc.watch(null);
        check("fingerprint: 400 tracked files beyond a link to a folder cost no git run each (" + runs.size() + " runs, " + millis + " ms)", runs.size() <= 6
                && millis < 10000 && !linked.startsWith("unknown") && linked.equals(Verify.fingerprint()));
        write(repo, "real/f7.txt", "changed\n");
        check("fingerprint: an edit of a file beyond a link to a folder moves it", !linked.equals(Verify.fingerprint()));
        Path outside = Files.createTempDirectory("sdlc-outside").toRealPath();
        try {
            sh(repo, "rm lots && mv real/* '" + outside + "/' && rmdir real && ln -s '" + outside + "' lots");
            String out = Verify.fingerprint();
            Files.writeString(outside.resolve("f9.txt"), "changed outside\n");
            check("fingerprint: an edit of a file beyond a link to a folder out of the repository moves it", !out.equals(Verify.fingerprint()) && !out.startsWith("unknown"));
        } finally {
            sh(repo, "rm -f lots");
            delete(outside);
            git(repo, "checkout", "-q", "--", "lots");
        }
        boolean made = true;
        for (String dir : List.of("git~1", ".Git", ".git.")) made &= sh(repo, "mkdir -p '" + PAY + dir + "' && echo x > '" + PAY + dir + "/E.java'");
        String odd = Verify.fingerprint();
        boolean moved = !odd.startsWith("unknown");
        for (String dir : List.of("git~1", ".Git", ".git.")) {
            write(repo, PAY + dir + "/E.java", "y " + dir + "\n");
            String next = Verify.fingerprint();
            moved &= !next.equals(odd) && !next.startsWith("unknown");
            odd = next;
        }
        for (String dir : List.of("git~1", ".Git", ".git.")) delete(repo.resolve(PAY + dir));
        check("fingerprint: an edit under git~1, .Git or .git. (names git update-index ignores) moves it", !made || moved);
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
