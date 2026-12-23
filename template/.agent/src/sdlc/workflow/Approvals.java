package sdlc.workflow;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.Markers;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.util.Digests;

public final class Approvals {
    public static final String BOT_MARK = "[sdlc-bot]";

    public record Result(boolean approved, String by, Docs.Doc doc, List<String> reasons, String expectedLine, Wiki.Page page) {}

    private final Workflow w;

    Approvals(Workflow w) {
        this.w = w;
    }

    static String typeName(String type) {
        return type.equals("testDesign") ? "test-design" : type;
    }

    public static String fromCli(String arg) {
        return switch (arg) {
            case "test-design", "testDesign", "test", "qa" -> "testDesign";
            case "lld", "design" -> "lld";
            case "solution", "solution-design" -> "solution";
            default -> throw new UsageException("document type must be test-design, lld or solution, not " + arg);
        };
    }

    public static String line(String key, String type, Wiki.Page p) {
        return Markers.APPROVAL_WORD + " " + key + " " + typeName(type) + " " + p.id() + "v" + p.version() + " " + hash(p.storage()).substring(0, 12);
    }

    public static String hash(String storage) {
        return Digests.sha256(storage.replaceAll(">\\s+<", "><").replaceAll("\\s+", " ").trim());
    }

    public Result check(String key, String type) {
        return check(key, type, type.equals("lld") ? typed(key) : Route.FULL);
    }

    private Result check(String key, String type, Route route) {
        List<String> reasons = new ArrayList<>();
        Docs.Doc doc = w.docs.own(key, type, !route.listed());
        if (doc == null) {
            String space = Ctx.cfg.str("confluence.publish." + type + ".space");
            if (!route.listed()) reasons.add("no " + Docs.label(type) + " titled '" + Docs.title(type, key) + "' (or for a parent issue) in space " + space);
            else reasons.add(key + " is a " + route.type() + ", which takes the one-page route: it needs its own LLD titled '" + Docs.title(type, key) + "' in space " + space
                    + (w.docs.own(key, type) == null ? "" : ", and the LLD of a parent issue does not count") + ". Write it with /story " + key);
            return new Result(false, "", null, reasons, "", null);
        }
        return checkDoc(doc, w.wiki.page(doc.id()));
    }

    public static final String ONE_PAGE = ".agent/templates/bugfix.md", SMALL_STORY = ".agent/templates/small-story.md";

    private static final String UNCHECKED = "NOT CHECKED:";

    /** The way a ticket goes. A type in gates.onePage (listed) takes one page, the LLD, with exactly one task, and no test design (onePage); a note says why not.
     *  A type in gates.onePageSmall takes it only while its page and its change are small; small: its page, or the lack of one, decided. It is listed only then. */
    public record Route(boolean listed, boolean onePage, boolean small, String type, String note) {
        static final Route FULL = new Route(false, false, false, "", "");

        String template() {
            return small ? SMALL_STORY : ONE_PAGE;
        }

        String setting() {
            return small ? "gates.onePageSmall" : "gates.onePage";
        }

        // A server did not answer. That says nothing about the ticket, so no route is named.
        static Route unchecked(String type, String what, RuntimeException e) {
            return new Route(false, false, false, type, UNCHECKED + " " + what + " could not be checked (" + e.getMessage() + "). This is not the answer that it takes the full route: try again when the server answers.");
        }

        boolean unchecked() {
            return note.startsWith(UNCHECKED);
        }
    }

    Route route(String key) {
        return route(key, null);
    }

    // tasks: the tasks of the LLD about to be published, or null for those of the ticket's own LLD page.
    Route route(String key, List<Map<String, Object>> tasks) {
        Route r = typed(key);
        if (r.small()) return smallRoute(key, r.type(), tasks);
        if (!r.listed()) return r;
        int n = tasks != null ? tasks.size() : ownTasks(key);
        return n < 2 ? r : new Route(true, false, false, r.type(), key + " is a " + r.type() + ", but its LLD has " + n + " tasks. The one-page route takes exactly one, so "
                + key + " also needs an approved test design.");
    }

