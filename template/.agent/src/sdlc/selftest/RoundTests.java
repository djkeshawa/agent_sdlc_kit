package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.Work;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.workflow.Ci;
import sdlc.workflow.Loops;

// Gap G5: a round on the same commit as the round before it is a duplicate and must not use up a round
// (review rounds, failed QA rounds, failed CI rounds).
final class RoundTests {
    private RoundTests() {}

    private static final String STORY = "PROJ-7";
    private static int code;
    private static int reports;

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-rounds").toRealPath();
        try {
            write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\n");
            write(repo, "src/A.java", "class A {}\n");
            git(repo, "init", "-q", "-b", "develop");
            commit(repo, "chore(PROJ-7): base");
            Ctx.init(repo);
            Map<String, Object> state = Work.state(STORY);
            Map<String, Object> tasks = Work.tasks(state);
            tasks.put("PROJ-8", Store.map("status", "started", "reviews", new java.util.ArrayList<Object>()));
            tasks.put("PROJ-9", Store.map("status", "started", "reviews", new java.util.ArrayList<Object>()));
            Work.save(STORY, state);
            Work.setCurrent(STORY, "PROJ-8");
            reviews(repo);
            qa(repo);
            ci(repo);
        } finally {
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            try (Stream<Path> s = Files.walk(repo)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static void reviews(Path repo) throws IOException {
        String c1 = head(repo);
        String out = review(repo, "PROJ-8", "CHANGES_REQUESTED", c1.substring(0, 7), "- [BLOCKING] F1 src/A.java:1 - no test - cites TS-01");
        check("rounds: review round 1 on a commit is recorded", code == 0 && reviewCount("PROJ-8") == 1);

        out = review(repo, "PROJ-8", "CHANGES_REQUESTED", c1.substring(0, 7), "- [BLOCKING] F1 src/A.java:1 - still no test, said again - cites TS-01");
        check("rounds: a second review of the same commit is refused", code == 1 && out.contains("NOT RECORDED") && out.contains("is the same commit as review round 1 of PROJ-8"));
        check("rounds: the refusal says to commit the fix first, then review again", out.contains("commit the fix first, then review again"));
        check("rounds: a refused duplicate review does not use up a round", reviewCount("PROJ-8") == 1 && !Files.exists(Work.storyDir(STORY).resolve("rounds/PROJ-8-review-2.md")));

        out = review(repo, "PROJ-8", "APPROVE", c1, "Looks fine now.");
        check("rounds: the long sha of the commit a short sha named counts as the same commit", code == 1 && out.contains("is the same commit as review round 1") && reviewCount("PROJ-8") == 1);
        out = review(repo, "PROJ-8", "APPROVE", c1.substring(0, 10), "Looks fine now, really.");
        check("rounds: a sha of another length of the same commit counts as the same commit", code == 1 && out.contains("is the same commit as review round 1") && reviewCount("PROJ-8") == 1);

        // A round recorded before the full id was kept has only the short sha: it is still the same commit.
        Map<String, Object> state = Work.state(STORY);
        Map<String, Object> first = Json.obj(Work.list(Work.taskState(state, "PROJ-8"), "reviews").get(0));
        first.remove("commitId");
        Work.save(STORY, state);
        out = review(repo, "PROJ-8", "CHANGES_REQUESTED", c1, "- [BLOCKING] F1 src/A.java:1 - again - cites TS-01");
        check("rounds: a round recorded with only its short sha is resolved to the full id of the same commit", code == 1 && out.contains("is the same commit as review round 1") && reviewCount("PROJ-8") == 1);

        out = review(repo, "PROJ-8", "CHANGES_REQUESTED", "", "- [BLOCKING] F1 src/A.java:1 - no commit named - cites TS-01");
        check("rounds: a report without REVIEWED_COMMIT is still refused, as before", code == 1 && out.contains("REVIEWED_COMMIT () is not the current HEAD"));
        check("rounds: a report without REVIEWED_COMMIT does not use up a round", reviewCount("PROJ-8") == 1);

        write(repo, "src/A.java", "class A { int fixed; }\n");
        commit(repo, "fix(PROJ-8): the fix");
        String c2 = head(repo);
        out = review(repo, "PROJ-8", "CHANGES_REQUESTED", c2.substring(0, 7), "- [BLOCKING] F2 src/A.java:1 - another gap - cites TS-02");
        check("rounds: a review of a new commit is accepted", code == 0 && reviewCount("PROJ-8") == 2 && out.contains("Recorded review round 2 of PROJ-8"));
        check("rounds: a round keeps the full id of the commit it reviewed", c2.equals(Json.str(lastReview("PROJ-8"), "commitId")));

        out = review(repo, "PROJ-8", "APPROVE", c2.substring(0, 7), "All good.");
        check("rounds: an approval of the commit whose round requested changes is refused", code == 1 && out.contains("is the same commit as review round 2") && reviewCount("PROJ-8") == 2);

        write(repo, "src/A.java", "class A { int fixed; int again; }\n");
        commit(repo, "fix(PROJ-8): the second fix");
        String c3 = head(repo);
        out = review(repo, "PROJ-8", "APPROVE", c3.substring(0, 7), "All good after the second fix.");
        check("rounds: an approval of the next commit is accepted", code == 0 && reviewCount("PROJ-8") == 3);
        out = review(repo, "PROJ-8", "APPROVE", c3.substring(0, 7), "All good after the second fix, confirmed.");
        check("rounds: once the minimum is met, another approval of the same commit is refused", code == 1 && out.contains("is the same commit as review round 3") && reviewCount("PROJ-8") == 3);

        Work.setCurrent(STORY, "PROJ-9");
        out = review(repo, "PROJ-9", "APPROVE", c3.substring(0, 7), "PROJ-9 is right.");
        check("rounds: another task's first round on a commit an earlier task reviewed is accepted", code == 0 && reviewCount("PROJ-9") == 1);
        out = review(repo, "PROJ-9", "APPROVE", c3, "PROJ-9 confirmed after the implementer re-checked.");
        check("rounds: the one confirmation round after an approval, below loops.review.min, may review the same commit", code == 0 && reviewCount("PROJ-9") == 2);
        out = review(repo, "PROJ-9", "CHANGES_REQUESTED", c3.substring(0, 7), "- [BLOCKING] F3 src/A.java:1 - third look - cites TS-03");
        check("rounds: a third round on the same commit is refused once the confirmation round was used", code == 1 && out.contains("is the same commit as review round 2 of PROJ-9") && reviewCount("PROJ-9") == 2);
    }

    private static void qa(Path repo) throws IOException {
        String out = qaRecord(repo, "FAIL", "- TS-03 FAIL - the API answers 500");
        check("rounds: QA round 1 failing on a commit is recorded", code == 0 && qaRounds().size() == 1);
        out = qaRecord(repo, "FAIL", "- TS-03 FAIL - the API still answers 500");
        check("rounds: a second failed QA round on the same commit is refused", code == 1 && out.contains("QA round 1 was already recorded for this commit") && out.contains("commit the fix first"));
        check("rounds: a refused duplicate QA round does not use up a failed round", qaRounds().size() == 1 && failed(qaRounds(), "verdict", "FAIL") == 1);
        out = qaRecord(repo, "PASS", "- TS-03 PASS - answers 200 once the test database runs");
        check("rounds: a passing QA round on the commit of a failed one is recorded (it uses up no round)", code == 0 && qaRounds().size() == 2);
        check("qa record: the counts of the scenario lines the prompt asks for are shown", out.contains("Recorded QA round 2: PASS (1 pass, 0 fail, 0 skipped)."));
        write(repo, "src/A.java", "class A { int fixed; int again; int qa; }\n");
        commit(repo, "fix(PROJ-8): qa fix");
        out = qaRecord(repo, "FAIL", "- TS-03 FAIL - a new failure on the new commit");
        check("rounds: a failed QA round on a new commit is recorded", code == 0 && qaRounds().size() == 3 && failed(qaRounds(), "verdict", "FAIL") == 2);
        // T13: a report with a table in place of the scenario lines is recorded as before, but its output says no count was read, never "0 pass, 0 fail"
        out = qaRecord(repo, "PASS", "| Scenario | Result |\n|---|---|\n| TS-03 | pass |");
        check("qa record: a report with no scenario line is still recorded", code == 0 && qaRounds().size() == 4);
        check("qa record: a report with no scenario line says no count was read, and the line it reads", !out.contains("0 pass, 0 fail")
                && out.contains("no scenario line was read") && out.contains("- TS-05 PASS - <command> - <key output>"));
    }

    private static void ci(Path repo) throws IOException {
        Fakes.Tracker jira = new Fakes.Tracker();
        List<Ci.Check> red = List.of(new Ci.Check("build", "fail", "", "compile error"));
        List<Ci.Check> green = List.of(new Ci.Check("build", "pass", "", ""));
        String out = capture(() -> Ci.digest(jira, "1", red, true));
        check("rounds: a failed CI round is recorded", code == 1 && ciRounds().size() == 1 && out.contains("CI round 1"));
        out = capture(() -> Ci.digest(jira, "1", red, true));
        check("rounds: a second failed CI round for the same commit is not recorded", code == 1 && out.contains("Not recorded: CI round 1 was already recorded for this commit"));
        check("rounds: a duplicate failed CI round does not use up a round", ciRounds().size() == 1 && failed(ciRounds(), "result", "failed") == 1
                && !Files.exists(Work.storyDir(STORY).resolve("inbox/ci-round-2.md")));
        out = capture(() -> Ci.digest(jira, "1", green, true));
        check("rounds: a green CI round for the same commit (a re-run) is recorded", code == 0 && ciRounds().size() == 2);
        write(repo, "src/A.java", "class A { int fixed; int again; int qa; int ci; }\n");
        commit(repo, "fix(PROJ-8): ci fix");
        out = capture(() -> Ci.digest(jira, "1", red, true));
        check("rounds: a failed CI round for a new commit is recorded", code == 1 && ciRounds().size() == 3 && failed(ciRounds(), "result", "failed") == 2);
    }

    private static String review(Path repo, String task, String verdict, String sha, String body) throws IOException {
        Path report = Work.storyDir(STORY).resolve("inbox/review-" + (++reports) + ".md");
        sdlc.util.Fs.makeParent(report);
        Files.writeString(report, "Review of " + task + "\n" + body + "\nVERDICT: " + verdict + "\n" + (sha.isEmpty() ? "" : "REVIEWED_COMMIT: " + sha + "\n"));
        return capture(() -> Loops.recordReview(task, report));
    }

    private static String qaRecord(Path repo, String verdict, String cases) throws IOException {
        Path report = Work.storyDir(STORY).resolve("inbox/qa-" + (++reports) + ".md");
        sdlc.util.Fs.makeParent(report);
        Files.writeString(report, "QA of " + STORY + "\nVERDICT: " + verdict + "\n" + cases + "\n");
        return capture(() -> Loops.recordQa(STORY, report));
    }

    private static int reviewCount(String task) {
        return Work.list(Work.taskState(Work.state(STORY), task), "reviews").size();
    }

    private static Map<String, Object> lastReview(String task) {
        List<Object> r = Work.list(Work.taskState(Work.state(STORY), task), "reviews");
        return Json.obj(r.get(r.size() - 1));
    }

    private static List<Object> qaRounds() {
        return Work.list(Work.state(STORY), "qa");
    }

    private static List<Object> ciRounds() {
        return Work.list(Work.state(STORY), "ci");
    }

    private static long failed(List<Object> rounds, String field, String value) {
        return rounds.stream().filter(r -> value.equals(Json.obj(r).get(field))).count();
    }

    private static String capture(Callable<Integer> call) throws IOException {
        PrintStream out = System.out, err = System.err;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        PrintStream both = new PrintStream(sink, true, StandardCharsets.UTF_8);
        System.setOut(both);
        System.setErr(both);
        try {
            code = call.call();
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
        return sink.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String head(Path repo) {
        return Proc.run(repo, "git", "rev-parse", "HEAD").out().strip();
    }

    private static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        sdlc.util.Fs.makeParent(f);
        Files.writeString(f, text);
    }

    private static void commit(Path repo, String subject) {
        git(repo, "add", "-A", "--", ".", ":!.sdlc");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
    }

    private static void git(Path repo, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Proc p = Proc.run(repo, cmd);
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
    }
}
