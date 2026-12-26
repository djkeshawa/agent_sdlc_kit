package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.Work;
import sdlc.integrations.Jira;
import sdlc.util.Http;
import sdlc.util.Json;
import sdlc.workflow.IssueTracker;
import sdlc.workflow.Workflow;

// tasks create makes one Jira child per planned task: it reads every page of the children before it creates any, refuses an id with
// two children, and does not create again what an earlier create may have made (the study of two workspaces on one story).
final class ChildrenTests {
    private ChildrenTests() {}

    private static final String RULES = "stack: java-maven\nproject:\n  team: pay\njira:\n  projectKeys: [PROJ]\nconfluence:\n  publish:\n    lld: {space: DEV}\n"
            + "gates:\n  lld: off\n  testDesign: off\n";

    private static Fakes.Tracker tracker;
    private static Fakes.Wiki wiki;
    private static Fakes.Recorder said;
    private static Workflow w;
    private static Path tmp;

    static void run(Path root) throws IOException {
        Config saved = Ctx.cfg;
        tmp = root;
        try {
            Ctx.cfg = Config.parse(RULES);
            creation();
            ancestry();
            paging();
            pageTwo();
            failedRead();
            ambiguous();
            recordedOnly();
            pending();
            race();
            local();
        } finally {
            Ctx.cfg = saved;
        }
    }

    // A Jira whose search answers from a list, page by page, as Cloud (nextPageToken, isLast) or Server (startAt, total) does.
    static final class Site implements Jira.Transport {
        final List<Map<String, Object>> issues = new ArrayList<>();
        final List<Map<String, Object>> searches = new ArrayList<>();
        int posts, pageSize = Integer.MAX_VALUE, failPage = -1;
        boolean endless, noToken, noTotal;
        final Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();

        void add(String key, String parent, String summary, String status) {
            Map<String, Object> i = Store.map("key", key, "fields", Store.map("summary", summary, "status", Store.map("name", status), "issuetype", Store.map("name", "Sub-task"),
                    "parent", Store.map("key", parent)));
            issues.add(i);
            byKey.put(key, i);
        }

        public Object call(String method, String path, Object body) {
            if (method.equals("POST") && path.equals("/rest/api/2/issue")) {
                posts++;
                Map<String, Object> f = Json.obj(Json.obj(body).get("fields"));
                String key = "PROJ-" + (900 + posts);
                add(key, Json.str(f, "parent.key"), Json.str(f, "summary"), "To Do");
                return Store.map("key", key);
            }
            if (method.equals("POST") && path.contains("/search")) {
                Map<String, Object> b = Json.obj(body);
                searches.add(b);
                if (searches.size() == failPage) throw new Http.ApiException(502, "502 at search: Bad Gateway");
                boolean cloud = path.equals("/rest/api/3/search/jql");
                int start = cloud ? (b.get("nextPageToken") == null ? 0 : Integer.parseInt(String.valueOf(b.get("nextPageToken")))) : ((Number) b.get("startAt")).intValue();
                int size = Math.min(((Number) b.get("maxResults")).intValue(), pageSize);
                List<Map<String, Object>> page = endless ? issues.subList(0, Math.min(size, issues.size()))
                        : issues.subList(Math.min(start, issues.size()), Math.min(start + size, issues.size()));
                boolean more = endless || start + size < issues.size();
                if (!cloud && noTotal) return Store.map("issues", new ArrayList<>(page), "startAt", start);
                if (!cloud) return Store.map("issues", new ArrayList<>(page), "startAt", start, "total", endless ? Integer.MAX_VALUE : issues.size());
                Map<String, Object> r = Store.map("issues", new ArrayList<>(page), "isLast", !more);
                if (more && !noToken) r.put("nextPageToken", String.valueOf(start + size));
                return r;
            }
            if (method.equals("GET") && path.startsWith("/rest/api/2/issue/")) {
                String key = path.substring("/rest/api/2/issue/".length(), path.indexOf('?') < 0 ? path.length() : path.indexOf('?'));
                if (!byKey.containsKey(key)) throw new Http.ApiException(404, "404 Not Found");
                return byKey.get(key);
            }
            return Store.map();
        }
    }