    // One task that touches no limit file, unless the team is on the full route already or a solution design governs the story.
    // Every lookup must answer: one that failed is no sign that there is nothing.
    private Route smallRoute(String key, String type, List<Map<String, Object>> draft) {
        String full, storage = null;
        try {
            full = chosen(key, draft != null);
            Docs.Doc page = full != null || draft != null ? null : w.docs.own(key, "lld", false);
            if (page != null) storage = w.wiki.page(page.id()).storage();
        } catch (RuntimeException e) {
            return Route.unchecked(type, "whether " + key + " is small enough for one page", e);
        }
        try {
            if (full == null) {
                String big = null;
                if (draft != null) big = SmallStory.outgrown(key, draft);
                else if (storage != null) big = SmallStory.outgrown(key, Tasks.parseStorage(storage));
                return big == null ? new Route(true, true, true, type, "")
                        : new Route(false, false, true, type, key + " is a " + type + ", but " + big + ", so " + key
                                + (SmallStory.needsTestDesign() ? " also needs an approved test design." : " takes the full route."));
            }
        } catch (RuntimeException e) {
            full = "whether it is small could not be checked (" + e.getMessage() + ")";
        }
        return new Route(false, false, false, type, key + " takes the full route, a test design and an LLD: " + full + ".");
    }

    // What puts a story on the full route before its page is read; null when nothing does.
    private String chosen(String key, boolean ownPage) {
        Map<String, Object> state = Work.state(key);
        if (!Work.tasks(state).isEmpty() && !"one-page".equals(state.get("route"))) return "its tasks were made on it";
        List<String> parents = w.issues.parents(key), keys = new ArrayList<>(List.of(key));
        keys.addAll(parents);
        Docs.Doc tests = w.docs.first(keys, "testDesign");
        if (tests != null) return "the test design '" + tests.title() + "' counts for it";
        Docs.Doc design = ownPage || w.docs.own(key, "lld", false) != null ? null : w.docs.first(parents, "lld");
        if (design != null) return "the LLD of a parent issue, '" + design.title() + "', counts for it";
        Docs.Doc solution = w.docs.solution(keys, null);
        if (solution != null) return "the solution design '" + solution.title() + "' governs it";
        String unseen = w.docs.unseenSpace();
        return unseen == null ? null : "whether it is small could not be checked (" + unseen + ")";
    }

    // Only while the LLD's approval is required: the one page is then the ticket's only approval. With no list the tracker is not asked.
    private Route typed(String key) {
        List<String> types = Ctx.cfg.list("gates.onePage"), small = Ctx.cfg.list("gates.onePageSmall");
        if (types.isEmpty() && small.isEmpty() || !Ctx.cfg.str("gates.lld", "required").equals("required")) return Route.FULL;
        String type;
        try {
            type = w.issues.type(key);
        } catch (RuntimeException e) {
            return Route.unchecked("", "the type of " + key + " in Jira", e);
        }
        if (type == null || type.isBlank()) return new Route(false, false, false, "", "Jira gives no type for " + key + ", so it takes the full route: a test design and an LLD.");
        if (small.stream().anyMatch(type.strip()::equalsIgnoreCase)) return new Route(false, false, true, type.strip(), "");
        return types.stream().anyMatch(type.strip()::equalsIgnoreCase) ? new Route(true, true, false, type.strip(), "") : new Route(false, false, false, type, "");
    }

    private int ownTasks(String key) {
        Docs.Doc d = w.docs.own(key, "lld", false);
        if (d == null) return 0;
        try {
            return Tasks.parseStorage(w.wiki.page(d.id()).storage()).size();
        } catch (UsageException e) {
            return 0;
        }
    }

    static String notNeeded(String key, Route route) {
        String draft = ".sdlc/" + key + "/drafts/lld.md";
        String small = !route.small() ? "" : "It is small while all of this holds: its own LLD has exactly one task; the change touches no " + SmallStory.LIMITS
                + " (paths.fullRoute and paths.ask in .agent/sdlc.yml, and the contracts of the catalog); no solution design governs it. docs publish and tasks create check the page,"
                + " and the pull request gate checks the real change.\n";
        return "NOT NEEDED: " + key + " is a " + route.type() + ", which takes the one-page route " + (route.small() ? "while it is small " : "") + "(" + route.setting() + " in .agent/sdlc.yml): no test design.\n"
                + small + "Write one page from " + route.template() + " to " + draft + ", with exactly one task. Put your open questions to a person before the first publish.\n"
                + "Publish it with: java .agent/Sdlc.java docs publish " + key + " lld --file " + draft + "\n"
                + "A person approves that page; it is the ticket's only approval. /story " + key + " takes the ticket from here to its pull request, before and after that approval."
                + (route.small() ? "\nIf the story turns out bigger, stop and take the full route: /test-design " + key : "");
    }

