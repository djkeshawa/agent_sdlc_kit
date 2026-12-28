package sdlc.cli;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.workflow.Ci;

/**
 * What GitHub shows of the pull requests of a range, read with the person's own gh: it only reads. A comfort needs proof: whatever GitHub
 * does not show, or an answer of an unknown shape, is "not known", never an approval and never the lack of one.
 */
final class AuditHost {
    private AuditHost() {}

    // unknown: why the host says nothing, or null; cut: why some commits may have a pull request that was not read, or null.
    record Found(String unknown, String cut, List<Pull> pulls) {}

    // commits: every commit GitHub shows in it; approvers: "@ann (member)", not an author, whose latest review approves the head; reasons:
    // why it has no approval; unsure: what GitHub does not show, so an approval cannot be judged; changes: who asks for changes.
    record Pull(int number, boolean open, boolean closed, String head, Set<String> commits, List<String> approvers, List<String> reasons,
            List<String> unsure, List<String> changes, List<Check> checks) {}

    // word: the check's own result: passed, neutral, skipped, cancelled, failed, not finished, ...
    record Check(String name, String word) {
        boolean fine() {
            return word.equals("passed") || word.equals("neutral") || word.equals("skipped");
        }
    }

    // says: the sentence of the verdict; why: what stands against it; approved: what was approved, by whom; none: commits GitHub shows no
    // approval of; unsure: commits of which it shows neither an approval nor that there is none.
    record Approval(String says, List<String> why, List<String> approved, List<String> none, List<String> unsure) {}

    // the most pull requests listed and read, and commits looked up; each also the most GitHub gives in one answer
    private static final int LISTED = 200, MOST = 20, LOOKED_UP = 100;
    // the reason that belongs only to commits of which nothing is known
    static final String NOWHERE = "no pull request was found for ";
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Set<String> ROLES = Set.of("OWNER", "MEMBER", "COLLABORATOR");
    private static final String ODD = "gh gave an answer this command cannot read";
    private static final String FIELDS = "{number state headRefOid mergeCommit{oid} author{login} "
            + "commits(first:100){totalCount nodes{commit{oid authors(first:10){nodes{email user{login}}}}}} "
            + "reviews(last:100){totalCount nodes{state authorAssociation author{__typename login} commit{oid}}} "
            + "tip:commits(last:1){nodes{commit{statusCheckRollup{contexts(first:100){totalCount nodes{...on CheckRun{name status conclusion startedAt "
            + "checkSuite{workflowRun{workflow{name}}}} ...on StatusContext{context state createdAt}}}}}}}}";

    static Found unknown(String why) {
        return new Found(why, null, List.of());
    }

    // range: the commit ids, newest first. A pull request counts by a commit of the range only, never by the name of a branch.
    static Found read(Ci.Gh gh, List<String> range, List<String> bots) {
        try {
            if (!(answer(gh, "pr", "list", "--state", "all", "--limit", "" + LISTED, "--json", "number,headRefOid,mergeCommit") instanceof List<?> listed)) {
                return unknown(ODD);
            }
            Set<Integer> numbers = new TreeSet<>(java.util.Collections.reverseOrder());
            Set<String> ids = new HashSet<>(range);
            for (Object pr : listed) {
                if (ids.contains(Json.str(pr, "headRefOid")) || ids.contains(Json.str(pr, "mergeCommit.oid"))) numbers.add(Integer.parseInt(Json.str(pr, "number")));
            }
            // by commit too: a squash or rebase makes new commits, and another open pull request may hold the same ones
            Map<String, List<Integer>> holding = lookUp(gh, range.subList(0, Math.min(LOOKED_UP, range.size())));
            holding.values().forEach(numbers::addAll);
            List<Integer> newest = numbers.stream().limit(MOST).toList();
            List<Pull> pulls = newest.isEmpty() ? List.of() : pulls(gh, newest, holding, bots);
            Set<String> shown = new HashSet<>();
            pulls.forEach(p -> shown.addAll(p.commits()));
            String cut = numbers.size() > MOST ? "only the newest " + MOST + " of " + numbers.size() + " pull requests were read" : null;
            // within the commits looked up, the length of the list does not matter
            if (cut == null && range.size() > LOOKED_UP && !shown.containsAll(range)) cut = "only the newest " + LOOKED_UP + " commits were looked up on GitHub";
            return new Found(null, cut, pulls);
        } catch (IllegalStateException e) {
            return unknown(e.getMessage());
        } catch (RuntimeException e) {
            return unknown(ODD);
        }
    }