    private static void creation() {
        List<Map<String, Object>> fields = new ArrayList<>();
        Jira jira = new Jira(Config.parse("jira:\n  epicLinkField: custom_12\n  issueTypes: {task: Step}\n"), (method, path, body) -> {
            if (!method.equals("POST") || !path.equals("/rest/api/2/issue")) throw new AssertionError(path);
            fields.add(Json.obj(Json.at(body, "fields")));
            return Store.map("key", "PROJ-" + fields.size());
        });
        check("Jira uses the parent and configured task type for subtasks, and the epic field and caller's type for children",
                jira.createSubtask("PROJ-9", "one", "first").equals("PROJ-1") && jira.createChild("PROJ-9", "Story", "two", "second").equals("PROJ-2")
                && fields.equals(List.of(
                    Store.map("project", Map.of("key", "PROJ"), "parent", Map.of("key", "PROJ-9"), "summary", "one", "issuetype", Map.of("name", "Step"), "description", "first"),
                    Store.map("project", Map.of("key", "PROJ"), "custom_12", "PROJ-9", "summary", "two", "issuetype", Map.of("name", "Story"), "description", "second"))));
    }

    private static void ancestry() {
        List<String> reads = new ArrayList<>();
        Jira jira = new Jira(Config.parse("jira:\n  epicLinkField: customfield_12\n"), (method, path, body) -> {
            String key = path.substring("/rest/api/2/issue/".length(), path.indexOf('?'));
            reads.add(key);
            return Store.map("fields", switch (key) {
                case "PROJ-1" -> Store.map("parent", Store.map("key", "PROJ-2"), "customfield_12", "PROJ-9");
                case "PROJ-2" -> path.contains("customfield_12") ? Store.map("customfield_12", "PROJ-3") : Map.of();
                default -> Map.of();
            });
        });
        check("Jira text follows parent before epic, reading each issue once", jira.text("PROJ-1", 0).contains("- Parents: PROJ-2 -> PROJ-3\n")
                && reads.equals(List.of("PROJ-1", "PROJ-2", "PROJ-3")));
        reads.clear();
        check("Jira text reads the epic link with the issue and refreshes it for a new call", jira.text("PROJ-2", 0).contains("- Parents: PROJ-3\n")
                && reads.equals(List.of("PROJ-2", "PROJ-3")));
        reads.clear();
        Jira chain = new Jira(Config.parse(RULES), (method, path, body) -> {
            reads.add(path);
            return Store.map("fields", Store.map("parent", Store.map("key", "PROJ-" + (reads.size() + 1))));
        });
        check("Jira text stops at four parents without reading the last one", chain.text("PROJ-1", 0).contains("- Parents: PROJ-2 -> PROJ-3 -> PROJ-4 -> PROJ-5\n")
                && reads.size() == 4);
        Jira cycle = new Jira(Config.parse(RULES), (method, path, body) -> Store.map("fields", Store.map("parent", Store.map("key", "PROJ-2"))));
        check("a repeated parent ends both forms of lookup", cycle.parents("PROJ-1").equals(List.of("PROJ-2"))
                && cycle.text("PROJ-1", 0).contains("- Parents: PROJ-2\n"));
    }