    Result checkDoc(Docs.Doc doc, Wiki.Page page) {
        String type = doc.type();
        if (!doc.id().equals(page.id()) || !doc.title().equalsIgnoreCase(page.title()) || !doc.space().equalsIgnoreCase(page.space())
                || type.equals("solution") && !doc.ours()) {
            return new Result(false, "", doc, List.of("the page does not match the expected title and space for " + doc.key()), "", page);
        }
        List<String> reasons = new ArrayList<>();
        String expected = line(doc.key(), type, page);
        List<String> approvers = doc.ours() ? Ctx.cfg.list("gates.approvers." + type) : List.of();
        List<String> bots = Ctx.cfg.list("gates.botAccounts");
        boolean selfApproval = Ctx.cfg.bool("gates.allowSelfApproval", false);
        for (IssueTracker.Comment c : w.issues.comments(doc.key())) {
            String body = c.body();
            if (!body.contains(Markers.APPROVAL_WORD) || body.contains(BOT_MARK)) continue;
            String id = c.authorId();
            boolean matches = body.lines().map(Approvals::plain).anyMatch(expected::equals);
            boolean sameDoc = body.contains(" " + typeName(type) + " ");
            if (!sameDoc) continue;
            if (!matches) reasons.add("comment by " + c.authorName() + " approves another version of the page (now v" + page.version() + ")");
            else if (bots.contains(id)) reasons.add("comment by bot account " + id + " does not count");
            else if (!approvers.isEmpty() && !approvers.contains(id)) reasons.add("comment by " + c.authorName() + " (" + id + "): not in gates.approvers." + type);
            else if (!selfApproval && sameAccount(id, page.author())) reasons.add("comment by " + c.authorName() + ": the person who saved this version of the page cannot approve it; "
                    + "someone else approves (or set gates.allowSelfApproval: true)");
            else if (c.edited()) reasons.add("comment by " + c.authorName() + " was edited; post a fresh one");
            else return new Result(true, c.authorName() + " on " + c.created(), doc, reasons, expected, page);
        }
        if (reasons.isEmpty()) reasons.add("no approval comment yet");
        return new Result(false, "", doc, reasons, expected, page);
    }

    record Earlier(int version, String by) {}

    /** The newest earlier version of the page that a comment of an approver names, or null: what a new version is compared with.
     *  Only a pointer for the approver: the text of that version is not checked here, the gate checks the live page. */
    Earlier earlier(String key, String type, Wiki.Page page) {
        Pattern line = Pattern.compile(Pattern.quote(Markers.APPROVAL_WORD + " " + key + " " + typeName(type) + " " + page.id()) + "v(\\d{1,9}) [0-9a-f]{12}");
        List<String> approvers = Ctx.cfg.list("gates.approvers." + type), bots = Ctx.cfg.list("gates.botAccounts");
        Earlier found = null;
        for (IssueTracker.Comment c : w.issues.comments(key)) {
            if (c.body().contains(BOT_MARK) || c.edited() || bots.contains(c.authorId()) || !approvers.isEmpty() && !approvers.contains(c.authorId())) continue;
            if (!Ctx.cfg.bool("gates.allowSelfApproval", false) && sameAccount(c.authorId(), page.author())) continue;
            for (String l : c.body().lines().map(Approvals::plain).toList()) {
                Matcher m = line.matcher(l);
                if (!m.matches()) continue;
                int v = Integer.parseInt(m.group(1));
                if (v < page.version() && (found == null || v > found.version())) found = new Earlier(v, c.authorName());
            }
        }
        return found;
    }

    public static boolean sameAccount(String approver, String pageAuthor) {
        return approver != null && pageAuthor != null && !approver.isBlank() && approver.equalsIgnoreCase(pageAuthor.strip());
    }

    public static String plain(String line) {
        return line.replaceAll("\\{(noformat|code)(:[^}]*)?\\}|`", "").strip();
    }

    String statusLine(Docs.Doc doc, Wiki.Page page) {
        try {
            // Label the exact copy in sources. A second lookup can find a later version.
            Result r = checkDoc(doc, page);
            return r.approved() ? "APPROVED by " + r.by() : "NOT APPROVED (" + String.join("; ", r.reasons()) + ")";
        } catch (RuntimeException e) {
            return "approval unknown (" + e.getMessage() + ")";
        }
    }

    Result gate(String key, String type) {
        return gate(key, type, Route.FULL);
    }

