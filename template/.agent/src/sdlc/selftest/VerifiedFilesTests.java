package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;

import sdlc.Main;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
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
            failedBuild(repo);
            noAnswer(repo);
            noComparison(repo);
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

        write(repo, "pom.xml", "<project>2</project>\n");
        write(repo, A, "class A { int b; }\n");
        String said = pushed(repo, head);
        check("verified files: pre-push names an edit of code and of a build file that is not committed", said.contains("as they are on disk: pom.xml, " + A + ". Commit them"));
        check("verified files: pre-push does not send a person to .gitignore for a file git tracks", !said.contains(".gitignore"));
        write(repo, "src/main/java/demo/New.java", "class New {}\n");
        said = pushed(repo, head);
        check("verified files: pre-push refuses a commit without a new class the build read, and names it", said.contains("as they are on disk: pom.xml, " + A + ", src/main/java/demo/New.java. Commit them"));
        check("verified files: pre-push names .gitignore as a way on for a file git does not track",
                said.contains("If a file git does not track, such as src/main/java/demo/New.java, does not belong in git, name it in .gitignore (or verify.ignore)."));
        for (int i = 0; i < 4; i++) write(repo, "src/main/java/demo/New" + i + ".java", "x\n");
        check("verified files: pre-push names five files and counts the others", pushed(repo, head).contains("New0.java, src/main/java/demo/New1.java and 2 more. Commit them"));
        commit(repo, "feat(PROJ-1): add the new classes");
        check("verified files: pre-push lets the commit go that holds them", pushed(repo, Git.head()).isEmpty());
        String older = "The build ran on the files that are checked out, not on commit " + head.substring(0, 9) + ", which differs in build/src/Made.java, pom.xml, " + A;
        said = pushed(repo, head);
        check("verified files: pre-push refuses another commit than the one checked out, and says to run verify there",
                said.contains(older) && said.contains(". Switch to its branch (or check the commit out), run verify there and push it from there.") && !said.contains("git stash"));
        check("verified files: pre-push looks at each commit of a push, also where only a later one lacks a file", pushed(repo, Git.head(), head).contains(older));

        git(repo, "rm", "-q", "--cached", "src/main/java/demo/New.java");
        said = pushed(repo, Git.head());
        check("verified files: a file taken out of git only is named once, and not for .gitignore", said.contains("as they are on disk: src/main/java/demo/New.java. Commit them") && !said.contains(".gitignore"));
        TestRepo.reset(repo);
        Files.createDirectories(repo.resolve("docs"));
        git(repo, "mv", A, "docs/A.java");
        check("verified files: pre-push names a file that was moved out of src/", pushed(repo, Git.head()).contains("as they are on disk: " + A + ". Commit them"));
        TestRepo.reset(repo);
    }

    // Where verify ran on these files and failed, asking for it again brings nothing new: Stop asks once. No build counts as passed by that.
    private static void failedBuild(Path repo) throws IOException {
        String start = Git.head(), config = Files.readString(repo.resolve(".agent/sdlc.yml")), red = config.replace("exit 0", "exit 3");
        write(repo, A, "class A { int never; }\n");
        check("failed build: where verify never ran on the files, Stop asks three times", blocked(repo) && blocked(repo) && blocked(repo) && !blocked(repo));

        Ctx.init(settings(repo, red));
        write(repo, A, "class A { int red; }\n");
        TestOutput said = TestOutput.both(Verify::run);
        check("failed build: verify says that it failed", said.code() == 3 && said.err().contains("VERIFY FAILED (exit 3)"));
        String asked = TestOutput.stdout(() -> Main.run(new String[] {"hook", "stop", "--for", "claude"}, "{}", repo));
        check("failed build: Stop asks once where verify failed on these files", asked.contains("\"block\"") && !blocked(repo));
        check("failed build: the text asks for a repair or an honest report, and never to call the work finished",
                asked.contains("Fix every failure and run") && asked.contains("do not call the work finished: say that verify fails, and why"));
        commit(repo, "feat(PROJ-1): a red commit");
        check("failed build: pre-push still refuses the commit", !pushed(repo, Git.head()).isEmpty() && !Verify.current());

        write(repo, A, "class A { int next; }\n");
        check("failed build: after a change Stop asks for a new build, more than once", blocked(repo) && blocked(repo));
        TestOutput.both(Verify::run);
        check("failed build: an ask before the failed build counts, so it asks no more", !blocked(repo));
        write(repo, A, "class A { int red; }\n");
        check("failed build: only the last failed build counts", blocked(repo) && blocked(repo));

        Ctx.init(settings(repo, red.replace("build:\n", "guard:\n  maxStopBlocks: 0\nbuild:\n")));
        TestOutput.both(Verify::run);
        check("failed build: a project that wants no ask gets none", !blocked(repo));

        Ctx.init(settings(repo, config.replace("build:\n", "build:\n  mutation: \"exit 4\"\n")));
        write(repo, A, "class A { int mutant; }\n");
        TestOutput.both(Verify::run);
        check("failed build: failed mutation tests count as a failed build", blocked(repo) && !blocked(repo));

        Ctx.init(settings(repo, config));
        write(repo, A, "class A { int green; }\n");
        verify(repo);
        check("failed build: after a build that passes Stop asks for nothing", !blocked(repo) && Verify.current());
        write(repo, A, "class A { int later; }\n");
        check("failed build: and a change after it is asked for as before", blocked(repo) && blocked(repo) && blocked(repo) && !blocked(repo));
        check("failed build: an agent cannot write the record itself", sdlc.workflow.Gates.guard(null).files.checkEdit(List.of(".sdlc/verify-failed.json")).denied()
                && sdlc.workflow.Gates.guard(null).shell.check("echo '{}' > .sdlc/verify-failed.json").denied());
        git(repo, "reset", "-q", "--hard", start);
        TestRepo.reset(repo);
        Ctx.init(repo);
    }

    private static Path settings(Path repo, String text) throws IOException {
        write(repo, ".agent/sdlc.yml", text);
        return repo;
    }

    // git ran out of time: a mark in the fingerprint would be the same at each run, and hide every later change.
    private static void noAnswer(Path repo) throws IOException {
        Predicate<List<String>> hash = cmd -> cmd.contains("hash-object");
        check("verified files: where git hashes no file in time, no build counts", unanswered(hash, Verify::fingerprint).isEmpty() && !unanswered(hash, Verify::current));
        TestOutput said = unanswered(hash, () -> TestOutput.both(Verify::run));
        check("verified files: verify then refuses and says why", said.code() == 1 && said.err().contains("VERIFY REFUSED: git could not list or read all files") && !said.out().contains("running:"));

        write(repo, "web/build/src/Made.java", "x\n");
        String print = Verify.fingerprint();
        Predicate<List<String>> all = listing("-t", "-s", "-d", "-o", "--exclude-standard");
        check("verified files: where git does not list the files, there is no print", unanswered(all, Verify::fingerprint).isEmpty());
        int limit = Proc.maxOutput;
        try {
            Proc.maxOutput = Proc.raw(repo, null, 120, "git", "ls-files", "-z", "-s").out().length;
            check("verified files: a listing in parts leaves out build output too", print.equals(Verify.fingerprint()));
            for (String[] part : new String[][] {{"-s"}, {"-o", "--exclude-standard"}, {"-d"}})
                check("verified files: where git does not give the part " + part[0] + " of a listing, there is no print", unanswered(listing(part), Verify::fingerprint).isEmpty());
        } finally {
            Proc.maxOutput = limit;
        }
        Store.write(Ctx.work("verify.json"), Store.map("fingerprint", ""));
        check("verified files: two empty prints are no verified build", !unanswered(all, Verify::current));
        check("verified files: Stop asks for a build where both prints are empty", unanswered(all, () -> blocked(repo)));
        TestRepo.reset(repo);
    }

    // A pre-push that cannot compare the commit with the disk must not read that as "nothing is missing".
    private static void noComparison(Path repo) throws IOException {
        write(repo, ".gitattributes", "*.bin filter=gone\n");
        write(repo, "d.bin", "x\n");
        commit(repo, "feat(PROJ-1): add a file with a filter");
        verify(repo);
        String unknown = "It is not known whether the build read the files of commit " + Git.head().substring(0, 9) + ": git ";
        check("verified files: pre-push refuses where git does not list the files it does not track",
                unanswered(listing("-o", "--exclude-standard"), () -> pushed(repo, Git.head())).contains(unknown + "ls-files failed (exit 124: "));
        git(repo, "config", "filter.gone.required", "true");
        git(repo, "config", "filter.gone.clean", "sdlc-no-such-program");
        Files.setLastModifiedTime(repo.resolve("d.bin"), FileTime.fromMillis(1_000_000_000_000L));
        write(repo, A, "class A { int c; }\n");
        String said = pushed(repo, Git.head());
        check("verified files: pre-push refuses where git cannot compare the commit, with git's reason", said.contains(unknown + "diff failed (exit 128: ") && said.contains("d.bin") && said.contains("'gone'"));
    }

    private static Predicate<List<String>> listing(String... options) {
        List<String> cmd = new ArrayList<>(List.of("git", "ls-files", "-z"));
        cmd.addAll(List.of(options));
        return cmd::equals;
    }

    // Does the work while git has no time left for the commands named.
    private static <T> T unanswered(Predicate<List<String>> named, Supplier<T> work) {
        boolean[] late = {false};
        Proc.watch(cmd -> late[0] = named.test(cmd));
        try {
            return Proc.within(new Proc.Budget(3_600_000_000_000L, 1, () -> late[0] ? Long.MAX_VALUE : 0), work);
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

    // What pre-push says where it refuses; empty where it lets the commits go.
    private static String pushed(Path repo, String... commits) {
        StringBuilder refs = new StringBuilder();
        for (String commit : commits) refs.append(BRANCH).append(' ').append(commit).append(' ').append(BRANCH).append(' ').append("0".repeat(40)).append('\n');
        TestOutput said = TestOutput.both(() -> Main.run(new String[] {"git-hook", "pre-push"}, refs.toString(), repo));
        return said.code() == 0 ? "" : said.err();
    }
}
