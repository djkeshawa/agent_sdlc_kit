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
import java.util.Map;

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
            closed(repo, posix);
            hangs(repo, posix);
            settings(repo, posix);
            writes(repo);
            linked(repo, posix);
            isolated(repo, posix);
            cached(repo);
            temp(repo, posix);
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
        // In Java, not mv: the bundle's smoke test runs the self tests with sh and git alone on the PATH.
        Files.move(repo.resolve(PAY + "In.java"), repo.resolve(PAY + "In2.java"));
        String renamed = Verify.fingerprint();
        Files.move(repo.resolve(PAY + "In2.java"), repo.resolve(PAY + "In.java"));
        check("fingerprint: a renamed file with the same content moves it (mv In.java In2.java)", !renamed.equals(base) && base.equals(Verify.fingerprint()));
        boolean x = posix && sh(repo, "chmod +x " + PAY + "In.java");
        String mode = Verify.fingerprint();
        if (x) sh(repo, "chmod -x " + PAY + "In.java");
        check("fingerprint: a file made executable moves it", !x || !mode.equals(base) && base.equals(Verify.fingerprint()));
        boolean link = posix && sh(repo, "ln -sfn Same.java " + PAY + "Link.java");
        String retarget = Verify.fingerprint();
        // Only where the link was made: git for Windows' ln -s copies the file, and the copy would move every print after it.
        if (link) sh(repo, "ln -sfn In.java " + PAY + "Link.java");
        check("fingerprint: a link pointed at another file of the same content moves it", !link || !retarget.equals(base) && base.equals(Verify.fingerprint()));
        // Its bytes as they were: a checkout where git's system config turns line ends (Windows) wrote CRLF.
        sdlc.workflow.Fingerprint.Print before = Verify.print();
        byte[] was = Files.readAllBytes(repo.resolve(PAY + "Out.java"));
        git(repo, "update-index", "--assume-unchanged", PAY + "Out.java");
        write(repo, PAY + "Out.java", "package demo.pay;\nclass Out { int changed; }\n");
        String trusted = Verify.fingerprint();
        Files.write(repo.resolve(PAY + "Out.java"), was);
        git(repo, "update-index", "--no-assume-unchanged", PAY + "Out.java");
        sdlc.workflow.Fingerprint.Print after = Verify.print();
        String back = after.hash();
        check("fingerprint: a change to a file marked assume-unchanged moves it (" + !trusted.equals(base) + " " + base.equals(back) + " "
                + trusted.startsWith("unknown") + " " + Arrays.equals(was, Files.readAllBytes(repo.resolve(PAY + "Out.java"))) + " " + differ(before, after) + ")",
                !trusted.equals(base) && base.equals(back));
    }

    // Files no build reads: ignored by git, or in a folder the fingerprint leaves out.
    private static void ignored(Path repo) throws IOException {
        String base = Verify.fingerprint();
        write(repo, "ignored/A.java", "x\n");
        write(repo, "target/classes/A.class", "x\n");
        write(repo, "out/B.java", "x\n");
        write(repo, "build/generated/G.java", "x\n");
        write(repo, "docs/out/B.class", "x\n");
        write(repo, "debug.log", "x\n");
        check("fingerprint: files ignored by git or left out by the fingerprint do not move it", base.equals(Verify.fingerprint()));
        for (String dir : List.of("ignored", "target", "out", "build", "docs")) delete(repo.resolve(dir));
        Files.delete(repo.resolve("debug.log"));
        // A folder named build or out deep in the code is a package, not a build's output: an untracked source file there is code. Beside
        // a build file the folder is output again (mod/target/generated-sources).
        write(repo, "mod/pom.xml", "<project/>\n");
        git(repo, "add", "mod/pom.xml");
        String module = Verify.fingerprint();
        write(repo, "mod/target/generated-sources/G.java", "x\n");
        write(repo, "mod/build/generated/G.java", "x\n");
        boolean beside = module.equals(Verify.fingerprint()) && !module.startsWith("unknown");
        git(repo, "rm", "-q", "-f", "--cached", "mod/pom.xml");
        delete(repo.resolve("mod"));
        check("fingerprint: untracked code in target/ or build/ beside a build file is output and does not move it", beside);
        boolean counted = true;
        for (String name : List.of(PAY + "build/Plan.java", PAY + "out/W.java", "src/dist/app.js")) {
            String before = Verify.fingerprint();
            write(repo, name, "class Plan {}\n");
            String added = Verify.fingerprint();
            write(repo, name, "class Plan { broken\n");
            String edited = Verify.fingerprint();
            delete(repo.resolve(name).getParent());
            counted &= !before.equals(added) && !added.equals(edited) && !added.startsWith("unknown") && before.equals(Verify.fingerprint());
        }
        check("fingerprint: an untracked source file in a package named build, out or dist moves it, and so does an edit to it", counted);
        // The folders left out are for untracked build output: a tracked file there (a package named build, a kept fixture) is code.
        boolean moved = true;
        for (String name : List.of("target/kept.txt", PAY + "build/K.java", PAY + "out/O.java")) {
            write(repo, name, "x\n");
            git(repo, "add", name);
            String kept = Verify.fingerprint();
            write(repo, name, "y\n");
            String edited = Verify.fingerprint();
            git(repo, "rm", "-q", "-f", "--cached", name);
            moved &= !kept.equals(edited) && !kept.startsWith("unknown");
        }
        for (String dir : List.of("target", PAY + "build", PAY + "out")) delete(repo.resolve(dir));
        check("fingerprint: a tracked file under target/, build/ or out/ moves it (those folders are left out only when untracked)", moved);
        write(repo, ".sdlc/notes.txt", "x\n");
        git(repo, "add", "-f", ".sdlc/notes.txt");
        String state = Verify.fingerprint();
        write(repo, ".sdlc/notes.txt", "y\n");
        boolean still = state.equals(Verify.fingerprint());
        git(repo, "rm", "-q", "-f", "--cached", ".sdlc/notes.txt");
        Files.delete(repo.resolve(".sdlc/notes.txt"));
        check("fingerprint: the kit's own .sdlc stays out, tracked or not", still && !state.startsWith("unknown"));
    }

    // A FIFO, a link to one and a tracked file turned into one: none is opened, so the print comes at once, and a later change still moves it.
    // A folder git cannot open may hold code: the print is unknown, not one without it. Root opens any folder, so it cannot be shown so.
    private static void closed(Path repo, boolean posix) throws IOException {
        Path dir = Files.createDirectories(repo.resolve(PAY + "shut"));
        write(repo, PAY + "shut/Shut.java", "class Shut {}\n");
        boolean shut = false;
        if (posix) {
            Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("-wx--x--x"));
            shut = !Files.isReadable(dir);
        }
        String print = Verify.fingerprint();
        if (posix) Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        delete(dir);
        if (!shut) NOTE.println("  (fingerprint: every folder opens for this user, so a folder git cannot open is not checked)");
        check("fingerprint: a folder git cannot open leaves the print unknown (" + print + ")", !shut || print.startsWith("unknown"));
    }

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
        write(repo, "id.txt", "$" + "Id: one $\n");
        String one = Verify.fingerprint();
        write(repo, "id.txt", "$" + "Id: two $\n");
        String two = Verify.fingerprint();
        Files.delete(repo.resolve("id.txt"));
        Files.delete(repo.resolve(".gitattributes"));
        check("fingerprint: ident in .gitattributes does not hide an edit inside an expanded $Id$", !one.equals(two) && !one.startsWith("unknown"));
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
        excludes(repo, posix);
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

    // The user's excludes (core.excludesFile, .git/info/exclude) leave out editor and tool litter, but never code or a build file:
    // an agent cannot hide a new source file by excluding it.
    private static void excludes(Path repo, boolean posix) throws IOException {
        Path list = repo.resolve(".git/hide");
        Files.writeString(list, "*.java\n*.swp\nbin/\n__pycache__/\npom.xml\nnotes.md\nMakefile\ngo.mod\n");
        git(repo, "config", "core.excludesFile", list.toString());
        Files.writeString(repo.resolve(".git/info/exclude"), "*.kt\n*~\n");
        String base = Verify.fingerprint();
        write(repo, PAY + ".In.java.swp", "swap\n");
        write(repo, PAY + "In.java~", "backup\n");
        write(repo, "bin/demo/In.class", "cafebabe\n");
        write(repo, "src/main/python/__pycache__/m.cpython.pyc", "pyc\n");
        write(repo, "notes.md", "notes\n");
        String litter = Verify.fingerprint();
        Map<String, String> code = new java.util.LinkedHashMap<>();
        code.put(PAY + "New.java", "package demo.pay;\nclass New {}\n");
        code.put(PAY + "New.kt", "package demo.pay\n");
        code.put("pom.xml", "<project/>\n");
        code.put("Makefile", "all:\n");
        code.put("go.mod", "module demo\n");
        code.put(PAY + "notes.md", "read by the build\n");
        boolean counted = true;
        String last = litter;
        List<String> missed = new ArrayList<>();
        for (Map.Entry<String, String> e : code.entrySet()) {
            write(repo, e.getKey(), e.getValue());
            String next = Verify.fingerprint();
            if (next.equals(last) || next.startsWith("unknown")) missed.add(e.getKey());
            last = next;
        }
        for (String name : List.of(PAY + ".In.java.swp", PAY + "In.java~", "notes.md", "pom.xml")) Files.delete(repo.resolve(name));
        for (String name : code.keySet()) Files.deleteIfExists(repo.resolve(name));
        delete(repo.resolve("bin"));
        delete(repo.resolve("src/main/python"));
        git(repo, "config", "--unset", "core.excludesFile");
        Files.writeString(repo.resolve(".git/info/exclude"), "");
        check("fingerprint: swap files, backups, bin/ and __pycache__/ the user's excludes name leave it as it was", base.equals(litter) && !base.startsWith("unknown"));
        check("fingerprint: the user's excludes hide no new source file, build file or file under src/ (" + missed + ")", missed.isEmpty() && counted);
        // A .gitignore the commit does not hold, here one that ignores itself, is no rule anyone reviewed: what it hides counts.
        write(repo, PAY + "veil/.gitignore", ".gitignore\nV.java\n");
        String veiled = Verify.fingerprint();
        write(repo, PAY + "veil/V.java", "class V {}\n");
        String made = Verify.fingerprint();
        write(repo, PAY + "veil/V.java", "class V { int a; }\n");
        String edited = Verify.fingerprint();
        write(repo, ".venv/.gitignore", "*\n");
        write(repo, ".venv/lib/m.py", "x = 1\n");
        String venv = Verify.fingerprint();
        // A Python virtual environment of any other name, in python -m venv's shape: a pyvenv.cfg, its python, its site-packages and a
        // .gitignore of * at its top.
        venvAt(repo, "tools/env", "# Created by venv; see https://docs.python.org/3/library/venv.html\n*\n");
        String named = Verify.fingerprint();
        // Beside a file the commit holds (a requirements.txt added with -f), and with a UTF-8 BOM in its .gitignore, as git reads it.
        write(repo, "tools/env/requirements.txt", "pip\n");
        git(repo, "add", "-f", "tools/env/requirements.txt");
        String held = Verify.fingerprint();
        write(repo, "tools/env/lib/python3.13/site-packages/pip/more.py", "y = 2\n");
        String heldMore = Verify.fingerprint();
        git(repo, "rm", "-q", "--cached", "tools/env/requirements.txt");
        venvAt(repo, "tools/bom", "\uFEFF*\n");
        String bom = Verify.fingerprint();
        delete(repo.resolve("tools/bom"));
        check("fingerprint: a Python virtual environment beside a file the commit holds, or with a BOM in its .gitignore, leaves it as it was ("
                + held.equals(heldMore) + " " + bom.equals(Verify.fingerprint()) + ")", held.equals(heldMore) && !held.startsWith("unknown")
                && bom.equals(named) && named.equals(Verify.fingerprint()));
        // A venv is judged by its own files: one paths.code names counts, in a folder of paths.code or out of it (tools/env3/src/ is
        // one of **/src/**), and so does what a folder without the shape hides.
        venvAt(repo, PAY + "fake", "*\n");
        String fakeBare = Verify.fingerprint();
        write(repo, PAY + "fake/F.java", "class F {}\n");
        String fakeCode = Verify.fingerprint();
        venvAt(repo, "tools/env3", "*\n");
        String outBare = Verify.fingerprint();
        write(repo, "tools/env3/src/Gen.java", "class Gen {}\n");
        String outCode = Verify.fingerprint();
        // The venv beside it stays hidden: each is judged by its own files.
        write(repo, "tools/env/lib/python3.13/site-packages/pip/beside.py", "z = 3\n");
        String beside = Verify.fingerprint();
        delete(repo.resolve("tools/env/lib/python3.13/site-packages/pip/beside.py"));
        write(repo, "tools/half/pyvenv.cfg", "home = /usr/bin\n");
        write(repo, "tools/half/.gitignore", "*\n");
        write(repo, "tools/half/lib/python3.13/site-packages/m.py", "x = 1\n");
        String half = Verify.fingerprint();
        delete(repo.resolve("tools/half"));
        write(repo, "tools/half/pyvenv.cfg", "home = /usr/bin\n");
        write(repo, "tools/half/.gitignore", "*\n");
        write(repo, "tools/half/bin/python", "");
        write(repo, "tools/half/lib/m.py", "x = 1\n");
        String halfTwo = Verify.fingerprint();
        venvAt(repo, "tools/odd", "O.java\npyvenv.cfg\n.gitignore\n");
        String oddBare = Verify.fingerprint();
        write(repo, "tools/odd/O.java", "class O {}\n");
        String oddRules = Verify.fingerprint();
        delete(repo.resolve(PAY + "fake"));
        delete(repo.resolve("tools/env3"));
        delete(repo.resolve("tools/half"));
        delete(repo.resolve("tools/odd"));
        check("fingerprint: a venv holding a file paths.code names, a folder without a venv's shape, or a .gitignore of other rules than * hides nothing from it ("
                + fakeBare.equals(fakeCode) + " " + outBare.equals(outCode) + " " + beside.equals(outCode) + " " + half.equals(fakeCode) + " " + halfTwo.equals(fakeCode)
                + " " + oddBare.equals(oddRules) + ")", !fakeBare.equals(fakeCode) && !outBare.equals(outCode) && beside.equals(outCode) && !half.equals(outCode)
                && !halfTwo.equals(outCode) && !half.equals(halfTwo) && !oddBare.equals(oddRules) && !fakeCode.startsWith("unknown")
                && !outCode.startsWith("unknown") && !half.startsWith("unknown") && !oddRules.startsWith("unknown"));
        // A git repository in a venv is none python -m venv makes: what paths.code names in it counts. A .gitignore of * and other rules
        // is none it writes either. Claude Code's worktrees of this repository (.claude/worktrees/) are checkouts with their own verify.
        venvAt(repo, "tools/env5", "*\n");
        Path gen = repo.resolve("tools/env5/gen");
        Files.createDirectories(gen);
        git(gen, "init", "-q");
        write(gen, "src/G.java", "class G {}\n");
        String genOne = Verify.fingerprint();
        write(gen, "src/G.java", "class G { int edited; }\n");
        String genTwo = Verify.fingerprint();
        delete(repo.resolve("tools/env5"));
        venvAt(repo, "tools/odd2", "*\nO.java\n");
        String starBare = Verify.fingerprint();
        write(repo, "tools/odd2/O.java", "class O {}\n");
        String starCode = Verify.fingerprint();
        delete(repo.resolve("tools/odd2"));
        String noWorktree = Verify.fingerprint();
        Path tree = repo.resolve(".claude/worktrees/agent-1");
        Files.createDirectories(tree);
        git(tree, "init", "-q");
        write(tree, "src/main/java/demo/pay/W.java", "class W {}\n");
        String worktree = Verify.fingerprint();
        write(tree, "src/main/java/demo/pay/W.java", "class W { int edited; }\n");
        String worktreeEdited = Verify.fingerprint();
        delete(repo.resolve(".claude"));
        check("fingerprint: a git repository in a venv, or a venv's .gitignore of * and other rules, hides no code; Claude Code's worktrees are left out ("
                + genOne.equals(genTwo) + " " + starBare.equals(starCode) + " " + worktree.equals(noWorktree) + " " + worktreeEdited.equals(noWorktree) + ")",
                !genOne.equals(genTwo) && !genTwo.startsWith("unknown") && !starBare.equals(starCode) && !starCode.startsWith("unknown")
                && worktree.equals(noWorktree) && worktreeEdited.equals(noWorktree) && !noWorktree.startsWith("unknown"));
        // An untracked git repository in the work tree: git lists its folder alone, and the build reads its files.
        Path inner = repo.resolve(PAY + "inner");
        Files.createDirectories(inner);
        git(inner, "init", "-q");
        write(inner, "I.java", "class I {}\n");
        String innerOne = Verify.fingerprint();
        write(inner, "I.java", "class I { int changed; }\n");
        String innerTwo = Verify.fingerprint();
        delete(inner);
        check("fingerprint: an edit in an untracked git repository in the work tree moves it",
                !innerOne.equals(innerTwo) && !innerOne.startsWith("unknown") && !innerTwo.startsWith("unknown"));
        // A folder that an untracked .gitignore hides whole: the files in it count, also where its name is no UTF-8.
        write(repo, PAY + "veil/.gitignore", ".gitignore\ngen*/\n");
        String bare = Verify.fingerprint();
        write(repo, PAY + "veil/gen/G.java", "class G {}\n");
        String folder = Verify.fingerprint();
        // Deeper in such a folder, and in one whose name holds a glob's characters.
        write(repo, PAY + "veil/gen/sub/D.java", "class D {}\n");
        String deeper = Verify.fingerprint();
        write(repo, PAY + "veil/gen[x]/K.java", "class K {}\n");
        String globbed = Verify.fingerprint();
        boolean odd = !posix || System.getProperty("os.name").startsWith("Mac")
                || sh(repo.resolve(PAY + "veil"), "mkdir \"gen$(printf '\\377')\" && printf 'class H {}' > \"gen$(printf '\\377')/H.java\"");
        String oddFolder = Verify.fingerprint();
        delete(repo.resolve(PAY + "veil"));
        delete(repo.resolve(".venv"));
        delete(repo.resolve("tools"));
        check("fingerprint: an untracked .gitignore hides no source file from it, and a .venv with its own .gitignore of * leaves it as it was",
                !veiled.equals(made) && !made.equals(edited) && edited.equals(venv) && !venv.startsWith("unknown"));
        check("fingerprint: a Python virtual environment of any name leaves it as it was (" + named.equals(venv) + ")", named.equals(venv));
        // A neighbour the hidden folder's pattern (gen?x?) matches too, which a .gitignore the commit holds hides: its files do not count.
        write(repo, PAY + "w/v3/.gitignore", "genaxz/\n");
        commit(repo, "chore(PAY-1): a reviewed .gitignore");
        write(repo, PAY + "w/.gitignore", "v3/gen?x?/\n");
        write(repo, PAY + "w/v3/genaxz/N.java", "class N {}\n");
        write(repo, PAY + "w/v3/gen[x]/K.java", "class K {}\n");
        String neighbour = Verify.fingerprint();
        write(repo, PAY + "w/v3/genaxz/N.java", "class N { int changed; }\n");
        String neighbourEdited = Verify.fingerprint();
        write(repo, PAY + "w/v3/gen[x]/K.java", "class K { int changed; }\n");
        String hiddenEdited = Verify.fingerprint();
        delete(repo.resolve(PAY + "w"));
        commit(repo, "chore(PAY-1): no reviewed .gitignore");
        check("fingerprint: a neighbour that a hidden folder's pattern matches, hidden by a .gitignore the commit holds, does not count ("
                + neighbour.equals(neighbourEdited) + " " + !neighbourEdited.equals(hiddenEdited) + ")",
                neighbour.equals(neighbourEdited) && !neighbourEdited.equals(hiddenEdited) && !neighbour.startsWith("unknown"));
        check("fingerprint: the files of a folder an untracked .gitignore hides whole count, deeper in it, in one named with [ ], and one whose name is no UTF-8 too",
                !folder.equals(deeper) && !deeper.equals(globbed) && !globbed.startsWith("unknown") && !bare.equals(folder) && !bare.startsWith("unknown") && odd && (!posix || System.getProperty("os.name").startsWith("Mac") || !oddFolder.equals(folder))
                        && !oddFolder.startsWith("unknown"));
    }

    // The lines two prints do not share, for a message.
    private static String differ(sdlc.workflow.Fingerprint.Print a, sdlc.workflow.Fingerprint.Print b) {
        List<String> out = new java.util.ArrayList<>();
        java.util.Set<byte[]> names = new java.util.TreeSet<>(Arrays::compareUnsigned);
        names.addAll(a.lines().keySet());
        names.addAll(b.lines().keySet());
        for (byte[] name : names) {
            String x = a.lines().get(name);
            String y = b.lines().get(name);
            if (!java.util.Objects.equals(x, y)) out.add(new String(name, java.nio.charset.StandardCharsets.UTF_8) + ": " + x + " -> " + y);
        }
        return out.size() > 6 ? String.join("; ", out.subList(0, 6)) + " ..." : String.join("; ", out);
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
            for (int i = 0; i < 5; i++) check("fingerprint: files beyond a link to a folder", true);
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
        check("fingerprint: 400 tracked files beyond a link to a folder cost no git run each (" + runs.size() + " runs, " + millis + " ms)", runs.size() <= 10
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
        relinked(repo);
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

    // A tracked link in a tracked folder, and the folder turned into a link to a copy out of the repository: the link is read
    // through the folder's link, and pointing it elsewhere moves the print.
    private static void relinked(Path repo) throws IOException {
        Path outside = Files.createTempDirectory("sdlc-outside").toRealPath();
        try {
            Files.writeString(outside.resolve("a.txt"), "a\n");
            Files.writeString(outside.resolve("b.txt"), "b\n");
            sh(repo, "mkdir lib && echo 'class A {}' > lib/A.java && ln -s '" + outside + "/a.txt' lib/conf.txt");
            commit(repo, "chore(PROJ-1): a folder with a link");
            sh(repo, "mkdir '" + outside + "/lib' && cp -P lib/A.java lib/conf.txt '" + outside + "/lib/' && rm -r lib && ln -s '" + outside + "/lib' lib");
            String before = Verify.fingerprint();
            sh(repo, "ln -sfn '" + outside + "/b.txt' '" + outside + "/lib/conf.txt'");
            String after = Verify.fingerprint();
            check("fingerprint: a link beyond a link to a folder, pointed elsewhere, moves it", !before.equals(after) && !before.startsWith("unknown"));
        } finally {
            sh(repo, "rm -f lib");
            git(repo, "checkout", "-q", "--", "lib");
            delete(outside);
        }
    }

    // git reads only the config of the fingerprint's own folder: not the user's (HOME, XDG_CONFIG_HOME, GIT_CONFIG_GLOBAL), not the
    // system's (GIT_CONFIG_SYSTEM, /etc/gitconfig), so core.fileMode=false there leaves a mode change seen.
    private static void isolated(Path repo, boolean posix) throws IOException {
        Path home = Files.createTempDirectory("sdlc-home").toRealPath();
        Map<String, String> saved = new java.util.HashMap<>();
        List<String> keys = List.of("HOME", "XDG_CONFIG_HOME", "GIT_CONFIG_GLOBAL", "GIT_CONFIG_SYSTEM");
        for (String key : keys) if (Proc.ENV.containsKey(key)) saved.put(key, Proc.ENV.get(key));
        try {
            String loose = "[core]\n\tfileMode = false\n\ttrustctime = false\n\tcheckStat = minimal\n";
            Files.writeString(home.resolve(".gitconfig"), loose);
            Files.createDirectories(home.resolve("xdg/git"));
            Files.writeString(home.resolve("xdg/git/config"), loose);
            Files.writeString(home.resolve("global"), loose);
            Files.writeString(home.resolve("system"), loose);
            Proc.ENV.put("HOME", home.toString());
            Proc.ENV.put("XDG_CONFIG_HOME", home.resolve("xdg").toString());
            Proc.ENV.put("GIT_CONFIG_GLOBAL", home.resolve("global").toString());
            Proc.ENV.put("GIT_CONFIG_SYSTEM", home.resolve("system").toString());
            Path own = Files.createDirectory(home.resolve("own"));
            Files.createDirectories(own.resolve("objects"));
            Files.createDirectories(own.resolve("refs"));
            Files.writeString(own.resolve("HEAD"), "ref: refs/heads/fingerprint\n");
            Files.writeString(own.resolve("config"), sdlc.workflow.Fingerprint.config() + "[sdlc]\n\town = 1\n");
            Proc.Raw listed = Proc.raw(repo, sdlc.workflow.Fingerprint.ownEnv(own), null, 30, "git", "config", "--list", "--show-origin");
            String text = new String(listed.out(), java.nio.charset.StandardCharsets.UTF_8);
            List<String> lines = text.lines().toList();
            String origin = lines.stream().filter(l -> l.endsWith("\tsdlc.own=1")).map(l -> l.substring(0, l.indexOf('\t') + 1)).findFirst().orElse("none");
            check("fingerprint: its git reads no config but its own (" + lines + ")", listed.code() == 0 && text.contains("sdlc.own=1")
                    && lines.stream().allMatch(l -> l.startsWith(origin)));
            // Files at most this big are hashed in one read; a bigger one goes through git's stream path, many times slower.
            check("fingerprint: its own config lets git hash files up to 2000 MB in one read", lines.contains(origin + "core.bigfilethreshold=2000m"));
            if (posix) {
                String plain = Verify.fingerprint();
                sh(repo, "chmod +x " + PAY + "In.java");
                String executable = Verify.fingerprint();
                sh(repo, "chmod -x " + PAY + "In.java");
                check("fingerprint: core.fileMode=false in ~/.gitconfig, the XDG config, GIT_CONFIG_GLOBAL or GIT_CONFIG_SYSTEM leaves a mode change seen",
                        !plain.equals(executable) && !plain.startsWith("unknown"));
            } else {
                check("fingerprint: core.fileMode=false in the user's or the system's config", true);
            }
        } finally {
            for (String key : keys) {
                if (saved.containsKey(key)) Proc.ENV.put(key, saved.get(key));
                else Proc.ENV.remove(key);
            }
            delete(home);
        }
    }

    // The kept index: an unchanged big file is not read again, and an edit that puts the old file time back is still seen, the same
    // second included (git compares whole seconds); a damaged kept index costs time, not the print.
    private static void cached(Path repo) throws IOException {
        Path data = Files.createDirectories(repo.resolve("data"));
        Path big = data.resolve("big.bin");
        try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(big.toFile(), "rw")) {
            f.setLength(600L << 20);
        }
        java.nio.file.attribute.FileTime old = java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 3_600_000L);
        Files.setLastModifiedTime(big, old);
        sleep(2100);
        long t0 = System.nanoTime();
        String first = Verify.fingerprint();
        long firstMillis = (System.nanoTime() - t0) / 1_000_000;
        t0 = System.nanoTime();
        String second = Verify.fingerprint();
        long secondMillis = (System.nanoTime() - t0) / 1_000_000;
        check("fingerprint: a 600 MB file is read in one pass (" + firstMillis + " ms), and not again while it is unchanged (" + secondMillis + " ms)",
                first.equals(second) && !first.startsWith("unknown") && firstMillis < 12000
                        && (!sdlc.workflow.Fingerprint.KEEPS || secondMillis < 1500 && secondMillis * 3 < firstMillis));
        if (!sdlc.workflow.Fingerprint.KEEPS) NOTE.println("  (fingerprint: no index is kept on Windows, so each print reads every file again)");
        try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(big.toFile(), "rw")) {
            f.seek(300L << 20);
            f.write('x');
        }
        Files.setLastModifiedTime(big, old);
        String edited = Verify.fingerprint();
        check("fingerprint: a one-byte edit of a big unchanged file with its old file time put back moves it", !edited.equals(first) && !edited.startsWith("unknown"));
        Files.delete(big);
        Files.delete(data);
        Path quick = repo.resolve(PAY + "Quick.java");
        boolean seen = true;
        for (int i = 0; i < 3; i++) {
            Files.writeString(quick, "class Quick { int a; }\n");
            java.nio.file.attribute.FileTime time = Files.getLastModifiedTime(quick);
            String a = Verify.fingerprint();
            Files.writeString(quick, "class Quick { int b; }\n");
            Files.setLastModifiedTime(quick, time);
            seen &= !a.equals(Verify.fingerprint());
        }
        Proc debug = Proc.runWithEnv(repo, Map.of("GIT_INDEX_FILE", Ctx.work("fingerprint.index").toString()), null, 30, "git", "ls-files", "--debug", "--",
                PAY + "Quick.java");
        boolean zero = debug.code() == 0 && debug.out().contains("ctime: 0:0");
        check("fingerprint: an edit right after a print, its file time put back, moves it, and the kept index makes git read that file again",
                seen && (zero || !sdlc.workflow.Fingerprint.KEEPS && !Files.exists(Ctx.work("fingerprint.index"))));
        Files.delete(quick);
        String before = Verify.fingerprint();
        Files.write(Ctx.work("fingerprint.index"), "DIRC broken".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        String broken = Verify.fingerprint();
        Files.deleteIfExists(Ctx.work("fingerprint.index"));
        check("fingerprint: a damaged or missing kept index gives the same print", before.equals(broken) && broken.equals(Verify.fingerprint()) && !before.startsWith("unknown"));
        spoiled();
    }

    // The kept index forgets the stat of each entry whose ctime or mtime is at or after the start of the print, that second included.
    private static void spoiled() {
        long start = 1_700_000_000L;
        long[][] times = {{start - 5, start}, {start, start - 5}, {start - 5, start - 5}, {start + 3, start + 3}};
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.writeBytes(new byte[] {'D', 'I', 'R', 'C', 0, 0, 0, 2, 0, 0, 0, (byte) times.length});
        for (int i = 0; i < times.length; i++) {
            java.nio.ByteBuffer e = java.nio.ByteBuffer.allocate(72);
            e.putInt((int) times[i][0]).putInt(7).putInt((int) times[i][1]).putInt(7).putInt(1).putInt(2).putInt(0100644).putInt(0).putInt(0).putInt(5);
            e.put(new byte[20]).putShort((short) 3).put(("f" + i + "x").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            b.writeBytes(e.array());
        }
        b.writeBytes(new byte[20]);
        byte[] index = b.toByteArray();
        boolean ok;
        List<Boolean> zeroed = new ArrayList<>();
        try {
            java.lang.reflect.Method spoil = Class.forName("sdlc.workflow.IndexFile").getDeclaredMethod("spoil", byte[].class, long.class);
            java.lang.reflect.Method valid = Class.forName("sdlc.workflow.IndexFile").getDeclaredMethod("valid", byte[].class);
            spoil.setAccessible(true);
            valid.setAccessible(true);
            ok = (Boolean) spoil.invoke(null, index, start) && (Boolean) valid.invoke(null, index);
            for (int i = 0; i < times.length; i++) {
                java.nio.ByteBuffer e = java.nio.ByteBuffer.wrap(index, 12 + 72 * i, 72);
                zeroed.add(e.getInt() == 0 && e.getInt() == 0 && e.getInt() == (int) times[i][1]);
            }
        } catch (ReflectiveOperationException e) {
            ok = false;
        }
        check("fingerprint: the kept index forgets the stat of a file changed or made at or after the print's start, and keeps an older one's ("
                + zeroed + ")", ok && zeroed.equals(List.of(true, true, false, true)));
    }

    // The throwaway git folder: removed after each print, an old one left by a killed print removed by the next, and one inside the
    // work tree (the temporary folder may be there, also through a link) left out of the print.
    private static void temp(Path repo, boolean posix) throws IOException {
        Path root = Files.createTempDirectory("sdlc-temp").toRealPath();
        Path saved = sdlc.workflow.Fingerprint.tempRoot;
        try {
            sdlc.workflow.Fingerprint.tempRoot = root;
            Path stale = root.resolve("sdlc-verify-gitstale");
            Files.createDirectories(stale.resolve("objects"));
            Path fresh = Files.createDirectories(root.resolve("sdlc-verify-gitfresh"));
            Files.setLastModifiedTime(stale, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 2 * 3_600_000L));
            String print = Verify.fingerprint();
            List<String> left;
            try (java.util.stream.Stream<Path> s = Files.list(root)) {
                left = s.map(p -> String.valueOf(p.getFileName())).sorted().toList();
            }
            check("fingerprint: removes its throwaway folder and an hour-old one a killed print left, not a fresh one (" + left + ")",
                    left.equals(List.of("sdlc-verify-gitfresh")) && !print.startsWith("unknown"));
            Files.delete(fresh);
            // Another user's old folder is not ours to remove; only root can make one here to show it.
            Path theirs = Files.createDirectories(root.resolve("sdlc-verify-gittheirs"));
            boolean other;
            try {
                Files.setOwner(theirs, root.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("nobody"));
                other = !Files.getOwner(theirs).equals(Files.getOwner(root));
            } catch (IOException | UnsupportedOperationException e) {
                other = false;
            }
            Files.setLastModifiedTime(theirs, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 2 * 3_600_000L));
            Verify.fingerprint();
            boolean kept = Files.isDirectory(theirs);
            Files.deleteIfExists(theirs);
            check("fingerprint: leaves an hour-old throwaway folder of another user" + (other ? "" : " (not shown: only root can make one)"), !other || kept);
            Path inside = Files.createDirectories(repo.resolve("tmp-in"));
            sdlc.workflow.Fingerprint.tempRoot = inside;
            String a = Verify.fingerprint();
            boolean stable = a.equals(Verify.fingerprint()) && a.equals(print);
            if (posix) {
                Path link = root.resolve("link");
                Files.createSymbolicLink(link, inside);
                sdlc.workflow.Fingerprint.tempRoot = link;
                String b = Verify.fingerprint();
                stable &= b.equals(Verify.fingerprint()) && b.equals(print);
            }
            check("fingerprint: a temporary folder inside the work tree, also reached through a link, leaves it as it was", stable && !a.startsWith("unknown"));
        } finally {
            sdlc.workflow.Fingerprint.tempRoot = saved;
            if (Files.exists(repo.resolve("tmp-in"))) delete(repo.resolve("tmp-in"));
            delete(root);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // A sparse checkout: thousands of files left out of the work tree cost no git run each (three to read its rules), and a file that
    // comes back moves the print.
    // A folder in the shape python -m venv makes, with the .gitignore given.
    private static void venvAt(Path repo, String dir, String gitignore) throws IOException {
        write(repo, dir + "/pyvenv.cfg", "home = /usr/bin\n");
        write(repo, dir + "/bin/python", "");
        write(repo, dir + "/lib/python3.13/site-packages/pip/__init__.py", "x = 1\n");
        // pip 26 ships the licenses of what it vendors under a src folder, which **/src/** of paths.code names.
        write(repo, dir + "/lib/python3.13/site-packages/pip-26.2.2.dist-info/licenses/src/pip/LICENSE.txt", "MIT\n");
        Files.write(repo.resolve(dir + "/.gitignore"), gitignore.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void sparse(Path repo, boolean posix) throws IOException {
        for (int i = 0; i < 3000; i++) write(repo, "mod/f" + i + ".txt", i + "\n");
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
                + " ms)", runs.size() <= fullRuns + 4 && runs.size() <= 11 && millis < 15000 && sparse.equals(Verify.fingerprint()));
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