    // A null result stops the caller. Otherwise use the same page we just checked.
    Result gate(String key, String type, Route route) {
        String mode = Ctx.cfg.str("gates." + type, "required");
        if (mode.equals("off")) {
            Docs.Doc doc = w.docs.own(key, type);
            return new Result(false, "", doc, List.of(), "", doc == null ? null : w.wiki.page(doc.id()));
        }
        return decide(key, type, mode, check(key, type, route));
    }

    boolean allowsSolution(Docs.Doc doc, Wiki.Page page) {
        String mode = Ctx.cfg.str("gates.solution", "required");
        if (mode.equals("off")) return true;
        return decide(doc.key(), "solution", mode, checkDoc(doc, page)) != null;
    }

    private Result decide(String key, String type, String mode, Result r) {
        if (r.approved()) {
            w.console.out(Docs.label(type) + " of " + r.doc().key() + " APPROVED by " + r.by());
            return r;
        }
        w.console.err(Docs.label(type) + " of " + key + " is NOT approved: " + String.join("; ", r.reasons()));
        if (!r.expectedLine().isEmpty()) w.console.err("The approver posts this line as a new Jira comment on " + r.doc().key() + ":\n    " + r.expectedLine());
        if (mode.equals("optional")) {
            w.console.err("(gates." + type + " is optional: continuing)");
            return r;
        }
        return null;
    }

    public int cli(String action, String key, String type) {
        if (action.equals("line")) {
            Docs.Doc d = w.docs.own(key, type);
            if (d == null) throw new UsageException("no published " + Docs.label(type) + " for " + key);
            return w.console.done(line(d.key(), type, w.wiki.page(d.id())));
        }
        Route route = type.equals("solution") ? Route.FULL : route(key);
        if (type.equals("testDesign") && route.onePage()) return w.console.done(notNeeded(key, route));
        Result r;
        try {
            r = inspect(key, type, route);
        } catch (RuntimeException e) {
            if (!route.unchecked()) throw e;
            return w.console.fail(route.note());
        }
        if (r.approved()) return w.console.done("APPROVED: " + Docs.label(type) + " v" + r.page().version() + " of " + r.doc().key() + " by " + r.by());
        if (!route.note().isEmpty()) w.console.err(route.note());
        w.console.err("NOT APPROVED: " + String.join("; ", r.reasons()));
        if (!r.expectedLine().isEmpty()) w.console.err("Line to post on " + r.doc().key() + ":\n    " + r.expectedLine());
        if (r.doc() == null && !type.equals("solution") && !route.unchecked()) {
            String next = next(key, type, r, route);
            if (!next.isEmpty()) w.console.err(next);
        }
        return 1;
    }

    // Reuse a known type only within this command. Keep the normal lookup after a failed read.
    private Result inspect(String key, String type, Route route) {
        return type.equals("lld") && !route.type().isEmpty() ? check(key, type, route) : check(key, type);
    }

    /** The line that ends docs publish of an LLD on a route its page decides. */
    String afterPublish(String key, Docs.Doc lld, Wiki.Page page, Route route) {
        return route.onePage() ? "Next for " + key + ": a person approves the page, then /story " + key + "." : next(key, "lld", checkDoc(lld, page), route);
    }

    // The steps of the flow still open for a ticket, in order, as the gates are set: test design, LLD (tasks come from it), then /feature.
    // On the one-page route one command takes all of them.
    private String next(String key, String type, Result known, Route route) {
        if (route.onePage()) return "Next for " + key + ": /story " + key + " (" + key + " is a " + route.type() + ", which takes the one-page route: one page from " + route.template()
                + " with exactly one task, and no test design).";
        List<String> steps = new ArrayList<>();
        try {
            for (String t : List.of("testDesign", "lld")) {
                String mode = Ctx.cfg.str("gates." + t, "required");
                if (t.equals("testDesign") && mode.equals("off")) continue;
                Result r = t.equals(type) ? known : inspect(key, t, route);
                if (r.doc() == null) steps.add(t.equals("testDesign") ? "/test-design " + key : "/design " + key);
                else if (!r.approved() && mode.equals("required")) steps.add("a person approves the " + (t.equals("lld") ? "LLD" : "test design"));
            }
        } catch (RuntimeException e) {
            return "";
        }
        steps.add("/feature " + key);
        return "Next for " + key + ": " + String.join(", then ", steps) + ".";
    }
}