    // Jira.search reads every page; children() refuses a read it cannot finish.
    private static void paging() {
        for (String deployment : List.of("cloud", "server")) {
            Site site = new Site();
            for (int i = 0; i < 200; i++) site.add("PROJ-" + (500 + i), "PROJ-1", "Other task " + i, "To Do");
            site.add("PROJ-101", "PROJ-1", "[T1] Refund policy", "To Do");
            Jira jira = new Jira(Config.parse(RULES.replace("projectKeys: [PROJ]", "projectKeys: [PROJ]\n  deployment: " + deployment)), site);
            List<IssueTracker.Issue> all = jira.children("PROJ-1");
            boolean paged = site.searches.size() == 2 && (deployment.equals("cloud") ? site.searches.get(0).get("nextPageToken") == null && "200".equals(String.valueOf(site.searches.get(1).get("nextPageToken")))
                    : String.valueOf(site.searches.get(0).get("startAt")).equals("0") && String.valueOf(site.searches.get(1).get("startAt")).equals("200"));
            check("paging, " + deployment + ": the children are read page after page, the child on page two too", all.size() == 201 && paged
                    && all.get(200).key().equals("PROJ-101") && all.get(200).parent().equals("PROJ-1"));
            site.searches.clear();
            site.pageSize = 70;
            check("paging, " + deployment + ": a server that gives fewer than asked is read on until the last page",
                    jira.children("PROJ-1").size() == 201 && site.searches.size() == 3);
            site.searches.clear();
            site.pageSize = Integer.MAX_VALUE;
            check("paging, " + deployment + ": jira search --max 20 reads one page of 20", jira.search("project = PROJ", 20).size() == 20 && site.searches.size() == 1
                    && String.valueOf(site.searches.get(0).get("maxResults")).equals("20"));
            site.searches.clear();
            site.failPage = 2;
            check("paging, " + deployment + ": a page that fails fails the whole read", failsRemote(() -> jira.children("PROJ-1")));
            site.failPage = -1;
            site.searches.clear();
            site.endless = true;
            String endless = remoteError(() -> jira.children("PROJ-1"));
            check("paging, " + deployment + ": a server that never says it gave the last page is read to a bound, and the read fails",
                    endless.contains("did not say it gave them all") && site.searches.size() == 50);
            site.endless = false;
            Site twice = new Site();
            twice.add("PROJ-101", "PROJ-1", "[T1] Refund policy", "To Do");
            twice.add("PROJ-101", "PROJ-1", "[T1] Refund policy", "To Do");
            twice.add("PROJ-102", "PROJ-1", "[T2] Refund API", "To Do");
            twice.pageSize = 1;
            Jira j2 = new Jira(Config.parse(RULES.replace("projectKeys: [PROJ]", "projectKeys: [PROJ]\n  deployment: " + deployment)), twice);
            check("paging, " + deployment + ": an issue that a moved page gives twice is one child", j2.children("PROJ-1").stream().map(IssueTracker.Issue::key).toList()
                    .equals(List.of("PROJ-101", "PROJ-102")));
        }
        Site capped = new Site();
        for (int i = 0; i < 201; i++) capped.add("PROJ-" + (500 + i), "PROJ-1", "Other task " + i, "To Do");
        capped.pageSize = 50;
        capped.noTotal = true;
        Jira noTotal = new Jira(Config.parse(RULES.replace("projectKeys: [PROJ]", "projectKeys: [PROJ]\n  deployment: server")), capped);
        check("paging, server: with no total, a page shorter than asked (a server that caps at 50) is not taken as the last; an empty page is",
                noTotal.children("PROJ-1").size() == 201 && capped.searches.size() == 6);
        Site broken = new Site();
        for (int i = 0; i < 3; i++) broken.add("PROJ-" + (500 + i), "PROJ-1", "Other task " + i, "To Do");
        broken.pageSize = 2;
        broken.noToken = true;
        Jira cloud = new Jira(Config.parse(RULES), broken);
        check("paging, cloud: a page with isLast false and no token to the next fails the read", remoteError(() -> cloud.children("PROJ-1")).contains("did not say it gave them all"));
        check("find: an issue with its parent, and null for an issue Jira does not have", cloud.find("PROJ-501").parent().equals("PROJ-1")
                && cloud.find("PROJ-501").summary().equals("Other task 1") && cloud.find("PROJ-404") == null);
        Site epic = new Site();
        epic.byKey.put("PROJ-60", Store.map("key", "PROJ-60", "fields", Store.map("summary", "[pay] x", "customfield_10014", "PROJ-50")));
        Jira linked = new Jira(Config.parse(RULES.replace("projectKeys: [PROJ]", "projectKeys: [PROJ]\n  epicLinkField: customfield_10014")), epic);
        check("find: with an epic link field, the epic is the parent of a story", linked.find("PROJ-60").parent().equals("PROJ-50"));
    }

