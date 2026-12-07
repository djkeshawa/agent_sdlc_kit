package sdlc.check;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import sdlc.check.HostFiles.Commit;
import sdlc.check.HostFiles.Dismissal;
import sdlc.check.HostFiles.Pull;
import sdlc.check.HostFiles.Review;
import sdlc.check.MandateVerdict.Entry;
import sdlc.check.MandateVerdict.State;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.mandate.Mandate;
import sdlc.util.Proc;

// Whether a review on the code host approved the mandate a pull request brings (plan 6.2 to 6.4): an approval counts when the commit it was given on
// differs from its merge base with the base branch only in the mandate file and in locked tests, holds the mandate as the head has it, and the host
// attributes no commit of the work to the reviewer. Per reviewer, the latest review that is not a comment decides whether their approvals may count.
// Every doubt is unknown, so a missing or cut input never raises the result. Git is asked with replace refs off: a ref in the checkout must not swap
// the tree of a commit a review names. basis: what the result rests on, a review, the mandate at the tip of the base branch, or nothing.
public record Approval(MandateVerdict.State state, Basis basis, String reason) {
    public enum Basis { REVIEW, BASE_TIP, NONE }

    static final String NOT_RUN = "not checked in this report";
    static final String ON_BASE = "the mandate is on the base branch unchanged; who approved it there this report cannot tell";
    static final int MAX_SHOWN = 5, MAX_COMMITS = 1_000;
    private static final Map<String, String> NO_REPLACE = Map.of("GIT_NO_REPLACE_OBJECTS", "1");
    private static final Set<String> COPILOT = Set.of("copilot", "copilot-pull-request-reviewer", "copilot-swe-agent", "github-copilot");

    public String word() {
        return state.word;
    }

    // What the reviews are judged against: the base branch's ref and the event's name for it, the commit the report reads, the mandate's id and its
    // locks as the report reads them, and paths.test and gates.botAccounts at the tip of the base branch.
    public record Ground(String baseRef, String eventBase, String head, String id, Map<String, String> locked, List<String> tests, List<String> bots) {}

    // One review that is not a comment: it counts (satisfied), does not (violated), or cannot be judged (unknown). login and commit are the host's text,
    // kept as they came; reason has every text of the host or of the pull request in a code span already.
    // approval: the review approves, or did until a person withdrew it.
    public record Judged(long id, String login, String commit, MandateVerdict.State state, String reason, boolean approval) {
        public String word() {
            return state.word;
        }
    }

    // comments: the reviews that only comment, which are counted and not judged.
    public record Outcome(Approval approval, List<Judged> reviews, int comments) {}

    private enum Kind { COMMENT, APPROVAL, CHANGES, DOUBT, WITHDRAWN, OTHER_WITHDRAWN }

    private record Why(State state, String text) {}

    // The commits of the work, or why they cannot be listed.
    private record Work(List<String> commits, String problem) {}

    // The files are paths the CI wrote, each null where it was not given. --pull and --reviews go together; --events and --commits only with them.
    public static Outcome of(Path pull, Path reviews, Path events, Path commits, Ground g) {
        if (pull == null && reviews == null) {
            if (events != null || commits != null) throw new UsageException("--events and --commits go with --pull and --reviews");
            return alone(State.NOT_RUN, Basis.NONE, NOT_RUN);
        }
        if (pull == null || reviews == null) throw new UsageException("--pull and --reviews go together: the reviews are judged against the pull request the host names");
        HostFiles.Read<Pull> p = HostFiles.pull(pull);
        HostFiles.Read<List<Review>> r = HostFiles.reviews(reviews);
        HostFiles.Read<Map<Long, Dismissal>> e = events == null ? new HostFiles.Read<>(null, null) : HostFiles.events(events);
        HostFiles.Read<Map<String, Commit>> c = commits == null ? new HostFiles.Read<>(null, null) : HostFiles.commits(commits);
        for (String problem : new String[] {p.problem(), r.problem(), e.problem(), c.problem()}) {
            if (problem != null) return alone(State.UNKNOWN, Basis.NONE, problem);
        }
        return judge(p.value(), r.value(), e.value(), c.value(), g);
    }

    private static Outcome alone(State state, Basis basis, String reason) {
        return new Outcome(new Approval(state, basis, reason), List.of(), 0);
    }

