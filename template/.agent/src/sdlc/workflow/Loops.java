package sdlc.workflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.util.Digests;
import sdlc.util.Json;
import sdlc.util.Proc;

public final class Loops {
    private static final Pattern VERDICT = Pattern.compile("(?m)^\\s*VERDICT:\\s*([A-Z_]+)");
    private static final Pattern COMMIT = Pattern.compile("(?m)^\\s*REVIEWED_COMMIT:\\s*([0-9a-fA-F]{7,40})");
    private static final Pattern FINDING = Pattern.compile("(?m)^\\s*-\\s*\\[(BLOCKING|ADVISORY)\\]\\s*(.+)$");
    private static final Pattern CITES = Pattern.compile("(?i)cites\\s+([A-Za-z]+-?[0-9]*|[a-z][a-z -]+?)(?:\\s+-|\\s*$|,)");
    private static final Pattern LOCATION = Pattern.compile("([\\w./\\\\-]+\\.[A-Za-z]+(?::\\d+)?)");
    private static final Pattern REPRO = Pattern.compile("(?i)repro:\\s*\\S.*?->\\s*\\S"); // a command, an arrow, what it printed
    private static final Pattern CASE = Pattern.compile("(?m)^\\s*-\\s*(TS-[0-9]+)\\s+(PASS|FAIL|SKIPPED)\\b\\s*-?\\s*(.*)$");

    private Loops() {}