    // The study's case: 200 other children on page one, the task's child on page two. tasks create now reads it and makes no second one.
    private static void pageTwo() throws IOException {
        start();
        String story = "PROJ-200";
        lld(story, 1);
        Site site = new Site();
        for (int i = 0; i < 200; i++) site.add("PROJ-" + (500 + i), story, "Other task " + i, "To Do");
        site.add("PROJ-201", story, "[T1] Part 1", "To Do");
        Workflow jira = new Workflow(new Jira(Config.parse(RULES), site), wiki, said);
        said.out.clear();
        check("page two: tasks create finds the task's child on the second page and creates none", jira.tasks.create(story) == 0 && site.posts == 0
                && Work.tasks(Work.state(story)).containsKey("PROJ-201") && out().contains("Exists  PROJ-201 [T1] Part 1"));
    }

    // A page that cannot be read creates nothing, not even the tasks on the pages read.
    private static void failedRead() throws IOException {
        start();
        lld("PROJ-210", 2);
        tracker.childrenRead = l -> {
            throw new Http.ApiException(502, "502 at search: Bad Gateway");
        };
        check("failed read: tasks create stops with the error and creates nothing", failsRemote(() -> w.tasks.create("PROJ-210")) && tracker.posts == 0
                && Work.tasks(Work.state("PROJ-210")).isEmpty());
        Site site = new Site();
        for (int i = 0; i < 300; i++) site.add("PROJ-" + (500 + i), "PROJ-210", "Other task " + i, "To Do");
        site.failPage = 2;
        Workflow jira = new Workflow(new Jira(Config.parse(RULES), site), wiki, said);
        check("failed read: the second page failing at Jira creates nothing", failsRemote(() -> jira.tasks.create("PROJ-210")) && site.posts == 0);
    }

    // Two children tagged [T1]: an old closed one and the task's. With nothing recorded the whole command is refused; with a key recorded it is kept.
    private static void ambiguous() throws IOException {
        start();
        lld("PROJ-220", 2);
        tracker.add("PROJ-90", "PROJ-220", "[T1] Part 1", "To Do", "Sub-task");
        tracker.add("PROJ-95", "PROJ-220", "[T1] Archived scope", "Done", "Sub-task");
        said.err.clear();
        check("ambiguous: two children tagged [T1] and no key recorded refuse the whole command, T2 too, naming each key and status",
                w.tasks.create("PROJ-220") == 1 && tracker.posts == 0 && err().contains("Nothing created under PROJ-220")
                        && err().contains("[T1] has 2 children of PROJ-220: PROJ-90 (To Do), PROJ-95 (Done)") && Work.tasks(Work.state("PROJ-220")).isEmpty());
        tracker.childrenRead = ChildrenTests::reversed;
        said.err.clear();
        check("ambiguous: the order of the search changes nothing", w.tasks.create("PROJ-220") == 1 && tracker.posts == 0 && err().contains("PROJ-95 (Done), PROJ-90 (To Do)"));
        tracker.childrenRead = l -> l;
        record("PROJ-220", "PROJ-90", "T1");
        said.err.clear();
        check("ambiguous: with PROJ-90 recorded for T1 by an earlier run, it is kept and only T2 is created", w.tasks.create("PROJ-220") == 0 && tracker.posts == 1
                && Work.tasks(Work.state("PROJ-220")).keySet().equals(java.util.Set.of("PROJ-90", tracker.created.get(2).key()))
                && err().contains("CONFLICT: [T1] has 2 children of PROJ-220: PROJ-90 (To Do), PROJ-95 (Done). Keep PROJ-90, the lowest number")
                && !err().contains("keeps using"));
        tracker.childrenRead = ChildrenTests::reversed;
        check("ambiguous: with the key recorded, either order keeps it", w.tasks.create("PROJ-220") == 0 && tracker.posts == 1 && Work.tasks(Work.state("PROJ-220")).containsKey("PROJ-90"));
    }

