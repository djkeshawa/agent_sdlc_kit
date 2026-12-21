package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import sdlc.check.HostFiles.Commit;
import sdlc.check.HostFiles.Dismissal;
import sdlc.check.HostFiles.Pull;
import sdlc.check.HostFiles.Review;
import sdlc.check.MandateVerdict.Entry;
import sdlc.check.MandateVerdict.State;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.UsageException;
import sdlc.mandate.Mandate;
import sdlc.util.Glob;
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
    static final String CLASH = "the review list shows it as an approval that stands, and the events file says it was dismissed: the two were not read at one moment";
    private static final String PROBE = "-sdlc-any-";
    static final int MAX_SHOWN = 5;
    public static final int MAX_COMMITS = 1_000;
    private static final Map<String, String> NO_REPLACE = Map.of("GIT_NO_REPLACE_OBJECTS", "1");
    private static final Set<String> COPILOT = Set.of("copilot", "copilot-pull-request-reviewer", "copilot-swe-agent", "github-copilot");

    public String word() {
        return state.word;
    }

    // What the reviews are judged against: the base branch's ref and the event's name for it, the commit the report reads, the mandate's id and its
    // locks as the report reads them, and from the rules at the tip of the base branch paths.test, the paths whose files are not tests by themselves
    // (code: paths.main, see claimed(); kept: paths.protected and paths.ask together, see kept()) and gates.botAccounts.
    public record Ground(String baseRef, String eventBase, String head, String id, Map<String, String> locked, List<String> tests, List<String> code,
            List<String> kept, List<String> bots) {}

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

    private enum Kind { COMMENT, APPROVAL, CHANGES, DOUBT, CLASH, WITHDRAWN, OTHER_WITHDRAWN }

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
        String cut = shallow();
        if (cut != null) return alone(State.UNKNOWN, Basis.NONE, cut);
        String head = rev(g.head() + "^{commit}"), tip = rev(g.baseRef() + "^{commit}");
        if (head == null || tip == null) return alone(State.UNKNOWN, Basis.NONE, "the head or the base branch is not in this checkout");
        String not = notTheHead(pull.head(), head, tip);
        if (not != null) return alone(State.UNKNOWN, Basis.NONE, not);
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
        Evidence evidence = new Evidence(g, tip, rel, atHead.id());
        int comments = 0;
        for (Review r : sorted) {
            Kind k = kind(r, events);
            if (k == Kind.COMMENT) {
                comments++;
                continue;
            }
            String who = "review " + r.id() + " by " + (r.user() == null ? "an account the host does not name" : PrReport.code(r.user().login()))
                    + (r.commit() == null ? "" : " on commit " + Git.shortId(r.commit()));
            Why why = k == Kind.APPROVAL ? evidence.approval(r, latest, events, commits, pull) : refusal(r, k, events);
            out.add(new Judged(r.id(), r.user() == null ? null : r.user().login(), r.commit(), why.state(), who + ": " + why.text(),
                    k == Kind.APPROVAL || k == Kind.WITHDRAWN || k == Kind.CLASH));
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

    // The pull request's head as the host names it must be the commit the report reads, or the second parent of the merge the host made of it:
    // a merge of two parents whose first is on the base branch. With any other head the commits of the work would be listed from a commit that
    // is not what the report judges, a push during the run among them. Null where it is.
    private static String notTheHead(String named, String head, String tip) {
        if (rev(named + "^{commit}") == null) return "the pull request file names the head " + Git.shortId(named) + ", which is not in this checkout";
        if (git("merge-base", "--is-ancestor", named, tip).ok()) {
            return "the pull request file names the head " + Git.shortId(named) + ", which is on the base branch already: there is no work to attribute from it, and the "
                    + "report reads " + Git.shortId(head);
        }
        if (named.equals(head)) return null;
        String[] ids = git("rev-list", "--parents", "-n", "1", head, "--").out().strip().split(" ");
        if (ids.length == 3 && ids[2].equals(named) && git("merge-base", "--is-ancestor", ids[1], tip).ok()) return notTheMerge(head, ids[1], named);
        return "the pull request file names another head (" + Git.shortId(named) + ") than the commit this report reads (" + Git.shortId(head) + "), which is not the merge of that "
                + "head into the base branch either: the branch may have been pushed during the run";
    }

    // The host's merge is the merge git makes of the two parents, with no line of anybody's own. Git redoes it (merge-tree --write-tree)
    // and the two trees must be one. The redo never reads the .gitattributes of the checkout, which are the pull request's: merge=union
    // there would make a merge of what git refuses to merge. A host may read the base branch's .gitattributes or none, so the merge may be
    // either of those two. A git that cannot redo it (--attr-source is of git 2.41) reads the combined diff, which is empty where every
    // line is a line of a parent. That diff is not empty for some merges git makes by itself (two changes a line apart), so there the
    // reason says that this git cannot tell, and blames nobody. Null where it is the host's merge.
    private static String notTheMerge(String head, String first, String named) {
        String merge = "the commit this report reads (" + Git.shortId(head) + ") is a merge of the pull request's head " + Git.shortId(named);
        // the tree of no file, which git knows without storing it: attributes read from it are none
        String tree = rev(head + "^{tree}"), none = git("hash-object", "-t", "tree", "--stdin").out().strip();
        Proc redo = null;
        boolean clean = false;
        for (String attributes : List.of(none, first)) {
            redo = redo(first, named, attributes);
            // git answers 1 for a conflict and for commits it cannot read: only a conflict comes with a tree
            String made = redo.code() == 0 || redo.code() == 1 ? redo.out().lines().findFirst().orElse("").strip() : "";
            if (!made.matches("[0-9a-f]{40}([0-9a-f]{24})?")) {
                // 129 is git's answer to an option it does not know: an older git, which reads the combined diff
                if (redo.code() == 129) {
                    Proc own = git("diff-tree", "--cc", "-p", "--no-commit-id", "--no-ext-diff", "--no-textconv", head, "--");
                    if (own.ok() && own.out().isBlank()) return null;
                }
                return merge + ", and the merge could not be redone to tell whether it holds lines of its own (" + (redo.code() == 129 ? "this git does not know "
                        + "git --attr-source merge-tree --write-tree, which git 2.41 and newer do" : PrReport.code(redo.err().lines().findFirst().orElse("").strip())) + ")";
            }
            if (redo.code() == 0 && made.equals(tree)) return null;
            clean |= redo.code() == 0;
        }
        if (clean) {
            return merge + " that is not the merge git makes of the two: it holds lines of its own, or lacks some of theirs, or the host merged them in another way "
                    + "than this git does; nobody is named as the author of the difference";
        }
        return merge + " where git itself meets a conflict: it was made by hand, or the host merges in another way than this git does; nobody is named as the "
                + "author of its lines";
    }

    // The merge git makes of the two commits, by merge-tree --write-tree: code 0 and the tree's id, code 1 and a tree's id where the two
    // conflict, another answer where this git cannot do it. The attributes of the merge are read from the given tree alone. Git writes the
    // merged tree into a folder of its own, which is thrown away; the checkout's object store is that folder's alternate, where git writes
    // no object.
    private static Proc redo(String first, String named, String attributes) {
        Proc store = git("rev-parse", "--path-format=absolute", "--git-path", "objects");
        if (!store.ok() || store.out().isBlank()) return new Proc(2, "", store.err());
        try (var temps = new Scratch.Temps()) {
            Path tmp = temps.dir("merge");
            // a line of the alternates file, in git's quotes: a path may hold a : or a ;, which would end it in GIT_ALTERNATE_OBJECT_DIRECTORIES
            String line = '"' + store.out().strip().replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + '"';
            Files.createDirectories(tmp.resolve("info"));
            Files.writeString(tmp.resolve("info").resolve("alternates"), line + "\n");
            Map<String, String> env = new HashMap<>(NO_REPLACE);
            env.put("GIT_OBJECT_DIRECTORY", tmp.toString());
            return Proc.runWithEnv(Ctx.root, env, null, 120, "git", "--attr-source=" + attributes, "merge-tree", "--write-tree", "--no-messages", first, named);
        } catch (IOException e) {
            return new Proc(2, "", "no folder for the redo among the temporary files: " + e.getMessage());
        }
    }

    // The rule lists the commits of the work and of each review from the history. A checkout fetched with a depth ends that list early and says
    // nothing: a commit the reviewer wrote would not be met. So a shallow checkout is unknown before anything is read; null where it is whole.
    private static String shallow() {
        Proc p = git("rev-parse", "--is-shallow-repository");
        String said = p.ok() ? p.out().strip() : "";
        if (said.equals("false")) return null;
        if (said.equals("true")) {
            return "this checkout is shallow: its history was not fetched whole, and this rule reads the commits of the work and of each review from it (actions/checkout "
                    + "needs fetch-depth: 0)";
        }
        return "git does not say whether this checkout holds its whole history (git rev-parse --is-shallow-repository), and this rule needs it whole";
    }

    private static Judged first(List<Judged> judged, State state, boolean approval) {
        return judged.stream().filter(j -> j.state() == state && (!approval || j.approval())).findFirst().orElse(null);
    }

    private static Kind kind(Review r, Map<Long, Dismissal> events) {
        return switch (r.state()) {
            case "COMMENTED", "PENDING" -> Kind.COMMENT;
            // The review list shows it live and the events say it was dismissed: the two files were fetched at different moments.
            case "APPROVED" -> events != null && events.containsKey(r.id()) ? Kind.CLASH : Kind.APPROVAL;
            case "CHANGES_REQUESTED" -> Kind.CHANGES;
            default -> {
                Dismissal d = events == null ? null : events.get(r.id());
                if (d == null) yield Kind.DOUBT;
                if (!d.state().equals("approved")) yield Kind.OTHER_WITHDRAWN;
                yield d.commit() == null ? Kind.WITHDRAWN : Kind.APPROVAL;
            }
        };
    }

    // A review that is not an approval: rows 2 to 5 of the table.
    private static Why refusal(Review r, Kind k, Map<Long, Dismissal> events) {
        return switch (k) {
            case CHANGES -> no("it asks for changes");
            case DOUBT -> doubt("the review was dismissed, and the review list does not say what it was or who dismissed it"
                    + (events == null ? " (no events file was given)" : ""));
            case CLASH -> doubt(CLASH);
            case OTHER_WITHDRAWN -> no("it was not an approval (" + PrReport.code(events.get(r.id()).state()) + ") and was dismissed by " + actor(events.get(r.id())));
            default -> no("dismissed by " + actor(events.get(r.id())) + ": a person withdrew it");
        };
    }

    // Only immutable commit evidence is shared between reviewers of this pull request.
    // Their identity, later reviews, dismissals and authorship are judged separately.
    private static final class Evidence {
        private final Ground g;
        private final String tip, rel, blob;
        private final Map<String, Why> changes = new HashMap<>();
        private Work work;
        private TreeSet<String> paths;

        Evidence(Ground g, String tip, String rel, String blob) {
            this.g = g;
            this.tip = tip;
            this.rel = rel;
            this.blob = blob;
        }

        // An approval, live or dismissed by a push: whether the reviewer's latest review lets it count, then rows 7 to 17 of the table.
        Why approval(Review r, Map<Long, Review> latest, Map<Long, Dismissal> events, Map<String, Commit> commits, Pull pull) {
            Dismissal pushed = r.state().equals("DISMISSED") ? events.get(r.id()) : null;
            String note = pushed == null ? "" : "; it was dismissed by the host when commit " + Git.shortId(pushed.commit()) + " was pushed, and the host keeps the record";
            String bot = bot(r, g.bots());
            if (bot != null) return no(bot);
            String login = PrReport.code(r.user().login());
            if (r.user().id() == pull.user().id()) return no(login + " opened the pull request");
            Review last = latest.get(r.user().id());
            if (last != r) {
                Kind k = kind(last, events);
                if (k == Kind.CHANGES) return no(login + " asked for changes after approving (review " + last.id() + ")");
                if (k == Kind.DOUBT) return doubt("a later review of " + login + " (" + last.id() + ") was dismissed, and the review list does not say what it was");
                if (k == Kind.CLASH) return doubt("a later approval of " + login + " (review " + last.id() + "): " + CLASH);
                if (k == Kind.WITHDRAWN) return no("a later approval of " + login + " (review " + last.id() + ") was dismissed by " + actor(events.get(last.id())));
                if (k == Kind.OTHER_WITHDRAWN) return no("a later review of " + login + " (" + last.id() + "), which was not an approval, was dismissed by " + actor(events.get(last.id()))
                        + ": their latest decision is not an approval");
            }
            if (r.commit() == null) return doubt("the review names no commit");
            Why change = changes.computeIfAbsent(r.commit(), this::change);
            if (change.state() != State.SATISFIED) return change;
            if (work == null) work = work(pull.head(), tip, rel);
            Why who = author(r, work, commits);
            return who != null ? who : new Why(State.SATISFIED, change.text() + note);
        }

        private Why change(String c) {
            if (rev(c + "^{commit}") == null) return doubt("the commit the review was given on is not in this checkout: the branch was rewritten after the review");
            Proc mb = git("merge-base", tip, c);
            if (!mb.ok() || mb.out().isBlank()) return doubt("the commit the review was given on has no commit in common with the base branch");
            Entry m = entry(c, rel);
            if (m == null || !m.file()) return no("that commit does not hold the mandate" + (m == null ? "" : ": it has " + m.kind() + " there"));
            if (!m.id().equals(blob)) return no("the mandate was edited after this approval (blob " + Git.shortId(m.id()) + ", now " + Git.shortId(blob) + "): an amendment, which needs a review with the change in view");
            Proc diff = git("diff", "--raw", "--no-abbrev", "--no-renames", "--ignore-submodules=none", "-z", mb.out().strip(), c, "--");
            if (!diff.ok()) return doubt("the change of that commit cannot be read (git diff: " + PrReport.code(diff.err().strip()) + ")");
            List<String> others = new ArrayList<>(), tests = new ArrayList<>(), claimed = new ArrayList<>(), kept = new ArrayList<>(), odd = new ArrayList<>();
            boolean mandate = false;
            String[] parts = diff.out().split("\0");
            for (int i = 0; i + 1 < parts.length; i += 2) {
                String[] meta = parts[i].substring(1).split(" ");
                String path = parts[i + 1], mode = meta[1], id = meta[3];
                if (path.equals(rel)) mandate = true;
                else if (g.locked().containsKey(path) && (mode.equals("100644") || mode.equals("100755")) && id.equals(g.locked().get(path))
                        && Glob.any(g.tests(), path)) (!plain(path) ? odd : kept(path) ? kept : claimed(path) ? claimed : tests).add(path);
                else others.add(path);
            }
            if (!others.isEmpty()) return no("that commit holds work, files that are not the mandate nor a locked test of paths.test with its locked blob: " + shown(others));
            if (!odd.isEmpty()) {
                return no("that commit holds work: " + shown(odd) + ", locked as a test, has a name that is not plain ASCII (a character beyond U+007E, one that is not "
                        + "shown, or a \\), which a file system or a glob may read as another name, so it is never a test beside the mandate; approve a commit of the "
                        + "mandate alone, or of the mandate and tests with plain names");
            }
            if (!kept.isEmpty()) {
                return no("that commit holds work: " + shown(kept) + ", locked as a test, lies under a path of the protected files or of the files to ask about, which is "
                        + "never a test beside the mandate; approve a commit of the mandate alone, or of the mandate and tests that lie nowhere else");
            }
            if (!claimed.isEmpty()) {
                return no("that commit holds work: " + shown(claimed) + ", locked as a test, lies under a path of the code, where the base branch keeps no test among them; "
                        + "approve a commit of the mandate alone, or of the mandate and tests that lie nowhere else");
            }
            if (!mandate) return no("that commit does not bring the mandate: it holds it as its merge base with the base branch does");
            return new Why(State.SATISFIED, "that commit differs from its merge base only in the mandate and " + tests.size() + " locked test" + (tests.size() == 1 ? "" : "s")
                    + (tests.isEmpty() ? "" : " (" + shown(tests) + ")") + "; its mandate is blob " + Git.shortId(blob) + ", as here");
        }

        // Regular files on the base branch, listed once if needed. None when the tree cannot be read.
        private TreeSet<String> paths() {
            if (paths != null) return paths;
            paths = new TreeSet<>();
            Proc ls = git("ls-tree", "-r", "-z", "--full-tree", tip);
            if (ls.ok()) for (String line : ls.out().split("\0")) {
                int tab = line.indexOf('\t');
                if (tab > 0 && (line.startsWith("100644 ") || line.startsWith("100755 "))) paths.add(line.substring(tab + 1));
            }
            return paths;
        }

        // A locked file of paths.test under a path of the protected files or of the files to ask about (.agent/src/test/X.java is a file of the
        // kit, .claude/skills/__tests__/SKILL.md an agent skill) is never a test for this rule, in any letter case, whatever the base branch keeps.
        // The name is plain ASCII here, so lower case is all a file system that ignores letter case makes of it.
        private boolean kept(String path) {
            String lower = path.toLowerCase(Locale.ROOT);
            for (String glob : g.kept()) {
                if (Glob.any(List.of(glob), path) || Glob.any(List.of(glob.toLowerCase(Locale.ROOT)), lower)) return true;
            }
            return false;
        }

        // A locked file of paths.test that a glob of the code takes too is not a test for this rule: src/main/java/src/test/X.java matches
        // **/src/test/** and is code that the build compiles. It is one only where the repository lays its tests among its code already (src/**
        // beside **/*.test.ts): where the glob takes everything below a folder, and under that very folder the base tip keeps a regular file of
        // paths.test. A file under another folder (a fixture project of the tests such as src/it/case/src/main/App.java, another module), a
        // link and a file the glob names by its name say nothing. A glob that takes the path only when letter case is ignored takes it for
        // good: on a file system that ignores case SRC/MAIN is src/main.
        private boolean claimed(String path) {
            String lower = path.toLowerCase(Locale.ROOT);
            for (String glob : g.code()) {
                List<String> one = List.of(glob);
                if (Glob.any(one, path) ? !among(one, path) : Glob.any(List.of(glob.toLowerCase(Locale.ROOT)), lower)) return true;
            }
            return false;
        }

        private boolean among(List<String> glob, String path) {
            // Use the first folder where every name matches. If only the file itself
            // matches, the base must hold a test below that exact name.
            String folder = path + "/";
            for (int i = path.indexOf('/'); i >= 0; i = path.indexOf('/', i + 1)) {
                String prefix = path.substring(0, i + 1);
                if (Glob.any(glob, prefix + PROBE)) {
                    folder = prefix;
                    break;
                }
            }
            for (String file : paths().tailSet(folder)) {
                if (!file.startsWith(folder)) break;
                if (plain(file) && Glob.any(glob, file) && Glob.any(g.tests(), file)) return true;
            }
            return false;
        }
    }

    private static String shown(List<String> paths) {
        return String.join(", ", paths.stream().limit(MAX_SHOWN).map(PrReport::code).toList()) + (paths.size() > MAX_SHOWN ? " and " + (paths.size() - MAX_SHOWN) + " more" : "");
    }

    // A name that a glob or a file system may read as another name is no test for this rule. A glob reads \ as /, and a line break in a name
    // ends what ** takes, so src/** would not take src/evil<U+2028>x.test.ts while **/*.test.ts does. A file system that ignores letter
    // case reads the long s (U+017F) as s, drops a soft hyphen (U+00AD) and thousands of other characters that are not shown, and reads
    // one written form of a letter as another. No list of those is whole, so only a name of plain ASCII (U+0020 to U+007E, without \) is
    // one this rule reads as every file system does, but for its letter case.
    private static boolean plain(String path) {
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < ' ' || c > '~' || c == '\\') return false;
        }
        return true;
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
                return no(PrReport.code(r.user().login()) + " is an author or the committer of commit " + Git.shortId(c) + " of the work, as the host attributes it");
            }
        }
        if (missing.isEmpty()) return null;
        return doubt("commit " + Git.shortId(missing.get(0)) + " of the work is not in the commits file, so who wrote it is not known"
                + (missing.size() > 1 ? " (and " + (missing.size() - 1) + " more)" : ""));
    }

    // The commits of the pull request that are not on the base branch, but those that change the mandate file alone: an approver who commits to it
    // (plan 6.4) is not a committer of the work.
    private static Work work(String pullHead, String tip, String rel) {
        Proc list = git("rev-list", "--parents", "--max-count=" + (MAX_COMMITS + 1), pullHead, "^" + tip, "--");
        if (!list.ok()) return new Work(null, "the commits of the work cannot be listed (git rev-list: " + PrReport.code(list.err().strip()) + ")");
        List<String[]> commits = list.out().lines().filter(l -> !l.isBlank()).map(l -> l.strip().split(" ", 3)).toList();
        if (commits.size() > MAX_COMMITS) return new Work(null, "the pull request has more than " + MAX_COMMITS + " commits, more than this report attributes");
        String[] rows = commits.size() > 1 ? changes(commits) : null;
        List<String> out = new ArrayList<>();
        for (int i = 0; i < commits.size(); i++) {
            String[] ids = commits.get(i);
            if (rows != null && (rows[i].equals(ids[0]) || rows[i].startsWith(ids[0] + "\0\n"))) {
                if (!rows[i].equals(ids[0] + "\0\n" + rel)) out.add(ids[0]);
                continue;
            }
            Proc diff = git("diff", "--name-only", "-z", "--no-renames", "--ignore-submodules=none", ids.length > 1 ? ids[1] : Change.emptyTree(), ids[0], "--");
            if (!diff.ok()) return new Work(null, "the change of commit " + Git.shortId(ids[0]) + " cannot be read (git diff: " + PrReport.code(diff.err().strip()) + ")");
            if (!List.of(diff.out().split("\0")).equals(List.of(rel))) out.add(ids[0]);
        }
        return new Work(out, null);
    }

    // Compare each commit with just its first parent, including merges. An empty path
    // separates records and cannot appear in a name. Retry individually on limits or incomplete output.
    private static String[] changes(List<String[]> commits) {
        StringBuilder pairs = new StringBuilder();
        for (String[] ids : commits) pairs.append(ids[0]).append(ids.length > 1 ? " " + ids[1] : "").append('\n');
        Proc diff = Proc.runWithEnv(Ctx.root, NO_REPLACE, pairs.toString(), 120, "git", "diff-tree", "--stdin", "-r", "--root", "--always",
                "--name-only", "-z", "--format=tformat:%x00%H", "--no-renames", "--ignore-submodules=none", "--no-ext-diff", "--no-textconv");
        String s = diff.out();
        if (!diff.ok() || !diff.err().isEmpty() || s.length() < 2 || !s.startsWith("\0") || !s.endsWith("\0")) return null;
        String[] rows = s.substring(1, s.length() - 1).split("\0\0", -1);
        return rows.length == commits.size() ? rows : null;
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
        return Entry.find(git("ls-tree", "-z", "--full-tree", tree, "--", path), path);
    }
}
