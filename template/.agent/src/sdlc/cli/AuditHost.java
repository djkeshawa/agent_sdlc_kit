package sdlc.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.util.SafeOut;
import sdlc.workflow.Ci;

/** What the git host says of the pull requests of a range, read with the person's own gh and nothing else. What it does not say stays unknown. */
final class AuditHost {
    private AuditHost() {}

    // unknown: why the host says nothing, or null; cut: why what it says may not be all, or null.
    record Found(String unknown, String cut, List<Pull> pulls) {}

    // commits: its own, as the host lists them; approvers: people other than the one who opened it and its authors, whose latest review
    // approves the head; reasons: why it has no such approval.
    record Pull(int number, String url, String opener, String head, Set<String> commits, List<String> approvers, List<String> reasons, List<String> passed,
            List<String> failed, List<String> pending) {}

    // says: the sentence of the verdict; uncovered: commits no approval by another person covers.
    record Approval(String says, List<String> why, List<String> uncovered) {}

    // the most pull requests asked for, and read; the most commits gh lists of one
    private static final int LISTED = 200, MOST = 20, COMMITS = 100;
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    static Found unknown(String why) {
        return new Found(why, null, List.of());
    }

    // branch: the branch the range ends at, whose open pull request counts also where the host's copy of it is ahead; or "".
    static Found read(Ci.Gh gh, Set<String> range, String branch) {
        try {
            List<Object> listed = Json.list(Json.parse(ask(gh, "pr", "list", "--state", "all", "--limit", "" + LISTED, "--json", "number,state,headRefName,headRefOid,mergeCommit")));
            List<String> numbers = listed.stream().filter(pr -> range.contains(Json.str(pr, "headRefOid")) || range.contains(Json.str(pr, "mergeCommit.oid"))
                    || !branch.isEmpty() && branch.equals(Json.str(pr, "headRefName")) && Json.str(pr, "state").equals("OPEN")).map(pr -> Json.str(pr, "number")).toList();
            if (numbers.size() > MOST) return unknown("the range holds " + numbers.size() + " pull requests; more than " + MOST + " are not read. Name a smaller range");
            String cut = listed.size() >= LISTED ? "only the newest " + LISTED + " pull requests were read" : null;
            List<Pull> out = new ArrayList<>();
            for (String number : numbers) {
                Object pr = Json.parse(ask(gh, "pr", "view", number, "--json", "number,url,author,headRefOid,mergeCommit,commits,reviews,statusCheckRollup"));
                if (Json.list(Json.at(pr, "commits")).size() >= COMMITS) cut = "the host lists only " + COMMITS + " commits of #" + number;
                out.add(pull(pr));
            }
            return new Found(null, cut, out);
        } catch (IllegalStateException | IllegalArgumentException e) {
            return unknown(SafeOut.abbreviate(AuditPage.visible(String.valueOf(e.getMessage()).strip().split("\n")[0]), 200));
        }
    }

    private static String ask(Ci.Gh gh, String... args) {
        Proc p = gh.run(args);
        if (p.code() == 127) throw new IllegalStateException("gh is not installed");
        if (!p.ok()) throw new IllegalStateException("gh " + args[0] + " " + args[1] + " failed: " + p.err().strip());
        return p.out();
    }

