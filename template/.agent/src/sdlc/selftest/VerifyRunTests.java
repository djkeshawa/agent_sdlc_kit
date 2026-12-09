package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.LineBreakNameTests.commit;
import static sdlc.selftest.LineBreakNameTests.delete;
import static sdlc.selftest.LineBreakNameTests.git;
import static sdlc.selftest.LineBreakNameTests.write;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import sdlc.Main;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.workflow.Verify;

// sdlc verify, the Stop hook and the pre-push hook around the fingerprint: what they say when no print can be made, which files a
// build changed, and a push of a commit that is not what verify built.
final class VerifyRunTests {
    private VerifyRunTests() {}

    private static final String IN = "src/main/java/demo/pay/In.java";
    private static final String BRANCH = "feature/PAY-1-names";
    private static final String LOGO = "assets/logo.bin";
    // The build: passes when In.java holds "int a". Shell built-ins only: the bundle's smoke test gives the self tests sh and git alone.
    private static final String BUILD = "while IFS= read -r l; do case $l in *'int a'*) exit 0 ;; esac; done < " + IN + "; exit 1\n";
    private static final String LOGO_SHA = "34eaf3fe4ded9f5094a070250b0e262b4418e5e7c8288088d76c776d3904325d";
    private static int code;
    private static String out = "";
    private static String err = "";

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        int savedSeconds = Verify.gitSeconds;
        Path repo = Files.createTempDirectory("sdlc-verify-run").toRealPath();
        // A pull request build names its base in GITHUB_BASE_REF (main): pre-push here is judged against this repository's develop.
        sdlc.core.Trusted.env = java.util.Map.<String, String>of()::get;
        try {
            write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PAY]\ntools: [claude]\npaths:\n  code: [\"src/**\"]\n"
                    + "build:\n  verify: \"sh build.sh\"\n  verifyWindows: \"sh build.sh\"\n");
            write(repo, ".gitignore", ".sdlc/\nbuild.sh\nnotes.txt\n");
            write(repo, "build.sh", BUILD);
            write(repo, IN, "package demo.pay;\nclass In {}\n");
            write(repo, "README.md", "# demo\n");
            // A script git keeps with LF and checks out with CRLF, and a Git LFS pointer whose file holds the bytes it names (the LFS
            // filter is not installed here, so git is told to leave that file alone).
            write(repo, ".gitattributes", "*.cmd text eol=crlf\nassets/logo.bin filter=lfs diff=lfs merge=lfs -text\n");
            write(repo, "run.cmd", "echo hi\n");
            write(repo, LOGO, "version https://git-lfs.github.com/spec/v1\noid sha256:" + LOGO_SHA + "\nsize 11\n");
            git(repo, "init", "-q", "-b", "develop");
            // A git-lfs filter of the system config (a CI runner's) whose program is not on the PATH (the bundle's smoke test) would stop git add.
            for (String key : java.util.List.of("process", "clean", "smudge")) git(repo, "config", "filter.lfs." + key, "");
            git(repo, "config", "filter.lfs.required", "false");
            commit(repo, "chore(PAY-1): the base");
            Files.delete(repo.resolve("run.cmd"));
            git(repo, "checkout", "-q", "--", "run.cmd");
            git(repo, "update-index", "--skip-worktree", LOGO);
            write(repo, LOGO, "logo bytes\n");
            git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
            git(repo, "switch", "-q", "-c", BRANCH);
            Ctx.init(repo);
            stop(repo);
            messages(repo);
            push(repo);
            shapes(repo);
            hidden(repo);
            submodules(repo);
        } finally {
            sdlc.core.Trusted.env = System::getenv;
            Verify.gitSeconds = savedSeconds;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
        }
    }

    // A print that cannot be made is new each time: the Stop hook says why, and its blocks still end after guard.maxStopBlocks.
    private static void stop(Path repo) throws IOException {
        write(repo, IN, "package demo.pay;\nclass In { int a; }\n");
        String hook = "{\"hook_event_name\":\"Stop\",\"cwd\":\"" + repo.toString().replace("\\", "\\\\") + "\"}";
        // No print can be made: its throwaway folder cannot be made in a file. A git timeout of 0 s would race a fast git.
        Path savedTemp = sdlc.workflow.Fingerprint.tempRoot;
        sdlc.workflow.Fingerprint.tempRoot = repo.resolve("README.md");
        try {
            boolean blocked = true;
            for (int i = 0; i < 3; i++) {
                main(repo, hook, "hook", "stop");
                blocked &= code == 0 && out.contains("block") && out.contains("cannot be made") && out.contains("could not be made");
            }
            main(repo, hook, "hook", "stop");
            check("verify run: the Stop hook blocks three times when no fingerprint can be made, says why, and then lets the agent stop (" + out.strip() + ")",
                    blocked && code == 0 && out.isEmpty());
        } finally {
            sdlc.workflow.Fingerprint.tempRoot = savedTemp;
            Files.deleteIfExists(Ctx.work("stop-blocks.json"));
        }
    }

    // verify says plainly that no print could be made, and names the files the build itself changed.
    private static void messages(Path repo) throws IOException {
        Path savedTemp = sdlc.workflow.Fingerprint.tempRoot;
        sdlc.workflow.Fingerprint.tempRoot = repo.resolve("README.md");
        try {
            main(repo, "", "verify");
        } finally {
            sdlc.workflow.Fingerprint.tempRoot = savedTemp;
        }
        check("verify run: verify says the fingerprint cannot be made, not that files changed (" + err.strip() + ")",
                code == 1 && err.contains("cannot be made") && err.contains("could not be made") && !err.contains("files changed") && !out.contains("running:"));
        write(repo, "build.sh", "echo x >> notes.txt; echo y >> src/main/java/demo/pay/Made.java; " + BUILD);
        main(repo, "", "verify");
        Files.deleteIfExists(repo.resolve("notes.txt"));
        Files.deleteIfExists(repo.resolve("src/main/java/demo/pay/Made.java"));
        check("verify run: verify names the files the build changed (" + err.strip() + ")",
                code == 1 && err.contains("files changed while the build ran: src/main/java/demo/pay/Made.java.") && !err.contains("notes.txt"));
        write(repo, "build.sh", BUILD);
    }

    // pre-push takes a push only of the commit verify built: not the work tree's files over another commit, not a build that read an
    // untracked code file.
    private static void push(Path repo) throws IOException {
        write(repo, "src/test/java/demo/pay/InTest.java", "package demo.pay;\nclass InTest {}\n");
        write(repo, IN, "package demo.pay;\nclass In { int b; }\n");
        commit(repo, "feat(PAY-2): field b with its test");
        write(repo, IN, "package demo.pay;\nclass In { int a; }\n");
        write(repo, "draft.txt", "an untracked note the build does not read\n");
        main(repo, "", "verify");
        boolean verified = code == 0;
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        check("verify run: pre-push blocks a commit whose files are not the verified work tree (" + err.strip() + ")",
                verified && code == 1 && err.contains("is not what verify built"));
        git(repo, "add", IN);
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q",
                "-m", "feat(PAY-2): field a");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean crlf = new String(Files.readAllBytes(repo.resolve("run.cmd")), java.nio.charset.StandardCharsets.US_ASCII).equals("echo hi\r\n");
        check("verify run: pre-push takes the commit that holds exactly the verified files: an untracked note beside them, a script checked out "
                + "with CRLF, an LFS file its pointer names (" + (out + err).strip() + ")", crlf && code == 0);
        Files.delete(repo.resolve("draft.txt"));
        write(repo, "src/main/java/demo/pay/New.java", "package demo.pay;\nclass New {}\n");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        check("verify run: pre-push blocks when the verified build read an untracked code file the commit lacks (" + err.strip() + ")",
                code == 1 && err.contains("is not what verify built: src/main/java/demo/pay/New.java differ"));
        main(repo, "", "verify");
        boolean again = code == 0;
        commit(repo, "feat(PAY-2): class New");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        check("verify run: verify, then commit the untracked code file it read, and pre-push takes the commit without a new build (" + (out + err).strip() + ")",
                again && code == 0 && !out.contains("running"));
        write(repo, LOGO, "other bytes\n");
        main(repo, "", "verify");
        again = code == 0;
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        write(repo, LOGO, "logo bytes\n");
        check("verify run: pre-push blocks an LFS file whose bytes are not those its pointer names (" + err.strip() + ")",
                again && code == 1 && err.contains("is not what verify built: " + LOGO + " differ"));
    }

    // The shapes of a pushed commit that is or is not what verify built, each from a verified work tree that is HEAD.
    private static void shapes(Path repo) throws IOException {
        main(repo, "", "verify");
        boolean ready = code == 0;
        // A pushed commit that is not HEAD: another branch, or a force push of an older commit.
        String older = sdlc.util.Proc.run(repo, "git", "rev-parse", "HEAD~1").out().strip();
        main(repo, refs(older), "git-hook", "pre-push", "origin");
        check("verify run: pre-push compares the pushed commit, not HEAD: an older commit is not what verify built (" + err.strip() + ")",
                ready && code == 1 && err.contains("is not what verify built: src/main/java/demo/pay/New.java differ"));
        String head = sdlc.util.Proc.run(repo, "git", "rev-parse", "HEAD").out().strip();
        main(repo, refs(head) + "refs/heads/feature/PAY-1-old " + older + " refs/heads/feature/PAY-1-old " + "0".repeat(40) + "\n", "git-hook", "pre-push", "origin");
        check("verify run: pre-push compares the tip of each pushed branch: HEAD and an older commit pushed together are blocked (" + err.strip() + ")",
                code == 1 && err.contains("New.java differ"));
        // The executable bit: read where the user's git reads it, not where core.fileMode is false (Windows, NTFS or vfat mounts).
        Path in = repo.resolve(IN);
        boolean posix = true;
        try {
            Files.setPosixFilePermissions(in, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (UnsupportedOperationException e) {
            posix = false;
        }
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean modeSeen = code == 1 && err.contains(IN + " differ");
        git(repo, "config", "core.fileMode", "off");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean modeless = code == 0;
        git(repo, "config", "--unset", "core.fileMode");
        if (posix) Files.setPosixFilePermissions(in, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        check("verify run: pre-push blocks a commit without the executable bit the build saw, and takes it where core.fileMode is false",
                !posix || modeSeen && modeless);
        // Line ends: CRLF in the work tree and LF in the commit, taken only where the user's git stores them so (core.autocrlf; the
        // system config of git for Windows turns it on, so the repository says false first).
        write(repo, IN, "package demo.pay;\r\nclass In { int a; }\r\n");
        git(repo, "config", "core.autocrlf", "false");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean crlfSeen = code == 1 && err.contains(IN + " differ");
        git(repo, "config", "core.autocrlf", "true");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean autocrlf = code == 0;
        // git takes yes, on and 1 for true too.
        git(repo, "config", "core.autocrlf", "yes");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        autocrlf &= code == 0;
        // And a number other than 0, or the key with no value at all.
        git(repo, "config", "core.autocrlf", "2");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean numbered = code == 0;
        git(repo, "config", "core.autocrlf", "1k");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        numbered &= code == 0;
        git(repo, "config", "--unset", "core.autocrlf");
        appendConfig(repo, "[core]\n\tautocrlf\n");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean valueless = code == 0;
        git(repo, "config", "--unset", "core.autocrlf");
        write(repo, IN, "package demo.pay;\nclass In { int a; }\n");
        check("verify run: pre-push blocks CRLF over a commit of LF, and takes it where the user's core.autocrlf (true, yes, 2, 1k or no value) stores LF ("
                + autocrlf + " " + numbered + " " + valueless + " " + err.strip() + ")", crlfSeen && autocrlf && numbered && valueless);
        // git status's own lines: a name that holds " -> " is one name (git quotes it), and a rename gives its new name.
        if (posix) {
            Ctx.init(repo);
            write(repo, "docs/a -> b.md", "a\n");
            write(repo, "docs/r1.md", "r\n");
            commit(repo, "docs(PAY-2): an arrow in a name");
            write(repo, "docs/a -> b.md", "b\n");
            git(repo, "mv", "docs/r1.md", "docs/r2.md");
            java.util.List<String> dirty = sdlc.core.Git.dirtyFiles();
            git(repo, "mv", "docs/r2.md", "docs/r1.md");
            git(repo, "rm", "-q", "-f", "docs/a -> b.md", "docs/r1.md");
            commit(repo, "docs(PAY-2): no arrow");
            check("verify run: git status's name with \" -> \" in it is read whole, and a rename by its new name (" + dirty + ")",
                    dirty.contains("docs/a -> b.md") && dirty.contains("docs/r2.md"));
        } else {
            check("verify run: git status's name with \" -> \" in it is read whole, and a rename by its new name", true);
        }
        // A Git LFS pointer in the commit counts only where .gitattributes gives the file filter=lfs, and only with its size.
        String real = "real text\n";
        String pointer = "version https://git-lfs.github.com/spec/v1\noid sha256:" + Verify.sha256(real) + "\nsize " + real.length() + "\n";
        write(repo, "docs/a.txt", pointer);
        commit(repo, "docs(PAY-2): a pointer for a file git-lfs does not manage");
        write(repo, "docs/a.txt", real);
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean fake = code == 1 && err.contains("docs/a.txt differ");
        git(repo, "rm", "-q", "-f", "docs/a.txt");
        commit(repo, "docs(PAY-2): no pointer");
        write(repo, LOGO, "logo bytes\n");
        String wrong = "version https://git-lfs.github.com/spec/v1\noid sha256:" + LOGO_SHA + "\nsize 12\n";
        git(repo, "update-index", "--no-skip-worktree", LOGO);
        write(repo, LOGO, wrong);
        git(repo, "add", LOGO);
        staged(repo, "chore(PAY-2): a pointer of the wrong size");
        git(repo, "update-index", "--skip-worktree", LOGO);
        write(repo, LOGO, "logo bytes\n");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean size = code == 1 && err.contains(LOGO + " differ");
        git(repo, "update-index", "--no-skip-worktree", LOGO);
        write(repo, LOGO, "version https://git-lfs.github.com/spec/v1\noid sha256:" + "a".repeat(64) + "\nsize 11\n");
        git(repo, "add", LOGO);
        staged(repo, "chore(PAY-2): a pointer to other bytes of that size");
        git(repo, "update-index", "--skip-worktree", LOGO);
        write(repo, LOGO, "logo bytes\n");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean oid = code == 1 && err.contains(LOGO + " differ");
        git(repo, "update-index", "--no-skip-worktree", LOGO);
        write(repo, LOGO, "version https://git-lfs.github.com/spec/v1\noid sha256:" + LOGO_SHA + "\nsize 11\n");
        git(repo, "add", LOGO);
        staged(repo, "chore(PAY-2): the pointer of the right size");
        git(repo, "update-index", "--skip-worktree", LOGO);
        write(repo, LOGO, "logo bytes\n");
        check("verify run: pre-push blocks a Git LFS pointer of a file .gitattributes gives no filter=lfs, one of the wrong size, and one of other bytes",
                fake && size && oid);
        // A .gitattributes the commit does not hold turns no bytes: an untracked one would make CRLF pass for the commit's LF.
        write(repo, "res/e.txt", "line\n");
        commit(repo, "test(PAY-2): expected text");
        write(repo, "res/e.txt", "line\r\n");
        write(repo, "res/.gitattributes", "* text\n");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean stray = code == 1 && err.contains("res/e.txt (read with res/.gitattributes");
        Files.delete(repo.resolve("res/.gitattributes"));
        write(repo, "res/e.txt", "line\n");
        check("verify run: pre-push blocks a file whose line ends only an untracked .gitattributes turns (" + err.strip() + ")", stray);
        // git's own conversions count (ident); a clean filter is a program it never runs, and the message says what to do.
        Files.writeString(repo.resolve(".gitattributes"), Files.readString(repo.resolve(".gitattributes")) + "res/v.txt ident\nres/s.txt filter=secret\n");
        write(repo, "res/v.txt", "$Id$\n");
        commit(repo, "chore(PAY-2): ident");
        Files.delete(repo.resolve("res/v.txt"));
        git(repo, "checkout", "-q", "--", "res/v.txt");
        boolean expanded = Files.readString(repo.resolve("res/v.txt")).startsWith("$" + "Id: ");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean ident = expanded && code == 0;
        String checkedOut = Files.readString(repo.resolve("res/v.txt"));
        write(repo, "res/v.txt", "$" + "Id: text the commit drops $\n");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean dropped = code == 1 && err.contains("res/v.txt (git drops the text in its $Id$ on commit)");
        String droppedMessage = err.strip();
        // A hash in it, but not the blob's: the build read a $Id$ a checkout of the commit does not hold.
        write(repo, "res/v.txt", "$" + "Id: " + "1".repeat(40) + " $\n");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        dropped &= code == 1 && err.contains("res/v.txt (git drops the text in its $Id$ on commit)");
        // Edited and committed: the work tree keeps the $Id$ of the blob it was checked out from, a blob git holds.
        Files.writeString(repo.resolve("res/v.txt"), checkedOut + "more\n");
        commit(repo, "chore(PAY-2): ident edited");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean identEdited = code == 0 && Files.readString(repo.resolve("res/v.txt")).startsWith(checkedOut);
        String identEditedMessage = err.strip();
        Files.delete(repo.resolve("res/v.txt"));
        git(repo, "checkout", "-q", "--", "res/v.txt");
        write(repo, "res/s.txt", "plain\n");
        commit(repo, "chore(PAY-2): a file with a clean filter");
        String sealed = sdlc.util.Proc.runWithInput(repo, "sealed\n", 30, "git", "hash-object", "-w", "--stdin").out().strip();
        git(repo, "update-index", "--cacheinfo", "100644," + sealed + ",res/s.txt");
        staged(repo, "chore(PAY-2): the cleaned form");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean filter = code == 1 && err.contains("res/s.txt (its clean filter secret") && err.contains("verify.ignore");
        String filtered = err.strip();
        String yml = Files.readString(repo.resolve(".agent/sdlc.yml"));
        write(repo, ".agent/sdlc.yml", yml + "verify:\n  ignore: [\"res/s.txt\"]\n");
        git(repo, "add", ".agent/sdlc.yml");
        staged(repo, "chore(PAY-2): leave the filtered file out of verify");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean ignored = code == 0;
        write(repo, ".agent/sdlc.yml", yml);
        git(repo, "rm", "-q", "-f", "res/s.txt");
        commit(repo, "chore(PAY-2): no filtered file");
        check("verify run: pre-push takes a file git's ident turns, names verify.ignore for one with a clean filter, and takes it once named there ("
                + filtered + " / " + err.strip() + ")", ident && filter && ignored);
        check("verify run: pre-push blocks a file whose $Id$ holds text git drops on commit, another hash than the blob's too, which the build read ("
                + droppedMessage + ")", dropped);
        check("verify run: pre-push takes a file git's ident turns, edited and committed, whose $Id$ still names the blob it was checked out from ("
                + identEditedMessage + ")", identEdited);
        // Files beyond a link to a folder are read by name: one changed there is not the commit's.
        boolean linked = true;
        try {
            write(repo, "deep/x.txt", "one\n");
            commit(repo, "chore(PAY-2): a deep folder");
            Files.move(repo.resolve("deep"), repo.resolve("real"));
            Files.createSymbolicLink(repo.resolve("deep"), Path.of("real"));
            write(repo, "real/x.txt", "two\n");
        } catch (UnsupportedOperationException | IOException e) {
            linked = false;
        }
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean beyond = code == 1 && err.contains("deep/x.txt differ");
        if (linked) {
            Files.delete(repo.resolve("deep"));
            Files.move(repo.resolve("real"), repo.resolve("deep"));
            git(repo, "rm", "-q", "-r", "-f", "deep");
            commit(repo, "chore(PAY-2): no deep folder");
        }
        check("verify run: pre-push blocks a file beyond a link to a folder that is not the commit's (" + err.strip() + ")", !linked || beyond);
        // A sparse checkout leaves files out of the work tree (skip-worktree): the build never saw them, and the commit holds them as
        // they were. The bit alone is no sparse checkout, nor is a file its rules take in; a tracked file deleted without it is a change.
        write(repo, "docs/far.md", "far\n");
        commit(repo, "docs(PAY-2): a far document");
        git(repo, "update-index", "--skip-worktree", "docs/far.md");
        Files.delete(repo.resolve("docs/far.md"));
        // Rules that leave the file out, but no sparse checkout on.
        Files.writeString(repo.resolve(".git/info/sparse-checkout"), "/*\n!/docs/far.md\n");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean bit = code == 1 && err.contains("docs/far.md differ");
        String bitMessage = err.strip();
        git(repo, "config", "core.sparseCheckout", "true");
        Files.writeString(repo.resolve(".git/info/sparse-checkout"), "/*\n");
        // git 2.41 and newer say which files the rules take in; an older one has no check-rules (exit 129).
        boolean rules = sdlc.util.Proc.runWithInput(repo, "", 30, "git", "sparse-checkout", "check-rules", "--no-cone", "--rules-file", ".git/info/sparse-checkout").code() != 129;
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean takenIn = !rules || code == 1 && err.contains("docs/far.md differ");
        // Sparse checkout on, but no rules file: nothing says the file is left out.
        Files.delete(repo.resolve(".git/info/sparse-checkout"));
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        takenIn &= code == 1 && err.contains("docs/far.md differ");
        Files.writeString(repo.resolve(".git/info/sparse-checkout"), "/*\n!/docs/far.md\n");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean sparse = code == 0;
        String sparseMessage = err.strip();
        // Cone mode (git sparse-checkout set --cone docs/in): its rules are folders. A file directly in docs/ is taken in, one in docs/old/
        // is left out; the rules file read as folders (/docs/) would take both in.
        git(repo, "update-index", "--no-skip-worktree", "docs/far.md");
        git(repo, "checkout", "-q", "--", "docs/far.md");
        write(repo, "docs/old/far.md", "older\n");
        commit(repo, "docs(PAY-2): an older document");
        git(repo, "update-index", "--skip-worktree", "docs/old/far.md");
        Files.delete(repo.resolve("docs/old/far.md"));
        git(repo, "config", "core.sparseCheckoutCone", "true");
        Files.writeString(repo.resolve(".git/info/sparse-checkout"), "/*\n!/*/\n/docs/\n!/docs/*/\n/docs/in/\n");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean cone = !rules || code == 0;
        String coneMessage = err.strip();
        Files.writeString(repo.resolve(".git/info/sparse-checkout"), "/*\n!/*/\n/docs/\n!/docs/*/\n/docs/old/\n");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean coneIn = !rules || code == 1 && err.contains("docs/old/far.md differ");
        git(repo, "update-index", "--no-skip-worktree", "docs/old/far.md");
        git(repo, "rm", "-q", "-f", "docs/old/far.md");
        commit(repo, "docs(PAY-2): no older document");
        git(repo, "update-index", "--skip-worktree", "docs/far.md");
        Files.delete(repo.resolve("docs/far.md"));
        Files.writeString(repo.resolve(".git/info/sparse-checkout"), "/*\n!/docs/far.md\n");
        git(repo, "config", "--unset", "core.sparseCheckoutCone");
        check("verify run: pre-push takes a commit from a cone sparse checkout that leaves the file out, and blocks one whose cone takes it in ("
                + coneMessage + ")", cone && coneIn);
        git(repo, "config", "--unset", "core.sparseCheckout");
        Files.delete(repo.resolve(".git/info/sparse-checkout"));
        check("verify run: pre-push blocks a deleted file whose skip-worktree bit no sparse checkout set, or whose rules take it in (" + bitMessage + ")",
                bit && takenIn);
        git(repo, "update-index", "--no-skip-worktree", "docs/far.md");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean deleted = code == 1 && err.contains("docs/far.md differ");
        git(repo, "checkout", "-q", "--", "docs/far.md");
        check("verify run: pre-push takes a commit from a sparse checkout, and blocks one whose file was deleted from the work tree ("
                + sparseMessage + " / " + err.strip() + ")", sparse && deleted);
        // A submodule is the commit checked out in it: a pushed pointer to another commit is not what verify built.
        Path lib = repo.resolve("lib");
        git(repo, "init", "-q", "-b", "main", "lib");
        write(lib, "lib.txt", "good\n");
        commit(lib, "one");
        String good = sdlc.util.Proc.run(lib, "git", "rev-parse", "HEAD").out().strip();
        write(lib, "lib.txt", "broken\n");
        commit(lib, "two");
        String bad = sdlc.util.Proc.run(lib, "git", "rev-parse", "HEAD").out().strip();
        git(lib, "checkout", "-q", good);
        git(repo, "update-index", "--add", "--cacheinfo", "160000," + good + ",lib");
        staged(repo, "chore(PAY-2): the lib");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean same = code == 0;
        git(repo, "update-index", "--cacheinfo", "160000," + bad + ",lib");
        staged(repo, "chore(PAY-2): the lib moved");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean moved = code == 1 && err.contains("lib differ");
        String before = Verify.fingerprint();
        git(lib, "checkout", "-q", bad);
        boolean seen = !before.equals(Verify.fingerprint());
        // What the submodule's work tree holds beyond its commit: an edit moves the print, and the pushed pointer is not what the build saw.
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean atBad = code == 0;
        write(lib, "lib.txt", "fixed in the work tree only\n");
        String edited = Verify.fingerprint();
        write(lib, "lib.txt", "fixed again\n");
        String again = Verify.fingerprint();
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean dirty = code == 1 && err.contains("lib differ");
        String dirtyMessage = err.strip();
        write(lib, "extra.txt", "x\n");
        boolean untracked = !again.equals(Verify.fingerprint());
        check("verify run: an edit or a new file inside a submodule moves the print, and pre-push blocks its commit, which lacks them (" + dirtyMessage + ")",
                atBad && !edited.equals(again) && !edited.startsWith("unknown") && dirty && untracked);
        git(repo, "rm", "-q", "--cached", "lib");
        delete(lib);
        commit(repo, "chore(PAY-2): no lib");
        check("verify run: pre-push takes a submodule at the commit the build saw, blocks a pointer moved past it, and the print moves with its checkout ("
                + err.strip() + ")", same && moved && seen);
    }

    // An untracked code file only the user's excludes hide: their git status shows no code change, and Stop still looks at it.
    private static void hidden(Path repo) throws IOException {
        // The branch holds no code change against its base: only the hidden file differs.
        String develop = sdlc.util.Proc.run(repo, "git", "rev-parse", "refs/remotes/origin/develop").out().strip();
        git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
        git(repo, "switch", "-q", "-c", "feature/PAY-3-hidden");
        Files.writeString(repo.resolve(".git/info/exclude"), "Hidden.java\n");
        write(repo, "src/main/java/demo/pay/Hidden.java", "class Hidden {}\n");
        boolean clean = sdlc.util.Proc.run(repo, "git", "status", "--porcelain").out().isBlank();
        main(repo, "", "verify");
        boolean ok = code == 0 && clean;
        String hook = "{\"hook_event_name\":\"Stop\",\"cwd\":\"" + repo.toString().replace("\\", "\\\\") + "\"}";
        main(repo, hook, "hook", "stop");
        boolean quiet = code == 0 && out.isEmpty();
        write(repo, "src/main/java/demo/pay/Hidden.java", "class Hidden { broken\n");
        main(repo, hook, "hook", "stop");
        boolean blocked = code == 0 && out.contains("block");
        Files.delete(repo.resolve("src/main/java/demo/pay/Hidden.java"));
        Files.writeString(repo.resolve(".git/info/exclude"), "");
        Files.deleteIfExists(Ctx.work("stop-blocks.json"));
        // No code change, but a changed .gitignore (it decides what is a file), or a print that cannot be made: Stop looks.
        main(repo, "", "verify");
        main(repo, hook, "hook", "stop");
        boolean calm = code == 0 && out.isEmpty();
        Files.writeString(repo.resolve(".gitignore"), Files.readString(repo.resolve(".gitignore")) + "src/main/java/demo/pay/Gone.java\n");
        main(repo, hook, "hook", "stop");
        boolean ignoreSeen = code == 0 && out.contains("block");
        git(repo, "checkout", "-q", "--", ".gitignore");
        Files.deleteIfExists(Ctx.work("stop-blocks.json"));
        write(repo, "pom.xml", "<project/>\n");
        main(repo, hook, "hook", "stop");
        boolean buildSeen = code == 0 && out.contains("block");
        Files.delete(repo.resolve("pom.xml"));
        Files.deleteIfExists(Ctx.work("stop-blocks.json"));
        Path savedTemp = sdlc.workflow.Fingerprint.tempRoot;
        sdlc.workflow.Fingerprint.tempRoot = repo.resolve("README.md");
        try {
            main(repo, hook, "hook", "stop");
        } finally {
            sdlc.workflow.Fingerprint.tempRoot = savedTemp;
        }
        boolean unknownSeen = code == 0 && out.contains("block") && out.contains("cannot be made");
        Files.deleteIfExists(Ctx.work("stop-blocks.json"));
        check("verify run: Stop looks at a changed .gitignore, a new build file and a print that cannot be made, on a branch with no code change ("
                + out.strip() + ")", calm && ignoreSeen && buildSeen && unknownSeen);
        git(repo, "update-ref", "refs/remotes/origin/develop", develop);
        check("verify run: Stop looks at an untracked code file the user's excludes hide, on a branch with no other code change (" + out.strip() + ")",
                ok && quiet && blocked);
    }

    // A submodule's work tree is read by the print's own git folder: neither the submodule's index (assume-unchanged), its excludes
    // and untracked .gitignore files, nor its config and attributes (a clean filter) hide an edit or run a program; a nested
    // submodule and a link in it count; Stop looks at a submodule outside paths.code on a branch with no code change.
    private static void submodules(Path repo) throws IOException {
        String develop = sdlc.util.Proc.run(repo, "git", "rev-parse", "refs/remotes/origin/develop").out().strip();
        Path lib = repo.resolve("lib");
        git(repo, "init", "-q", "-b", "main", "lib");
        // As in the repository: a git-lfs filter of the system config whose program is not on the PATH would stop git add.
        for (String key : java.util.List.of("process", "clean", "smudge")) git(lib, "config", "filter.lfs." + key, "");
        git(lib, "config", "filter.lfs.required", "false");
        Path nest = lib.resolve("nest");
        git(lib, "init", "-q", "-b", "main", "nest");
        write(nest, "N.txt", "nested\n");
        commit(nest, "nested");
        String nested = sdlc.util.Proc.run(nest, "git", "rev-parse", "HEAD").out().strip();
        write(lib, "Lib.java", "class Lib { int a; }\n");
        write(lib, "Other.java", "class Other {}\n");
        boolean linked = true;
        try {
            Files.createSymbolicLink(lib.resolve("L.java"), Path.of("Lib.java"));
        } catch (UnsupportedOperationException | IOException e) {
            linked = false;
        }
        git(lib, "add", "-A");
        git(lib, "update-index", "--add", "--cacheinfo", "160000," + nested + ",nest");
        staged(lib, "one");
        String good = sdlc.util.Proc.run(lib, "git", "rev-parse", "HEAD").out().strip();
        git(repo, "update-index", "--add", "--cacheinfo", "160000," + good + ",lib");
        staged(repo, "chore(PAY-4): the lib");
        git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
        git(repo, "switch", "-q", "-c", "feature/PAY-4-lib");
        String hook = "{\"hook_event_name\":\"Stop\",\"cwd\":\"" + repo.toString().replace("\\", "\\\\") + "\"}";
        main(repo, "", "verify");
        String base = Verify.fingerprint();
        main(repo, hook, "hook", "stop");
        boolean calm = code == 0 && out.isEmpty() && !base.startsWith("unknown");
        // An edit in a submodule outside paths.code: Stop looks.
        write(lib, "Lib.java", "class Lib { broken\n");
        main(repo, hook, "hook", "stop");
        boolean edited = code == 0 && out.contains("block");
        git(lib, "checkout", "-q", "--", "Lib.java");
        Files.deleteIfExists(Ctx.work("stop-blocks.json"));
        // Neither the submodule's assume-unchanged bit, nor a .gitignore that ignores itself, nor its info/exclude hides an edit.
        git(lib, "update-index", "--assume-unchanged", "Lib.java");
        write(lib, "Lib.java", "class Lib { assumed\n");
        String assumed = Verify.fingerprint();
        git(lib, "update-index", "--no-assume-unchanged", "Lib.java");
        git(lib, "checkout", "-q", "--", "Lib.java");
        write(lib, ".gitignore", "*\n");
        write(lib, "Evil.java", "class Evil {}\n");
        String veiled = Verify.fingerprint();
        Files.delete(lib.resolve(".gitignore"));
        Files.writeString(lib.resolve(".git/info/exclude"), "Evil.java\n");
        String excluded = Verify.fingerprint();
        Files.delete(lib.resolve("Evil.java"));
        Files.writeString(lib.resolve(".git/info/exclude"), "");
        check("verify run: Stop looks at an edit in a submodule outside paths.code, and neither its assume-unchanged bit, an untracked .gitignore nor "
                + "its info/exclude hides one from the print (" + out.strip() + ")", calm && edited && !assumed.equals(base) && !veiled.equals(base)
                && !excluded.equals(base) && !assumed.startsWith("unknown") && !veiled.startsWith("unknown") && !excluded.startsWith("unknown"));
        // A nested submodule edited again while it is already changed, and a link pointed elsewhere, move the print.
        write(nest, "N.txt", "changed\n");
        String once = Verify.fingerprint();
        write(nest, "N.txt", "changed again\n");
        String twice = Verify.fingerprint();
        git(nest, "checkout", "-q", "--", "N.txt");
        String repointed = "linkless";
        if (linked) {
            Files.delete(lib.resolve("L.java"));
            Files.createSymbolicLink(lib.resolve("L.java"), Path.of("Other.java"));
            repointed = Verify.fingerprint();
            Files.delete(lib.resolve("L.java"));
            Files.createSymbolicLink(lib.resolve("L.java"), Path.of("Lib.java"));
        }
        check("verify run: a nested submodule edited twice and a link in a submodule pointed elsewhere move the print",
                !once.equals(base) && !twice.equals(once) && !twice.startsWith("unknown") && (!linked || !repointed.equals(base) && !repointed.startsWith("unknown"))
                        && base.equals(Verify.fingerprint()));
        // The submodule's own config and attributes name a clean filter: reading its work tree runs no program.
        Path ran = repo.resolve("filter-ran");
        git(lib, "config", "filter.x.clean", "sh -c 'echo ran > \"" + ran.toString().replace("\\", "/") + "\"; cat'");
        Files.writeString(lib.resolve(".git/info/attributes"), "* filter=x\n");
        write(lib, "Lib.java", "class Lib { filtered\n");
        String filtered = Verify.fingerprint();
        git(lib, "checkout", "-q", "--", "Lib.java");
        Files.deleteIfExists(ran);
        boolean noProgram = !Files.exists(ran) && !filtered.startsWith("unknown");
        String quiet = Verify.fingerprint();
        noProgram &= !Files.exists(ran);
        git(lib, "config", "--unset", "filter.x.clean");
        Files.delete(lib.resolve(".git/info/attributes"));
        // A name in the submodule this locale cannot spell (no UTF-8) does not hold the print still: an edit next to it moves it.
        boolean odd = java.io.File.separatorChar == '/' && !System.getProperty("os.name").startsWith("Mac")
                && sdlc.util.Proc.run(lib, "sh", "-c", "printf x > \"n$(printf '\\377').txt\"").ok();
        String withOdd = Verify.fingerprint();
        write(lib, "Lib.java", "class Lib { next to it\n");
        String nextToIt = Verify.fingerprint();
        git(lib, "checkout", "-q", "--", "Lib.java");
        // git alone: the bundle's smoke test runs the self tests with sh and git alone on the PATH (no rm).
        if (odd) git(lib, "clean", "-f", "-q", "--", "n*.txt");
        check("verify run: reading a submodule runs no clean filter of its config, and a name it cannot spell does not hold the print still ("
                + noProgram + " " + quiet.equals(base) + " " + quiet.startsWith("unknown") + ")",
                noProgram && quiet.equals(base) && (!odd || !withOdd.equals(nextToIt) && !nextToIt.startsWith("unknown")));
        // verify.ignore names a file in a submodule by its name in the repository.
        String yml = Files.readString(repo.resolve(".agent/sdlc.yml"));
        Files.writeString(repo.resolve(".agent/sdlc.yml"), yml + "verify:\n  ignore: [\"lib/Gen.java\"]\n");
        Ctx.init(repo);
        String ignoredBase = Verify.fingerprint();
        write(lib, "Gen.java", "class Gen {}\n");
        String ignoredGen = Verify.fingerprint();
        write(lib, "Kept.java", "class Kept {}\n");
        String keptGen = Verify.fingerprint();
        Files.delete(lib.resolve("Gen.java"));
        Files.delete(lib.resolve("Kept.java"));
        Files.writeString(repo.resolve(".agent/sdlc.yml"), yml);
        Ctx.init(repo);
        check("verify run: verify.ignore leaves out a file in a submodule by its name in the repository, and nothing else there",
                ignoredGen.equals(ignoredBase) && !keptGen.equals(ignoredGen) && !keptGen.startsWith("unknown"));
        // An untracked git repository inside the submodule: its files count.
        Path innerRepo = lib.resolve("inner");
        Files.createDirectories(innerRepo);
        git(innerRepo, "init", "-q");
        write(innerRepo, "I.java", "class I {}\n");
        String innerOne = Verify.fingerprint();
        write(innerRepo, "I.java", "class I { int changed; }\n");
        String innerTwo = Verify.fingerprint();
        delete(innerRepo);
        check("verify run: an edit in an untracked git repository inside a submodule moves the print",
                !innerOne.equals(innerTwo) && !innerOne.startsWith("unknown") && !innerTwo.startsWith("unknown") && base.equals(Verify.fingerprint()));
        // A file staged in the submodule's own index, not committed there, is no file of its commit.
        write(lib, "notes.txt", "staged only\n");
        git(lib, "add", "notes.txt");
        String stagedOnly = Verify.fingerprint();
        git(lib, "rm", "-q", "--cached", "notes.txt");
        Files.delete(lib.resolve("notes.txt"));
        // The submodule's own core.fileMode false (a file system with no executable bit) and core.autocrlf spelled yes (CRLF in its work
        // tree) are read as its git reads them: neither moves the print of an untouched submodule.
        boolean posix = java.io.File.separatorChar == '/';
        git(lib, "config", "core.fileMode", "false");
        if (posix) lib.resolve("Lib.java").toFile().setExecutable(true);
        String modeless = Verify.fingerprint();
        if (posix) lib.resolve("Lib.java").toFile().setExecutable(false, false);
        git(lib, "config", "--unset", "core.fileMode");
        git(lib, "config", "core.autocrlf", "yes");
        Files.writeString(lib.resolve("Lib.java"), "class Lib { int a; }\r\n");
        String crlf = Verify.fingerprint();
        git(lib, "config", "core.autocrlf", "2");
        String crlfNumbered = Verify.fingerprint();
        git(lib, "config", "--unset", "core.autocrlf");
        appendConfig(lib, "[core]\n\tautocrlf\n");
        String crlfValueless = Verify.fingerprint();
        git(lib, "config", "--unset", "core.autocrlf");
        git(lib, "checkout", "-q", "--", "Lib.java");
        check("verify run: a file only staged in a submodule moves the print, its core.fileMode false and core.autocrlf yes, 2 or with no value do not ("
                + stagedOnly.equals(base) + " " + modeless.equals(base) + " " + crlf.equals(base) + " " + crlfNumbered.equals(base) + " "
                + crlfValueless.equals(base) + " " + base.equals(Verify.fingerprint()) + ")", !stagedOnly.equals(base) && !stagedOnly.startsWith("unknown")
                && modeless.equals(base) && crlf.equals(base) && crlfNumbered.equals(base) && crlfValueless.equals(base) && base.equals(Verify.fingerprint()));
        // The last level that sets core.fileMode wins, as in git: false in the submodule's config, true in its worktree config after it
        // (as a global false and the true git clone writes): its executable bit is read.
        if (posix) {
            git(lib, "config", "core.fileMode", "false");
            git(lib, "config", "extensions.worktreeConfig", "true");
            git(lib, "config", "--worktree", "core.fileMode", "true");
            lib.resolve("Lib.java").toFile().setExecutable(true);
            String moded = Verify.fingerprint();
            lib.resolve("Lib.java").toFile().setExecutable(false, false);
            git(lib, "config", "--worktree", "--unset", "core.fileMode");
            git(lib, "config", "--unset", "extensions.worktreeConfig");
            git(lib, "config", "--unset", "core.fileMode");
            check("verify run: a submodule's core.fileMode is read as its git reads it, the last level that sets it winning",
                    !moded.equals(base) && !moded.startsWith("unknown") && base.equals(Verify.fingerprint()));
        } else {
            check("verify run: a submodule's core.fileMode is read as its git reads it, the last level that sets it winning", true);
        }
        // A Git LFS file in a submodule: its commit holds a pointer, its work tree the bytes the pointer names; other bytes move the print.
        String bytes = "large file\n";
        String oid = java.util.HexFormat.of().formatHex(sha256(bytes.getBytes(StandardCharsets.UTF_8)));
        write(lib, ".gitattributes", "*.bin filter=lfs diff=lfs merge=lfs -text\n");
        String pointerText = "version https://git-lfs.github.com/spec/v1\noid sha256:" + oid + "\nsize " + bytes.length() + "\n";
        write(lib, "big.bin", pointerText);
        write(lib, "big.dat", pointerText);
        // Many more, to see that each costs no git run of its own.
        java.util.List<String> manyBytes = new java.util.ArrayList<>();
        for (int i = 0; i < 60; i++) {
            String b = "large file " + i + "\n";
            manyBytes.add(b);
            write(lib, "m/a" + i + ".bin", "version https://git-lfs.github.com/spec/v1\noid sha256:"
                    + java.util.HexFormat.of().formatHex(sha256(b.getBytes(StandardCharsets.UTF_8))) + "\nsize " + b.length() + "\n");
        }
        git(lib, "add", ".gitattributes", "big.bin", "big.dat", "m");
        staged(lib, "lfs");
        String lfsCommit = sdlc.util.Proc.run(lib, "git", "rev-parse", "HEAD").out().strip();
        git(repo, "update-index", "--cacheinfo", "160000," + lfsCommit + ",lib");
        staged(repo, "chore(PAY-4): the lib with a large file");
        java.util.List<java.util.List<String>> runs = new java.util.ArrayList<>();
        sdlc.util.Proc.watch(runs::add);
        String asPointers = Verify.fingerprint();
        int pointerRuns = runs.size();
        for (int i = 0; i < 60; i++) write(lib, "m/a" + i + ".bin", manyBytes.get(i));
        runs.clear();
        String asBytes = Verify.fingerprint();
        int byteRuns = runs.size();
        sdlc.util.Proc.watch(null);
        // Four more in all, not two a file: the submodule's own index, the filter attribute, and the size and text of the pointers.
        check("verify run: 60 Git LFS files in a submodule that hold their bytes cost no git run each (" + byteRuns + " runs, " + pointerRuns
                + " as pointers)", byteRuns <= pointerRuns + 4 && asBytes.equals(asPointers) && !asBytes.startsWith("unknown"));
        write(lib, "big.bin", bytes);
        main(repo, "", "verify");
        String lfs = Verify.fingerprint();
        String lfsBase = String.valueOf(Verify.last().get("fingerprint"));
        write(lib, "big.bin", "other bytes\n");
        String lfsOther = Verify.fingerprint();
        write(lib, "big.bin", bytes);
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean lfsPush = code == 0;
        String lfsMessage = err.strip();
        // The same pointer in a file .gitattributes gives no filter=lfs: its bytes are no Git LFS file.
        write(lib, "big.dat", bytes);
        String unfiltered = Verify.fingerprint();
        git(lib, "checkout", "-q", "--", "big.dat");
        git(lib, "checkout", "-q", "--", "big.bin", "m");
        git(lib, "checkout", "-q", good);
        git(repo, "update-index", "--cacheinfo", "160000," + good + ",lib");
        staged(repo, "chore(PAY-4): the lib without the large file");
        main(repo, "", "verify");
        check("verify run: a Git LFS file in a submodule that holds the bytes its pointer names counts as its commit, other bytes and a file without filter=lfs do not ("
                + lfsMessage + ")", lfs.equals(lfsBase) && !lfs.startsWith("unknown") && lfsPush && !lfsOther.equals(lfs) && !lfsOther.startsWith("unknown")
                && !unfiltered.equals(lfs) && !unfiltered.startsWith("unknown"));
        // git's own conversions in a submodule (ident, working-tree-encoding) and its own sparse checkout: an honest checkout is clean,
        // and text git's ident drops on commit is not.
        write(lib, ".gitattributes", "*.id ident\n*.u16 working-tree-encoding=UTF-16LE\n");
        write(lib, "v.id", "$Id$\n");
        Files.write(lib.resolve("w.u16"), "wide\n".getBytes(StandardCharsets.UTF_16LE));
        write(lib, "far.id", "far $Id$\n");
        git(lib, "add", ".gitattributes", "v.id", "w.u16", "far.id");
        staged(lib, "conversions");
        for (String f : java.util.List.of("v.id", "w.u16")) Files.delete(lib.resolve(f));
        git(lib, "checkout", "-q", "--", "v.id", "w.u16");
        boolean expanded = Files.readString(lib.resolve("v.id")).startsWith("$" + "Id: ");
        boolean wide = Files.size(lib.resolve("w.u16")) == 10;
        String convCommit = sdlc.util.Proc.run(lib, "git", "rev-parse", "HEAD").out().strip();
        git(repo, "update-index", "--cacheinfo", "160000," + convCommit + ",lib");
        String converted = lineOf(Verify.print(), "lib");
        String checkedOutId = Files.readString(lib.resolve("v.id"));
        write(lib, "v.id", "$" + "Id: text the commit drops $\n");
        String forged = lineOf(Verify.print(), "lib");
        Files.writeString(lib.resolve("v.id"), checkedOutId);
        git(lib, "config", "core.sparseCheckout", "true");
        Files.writeString(lib.resolve(".git/info/sparse-checkout"), "/*\n!/far.id\n");
        git(lib, "update-index", "--skip-worktree", "far.id");
        Files.delete(lib.resolve("far.id"));
        String sparseSub = lineOf(Verify.print(), "lib");
        git(lib, "config", "--unset", "core.sparseCheckout");
        String bitOnly = lineOf(Verify.print(), "lib");
        git(lib, "update-index", "--no-skip-worktree", "far.id");
        Files.delete(lib.resolve(".git/info/sparse-checkout"));
        git(lib, "checkout", "-q", "--", "far.id");
        git(lib, "checkout", "-q", good);
        git(repo, "update-index", "--cacheinfo", "160000," + good + ",lib");
        boolean rules = sdlc.util.Proc.runWithInput(lib, "", 30, "git", "sparse-checkout", "check-rules", "--no-cone", "--rules-file", "/dev/null").code() != 129;
        check("verify run: a submodule with ident and working-tree-encoding checked out by git, and a file its own sparse checkout leaves out, "
                + "is clean; text in its $Id$ git drops on commit, or the skip-worktree bit alone, is not (" + converted + " / " + forged + " / " + sparseSub
                + " / " + bitOnly + ")", expanded && wide && converted.endsWith(" 0") && !forged.endsWith(" 0") && !forged.contains("unknown")
                && (!rules || sparseSub.endsWith(" 0")) && !bitOnly.endsWith(" 0"));
        // A folder in the submodule its git cannot open: the print cannot be made, and the reason names the folder, whole even where
        // its name holds the "': " that ends it in git's warning.
        String shutName = posix ? "v': ol" : "vol";
        Path shut = lib.resolve(shutName);
        Files.createDirectories(shut);
        write(shut, "db.dat", "x\n");
        boolean closed = posix && shut.toFile().setReadable(false, false) && shut.toFile().setExecutable(false, false) && !Files.isReadable(shut.resolve("db.dat"));
        sdlc.workflow.Fingerprint.Print shutPrint = closed ? sdlc.workflow.Fingerprint.make(60) : null;
        shut.toFile().setReadable(true, false);
        shut.toFile().setExecutable(true, false);
        delete(shut);
        check("verify run: a folder in a submodule that git cannot open makes no print, and the reason names it ("
                + (shutPrint == null ? "not run: the folder stays readable here" : shutPrint.problem()) + ")",
                shutPrint == null || !shutPrint.known() && shutPrint.problem().contains("'lib/" + shutName + "/'"));
        // pre-push: the submodule's commit is broken and the fix sits in its work tree behind assume-unchanged; a checkout moved.
        write(lib, "Lib.java", "class Lib { BROKEN }\n");
        git(lib, "add", "Lib.java");
        staged(lib, "two");
        String bad = sdlc.util.Proc.run(lib, "git", "rev-parse", "HEAD").out().strip();
        git(repo, "update-index", "--cacheinfo", "160000," + bad + ",lib");
        staged(repo, "chore(PAY-4): the lib moved");
        git(lib, "update-index", "--assume-unchanged", "Lib.java");
        write(lib, "Lib.java", "class Lib { int a; }\n");
        main(repo, "", "verify");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        boolean hiddenFix = code == 1 && err.contains("lib differ");
        String fixMessage = err.strip();
        git(lib, "update-index", "--no-assume-unchanged", "Lib.java");
        git(lib, "checkout", "-q", "--", "Lib.java");
        main(repo, "", "verify");
        git(lib, "checkout", "-q", good);
        main(repo, hook, "hook", "stop");
        boolean moved = code == 0 && out.contains("block");
        Files.deleteIfExists(Ctx.work("stop-blocks.json"));
        check("verify run: pre-push blocks a submodule commit whose fix only its work tree holds behind assume-unchanged, and Stop looks at a "
                + "submodule moved to another commit (" + fixMessage + ")", hiddenFix && moved);
        // The honest bump: verify the commit checked out in the submodule, then commit the pointer to it.
        main(repo, "", "verify");
        git(repo, "update-index", "--cacheinfo", "160000," + good + ",lib");
        String built = String.valueOf(Verify.last().get("at"));
        staged(repo, "chore(PAY-4): the lib back to its first commit");
        main(repo, refs(repo), "git-hook", "pre-push", "origin");
        // pre-push would build again where the print moved with the commit: the build that verify ran still counts.
        check("verify run: pre-push takes a submodule pointer committed after verify to the commit checked out in it, without a new build ("
                + err.strip() + ")", code == 0 && built.equals(String.valueOf(Verify.last().get("at"))));
        // A submodule moved to another commit and the move staged, then committed, in the repository: Stop looks.
        main(repo, hook, "hook", "stop");
        boolean bumpCalm = code == 0 && out.isEmpty();
        git(lib, "checkout", "-q", bad);
        git(repo, "update-index", "--cacheinfo", "160000," + bad + ",lib");
        main(repo, hook, "hook", "stop");
        boolean stagedMove = code == 0 && out.contains("block");
        Files.deleteIfExists(Ctx.work("stop-blocks.json"));
        staged(repo, "chore(PAY-4): the lib moved again");
        main(repo, hook, "hook", "stop");
        boolean committedMove = code == 0 && out.contains("block");
        Files.deleteIfExists(Ctx.work("stop-blocks.json"));
        git(lib, "checkout", "-q", good);
        // The same where git quotes the submodule's name (core.quotePath writes vendör as vend\303\266r).
        // Only where Java can spell the name (a UTF-8 locale).
        Path vend = null;
        String vendName = "vend\u00f6r";
        try {
            vend = repo.resolve(vendName);
            git(repo, "init", "-q", "-b", "main", vendName);
        } catch (IllegalStateException | java.nio.file.InvalidPathException e) {
            vend = null;
        }
        boolean quotedMove = true;
        if (vend != null) {
            write(vend, "v.txt", "one\n");
            commit(vend, "one");
            String vOne = sdlc.util.Proc.run(vend, "git", "rev-parse", "HEAD").out().strip();
            write(vend, "v.txt", "two\n");
            commit(vend, "two");
            String vTwo = sdlc.util.Proc.run(vend, "git", "rev-parse", "HEAD").out().strip();
            git(vend, "checkout", "-q", vOne);
            git(repo, "update-index", "--add", "--cacheinfo", "160000," + vOne + "," + vendName);
            staged(repo, "chore(PAY-4): a submodule with an umlaut");
            // A branch with no other change: lib as committed, and the base at this commit.
            git(repo, "update-index", "--cacheinfo", "160000," + good + ",lib");
            staged(repo, "chore(PAY-4): the lib as checked out");
            String tip = develop;
            git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
            main(repo, "", "verify");
            main(repo, hook, "hook", "stop");
            boolean umlautCalm = code == 0 && out.isEmpty();
            git(vend, "checkout", "-q", vTwo);
            git(repo, "update-index", "--cacheinfo", "160000," + vTwo + "," + vendName);
            staged(repo, "chore(PAY-4): the umlaut submodule moved");
            main(repo, hook, "hook", "stop");
            quotedMove = umlautCalm && code == 0 && out.contains("block");
            Files.deleteIfExists(Ctx.work("stop-blocks.json"));
            git(repo, "update-ref", "refs/remotes/origin/develop", tip);
            delete(vend);
        }
        check("verify run: Stop looks at a submodule moved to another commit whose move is staged, then committed, in the repository, "
                + "also one whose name git quotes", bumpCalm && stagedMove && committedMove && quotedMove);
        git(repo, "switch", "-q", BRANCH);
        git(repo, "branch", "-q", "-D", "feature/PAY-4-lib");
        git(repo, "update-ref", "refs/remotes/origin/develop", develop);
        delete(lib);
    }

    // The print's line of a name, or what made the print unknown.
    // Adds text to a repository's own config file, as a hand edit would (git config writes no key without a value).
    private static void appendConfig(Path dir, String text) throws IOException {
        String path = sdlc.util.Proc.run(dir, "git", "rev-parse", "--git-path", "config").out().strip();
        Files.writeString(dir.resolve(path), text, java.nio.file.StandardOpenOption.APPEND);
    }

    private static String lineOf(sdlc.workflow.Fingerprint.Print p, String name) {
        if (!p.known()) return "unknown: " + p.problem();
        return String.valueOf(p.lines().get(name.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // A commit of the index as it stands, without adding the work tree.
    private static void staged(Path repo, String subject) {
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q",
                "-m", subject);
    }

    private static String refs(String sha) {
        return "refs/heads/" + BRANCH + " " + sha + " refs/heads/" + BRANCH + " " + "0".repeat(40) + "\n";
    }

    private static String refs(Path repo) {
        String head = sdlc.util.Proc.run(repo, "git", "rev-parse", "HEAD").out().strip();
        return "refs/heads/" + BRANCH + " " + head + " refs/heads/" + BRANCH + " " + "0".repeat(40) + "\n";
    }

    private static void main(Path repo, String stdin, String... args) {
        PrintStream so = System.out, se = System.err;
        ByteArrayOutputStream o = new ByteArrayOutputStream(), e = new ByteArrayOutputStream();
        System.setOut(new PrintStream(o, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(e, true, StandardCharsets.UTF_8));
        try {
            code = Main.run(args, stdin, repo);
        } finally {
            System.setOut(so);
            System.setErr(se);
        }
        out = o.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        err = e.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
