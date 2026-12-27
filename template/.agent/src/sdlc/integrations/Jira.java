package sdlc.integrations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Markers;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.util.Http;
import sdlc.util.Json;
import sdlc.workflow.IssueTracker;

public final class Jira implements IssueTracker {
    // A search reads pages of at most PAGE issues, and at most MOST_PAGES of them: a server that never says "last" cannot keep it reading.
    private static final int PAGE = 200, MOST_PAGES = 50, MOST_CHILDREN = 1000;

    // What a call to Jira answers. The self tests give their own in place of HTTP.
    public interface Transport {
        Object call(String method, String path, Object body);

        default void pause(long seconds) {
            try {
                Thread.sleep(seconds * 1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Http.ApiException(0, "interrupted");
            }
        }
    }

    // How long one command waits in all for a Jira that is busy; a hook has less, as it holds up the agent's turn and is ended after 30 s.
    private static final int MOST_WAIT = 60, MOST_WAIT_IN_HOOK = 5;
    // Tries without a Retry-After: after 1, 2 and 4 seconds.
    private static final int SHORT_TRIES = 3;

    private final Config cfg;
    private final Transport transport;
    private int mostWait = MOST_WAIT;
    private long waited;
    private final String epic;
    private final String parentFields;

    public Jira(Config cfg) {
        this(cfg, null);
    }

    public Jira(Config cfg, Transport transport) {
        this.cfg = cfg;
        this.transport = transport != null ? transport : (method, path, body) -> Http.json(method, cfg.serviceUrl("jira") + path, auth(), body);
        epic = cfg.str("jira.epicLinkField");
        parentFields = epic.isBlank() ? "parent" : "parent," + epic;
    }

    private String auth() {
        String token = Ctx.need("JIRA_TOKEN", "Jira API token or personal access token");
        if (cfg.cloud()) return Http.basic(Ctx.need("JIRA_USER", "your Atlassian e-mail"), token);
        return "Bearer " + token;
    }

    public Jira inHook() {
        mostWait = MOST_WAIT_IN_HOOK;
        return this;
    }

    // Waits for a Jira that is busy. 429: it did not take the call, so any call is sent again. 503: only a read, as a write may have been done.
    private Object call(String method, String path, Object body) {
        boolean read = method.equals("GET") || path.contains("/search");
        for (int tries = 0;; tries++) {
            try {
                return transport.call(method, path, body);
            } catch (Http.ApiException e) {
                if (e.status != 429 && !(e.status == 503 && read)) throw e;
                boolean named = e.retryAfter >= 0;
                long wait = named ? Math.max(1, e.retryAfter) : 1L << tries;
                if (waited + wait > mostWait || !named && tries == SHORT_TRIES) {
                    throw new Http.ApiException(e.status, "Jira is busy (" + e.status + ")" + (named ? " and asks to wait " + wait + " s" : "") + ". The tool waited " + waited + " s and stops here (at most "
                            + mostWait + " s in one command). Run the same command again later. Jira said: " + e.getMessage(), e.retryAfter);
                }
                System.err.println("[sdlc] Jira is busy (" + e.status + "). Waiting " + wait + " s, then trying again.");
                pause(wait);
            }
        }
    }

    private void pause(long seconds) {
        transport.pause(seconds);
        waited += seconds;
    }

    // A write that has no answer may have been done or not: a timeout, or an error of the server or of a proxy before it.
    private static boolean lost(Http.ApiException e) {
        return e.status == 0 || e.status == 408 || e.status >= 500;
    }

    // Sends a write. When its answer is lost, looks first whether Jira has it, and sends it once more only when it is not there.
    private Object write(String path, Object body, String what, java.util.function.BooleanSupplier there) {
        for (boolean again = false;; again = true) {
            try {
                return call("POST", path, body);
            } catch (Http.ApiException e) {
                if (!lost(e)) throw e;
                boolean done;
                try {
                    pause(1); // a slow server may still be at it
                    done = there.getAsBoolean();
                } catch (Http.ApiException unread) {
                    throw new Http.ApiException(e.status, "Jira gave no answer to " + what + ", and it cannot be read whether it is there. " + e.getMessage(), e.retryAfter);
                }
                if (done) return null;
                if (again) throw e;
                System.err.println("[sdlc] Jira gave no answer to " + what + ", and it is not there. Sending it once more.");
            }
        }
    }

    private Map<String, Object> issue(String key, String fields) {
        return Json.obj(call("GET", "/rest/api/2/issue/" + Http.enc(key) + "?fields=" + fields, null));
    }