    // events and commits: null where the file was not given.
    static Outcome judge(Pull pull, List<Review> reviews, Map<Long, Dismissal> events, Map<String, Commit> commits, Ground g) {
        for (Review r : reviews) {
            if (!r.pullUrl().equals(pull.url())) {
                return alone(State.UNKNOWN, Basis.NONE, "the review file holds review " + r.id() + " of another pull request (" + PrReport.code(r.pullUrl()) + "), not of "
                        + PrReport.code(pull.url()));
            }
        }
        String head = rev(g.head() + "^{commit}"), tip = rev(g.baseRef() + "^{commit}");
        if (head == null || tip == null) return alone(State.UNKNOWN, Basis.NONE, "the head or the base branch is not in this checkout");
        Proc parents = git("rev-list", "--parents", "-n", "1", head);
        if (!List.of(parents.out().strip().split(" ")).contains(pull.head())) {
            return alone(State.UNKNOWN, Basis.NONE, "the pull request file names another head (" + brief(pull.head()) + ") than the commit this report reads (" + brief(head)
                    + ") or a parent of it");
        }
        if (!pull.base().equals(g.eventBase())) {
            return alone(State.UNKNOWN, Basis.NONE, "the pull request file names the base branch " + PrReport.code(pull.base()) + ", the event " + PrReport.code(g.eventBase()));
        }
        String rel = Mandate.DIR + "/" + g.id() + ".json";
        Entry atBase = entry(tip, rel), atHead = entry(head, rel);
        if (atBase != null) {
            if (atBase.file() && atHead != null && atHead.file() && atBase.id().equals(atHead.id())) return alone(State.UNKNOWN, Basis.BASE_TIP, ON_BASE);
            return alone(State.UNKNOWN, Basis.NONE, "the base branch has an entry at the mandate's path, and the pull request has another or none: the report uses the base "
                    + "branch's, and the reviews of this pull request are not read for it");
        }
        if (atHead == null || !atHead.file()) return alone(State.UNKNOWN, Basis.NONE, "the pull request does not hold the mandate as a file");

        List<Review> sorted = new ArrayList<>(reviews);
        sorted.sort(Comparator.comparingLong(Review::id));
        Map<Long, Review> latest = new HashMap<>();
        for (Review r : sorted) if (r.user() != null && kind(r, events) != Kind.COMMENT) latest.put(r.user().id(), r);
        List<Judged> out = new ArrayList<>();
        Work[] work = {null};
        int comments = 0;
        for (Review r : sorted) {
            Kind k = kind(r, events);
            if (k == Kind.COMMENT) {
                comments++;
                continue;
            }
            String who = "review " + r.id() + " by " + (r.user() == null ? "an account the host does not name" : PrReport.code(r.user().login()))
                    + (r.commit() == null ? "" : " on commit " + brief(r.commit()));
            Why why = k == Kind.APPROVAL ? approval(r, latest, events, commits, pull, g, tip, rel, atHead.id(), work) : refusal(r, k, events);
            out.add(new Judged(r.id(), r.user() == null ? null : r.user().login(), r.commit(), why.state(), who + ": " + why.text(), k == Kind.APPROVAL || k == Kind.WITHDRAWN));
        }
        Judged counts = first(out, State.SATISFIED, false);
        if (counts != null) return new Outcome(new Approval(State.SATISFIED, Basis.REVIEW, counts.reason()), out, comments);
        Judged unknown = first(out, State.UNKNOWN, false);
        if (unknown != null) {
            long more = out.stream().filter(j -> j.state() == State.UNKNOWN).count() - 1;
            return new Outcome(new Approval(State.UNKNOWN, Basis.REVIEW, "no review counts, and " + unknown.reason() + (more > 0 ? "; and " + more + " more cannot be judged" : "")),
                    out, comments);
        }
        Judged refused = first(out, State.VIOLATED, true);
        return new Outcome(new Approval(State.VIOLATED, Basis.REVIEW, refused == null ? "no review approves it yet" : "no approval counts: " + refused.reason()), out, comments);
    }

    private static Judged first(List<Judged> judged, State state, boolean approval) {
        return judged.stream().filter(j -> j.state() == state && (!approval || j.approval())).findFirst().orElse(null);
    }

    private static Kind kind(Review r, Map<Long, Dismissal> events) {
        switch (r.state()) {
            case "COMMENTED", "PENDING":
                return Kind.COMMENT;
            case "APPROVED":
                return Kind.APPROVAL;
            case "CHANGES_REQUESTED":
                return Kind.CHANGES;
            default:
                Dismissal d = events == null ? null : events.get(r.id());
                if (d == null) return Kind.DOUBT;
                if (!d.state().equals("approved")) return Kind.OTHER_WITHDRAWN;
                return d.commit() == null ? Kind.WITHDRAWN : Kind.APPROVAL;
        }
    }

