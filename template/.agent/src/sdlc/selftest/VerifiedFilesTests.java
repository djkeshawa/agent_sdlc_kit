package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.Main;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Trusted;
import sdlc.util.Proc;
import sdlc.workflow.Verify;

/** Which files a passing verify stands for: what the Stop hook asks a new build for, and which commit pre-push lets go. */
final class VerifiedFilesTests {
    private static final String A = "src/main/java/demo/A.java", BRANCH = "refs/heads/feature/PROJ-1-files";

    private VerifiedFilesTests() {}

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-verified-files");
            write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\nbuild:\n  verify: \"exit 0\"\n  verifyWindows: \"exit 0\"\nverify:\n  ignore: [src/main/made/**]\n");
            write(repo, ".gitignore", ".sdlc/\n");
            write(repo, "pom.xml", "<project/>\n");
            write(repo, A, "class A {}\n");
            git(repo, "init", "-q", "-b", "develop");
            commit(repo, "chore(PROJ-1): the base");
            git(repo, "update-ref", "refs/remotes/origin/develop", "HEAD");
            git(repo, "switch", "-q", "-c", "feature/PROJ-1-files");
            Ctx.init(repo);
            Trusted.env = Map.<String, String>of()::get;
            buildFile(repo);
            outputFolders(repo);
            push(repo);
            noAnswer();
        });
    }

    private static void buildFile(Path repo) throws IOException {
        verify(repo);
        write(repo, "notes.md", "x\n");
        check("verified files: Stop asks for no build where only a note changed", !blocked(repo));
        write(repo, "pom.xml", "<project><broken/>\n");
        check("verified files: Stop asks for a build where only a build file changed", blocked(repo));
        TestRepo.reset(repo);
    }

    private static void outputFolders(Path repo) throws IOException {
        for (String folder : List.of("build", "out", "dist", "target", "coverage")) {
            String plan = "src/main/java/demo/" + folder + "/Plan.java", tool = folder + "/tool.sh", output = "web/" + folder + "/src/Made.java";
            for (String f : List.of(plan, tool, output)) write(repo, f, "1\n");
            verify(repo);
            write(repo, output, "2\n");
            check("verified files: output in a folder " + folder + " that git does not track needs no new build", !blocked(repo));
            write(repo, plan, "2\n");
            check("verified files: a new file of a package named " + folder + " changed after verify needs a new build", blocked(repo));
            git(repo, "add", "-f", "--", plan, tool);
            verify(repo);
            write(repo, tool, "2\n");
            check("verified files: a tracked file in a folder " + folder + " changed after verify needs a new build", blocked(repo));
            git(repo, "rm", "-qf", "--cached", "--", plan, tool);
            TestRepo.reset(repo);
        }
    }

    private static void push(Path repo) throws IOException {
        write(repo, A, "class A { int a; }\n");
        write(repo, "src/test/java/demo/ATest.java", "class ATest {}\n");
        commit(repo, "feat(PROJ-1): add a field and its test");
        String head = Git.head();
        write(repo, "notes.md", "x\n");
        write(repo, "build/src/Made.java", "x\n");
        write(repo, "src/main/made/Made.java", "x\n");
        check("verified files: pre-push lets the verified commit go beside a note, build output and a file of verify.ignore", pushed(repo, head).isEmpty());

        write(repo, "src/main/java/demo/New.java", "class New {}\n");
        check("verified files: pre-push refuses a commit without a new class the build read, and names it", pushed(repo, head).contains("as they are on disk: src/main/java/demo/New.java. Commit them"));
        write(repo, "pom.xml", "<project>2</project>\n");
        write(repo, A, "class A { int b; }\n");
        check("verified files: pre-push names an edit of code and of a build file that is not committed",
                pushed(repo, head).contains("as they are on disk: pom.xml, " + A + ", src/main/java/demo/New.java. Commit them"));
        for (int i = 0; i < 4; i++) write(repo, "src/main/java/demo/New" + i + ".java", "x\n");
        check("verified files: pre-push names five files and counts the others", pushed(repo, head).contains("New0.java, src/main/java/demo/New1.java and 2 more. Commit them"));
        commit(repo, "feat(PROJ-1): add the new classes");
        check("verified files: pre-push lets the commit go that holds them", pushed(repo, Git.head()).isEmpty());
        check("verified files: pre-push refuses the older commit, which the build did not read", pushed(repo, head).contains("pom.xml"));
    }

    // git ran out of time: a mark in the fingerprint would be the same at each run, and hide every later change.
    private static void noAnswer() {
        boolean[] late = {false};
        Proc.watch(cmd -> late[0] |= cmd.contains("hash-object"));
        try {
            Proc.Budget budget = new Proc.Budget(3_600_000_000_000L, 1, () -> late[0] ? Long.MAX_VALUE : 0);
            check("verified files: where git hashes no file in time, no build counts", Proc.within(budget, Verify::fingerprint).isEmpty() && !Proc.within(budget, Verify::current));
            late[0] = false;
            TestOutput said = Proc.within(budget, () -> TestOutput.both(Verify::run));
            check("verified files: verify then refuses and says why", said.code() == 1 && said.err().contains("VERIFY REFUSED: git could not read all files") && !said.out().contains("running:"));
        } finally {
            Proc.watch(null);
        }
    }

    private static void verify(Path repo) {
        TestOutput said = TestOutput.merged(() -> Main.run(new String[] {"verify"}, "", repo));
        if (said.code() != 0) throw new IllegalStateException(said.out());
    }

    // Each fingerprint is blocked at most three times, so a check asks once.
    private static boolean blocked(Path repo) {
        return TestOutput.stdout(() -> Main.run(new String[] {"hook", "stop", "--for", "claude"}, "{}", repo)).contains("\"decision\":\"block\"");
    }

    // What pre-push says where it refuses; empty where it lets the commit go.
    private static String pushed(Path repo, String commit) {
        TestOutput said = TestOutput.both(() -> Main.run(new String[] {"git-hook", "pre-push"}, BRANCH + " " + commit + " " + BRANCH + " " + "0".repeat(40) + "\n", repo));
        return said.code() == 0 ? "" : said.err();
    }
}