    // Never gh's own words: only the kind of the failure.
    private static Object answer(Ci.Gh gh, String... args) {
        Proc p = gh.run(args);
        if (p.ok()) return Json.parse(p.out());
        String e = p.err().toLowerCase(Locale.ROOT);
        throw new IllegalStateException(p.code() == 127 ? "gh is not installed" : p.code() == 124 ? "gh did not answer in time"
                : e.contains("known github host") || e.contains("no git remotes") ? "no remote of this repository is on GitHub"
                : e.contains("unknown json field") || e.contains("unknown flag") ? "this gh is too old"
                : e.contains("rate limit") ? "GitHub takes no more requests for now"
                : e.contains("auth login") || e.contains("401") || e.contains("credentials") ? "gh is not signed in"
                : e.contains("connecting") || e.contains("dial tcp") || e.contains("resolve host") ? "GitHub was not reached"
                : "gh ended with code " + p.code());
    }

    // No " in the query: Windows would lose it on the way to gh. {owner} and {repo} are filled in by gh.
    private static Object graphql(Ci.Gh gh, String variables, String fields, List<String> more) {
        List<String> args = new ArrayList<>(List.of("api", "graphql", "-F", "owner={owner}", "-F", "name={repo}", "-f",
                "query=query($owner:String!,$name:String!" + variables + "){repository(owner:$owner,name:$name){nameWithOwner" + fields + "}}"));
        args.addAll(more);
        Object answer = answer(gh, args.toArray(String[]::new));
        Object repository = Json.at(answer, "data.repository");
        if (Json.str(repository, "nameWithOwner").isEmpty() || Json.at(answer, "errors") != null) throw new IllegalStateException(ODD);
        return repository;
    }

    // Which pull requests of this repository GitHub links to each commit; a commit it does not have is in none.
    private static Map<String, List<Integer>> lookUp(Ci.Gh gh, List<String> commits) {
        StringBuilder variables = new StringBuilder(), fields = new StringBuilder();
        List<String> values = new ArrayList<>();
        for (int i = 0; i < commits.size(); i++) {
            variables.append(",$c").append(i).append(":GitObjectID!");
            fields.append(" c").append(i).append(":object(oid:$c").append(i).append("){...on Commit{associatedPullRequests(first:10){nodes{number baseRepository{nameWithOwner}}}}}");
            values.add("-f");
            values.add("c" + i + "=" + commits.get(i));
        }
        Object repository = graphql(gh, variables.toString(), fields.toString(), values);
        Map<String, List<Integer>> out = new LinkedHashMap<>();
        for (int i = 0; i < commits.size(); i++) {
            for (Object pr : Json.list(Json.at(repository, "c" + i + ".associatedPullRequests.nodes"))) {
                if (Json.str(pr, "baseRepository.nameWithOwner").equals(Json.str(repository, "nameWithOwner"))) {
                    out.computeIfAbsent(commits.get(i), c -> new ArrayList<>()).add(Integer.parseInt(Json.str(pr, "number")));
                }
            }
        }
        return out;
    }

    private static List<Pull> pulls(Ci.Gh gh, List<Integer> numbers, Map<String, List<Integer>> holding, List<String> bots) {
        StringBuilder fields = new StringBuilder();
        for (int n : numbers) fields.append(" p").append(n).append(":pullRequest(number:").append(n).append(')').append(FIELDS);
        Object repository = graphql(gh, "", fields.toString(), List.of());
        List<Pull> out = new ArrayList<>();
        for (int n : numbers) {
            Pull pull = pull(Json.at(repository, "p" + n), bots);
            holding.forEach((commit, in) -> {
                if (in.contains(n)) pull.commits().add(commit);
            });
            out.add(pull);
        }
        return out;
    }