    private static String accountId(Map<String, Object> user) {
        for (String k : List.of("accountId", "name", "key")) if (user.get(k) != null) return user.get(k).toString();
        return "?";
    }

    private static String display(Object user) {
        return user instanceof Map<?, ?> m ? String.valueOf(m.get("displayName")) : "unassigned";
    }

    @Override
    public String text(String key, int maxComments) {
        var row = issue(key, "summary,status,issuetype,priority,assignee,reporter,labels,components,fixVersions,description,subtasks,issuelinks,comment," + parentFields);
        Object f = row.get("fields");
        StringBuilder sb = new StringBuilder("# ").append(key).append(": ").append(Json.str(f, "summary")).append("\n\n");
        sb.append("- Type: ").append(Json.str(f, "issuetype.name")).append("\n- Status: ").append(Json.str(f, "status.name"))
                .append("\n- Priority: ").append(Json.str(f, "priority.name")).append("\n- Assignee: ").append(display(Json.at(f, "assignee")))
                .append("\n- Reporter: ").append(display(Json.at(f, "reporter"))).append("\n- Labels: ").append(Json.at(f, "labels")).append('\n');
        List<String> parents = parents(row);
        if (!parents.isEmpty()) sb.append("- Parents: ").append(String.join(" -> ", parents)).append('\n');
        List<Object> subs = Json.list(Json.at(f, "subtasks"));
        if (!subs.isEmpty()) {
            sb.append("- Sub-tasks:\n");
            for (Object o : subs) sb.append("  - ").append(Json.str(o, "key")).append(" [").append(Json.str(o, "fields.status.name")).append("] ").append(Json.str(o, "fields.summary")).append('\n');
        }
        for (Object o : Json.list(Json.at(f, "issuelinks"))) {
            Object link = Json.at(o, "outwardIssue");
            if (link == null) link = Json.at(o, "inwardIssue");
            sb.append("- Link: ").append(Json.str(o, "type.name")).append(" ").append(Json.str(link, "key")).append(" ").append(Json.str(link, "fields.summary")).append('\n');
        }
        sb.append("\n## Description\n\n").append(java.util.Objects.toString(Json.at(f, "description"), "(empty)")).append('\n');
        List<Object> comments = Json.list(Json.at(f, "comment.comments"));
        if (!comments.isEmpty() && maxComments > 0) {
            sb.append("\n## Last ").append(Math.min(maxComments, comments.size())).append(" of ").append(comments.size()).append(" comments\n\n");
            for (Object c : comments.subList(Math.max(0, comments.size() - maxComments), comments.size())) {
                sb.append("**").append(display(Json.at(c, "author"))).append("** (").append(Json.str(c, "created")).append("):\n").append(Json.str(c, "body")).append("\n\n");
            }
        }
        return sb.toString();
    }

    private static String parent(Object row, String epic) {
        String key = Json.str(row, "fields.parent.key");
        return key.isBlank() && !epic.isBlank() ? Json.str(row, "fields." + epic) : key;
    }

    @Override
    public List<String> parents(String key) {
        return parents(issue(key, parentFields));
    }

    private List<String> parents(Map<String, Object> row) {
        List<String> out = new ArrayList<>();
        while (true) {
            String key = parent(row, epic);
            if (key.isBlank() || out.contains(key)) break;
            out.add(key);
            if (out.size() == 4) break;
            row = issue(key, parentFields);
        }
        return out;
    }

    @Override
    public String type(String key) {
        return Json.str(issue(key, "issuetype"), "fields.issuetype.name");
    }

    @Override
    public List<Comment> comments(String key) {
        List<Comment> out = new ArrayList<>();
        int startAt = 0;
        while (true) {
            Map<String, Object> page = Json.obj(call("GET", "/rest/api/2/issue/" + Http.enc(key) + "/comment?startAt=" + startAt + "&maxResults=100", null));
            List<Object> cs = Json.list(page.get("comments"));
            for (Object o : cs) {
                Map<String, Object> c = Json.obj(o);
                Map<String, Object> author = c.get("author") instanceof Map<?, ?> a ? Json.obj(a) : Map.of();
                out.add(new Comment(String.valueOf(c.get("body")), accountId(author), display(author), String.valueOf(c.get("created")), String.valueOf(c.get("updated"))));
            }
            startAt += cs.size();
            int total = page.get("total") instanceof Number n ? n.intValue() : 0;
            if (cs.isEmpty() || startAt >= total) return out;
        }
    }