    // key: a task of the story in progress, or the story itself: then the one report is a round of every task that is started or approved.
    public static int recordReview(String key, Path report) throws IOException {
        String story = needStory();
        Map<String, Object> state = Work.state(story);
        List<String> covered = covered(story, state, key);
        if (covered.isEmpty()) return refuse("no task of " + story + " is started or approved, so a review of the story covers nothing. Start a task first (java .agent/Sdlc.java task start <TASK>).");
        int max = Ctx.cfg.num("loops.review.max", 5);
        for (String task : covered) {
            List<Object> reviews = reviews(state, task);
            if (reviews.size() >= max && !lastApproved(reviews)) {
                System.err.println("REFUSED: " + task + " already used all " + max + " review rounds. Hand over to the human (java .agent/Sdlc.java retro " + story + ").");
                return 1;
            }
        }
        String text = Files.readString(report);
        String verdict = match(VERDICT, text);
        String commit = match(COMMIT, text);
        if (!verdict.equals("APPROVE") && !verdict.equals("CHANGES_REQUESTED")) return refuse("the report has no 'VERDICT: APPROVE' or 'VERDICT: CHANGES_REQUESTED' line");
        String head = Git.head();
        if (commit.isEmpty() || !head.startsWith(commit.toLowerCase(Locale.ROOT))) return refuse("REVIEWED_COMMIT (" + commit + ") is not the current HEAD (" + Git.shortHead() + "). Review the current commit.");
        int min = Ctx.cfg.num("loops.review.min", 1);
        String reviewed = commitId(commit);
        if (reviewed.isEmpty()) reviewed = head; // a short sha that became ambiguous: the check above showed it is HEAD's
        for (String task : covered) {
            List<Object> reviews = reviews(state, task);
            if (reviews.isEmpty()) continue;
            Map<String, Object> previous = Json.obj(reviews.get(reviews.size() - 1));
            // One round on the commit approved in the round before it is the confirmation round that loops.review.min asks for.
            boolean confirmation = "APPROVE".equals(previous.get("verdict")) && reviews.size() < min;
            if (sameCommit(previous, reviewed) && !confirmation) {
                return refuse("REVIEWED_COMMIT (" + commit + ") is the same commit as review round " + reviews.size() + " of " + task + " (" + previous.get("commit")
                        + "). A new round reviews a new commit: commit the fix first, then review again. If a person decided the finding and no code changes,"
                        + " the commit is their decision, one line in docs/agent/review-decisions/" + story + ".md. This report did not use up a round.");
            }
        }
        List<String> dirty = Git.dirtyFiles().stream().filter(f -> !f.startsWith(".sdlc/")).map(sdlc.util.SafeOut::oneLine).toList();
        if (!dirty.isEmpty()) return refuse("the working tree has uncommitted changes " + dirty + ". A review covers committed code only (and the reviewer never edits code).");
        List<String> blocking = new ArrayList<>();
        Matcher f = FINDING.matcher(text);
        while (f.find()) if (f.group(1).equals("BLOCKING")) blocking.add(f.group(2).trim());
        if (verdict.equals("APPROVE") && !blocking.isEmpty()) return refuse("APPROVE with " + blocking.size() + " BLOCKING finding(s) is contradictory");
        List<String> unproven = blocking.stream().filter(b -> !REPRO.matcher(b).find()).map(sdlc.util.SafeOut::oneLine).toList();
        if (!unproven.isEmpty()) {
            return refuse("a finding blocks only when it was reproduced, and these BLOCKING findings name no reproduction: " + String.join("; ", unproven)
                    + ". Add `repro: <command> -> <what it printed>` to each, or mark it ADVISORY.");
        }
        String sha = Digests.sha256(text);
        for (String task : covered) {
            List<Object> reviews = reviews(state, task);
            if (!reviews.isEmpty() && sha.equals(Json.obj(reviews.get(reviews.size() - 1)).get("sha256"))) {
                return refuse("the report is identical to round " + reviews.size() + " of " + task + ". Each round is a fresh review by the reviewer.");
            }
        }
        int last = 0;
        for (String task : covered) last = Math.max(last, reviews(state, task).size() + 1);
        Path filed = file(story, key + "-review-" + last + ".md", text);
        String at = Instant.now().toString();
        List<String> rounds = new ArrayList<>();
        int fixed = 0, fewest = Integer.MAX_VALUE;
        for (String task : covered) {
            Map<String, Object> t = Work.taskState(state, task);
            List<Object> reviews = Work.list(t, "reviews");
            int round = reviews.size() + 1;
            reviews.add(Store.map("round", round, "commit", Git.shortHead(), "commitId", head, "verdict", verdict, "blocking", blocking.size(), "file", Ctx.rel(filed),
                    "sha256", sha, "at", at));
            rounds.add(task + " (round " + round + ")");
            fewest = Math.min(fewest, round);
            t.put("status", verdict.equals("APPROVE") ? "approved" : "started");
            if (verdict.equals("APPROVE")) fixed += Mistakes.fixAll(story, task, List.of("review", "qa", "ci", "sonar"));
        }
        boolean ofStory = key.equals(story);
        for (String b : blocking) Mistakes.found(story, key, "review", last, cites(b), location(b), b);
        if (ofStory && verdict.equals("APPROVE")) fixed += Mistakes.fixAll(story, story, List.of("review"));
        Work.save(story, state);
        String what = ofStory ? "the review of " + story + " as a round of " + String.join(", ", rounds) : "review round " + last + " of " + key;
        System.out.println("Recorded " + what + ": " + verdict + " (" + blocking.size() + " blocking finding(s)" + (fixed > 0 ? ", " + fixed + " earlier mistake(s) marked fixed" : "") + ").");
        if (verdict.equals("APPROVE") && fewest < min) System.out.println("Minimum is " + min + " rounds: run a confirmation round (implementer re-checks, then review again).");
        else if (!verdict.equals("APPROVE")) System.out.println(last >= max ? "That was the last allowed round: hand over to the human." : blocking.stream().anyMatch(b -> b.contains("SAME CLASS AS round"))
                ? "A finding is of the same class as an earlier round's: start no implementer run, stop and ask a person. Rounds left: " + (max - last) + "."
                : "Send the blocking findings to the implementer. Rounds left: " + (max - last) + ".");
        return 0;
    }