    // A review that is not an approval: rows 2 to 5 of the table.
    private static Why refusal(Review r, Kind k, Map<Long, Dismissal> events) {
        return switch (k) {
            case CHANGES -> no("it asks for changes");
            case DOUBT -> doubt("the review was dismissed, and the review list does not say what it was or who dismissed it"
                    + (events == null ? " (no events file was given)" : ""));
            case OTHER_WITHDRAWN -> no("it was not an approval (" + PrReport.code(events.get(r.id()).state()) + ") and was dismissed by " + actor(events.get(r.id())));
            default -> no("dismissed by " + actor(events.get(r.id())) + ": a person withdrew it");
        };
    }

    // An approval, live or dismissed by a push: whether the reviewer's latest review lets it count, then rows 7 to 17 of the table.
    private static Why approval(Review r, Map<Long, Review> latest, Map<Long, Dismissal> events, Map<String, Commit> commits, Pull pull, Ground g, String tip,
            String rel, String blob, Work[] work) {
        Dismissal pushed = r.state().equals("DISMISSED") ? events.get(r.id()) : null;
        String note = pushed == null ? "" : "; it was dismissed by the host when commit " + brief(pushed.commit()) + " was pushed, and the host keeps the record";
        String bot = bot(r, g.bots());
        if (bot != null) return no(bot);
        String login = PrReport.code(r.user().login());
        if (r.user().id() == pull.user().id()) return no(login + " opened the pull request");
        Review last = latest.get(r.user().id());
        if (last != r) {
            Kind k = kind(last, events);
            if (k == Kind.CHANGES) return no(login + " asked for changes after approving (review " + last.id() + ")");
            if (k == Kind.DOUBT) return doubt("a later review of " + login + " (" + last.id() + ") was dismissed, and the review list does not say what it was");
            if (k == Kind.WITHDRAWN) return no("a later approval of " + login + " (review " + last.id() + ") was dismissed by " + actor(events.get(last.id())));
            if (k == Kind.OTHER_WITHDRAWN) return no("a later review of " + login + " (" + last.id() + "), which was not an approval, was dismissed by " + actor(events.get(last.id()))
                    + ": their latest decision is not an approval");
        }
        if (r.commit() == null) return doubt("the review names no commit");
        String c = r.commit();
        if (rev(c + "^{commit}") == null) return doubt("the commit the review was given on is not in this checkout: the branch was rewritten after the review");
        Proc mb = git("merge-base", tip, c);
        if (!mb.ok() || mb.out().isBlank()) return doubt("the commit the review was given on has no commit in common with the base branch");
        Entry m = entry(c, rel);
        if (m == null || !m.file()) return no("that commit does not hold the mandate" + (m == null ? "" : ": it has " + m.kind() + " there"));
        if (!m.id().equals(blob)) return no("the mandate was edited after this approval (blob " + brief(m.id()) + ", now " + brief(blob) + "): an amendment, which needs a review with the change in view");
        Proc diff = git("diff", "--raw", "--no-abbrev", "--no-renames", "--ignore-submodules=none", "-z", mb.out().strip(), c);
        if (!diff.ok()) return doubt("the change of that commit cannot be read (git diff: " + PrReport.code(diff.err().strip()) + ")");
        List<String> others = new ArrayList<>();
        int tests = 0;
        boolean mandate = false;
        String[] parts = diff.out().split("\0");
        for (int i = 0; i + 1 < parts.length; i += 2) {
            String[] meta = parts[i].substring(1).split(" ");
            String path = parts[i + 1], mode = meta[1], id = meta[3];
            if (path.equals(rel)) mandate = true;
            else if (g.locked().containsKey(path) && (mode.equals("100644") || mode.equals("100755")) && id.equals(g.locked().get(path))
                    && sdlc.util.Glob.any(g.tests(), path)) tests++;
            else others.add(path);
        }
        if (!others.isEmpty()) {
            return no("that commit holds work, files that are not the mandate nor a locked test of paths.test with its locked blob: "
                    + String.join(", ", others.stream().limit(MAX_SHOWN).map(PrReport::code).toList())
                    + (others.size() > MAX_SHOWN ? " and " + (others.size() - MAX_SHOWN) + " more" : ""));
        }
        if (!mandate) return no("that commit does not bring the mandate: it holds it as its merge base with the base branch does");
        if (work[0] == null) work[0] = work(pull.head(), tip, rel);
        Why who = author(r, work[0], commits);
        if (who != null) return who;
        return new Why(State.SATISFIED, "that commit differs from its merge base only in the mandate and " + tests + " locked test" + (tests == 1 ? "" : "s")
                + "; its mandate is blob " + brief(blob) + ", as here" + note);
    }