    @Override
    public void comment(String key, String body, boolean fromAgent) {
        if (fromAgent && body.toUpperCase(Locale.ROOT).contains(Markers.APPROVAL_WORD)) {
            throw new UsageException("Refused: approvals are posted by a human in the Jira web page, never through this tool.");
        }
        Object r = write("/rest/api/2/issue/" + Http.enc(key) + "/comment", Store.map("body", body), "the comment on " + key, () -> commented(key, body));
        Store.log("atlassian", Store.map("action", "jira-comment", "key", key, "id", Json.str(r, "id")));
    }

    // Whether this account wrote these words in the last minutes. Without the right to read its own name, the words and the time decide.
    private boolean commented(String key, String body) {
        String me = me();
        for (Comment c : comments(key)) {
            if ((me.isEmpty() || me.equals(c.authorId())) && IssueTracker.words(c.body()).equals(IssueTracker.words(body)) && recent(c.created())) return true;
        }
        return false;
    }

    // This account; empty without the right to read its own name.
    private String me() {
        try {
            return accountId(Json.obj(call("GET", "/rest/api/2/myself", null)));
        } catch (Http.ApiException e) {
            if (e.status != 401 && e.status != 403) throw e;
            return "";
        }
    }

    private static boolean recent(String created) {
        java.time.Instant at = instant(created);
        return at == null || at.isAfter(java.time.Instant.now().minus(java.time.Duration.ofMinutes(10)));
    }

