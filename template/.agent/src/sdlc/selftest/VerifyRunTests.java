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
                    + "build:\n  verify: \"sh build.sh\"\n");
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