    // Jira's search lags: a key recorded before is not in the search yet. It is read directly before anything is created.
    private static void recordedOnly() throws IOException {
        start();
        lld("PROJ-230", 1);
        tracker.add("PROJ-91", "PROJ-230", "[T1] Part 1", "To Do", "Sub-task");
        record("PROJ-230", "PROJ-91", "T1");
        tracker.childrenRead = l -> List.of();
        check("recorded: a recorded key the search does not list yet, but Jira has under the story with the tag, is used and nothing is created",
                w.tasks.create("PROJ-230") == 0 && tracker.posts == 0 && Work.tasks(Work.state("PROJ-230")).keySet().equals(java.util.Set.of("PROJ-91")));
        tracker.created.set(0, new IssueTracker.Issue("PROJ-91", "Part 1 (renamed)", "To Do", "Sub-task", "PROJ-230"));
        said.err.clear();
        check("recorded: a recorded key under the story whose summary no longer starts with [T1] is refused, and nothing is created",
                w.tasks.create("PROJ-230") == 1 && tracker.posts == 0 && err().contains("[T1] was created before as PROJ-91, which no longer starts with [T1]"));
        tracker.created.set(0, new IssueTracker.Issue("PROJ-91", "[T1] Part 1", "To Do", "Sub-task", "PROJ-230"));
        tracker.parent.put("PROJ-91", "PROJ-999");
        said.err.clear();
        check("recorded: a recorded key now under another parent is refused, and nothing is created", w.tasks.create("PROJ-230") == 1 && tracker.posts == 0
                && err().contains("[T1] was created before as PROJ-91, which is not a child of PROJ-230")
                && err().contains("A person checks the children of PROJ-230 in Jira; if [T1] is not there, the person runs again with --create-anyway."));
        Work.save("PROJ-230", Store.map("tasks", Store.map("PROJ-404", Store.map("id", "T1"))));
        said.err.clear();
        check("recorded: a recorded key Jira does not have is refused, and nothing is created", w.tasks.create("PROJ-230") == 1 && tracker.posts == 0
                && err().contains("[T1] was created before as PROJ-404, which Jira does not have"));
        check("recorded: with --create-anyway it is created again", w.tasks.create("PROJ-230", true) == 0 && tracker.posts == 1);
    }