    private static java.time.Instant instant(String created) {
        try {
            return java.time.OffsetDateTime.parse(created.replaceFirst("([+-]\\d\\d)(\\d\\d)$", "$1:$2")).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    @Override
    public List<Transition> transitions(String key) {
        List<Transition> out = new ArrayList<>();
        for (Object o : Json.list(Json.obj(call("GET", "/rest/api/2/issue/" + Http.enc(key) + "/transitions", null)).get("transitions"))) {
            out.add(new Transition(String.valueOf(Json.obj(o).get("id")), String.valueOf(Json.obj(o).get("name")), Json.str(o, "to.name"), Json.str(o, "to.id")));
        }
        return out;
    }

    @Override
    public void transition(String key, String status, boolean fromAgent) {
        if (fromAgent) {
            List<String> allowed = new ArrayList<>(List.of(cfg.str("jira.statuses.inProgress"), cfg.str("jira.statuses.inReview")));
            if (cfg.bool("jira.agentMayClose", false)) allowed.add(cfg.str("jira.statuses.done"));
            if (allowed.stream().noneMatch(s -> s.equalsIgnoreCase(status))) {
                throw new UsageException("Agents may move issues only to " + allowed + ". A human makes other moves in Jira.");
            }
        }
        Place p = place(key, issue(key));
        int now = p.step(), want = step(status);
        if (now == want) return;
        if (now > want) throw new UsageException(key + " is '" + p.status() + "' in Jira, and the kit moves an issue only forward. A person moves it back to " + status + " in Jira.");
        String left = left(key, p, status, false);
        if (!left.isEmpty()) throw new UsageException(left);
        String none = move(key, p, status, transitions(key), false);
        if (!none.isEmpty()) throw new UsageException(none);
    }

    @Override
    public Move forward(String key, String target) {
        Map<String, Object> row = issue(key);
        // The usual sync of an issue that is where the work is: nobody needs its history.
        int now = step(Json.str(row, "fields.status.id"), Json.str(row, "fields.status.name"));
        if (now >= 0 && (now == 2 || now >= step(target))) return Move.NOTHING;
        Place p = place(key, row);
        return p.step() == 2 || p.step() >= step(target) ? Move.NOTHING : on(key, p, target, false, false);
    }

    @Override
    public Move start(String key, String target, java.util.function.Supplier<Pull> pull) {
        Place p = place(key, issue(key));
        if (p.step() == 2) return Move.NOTHING;
        boolean there = p.step() >= step(target);
        // Sent back from the review after the kit's own last move. Every copy of the repository sees that in Jira's history.
        boolean sentBack = furthest(p) == 1 && p.step() < 1 && (there || ready(p)), unnamed = sentBack && since(p) < 0 && ownReview(p), back = sentBack && (since(p) >= 0 || unnamed);
        Pull open = back ? pull.get() : Pull.NONE;
        boolean rework = open != Pull.NONE;
        Move m = there ? Move.NOTHING : on(key, p, target, true, rework);
        if (there && !rework) remember("moved", key, p.changes().size());
        if (open == Pull.OPEN && unnamed && m.note().isEmpty()) {
            return new Move(m.moved(), key + " was moved back from '" + name(1) + "' in Jira while its pull request is open, so it stays in " + name(0) + ". When it is ready again, move it to " + name(1)
                    + " in Jira. This Jira does not show which moves are the kit's: a person adds the kit's account to gates.botAccounts in .agent/sdlc.yml, so that every copy of the repository knows them.",
                    name(0) + ", gates.botAccounts is empty");
        }
        if (open != Pull.UNKNOWN || !m.note().isEmpty()) return m;
        return new Move(m.moved(), key + " was moved back from '" + name(1) + "' in Jira, and gh gives no answer whether its pull request is still open. So the kit takes it that the review waits for changes: "
                + key + " stays in " + name(0) + ". When it is ready again, move it to " + name(1) + " in Jira.", name(0) + ", its pull request not known");
    }

    private Move on(String key, Place p, String target, boolean start, boolean rework) {
        String left = left(key, p, target, start);
        if (!left.isEmpty()) return new Move(false, left, p.status(), back(p));
        List<Transition> offered = transitions(key);
        String none = move(key, p, target, offered, rework);
        return none.isEmpty() ? Move.DONE : new Move(false, none, p.status() + ", wanted: " + target + ", possible: " + possible(offered));
    }

    // Empty when the issue moved; else that Jira offers no such move, with those it does offer. rework: the review's move back holds on after it.
    private String move(String key, Place p, String target, List<Transition> offered, boolean rework) {
        int step = step(target);
        // The status counts before the name of the button: a button "In Progress" may lead to a status "Doing".
        Transition t = offered.stream().filter(o -> target.equalsIgnoreCase(o.to())).findFirst()
                .or(() -> offered.stream().filter(o -> step >= 0 && p.steps().getOrDefault(o.toId(), step(o.toId(), o.to())) == step).findFirst())
                .or(() -> offered.stream().filter(o -> target.equalsIgnoreCase(o.name())).findFirst()).orElse(null);
        if (t == null) {
            return key + " was not moved: Jira offers no move from '" + p.status() + "' to '" + target + "'. "
                    + (offered.isEmpty() ? "It offers this account no move at all from there." : "It offers: " + possible(offered) + ".")
                    + (step < 0 ? "" : " If the status has another name now, a person sets jira.statuses." + STEPS.get(step) + " in .agent/sdlc.yml. If a step lies between, a person moves " + key + " in Jira.");
        }
        Map<String, Object> body = Store.map("transition", Store.map("id", t.id()));
        // The mark stays in the issue's history, so that another copy of the repository knows the kit's own move, and the step it was.
        Map<String, Object> marked = new LinkedHashMap<>(body);
        if (step >= 0) marked.put("historyMetadata", Store.map("type", MARK + (rework ? REWORK : STEPS.get(step))));
        String path = "/rest/api/2/issue/" + Http.enc(key) + "/transitions", what = "the move of " + key + " to " + t.to();
        java.util.function.BooleanSupplier there = () -> Json.str(issue(key), "fields.status.name").equalsIgnoreCase(t.to());
        try {
            write(path, marked, what, there);
        } catch (Http.ApiException e) {
            if (e.status != 400 || step < 0) throw e;
            write(path, body, what, there); // refused, so nothing moved: once more without the mark, in case that was the reason
        }
        if (step >= 0) {
            if (!rework) remember("moved", key, p.changes().size());
            List<String> to = new ArrayList<>(reached(step));
            String status = t.toId().isEmpty() ? t.to() : t.toId();
            if (step(t.to()) < 0 && !to.contains(status)) {
                to.add(status);
                remember("reached", name(step), to);
            }
        }
        Store.log("atlassian", Store.map("action", "jira-transition", "key", key, "to", t.to()));
        return "";
    }

    private static String possible(List<Transition> offered) {
        return offered.isEmpty() ? "none" : String.join(", ", offered.stream().map(Transition::to).distinct().toList());
    }

    private static final List<String> STEPS = List.of("inProgress", "inReview", "done");
    private static final String MARK = "sdlc-kit.", REWORK = "rework";
    // Names of a status from which work may start, where Jira counts it as "to do" or does not say. Beside them count the status that an issue was
    // created with and jira.statuses.ready.
    private static final List<String> READY = List.of("to do", "todo", "open", "reopened", "new", "backlog", "sprint backlog", "product backlog", "selected for development", "ready", "refined", "groomed",
            "planned", "approved", "next", "next up", "zu erledigen");
    private static final java.util.regex.Pattern READY_FOR = java.util.regex.Pattern.compile("ready (for|to) (dev|development|work|implementation|coding|sprint|build|start)");

    private String name(int step) {
        return cfg.str("jira.statuses." + STEPS.get(step));
    }

    // How far a status is on the kit's own way (In Progress, In Review, Done); -1 for one that is not on it.
    private int step(String name) {
        for (int i = 0; i < STEPS.size(); i++) if (name(i).equalsIgnoreCase(name)) return i;
        return -1;
    }

    // As step(name), and a status that a move of this copy has led to: a button with the configured name may lead to a status with another one.
    private int step(String id, String name) {
        int step = step(name);
        for (int i = 0; step < 0 && i < STEPS.size(); i++) if (reached(i).stream().anyMatch(r -> r.equals(id) || r.equalsIgnoreCase(name))) step = i;
        return step;
    }

    // What this copy remembers. reached: the statuses that its moves led to, for each configured name. moved: where in an issue's history its last move
    // is, or the task start that found the issue started. names: the names of a project's statuses.
    private static java.nio.file.Path memory() {
        return Ctx.work("jira-moves.json");
    }

    private List<String> reached(int step) {
        return sdlc.core.Work.strings(Json.map(Store.read(memory()).get("reached")).get(name(step)));
    }

    private static void remember(String what, String key, Object value) {
        Map<String, Object> all = Store.read(memory()), part = new LinkedHashMap<>(Json.map(all.get(what)));
        part.put(key, value);
        all.put(what, part);
        Store.write(memory(), all);
    }

    // Where an issue is, and how it came there: its changes of status, the oldest first; null where Jira gives no history.
    // steps: how far each status of it is on the kit's way, by the status' id, or its name where Jira gives no id.
    private record Place(String key, String id, String status, String category, List<Change> changes, boolean whole, Map<String, Integer> steps) {
        int step() {
            return steps.getOrDefault(id, -1);
        }

        String created() {
            return !whole ? "" : changes.isEmpty() ? id : changes.get(0).from();
        }
    }

    // from and to: ids. account and who: whose change it was. mark: the step that the kit wrote with it (REWORK: In Progress, to answer a review), or empty.
    private record Change(String from, String fromName, String to, String toName, String account, String who, String mark, String at) {}

    private Map<String, Object> issue(String key) {
        return Json.obj(call("GET", "/rest/api/2/issue/" + Http.enc(key) + "?fields=status&expand=changelog", null));
    }

    private Place place(String key, Map<String, Object> row) {
        List<Object> histories = new ArrayList<>(histories(key, row.get("changelog")));
        // Cloud gives the newest first, Data Center the oldest. Their ids grow.
        histories.sort(java.util.Comparator.comparingLong(Jira::id));
        List<Change> changes = new ArrayList<>();
        for (Object h : histories) {
            String type = Json.str(h, "historyMetadata.type"), account = Json.at(h, "author") instanceof Map<?, ?> a ? accountId(Json.obj(a)) : "";
            for (Object i : Json.list(Json.at(h, "items"))) {
                if (!Json.str(i, "field").equals("status")) continue;
                String from = Json.str(i, "fromString"), to = Json.str(i, "toString");
                changes.add(new Change(or(Json.str(i, "from"), from), from, or(Json.str(i, "to"), to), to, account, Json.str(h, "author.displayName"),
                        type.startsWith(MARK) ? type.substring(MARK.length()) : "", Json.str(h, "created")));
            }
        }
        String status = Json.str(row, "fields.status.name"), id = Json.str(row, "fields.status.id");
        // Without ids in the history, only names can be compared.
        if (id.isEmpty() || changes.stream().anyMatch(c -> c.to().equals(c.toName()))) id = status;
        return new Place(key, id, status, Json.str(row, "fields.status.statusCategory.key"), changes, row.get("changelog") != null, steps(key, id, status, changes));
    }

    private static String or(String s, String other) {
        return s.isEmpty() ? other : s;
    }

    // A history keeps the name that a status had at the time, in the language of the site; the present name may be another one, or a translation.
    // So a status is known by its id: under its present name, under one that the history has for it, or by a move of the kit that led to it.
    private Map<String, Integer> steps(String key, String id, String status, List<Change> changes) {
        Map<String, Integer> out = new LinkedHashMap<>();
        Map<String, String> old = new LinkedHashMap<>();
        for (Change c : changes) {
            old.put(c.from(), c.fromName());
            old.put(c.to(), c.toName());
        }
        Map<String, String> now = old.isEmpty() ? new LinkedHashMap<>() : new LinkedHashMap<>(names(key, id, status));
        now.put(id, status);
        for (String s : now.keySet()) out.put(s, step(s, now.get(s)));
        old.forEach((s, name) -> {
            int step = step(s, name);
            // An old name counts only when no status has it today.
            if (out.getOrDefault(s, -1) < 0) out.put(s, step >= 0 && now.containsKey(s) && now.values().stream().anyMatch(name::equalsIgnoreCase) ? -1 : step);
        });
        for (Change c : changes) if (!c.mark().isEmpty() && out.getOrDefault(c.to(), -1) < 0) out.put(c.to(), Math.max(0, STEPS.indexOf(c.mark())));
        return out;
    }

    private final Map<String, Map<String, String>> names = new LinkedHashMap<>();

    // The present names of the project's statuses, by id. Without the right to read them, the names in the history have to do.
    // A hook has little time: it takes the names of the last look, unless they do not fit the issue.
    private Map<String, String> names(String key, String id, String status) {
        return names.computeIfAbsent(key.substring(0, Math.max(0, key.lastIndexOf('-'))), project -> {
            Map<String, String> out = new LinkedHashMap<>();
            Json.map(Json.map(Store.read(memory()).get("names")).get(project)).forEach((s, name) -> out.put(s, String.valueOf(name)));
            if (mostWait == MOST_WAIT_IN_HOOK && status.equals(out.get(id))) return out;
            Map<String, String> last = new LinkedHashMap<>(out);
            out.clear();
            try {
                for (Object type : Json.list(call("GET", "/rest/api/2/project/" + Http.enc(project) + "/statuses", null))) {
                    for (Object s : Json.list(Json.at(type, "statuses"))) out.put(Json.str(s, "id"), Json.str(s, "name"));
                }
            } catch (Http.ApiException e) {
                if (!List.of(400, 401, 403, 404).contains(e.status)) throw e;
            }
            if (!out.equals(last)) remember("names", project, out);
            return out;
        });
    }

    // The answer holds the whole history on Data Center, but only its newest part on Cloud, which has pages for the rest.
    private List<Object> histories(String key, Object changelog) {
        List<Object> part = Json.list(Json.at(changelog, "histories"));
        if (!cfg.cloud() || !(Json.at(changelog, "total") instanceof Number total) || total.intValue() <= part.size()) return part;
        List<Object> all = new ArrayList<>();
        for (int pages = 0; pages < MOST_PAGES; pages++) {
            Object page = call("GET", "/rest/api/2/issue/" + Http.enc(key) + "/changelog?startAt=" + all.size() + "&maxResults=100", null);
            List<Object> values = Json.list(Json.at(page, "values"));
            all.addAll(values);
            if (values.isEmpty() || Boolean.TRUE.equals(Json.at(page, "isLast"))) break;
        }
        return all;
    }

    private static long id(Object history) {
        try {
            return Long.parseLong(Json.str(history, "id"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // Why an issue stays where it is; empty when the kit may move it to target. What a person did since the kit's own last move counts, not only
    // the last change. A task start takes an issue from any ready status, also after somebody opened it again or planned it anew.
    private String left(String key, Place p, String target, boolean start) {
        int now = p.step(), furthest = furthest(p);
        boolean ready = now < 0 && ready(p);
        if (ready && (start || furthest < 0) || now >= 0 && furthest <= now) return "";
        int size = p.changes().size();
        Change last = size == 0 ? null : p.changes().get(size - 1);
        String who = last == null || !last.to().equals(p.id()) ? "" : last.who(), to = p.status();
        boolean rework = last != null && (last.mark().equals(REWORK) || last.mark().isEmpty() && p.steps().get(last.from()) < 0 && p.steps().get(last.to()) == 0 && own(p).contains(last.account()));
        if (rework && size > 1) {
            // The person's own move is the one before.
            who = p.changes().get(size - 2).who();
            to = last.fromName();
        }
        boolean back = now >= 0 || ready;
        String why = back ? key + " was moved back from '" + name(furthest) + "' to '" + to + "' in Jira" + (who.isBlank() ? "" : " by " + who) + "."
                : key + " is '" + p.status() + "' in Jira" + (who.isBlank() ? "" : ", set by " + who) + ".";
        String next = name(Math.max(0, Math.min(furthest, step(target))));
        return why + " The kit did not set that and leaves it: it did not move " + key + " to " + target + ". To let the work go on, move " + key + " to " + next + " in Jira"
                + (ready ? ", or start its task again with task start." : ".")
                + (back || !start && furthest >= 0 ? "" : " If work may start from '" + p.status() + "', a person adds it to jira.statuses.ready in .agent/sdlc.yml.");
    }

    @Override
    public Back back(String key) {
        return back(place(key, issue(key)));
    }

    // The change that took the issue out of the furthest step it had: what follows, by whomever, only goes on from there.
    private Back back(Place p) {
        int furthest = furthest(p);
        if (p.step() >= furthest || p.step() < 0 && !ready(p)) return null;
        for (int i = p.changes().size() - 1; i >= 0; i--) {
            Change c = p.changes().get(i);
            if (p.steps().get(c.from()) != furthest || p.steps().get(c.to()) >= furthest) continue;
            String mention = c.account().isBlank() || own(p).contains(c.account()) ? "" : "[~" + (cfg.cloud() ? "accountid:" : "") + c.account() + "]";
            java.time.Instant at = instant(c.at());
            return at == null ? null : new Back(at.toString(), c.who(), mention);
        }
        return null;
    }

    // The accounts that are known as the kit's: named as a bot, seen with its mark, or asked for by a task start.
    private java.util.Set<String> own(Place p) {
        java.util.Set<String> out = new java.util.HashSet<>(cfg.list("gates.botAccounts"));
        p.changes().stream().filter(c -> !c.mark().isEmpty()).forEach(c -> out.add(c.account()));
        out.add(Json.str(Store.read(memory()), "account.me"));
        out.remove("");
        return out;
    }

    // Without marks and without a bot account: whether this account put the issue in review.
    private boolean ownReview(Place p) {
        if (!cfg.list("gates.botAccounts").isEmpty()) return false;
        String me = me();
        if (me.isEmpty() || p.changes().stream().noneMatch(c -> c.account().equals(me) && p.steps().get(c.to()) == 1)) return false;
        remember("account", "me", me);
        return true;
    }

    private boolean ready(Place p) {
        if (p.id().equals(p.created()) || cfg.list("jira.statuses.ready").stream().anyMatch(p.status()::equalsIgnoreCase)) return true;
        String name = p.status().toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}]+", " ").strip();
        return p.category().equals("new") && READY_FOR.matcher(name).matches() || List.of("new", "").contains(p.category()) && READY.contains(name);
    }

    // The furthest step the issue had since then, with the one it had at that time; -1 for none.
    private int furthest(Place p) {
        List<Change> later = p.changes().subList(Math.max(0, since(p)), p.changes().size());
        int most = later.isEmpty() ? p.step() : p.steps().get(later.get(0).from());
        for (Change c : later) most = Math.max(most, p.steps().get(c.to()));
        return most;
    }

    // Where in the history the kit's part begins: its own last move, by the mark in the history or the memory of this copy, or the last task start.
    // Only where neither is there, a move forward by a bot account is taken for the kit's: a person may use the same account. One to In Progress may
    // answer a review, so a move to In Review before it counts more, unless the issue was Done in between. -1 for none.
    private int since(Place p) {
        List<Change> all = p.changes();
        int own = Json.map(Store.read(memory()).get("moved")).get(p.key()) instanceof Number n && n.intValue() <= all.size() ? n.intValue() : -1;
        for (int i = 0; i < all.size(); i++) if (!all.get(i).mark().isEmpty() && !all.get(i).mark().equals(REWORK)) own = Math.max(own, i);
        List<String> bots = cfg.list("gates.botAccounts");
        int bot = -1;
        for (int i = all.size() - 1; own < 0 && i >= 0; i--) {
            Change c = all.get(i);
            int to = p.steps().get(c.to());
            if (bots.contains(c.account()) && to > p.steps().get(c.from()) && (bot < 0 || to == 1)) bot = i;
            if (bot >= 0 && (to == 2 || bot == i && to == 1)) break;
        }
        return Math.max(own, bot);
    }

    @Override
    public String createSubtask(String parent, String summary, String description) {
        return create(parent, cfg.str("jira.issueTypes.task", "Sub-task"), summary, description, true);
    }

    @Override
    public String createChild(String parent, String type, String summary, String description) {
        return create(parent, type, summary, description, false);
    }

    private String create(String parent, String type, String summary, String description, boolean subtask) {
        Map<String, Object> fields = Store.map("project", Store.map("key", parent.substring(0, parent.indexOf('-'))));
        if (subtask || epic.isBlank()) fields.put("parent", Store.map("key", parent));
        else fields.put(epic, parent);
        fields.put("summary", summary);
        fields.put("issuetype", Store.map("name", type));
        fields.put("description", description);
        Object key = Json.obj(call("POST", "/rest/api/2/issue", Store.map("fields", fields))).get("key");
        Map<String, Object> event = Store.map("action", "jira-create", "parent", parent, "key", key, "summary", summary);
        if (!subtask) event.put("type", type);
        Store.log("atlassian", event);
        return String.valueOf(key);
    }

    @Override
    public List<Issue> search(String jql, int max) {
        return search(jql, max, false);
    }

    // Page after page: Cloud answers nextPageToken and isLast, Server and Data Center startAt and total. whole: every issue or a throw,
    // since a part read as the whole makes a second child of what is on a page not read.
    private List<Issue> search(String jql, int max, boolean whole) {
        Map<String, Issue> out = new LinkedHashMap<>();
        boolean cloud = cfg.cloud();
        String token = "";
        int read = 0;
        boolean last = false;
        for (int pages = 0; !last && pages < MOST_PAGES && out.size() < max; pages++) {
            int asked = Math.min(PAGE, max - out.size());
            Map<String, Object> body = Store.map("jql", jql, "maxResults", asked, "fields", List.of("summary", "status", "issuetype", "assignee", "parent"));
            if (cloud && !token.isEmpty()) body.put("nextPageToken", token);
            if (!cloud) body.put("startAt", read);
            Object r = call("POST", cloud ? "/rest/api/3/search/jql" : "/rest/api/2/search", body);
            List<Object> issues = Json.list(Json.at(r, "issues"));
            read += issues.size();
            for (Object o : issues) out.computeIfAbsent(Json.str(o, "key"), key -> readIssue(o, key, ""));
            if (cloud) {
                token = Json.str(r, "nextPageToken");
                Object isLast = Json.at(r, "isLast");
                if (token.isEmpty() && Boolean.FALSE.equals(isLast)) break;
                last = Boolean.TRUE.equals(isLast) || token.isEmpty();
            } else {
                Object total = Json.at(r, "total");
                // Without total only an empty page is the last: a server may cap a page below what was asked.
                last = issues.isEmpty() || total instanceof Number n && read >= n.intValue();
            }
        }
        if (whole && !last) {
            throw new Http.ApiException(0, "Jira gave " + out.size() + " issues for '" + jql + "' and did not say it gave them all (the tool reads at most "
                    + Math.min(max, PAGE * MOST_PAGES) + "). Nothing is decided on a part of them.");
        }
        return new ArrayList<>(out.values());
    }

    @Override
    public List<Issue> children(String parent) {
        java.util.regex.Matcher cf = java.util.regex.Pattern.compile("customfield_(\\d+)").matcher(epic);
        return search("parent = " + parent + (cf.matches() ? " OR cf[" + cf.group(1) + "] = " + parent : ""), MOST_CHILDREN, true);
    }

    private static Issue readIssue(Object row, String key, String epic) {
        Object f = Json.at(row, "fields");
        return new Issue(key, Json.str(f, "summary"), Json.str(f, "status.name"), Json.str(f, "issuetype.name"), parent(row, epic));
    }

    @Override
    public Issue find(String key) {
        try {
            var row = issue(key, "summary,status,issuetype," + parentFields);
            String found = Json.str(row, "key");
            return readIssue(row, found.isBlank() ? key : found, epic);
        } catch (Http.ApiException e) {
            if (e.status == 404) return null;
            throw e;
        }
    }

    @Override
    public String login() {
        try {
            Map<String, Object> me = Json.obj(call("GET", "/rest/api/2/myself", null));
            return "as " + me.get("displayName") + " (" + accountId(me) + ")";
        } catch (Http.ApiException e) {
            if (e.status != 401 || cfg.projectKeys().isEmpty()) throw e;
            String key = cfg.projectKeys().get(0); // scoped tokens often lack read:me; prove access with the project instead
            Object p = call("GET", "/rest/api/2/project/" + Http.enc(key), null);
            return "project " + key + " (" + Json.str(p, "name") + ") readable; the token has no read:me scope, which the tool does not need";
        }
    }

    @Override
    public void link(String key, String url, String title) {
        // The same globalId takes the place of a link that is there, so it can be sent again without a look.
        write("/rest/api/2/issue/" + Http.enc(key) + "/remotelink", Store.map("globalId", url, "object", Store.map("url", url, "title", title)), "the link on " + key, () -> false);
        Store.log("atlassian", Store.map("action", "jira-link", "key", key, "url", url));
    }
}
