package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.check.Approval;
import sdlc.check.Approval.Ground;
import sdlc.check.Approval.Outcome;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;

// Whether a review on the code host approved the mandate: the files of the host read as data, and the table of rows 1 to 17 with the holes the
// review of the design found, judged against commits made in a scratch repository with git itself.
final class ApprovalTests {
    private ApprovalTests() {}

    private static final String M = "docs/mandates/fix.json";
    private static final String FIX = "src/test/java/demo/FixTest.java";
    private static final String PROD = "src/main/java/demo/Prod.java";
    private static final String URL = "https://api.github.com/repos/o/r/pulls/7";
    private static final String V1 = "{\"mandate\":\"v0\",\"id\":\"fix\",\"intent\":\"The fix is applied\",\"scope\":{\"paths\":[\"src/**\"]}}\n";
    private static final String V2 = "{\"mandate\":\"v0\",\"id\":\"fix\",\"intent\":\"The fix is applied\",\"failsIf\":\"the old total shows\",\"scope\":{\"paths\":[\"src/**\"]}}\n";
    private static final long AUTHOR = 1, LEAD = 2, OTHER = 3;

    private static Path repo, files;
    // base: the merge base; tip: the base branch later; a: the mandate and its locked test; f: the lead's own commit to the mandate alone; w: the work.
    private static String base, tip, a, f, w, fixBlob, prodBlob;
    private static Ground ground;

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        repo = Files.createTempDirectory("sdlc-approval").toRealPath();
        files = Files.createTempDirectory("sdlc-approval-files").toRealPath();
        try {
            build();
            Ctx.root = repo;
            notGiven();
            unreadable();
            pages();
            shapes();
            fileLevel();
            rows();
            dismissals();
            accounts();
            commitsOfReview();
            work();
            authors();
            replaceRefs();
        } finally {
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            for (Path p : List.of(repo, files)) delete(p);
        }
    }

    private static void build() throws IOException {
        git("init", "-q");
        base = commit(null, files(PROD, "package demo;\nclass Prod { int v() { return 1; } }\n", "src/test/java/demo/KeepTest.java", "class KeepTest {}\n"));
        tip = commit(base, files("src/main/java/demo/Later.java", "class Later {}\n"));
        a = commit(base, files(M, V1, FIX, "class FixTest {}\n"));
        f = commit(a, files(M, V2));
        w = commit(f, files(PROD, "package demo;\nclass Prod { int v() { return 2; } }\n"));
        git("update-ref", "refs/remotes/origin/main", tip);
        fixBlob = rev(w + ":" + FIX);
        prodBlob = rev(w + ":" + PROD);
        ground = new Ground("refs/remotes/origin/main", "main", w, "fix", Map.of(FIX, fixBlob), List.of("**/src/test/**"), List.of("ci-robot"));
    }

    // The two files of the host given together, or neither: the report says the approval is not checked, word for word as before.
    private static void notGiven() throws IOException {
        Outcome none = Approval.of(null, null, null, null, ground);
        check("approval: with no file of the host it is not run, rests on nothing, and says the line the report has always said",
                none.approval().word().equals("not run") && none.approval().basis() == Approval.Basis.NONE && none.approval().reason().equals("not checked in this report")
                        && none.reviews().isEmpty());
        Path p = put("pull.json", pull(w)), r = put("reviews.json", pages(approved(101, f, "lead", LEAD)));
        check("approval: --pull without --reviews is a usage error", usage(() -> Approval.of(p, null, null, null, ground)));
        check("approval: --reviews without --pull is a usage error", usage(() -> Approval.of(null, r, null, null, ground)));
        check("approval: --events or --commits without the two is a usage error", usage(() -> Approval.of(null, null, r, null, ground))
                && usage(() -> Approval.of(null, null, null, r, ground)));
    }

    // A file that cannot be read whole as strict JSON makes the approval unknown, and nothing of it is judged.
    private static void unreadable() throws IOException {
        String reviews = pages(approved(101, f, "lead", LEAD));
        Outcome missing = Approval.of(files.resolve("nosuch.json"), put("reviews.json", reviews), null, null, ground);
        check("approval: a pull request file that is not there makes it unknown, on nothing", unknown(missing, "the pull request file cannot be read")
                && missing.approval().reason().contains("there is no such file") && missing.approval().basis() == Approval.Basis.NONE);
        Path real = put("real.json", reviews), link = files.resolve("link.json");
        Files.createSymbolicLink(link, real);
        check("approval: a review file that is a link is not read", unknown(judge(pull(w), link), "it is a link"));
        Path inside = repo.resolve("host");
        Files.createSymbolicLink(inside, files);
        try {
            check("approval: a review file reached through a link inside the checkout is not read",
                    unknown(judge(pull(w), inside.resolve("real.json")), "a link inside the checkout"));
        } finally {
            Files.delete(inside);
        }
        Files.createDirectories(files.resolve("folder.json"));
        check("approval: a review file that is a folder is not read", unknown(judge(pull(w), files.resolve("folder.json")), "not a regular file"));
        check("approval: a review file larger than 5 MB is not read", unknown(judge(pull(w), put("big.json", "[[" + " ".repeat(5 << 20) + "]]")), "larger than 5 MB"));
        Path latin = files.resolve("latin.json");
        Files.write(latin, ("[[" + approved(101, f, "léad", LEAD) + "]]").getBytes(StandardCharsets.ISO_8859_1));
        check("approval: a review file that is not UTF-8 is not read", unknown(judge(pull(w), latin), "not UTF-8"));
        check("approval: a review file that is not strict JSON is not read (a comma before the end)", unknown(judge(pull(w), "[[" + approved(101, f, "lead", LEAD) + ",]]"),
                "not strict JSON"));
        check("approval: a review file that is not strict JSON is not read (a number with a leading zero)", unknown(judge(pull(w), "[[" + approved(101, f, "lead", LEAD)
                .replace("\"id\":101", "\"id\":0101") + "]]"), "not strict JSON"));
        String twice = approved(101, f, "lead", LEAD).replace("\"state\":\"APPROVED\"", "\"state\":\"CHANGES_REQUESTED\",\"state\":\"APPROVED\"");
        Outcome dup = judge(pull(w), "[[" + twice + "]]");
        check("approval: a key twice in one review, the later saying APPROVED, makes the file unreadable", unknown(dup, "appears twice") && dup.reviews().isEmpty());
    }

    // H4: only the pages gh api --paginate --slurp writes, 100 a page and a shorter last one; a list that may be cut short is not read.
    private static void pages() {
        List<String> thirty = new ArrayList<>();
        for (int i = 1; i <= 29; i++) thirty.add(review(i, "COMMENTED", f, "author", AUTHOR));
        thirty.add(approved(130, f, "lead", LEAD));
        check("approval: H4, a review list of 30 with no page form is unknown, though it holds an approval that would count",
                unknown(judge(pull(w), "[" + String.join(",", thirty) + "]"), "not the paged form"));
        check("approval: H4, pages of 30, as the host gives them by default, are unknown: a later page may hold a change request",
                unknown(judge(pull(w), "[[" + String.join(",", thirty) + "],[" + review(131, "COMMENTED", f, "author", AUTHOR) + "]]"), "page 1 of 2 holds 30"));
        List<String> hundred = new ArrayList<>();
        for (int i = 1; i <= 99; i++) hundred.add(review(i, "COMMENTED", f, "author", AUTHOR));
        hundred.add(approved(200, f, "lead", LEAD));
        check("approval: H4, a last page of 100 is unknown, as a page after it may be missing", unknown(judge(pull(w), "[[" + String.join(",", hundred) + "]]"),
                "the last page holds 100"));
        Outcome two = judge(pull(w), "[[" + String.join(",", hundred) + "],[" + review(201, "COMMENTED", f, "author", AUTHOR) + "]]", null, commitsFile());
        check("approval: a full page of 100 and a shorter last page are read whole, and the approval on the first page counts", two.approval().word().equals("satisfied")
                && two.comments() == 100);
        check("approval: an empty array is not the page form", unknown(judge(pull(w), "[]"), "not the paged form"));
        Outcome empty = judge(pull(w), "[[]]");
        check("approval: one empty page is a list with no review: violated, no review approves it yet", empty.approval().word().equals("violated")
                && empty.approval().reason().equals("no review approves it yet") && empty.approval().basis() == Approval.Basis.REVIEW);
        StringBuilder many = new StringBuilder("[");
        for (int p = 0; p < 10; p++) {
            List<String> page = new ArrayList<>();
            for (int i = 1; i <= 100; i++) page.add(review(p * 100L + i, "COMMENTED", f, "author", AUTHOR));
            many.append('[').append(String.join(",", page)).append("],");
        }
        many.append('[').append(approved(5000, f, "lead", LEAD)).append("]]");
        check("approval: more than 1,000 reviews are not read", unknown(judge(pull(w), many.toString()), "more than 1000 reviews"));
    }

    // A field the rule uses with a wrong type, or a value that is not one the host gives, makes the whole file unreadable.
    private static void shapes() {
        String ok = approved(101, f, "lead", LEAD);
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("an id given as text", ok.replace("\"id\":101", "\"id\":\"101\""));
        bad.put("an id that is not whole", ok.replace("\"id\":101", "\"id\":101.5"));
        bad.put("an id of 0", ok.replace("\"id\":101", "\"id\":0"));
        bad.put("an id larger than JSON holds exactly", ok.replace("\"id\":101", "\"id\":1e300"));
        bad.put("a state the host does not give", ok.replace("APPROVED", "LGTM"));
        bad.put("a state in lower case", ok.replace("APPROVED", "approved"));
        bad.put("a commit id that is a ref name", ok.replace(f, "HEAD"));
        bad.put("a commit id that is short", ok.replace(f, f.substring(0, 12)));
        bad.put("a commit id with an option in it", ok.replace(f, "--output=/tmp/x"));
        bad.put("no commit_id", ok.replace("\"commit_id\":\"" + f + "\",", ""));
        bad.put("a user id that is not whole", ok.replace("\"id\":" + LEAD + ",", "\"id\":2.5,"));
        bad.put("a user that is a text", ok.replace(ok.substring(ok.indexOf("\"user\":"), ok.indexOf('}', ok.indexOf("\"user\":")) + 1), "\"user\":\"lead\""));
        bad.put("a login that is a number", ok.replace("\"login\":\"lead\"", "\"login\":7"));
        bad.put("a pull_request_url that is null", ok.replace("\"" + URL + "\"", "null"));
        for (Map.Entry<String, String> e : bad.entrySet()) {
            Outcome o = judge(pull(w), "[[" + review(100, "COMMENTED", f, "author", AUTHOR) + "," + e.getValue() + "]]");
            check("approval: a review with " + e.getKey() + " makes the whole review file unreadable", unknown(o, "the review file cannot be read") && o.reviews().isEmpty());
        }
        check("approval: the same review id twice makes the review file unreadable", unknown(judge(pull(w), pages(ok, ok)), "appears twice"));
        check("approval: a page that holds a text in place of a review makes the file unreadable", unknown(judge(pull(w), "[[\"APPROVED\"]]"), "is not an object"));

        String p = pull(w);
        check("approval: a pull request file whose head is not a commit id is unreadable, before git is asked", unknown(judge(p.replace(w, "main"), pages(ok)),
                "head.sha `main` is not a commit id"));
        check("approval: a pull request file with no user is unreadable", unknown(judge(p.replace(",\"user\":{\"id\":1,\"login\":\"author\",\"type\":\"User\"}", ""),
                pages(ok)), "user is not an object"));
        check("approval: a pull request file with an empty base is unreadable", unknown(judge(p.replace("\"ref\":\"main\"", "\"ref\":\"\""), pages(ok)), "base.ref is empty"));
        check("approval: a pull request file that is an array is unreadable", unknown(judge("[" + p + "]", pages(ok)), "the file is not an object"));
        Outcome event = judge("{\"action\":\"synchronize\",\"pull_request\":" + p + "}", pages(ok), null, commitsFile());
        check("approval: the event payload, which holds the pull request under pull_request, is read as the pull request", event.approval().word().equals("satisfied"));

        String dismissed = review(101, "DISMISSED", f, "lead", LEAD);
        check("approval: an events file whose review id is a text of digits is read, as the host's documentation says it is a text",
                judge(pull(w), pages(dismissed), events(dismissal("\"101\"", "approved", w, "github")), commitsFile()).approval().word().equals("satisfied"));
        check("approval: an events file with a dismissed state the host does not give is unreadable, and the approval is unknown",
                unknown(judge(pull(w), pages(ok), events(dismissal("101", "APPROVED", w, "github")), commitsFile()), "the events file cannot be read"));
        check("approval: an events file that dismisses one review twice is unreadable", unknown(judge(pull(w), pages(ok),
                events(dismissal("101", "approved", w, "github"), dismissal("101", "approved", null, "author")), commitsFile()), "dismissed twice"));
        check("approval: an events file whose dismissal names a commit id that is not one is unreadable", unknown(judge(pull(w), pages(ok),
                events(dismissal("101", "approved", "HEAD~1", "github")), commitsFile()), "is not a commit id"));
        check("approval: an events file with an event that has no name is unreadable", unknown(judge(pull(w), pages(ok), "[[{\"id\":1}]]", commitsFile()), "event is not a text"));
        check("approval: an events file not in the page form is unreadable", unknown(judge(pull(w), pages(ok), "[]", commitsFile()), "the events file cannot be read"));

        check("approval: a commits file that is not an array is unreadable", unknown(judge(pull(w), pages(ok), null, "{}"), "not an array of commits"));
        check("approval: a commits file that lists fewer authors than it counts is unreadable, as a co-author may be the one left out",
                unknown(judge(pull(w), pages(ok), null, commitsFile().replace("\"totalCount\":1", "\"totalCount\":2")), "lists 1 of its 2 authors"));
        check("approval: a commits file that names one commit twice is unreadable", unknown(judge(pull(w), pages(ok), null, "[" + commit(w, AUTHOR, AUTHOR) + ","
                + commit(w, LEAD, LEAD) + "]"), "appears twice"));
        check("approval: a commits file whose identity has no user key is unreadable", unknown(judge(pull(w), pages(ok), null, "[" + commit(w, AUTHOR, AUTHOR)
                .replace(",\"user\":{\"login\":\"u1\",\"databaseId\":1}", "") + "]"), "user is missing"));
        check("approval: a commits file whose commit id is not one is unreadable", unknown(judge(pull(w), pages(ok), null, "[" + commit("w", AUTHOR, AUTHOR) + "]"),
                "is not a commit id"));
        check("approval: a commits file with no authors is unreadable", unknown(judge(pull(w), pages(ok), null, "[{\"oid\":\"" + w + "\",\"committer\":{\"email\":null,\"user\":null}}]"),
                "authors is not an object"));
        check("approval: a commits file whose authors hold no list is unreadable", unknown(judge(pull(w), pages(ok), null, "[{\"oid\":\"" + w
                + "\",\"authors\":{\"totalCount\":0},\"committer\":{\"email\":null,\"user\":null}}]"), "authors.nodes is not an array"));
    }

    // The cases decided for the whole file before any review: another pull request, another head, another base, the mandate on the base branch.
    private static void fileLevel() throws IOException {
        String ok = pages(approved(101, f, "lead", LEAD));
        Outcome other = judge(pull(w), ok.replace(URL, URL.replace("/7", "/8")));
        check("approval: H5, a review of another pull request in the file makes it unknown, as the file may be stale or of another pull request",
                unknown(other, "of another pull request") && other.reviews().isEmpty());
        check("approval: a pull request file that names another head than the commit read, or a parent of it, is unknown",
                unknown(judge(pull(a), ok, null, commitsFile()), "names another head"));
        String merge = merge(rev(w + "^{tree}"), tip, w);
        Outcome parent = Approval.of(put("pull.json", pull(w)), put("reviews.json", ok), null, put("commits.json", commitsFile()), at(merge, ground.baseRef(), ground.locked()));
        check("approval: the pull request's head as a parent of the merge commit the CI checks out is read", parent.approval().word().equals("satisfied"));
        Outcome otherBase = judge(pull(w).replace("\"ref\":\"main\"", "\"ref\":\"release\""), ok);
        check("approval: a pull request file that names another base branch than the event is unknown, and names both", unknown(otherBase, "the base branch `release`, the event `main`"));

        String same = commit(tip, files(M, V2, FIX, "class FixTest {}\n"));
        git("update-ref", "refs/remotes/origin/landed", same);
        Outcome landed = Approval.of(put("pull.json", pull(w)), put("reviews.json", ok), null, put("commits.json", commitsFile()), at(w, "refs/remotes/origin/landed", ground.locked()));
        check("approval: a mandate on the base branch with the same blob is unknown, rests on the base tip, and says who approved it there cannot be told",
                landed.approval().word().equals("unknown") && landed.approval().basis() == Approval.Basis.BASE_TIP
                        && landed.approval().reason().equals("the mandate is on the base branch unchanged; who approved it there this report cannot tell"));
        String older = commit(tip, files(M, V1));
        git("update-ref", "refs/remotes/origin/older", older);
        Outcome edited = Approval.of(put("pull.json", pull(w)), put("reviews.json", ok), null, put("commits.json", commitsFile()), at(w, "refs/remotes/origin/older", ground.locked()));
        check("approval: a mandate on the base branch with another blob than the pull request's is unknown, resting on nothing, and the reviews are not read",
                unknown(edited, "the report uses the base branch's") && edited.approval().basis() == Approval.Basis.NONE);
        Outcome gone = Approval.of(put("pull.json", pull(base)), put("reviews.json", ok), null, put("commits.json", commitsFile()), at(base, ground.baseRef(), ground.locked()));
        check("approval: a pull request that does not hold the mandate is unknown", unknown(gone, "does not hold the mandate"));
        Outcome nothing = Approval.of(put("pull.json", pull(w)), put("reviews.json", ok), null, put("commits.json", commitsFile()), at("refs/heads/nosuch", ground.baseRef(), ground.locked()));
        check("approval: a head that is not in the checkout is unknown", unknown(nothing, "not in this checkout"));
    }

    // Rows 1, 2, 9 to 14 and 17 of the table.
    private static void rows() {
        Outcome comments = judge(pull(w), pages(review(100, "COMMENTED", f, "lead", LEAD), review(101, "PENDING", f, "other", OTHER)), null, commitsFile());
        check("approval: row 1, reviews that comment or are pending are counted, not judged, and approve nothing", comments.approval().word().equals("violated")
                && comments.approval().reason().equals("no review approves it yet") && comments.comments() == 2 && comments.reviews().isEmpty());
        Outcome counts = judge(pull(w), pages(approved(101, f, "lead", LEAD)), null, commitsFile());
        check("approval: row 17, an approval on the commit that brings the mandate and its locked test alone counts, and says so", counts.approval().word().equals("satisfied")
                && counts.approval().basis() == Approval.Basis.REVIEW && counts.approval().reason().equals("review 101 by `lead` on commit " + f.substring(0, 12)
                        + ": that commit differs from its merge base only in the mandate and 1 locked test; its mandate is blob " + rev(w + ":" + M).substring(0, 12) + ", as here")
                && counts.reviews().size() == 1 && counts.reviews().get(0).login().equals("lead") && counts.reviews().get(0).commit().equals(f));
        Outcome changes = judge(pull(w), pages(approved(101, f, "lead", LEAD), review(102, "CHANGES_REQUESTED", w, "lead", LEAD)), null, commitsFile());
        check("approval: row 2, a change request after the approval cancels it", changes.approval().word().equals("violated")
                && changes.reviews().get(0).reason().contains("`lead` asked for changes after approving (review 102)") && changes.reviews().get(1).reason().endsWith("it asks for changes"));
        Outcome again = judge(pull(w), pages(review(101, "CHANGES_REQUESTED", w, "lead", LEAD), approved(102, f, "lead", LEAD)), null, commitsFile());
        check("approval: row 2, an approval after the change request counts", again.approval().word().equals("satisfied") && again.approval().reason().startsWith("review 102"));
        Outcome later = judge(pull(w), pages(approved(101, f, "lead", LEAD), review(102, "COMMENTED", w, "lead", LEAD)), null, commitsFile());
        check("approval: row 1, a comment after the approval does not cancel it", later.approval().word().equals("satisfied") && later.comments() == 1);
        check("approval: row 9, an approval that names no commit is unknown", unknown(judge(pull(w), pages(review(101, "APPROVED", null, "lead", LEAD)), null, commitsFile()),
                "the review names no commit"));
        check("approval: row 10, an approval on a commit that is not in the checkout is unknown: the branch was rewritten after it",
                unknown(judge(pull(w), pages(approved(101, "1".repeat(40), "lead", LEAD)), null, commitsFile()), "is not in this checkout"));
        String orphan = commit(null, files(M, V2, FIX, "class FixTest {}\n"));
        check("approval: row 11, an approval on a commit with no commit in common with the base branch is unknown",
                unknown(judge(pull(w), pages(approved(101, orphan, "lead", LEAD)), null, commitsFile()), "no commit in common with the base branch"));
        Outcome onBase = judge(pull(w), pages(approved(101, base, "lead", LEAD)), null, commitsFile());
        check("approval: row 12, an approval on a commit that does not hold the mandate does not count", onBase.approval().word().equals("violated")
                && onBase.approval().reason().contains("that commit does not hold the mandate"));
        String linked = commit(base, Map.of(M, "link:fix.txt", FIX, "class FixTest {}\n"));
        check("approval: row 12, an approval on a commit that has a link at the mandate's path does not count",
                violated(judge(pull(w), pages(approved(101, linked, "lead", LEAD)), null, commitsFile()), "it has a link there"));
        Outcome amended = judge(pull(w), pages(approved(101, a, "lead", LEAD)), null, commitsFile());
        check("approval: row 13, an approval of the mandate as it was before an edit does not count: an amendment", violated(amended, "the mandate was edited after this approval")
                && amended.approval().reason().contains("needs a review with the change in view") && !amended.approval().reason().contains("without the diff"));
        Outcome work = judge(pull(w), pages(approved(101, w, "lead", LEAD)), null, commitsFile());
        check("approval: row 14, an approval on a commit that holds work does not count, and names the file", violated(work, "that commit holds work")
                && work.approval().reason().contains("`" + PROD + "`"));
        String otherTest = commit(base, files(M, V2, FIX, "class FixTest { void changed() {} }\n"));
        check("approval: row 14, a locked test whose blob at the approved commit is not its lock is work",
                violated(judge(pull(w), pages(approved(101, otherTest, "lead", LEAD)), null, commitsFile()), "`" + FIX + "`"));
        String extra = commit(f, files("src/test/java/demo/ExtraTest.java", "class ExtraTest {}\n"));
        check("approval: row 14, a test of paths.test that the mandate does not lock is work",
                violated(judge(pull(w), pages(approved(101, extra, "lead", LEAD)), null, commitsFile()), "ExtraTest.java"));
        StringBuilder many = new StringBuilder();
        Map<String, String> six = new LinkedHashMap<>();
        six.put(M, V2);
        six.put(FIX, "class FixTest {}\n");
        for (int i = 1; i <= 7; i++) six.put("src/main/java/demo/W" + i + ".java", "class W" + i + " {}\n");
        many.append(commit(base, six));
        check("approval: row 14, at most 5 files of the work are named, then how many more",
                violated(judge(pull(w), pages(approved(101, many.toString(), "lead", LEAD)), null, commitsFile()), "and 2 more"));
        git("update-ref", "refs/remotes/origin/gone", commit(commit(tip, files(M, V2)), files(M, null)));
        String brings = commit(rev("refs/remotes/origin/gone^"), files(FIX, "class FixTest {}\n"));
        Outcome nothing = Approval.of(put("pull.json", pull(w)), put("reviews.json", pages(approved(101, brings, "lead", LEAD))), null, put("commits.json", commitsFile()),
                at(w, "refs/remotes/origin/gone", ground.locked()));
        check("approval: an approval on a commit whose mandate is already at its merge base, so that it brings none, does not count",
                violated(nothing, "that commit does not bring the mandate"));
    }

    // Rows 3 to 6 and the holes H1 and H2: per reviewer, the latest review that is not a comment decides whether their approvals may count.
    private static void dismissals() {
        String dismissed = review(101, "DISMISSED", f, "lead", LEAD);
        check("approval: row 3, a dismissed review with no events file is unknown", unknown(judge(pull(w), pages(dismissed), null, commitsFile()),
                "does not say what it was or who dismissed it (no events file was given)"));
        check("approval: row 3, a dismissed review the events file has no event for is unknown", unknown(judge(pull(w), pages(dismissed),
                events(dismissal("999", "approved", w, "github")), commitsFile()), "does not say what it was or who dismissed it"));
        Outcome other = judge(pull(w), pages(dismissed), events(dismissal("101", "changes_requested", null, "author")), commitsFile());
        check("approval: row 4, a dismissed change request is not an approval", other.approval().word().equals("violated")
                && other.approval().reason().equals("no review approves it yet") && other.reviews().get(0).reason().contains("it was not an approval (`changes_requested`)"));
        Outcome person = judge(pull(w), pages(dismissed), events(dismissal("101", "approved", null, "author")), commitsFile());
        check("approval: row 5, an approval a person dismissed does not count, and says who", violated(person, "dismissed by `author`: a person withdrew it"));
        Outcome pushed = judge(pull(w), pages(dismissed), events(dismissal("101", "approved", w, "github")), commitsFile());
        check("approval: row 6, an approval the host dismissed when a commit was pushed counts, and says the host keeps the record",
                pushed.approval().word().equals("satisfied") && pushed.approval().reason().endsWith("it was dismissed by the host when commit " + w.substring(0, 12)
                        + " was pushed, and the host keeps the record"));
        check("approval: row 6, a dismissal whose actor the host does not name says so", violated(judge(pull(w), pages(dismissed),
                "[[{\"event\":\"review_dismissed\",\"actor\":null,\"dismissed_review\":{\"state\":\"approved\",\"review_id\":101}}]]", commitsFile()),
                "dismissed by an account the host does not name"));

        String approved = approved(101, f, "lead", LEAD);
        Outcome h1 = judge(pull(w), pages(approved, review(102, "DISMISSED", w, "lead", LEAD)), events(dismissal("102", "changes_requested", null, "author")), commitsFile());
        check("approval: H1, an approval, then a change request of the same reviewer that the author dismissed, does not count",
                !h1.approval().word().equals("satisfied") && violated(h1, "their latest decision is not an approval"));
        Outcome h1doubt = judge(pull(w), pages(approved, review(102, "DISMISSED", w, "lead", LEAD)), null, commitsFile());
        check("approval: H1, the same with no events file is unknown, never satisfied", unknown(h1doubt, "a later review of `lead` (102) was dismissed"));
        Outcome h2 = judge(pull(w), pages(approved, review(102, "DISMISSED", f, "lead", LEAD)), events(dismissal("102", "approved", null, "lead")), commitsFile());
        check("approval: H2, two approvals of one reviewer, the later dismissed by a person, leave the earlier one not counting",
                !h2.approval().word().equals("satisfied") && h2.reviews().get(0).reason().contains("a later approval of `lead` (review 102) was dismissed by `lead`"));
        Outcome h2push = judge(pull(w), pages(review(100, "DISMISSED", a, "lead", LEAD), approved), events(dismissal("100", "approved", f, "github")), commitsFile());
        check("approval: an approval dismissed by a push, then a live approval of the same reviewer, lets the live one count", h2push.approval().word().equals("satisfied")
                && h2push.approval().reason().startsWith("review 101"));
        Outcome otherReviewer = judge(pull(w), pages(approved, review(102, "CHANGES_REQUESTED", w, "other", OTHER)), null, commitsFile());
        check("approval: a change request by another reviewer does not cancel this reviewer's approval: the host's rules decide that",
                otherReviewer.approval().word().equals("satisfied"));
    }

    // Rows 7 and 8: accounts that are not a person's, and the author of the pull request.
    private static void accounts() {
        Map<String, String> bots = new LinkedHashMap<>();
        bots.put("of the type Bot", review(101, "APPROVED", f, "{\"id\":9,\"login\":\"helper\",\"type\":\"Bot\"}", URL));
        bots.put("whose name ends in [bot], of the type User", review(101, "APPROVED", f, "{\"id\":9,\"login\":\"github-actions[bot]\",\"type\":\"User\"}", URL));
        bots.put("of Copilot, of the type User", review(101, "APPROVED", f, "{\"id\":9,\"login\":\"Copilot\",\"type\":\"User\"}", URL));
        bots.put("that gates.botAccounts at the tip of the base branch lists, in another case", review(101, "APPROVED", f, "{\"id\":9,\"login\":\"CI-Robot\",\"type\":\"User\"}", URL));
        bots.put("that the host does not name", review(101, "APPROVED", f, "null", URL));
        for (Map.Entry<String, String> e : bots.entrySet()) {
            Outcome o = judge(pull(w), "[[" + e.getValue() + "]]", null, commitsFile());
            check("approval: row 7, an approval by an account " + e.getKey() + " does not count", o.approval().word().equals("violated")
                    && o.approval().reason().startsWith("no approval counts: ") && (o.approval().reason().contains("bot account") || o.approval().reason().contains("Copilot")
                            || o.approval().reason().contains("the host names no account")));
        }
        check("approval: row 8, an approval by the account that opened the pull request does not count",
                violated(judge(pull(w), pages(approved(101, f, "author", AUTHOR)), null, commitsFile()), "`author` opened the pull request"));
        Outcome odd = judge(pull(w), pages(review(101, "CHANGES_REQUESTED", f, "le`ad\n## injected", LEAD)), null, commitsFile());
        check("approval: a login with a backtick and a line break is put in a code span on one line, and kept as the host gave it beside",
                odd.reviews().get(0).reason().startsWith("review 101 by ``le`ad?## injected`` on commit") && !odd.reviews().get(0).reason().contains("\n")
                        && odd.reviews().get(0).login().equals("le`ad\n## injected"));
    }

    // H3: only plain files of paths.test with their locked blob ride in the approved commit beside the mandate.
    private static void commitsOfReview() {
        Map<String, String> locked = Map.of(FIX, fixBlob, PROD, prodBlob);
        Outcome h3 = Approval.of(put("pull.json", pull(w)), put("reviews.json", pages(approved(101, w, "lead", LEAD))), null, put("commits.json", commitsFile()),
                at(w, ground.baseRef(), locked));
        check("approval: H3, work the mandate locks as if it were a test, approved in one commit with the mandate, does not count",
                !h3.approval().word().equals("satisfied") && violated(h3, "`" + PROD + "`"));
        String blob = blob("class FixTest {}\n");
        String asLink = commit(base, Map.of(M, V2, FIX, "link:class FixTest {}\n"));
        Outcome link = Approval.of(put("pull.json", pull(w)), put("reviews.json", pages(approved(101, asLink, "lead", LEAD))), null, put("commits.json", commitsFile()),
                at(w, ground.baseRef(), Map.of(FIX, blob)));
        check("approval: H3, a locked test that is a link with the locked blob at the approved commit is work", !link.approval().word().equals("satisfied")
                && violated(link, "`" + FIX + "`"));
        String exec = commit(base, Map.of(M, V2, FIX, "exec:class FixTest {}\n"));
        Outcome run = Approval.of(put("pull.json", pull(w)), put("reviews.json", pages(approved(101, exec, "lead", LEAD))), null, put("commits.json", commitsFile()),
                at(w, ground.baseRef(), Map.of(FIX, blob)));
        check("approval: a locked test that is an executable plain file rides beside the mandate", run.approval().word().equals("satisfied"));
    }

    // Rows 15 and 16, and H6: the host's attribution of the commits of the work.
    private static void work() {
        String ok = pages(approved(101, f, "lead", LEAD));
        check("approval: row 16, with no commits file whether the reviewer wrote some of the work is not known", unknown(judge(pull(w), ok, null, null),
                "no commits file was given (--commits)"));
        String lacking = "[" + commit(a, AUTHOR, AUTHOR) + "," + commit(f, LEAD, LEAD) + "]";
        Outcome h6 = judge(pull(w), ok, null, lacking);
        check("approval: H6, a commit of the work that git finds and the commits file lacks is unknown", unknown(h6, "commit " + w.substring(0, 12)
                + " of the work is not in the commits file"));
        String two = "[" + commit(f, LEAD, LEAD) + "]";
        check("approval: H6, when more commits are missing it says how many", unknown(judge(pull(w), ok, null, two), "(and 1 more)"));
        String onlyMandate = commit(base, files(M, V2));
        Outcome alone = Approval.of(put("pull.json", pull(onlyMandate)), put("reviews.json", pages(approved(101, onlyMandate, "lead", LEAD))), null, null,
                at(onlyMandate, ground.baseRef(), ground.locked()));
        check("approval: a pull request whose only commit changes the mandate alone has no work to attribute, so no commits file is needed",
                alone.approval().word().equals("satisfied") && alone.approval().reason().contains("the mandate and 0 locked tests"));
    }

    private static void authors() {
        String ok = pages(approved(101, f, "lead", LEAD));
        Outcome author = judge(pull(w), ok, null, "[" + commit(a, AUTHOR, AUTHOR) + "," + commit(f, LEAD, LEAD) + "," + commit(w, AUTHOR, LEAD) + "]");
        check("approval: row 15, a reviewer the host names as the author of a commit of the work does not count", violated(author, "`lead` is an author or the committer of commit "
                + w.substring(0, 12)));
        Outcome coAuthor = judge(pull(w), ok, null, "[" + commit(a, AUTHOR, AUTHOR) + "," + commit(f, LEAD, LEAD) + "," + commit(w, AUTHOR, AUTHOR, LEAD) + "]");
        check("approval: row 15, a reviewer the host names as a co-author of a commit of the work does not count", violated(coAuthor, "`lead` is an author or the committer"));
        Outcome committer = judge(pull(w), ok, null, "[" + commit(a, AUTHOR, AUTHOR) + "," + commit(f, LEAD, LEAD) + "," + commit(w, LEAD, AUTHOR) + "]");
        check("approval: row 15, a reviewer the host names as the committer of a commit of the work does not count", violated(committer, "`lead` is an author or the committer"));
        Outcome tests = judge(pull(w), ok, null, "[" + commit(a, AUTHOR, LEAD) + "," + commit(f, LEAD, LEAD) + "," + commit(w, AUTHOR, AUTHOR) + "]");
        check("approval: H3, the reviewer as the author of the commit that brings the mandate and the locked tests does not count: only a commit of the mandate alone is theirs to make",
                !tests.approval().word().equals("satisfied") && violated(tests, "commit " + a.substring(0, 12)));
        Outcome own = judge(pull(w), ok, null, "[" + commit(a, AUTHOR, AUTHOR) + "," + commit(f, LEAD, LEAD) + "," + commit(w, AUTHOR, AUTHOR) + "]");
        check("approval: plan 6.4, a reviewer who committed only to the mandate file is not an author of the work", own.approval().word().equals("satisfied"));
        Outcome nobody = judge(pull(w), ok, null, "[" + commit(a, 0, 0) + "," + commit(f, 0, 0) + "," + commit(w, 0, 0) + "]");
        check("approval: identities the host attributes to no account are not the reviewer's", nobody.approval().word().equals("satisfied"));
    }

    // A replace ref that gives the approved commit the tree of a commit of the mandate alone does not change what the rule reads.
    private static void replaceRefs() {
        String holds = commit(base, files(M, V2, FIX, "class FixTest {}\n", PROD, "package demo;\nclass Prod { int v() { return 2; } }\n"));
        String clean = commit(base, files(M, V2, FIX, "class FixTest {}\n"));
        git("replace", holds, clean);
        try {
            check("approval: (git itself reads the replaced commit's tree where replace refs are on)", rev(holds + "^{tree}").equals(rev(clean + "^{tree}")));
            Outcome o = judge(pull(w), pages(approved(101, holds, "lead", LEAD)), null, commitsFile());
            check("approval: a replace ref that swaps the approved commit's tree for one of the mandate alone does not make the approval count",
                    !o.approval().word().equals("satisfied") && violated(o, "that commit holds work"));
        } finally {
            git("replace", "-d", holds);
        }
    }

    private static boolean unknown(Outcome o, String says) {
        boolean ok = o.approval().word().equals("unknown") && o.approval().reason().contains(says) && !o.approval().reason().contains("\n");
        if (!ok) System.out.println("  (approval: " + o.approval().word() + ": " + o.approval().reason() + ")");
        return ok;
    }

    private static boolean violated(Outcome o, String says) {
        boolean ok = o.approval().word().equals("violated") && o.approval().reason().contains(says) && !o.approval().reason().contains("\n");
        if (!ok) System.out.println("  (approval: " + o.approval().word() + ": " + o.approval().reason() + ")");
        return ok;
    }

    private static boolean usage(Runnable r) {
        try {
            r.run();
            return false;
        } catch (UsageException e) {
            return true;
        }
    }

    // With the default commits file, so that a rule taken out shows as an approval that counts.
    private static Outcome judge(String pull, String reviews) {
        return judge(pull, reviews, null, commitsFile());
    }

    private static Outcome judge(String pull, Path reviews) {
        return Approval.of(put("pull.json", pull), reviews, null, put("commits.json", commitsFile()), ground);
    }

    private static Outcome judge(String pull, String reviews, String events, String commits) {
        return Approval.of(put("pull.json", pull), put("reviews.json", reviews), events == null ? null : put("events.json", events),
                commits == null ? null : put("commits.json", commits), ground);
    }

    private static Ground at(String head, String baseRef, Map<String, String> locked) {
        return new Ground(baseRef, "main", head, "fix", locked, ground.tests(), ground.bots());
    }

    private static Path put(String name, String text) {
        try {
            Path p = files.resolve(name);
            Files.writeString(p, text, StandardCharsets.UTF_8);
            return p;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pull(String head) {
        return "{\"url\":\"" + URL + "\",\"number\":7,\"head\":{\"sha\":\"" + head + "\",\"ref\":\"fix\"},\"base\":{\"ref\":\"main\"},\"user\":{\"id\":1,\"login\":\"author\",\"type\":\"User\"}}";
    }

    private static String approved(long id, String commit, String login, long user) {
        return review(id, "APPROVED", commit, login, user);
    }

    private static String review(long id, String state, String commit, String login, long user) {
        return review(id, state, commit, "{\"id\":" + user + ",\"login\":" + sdlc.util.Json.quote(login) + ",\"type\":\"User\"}", URL);
    }

    private static String review(long id, String state, String commit, String user, String url) {
        return "{\"id\":" + id + ",\"node_id\":\"PRR_x\",\"user\":" + user + ",\"body\":\"\",\"state\":\"" + state + "\",\"commit_id\":" + (commit == null ? "null" : "\"" + commit + "\"")
                + ",\"pull_request_url\":\"" + url + "\",\"submitted_at\":\"2026-12-08T10:00:00Z\"}";
    }

    private static String pages(String... reviews) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < reviews.length; i += 100) out.add("[" + String.join(",", List.of(reviews).subList(i, Math.min(reviews.length, i + 100))) + "]");
        return "[" + (out.isEmpty() ? "[]" : String.join(",", out)) + "]";
    }

    private static String dismissal(String review, String state, String commit, String actor) {
        return "{\"id\":5,\"event\":\"review_dismissed\",\"actor\":{\"id\":7,\"login\":\"" + actor + "\",\"type\":\"User\"},\"dismissed_review\":{\"state\":\"" + state
                + "\",\"review_id\":" + review + ",\"dismissal_message\":\"stale\"" + (commit == null ? "" : ",\"dismissal_commit_id\":\"" + commit + "\"") + "}}";
    }

    private static String events(String... dismissals) {
        return "[[{\"id\":4,\"event\":\"labeled\"}," + String.join(",", dismissals) + "]]";
    }

    // The default attribution: the author wrote the mandate's first commit and the work, the lead their own commit to the mandate alone.
    private static String commitsFile() {
        return "[" + commit(a, AUTHOR, AUTHOR) + "," + commit(f, LEAD, LEAD) + "," + commit(w, AUTHOR, AUTHOR) + "]";
    }

    // One commit as the host attributes it: the committer's account, then the authors'; 0 for an identity the host gives no account.
    private static String commit(String oid, long committer, long... authors) {
        List<String> nodes = new ArrayList<>();
        for (long id : authors) nodes.add(actor(id));
        return "{\"oid\":\"" + oid + "\",\"authors\":{\"totalCount\":" + authors.length + ",\"nodes\":[" + String.join(",", nodes) + "]},\"committer\":" + actor(committer) + "}";
    }

    private static String actor(long id) {
        return id == 0 ? "{\"email\":\"someone@example.com\",\"user\":null}" : "{\"email\":\"u" + id + "@example.com\",\"user\":{\"login\":\"u" + id + "\",\"databaseId\":" + id + "}}";
    }

    private static Map<String, String> files(String... pathsAndTexts) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < pathsAndTexts.length; i += 2) out.put(pathsAndTexts[i], pathsAndTexts[i + 1]);
        return out;
    }

    // A commit on parent (null for none) with the files changed as given: a text, "link:" and the link's target, "exec:" and an executable's text, or
    // null to remove the file. Made with a scratch index, so the working tree is never touched.
    private static String commit(String parent, Map<String, String> changes) {
        Path index = files.resolve("index");
        try {
            Files.deleteIfExists(index);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        Map<String, String> env = Map.of("GIT_INDEX_FILE", index.toString());
        run(env, null, parent == null ? new String[] {"read-tree", "--empty"} : new String[] {"read-tree", parent});
        for (Map.Entry<String, String> e : changes.entrySet()) {
            String text = e.getValue();
            if (text == null) {
                run(env, null, "update-index", "--force-remove", "--", e.getKey());
                continue;
            }
            String mode = text.startsWith("link:") ? "120000" : text.startsWith("exec:") ? "100755" : "100644";
            String content = mode.equals("100644") ? text : text.substring(5);
            run(env, null, "update-index", "--add", "--cacheinfo", mode + "," + blob(content) + "," + e.getKey());
        }
        String tree = run(env, null, "write-tree");
        return parent == null ? run(env, null, "commit-tree", tree, "-m", "c") : run(env, null, "commit-tree", tree, "-p", parent, "-m", "c");
    }

    private static String merge(String tree, String first, String second) {
        return run(Map.of(), null, "commit-tree", tree, "-p", first, "-p", second, "-m", "merge");
    }

    private static String blob(String text) {
        return run(Map.of(), text, "hash-object", "-w", "--stdin");
    }

    private static String rev(String expr) {
        return run(Map.of(), null, "rev-parse", "--verify", "-q", expr);
    }

    private static void git(String... args) {
        run(Map.of(), null, args);
    }

    private static String run(Map<String, String> env, String stdin, String... args) {
        String[] cmd = new String[args.length + 7];
        cmd[0] = "git";
        String[] config = {"-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false"};
        System.arraycopy(config, 0, cmd, 1, config.length);
        System.arraycopy(args, 0, cmd, 7, args.length);
        Proc p = Proc.runWithEnv(repo, env, stdin, 60, cmd);
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
        return p.out().strip();
    }

    private static void delete(Path dir) throws IOException {
        if (!Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }
}