    // Rows 15 and 16: a commit of the work the host attributes to the reviewer, then one the commits file does not have.
    private static Why author(Review r, Work work, Map<String, Commit> commits) {
        if (work.problem() != null) return doubt(work.problem());
        if (work.commits().isEmpty()) return null;
        if (commits == null) return doubt("no commits file was given (--commits), so whether the host attributes a commit of the work to the reviewer is not known");
        List<String> missing = new ArrayList<>();
        for (String c : work.commits()) {
            Commit at = commits.get(c);
            if (at == null) missing.add(c);
            else if (at.identities().stream().anyMatch(i -> i.account() != null && i.account() == r.user().id())) {
                return no(PrReport.code(r.user().login()) + " is an author or the committer of commit " + brief(c) + " of the work, as the host attributes it");
            }
        }
        if (missing.isEmpty()) return null;
        return doubt("commit " + brief(missing.get(0)) + " of the work is not in the commits file, so who wrote it is not known"
                + (missing.size() > 1 ? " (and " + (missing.size() - 1) + " more)" : ""));
    }

    // The commits of the pull request that are not on the base branch, but those that change the mandate file alone: an approver who commits to it
    // (plan 6.4) is not a committer of the work.
    private static Work work(String pullHead, String tip, String rel) {
        Proc list = git("rev-list", "--parents", "--max-count=" + (MAX_COMMITS + 1), pullHead, "^" + tip);
        if (!list.ok()) return new Work(null, "the commits of the work cannot be listed (git rev-list: " + PrReport.code(list.err().strip()) + ")");
        List<String> lines = list.out().lines().filter(l -> !l.isBlank()).toList();
        if (lines.size() > MAX_COMMITS) return new Work(null, "the pull request has more than " + MAX_COMMITS + " commits, more than this report attributes");
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            String[] ids = line.strip().split(" ");
            Proc diff = git("diff", "--name-only", "-z", "--no-renames", "--ignore-submodules=none", ids.length > 1 ? ids[1] : Change.emptyTree(), ids[0]);
            if (!diff.ok()) return new Work(null, "the change of commit " + brief(ids[0]) + " cannot be read (git diff: " + PrReport.code(diff.err().strip()) + ")");
            if (!List.of(diff.out().split("\0")).equals(List.of(rel))) out.add(ids[0]);
        }
        return new Work(out, null);
    }

    // Row 7: why an account is not a person's, or null.
    private static String bot(Review r, List<String> bots) {
        if (r.user() == null) return "the host names no account for it";
        String login = r.user().login(), lower = login.toLowerCase(Locale.ROOT);
        if (!r.user().type().equals("User")) return "a bot account (the host gives its type as " + PrReport.code(r.user().type()) + ")";
        if (lower.endsWith("[bot]")) return "a bot account (its name ends in [bot])";
        if (COPILOT.contains(lower)) return "a Copilot account";
        if (bots.stream().anyMatch(login::equalsIgnoreCase)) return "a bot account (gates.botAccounts at the tip of the base branch lists it)";
        return null;
    }

    private static String actor(Dismissal d) {
        return d.actor() == null ? "an account the host does not name" : PrReport.code(d.actor());
    }

    private static Why no(String why) {
        return new Why(State.VIOLATED, why);
    }

    private static Why doubt(String why) {
        return new Why(State.UNKNOWN, why);
    }

    private static Proc git(String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        return Proc.runWithEnv(Ctx.root, NO_REPLACE, null, 120, cmd);
    }

    private static String rev(String expr) {
        Proc p = git("rev-parse", "--verify", "-q", expr);
        return p.ok() && !p.out().isBlank() ? p.out().strip() : null;
    }

    private static Entry entry(String tree, String path) {
        Proc p = git("ls-tree", "-z", "--full-tree", tree, "--", path);
        if (!p.ok()) return null;
        for (String line : p.out().split("\0")) {
            int tab = line.indexOf('\t');
            if (tab < 0 || !line.substring(tab + 1).equals(path)) continue;
            String[] f = line.substring(0, tab).split(" ");
            if (f.length == 3) return new Entry(f[0], f[1], f[2]);
        }
        return null;
    }

    private static String brief(String sha) {
        return sha.length() > 12 ? sha.substring(0, 12) : sha;
    }
}
