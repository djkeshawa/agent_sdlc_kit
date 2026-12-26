package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import sdlc.cli.HookFormat;
import sdlc.cli.Hooks;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.integrations.Jira;
import sdlc.util.Http;
import sdlc.util.Json;
import sdlc.workflow.IssueTracker;
import sdlc.workflow.Workflow;

// What a team lead sees in Jira: the kit moves an issue only where no person decided otherwise.
final class JiraFlowTests {
    private JiraFlowTests() {}

    private static final String STORY = "PROJ-1", TASK = "PROJ-2";
    private static final String RULES = "jira:\n  projectKeys: [PROJ]\n  deployment: %s\n";

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-jiraflow");
            Files.createDirectories(repo.resolve(".agent"));
            Files.writeString(repo.resolve(".agent/sdlc.yml"), "stack: java-maven\n");
            TestRepo.git(repo, "init", "-q", "-b", "develop");
            TestRepo.commit(repo, "chore(PROJ-1): start");
            TestRepo.git(repo, "switch", "-q", "-c", "feature/PROJ-1-x");
            Ctx.init(repo);
            for (String deployment : List.of("cloud", "datacenter")) {
                Ctx.cfg = Config.parse(RULES.formatted(deployment));
                moves(deployment);
            }
            Ctx.cfg = Config.parse(RULES.formatted("cloud"));
            longHistory();
            names();
            noWay();
            told();
            oneFails();
        });
    }

    // Jira as far as the kit uses it: statuses with their category, the history of each issue, transitions and comments.
    static final class Site implements Jira.Transport {
        final Map<String, String> status = new LinkedHashMap<>();
        final Map<String, List<Map<String, Object>>> history = new LinkedHashMap<>();
        final Map<String, List<Map<String, Object>>> comments = new LinkedHashMap<>();
        final List<String> links = new ArrayList<>(), calls = new ArrayList<>();
        List<String> offered = List.of("To Do", "In Progress", "In Review", "Done", "Blocked");
        int shown = Integer.MAX_VALUE;
        // Before the call is done: throws for one that Jira refused. After it: throws for one that Jira did and whose answer is lost.
        BiFunction<String, String, RuntimeException> before = (method, path) -> null, after = (method, path) -> null;
        private int ids = 1000;

        Site(String... keys) {
            for (String key : keys) status.put(key, "To Do");
        }

        void set(String key, String to, String who) {
            Map<String, Object> h = Store.map("id", String.valueOf(++ids), "author", Store.map("displayName", who, "accountId", who),
                    "items", new ArrayList<>(List.of(Store.map("field", "status", "fromString", status.get(key), "toString", to))));
            history.computeIfAbsent(key, k -> new ArrayList<>()).add(h);
            status.put(key, to);
        }

        long count(String start) {
            return calls.stream().filter(c -> c.startsWith(start)).count();
        }

        List<String> said(String key) {
            return comments.getOrDefault(key, List.of()).stream().map(c -> String.valueOf(c.get("body"))).toList();
        }

        void say(String key, String body, String who) {
            String now = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ"));
            comments.computeIfAbsent(key, k -> new ArrayList<>()).add(Store.map("id", String.valueOf(++ids), "body", body,
                    "author", Store.map("displayName", who, "accountId", who), "created", now, "updated", now));
        }

        private static String category(String status) {
            return List.of("To Do", "Backlog", "On Hold").contains(status) ? "new" : List.of("Done", "Cancelled", "Won't Do").contains(status) ? "done" : "indeterminate";
        }

        public Object call(String method, String path, Object body) {
            calls.add(method + " " + path);
            RuntimeException refused = before.apply(method, path);
            if (refused != null) throw refused;
            Object answer = answer(method, path, body);
            RuntimeException lost = after.apply(method, path);
            if (lost != null) throw lost;
            return answer;
        }

        private Object answer(String method, String path, Object body) {
            if (path.equals("/rest/api/2/myself")) return Store.map("accountId", "bot");
            String[] parts = path.replaceFirst("\\?.*", "").substring("/rest/api/2/issue/".length()).split("/");
            String key = parts[0], sub = parts.length > 1 ? parts[1] : "";
            if (!status.containsKey(key)) throw new Http.ApiException(404, "404 Not Found");
            List<Map<String, Object>> past = history.getOrDefault(key, List.of());
            if (sub.equals("changelog")) {
                int from = Integer.parseInt(path.replaceFirst(".*startAt=(\\d+).*", "$1")), to = Math.min(past.size(), from + 2);
                return Store.map("values", new ArrayList<>(past.subList(Math.min(from, to), to)), "isLast", to == past.size());
            }
            if (sub.equals("transitions") && method.equals("GET")) {
                List<Object> out = new ArrayList<>();
                for (int i = 0; i < offered.size(); i++) out.add(Store.map("id", String.valueOf(i), "name", "Go to " + offered.get(i), "to", Store.map("name", offered.get(i))));
                return Store.map("transitions", out);
            }
            if (sub.equals("transitions")) {
                set(key, offered.get(Integer.parseInt(Json.str(body, "transition.id"))), "bot");
                return null;
            }
            if (sub.equals("comment") && method.equals("GET")) {
                List<Map<String, Object>> all = comments.getOrDefault(key, List.of());
                return Store.map("comments", new ArrayList<>(all), "total", all.size());
            }
            if (sub.equals("comment")) {
                say(key, Json.str(body, "body"), "bot");
                return Store.map("id", "1");
            }
            if (sub.equals("remotelink")) {
                if (!links.contains(Json.str(body, "globalId"))) links.add(Json.str(body, "globalId"));
                return Store.map("id", 1);
            }
            List<Map<String, Object>> part = new ArrayList<>(past.subList(Math.max(0, past.size() - shown), past.size()));
            if (Ctx.cfg.cloud()) java.util.Collections.reverse(part);
            return Store.map("key", key, "fields", Store.map("status", Store.map("name", status.get(key), "statusCategory", Store.map("key", category(status.get(key))))),
                    "changelog", Store.map("histories", part, "total", past.size()));
        }
    }

    private static String refusal(Runnable r) {
        try {
            r.run();
            return "";
        } catch (UsageException e) {
            return e.getMessage();
        }
    }

    private static void moves(String on) {
        Site site = new Site(STORY);
        Jira jira = new Jira(Ctx.cfg, site);
        check("jira, " + on + ": the ordinary way is moved as before, and a second time nothing", jira.forward(STORY, "In Progress").moved() && jira.forward(STORY, "In Review").moved()
                && jira.forward(STORY, "In Review").equals(IssueTracker.Move.NOTHING) && jira.forward(STORY, "In Progress").equals(IssueTracker.Move.NOTHING) && site.status.get(STORY).equals("In Review"));
        for (String set : List.of("Blocked", "Cancelled", "Won't Do", "Ready for QA")) {
            Site s = new Site(STORY);
            // A new object each time, as a second copy of the repository has: only Jira knows whose status it is.
            new Jira(Ctx.cfg, s).forward(STORY, "In Progress");
            s.set(STORY, set, "Ann Lee");
            for (String target : List.of("In Progress", "In Review", "Done")) {
                IssueTracker.Move m = new Jira(Ctx.cfg, s).forward(STORY, target);
                check("jira, " + on + ": " + set + " set by a person stays when the work wants " + target + ", with who set it and what lets it go on: " + m.note(), !m.moved()
                        && s.status.get(STORY).equals(set) && m.note().contains(STORY + " is '" + set + "' in Jira, set by Ann Lee.") && m.note().contains("To let the work go on, move " + STORY + " to In Progress in Jira."));
            }
            String no = refusal(() -> new Jira(Ctx.cfg, s).transition(STORY, "In Progress", true));
            check("jira, " + on + ": jira transition leaves " + set + " as well: " + no, no.contains("set by Ann Lee") && s.status.get(STORY).equals(set));
            s.set(STORY, "In Progress", "Ann Lee");
            check("jira, " + on + ": back in In Progress after " + set + " the kit goes on", new Jira(Ctx.cfg, s).forward(STORY, "In Review").moved() && s.status.get(STORY).equals("In Review"));
        }
        site.set(STORY, "In Progress", "Ann Lee");
        IssueTracker.Move back = jira.forward(STORY, "In Review");
        check("jira, " + on + ": a reviewer's move back to In Progress stays: " + back.note(), !back.moved() && back.note().contains("moved back from 'In Review' to 'In Progress' in Jira by Ann Lee.")
                && back.note().contains("move " + STORY + " to In Review in Jira") && site.status.get(STORY).equals("In Progress"));
        site.set(STORY, "To Do", "Ann Lee");
        back = jira.forward(STORY, "In Progress");
        check("jira, " + on + ": a move back to To Do stays: " + back.note(), !back.moved() && back.note().contains("moved back to 'To Do' in Jira by Ann Lee.") && site.status.get(STORY).equals("To Do"));
        site.set(STORY, "Done", "Ann Lee");
        check("jira, " + on + ": a manual Done stays, with nothing to say", jira.forward(STORY, "In Review").equals(IssueTracker.Move.NOTHING) && site.status.get(STORY).equals("Done"));
        String no = refusal(() -> jira.transition(STORY, "In Progress", true));
        check("jira, " + on + ": jira transition takes no issue back out of Done: " + no, no.contains("moves an issue only forward") && site.status.get(STORY).equals("Done"));
        site.set(STORY, "In Progress", "Ann Lee");
        check("jira, " + on + ": an issue that a person opened again stays In Progress", !jira.forward(STORY, "In Review").moved() && site.status.get(STORY).equals("In Progress"));
    }

    // Cloud shows only the newest part of a long history with the issue.
    private static void longHistory() {
        Site site = new Site(STORY);
        Jira jira = new Jira(Ctx.cfg, site);
        jira.forward(STORY, "In Progress");
        site.set(STORY, "To Do", "Ann Lee");
        for (int i = 0; i < 4; i++) site.history.get(STORY).add(Store.map("id", String.valueOf(5000 + i), "items", List.of(Store.map("field", "summary", "toString", "x"))));
        site.shown = 2;
        check("jira: a move back behind many later edits is still seen", !jira.forward(STORY, "In Progress").moved() && site.status.get(STORY).equals("To Do")
                && site.count("GET /rest/api/2/issue/PROJ-1/changelog") == 3);
    }

    private static void names() {
        Site site = new Site(STORY);
        Jira jira = new Jira(Ctx.cfg, site);
        site.status.put(STORY, "Backlog");
        site.set(STORY, "To Do", "Ann Lee");
        check("jira: a person's way through the statuses before the work is no stop", jira.forward(STORY, "In Progress").moved());
        Jira bare = new Jira(Ctx.cfg, new Jira.Transport() {
            private final Site old = new Site(STORY);

            public Object call(String method, String path, Object body) {
                Object answer = old.call(method, path, body);
                if (Json.at(answer, "fields.status") != null) Json.obj(Json.at(answer, "fields.status")).remove("statusCategory");
                return answer;
            }
        });
        check("jira: a status without a category, before the work, is the start of the way", bare.forward(STORY, "In Progress").moved());
        site = new Site(STORY);
        site.set(STORY, "On Hold", "Ann Lee");
        check("jira: On Hold stays before the work began, also where the workflow counts it as to do", !new Jira(Ctx.cfg, site).forward(STORY, "In Progress").moved() && site.status.get(STORY).equals("On Hold"));
        site = new Site(STORY);
        site.set(STORY, "In Progress", "bot");
        site.status.put(STORY, "Doing"); // renamed: the history keeps the old name
        String note = new Jira(Ctx.cfg, site).forward(STORY, "In Review").note();
        check("jira: a renamed status is named with the setting to change: " + note, note.contains("a status that was called 'In Progress' before") && note.contains("sets jira.statuses.inProgress in .agent/sdlc.yml"));
    }

    private static void noWay() {
        Site site = new Site(STORY, TASK);
        site.offered = List.of("Doing", "Done");
        Fakes.Recorder said = new Fakes.Recorder();
        Workflow w = new Workflow(new Jira(Ctx.cfg, site), new Fakes.Wiki(), said);
        started();
        w.sync.run(STORY);
        String out = String.join("\n", said.out);
        check("sync: a status that Jira cannot reach is told with the issue, the wanted status and the possible ones: " + out, !out.contains("up to date")
                && out.contains(TASK + " was not moved: Jira offers no move from 'To Do' to 'In Progress'. It offers: Doing, Done.") && out.contains("jira.statuses.inProgress") && out.contains(STORY + " was not moved"));
        said.out.clear();
        w.sync.run(STORY);
        out = String.join("\n", said.out);
        check("sync: the second time it is short, names the same and never says up to date: " + out,
                out.equals("Still not moved in Jira: PROJ-2 (To Do, wanted: In Progress, possible: Doing, Done), PROJ-1 (To Do, wanted: In Progress, possible: Doing, Done)."));
        String no = refusal(() -> new Jira(Ctx.cfg, site).transition(STORY, "In Progress", true));
        check("jira transition: the same words", no.contains("It offers: Doing, Done."));
    }

    // The hook at the end of a turn tells it once; the command tells it each time, the second time in short.
    private static void told() throws IOException {
        Site site = new Site(STORY, TASK);
        Fakes.Recorder said = new Fakes.Recorder();
        Workflow w = new Workflow(new Jira(Ctx.cfg, site), new Fakes.Wiki(), said);
        started();
        w.sync.run(STORY);
        check("sync: moves the task and the story", said.out.equals(List.of("Jira: PROJ-2 -> In Progress, PROJ-1 -> In Progress.")));
        site.set(STORY, "Blocked", "Ann Lee");
        Work.setCurrent(STORY, TASK);
        String first = stop(w), second = stop(w);
        check("stop hook: Blocked stays, and the person is told so once: " + first, site.status.get(STORY).equals("Blocked") && first.contains("\"systemMessage\":") && first.contains("PROJ-1 is 'Blocked' in Jira, set by Ann Lee.")
                && !second.contains("Blocked"));
        said.out.clear();
        w.sync.run(STORY);
        check("sync after it: not up to date, in short", said.out.equals(List.of("Still not moved in Jira: PROJ-1 (Blocked).")));
        site.set(STORY, "In Progress", "Ann Lee");
        said.out.clear();
        w.sync.run(STORY);
        check("sync: up to date once the person let it go on", said.out.equals(List.of("Jira is up to date for PROJ-1.")) && !Work.state(STORY).containsKey("left"));
        int calls = site.calls.size();
        w.sync.run(STORY);
        check("sync: a second one writes nothing", site.calls.stream().skip(calls).allMatch(c -> c.startsWith("GET")));
        Files.delete(Ctx.work("current.json"));
    }

    private static String stop(Workflow w) throws IOException {
        Files.deleteIfExists(Ctx.work("sync-stamp.json"));
        return TestOutput.both(() -> Hooks.run("stop", "{}", HookFormat.of("claude"), w.sync)).out();
    }

    private static void oneFails() {
        Site site = new Site(STORY, TASK);
        site.before = (method, path) -> method.equals("POST") && path.contains(TASK + "/transitions") ? new Http.ApiException(400, "400: customfield_7 is required.") : null;
        Fakes.Recorder said = new Fakes.Recorder();
        started();
        int code = new Workflow(new Jira(Ctx.cfg, site), new Fakes.Wiki(), said).sync.run(STORY);
        String out = String.join("\n", said.out);
        check("sync: one issue that Jira refuses to move does not keep the others, and the command fails: " + out, code == 4 && site.status.get(STORY).equals("In Progress") && out.contains("PROJ-2 could not be moved to In Progress in Jira: 400: customfield_7 is required."));
    }

    // A story with one started task.
    private static void started() {
        Work.save(STORY, Store.map("story", STORY, "branch", "feature/PROJ-1-x", "tasks", Store.map(TASK, Store.map("id", "T1", "title", "Part", "status", "started", "reviews", new ArrayList<>()))));
    }
}