    // The tasks a review is a round of: the task named, or for the story's key every task of it that is started or approved.
    private static List<String> covered(String story, Map<String, Object> state, String key) {
        if (!key.equals(story)) {
            if (!Work.tasks(state).containsKey(key)) throw new UsageException(key + " is not a task of " + story + " (java .agent/Sdlc.java status)");
            return List.of(key);
        }
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : Work.tasks(state).entrySet()) {
            if (List.of("started", "approved").contains(Work.str(Json.obj(e.getValue()).get("status")))) out.add(e.getKey());
        }
        return out;
    }

    private static List<Object> reviews(Map<String, Object> state, String task) {
        return Work.list(Work.taskState(state, task), "reviews");
    }

    private static boolean lastApproved(List<Object> reviews) {
        return !reviews.isEmpty() && "APPROVE".equals(Json.obj(reviews.get(reviews.size() - 1)).get("verdict"));
    }

    public static int recordQa(String story, Path report) throws IOException {
        if (story.isBlank()) story = needStory();
        Map<String, Object> state = Work.state(story);
        List<Object> qa = Work.list(state, "qa");
        int max = Ctx.cfg.num("loops.qa.max", 3);
        long failed = qa.stream().filter(r -> "FAIL".equals(Json.obj(r).get("verdict"))).count();
        if (failed >= max) {
            System.err.println("REFUSED: the QA loop used all " + max + " failed rounds. Hand over to the human.");
            return 1;
        }
        String text = Files.readString(report);
        String verdict = match(VERDICT, text);
        if (!verdict.equals("PASS") && !verdict.equals("FAIL")) return refuse("the report has no 'VERDICT: PASS' or 'VERDICT: FAIL' line");
        if (!Git.dirtyFiles().stream().filter(x -> !x.startsWith(".sdlc/")).toList().isEmpty()) return refuse("commit the QA tests first; QA is recorded for a commit");
        String head = Git.head();
        // Only failed rounds count against loops.qa.max, so a failed round on the commit of the round before it is the duplicate that would use one up.
        if (verdict.equals("FAIL") && !qa.isEmpty() && sameCommit(Json.obj(qa.get(qa.size() - 1)), head)) {
            return refuse("QA round " + qa.size() + " was already recorded for this commit (" + Git.shortHead() + "). A failed round is for a new commit: commit the fix first, then run QA again. This report did not use up a round.");
        }
        int round = qa.size() + 1;
        Matcher c = CASE.matcher(text);
        int fails = 0, passes = 0, skipped = 0;
        while (c.find()) {
            switch (c.group(2)) {
                case "FAIL" -> {
                    fails++;
                    Mistakes.found(story, "", "qa", round, c.group(1), "", c.group(1) + " " + c.group(3).trim());
                }
                case "PASS" -> passes++;
                default -> skipped++;
            }
        }
        if (verdict.equals("PASS") && fails > 0) return refuse("VERDICT: PASS with failing cases is contradictory");
        Path filed = file(story, "qa-" + round + ".md", text);
        qa.add(Store.map("round", round, "commit", Git.shortHead(), "commitId", head, "verdict", verdict, "pass", passes, "fail", fails, "skipped", skipped, "file", Ctx.rel(filed), "at", Instant.now().toString()));
        if (verdict.equals("PASS")) Mistakes.fixAll(story, null, List.of("qa"));
        Work.save(story, state);
        System.out.println("Recorded QA round " + round + ": " + verdict + (passes + fails + skipped > 0 ? " (" + passes + " pass, " + fails + " fail, " + skipped + " skipped)."
                : ", but no scenario line was read, so no pass or fail count: write one line per scenario, `- TS-05 PASS - <command> - <key output>` (a table is not read)."));
        return 0;
    }

    private static Path file(String story, String name, String text) {
        Path p = Work.storyDir(story).resolve("rounds").resolve(name);
        Store.writeText(p, text);
        return p;
    }

    // The full id of the commit a short or long sha names; empty when git does not know it as one commit.
    static String commitId(String sha) {
        if (sha == null || !sha.matches("[0-9a-fA-F]{4,40}")) return "";
        Proc p = Proc.run(Ctx.root, "git", "rev-parse", "--verify", "-q", sha + "^{commit}");
        return p.ok() ? p.out().trim().toLowerCase(Locale.ROOT) : "";
    }

    // Whether a recorded round was for the commit with this full id. Rounds recorded before commitId was kept have only
    // a short sha: it is resolved, and when git cannot resolve it (it became ambiguous) a short sha the id starts with counts as the same.
    static boolean sameCommit(Map<String, Object> round, String fullId) {
        if (fullId.isEmpty()) return false;
        String id = Json.str(round, "commitId");
        if (!id.isEmpty()) return id.equalsIgnoreCase(fullId);
        String recorded = Json.str(round, "commit").toLowerCase(Locale.ROOT);
        if (recorded.isEmpty()) return false;
        String resolved = commitId(recorded);
        return resolved.isEmpty() ? fullId.startsWith(recorded) : resolved.equals(fullId);
    }

    private static int refuse(String why) {
        System.err.println("NOT RECORDED: " + why);
        return 1;
    }

    static String needStory() {
        String s = Work.currentStory();
        if (s.isEmpty()) throw new UsageException("no story in progress (java .agent/Sdlc.java task start <TASK>)");
        return s;
    }

    private static String match(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1).trim() : "";
    }

    public static String cites(String finding) {
        Matcher m = CITES.matcher(finding);
        return m.find() ? m.group(1).trim() : "";
    }

    public static String location(String finding) {
        Matcher m = LOCATION.matcher(finding);
        return m.find() ? m.group(1) : "";
    }
}