    private static Pull pull(Object pr, List<String> bots) {
        String head = Json.str(pr, "headRefOid"), state = Json.str(pr, "state"), opener = Json.str(pr, "author.login");
        List<Object> nodes = Json.list(Json.at(pr, "commits.nodes"));
        if (!SHA.matcher(head).matches() || nodes.isEmpty() || !(Json.at(pr, "reviews.nodes") instanceof List<?>)) throw new IllegalStateException(ODD);
        Set<String> commits = new LinkedHashSet<>(List.of(head, Json.str(pr, "mergeCommit.oid"))), authors = new HashSet<>(List.of(opener.toLowerCase(Locale.ROOT)));
        int nameless = 0;
        for (Object c : nodes) {
            commits.add(Json.str(c, "commit.oid"));
            boolean unnamed = false;
            for (Object a : Json.list(Json.at(c, "commit.authors.nodes"))) {
                String login = Json.str(a, "user.login");
                if (!login.isEmpty()) authors.add(login.toLowerCase(Locale.ROOT));
                else if (!Audit.AGENT_ADDRESS.matcher(Json.str(a, "email")).find()) unnamed = true;
            }
            if (unnamed) nameless++;
        }
        // per reviewer the latest review that is not a comment
        Map<String, Object> latest = new LinkedHashMap<>();
        for (Object r : Json.list(Json.at(pr, "reviews.nodes"))) {
            if (!List.of("COMMENTED", "PENDING").contains(Json.str(r, "state"))) latest.put(Json.str(r, "author.login"), r);
        }
        List<String> approvers = new ArrayList<>(), reasons = new ArrayList<>(), unsure = new ArrayList<>(), changes = new ArrayList<>();
        for (Map.Entry<String, Object> e : latest.entrySet()) {
            Object review = e.getValue();
            String login = e.getKey(), who = "@" + login, kind = Json.str(review, "author.__typename"), at = Json.str(review, "commit.oid");
            String role = Json.str(review, "authorAssociation");
            if (Json.str(review, "state").equals("CHANGES_REQUESTED")) changes.add(who);
            if (!Json.str(review, "state").equals("APPROVED")) continue;
            if (kind.equals("Bot") || login.endsWith("[bot]") || bots.stream().anyMatch(b -> b.equalsIgnoreCase(login) || b.equalsIgnoreCase(login + "[bot]"))) {
                reasons.add(who + " is a bot: its approval does not count");
            } else if (authors.contains(login.toLowerCase(Locale.ROOT))) reasons.add(who + " approved their own work");
            else if (!ROLES.contains(role)) reasons.add(who + " approved, but GitHub shows no role of theirs in this project");
            else if (!at.equals(head)) reasons.add(who + " approved " + (SHA.matcher(at).matches() ? at.substring(0, 9) + ", not the last commit of it" : "a commit GitHub does not name"));
            else if (!kind.equals("User")) unsure.add("GitHub does not say what kind of account " + who + " is");
            else if (opener.isEmpty() || nameless > 0) {
                unsure.add("not known whether " + who + " is an author: GitHub names no account for " + (opener.isEmpty() ? "who opened it"
                        : "an author of " + Audit.count(nameless, "commit", "commits")));
            } else approvers.add(who + " (" + role.toLowerCase(Locale.ROOT) + ")");
        }
        for (String part : new String[] {"commits", "reviews"}) {
            if (Json.str(pr, part + ".totalCount").equals("" + Json.list(Json.at(pr, part + ".nodes")).size())) continue;
            unsure.add("GitHub gave only some of its " + part + ", so an approval cannot be judged");
            approvers.clear();
        }
        boolean closed = state.equals("CLOSED");
        if (!changes.isEmpty()) reasons.add(String.join(", ", changes) + " asked for changes");
        if (closed) reasons.add("it was closed without a merge");
        if (closed || !changes.isEmpty()) {
            approvers.clear();
            unsure.clear();
        } else if (approvers.isEmpty() && reasons.isEmpty() && unsure.isEmpty()) reasons.add("nobody has approved it");
        return new Pull(Integer.parseInt(Json.str(pr, "number")), state.equals("OPEN"), closed, head, commits, approvers, reasons, unsure, changes, checks(pr));
    }

