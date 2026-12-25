package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.Asserts.expect;
import static sdlc.selftest.Asserts.tool;
import static sdlc.selftest.TestRepo.commitStaged;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.Work;
import sdlc.guard.Decision;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.workflow.Ci;
import sdlc.workflow.Findings;
import sdlc.workflow.Loops;

// Gap G5: a round on the same commit as the round before it is a duplicate and must not use up a round
// (review rounds, failed QA rounds, failed CI rounds).
final class RoundTests {
    private RoundTests() {}

    private static final String STORY = "PROJ-7";
    private static int code;
    private static int reports;

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-rounds");
            write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\nloops:\n  review: {min: 2}\n");
            write(repo, "src/A.java", "class A {}\n");
            git(repo, "init", "-q", "-b", "develop");
            git(repo, "config", "core.autocrlf", "false"); // else Git for Windows commits CRLF line ends as LF, and there is no change to commit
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
            storyReviews(repo);
            citations(repo);
            progress(repo);
            sameFindings(repo);
            decisions(repo);
            coveredTasks(repo);
            longFinding();
        });
    }

    private static void reviews(Path repo) throws IOException {
        String c1 = head(repo);
        String out = review(repo, "PROJ-8", "CHANGES_REQUESTED", c1.substring(0, 7), "- [BLOCKING] F1 src/A.java:1 - no test - cites TS-01 - repro: mvn test -> 1 failure\n"
                + "- [BLOCKING] F2 src/A.java:1 - no other test - cites TS-04 - repro: mvn test -> 1 failure");
        check("rounds: review round 1 on a commit is recorded", code == 0 && reviewCount("PROJ-8") == 1);

        out = review(repo, "PROJ-8", "CHANGES_REQUESTED", c1.substring(0, 7), "- [BLOCKING] F1 src/A.java:1 - still no test, said again - cites TS-01 - repro: mvn test -> 1 failure");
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
        out = review(repo, "PROJ-8", "CHANGES_REQUESTED", c1, "- [BLOCKING] F1 src/A.java:1 - again - cites TS-01 - repro: mvn test -> 1 failure");
        check("rounds: a round recorded with only its short sha is resolved to the full id of the same commit", code == 1 && out.contains("is the same commit as review round 1") && reviewCount("PROJ-8") == 1);

        out = review(repo, "PROJ-8", "CHANGES_REQUESTED", "", "- [BLOCKING] F1 src/A.java:1 - no commit named - cites TS-01 - repro: mvn test -> 1 failure");
        check("rounds: a report without REVIEWED_COMMIT is still refused, as before", code == 1 && out.contains("REVIEWED_COMMIT () is not the current HEAD"));
        check("rounds: a report without REVIEWED_COMMIT does not use up a round", reviewCount("PROJ-8") == 1);

        write(repo, "src/A.java", "class A { int fixed; }\n");
        commit(repo, "fix(PROJ-8): the fix");
        String c2 = head(repo);
        out = review(repo, "PROJ-8", "CHANGES_REQUESTED", c2.substring(0, 7), "- [BLOCKING] F2 src/A.java:1 - another gap - cites TS-02 - repro: mvn test -> 1 failure");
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
        out = review(repo, "PROJ-9", "CHANGES_REQUESTED", c3.substring(0, 7), "- [BLOCKING] F3 src/A.java:1 - third look - cites TS-03 - repro: mvn test -> 1 failure");
        check("rounds: a third round on the same commit is refused once the confirmation round was used", code == 1 && out.contains("is the same commit as review round 2 of PROJ-9") && reviewCount("PROJ-9") == 2);
    }

    // loops.review.each: story (the default): one review of the whole story is a round of every task that is started or approved.
    private static void storyReviews(Path repo) throws IOException {
        Ctx.cfg = Config.parse("stack: java-maven\njira:\n  projectKeys: [PROJ]\n");
        check("story review: by default one review round is enough, once for the whole story", Ctx.cfg.num("loops.review.min", 0) == 1
                && Ctx.cfg.str("loops.review.each").equals("story") && Ctx.cfg.problems().stream().noneMatch(p -> p.contains("loops.review")));
        check("story review: loops.review.each other than story or task is refused",
                Config.parse("stack: java-maven\nloops:\n  review: {each: sometimes}\n").problems().contains("loops.review.each must be story or task"));
        String story = "PROJ-20";
        Map<String, Object> state = Work.state(story);
        for (String t : List.of("PROJ-21", "PROJ-22", "PROJ-23")) Work.tasks(state).put(t, Store.map("status", "new", "reviews", new java.util.ArrayList<Object>()));
        Work.save(story, state);
        Work.setCurrent(story, "PROJ-21");
        String c1 = head(repo);
        String out = review(story, story, "APPROVE", c1, "Nothing started yet.");
        check("story review: refused while no task of the story is started or approved", code == 1 && out.contains("NOT RECORDED")
                && out.contains("no task of PROJ-20 is started or approved") && reviewCount(story, "PROJ-21") == 0);

        state = Work.state(story);
        Work.taskState(state, "PROJ-21").put("status", "started");
        Map<String, Object> approved = Work.taskState(state, "PROJ-22");
        approved.put("status", "approved");
        Work.list(approved, "reviews").add(Store.map("round", 1, "commit", "0000000", "commitId", "0".repeat(40), "verdict", "APPROVE", "at", "2026-01-01T00:00:00Z"));
        Work.save(story, state);
        out = review(story, story, "CHANGES_REQUESTED", c1, "- [BLOCKING] F1 src/A.java:1 - no test for day 31 - cites TS-02");
        check("review: a BLOCKING finding without repro: is not recorded, and the message names it", code == 1 && out.contains("NOT RECORDED")
                && out.contains("F1 src/A.java:1 - no test for day 31") && out.contains("a finding blocks only when it was reproduced")
                && out.contains("repro: <command> -> <what it printed>") && out.contains("ADVISORY"));
        out = review(story, story, "CHANGES_REQUESTED", c1, "- [BLOCKING] F1 src/A.java:1 - no test for day 31 - cites TS-02 - repro:   ");
        check("review: a BLOCKING finding with an empty repro: is not recorded", code == 1 && out.contains("a finding blocks only when it was reproduced"));
        out = review(story, story, "CHANGES_REQUESTED", c1, "- [BLOCKING] F1 src/A.java:1 - no test for day 31 - cites TS-02 - repro: seen");
        check("review: a BLOCKING finding whose repro: names no command and output (no ->) is not recorded", code == 1 && out.contains("a finding blocks only when it was reproduced"));
        check("review: a refused finding uses up no round", reviewCount(story, "PROJ-21") == 0 && reviewCount(story, "PROJ-22") == 1);
        out = review(story, story, "CHANGES_REQUESTED", c1, "- [BLOCKING] F1 src/A.java:1 - no test for day 31 - cites TS-02 - Repro: mvn test -Dtest=PolicyTest -> Tests run: 1, Failures: 1");
        check("story review: recorded as a round of every started or approved task, not of a new one", code == 0 && reviewCount(story, "PROJ-21") == 1
                && reviewCount(story, "PROJ-22") == 2 && reviewCount(story, "PROJ-23") == 0 && out.contains("PROJ-21 (round 1)") && out.contains("PROJ-22 (round 2)"));
        String filed = ".sdlc/" + story + "/rounds/" + story + "-review-2.md";
        check("story review: one filed copy of the report for every task it covers", Files.exists(repo.resolve(filed))
                && filed.equals(Json.str(lastReview(story, "PROJ-21"), "file")) && filed.equals(Json.str(lastReview(story, "PROJ-22"), "file")));
        check("story review: changes requested puts every covered task back to started", "started".equals(status(story, "PROJ-21")) && "started".equals(status(story, "PROJ-22"))
                && "new".equals(status(story, "PROJ-23")));
        out = review(story, story, "APPROVE", c1, "Approved without a fix.");
        check("story review: a second review of the same commit is refused", code == 1 && out.contains("is the same commit as review round 1 of PROJ-21") && reviewCount(story, "PROJ-21") == 1);

        check("later round: with no commit since the last review, status names no later round",
                sdlc.workflow.Gates.summary(story).stream().noneMatch(l -> l.contains("later round")));
        write(repo, "src/A.java", "class A { int fixed; int again; int qa; int ci; int day31; }\n");
        commit(repo, "fix(PROJ-21): test day 31");
        check("later round: after a fix, status tells the reviewer to review only the commits since the last review, and names its report",
                sdlc.workflow.Gates.summary(story).stream().anyMatch(l -> l.startsWith("Next review is a later round: the last one (CHANGES_REQUESTED, " + filed + ") saw ")
                        && l.contains("Review `git diff " + c1.substring(0, 7)) && l.contains("..HEAD`")));
        check("later round: a task that is not started is not named", "new".equals(status(story, "PROJ-23"))
                && sdlc.workflow.Gates.summary(story).stream().noneMatch(l -> l.contains("No review yet of")));
        Map<String, Object> st23 = Work.state(story);
        Work.taskState(st23, "PROJ-23").put("status", "started");
        Work.save(story, st23);
        check("later round: a started task with no review yet is named, to be reviewed whole",
                sdlc.workflow.Gates.summary(story).stream().anyMatch(l -> l.contains("later round") && l.endsWith("No review yet of PROJ-23: review that task whole.")));
        Work.taskState(st23, "PROJ-23").put("status", "new");
        Work.save(story, st23);
        for (String task : List.of("PROJ-22", "PROJ-23", "PROJ-21", story)) {
            Store.log("mistakes", Store.map("event", "found", "id", task, "story", story, "task", task, "source", "qa"));
        }
        String reviewed = head(repo);
        List<List<String>> commands = new java.util.ArrayList<>();
        Proc.watch(commands::add);
        try {
            out = review(story, story, "APPROVE", reviewed, "- [ADVISORY] F2 src/A.java:1 - the name could be clearer");
        } finally {
            Proc.watch(null);
        }
        var fixed = Store.readLog("mistakes").stream().filter(e -> story.equals(e.get("story")) && "fixed".equals(e.get("event"))).toList();
        check("story review: fix in task order, skip the new task, close only review findings on the story itself",
                fixed.stream().map(e -> e.get("task")).toList().equals(List.of("PROJ-21", "PROJ-22", story)) && "review".equals(fixed.get(2).get("source")));
        check("story review: the whole round uses one HEAD for all its tasks and fixes",
                commands.stream().filter(c -> c.equals(List.of("git", "rev-parse", "HEAD"))).count() == 1
                && fixed.stream().allMatch(e -> reviewed.substring(0, 7).equals(e.get("fixedIn"))));
        check("later round: once the new commit is reviewed, status names no later round", sdlc.workflow.Gates.summary(story).stream().noneMatch(l -> l.contains("later round")));
        check("story review: an approval of the fix, with an ADVISORY finding and no repro:, is recorded for every covered task", code == 0
                && reviewCount(story, "PROJ-21") == 2 && reviewCount(story, "PROJ-22") == 3 && "approved".equals(status(story, "PROJ-21")) && "approved".equals(status(story, "PROJ-22")));
        List<String> gate = sdlc.workflow.Gates.prProblems(story, null);
        check("story review: the PR gate takes it as the review of each task it covered", gate.stream().noneMatch(p -> p.startsWith("PROJ-21") || p.startsWith("PROJ-22"))
                && gate.stream().noneMatch(p -> p.contains("after the last review")) && gate.contains("PROJ-23: 0 review round(s), at least 1 needed"));

        String shortId = reviewed.substring(0, 7);
        var oldReview = Store.map("commit", shortId, "commitId", c1, "verdict", "APPROVE", "at", "2026-01-01T00:00:00Z");
        var oldQa = Store.map("commit", shortId, "commitId", c1, "verdict", "PASS");
        Work.save("PROJ-24", Store.map("tasks", Store.map("PROJ-25", Store.map("reviews", List.of(oldReview))),
                "qaScenarios", List.of("TS-01"), "qa", List.of(oldQa)));
        List<String> stale = sdlc.workflow.Gates.prProblems("PROJ-24", null);
        check("PR gate: a matching short label cannot override a different full id for review or QA",
                stale.stream().anyMatch(p -> p.contains("after the last review")) && stale.stream().anyMatch(p -> p.startsWith("QA has not passed")));

        state = Work.state(story);
        Map<String, Object> spent = Work.taskState(state, "PROJ-21");
        spent.put("status", "started");
        Work.list(spent, "reviews").add(Store.map("round", 3, "commit", "1111111", "verdict", "CHANGES_REQUESTED", "at", "2026-01-02T00:00:03Z"));
        Work.save(story, state);
        out = review(story, story, "APPROVE", head(repo), "Approved once more.");
        check("story review: refused when a covered task is out of rounds and not approved", code == 1 && out.contains("PROJ-21 cannot go on: 3 review round(s) recorded, loops.review.max is 3")
                && reviewCount(story, "PROJ-22") == 3);

        // A review per task: the commits to look at are counted from the active task's own last review, not from another task's.
        Map<String, Object> current = Work.current();
        String older = c1, newer = head(repo), each = "PROJ-30";
        Map<String, Object> perTask = Work.state(each);
        Work.tasks(perTask).put("PROJ-31", Store.map("status", "started", "reviews", new java.util.ArrayList<Object>(List.of(
                Store.map("round", 1, "commit", older.substring(0, 7), "verdict", "CHANGES_REQUESTED", "file", "r31.md", "at", "2026-01-01T00:00:00Z")))));
        Work.tasks(perTask).put("PROJ-32", Store.map("status", "started", "reviews", new java.util.ArrayList<Object>(List.of(
                Store.map("round", 1, "commit", newer.substring(0, 7), "commitId", newer, "verdict", "APPROVE", "file", "r32.md", "at", "2026-01-02T00:00:00Z")))));
        Work.save(each, perTask);
        Config story1 = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: java-maven\njira:\n  projectKeys: [PROJ]\nloops:\n  review: {each: task}\n");
        try {
            Work.setCurrent(each, "PROJ-31");
            check("later round, a review per task: the active task's own last review is named, though another task was reviewed later",
                    sdlc.workflow.Gates.summary(each).stream().anyMatch(l -> l.contains("later round") && l.contains("r31.md") && l.contains("git diff " + older.substring(0, 7) + "..HEAD")));
            Work.setCurrent(each, "PROJ-32");
            check("later round, a review per task: a task reviewed at HEAD has no later round, also when its record holds only the short commit",
                    sdlc.workflow.Gates.summary(each).stream().noneMatch(l -> l.contains("later round")));
            Work.taskState(perTask, "PROJ-32").put("reviews", new java.util.ArrayList<Object>(List.of(
                    Store.map("round", 1, "commit", newer.substring(0, 7), "verdict", "APPROVE", "file", "r32.md", "at", "2026-01-02T00:00:00Z"))));
            Work.save(each, perTask);
            Work.setCurrent(each, "");
            check("later round, a review per task: with no active task nothing is due", sdlc.workflow.Gates.summary(each).stream().noneMatch(l -> l.contains("Next review")));
            Work.setCurrent(each, "PROJ-32");
            check("later round: a record from before the full commit id was kept is matched by its short commit",
                    sdlc.workflow.Gates.summary(each).stream().noneMatch(l -> l.contains("later round")));
        } finally {
            Ctx.cfg = story1;
            Work.setCurrent(String.valueOf(current.getOrDefault("story", "")), String.valueOf(current.getOrDefault("task", "")));
        }
        check("later round, a review per story: counted from the oldest of the tasks' last reviews",
                sdlc.workflow.Gates.summary(each).stream().anyMatch(l -> l.contains("later round") && l.contains("r31.md")));
    }

    // A BLOCKING finding cites a criterion, a scenario or a defect class. Each refused one stands beside a good one that differs only there.
    private static void citations(Path repo) throws IOException {
        String rule = "F1 src/A.java:1 - the name says nothing - cites P-03", repro = " - repro: mvn test -> 1 failure";
        String out = first(repo, rule + repro);
        check("citation: a BLOCKING finding that cites only a rule is not recorded, and the message names it and says how to correct it", code == 1 && out.contains("NOT RECORDED")
                && out.contains(rule) && out.contains("cites TS-02") && out.contains("cites correctness, JV-07") && out.contains("mark it ADVISORY")
                && out.contains("on the finding's own line"));
        check("citation: a report refused for its citation uses up no round", reviewCount("PROJ-90", "PROJ-91") == 0);
        first(repo, "F1 src/A.java:1 - wrong total - cites TS-01" + repro + "\n- [BLOCKING] " + rule + repro);
        check("citation: one finding without a citation refuses the report, whatever the others cite", code == 1);
        for (String cites : List.of("cites P-03 (short, clear names)", "cites JV-03 constructor injection", "cites `P-03`, JV-06 and T-01", "cites JST-04", "cites naming and style", "cites design", "cites the coding style",
                "breaks our taste")) {
            out = first(repo, "F1 src/A.java:1 - a - " + cites + repro);
            check("citation: refused, a rule or taste alone: " + cites, code == 1 && out.contains("a finding blocks only when it cites"));
        }
        out = first(repo, "F1 src/security/TS.java:1 - the name says nothing - cites P-03 - repro: grep security src -> performance");
        check("citation: a word in a path or in the output of the repro is no citation", code == 1 && out.contains("a finding blocks only when it cites"));
        for (String cites : List.of("cites TS-02", "cites **TS-02**", "cites: ts-02, P-03", "cites P-03 (TS-02)", "cites AC-2", "cites acceptance criterion 2", "cites correctness", "cites Security",
                "cites data loss, JV-07", "cites JV-07 and regression", "cites performance")) {
            out = first(repo, "F1 src/A.java:1 - a - " + cites + repro);
            check("citation: recorded without a warning: " + cites, code == 0 && !out.contains("WARNING"));
        }
        out = first(repo, "F1 src/A.java:1 - a" + repro + " - cites TS-02");
        check("citation: recorded without a warning when it stands after the repro", code == 0 && !out.contains("WARNING"));
        for (String finding : List.of("the refund is paid twice - cites the approved LLD", "two threads lose an update - cites JV-20, race condition", "the token is logged, a security hole - cites JV-12",
                "TS-02 has no boundary test", "wrong year - cites CWE-682")) {
            out = first(repo, "F1 src/A.java:1 - " + finding + repro);
            check("citation: recorded with a warning that names the finding: " + finding, code == 0 && out.contains("WARNING: recorded, but it is unclear what") && out.contains(finding));
        }
        out = first(repo, "F1 src/A.java:1 - a - cites TS-02" + repro + "\n- [ADVISORY] F2 src/A.java:1 - the name says nothing - cites P-03");
        check("citation: an ADVISORY finding may cite a rule alone", code == 0 && !out.contains("WARNING"));
    }

    // The review loop stops when it makes no progress, computed from the recorded rounds. Each loop that stops stands beside one that may go on.
    private static void progress(Path repo) throws IOException {
        check("progress: by default a loop has 1 to 3 review rounds", Ctx.cfg.num("loops.review.min", 0) == 1 && Ctx.cfg.num("loops.review.max", 0) == 3);
        String a1 = "src/A.java:1 - no test for day 30 - cites TS-01", a2 = "src/A.java:9 - no test for day 31 - cites TS-02", b1 = "src/B.java:1 - wrong total - cites TS-01";

        newLoop();
        round(repo, a1, a2, b1);
        String out = round(repo, "src/A.java:3 - day 32 - cites TS-03", "src/C.java:3 - wrong year - cites TS-02");
        check("progress: fewer findings, none of them from before: the loop goes on", code == 0 && out.contains("The blocking findings go to the one who wrote the change (implementer or author), then review again. Rounds left: 1.") && !out.contains("STOP"));
        expect("progress: another implementer may start", implementer(), Decision.Kind.ALLOW);
        check("progress: status names no stop", stopLines().isEmpty());
        round(repo);
        check("progress: the approval of the last round is recorded", code == 0 && reviewCount("PROJ-90", "PROJ-91") == 3 && stopLines().isEmpty());

        newLoop();
        round(repo, a1, a2);
        out = round(repo, "`src/A.java:40` - the 30th day still has no test - cites correctness, ts-01");
        check("progress: a finding with the same file and scenario is back, in other words and on another line: the loop stops and says why", code == 0
                && out.contains("STOP: PROJ-91 cannot go on: the blocking finding of round 1 in src/A.java (TS-01) is back in round 2.") && out.contains("hand over to the human"));
        out = round(repo);
        check("progress: after a stop the next round is refused, an approval too, and uses up no round", code == 1 && out.contains("REFUSED: PROJ-91 cannot go on") && out.contains("Hand over to the human")
                && reviewCount("PROJ-90", "PROJ-91") == 2);
        Decision stopped = implementer();
        check("progress: after a stop no implementer starts, and the refusal says why and to hand over", stopped.kind() == Decision.Kind.DENY && stopped.reason().contains("is back in round 2")
                && stopped.reason().contains("Hand over to the human"));
        check("progress: status shows the stop once, in place of the next review", stopLines().size() == 1 && stopLines().get(0).contains("is back in round 2")
                && sdlc.workflow.Gates.summary("PROJ-90").stream().noneMatch(l -> l.startsWith("Next review")));
        check("progress: a stop approves nothing, the pull request gate stays closed", gateWaitsForApproval());

        write(repo, "docs/agent/review-decisions/PROJ-90.md", "- round 2, F1: Ann (lead) said \"test it with the clock of the order\", 2026-12-22\n");
        check("progress: a decision that is not committed does not end the stop", implementer().kind() == Decision.Kind.DENY);
        commit(repo, "docs(PROJ-90): the decision on F1");
        expect("progress: once the person's decision is committed the work may go on", implementer(), Decision.Kind.ALLOW);
        check("progress: the decision approves nothing either", gateWaitsForApproval());
        out = round(repo, a1);
        check("progress: the decision allows one more round, no more", code == 0 && reviewCount("PROJ-90", "PROJ-91") == 3 && implementer().kind() == Decision.Kind.DENY);
        write(repo, "docs/agent/review-decisions/PROJ-90.md", "- round 3, F1: Ann (lead) said \"once more\", 2026-12-22\n");
        commit(repo, "docs(PROJ-90): another decision on F1");
        check("progress: a decision gives no round beyond loops.review.max", implementer().reason().contains("PROJ-91 cannot go on: 3 review round(s) recorded, loops.review.max is 3"));

        for (List<String> again : List.of(List.of("src/A.java:1 - no test for day 29 - cites TS-03"), List.of("src/C.java:1 - no test for day 30 - cites TS-01"), List.of("src/A.java:7 - wrong sum - cites correctness"))) {
            newLoop();
            round(repo, a1, "src/A.java:5 - null is not handled - cites correctness");
            check("progress: not taken for a finding of round 1: " + again.get(0), !round(repo, again.toArray(String[]::new)).contains("STOP"));
        }

        newLoop();
        round(repo, a1);
        out = round(repo, "src/C.java:3 - wrong year - cites TS-05");
        check("progress: as many findings as the round before, though another one: the loop stops with both numbers", out.contains("the number of blocking findings does not fall (round 1: 1, round 2: 1)")
                && implementer().kind() == Decision.Kind.DENY);

        newLoop();
        round(repo, a1, a2);
        out = round(repo, "SAME CLASS AS round 1 src/C.java:3 - day 28 has no test either - cites TS-05");
        check("progress: the reviewer's SAME CLASS AS stops the loop where file and scenario differ", out.contains("STOP: PROJ-91 cannot go on: round 2 marks a finding SAME CLASS AS one of an earlier round"));

        Config standard = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: java-maven\njira:\n  projectKeys: [PROJ]\nloops:\n  review: {max: 5}\n");
        try {
            newLoop();
            round(repo, a1, a2, b1, "src/D.java:1 - d - cites TS-06");
            round(repo, "src/E.java:1 - e - cites TS-07", "src/E.java:2 - e - cites TS-08", "src/E.java:3 - e - cites TS-09");
            out = round(repo, "src/F.java:1 - f - cites TS-10", "src/F.java:1 - f - cites TS-11");
            check("progress: a repository keeps its own loops.review.max", code == 0 && out.contains("Rounds left: 2.") && implementer().kind() == Decision.Kind.ALLOW);
            out = round(repo, a2);
            check("progress: a finding that was gone for some rounds and is back stops the loop", out.contains("the blocking finding of round 1 in src/A.java (TS-02) is back in round 4"));

            newLoop();
            round(repo, a1);
            round(repo);
            check("progress: an approval ends a loop, so the first findings after it start a new one", !round(repo, a1).contains("STOP") && code == 0);

            newLoop();
            round(repo, a1, a2);
            Map<String, Object> state = Work.state("PROJ-90");
            Json.obj(Work.list(Work.taskState(state, "PROJ-91"), "reviews").get(0)).remove("findings");
            Work.save("PROJ-90", state);
            check("progress: a round recorded by an older kit has only its number of findings, and that is compared", !round(repo, a1).contains("STOP") && round(repo, b1).contains("does not fall"));
        } finally {
            Ctx.cfg = standard;
        }
    }

    // What counts as a finding, as one finding and as the finding of an earlier round.
    private static void sameFindings(Path repo) throws IOException {
        String repro = " - repro: mvn test -> 1 failure", b1 = "src/B.java:1 - wrong total - cites TS-01" + repro, c1 = "src/C.java:1 - wrong year - cites TS-02" + repro, d1 = "src/D.java:1 - wrong tax - cites TS-03" + repro;
        for (String label : List.of("- **[BLOCKING]** ", "* [BLOCKING] ", "- **[BLOCKING]:** ")) {
            newLoop();
            String refused = report(repo, "APPROVE", label + "F1 " + b1);
            check("finding: read, so an approval beside it is refused: " + label, code == 1 && refused.contains("APPROVE with 1 BLOCKING finding(s) is contradictory"));
        }
        newLoop();
        report(repo, "APPROVE", "* **[ADVISORY]** F1 " + b1);
        check("finding: an approval beside an ADVISORY one in the same form is recorded", code == 0);

        for (String number : List.of("F1 ", "")) {
            String of = number.isEmpty() ? " (told apart by its text)" : " (told apart by its number)";
            newLoop();
            report(repo, "CHANGES_REQUESTED", "- [BLOCKING] F1 " + b1 + "\n- [BLOCKING] F2 " + c1);
            String twice = "- [BLOCKING] " + number + d1 + "\nFINDINGS:\n- [BLOCKING] " + (number.isEmpty() ? "" : number + "again, in short: ") + d1;
            String recorded = report(repo, "CHANGES_REQUESTED", twice);
            check("finding: 2, then 1 new one written twice: the loop goes on" + of, code == 0 && recorded.contains("(1 blocking finding(s))") && !recorded.contains("STOP"));
            newLoop();
            report(repo, "CHANGES_REQUESTED", twice);
            recorded = report(repo, "CHANGES_REQUESTED", "- [BLOCKING] F1 " + b1);
            check("finding: 1 written twice, then 1 other: the loop stops" + of, recorded.contains("does not fall (round 1: 1, round 2: 1)"));
        }

        // As in a recorded report: one number for five findings in three files.
        newLoop();
        String out = report(repo, "CHANGES_REQUESTED", "- [BLOCKING] F2 src/gate.test.ts:10 - no test - cites TS-19" + repro + "\n- [BLOCKING] F2 src/gate.test.ts:44 - no test - cites TS-32" + repro
                + "\n- [BLOCKING] F2 src/pay.test.ts:7 - no test - cites TS-35" + repro + "\n- [BLOCKING] F2 src/pay.test.ts:71 - no test - cites TS-36" + repro
                + "\n- [BLOCKING] F2 src/cli.test.ts:3 - no test - cites TS-45" + repro);
        check("finding: five in five places under one number count five", out.contains("(5 blocking finding(s))"));
        out = report(repo, "CHANGES_REQUESTED", "- [BLOCKING] F1 " + b1 + "\n- [BLOCKING] F2 " + c1);
        check("finding: five under one number, then 2 others: the loop goes on", out.contains("(2 blocking finding(s))") && !out.contains("STOP"));

        String place = "src/B.java:1 - wrong total - cites TS-01", words = "src/B.java:1 - the sum is wrong - cites TS-01";
        for (var lines : Map.of(
                List.of("F1 " + place, "F1 " + words), 1, List.of("F1 " + place, words), 1, List.of(words, "F1 " + place), 1,
                List.of("F1 " + place, "F1 - the sum is wrong - cites TS-01"), 1, List.of("B1 " + place, "B1 " + words), 1,
                List.of("F1 " + place, "src/B.java:1 - the sum is wrong - cites TS-09"), 2, List.of("F1 " + place, "src/B.java:9 - the sum is wrong - cites TS-01"), 2,
                List.of(words, "F1 " + place, "F2 " + place), 2, List.of("F1 " + place, "F2 " + place), 2, List.of(place, words), 2).entrySet())
            check("finding: " + lines.getValue() + " in " + lines.getKey(), Findings.count(lines.getKey()) == lines.getValue());

        for (String marked : List.of("B1 SAME CLASS AS round 1 src/gate-34.test.ts:125-132 - no test - cites TS-34", "F1 src/pay/cli.test.ts:92 - SAME CLASS AS round 2: no test - cites TS-34",
                "**B1** `src/pay/cli.test.ts:92` \u2014 **SAME CLASS AS** round 1: no test - cites TS-34", "src/pay/cli.test.ts:92 - SAME CLASS AS round 1 - cites TS-34",
                "F1 src/pay/validate.ts:31, src/pay/validate.ts:45, src/pay/cli.ts:37 - SAME CLASS AS round 2: no test - cites TS-34", "F1 src/gate.test.ts:214 (TS-17) - SAME CLASS AS round 1 - cites TS-34",
                "B1 `src/gate.ts:61` and `src/gate-21.test.ts` \u2013 SAME CLASS AS round 1 - cites TS-34", "F1 - src/a.ts:22-27 and :109-120 - **SAME CLASS AS** round 1 - cites TS-34")) {
            newLoop();
            round(repo, b1, c1);
            check("finding: marked by the reviewer: " + marked, report(repo, "CHANGES_REQUESTED", "- [BLOCKING] " + marked + repro).contains("marks a finding SAME CLASS AS"));
        }
        for (String unmarked : List.of("B1 not the SAME CLASS AS round 1 src/D.java:1", "F1 src/D.java:1 - not the SAME CLASS AS round 1", "F1 src/D.java:1 - wrong tax - SAME CLASS AS round 1 was fixed", "F1 this is - SAME CLASS AS round 1",
                "F1 total - SAME CLASS AS round 1", "F1 BigDecimal.scale - SAME CLASS AS round 1", "F1 and/or - SAME CLASS AS round 1", "F1 src/a.ts:22-27 and :109-120 - not the SAME CLASS AS round 1"))
            check("finding: no mark: " + unmarked, !Findings.sameClass(unmarked));

        for (String mark : List.of("SAME CLASS AS round 1 ", "- same class as round 1: ", "**Same Class As** round 1 ")) {
            newLoop();
            round(repo, b1, c1);
            check("finding: the reviewer's mark after the number stops the loop: " + mark, round(repo, mark + d1).contains("marks a finding SAME CLASS AS"));
        }
        newLoop();
        round(repo, b1, c1);
        check("finding: the words of the mark later in the text are no mark", !round(repo, "src/D.java:1 - wrong tax, not the SAME CLASS AS round 1 - cites TS-03").contains("STOP"));

        for (String rule : List.of("JV-07", "JST-04", "P-03")) {
            newLoop();
            round(repo, "src/A.java:1 - a - cites correctness, " + rule, c1);
            check("finding: the same file and rule are back: " + rule, round(repo, "src/A.java:5 - b - cites security, " + rule).contains("in src/A.java (" + rule + ") is back in round 2"));
        }
    }

    // Only a line the decisions file did not hold at the reviewed commit is a person's decision.
    private static void decisions(Path repo) throws IOException {
        String file = "docs/agent/review-decisions/PROJ-90.md", one = "- round 1, F1: Ann said \"keep it\"", two = "- round 1, F2: Bob said \"fix it\"", old = "# Decisions\n" + one + "\n" + two + "\n";
        Map<String, String> none = new java.util.LinkedHashMap<>();
        none.put("two old lines swapped", "# Decisions\n" + two + "\n" + one + "\n");
        none.put("spaces at the end of a line", "# Decisions\n" + one + "  \n" + two + "\n");
        none.put("other spaces in a line", "# Decisions\n" + one.replace(" ", "  ") + "\n" + two + "\n");
        none.put("CRLF line ends", old.replace("\n", "\r\n"));
        none.put("only a heading", old + "## Round 2\n");
        none.put("only a blank line", old + "\n");
        none.put("only a line of dashes", old + "---\n");
        none.put("only a comment", old + "<!-- decisions -->\n");
        none.put("only a comment of more lines", old + "<!--\n- round 2, F1: write it like this\n-->\n");
        none.put("text below a comment that is never closed", old + "<!-- decisions\n- round 2, F1: Ann said keep it\n");
        none.put("a line that starts with #", old + "#1 F1: Ann said keep it\n");
        for (var change : none.entrySet()) {
            stopped(repo, file, old);
            write(repo, file, change.getValue());
            commit(repo, "docs(PROJ-90): " + change.getKey());
            check("decision: does not end a stop: " + change.getKey(), implementer().kind() == Decision.Kind.DENY);
        }
        write(repo, "docs/agent/review-decisions/PROJ-9.md", "- round 2, F1: Ann said \"keep it\"\n");
        write(repo, "docs/agent/review-decisions/PROJ-901.md", "- round 2, F1: Ann said \"keep it\"\n");
        commit(repo, "docs(PROJ-9): decisions of other stories");
        check("decision: a line of another story does not end a stop", implementer().kind() == Decision.Kind.DENY);
        check("decision: the stop says that a line starting with # is a heading", stopLines().get(0).contains("one new line in " + file + ", not starting with # (that is a heading)"));
        write(repo, file, old + "## Round 2\n<!-- decisions -->\n- round 2, F1: Ann said \"keep it\" <!-- by phone -->\n");
        commit(repo, "docs(PROJ-90): the decision");
        check("decision: a new line under a heading and a comment ends it", implementer().kind() == Decision.Kind.ALLOW);

        for (String words : List.of("\u0dad\u0db6\u0db1\u0dca\u0db1", "\u4fdd\u7559")) { // "keep" in Sinhala and Chinese
            stopped(repo, file, old);
            write(repo, file, old + "- " + words + "\n");
            commit(repo, "docs(PROJ-90): the decision in other letters");
            check("decision: letters other than Latin count: " + words, implementer().kind() == Decision.Kind.ALLOW);
        }

        stopped(repo, file, old);
        Map<String, Object> state = Work.state("PROJ-90");
        Json.obj(Work.list(Work.taskState(state, "PROJ-91"), "reviews").get(1)).remove("commitId");
        Work.save("PROJ-90", state);
        check("decision: a round of an older kit, with only the short commit, is stopped too", implementer().kind() == Decision.Kind.DENY);
        write(repo, file, old + "- round 2, F1: Ann said \"keep it\"\n");
        commit(repo, "docs(PROJ-90): the decision, again");
        check("decision: it counts after a round of an older kit", implementer().kind() == Decision.Kind.ALLOW);
    }

    // A review of the story looks at every task it covers, not only the first.
    private static void coveredTasks(Path repo) throws IOException {
        String b1 = "- [BLOCKING] F1 src/B.java:1 - wrong total - cites TS-01 - repro: mvn test -> 1 failure";
        newLoop();
        report(repo, "CHANGES_REQUESTED", b1);
        Map<String, Object> state = Work.state("PROJ-90");
        Map<String, Object> second = Json.obj(Work.tasks(state).remove("PROJ-91"));
        Work.tasks(state).put("PROJ-89", Store.map("status", "started"));
        Work.tasks(state).put("PROJ-91", second);
        Work.save("PROJ-90", state);
        write(repo, "src/Fix.java", "class Fix { int story; }\n");
        commit(repo, "fix(PROJ-91): a fix");
        String out = review("PROJ-90", "PROJ-90", "CHANGES_REQUESTED", head(repo), b1);
        check("story review: the STOP line looks at every covered task, not only the first", code == 0 && out.contains("PROJ-89 (round 1)") && out.contains("STOP: PROJ-91 cannot go on"));
        write(repo, "src/Fix.java", "class Fix { int again; }\n");
        commit(repo, "fix(PROJ-91): another fix");
        out = review("PROJ-90", "PROJ-90", "APPROVE", head(repo), "Fine.");
        check("story review: refused when any covered task is stopped, not only the first", code == 1 && out.contains("REFUSED: PROJ-91 cannot go on") && reviewCount("PROJ-90", "PROJ-89") == 1);

        Work.list(Work.taskState(state, "PROJ-91"), "reviews").addAll(java.util.Collections.nCopies(3, Store.map("verdict", "CHANGES_REQUESTED")));
        Work.save("PROJ-90", state);
        String said = implementer().reason();
        check("progress: past the most rounds the refusal gives the real number and the way on", said.contains("4 review round(s) recorded, loops.review.max is 3") && said.contains("raise loops.review.max"));
    }

    // Base64 text in a finding: each pattern reads it in one pass. In its own thread, so that a slow pattern fails and does not hang the tests.
    private static void longFinding() {
        String finding = "F1 " + "QUJD/kE9".repeat(10_000) + " src/A.java:1 - a - cites TS-02 - repro: " + "QUJD/kE9".repeat(10_000) + " -> x";
        java.util.concurrent.atomic.AtomicBoolean read = new java.util.concurrent.atomic.AtomicBoolean();
        Thread reader = new Thread(() -> read.set(Findings.keys(finding).equals(List.of("src/A.java TS-02")) && Findings.citation(finding) == Findings.Citation.CLEAR
                && Findings.citation(finding.replace("cites TS-02", "x")) == Findings.Citation.NONE && Loops.location(finding).equals("src/A.java:1")
                && !Findings.sameClass(finding) && !Findings.sameClass(finding.substring(3)) && Findings.sameClass(finding.replace("- a -", "- SAME CLASS AS round 1 -")) && Findings.count(List.of(finding, finding.substring(3))) == 1));
        reader.setDaemon(true);
        reader.start();
        try {
            reader.join(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        check("finding: one with 160,000 characters of base64 is read within 5 seconds", read.get());
    }

    // A loop that stopped after round 2, with these decisions in the reviewed commit.
    private static void stopped(Path repo, String file, String decisions) throws IOException {
        newLoop();
        round(repo, "src/A.java:1 - a - cites TS-01");
        write(repo, file, decisions);
        round(repo, "src/A.java:1 - a - cites TS-01");
    }

    // Commits a change and records this report of it.
    private static String report(Path repo, String verdict, String body) throws IOException {
        write(repo, "src/Fix.java", "class Fix { int n" + reports + "; }\n");
        commit(repo, "fix(PROJ-91): a fix");
        return review("PROJ-90", "PROJ-91", verdict, head(repo), body);
    }

    private static void newLoop() {
        Work.save("PROJ-90", Store.map("tasks", Store.map("PROJ-91", Store.map("status", "started"))));
        Work.setCurrent("PROJ-90", "PROJ-91");
    }

    // Commits a change and records a review of it: these BLOCKING findings, or an approval when there are none.
    private static String round(Path repo, String... findings) throws IOException {
        StringBuilder body = new StringBuilder("Round.");
        for (int i = 0; i < findings.length; i++) body.append("\n- [BLOCKING] F").append(i + 1).append(' ').append(findings[i]).append(" - repro: mvn test -> 1 failure");
        return report(repo, findings.length == 0 ? "APPROVE" : "CHANGES_REQUESTED", body.toString());
    }

    private static Decision implementer() {
        return tool("runSubagent", "{\"agentName\":\"implementer\",\"prompt\":\"fix\"}");
    }

    private static List<String> stopLines() {
        return sdlc.workflow.Gates.summary("PROJ-90").stream().filter(l -> l.startsWith("STOP")).toList();
    }

    private static boolean gateWaitsForApproval() {
        return sdlc.workflow.Gates.prProblems("PROJ-90", null).stream().anyMatch(p -> p.startsWith("PROJ-91: the last review did not approve: its findings are in .sdlc/PROJ-90/rounds/"));
    }

    // Records this BLOCKING finding as the first round of a new story.
    private static String first(Path repo, String finding) throws IOException {
        newLoop();
        return review("PROJ-90", "PROJ-91", "CHANGES_REQUESTED", head(repo), "- [BLOCKING] " + finding);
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
        Map<String, Object> state = Work.state(STORY);
        state.put("qaScenarios", List.of("TS-01", "TS-02"));
        Work.save(STORY, state);
        Store.log("mistakes", Store.map("event", "found", "id", "qa-open", "story", STORY, "task", "", "source", "qa"));
        int before = Store.readLog("mistakes").size();
        out = qaRecord(repo, "PASS", "- TS-01 PASS\n- TS-02 FAIL - wrong total");
        check("qa record: a missing detail cannot hide the next failure or leave a rejected round in retro",
                code == 1 && out.contains("contradictory") && qaRounds().size() == 4 && Store.readLog("mistakes").size() == before);
        out = qaRecord(repo, "PASS", "- TS-01 PASS - ok\n- TS-03 PASS - ok");
        check("qa record: an unrelated PASS cannot make up a missing id", code == 0 && out.contains("WARNING: QA") && out.contains("[TS-02]"));
        out = qaRecord(repo, "PASS", "- TS-01 PASS - ok\n- TS-01 PASS - again\n- TS-02 SKIPPED - offline");
        check("qa record: duplicate and skipped cases are unconfirmed", code == 0 && out.contains("[TS-01, TS-02]"));
        out = qaRecord(repo, "PASS", "- TS-02 PASS -\r\n- TS-01 PASS - run - ok");
        check("qa record: a blank result stays unconfirmed in status", code == 0 && out.contains("[TS-02]")
                && sdlc.workflow.Gates.summary(STORY).stream().anyMatch(s -> s.contains("WARNING: QA") && s.contains("[TS-02]")));
        out = qaRecord(repo, "PASS", "- TS-01 PASS - ok\n- TS-02 PASS - ok\nVERDICT: FAIL");
        check("qa record: multiple verdicts leave the results unconfirmed", code == 0 && out.contains("WARNING: QA") && out.contains("[TS-01, TS-02]"));
        check("qa record: an incomplete PASS cannot claim to have fixed an open QA finding", Store.readLog("mistakes").size() == before);
        out = qaRecord(repo, "PASS", "- TS-02 PASS - run - ok\n- TS-01 PASS - run - ok");
        check("qa record: a complete report clears the warning regardless of order", code == 0 && !out.contains("WARNING: QA")
                && sdlc.workflow.Gates.summary(STORY).stream().noneMatch(s -> s.contains("WARNING: QA"))
                && Store.readLog("mistakes").size() == before + 1);
    }

    private static void ci(Path repo) throws IOException {
        Fakes.Tracker jira = new Fakes.Tracker();
        List<Ci.Check> red = List.of(new Ci.Check("build", "fail", "", "compile error"));
        List<Ci.Check> green = List.of(new Ci.Check("build", "pass", "", ""));
        var proxy = sdlc.util.Http.proxy;
        sdlc.util.Http.proxy = () -> ""; // the shell's proxy is not asked for an address of this machine
        try {
            notKnown(jira, red.get(0), green.get(0));
            sonar(jira, red, green);
            jenkins(repo, jira);
        } finally {
            sdlc.util.Http.proxy = proxy;
        }
        String out = capture(() -> Ci.digest(jira, ofHead(), red, true));
        check("rounds: a failed CI round is recorded", code == 1 && ciRounds().size() == 1 && out.contains("CI round 1"));
        out = capture(() -> Ci.digest(jira, ofHead(), red, true));
        check("rounds: a second failed CI round for the same commit is not recorded", code == 1 && out.contains("Not recorded: CI round 1 was already recorded for this commit"));
        check("rounds: a duplicate failed CI round does not use up a round", ciRounds().size() == 1 && failed(ciRounds(), "result", "failed") == 1
                && !Files.exists(Work.storyDir(STORY).resolve("inbox/ci-round-2.md")));
        out = capture(() -> Ci.digest(jira, ofHead(), green, true));
        check("rounds: a green CI round for the same commit (a re-run) is recorded", code == 0 && ciRounds().size() == 2);
        write(repo, "src/A.java", "class A { int fixed; int again; int qa; int ci; }\n");
        commit(repo, "fix(PROJ-8): ci fix");
        out = capture(() -> Ci.digest(jira, ofHead(), red, true));
        check("rounds: a failed CI round for a new commit is recorded", code == 1 && ciRounds().size() == 3 && failed(ciRounds(), "result", "failed") == 2);
        String pushed = head(repo);
        write(repo, "src/A.java", "class A { int fixed; int again; int qa; int ci; int more; }\n");
        commit(repo, "fix(PROJ-8): not pushed yet");
        out = capture(() -> Ci.digest(jira, new Ci.Pr("1", pushed), red, true));
        check("rounds: a failed CI round of the pushed commit is a duplicate of its own round, whatever the local HEAD is: " + out, code == 1 && ciRounds().size() == 3 && out.contains("already recorded for this commit (" + pushed.substring(0, 7) + ")"));
        String other = "0123456789012345678901234567890123456789";
        out = capture(() -> Ci.digest(jira, new Ci.Pr("1", other), red, true));
        Map<String, Object> last = Json.obj(ciRounds().get(ciRounds().size() - 1));
        check("rounds: a failed CI round is stored under the commit its checks are of: " + last, code == 1 && ciRounds().size() == 4 && other.equals(last.get("commitId")) && "0123456".equals(last.get("commit"))
                && out.startsWith("# CI result for PR #1 at 0123456\n") && Store.readLog("mistakes").stream().anyMatch(m -> "ci".equals(m.get("source")) && "0123456".equals(m.get("commit"))));
        out = capture(() -> Ci.digest(jira, new Ci.Pr("1", head(repo)), red, true));
        check("rounds: a real failure of the local commit is recorded after it", code == 1 && ciRounds().size() == 5 && head(repo).equals(Json.obj(ciRounds().get(4)).get("commitId")));
        moved(jira, head(repo));
        unknownHead(jira, head(repo));
        holdout();
    }

    private static Ci.Pr ofHead() {
        return new Ci.Pr("1", sdlc.core.Git.head());
    }

    // gh as a pull request answers it: the heads and the results of its one check, one after the other; the last of each stays.
    // A head of "" is an answer without headRefOid, one of "!" a gh that fails.
    private static final class Host implements Ci.Gh {
        final java.util.Deque<String> heads, results;
        final List<String> asked = new java.util.ArrayList<>();

        Host(List<String> heads, String... results) {
            this.heads = new java.util.ArrayDeque<>(heads);
            this.results = new java.util.ArrayDeque<>(List.of(results));
        }

        @Override
        public Proc run(String... args) {
            asked.add(String.join(" ", args));
            boolean view = args[1].equals("view");
            var next = view ? heads : results;
            String now = next.size() > 1 ? next.poll() : next.peek();
            if (now.equals("!")) return new Proc(1, "", "GraphQL: Could not resolve to a PullRequest with the number of 9. (repository.pullRequest)");
            return new Proc(0, !view ? "[{\"name\":\"build\",\"bucket\":\"" + now + "\",\"link\":\"\",\"description\":\"\"}]"
                    : now.isEmpty() ? "{\"number\":1}" : "{\"number\":1,\"headRefOid\":\"" + now + "\"}", "");
        }
    }

    private static final Map<String, String> CURRENT = Map.of();

    private static String wait(Fakes.Tracker jira, Map<String, String> opt, Ci.Gh gh) {
        return capture(() -> {
            try {
                return Ci.waitFor(jira, opt, gh, 1);
            } catch (sdlc.core.UsageException e) {
                System.out.println("USAGE " + e.getMessage());
                return 3;
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static String failures(Fakes.Tracker jira, Map<String, String> opt, Ci.Gh gh) {
        return capture(() -> {
            try {
                return Ci.failures(jira, opt, gh);
            } catch (sdlc.core.UsageException e) {
                System.out.println("USAGE " + e.getMessage());
                return 3;
            }
        });
    }

    // A push while the checks are read: they are of one commit only when the head before and after them is the same.
    private static void moved(Fakes.Tracker jira, String local) {
        String first = "1111111111111111111111111111111111111111", next = "2222222222222222222222222222222222222222";
        int rounds = ciRounds().size();
        String out = wait(jira, CURRENT, new Host(List.of(local, next), "pass"));
        check("ci wait: a push during the wait is no GREEN for the commit before it: " + out, code == 2 && !out.contains("GREEN") && out.contains("PR #1 has moved to commit 2222222")
                && out.contains("RESULT: NOT KNOWN - the checks are of commit 2222222, not of your local HEAD") && ciRounds().size() == rounds);
        Host host = new Host(List.of(local, next), "pass", "pending", "pass");
        out = wait(jira, CURRENT, host);
        check("ci wait: it goes on waiting for the checks of the new commit: " + host.asked, code == 2 && host.asked.stream().filter(a -> a.startsWith("pr checks")).count() == 3
                && out.split("has moved to commit", -1).length == 2);
        host = new Host(List.of(local, next), "fail");
        out = wait(jira, CURRENT, host);
        check("rounds: a check that failed is filed under the commit pushed during the wait: " + out, code == 1 && ciRounds().size() == rounds + 1 && next.equals(Json.obj(ciRounds().get(rounds)).get("commitId"))
                && out.contains("# CI result for PR #1 at 2222222\n"));
        out = wait(jira, CURRENT, host);
        check("rounds: a second ci wait files that failure no second time", code == 1 && ciRounds().size() == rounds + 1 && out.contains("already recorded for this commit (2222222)"));
        out = wait(jira, CURRENT, new Host(List.of(first, local), "pass"));
        check("ci wait: a push of the local HEAD during the wait is GREEN when its own checks passed: " + out, code == 0 && out.contains("PR #1 has moved to commit " + local.substring(0, 7)) && out.contains("RESULT: GREEN")
                && local.equals(Json.obj(ciRounds().get(rounds + 1)).get("commitId")));
        for (String result : List.of("pass", "fail")) {
            out = wait(jira, CURRENT, new Host(List.of(local, "!"), result));
            check("ci wait: a gh that fails after the checks is no result: " + out, code == 3 && !out.contains("RESULT:") && out.contains("gh pr view failed: GraphQL") && ciRounds().size() == rounds + 2);
        }
        Config saved = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: java-maven\nci:\n  waitMinutes: 0\n");
        host = new Host(List.of(local, next, first, next, first, next), "pass");
        try {
            out = wait(jira, CURRENT, host);
        } finally {
            Ctx.cfg = saved;
        }
        check("ci wait: a push gives no new time limit: " + out, code == 2 && !out.contains("RESULT:") && out.contains("the wait limit (ci.waitMinutes)") && host.asked.size() <= 8 && ciRounds().size() == rounds + 2);

        for (String result : List.of("pass", "fail")) {
            out = failures(jira, CURRENT, new Host(List.of(local, next, first), result));
            check("ci failures: a pull request that moves twice has no result: " + out, code == 2 && !out.contains("GREEN") && !out.contains("FAILED") && out.contains("RESULT: NOT KNOWN - PR #1 moved")
                    && out.contains("java .agent/Sdlc.java ci wait"));
        }
        host = new Host(List.of(first, local), "fail", "pass");
        out = failures(jira, CURRENT, host);
        check("ci failures: after one push the checks are read once more: " + host.asked, code == 0 && out.contains("RESULT: GREEN") && host.asked.size() == 5);
        out = failures(jira, CURRENT, new Host(List.of(local, "!"), "pass"));
        check("ci failures: a gh that fails after the checks is no result", code == 3 && !out.contains("RESULT:"));

        for (boolean wait : new boolean[] {false, true}) {
            String how = wait ? "ci wait --pr" : "ci failures --pr";
            Map<String, String> nine = Map.of("pr", "9");
            host = new Host(List.of(next), "pass");
            out = wait ? wait(jira, nine, host) : failures(jira, nine, host);
            check(how + ": checks of another commit than the local HEAD are not green, and that commit is named: " + out, code == 2 && !out.contains("GREEN") && out.contains(" at 2222222\n")
                    && out.contains("RESULT: NOT KNOWN - the checks are of commit 2222222, not of your local HEAD") && host.asked.get(0).equals("pr view 9 --json number,headRefOid"));
            host = new Host(List.of(local), "pass");
            out = wait ? wait(jira, nine, host) : failures(jira, nine, host);
            check(how + ": checks of the local HEAD are green", code == 0 && out.contains("RESULT: GREEN"));
            host = new Host(List.of("!"), "pass");
            out = wait ? wait(jira, nine, host) : failures(jira, nine, host);
            check(how + ": no such pull request is said in the words of gh: " + out, code == 3 && !out.contains("RESULT:") && out.contains("gh pr view failed: GraphQL: Could not resolve to a PullRequest with the number of 9."));
        }
    }

    // An answer of gh without headRefOid: nothing says which commit the checks are of.
    private static void unknownHead(Fakes.Tracker jira, String local) {
        int rounds = ciRounds().size();
        for (Map<String, String> opt : List.of(CURRENT, Map.of("pr", "9"))) {
            for (boolean wait : new boolean[] {false, true}) {
                Host pass = new Host(List.of(""), "pass"), fail = new Host(List.of(""), "fail"), gone = new Host(List.of(local, ""), "pass");
                String out = wait ? wait(jira, opt, pass) : failures(jira, opt, pass), how = (wait ? "ci wait " : "ci failures ") + opt;
                check(how + ": checks of a commit that gh does not name are not green: " + out, code == 2 && !out.contains("GREEN") && out.contains("RESULT: NOT KNOWN - gh does not say which commit"));
                out = wait ? wait(jira, opt, gone) : failures(jira, opt, gone);
                check(how + ": nor when gh names it only before the checks: " + out, code == 2 && !out.contains("GREEN") && out.contains("RESULT: NOT KNOWN - gh does not say which commit"));
                out = wait ? wait(jira, opt, fail) : failures(jira, opt, fail);
                check(how + ": a failed check stays FAILED, with no commit named: " + out, code == 1 && out.contains("RESULT: FAILED") && out.contains(" at an unknown commit\n") && wait == out.contains("(Not recorded: "));
            }
        }
        check("rounds: a result of an unknown commit is no CI round", ciRounds().size() == rounds);
    }

    private static void holdout() {
        Config saved = Ctx.cfg;
        var none = new sdlc.workflow.Workflow(null, null, new Fakes.Recorder());
        try {
            for (String[] c : new String[][] {{"https://jenkins.yourcompany.com", "https://jenkins.yourcompany.com/job/qe-holdout", "example"}, {"https://ci.x.com", "https://jenkins.yourcompany.com/job/qe-holdout", "example"},
                    {"https://jenkins.yourcompany.com", "https://ci.x.com/job/qe-holdout", "example"}, {"https://ci.x.com", "https://other.x.com/job/qe-holdout", "must be on ci.jenkins.url"}}) {
                Ctx.cfg = Config.parse("stack: java-maven\nci:\n  jenkins: {url: \"" + c[0] + "\"}\nholdout: {jenkinsJob: \"" + c[1] + "\"}\n");
                String said = "";
                try {
                    none.holdout.status(STORY, "");
                } catch (sdlc.core.UsageException e) {
                    said = e.getMessage();
                }
                check("holdout: the refusal of " + c[1] + " beside " + c[0] + " names its cause: " + said, said.contains(c[2]) && said.contains("ci.jenkins.url"));
            }
        } finally {
            Ctx.cfg = saved;
        }
    }

    // GREEN is said only of checks that were reported, have all ended and did not fail; what is not known is neither green nor a failed round.
    private static void notKnown(Fakes.Tracker jira, Ci.Check red, Ci.Check green) {
        Ci.Check running = new Ci.Check("jenkins", "pending", "https://ci.x.com/job/svc/job/PR-1/5/display/redirect", ""), odd = new Ci.Check("lint", "", "", "");
        String wait = "java .agent/Sdlc.java ci wait";
        for (boolean record : new boolean[] {false, true}) {
            String how = record ? "ci wait" : "ci failures", out = capture(() -> Ci.digest(jira, ofHead(), List.of(green, running, odd), record));
            check(how + ": checks that have not ended are not green, and are counted: " + out, code == 2 && !out.contains("GREEN") && out.contains("RESULT: NOT KNOWN - 2 of 3 check(s) have not ended") && out.contains(wait));
            out = capture(() -> Ci.digest(jira, ofHead(), List.of(), record));
            check(how + ": no check at all is not green: " + out, code == 2 && !out.contains("GREEN") && out.contains("RESULT: NOT KNOWN - no check is reported") && out.contains(wait));
            Config saved = Ctx.cfg;
            Ctx.cfg = Config.parse("stack: java-maven\nci:\n  sonar: {url: \"http://127.0.0.1:1\", projectKey: x}\n");
            out = capture(() -> Ci.digest(jira, ofHead(), List.of(green), record));
            Ctx.cfg = saved;
            check(how + ": a SonarQube that cannot be read is not green: " + out, code == 2 && !out.contains("GREEN") && out.contains("RESULT: NOT KNOWN - ") && out.contains("(SonarQube: ") && out.contains(wait));
            String seen = "0123456789012345678901234567890123456789";
            out = capture(() -> Ci.digest(jira, new Ci.Pr("1", seen), List.of(green), record));
            check(how + ": green checks of another commit than the local HEAD are not green, and the way on is a push: " + out, code == 2 && !out.contains("GREEN")
                    && out.contains("RESULT: NOT KNOWN - the checks are of commit 0123456, not of your local HEAD") && out.contains("Push first") && out.contains(wait));
        }
        check("rounds: a result that is not known is no CI round", ciRounds().isEmpty() && jira.comments.isEmpty());
        String out = capture(() -> Ci.digest(jira, ofHead(), List.of(red, running), false));
        check("ci failures: a failed check beside one that has not ended is FAILED, and the open one is counted: " + out, code == 1 && out.contains("RESULT: FAILED - fix the causes above (never the checks), get the fix reviewed, then push. 1 check(s) have not ended yet"));
        out = capture(() -> Ci.digest(jira, ofHead(), List.of(green, new Ci.Check("docs", "skipping", "", "")), false));
        check("ci failures: checks that passed or were skipped are green", code == 0 && out.contains("RESULT: GREEN"));
        out = capture(() -> Ci.digest(jira, new Ci.Pr("1", sdlc.core.Git.head()), List.of(green), false));
        check("ci failures: green checks of the local HEAD are green", code == 0 && out.contains("RESULT: GREEN"));
        out = capture(() -> Ci.digest(jira, new Ci.Pr("1", "0123456789012345678901234567890123456789"), List.of(red), false));
        check("ci failures: a failed check of another commit stays FAILED", code == 1 && out.contains("RESULT: FAILED"));
        out = capture(() -> Ci.digest(jira, ofHead(), List.of(green, new Ci.Check("deploy", "cancel", "", "")), false));
        check("ci failures: a cancelled check is a failure", code == 1 && out.contains("RESULT: FAILED") && out.contains("## Failed: deploy"));
    }

    // SonarQube's answers, each beside checks that all passed.
    private static void sonar(Fakes.Tracker jira, List<Ci.Check> red, List<Ci.Check> green) throws IOException {
        Config saved = Ctx.cfg;
        String ok = "{\"projectStatus\":{\"status\":\"OK\"}}", none = "{\"issues\":[]}", page = "<!DOCTYPE html><html>Log in</html>", way = "set ci.sonar.url to \"\"";
        try (Fakes.Web web = new Fakes.Web()) {
            Ctx.cfg = Config.parse("stack: java-maven\nci:\n  sonar: {url: \"" + web.url + "\", projectKey: x}\n");
            web.answers(200, ok, none);
            String out = capture(() -> Ci.digest(jira, ofHead(), green, false));
            check("sonar: a passed gate is green: " + out, code == 0 && out.contains("RESULT: GREEN"));
            web.answers(200, "{\"projectStatus\":{\"status\":\"ERROR\",\"conditions\":[{\"status\":\"ERROR\",\"metricKey\":\"new_coverage\"}]}}", none);
            out = capture(() -> Ci.digest(jira, ofHead(), green, false));
            check("sonar: a failed gate is FAILED with every check passed: " + out, code == 1 && out.contains("RESULT: FAILED") && out.contains("- FAILED condition: new_coverage"));
            web.answers(200, "{\"projectStatus\":{\"status\":\"ERROR\",\"conditions\":[]}}", none);
            out = capture(() -> Ci.digest(jira, ofHead(), green, false));
            check("sonar: a failed gate that names no condition is FAILED: " + out, code == 1 && out.contains("RESULT: FAILED"));
            for (String[] bad : new String[][] {{"a login page", page, none}, {"a cut answer", ok.substring(0, 30), none}, {"an empty answer", "", none}, {"an answer without a gate", "{}", none}}) {
                web.answers(200, bad[1], bad[2]);
                out = capture(() -> Ci.digest(jira, ofHead(), green, true));
                check("sonar: " + bad[0] + " is not green, and names SonarQube and the way out: " + out, code == 2 && !out.contains("GREEN") && out.contains("(SonarQube: ") && out.contains("RESULT: NOT KNOWN - no check failed, but") && out.contains(way));
            }
            for (String[] list : new String[][] {{"a login page", "200", page}, {"a cut list", "200", "{\"issues\":["}, {"a 403", "403", "no"}}) {
                web.answers(200, ok, Integer.parseInt(list[1]), list[2]);
                out = capture(() -> Ci.digest(jira, ofHead(), green, false));
                check("sonar: a passed gate stays passed with " + list[0] + " for the issues, and the digest says so: " + out, code == 0 && out.contains("RESULT: GREEN") && out.contains("(SonarQube: "));
                web.answers(200, "{\"projectStatus\":{\"status\":\"ERROR\"}}", Integer.parseInt(list[1]), list[2]);
                out = capture(() -> Ci.digest(jira, ofHead(), green, false));
                check("sonar: a failed gate stays FAILED with " + list[0] + " for the issues: " + out, code == 1 && out.contains("RESULT: FAILED") && out.contains("(SonarQube: "));
            }
            web.answers(404, "", "");
            out = capture(() -> Ci.digest(jira, ofHead(), green, false));
            check("sonar: a 404 speaks of the pull request and the project key, not of Confluence: " + out, code == 2 && out.contains("(SonarQube: 404") && out.contains("ci.sonar.projectKey") && !out.contains("Confluence") && out.contains(way));
            for (String url : List.of("sonar.x.test", "localhost:9000/sonar")) {
                Ctx.cfg = Config.parse("stack: java-maven\nci:\n  sonar: {url: \"" + url + "\", projectKey: x}\n");
                out = capture(() -> Ci.digest(jira, ofHead(), green, false));
                check("sonar: ci.sonar.url without a scheme is not green, and is named: " + out, code == 2 && out.contains("(SonarQube: ") && out.contains("ci.sonar.url"));
            }
            check("sonar: a gate that is not known is no CI round", ciRounds().isEmpty());
            web.answers(200, page, page);
            Ctx.cfg = Config.parse("stack: java-maven\nci:\n  sonar: {url: \"" + web.url + "\", projectKey: x}\n");
            out = capture(() -> Ci.digest(jira, ofHead(), red, false));
            check("sonar: a failed check beside a login page keeps its result and its digest: " + out, code == 1 && out.contains("## Failed: build") && out.contains("compile error") && out.contains("(SonarQube: ") && out.contains("RESULT: FAILED"));
            for (String shipped : List.of("https://sonar.yourcompany.com", "https://sonar.yourcompany.com/")) {
                Ctx.cfg = Config.parse("stack: java-maven\nci:\n  sonar: {url: \"" + shipped + "\", projectKey: \"com.yourcompany:payments-service\"}\n");
                check("sonar: the address of the shipped example is no SonarQube: " + shipped, Ctx.cfg.sonarUrl().isEmpty());
            }
            Ctx.cfg = Config.parse("stack: java-maven\nci:\n  sonar: {url: \"https://sonar.yourcompany.community/x/\", projectKey: x}\n");
            check("sonar: an address that only looks like the example is one", Ctx.cfg.sonarUrl().equals("https://sonar.yourcompany.community/x"));
        } finally {
            Ctx.cfg = saved;
        }
    }

    // What stands in front of Jenkins may answer in its place: the check that failed is still in the digest.
    private static void jenkins(Path repo, Fakes.Tracker jira) throws IOException {
        Config saved = Ctx.cfg;
        write(repo, ".agent/local.env", "JENKINS_USER=dev\nJENKINS_TOKEN=x\n");
        Ctx.init(repo);
        boolean read = !Ctx.secret("JENKINS_TOKEN", "").isEmpty();
        Files.delete(repo.resolve(".agent/local.env"));
        String page = "<!DOCTYPE html><html>Log in</html>", log = "[Pipeline] { (Test)\n[ERROR] boom\n";
        try (Fakes.Web web = new Fakes.Web()) {
            Ctx.cfg = Config.parse("stack: java-maven\nci:\n  jenkins: {url: \"" + web.url + "\"}\n");
            List<Ci.Check> red = List.of(new Ci.Check("build", "fail", web.url + "/job/svc/5/display/redirect", "cannot be built"));
            for (String[] bad : new String[][] {{"a login page", page}, {"a cut answer", "{\"suites\":["}}) {
                web.answers(200, bad[1], log);
                String out = capture(() -> Ci.digest(jira, ofHead(), red, false));
                check("jenkins: " + bad[0] + " for the test report is named, and the failed check and its log stay: " + out, read && code == 1 && out.contains("## Failed: build") && out.contains("cannot be built")
                        && out.contains("(Jenkins test report: ci.jenkins.url") && out.contains("First failing stage: **Test**") && out.contains("RESULT: FAILED"));
            }
            for (String url : List.of(web.url.substring(7), "ftp://127.0.0.1")) {
                Ctx.cfg = Config.parse("stack: java-maven\nci:\n  jenkins: {url: \"" + url + "\"}\n");
                String link = url.startsWith("ftp") ? url + "/job/svc/5/" : red.get(0).link();
                String out = capture(() -> Ci.digest(jira, ofHead(), List.of(new Ci.Check("build", "fail", link, "cannot be built")), false));
                check("jenkins: an address that is no web address is named, and the failed check stays: " + out, code == 1 && out.contains("## Failed: build") && out.contains("ci.jenkins.url") && out.contains("RESULT: FAILED"));
            }
            String job = "https://jenkins.yourcompany.com/job/qe-holdout";
            Ctx.cfg = Config.parse("stack: java-maven\nci:\n  jenkins: {url: \"https://jenkins.yourcompany.com/\"}\n");
            check("jenkins: the address of the shipped example is no Jenkins, so no token goes there", Ctx.cfg.jenkinsUrl().isEmpty() && !Ci.trustedJenkins(job));
            Ctx.cfg = Config.parse("stack: java-maven\nci:\n  jenkins: {url: \"https://jenkins.yourcompany.community/\"}\n");
            check("jenkins: an address that only looks like the example is one", Ctx.cfg.jenkinsUrl().equals("https://jenkins.yourcompany.community") && Ci.trustedJenkins("https://jenkins.yourcompany.community/job/x/1/"));
        } finally {
            Ctx.init(repo);
            Ctx.cfg = saved;
        }
    }

    private static String review(Path repo, String task, String verdict, String sha, String body) throws IOException {
        return review(STORY, task, verdict, sha, body);
    }

    private static String review(String story, String task, String verdict, String sha, String body) throws IOException {
        Path report = Work.storyDir(story).resolve("inbox/review-" + (++reports) + ".md");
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
        return reviewCount(STORY, task);
    }

    private static int reviewCount(String story, String task) {
        return Work.list(Work.taskState(Work.state(story), task), "reviews").size();
    }

    private static String status(String story, String task) {
        return Json.str(Work.taskState(Work.state(story), task), "status");
    }

    private static Map<String, Object> lastReview(String task) {
        return lastReview(STORY, task);
    }

    private static Map<String, Object> lastReview(String story, String task) {
        List<Object> r = Work.list(Work.taskState(Work.state(story), task), "reviews");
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

    private static String capture(TestOutput.Command call) {
        TestOutput result = TestOutput.merged(call);
        code = result.code();
        return result.out();
    }

    private static String head(Path repo) {
        return Proc.run(repo, "git", "rev-parse", "HEAD").out().strip();
    }

    private static void commit(Path repo, String subject) {
        git(repo, "add", "-A", "--", ".", ":!.sdlc");
        commitStaged(repo, subject);
    }
}