    // A create whose answer was lost: the issue may exist while the search does not show it yet. The rerun does not send it again.
    private static void pending() throws IOException {
        start();
        lld("PROJ-240", 2);
        tracker.childrenRead = l -> List.of();
        tracker.afterCreate = key -> {
            throw new Http.ApiException(0, "cannot reach jira.test: timeout");
        };
        check("pending: a create that gets no answer stops the run after one create", failsRemote(() -> w.tasks.create("PROJ-240")) && tracker.posts == 1);
        Map<String, Object> creating = Json.map(Work.state("PROJ-240").get("creating"));
        check("pending: the attempt is kept in the state, with no key", creating.equals(Map.of("T1", "")));
        tracker.afterCreate = key -> { };
        said.err.clear();
        check("pending: the rerun while the search does not show it creates nothing, and says a person checks Jira and creates anyway",
                w.tasks.create("PROJ-240") == 1 && tracker.posts == 1 && err().contains("An earlier run began to create [T1] and got no answer from Jira: it may have been created")
                        && err().contains("A person checks the children of PROJ-240 in Jira: if [T1] is there, run again later; if not, the person runs again with --create-anyway."));
        tracker.childrenRead = l -> l;
        said.out.clear();
        check("pending: once the search shows it, the rerun takes it, creates only T2, and forgets the attempt", w.tasks.create("PROJ-240") == 0 && tracker.posts == 2
                && Work.tasks(Work.state("PROJ-240")).containsKey("PROJ-101") && !Work.state("PROJ-240").containsKey("creating"));
        start();
        lld("PROJ-241", 1);
        tracker.childrenRead = l -> List.of();
        tracker.afterCreate = key -> {
            throw new Http.ApiException(0, "cannot reach jira.test: timeout");
        };
        check("pending: the first run stops at the create that got no answer", failsRemote(() -> w.tasks.create("PROJ-241")));
        tracker.afterCreate = key -> { };
        check("pending: --create-anyway creates it again after a person checked Jira", w.tasks.create("PROJ-241", true) == 0 && tracker.posts == 2);
        start();
        lld("PROJ-242", 1);
        Map<String, Object> state = Work.state("PROJ-242");
        state.put("creating", Store.map("T1", "PROJ-77"));
        Work.save("PROJ-242", state);
        tracker.add("PROJ-77", "PROJ-242", "[T1] Part 1", "To Do", "Sub-task");
        tracker.childrenRead = l -> List.of();
        check("pending: a key that came back before the run stopped is looked up directly, not created again", w.tasks.create("PROJ-242") == 0 && tracker.posts == 0
                && Work.tasks(Work.state("PROJ-242")).containsKey("PROJ-77"));
        anywayKeepsConfirmed();
        refusedCreate();
    }

    // T1 is created, T2's create gets a 502 and makes nothing; the search does not list T1 yet. --create-anyway, given for T2, creates
    // T2 only: the key that came back for T1 is confirmed by Jira, so it is used whatever the flag says.
    private static void anywayKeepsConfirmed() throws IOException {
        start();
        lld("PROJ-243", 2);
        tracker.childrenRead = l -> List.of();
        tracker.createFails = summary -> summary.startsWith("[T2]") ? new Http.ApiException(502, "502 at issue: Bad Gateway") : null;
        check("anyway: the first run stops at the 502 on T2", failsRemote(() -> w.tasks.create("PROJ-243")));
        check("anyway: after T1 was created and T2 got a 502, the state keeps T1's key and an open mark for T2",
                Json.map(Work.state("PROJ-243").get("creating")).equals(Map.of("T1", "PROJ-101", "T2", "")) && tracker.created.size() == 1);
        tracker.createFails = summary -> null;
        said.err.clear();
        check("anyway: the rerun refuses for T2 only, as T1's key is confirmed", w.tasks.create("PROJ-243") == 1 && tracker.created.size() == 1
                && err().contains("began to create [T2]") && !err().contains("[T1]"));
        said.out.clear();
        check("anyway: --create-anyway creates T2 and no second T1", w.tasks.create("PROJ-243", true) == 0 && tracker.created.size() == 2
                && tracker.created.stream().filter(i -> i.summary().startsWith("[T1]")).count() == 1 && !out().contains("Created PROJ-102 [T1]")
                && Work.tasks(Work.state("PROJ-243")).keySet().equals(java.util.Set.of("PROJ-101", "PROJ-102")));
    }

