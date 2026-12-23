package sdlc.workflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Console;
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
    private static final Pattern FINDING = Pattern.compile("(?m)^\\s*[-*+]\\s*[*_`]*\\[(BLOCKING|ADVISORY)\\][*_`:\\s]*(.+)$");
    private static final Pattern CITES = Pattern.compile("(?i)cites\\s+([A-Za-z]+-?[0-9]*|[a-z][a-z -]+?)(?:\\s+-|\\s*$|,)");
    private static final Pattern LOCATION = Pattern.compile("(?<![\\w./\\\\-])([\\w./\\\\-]+\\.[A-Za-z]+(?::\\d+)?)");
    private static final Pattern REPRO = Pattern.compile("(?i)repro:\\s*\\S.*?->\\s*\\S"); // a command, an arrow, what it printed
    private static final Pattern CASE = Pattern.compile("(?m)^\\h*-\\h*(TS-[0-9]+)\\h+(PASS|FAIL|SKIPPED)\\b\\h*-?\\h*(.*)$");

    private Loops() {}

    // key: a task of the story in progress, or the story itself: then the one report is a round of every task that is started or approved.
    public static int recordReview(String key, Path report) throws IOException {
        String story = needStory();
        Map<String, Object> state = Work.state(story);
        List<Review> covered = covered(story, state, key);
        if (covered.isEmpty()) return refuse("no task of " + story + " is started or approved, so a review of the story covers nothing. Start a task first (java .agent/Sdlc.java task start <TASK>).");
        for (Review review : covered) {
            String stop = stopRefusal(story, review.key, review.history);
            if (!stop.isEmpty()) return Console.TERMINAL.fail(stop);
        }
        String text = Files.readString(report);
        String verdict = match(VERDICT, text);
        String commit = match(COMMIT, text);
        boolean approved = verdict.equals("APPROVE");
        if (!approved && !verdict.equals("CHANGES_REQUESTED")) return refuse("the report has no 'VERDICT: APPROVE' or 'VERDICT: CHANGES_REQUESTED' line");
        Mistakes log = new Mistakes(story);
        if (commit.isEmpty() || !log.head.startsWith(commit.toLowerCase(Locale.ROOT))) return refuse("REVIEWED_COMMIT (" + commit + ") is not the current HEAD (" + log.commit + "). Review the current commit.");
        int min = Ctx.cfg.num("loops.review.min", 1);
        String reviewed = commitId(commit);
        if (reviewed.isEmpty()) reviewed = log.head; // a short sha that became ambiguous: the check above showed it is HEAD's
        for (Review review : covered) {
            if (review.history.isEmpty()) continue;
            Map<String, Object> previous = Gates.last(review.history);
            // One round on the commit approved in the round before it is the confirmation round that loops.review.min asks for.
            boolean confirmation = "APPROVE".equals(previous.get("verdict")) && review.history.size() < min;
            // Nor is one that reads a page newer than the round before it: the change may be right for it as it is.
            if (sameCommit(previous, reviewed) && !confirmation && DesignPage.changedAfter(state, previous) == null) {
                return refuse("REVIEWED_COMMIT (" + commit + ") is the same commit as review round " + review.history.size() + " of " + review.key + " (" + previous.get("commit")
                        + "). A new round reviews a new commit: commit the fix first, then review again. If a person decided the finding and no code changes,"
                        + " the commit is their decision, one line in " + decisions(story) + ". This report did not use up a round.");
            }
        }
        List<String> dirty = Git.dirtyFiles().stream().filter(f -> !f.startsWith(".sdlc/")).map(sdlc.util.SafeOut::oneLine).toList();
        if (!dirty.isEmpty()) return refuse("the working tree has uncommitted changes " + dirty + ". A review covers committed code only (and the reviewer never edits code).");
        List<String> blocking = FINDING.matcher(text).results().filter(f -> f.group(1).equals("BLOCKING")).map(f -> f.group(2).trim()).toList();
        int found = Findings.count(blocking);
        if (approved && !blocking.isEmpty()) return refuse("APPROVE with " + found + " BLOCKING finding(s) is contradictory");
        List<String> unproven = blocking.stream().filter(b -> !REPRO.matcher(b).find()).map(sdlc.util.SafeOut::oneLine).toList();
        if (!unproven.isEmpty()) {
            return refuse("a finding blocks only when it was reproduced, and these BLOCKING findings name no reproduction: " + String.join("; ", unproven)
                    + ". Add `repro: <command> -> <what it printed>` to each, or mark it ADVISORY.");
        }
        List<String> uncited = citing(blocking, Findings.Citation.NONE);
        if (!uncited.isEmpty()) {
            return refuse("a finding blocks only when it cites an acceptance criterion, a test scenario (TS-..) or a defect class (correctness, security, data loss, regression, performance)."
                    + " A rule about design or style alone is advice. These BLOCKING findings cite none of them: " + String.join("; ", uncited)
                    + ". Add what is broken on the finding's own line, for example `cites TS-02` or `cites correctness, JV-07`, or mark it ADVISORY. This report did not use up a round.");
        }
        String sha = Digests.sha256(text);
        int last = 0, fewest = Integer.MAX_VALUE;
        for (Review review : covered) {
            last = Math.max(last, review.history.size() + 1);
            fewest = Math.min(fewest, review.history.size() + 1);
            if (sha.equals(Gates.last(review.history).get("sha256"))) {
                return refuse("the report is identical to round " + review.history.size() + " of " + review.key + ". Each round is a fresh review by the reviewer.");
            }
        }
        String filed = file(story, key + "-review-" + last + ".md", text);
        String at = Instant.now().toString();
        List<String> rounds = new ArrayList<>();
        for (Review review : covered) {
            int round = review.history.size() + 1;
            review.history.add(Store.map("round", round, "commit", log.commit, "commitId", log.head, "verdict", verdict, "blocking", found,
                    "findings", blocking.stream().flatMap(b -> Findings.keys(b).stream()).distinct().toList(), "sameClass", blocking.stream().anyMatch(Findings::sameClass), "file", filed,
                    "sha256", sha, "at", at));
            rounds.add(review.key + " (round " + round + ")");
            review.task.put("status", approved ? "approved" : "started");
        }
        boolean ofStory = key.equals(story);
        for (String b : blocking) log.found(key, "review", last, cites(b), location(b), b);
        int fixed = approved ? log.reviewed(covered.stream().map(Review::key).toList(), ofStory) : 0;
        Work.save(story, state);
        String what = ofStory ? "the review of " + story + " as a round of " + String.join(", ", rounds) : "review round " + last + " of " + key;
        System.out.println("Recorded " + what + ": " + verdict + " (" + found + " blocking finding(s)" + (fixed > 0 ? ", " + fixed + " earlier mistake(s) marked fixed" : "") + ").");
        List<String> unclear = citing(blocking, Findings.Citation.UNCLEAR);
        if (!unclear.isEmpty()) System.out.println("WARNING: recorded, but it is unclear what these BLOCKING findings cite: " + String.join("; ", unclear)
                + ". Next time write `cites <criterion, TS-.. or defect class>`.");
        if (approved && fewest < min) System.out.println("Minimum is " + min + " rounds: run a confirmation round (check the change again, then review again).");
        else if (!approved) {
            Review stopped = covered.stream().filter(r -> !stop(story, r.history).isEmpty()).findFirst().orElse(null);
            System.out.println(stopped == null ? "The blocking findings go to the one who wrote the change (implementer or author), then review again. Rounds left: " + (Ctx.cfg.num("loops.review.max", 3) - last) + "."
                    : "STOP: " + stopped.key + " " + stop(story, stopped.history) + " Fix nothing more: hand over to the human.");
        }
        return 0;
    }

    /**
     * Why the review loop of a task stops and a person says what comes next; empty while it may go on. The recorded rounds decide it, not an
     * agent: all rounds are used, or the loop makes no progress. A stop approves nothing: the pull request gate still asks for an approving review.
     */
    static String stop(String story, List<Object> rounds) {
        if (rounds.isEmpty() || Gates.lastApproved(rounds)) return "";
        int max = Ctx.cfg.num("loops.review.max", 3);
        if (rounds.size() >= max) return "cannot go on: " + rounds.size() + " review round(s) recorded, loops.review.max is " + max
                + ". Only a person can go on: raise loops.review.max in .agent/sdlc.yml, or finish the work and open the pull request.";
        String why = noProgress(rounds);
        if (why.isEmpty() || decided(story, Gates.last(rounds))) return "";
        return "cannot go on: " + why + ". Show a person the findings and ask what to do. Commit their answer as one new line in " + decisions(story)
                + ", not starting with # (that is a heading): it allows one more round.";
    }

    static String stopRefusal(String story, String task, List<Object> rounds) {
        String stop = stop(story, rounds);
        return stop.isEmpty() ? "" : "REFUSED: " + task + " " + stop + " Hand over to the human (java .agent/Sdlc.java retro " + story + ").";
    }

    // An approval ends a loop: the rounds before it are not compared with those after it. Only the reviewer's own mark reaches back further.
    private static String noProgress(List<Object> rounds) {
        int now = rounds.size();
        Map<String, Object> last = Gates.last(rounds);
        if (Boolean.TRUE.equals(last.get("sameClass"))) return "round " + now + " marks a finding SAME CLASS AS one of an earlier round";
        List<String> found = Work.strings(last.get("findings"));
        for (int round = now - 1; round > 0; round--) {
            Map<String, Object> earlier = Json.obj(rounds.get(round - 1));
            if ("APPROVE".equals(earlier.get("verdict"))) break;
            for (String key : Work.strings(earlier.get("findings"))) {
                if (found.contains(key)) return "the blocking finding of round " + round + " in " + key.replace(" ", " (") + ") is back in round " + now;
            }
            if (round == now - 1 && earlier.get("blocking") instanceof Number before && last.get("blocking") instanceof Number after && after.intValue() >= before.intValue())
                return "the number of blocking findings does not fall (round " + round + ": " + before.intValue() + ", round " + now + ": " + after.intValue() + ")";
        }
        return "";
    }

    private static String decisions(String story) {
        return "docs/agent/review-decisions/" + story + ".md";
    }

    // A person decided: the story's decisions hold a line that they did not hold at the reviewed commit. Moved lines, other white space,
    // headings, comments and lines without a letter or digit decide nothing. No tool can check whose words they are: a tech lead reads them in the pull request.
    private static boolean decided(String story, Map<String, Object> round) {
        String id = Json.str(round, "commitId"), seen = commitId(id.isEmpty() ? Json.str(round, "commit") : id);
        if (seen.isEmpty()) return false;
        return !decisionLines(story, seen).containsAll(decisionLines(story, "HEAD"));
    }

    private static List<String> decisionLines(String story, String commit) {
        Proc file = Proc.run(Ctx.root, "git", "cat-file", "blob", commit + ":./" + decisions(story));
        return !file.ok() ? List.of() : file.out().replaceAll("(?s)<!--.*?(?:-->|\\z)", " ").lines().map(line -> line.replaceAll("[\\s\\h]+", " ").strip())
                .filter(line -> !line.startsWith("#") && line.codePoints().anyMatch(Character::isLetterOrDigit)).toList();
    }

    private static List<String> citing(List<String> findings, Findings.Citation how) {
        return findings.stream().filter(f -> Findings.citation(f) == how).map(sdlc.util.SafeOut::oneLine).toList();
    }

    private record Review(String key, Map<String, Object> task, List<Object> history) {}

    // One task by key, or all the story's started and approved tasks in recording order.
    private static List<Review> covered(String story, Map<String, Object> state, String key) {
        var tasks = Work.tasks(state);
        boolean all = key.equals(story);
        if (!all && !tasks.containsKey(key)) throw new UsageException(key + " is not a task of " + story + " (java .agent/Sdlc.java status)");
        List<Review> out = new ArrayList<>();
        for (String id : all ? tasks.keySet() : List.of(key)) {
            if (all && !List.of("started", "approved").contains(Work.str(Json.obj(tasks.get(id)).get("status")))) continue;
            var task = Work.taskState(state, id);
            out.add(new Review(id, task, Work.list(task, "reviews")));
        }
        return out;
    }

    public static int recordQa(String story, Path report) throws IOException {
        if (story.isBlank()) story = needStory();
        Map<String, Object> state = Work.state(story);
        List<Object> qa = Work.list(state, "qa");
        int max = Ctx.cfg.num("loops.qa.max", 3);
        long failed = qa.stream().filter(r -> "FAIL".equals(Json.obj(r).get("verdict"))).count();
        if (failed >= max) return Console.TERMINAL.fail("REFUSED: the QA loop used all " + max + " failed rounds. Hand over to the human.");
        String text = Files.readString(report);
        String verdict = match(VERDICT, text);
        if (!verdict.equals("PASS") && !verdict.equals("FAIL")) return refuse("the report has no 'VERDICT: PASS' or 'VERDICT: FAIL' line");
        if (Git.dirtyFiles().stream().anyMatch(x -> !x.startsWith(".sdlc/"))) return refuse("commit the QA tests first; QA is recorded for a commit");
        Mistakes log = new Mistakes(story);
        // Only failed rounds count against loops.qa.max, so a failed round on the commit of the round before it is the duplicate that would use one up.
        if (verdict.equals("FAIL") && sameCommit(Gates.last(qa), log.head)) {
            return refuse("QA round " + qa.size() + " was already recorded for this commit (" + log.commit + "). A failed round is for a new commit: commit the fix first, then run QA again. This report did not use up a round.");
        }
        int round = qa.size() + 1;
        Map<String, Boolean> confirmed = new LinkedHashMap<>();
        int fails = 0, passes = 0, skipped = 0;
        Matcher c = CASE.matcher(text);
        while (c.find()) {
            String id = c.group(1);
            // A duplicate line cannot establish a single result, even if the last one says PASS.
            confirmed.merge(id, c.group(2).equals("PASS") && !c.group(3).isBlank(), (first, second) -> false);
            switch (c.group(2)) {
                case "FAIL" -> {
                    if (verdict.equals("PASS")) return refuse("VERDICT: PASS with failing cases is contradictory");
                    fails++;
                    log.found("", "qa", round, id, "", id + " " + c.group(3).trim());
                }
                case "PASS" -> passes++;
                default -> skipped++;
            }
        }
        String filed = file(story, "qa-" + round + ".md", text);
        if (VERDICT.matcher(text).results().skip(1).findAny().isPresent()) confirmed.clear();
        else confirmed.values().removeIf(v -> !v);
        var result = Store.map("round", round, "commit", log.commit, "commitId", log.head, "verdict", verdict, "pass", passes, "fail", fails,
                "skipped", skipped, "confirmed", List.copyOf(confirmed.keySet()), "file", filed, "at", Instant.now().toString());
        qa.add(result);
        String warning = Gates.qaWarning(state, result);
        if (verdict.equals("PASS") && warning.isEmpty()) log.fixAll(List.of("qa"));
        Work.save(story, state);
        if (!warning.isEmpty()) System.out.println(warning);
        return Console.TERMINAL.done("Recorded QA round " + round + ": " + verdict + (passes + fails + skipped > 0 ? " (" + passes + " pass, " + fails + " fail, " + skipped + " skipped)."
                : ", but no scenario line was read, so no pass or fail count: write one line per scenario, `- TS-05 PASS - <command> - <key output>` (a table is not read)."));
    }

    private static String file(String story, String name, String text) {
        Path p = Work.storyDir(story).resolve("rounds").resolve(name);
        Store.writeText(p, text);
        return Ctx.rel(p);
    }

    // The full id of the commit a short or long sha names; empty when git does not know it as one commit.
    static String commitId(String sha) {
        if (sha == null || !sha.matches("[0-9a-fA-F]{4,40}")) return "";
        return Git.commitId(sha).toLowerCase(Locale.ROOT);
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
        return Console.TERMINAL.fail("NOT RECORDED: " + why);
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
        return match(CITES, finding);
    }

    public static String location(String finding) {
        return match(LOCATION, finding);
    }
}