    // Of the head commit; of the runs of one name in one workflow, the newest.
    private static List<Check> checks(Object pr) {
        List<Object> tip = Json.list(Json.at(pr, "tip.nodes"));
        Object contexts = tip.isEmpty() ? null : Json.at(tip.get(0), "commit.statusCheckRollup.contexts");
        Map<String, Check> newest = new LinkedHashMap<>();
        Map<String, String> started = new LinkedHashMap<>();
        List<Object> nodes = Json.list(Json.at(contexts, "nodes"));
        for (Object c : nodes) {
            String name = Json.str(c, "name").isEmpty() ? Json.str(c, "context") : Json.str(c, "name"), status = Json.str(c, "status");
            String key = Json.str(c, "checkSuite.workflowRun.workflow.name") + "\n" + name;
            String at = Json.str(c, "startedAt") + Json.str(c, "createdAt"), when = at.isEmpty() ? "~" : at; // a run not yet started is the newest
            String result = (Json.str(c, "conclusion").isEmpty() ? Json.str(c, "state") : Json.str(c, "conclusion")).toUpperCase(Locale.ROOT);
            String word = !status.isEmpty() && !status.equals("COMPLETED") || List.of("", "PENDING", "EXPECTED").contains(result) ? "not finished"
                    : result.equals("SUCCESS") ? "passed" : result.equals("FAILURE") || result.equals("ERROR") ? "failed" : result.toLowerCase(Locale.ROOT).replace('_', ' ');
            if (when.compareTo(started.getOrDefault(key, "")) >= 0) {
                newest.put(key, new Check(name, word));
                started.put(key, when);
            }
        }
        List<Check> out = new ArrayList<>(newest.values());
        if (contexts != null && !Json.str(contexts, "totalCount").equals("" + nodes.size())) out.add(new Check("further checks", "not read"));
        return out;
    }

    // commits: those there is something to approve in; head: the last commit of the range.
    static Approval approval(Found found, List<String> commits, String head) {
        if (found.unknown() != null) return new Approval("Approval not known: the git host was not read.", List.of(), List.of(), List.of(), List.of());
        if (commits.isEmpty()) return new Approval("Merge commits only: there is no change to approve.", List.of(), List.of(), List.of(), List.of());
        Set<String> approved = new HashSet<>(), vetoed = new HashSet<>(), shown = new HashSet<>();
        List<Pull> approving = found.pulls().stream().filter(p -> !p.approvers().isEmpty()).toList();
        for (Pull p : found.pulls()) {
            shown.addAll(p.commits());
            if (!p.approvers().isEmpty()) approved.addAll(p.commits());
            if (p.open() && !p.changes().isEmpty()) vetoed.addAll(p.commits());
        }
        approved.removeAll(vetoed);
        List<String> none = new ArrayList<>(), unsure = new ArrayList<>();
        int nowhere = 0;
        for (String c : commits) {
            if (approved.contains(c)) continue;
            if (!shown.contains(c)) nowhere++;
            boolean cannotTell = found.cut() != null || !shown.contains(c) || found.pulls().stream().anyMatch(p -> p.commits().contains(c) && !p.unsure().isEmpty());
            (cannotTell && !vetoed.contains(c) ? unsure : none).add(c);
        }
        // an approval says nothing of what came after it, where GitHub does not have that
        if (!shown.contains(head) && !none.contains(head) && !unsure.contains(head)) unsure.add(head);

        List<String> why = new ArrayList<>();
        if (found.cut() != null) why.add(found.cut());
        if (nowhere > 0) why.add(NOWHERE + Audit.count(nowhere, "commit", "commits"));
        for (Pull p : found.pulls()) {
            if (p.approvers().isEmpty()) why.add("#" + p.number() + ": " + String.join("; ", java.util.stream.Stream.concat(p.reasons().stream(), p.unsure().stream()).toList()));
        }
        List<String> approvals = approving.stream().map(p -> "#" + p.number() + " approved on GitHub by " + String.join(", ", p.approvers())).toList();
        int covered = (int) commits.stream().filter(approved::contains).count();
        String says;
        if (!shown.contains(head)) says = "Approval not known: the last commits are on no pull request that GitHub shows.";
        else if (none.isEmpty() && unsure.isEmpty()) {
            says = approving.size() > 1 ? "Approved on GitHub, each pull request by an account that is not its author."
                    : "Approved on GitHub by " + String.join(", ", approving.get(0).approvers())
                            + (approving.get(0).approvers().size() == 1 ? ", who is not the author." : ", who are not the author.");
        } else if (covered == 0 && unsure.isEmpty()) says = "No approval found on GitHub.";
        else if (covered == 0 && none.isEmpty()) says = "Approval not known.";
        else {
            List<String> parts = new ArrayList<>();
            if (covered > 0) parts.add(covered + " of " + commits.size() + " commits approved");
            if (!none.isEmpty()) parts.add("none found for " + none.size());
            if (!unsure.isEmpty()) parts.add("not known for " + unsure.size());
            says = "Approval on GitHub: " + String.join(", ", parts) + ".";
        }
        return new Approval(says, why, approvals, none, unsure);
    }
}