    // Jira refused the create (400, 403): it made nothing, so the rerun creates without --create-anyway. The same for a 429: Jira refused every try. A 408 may still have made it.
    private static void refusedCreate() throws IOException {
        start();
        lld("PROJ-244", 1);
        tracker.createFails = summary -> new Http.ApiException(400, "400 at issue: summary is too long");
        check("refused: a create Jira answers with 400 stops the run", failsRemote(() -> w.tasks.create("PROJ-244")) && tracker.created.isEmpty());
        check("refused: the 400 leaves no mark", !Json.map(Work.state("PROJ-244").get("creating")).containsKey("T1"));
        tracker.createFails = summary -> null;
        check("refused: the rerun creates the task, with no --create-anyway", w.tasks.create("PROJ-244") == 0 && tracker.created.size() == 1);
        start();
        lld("PROJ-245", 1);
        tracker.childrenRead = l -> List.of();
        tracker.createFails = summary -> new Http.ApiException(429, "429 at issue: Too Many Requests");
        check("refused: a create Jira answers with 429 stops the run", failsRemote(() -> w.tasks.create("PROJ-245")));
        tracker.createFails = summary -> null;
        check("refused: a 429 leaves no mark, and the same command run again goes on", !Json.map(Work.state("PROJ-245").get("creating")).containsKey("T1")
                && w.tasks.create("PROJ-245") == 0 && tracker.created.size() == 1);
        start();
        lld("PROJ-249", 1);
        tracker.childrenRead = l -> List.of();
        tracker.createFails = summary -> new Http.ApiException(408, "408 at issue: Request Timeout");
        check("refused: a create Jira answers with 408 stops the run", failsRemote(() -> w.tasks.create("PROJ-249")));
        tracker.createFails = summary -> null;
        check("refused: a 408 keeps the mark, and the rerun asks to check Jira", Json.map(Work.state("PROJ-249").get("creating")).containsKey("T1")
                && w.tasks.create("PROJ-249") == 1 && tracker.created.isEmpty());
    }

    // The search lagged at the read after creating, so two workspaces kept different keys. A later run prints the same conflict in both,
    // naming the lowest number to keep; neither switches keys, as the task's work is recorded under its own.
    private static void laterConflict() throws IOException {
        start();
        lld("PROJ-252", 1);
        tracker.add("PROJ-101", "PROJ-252", "[T1] Part 1", "To Do", "Sub-task");
        tracker.add("PROJ-102", "PROJ-252", "[T1] Part 1", "To Do", "Sub-task");
        record("PROJ-252", "PROJ-102", "T1");
        said.err.clear();
        boolean b = w.tasks.create("PROJ-252") == 0 && Work.tasks(Work.state("PROJ-252")).keySet().equals(java.util.Set.of("PROJ-102"));
        String inB = said.err.get(0);
        boolean keeps = err().contains("This workspace keeps using PROJ-102, under which its work on [T1] is recorded.");
        Work.save("PROJ-252", Store.map("tasks", Store.map("PROJ-101", Store.map("id", "T1"))));
        said.err.clear();
        boolean a = w.tasks.create("PROJ-252") == 0 && Work.tasks(Work.state("PROJ-252")).keySet().equals(java.util.Set.of("PROJ-101"));
        check("later conflict: each workspace keeps its own key, and both print the same CONFLICT line naming PROJ-101 to keep and PROJ-102 to close",
                a && b && keeps && inB.equals(said.err.get(0)) && inB.startsWith("CONFLICT: [T1] has 2 children of PROJ-252: PROJ-101 (To Do), PROJ-102 (To Do). Keep PROJ-101")
                        && inB.contains("a person closes PROJ-102 in Jira") && !err().contains("keeps using") && tracker.posts == 0);
    }