    private static Pull pull(Object pr) {
        String opener = Json.str(pr, "author.login"), head = Json.str(pr, "headRefOid");
        if (!SHA.matcher(head).matches() || opener.isEmpty()) throw new IllegalStateException("gh gave a pull request without its head or its author");
        Set<String> commits = new LinkedHashSet<>(List.of(head, Json.str(pr, "mergeCommit.oid"))), authors = new LinkedHashSet<>();
        authors.add(opener);
        for (Object c : Json.list(Json.at(pr, "commits"))) {
            commits.add(Json.str(c, "oid"));
            for (Object a : Json.list(Json.at(c, "authors"))) authors.add(Json.str(a, "login"));
        }
        // per reviewer the latest review that is not a comment
        Map<String, Object> latest = new LinkedHashMap<>();
        for (Object r : Json.list(Json.at(pr, "reviews"))) {
            if (!List.of("COMMENTED", "PENDING").contains(Json.str(r, "state"))) latest.put(Json.str(r, "author.login"), r);
        }
        List<String> approvers = new ArrayList<>(), reasons = new ArrayList<>(), changes = new ArrayList<>();
        latest.forEach((login, review) -> {
            String state = Json.str(review, "state"), at = Json.str(review, "commit.oid");
            if (state.equals("CHANGES_REQUESTED")) changes.add("@" + login);
            else if (!state.equals("APPROVED")) return;
            else if (login.isEmpty() || login.endsWith("[bot]")) reasons.add("a bot's approval does not count");
            else if (authors.contains(login)) reasons.add("@" + login + " approved their own work");
            else if (at.isEmpty()) reasons.add("the host does not say which commit @" + login + " approved");
            else if (!at.equals(head)) reasons.add("@" + login + " approved an earlier commit, and commits were pushed after");
            else approvers.add("@" + login);
        });
        if (!changes.isEmpty()) {
            reasons.add(String.join(", ", changes) + " asked for changes");
            approvers.clear();
        } else if (reasons.isEmpty() && approvers.isEmpty()) reasons.add("nobody has approved it");

        List<String> passed = new ArrayList<>(), failed = new ArrayList<>(), pending = new ArrayList<>();
        for (Object c : Json.list(Json.at(pr, "statusCheckRollup"))) {
            String name = Json.str(c, "name").isEmpty() ? Json.str(c, "context") : Json.str(c, "name"), status = Json.str(c, "status");
            String result = (Json.str(c, "conclusion").isEmpty() ? Json.str(c, "state") : Json.str(c, "conclusion")).toUpperCase(Locale.ROOT);
            if (!status.isEmpty() && !status.equals("COMPLETED") || result.equals("PENDING") || result.equals("EXPECTED")) pending.add(name);
            else if (result.equals("SUCCESS") || result.equals("NEUTRAL")) passed.add(name);
            else if (!result.equals("SKIPPED")) failed.add(name);
        }
        return new Pull(Integer.parseInt(Json.str(pr, "number")), Json.str(pr, "url"), opener, head, commits, approvers, reasons, passed, failed, pending);
    }

    static Approval approval(Found found, List<String> commits, List<String> bots) {
        if (found.unknown() != null) return new Approval("Approval not known: the git host was not read.", List.of(), List.of());
        if (commits.isEmpty()) return new Approval("Merge commits only: there is no change to approve.", List.of(), List.of());
        List<String> why = new ArrayList<>(), approved = new ArrayList<>();
        Set<String> covered = new LinkedHashSet<>();
        for (Pull p : found.pulls()) {
            List<String> people = p.approvers().stream().filter(a -> bots.stream().noneMatch(b -> a.equalsIgnoreCase("@" + b))).toList();
            if (people.isEmpty()) why.add("#" + p.number() + ": " + (p.reasons().isEmpty() ? "only a bot account approved it" : String.join("; ", p.reasons())));
            else {
                covered.addAll(p.commits());
                approved.add("#" + p.number() + " by " + String.join(", ", people) + " (opened by @" + p.opener() + ")");
            }
        }
        List<String> uncovered = commits.stream().filter(c -> !covered.contains(c)).toList();
        if (uncovered.isEmpty()) return new Approval("Approved by another person.", approved, uncovered);
        if (found.cut() != null) why.add(found.cut() + ", so there may be an approval that was not seen");
        else if (why.isEmpty()) why.add("no pull request found on the host lists " + (uncovered.size() == 1 ? "this commit" : "these commits"));
        List<String> all = new ArrayList<>(why);
        all.addAll(approved.stream().map(a -> "approved: " + a).toList());
        String says = uncovered.size() == commits.size() ? "No approval by another person found."
                : "Approval by another person found for " + (commits.size() - uncovered.size()) + " of " + commits.size() + " commits.";
        return new Approval(found.cut() != null ? "Approval of " + Audit.count(uncovered.size(), "commit", "commits") + " not known." : says, all, uncovered);
    }
}