    // Two workspaces create [T1] in the same moment. Each reads the children again after creating and takes the lowest number.
    private static void race() throws IOException {
        start();
        lld("PROJ-250", 1);
        tracker.afterCreate = key -> tracker.add("PROJ-50", "PROJ-250", "[T1] Part 1", "To Do", "Sub-task");
        said.err.clear();
        check("race: the workspace whose child has the higher number takes the other's, and prints the conflict naming the extra key",
                w.tasks.create("PROJ-250") == 0 && tracker.posts == 1 && Work.tasks(Work.state("PROJ-250")).keySet().equals(java.util.Set.of("PROJ-50"))
                        && err().contains("CONFLICT: [T1] has 2 children of PROJ-250: PROJ-101 (To Do), PROJ-50 (To Do). Keep PROJ-50, the lowest number")
                        && err().contains("a person closes PROJ-101 in Jira")
                        && err().contains("(if PROJ-50 is not the task, for example an old issue, take [T1] out of PROJ-50's summary instead)."));
        start();
        lld("PROJ-251", 1);
        tracker.afterCreate = key -> tracker.add("PROJ-900", "PROJ-251", "[T1] Part 1", "To Do", "Sub-task");
        said.err.clear();
        check("race: the workspace whose child has the lower number keeps it, and prints the same conflict",
                w.tasks.create("PROJ-251") == 0 && Work.tasks(Work.state("PROJ-251")).keySet().equals(java.util.Set.of("PROJ-101"))
                        && err().contains("Keep PROJ-101, the lowest number") && err().contains("a person closes PROJ-900 in Jira"));
        laterConflict();
    }

    // delivery.createSubtasks: false keeps local task ids and reads nothing of Jira's children.
    private static void local() throws IOException {
        Config before = Ctx.cfg;
        Ctx.cfg = Config.parse(RULES + "delivery:\n  createSubtasks: false\n");
        try {
            start();
            lld("PROJ-260", 2);
            tracker.childrenRead = l -> {
                throw new IllegalStateException("children read");
            };
            said.out.clear();
            check("local: with createSubtasks false tasks create makes local ids, reads no children and creates nothing",
                    w.tasks.create("PROJ-260") == 0 && tracker.posts == 0 && Work.tasks(Work.state("PROJ-260")).keySet().equals(java.util.Set.of("PROJ-260/T1", "PROJ-260/T2"))
                            && out().contains("Exists  PROJ-260/T1 [T1] Part 1"));
            check("local: run again, the same", w.tasks.create("PROJ-260") == 0 && tracker.posts == 0 && Work.tasks(Work.state("PROJ-260")).size() == 2);
        } finally {
            Ctx.cfg = before;
        }
    }

    private static List<IssueTracker.Issue> reversed(List<IssueTracker.Issue> l) {
        List<IssueTracker.Issue> out = new ArrayList<>(l);
        java.util.Collections.reverse(out);
        return out;
    }

    private static void start() {
        tracker = new Fakes.Tracker();
        wiki = new Fakes.Wiki();
        said = new Fakes.Recorder();
        w = new Workflow(tracker, wiki, said);
    }

    private static void lld(String key, int tasks) throws IOException {
        StringBuilder md = new StringBuilder("# " + key + " - LLD - pay\n\n```yaml\n# sdlc-tasks\ntasks:\n");
        for (int i = 1; i <= tasks; i++) {
            md.append("  - id: T").append(i).append("\n    title: Part ").append(i).append("\n    scope: [src/main/java/com/acme/bill/Part").append(i)
                    .append(".java]\n    acceptance:\n      - Given a rollover, then 3 units\n");
        }
        Path draft = tmp.resolve(".sdlc/" + key + "/drafts/lld.md");
        sdlc.util.Fs.makeParent(draft);
        Files.writeString(draft, md.append("```\n").toString());
        w.docs.publish(key, "lld", draft);
        tracker.posts = 0;
    }

    private static void record(String story, String key, String id) {
        Map<String, Object> state = Work.state(story);
        Work.taskState(state, key).put("id", id);
        Work.save(story, state);
    }

    private static boolean failsRemote(Runnable r) {
        return !remoteError(r).isEmpty();
    }

    private static String remoteError(Runnable r) {
        try {
            r.run();
            return "";
        } catch (Http.ApiException e) {
            return e.getMessage();
        }
    }

    private static String out() {
        return String.join("\n", said.out);
    }

    private static String err() {
        return String.join("\n", said.err);
    }
}
