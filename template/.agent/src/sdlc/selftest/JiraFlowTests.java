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
import sdlc.util.Proc;
import sdlc.workflow.Ci;
import sdlc.workflow.IssueTracker;
import sdlc.workflow.Stops;
import sdlc.workflow.Sync;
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
            ciStop();
            otherStops();
            busy();
            lostAnswers();
            otherBranch(repo);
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
        final List<Long> pauses = new ArrayList<>();
        private int ids = 1000;

        public void pause(long seconds) {
            pauses.add(seconds);
        }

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

    private static List<Object> rounds(String field, String result, int count) {
        List<Object> out = new ArrayList<>();
        for (int i = 1; i <= count; i++) out.add(Store.map("round", i, "commit", "c" + i, field, result, "blocking", 4 - i, "pr", "7", "at", "2026-12-2" + i + "T09:30:00Z"));
        return out;
    }

    private static String digest(Jira jira, String commit, boolean green) {
        return TestOutput.stdout(() -> Ci.digest(jira, new Ci.Pr("7", commit), List.of(new Ci.Check("build", green ? "pass" : "fail", "", "")), true));
    }

    private static void ciStop() {
        Site site = new Site(STORY, TASK);
        Jira jira = new Jira(Ctx.cfg, site);
        Workflow w = new Workflow(jira, new Fakes.Wiki(), new Fakes.Recorder());
        started();
        Work.setCurrent(STORY, TASK);
        digest(jira, "1".repeat(40), false);
        digest(jira, "2".repeat(40), false);
        w.sync.run(STORY);
        check("ci: a failed round that the agent may fix is no comment in Jira: " + site.said(STORY), site.said(STORY).isEmpty());
        String out = digest(jira, "3".repeat(40), false);
        List<String> said = site.said(STORY);
        check("ci: after the last round Jira says once that a person is needed, since when and for what: " + said, said.size() == 1 && said.get(0).matches("(?s)\\[sdlc-bot\\] Waiting for a person since \\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d UTC: CI failed 3 time\\(s\\)"
                + " for pull request #7, and the agent may not try again\\.\nNeeded: a developer looks at the failed checks.*"));
        check("ci: the agent is told to stop as well: " + out, out.contains("STOP: the CI fix loop used all its failed rounds"));
        w.sync.run(STORY);
        w.sync.run(STORY);
        check("ci: a later sync does not repeat it", site.said(STORY).size() == 1);
        Map<String, Object> state = Work.state(STORY);
        state.remove("stops");
        Work.save(STORY, state);
        w.sync.run(STORY);
        check("ci: nor does a copy of the repository that does not know it was said", site.said(STORY).size() == 1);
        String head = sdlc.core.Git.head();
        digest(jira, head, true);
        digest(jira, head, true);
        said = site.said(STORY);
        check("ci: green after it says once that the work goes on, and what waits now: " + said, said.size() == 3 && said.get(1).startsWith("[sdlc-bot] Work goes on. The wait for a person since ") && said.get(1).endsWith("(CI) is over.")
                && said.get(2).equals("[sdlc-bot] CI is green for pull request #7. Waiting for a person: review and merge it."));
        w.sync.run(STORY);
        check("ci: a sync after it adds nothing", site.said(STORY).size() == 3);

        started();
        Site down = new Site(STORY, TASK);
        state = Work.state(STORY);
        state.put("ci", rounds("result", "failed", 2));
        Work.save(STORY, state);
        down.before = (method, path) -> new Http.ApiException(0, "cannot reach jira.test");
        out = digest(new Jira(Ctx.cfg, down), "3".repeat(40), false);
        check("ci: a Jira that does not answer is named, and the round is kept: " + out, out.contains("(Could not comment on Jira: cannot reach jira.test. The next sync does it.)") && Work.list(Work.state(STORY), "ci").size() == 3);
        down.before = (method, path) -> null;
        new Workflow(new Jira(Ctx.cfg, down), new Fakes.Wiki(), new Fakes.Recorder()).sync.run(STORY);
        check("ci: the next sync says it", down.said(STORY).size() == 1 && down.said(STORY).get(0).contains("CI failed 3 time(s)"));
    }

    private static void otherStops() throws IOException {
        Config saved = Ctx.cfg;
        Ctx.cfg = Config.parse(RULES.formatted("cloud") + "loops:\n  time: {maxMinutes: 60}\n");
        Site site = new Site(STORY, TASK, "PROJ-3", "PROJ-4");
        Workflow w = new Workflow(new Jira(Ctx.cfg, site), new Fakes.Wiki(), new Fakes.Recorder(), java.time.Clock.fixed(java.time.Instant.parse("2026-12-24T12:00:00Z"), java.time.ZoneOffset.UTC));
        Map<String, Object> tasks = Store.map();
        for (String key : List.of(TASK, "PROJ-3")) tasks.put(key, Store.map("id", key, "status", "started", "reviews", rounds("verdict", "CHANGES_REQUESTED", 3)));
        tasks.put("PROJ-4", Store.map("id", "T3", "status", "new"));
        Map<String, Object> state = Store.map("story", STORY, "tasks", tasks, "qa", rounds("verdict", "FAIL", 3), "timeBudget", Store.map("startedAt", "2026-12-24T10:00:00Z"));
        Work.save(STORY, state);
        w.sync.run(STORY);
        w.sync.run(STORY);
        List<String> said = site.said(STORY);
        check("stops: the review of the story, QA and the time budget are one comment each: " + said, said.size() == 3
                && said.get(0).startsWith("[sdlc-bot] Waiting for a person since 2026-12-23 09:30 UTC: the review of PROJ-2, PROJ-3 ended without an approval") && said.get(1).contains("the QA scenarios failed 3 time(s)")
                && said.get(2).startsWith("[sdlc-bot] Waiting for a person since 2026-12-24 11:00 UTC: the work used its time budget of 60 minutes. Not started: PROJ-4."));
        // The person allows more rounds and more time.
        Ctx.cfg = Config.parse(RULES.formatted("cloud") + "loops:\n  time: {maxMinutes: 600}\n  qa: {max: 5}\n  review: {max: 5}\n");
        w.sync.run(STORY);
        w.sync.run(STORY);
        said = site.said(STORY);
        check("stops: each one that is over is one short comment: " + said, said.size() == 6 && said.subList(3, 6).stream().allMatch(s -> s.startsWith("[sdlc-bot] Work goes on. The wait for a person since "))
                && !Work.state(STORY).containsKey("stops"));
        Ctx.cfg = Config.parse(RULES.formatted("cloud"));
        state.put("pr", Store.map("number", "7", "state", "MERGED"));
        Work.save(STORY, state);
        Site merged = new Site(STORY);
        Stops.afterRound(new Jira(Ctx.cfg, merged), STORY);
        check("stops: nothing waits once the pull request is merged", merged.said(STORY).isEmpty());
        Ctx.cfg = saved;
        Files.deleteIfExists(Ctx.work("current.json"));
    }

    // Fails the first calls that start with one of these words.
    private static BiFunction<String, String, RuntimeException> first(int times, String start, RuntimeException e) {
        int[] left = {times};
        return (method, path) -> (method + " " + path).startsWith(start) && left[0]-- > 0 ? e : null;
    }

    private static String fails(Runnable r) {
        try {
            r.run();
            return "";
        } catch (Http.ApiException e) {
            return e.getMessage();
        }
    }

    private static void busy() {
        java.time.Instant now = java.time.Instant.parse("2026-12-24T12:00:00Z");
        check("http: Retry-After is a number of seconds or a date, and anything else is none", Http.retryAfter("30", now) == 30 && Http.retryAfter("Thu, 24 Dec 2026 12:00:45 GMT", now) == 45
                && Http.retryAfter("Thu, 24 Dec 2026 11:00:00 GMT", now) == 0 && Http.retryAfter("soon", now) == -1 && Http.retryAfter("", now) == -1 && Http.retryAfter(null, now) == -1);
        for (int status : new int[] {429, 503}) {
            Site site = new Site(STORY);
            site.before = first(2, "GET", new Http.ApiException(status, "busy", 7));
            TestOutput t = TestOutput.both(() -> new Jira(Ctx.cfg, site).forward(STORY, "In Progress").moved() ? 0 : 1);
            check("jira: a " + status + " with Retry-After is waited for, with a message: " + t.err(), t.code() == 0 && site.pauses.equals(List.of(7L, 7L))
                    && t.err().startsWith("[sdlc] Jira is busy (" + status + "). Waiting 7 s, then trying again.") && site.status.get(STORY).equals("In Progress"));
        }
        Site site = new Site(STORY);
        site.before = first(1, "POST", new Http.ApiException(429, "busy", 2));
        TestOutput.both(() -> say(new Jira(Ctx.cfg, site), "Hello"));
        check("jira: a write that a 429 refused is sent again after the wait, once", site.said(STORY).equals(List.of("Hello")) && site.pauses.equals(List.of(2L)));
        Site silent = new Site(STORY);
        silent.before = first(99, "GET", new Http.ApiException(429, "Too Many Requests"));
        String[] said = {""};
        TestOutput.both(() -> { said[0] = fails(() -> new Jira(Ctx.cfg, silent).comments(STORY)); return 0; });
        check("jira: without Retry-After a few short tries, then what to do: " + said[0], silent.pauses.equals(List.of(1L, 2L, 4L)) && said[0].contains("Jira is busy (429). The tool waited 7 s and stops here")
                && said[0].contains("Run the same command again later."));
        Site long1 = new Site(STORY);
        long1.before = first(99, "GET", new Http.ApiException(429, "Too Many Requests", 40));
        TestOutput.both(() -> { said[0] = fails(() -> new Jira(Ctx.cfg, long1).comments(STORY)); return 0; });
        check("jira: the wait has a limit for the whole command: " + said[0], long1.pauses.equals(List.of(40L)) && said[0].contains("asks to wait 40 s. The tool waited 40 s and stops here (at most 60 s in one command)"));
        Site hook = new Site(STORY);
        hook.before = first(99, "GET", new Http.ApiException(429, "Too Many Requests", 10));
        TestOutput.both(() -> { said[0] = fails(() -> new Jira(Ctx.cfg, hook).inHook().comments(STORY)); return 0; });
        check("jira: a hook does not wait so long: " + said[0], hook.pauses.isEmpty() && said[0].contains("asks to wait 10 s") && said[0].contains("at most 5 s"));
    }

    private static int say(Jira jira, String text) {
        jira.comment(STORY, text, false);
        return 0;
    }

    private static void lostAnswers() {
        for (int status : new int[] {0, 408, 502, 503, 504}) {
            Site site = new Site(STORY);
            site.after = first(1, "POST", new Http.ApiException(status, "no answer"));
            TestOutput.both(() -> say(new Jira(Ctx.cfg, site), "*Hello*, see [the page|https://x.test/p]"));
            check("jira: a comment that Jira has and whose answer was lost (" + status + ") is not sent again", site.said(STORY).size() == 1 && site.count("POST") == 1);
            Site other = new Site(STORY);
            other.before = first(1, "POST", new Http.ApiException(status, "no answer"));
            other.say(STORY, "Hello", "Ann Lee");
            TestOutput.both(() -> say(new Jira(Ctx.cfg, other), "Hello"));
            check("jira: a comment that is not there (" + status + ") is sent once more, and the same words of another person are not taken for it", other.said(STORY).size() == 2 && other.count("POST") == 2);
        }
        Site old = new Site(STORY);
        old.say(STORY, "Hello", "bot");
        old.comments.get(STORY).get(0).put("created", "2020-01-01T10:00:00.000+0000");
        old.before = first(1, "POST", new Http.ApiException(504, "no answer"));
        TestOutput.both(() -> say(new Jira(Ctx.cfg, old), "Hello"));
        check("jira: the same words of long ago are not taken for the comment", old.said(STORY).size() == 2);
        Site site = new Site(STORY);
        site.after = first(1, "POST", new Http.ApiException(504, "no answer"));
        TestOutput.both(() -> new Jira(Ctx.cfg, site).forward(STORY, "In Progress").moved() ? 0 : 1);
        check("jira: a move whose answer was lost is not made twice", site.count("POST") == 1 && site.status.get(STORY).equals("In Progress"));
        Site down = new Site(STORY);
        down.before = (method, path) -> new Http.ApiException(0, "cannot reach jira.test");
        String said = fails(() -> say(new Jira(Ctx.cfg, down), "Hello"));
        check("jira: when it cannot be read either, that is said, and nothing is sent again: " + said, said.contains("cannot be read whether it is there. cannot reach jira.test") && down.count("POST") == 1);
        for (int status : new int[] {0, 503, 504}) {
            Site create = new Site(STORY);
            create.before = (method, path) -> new Http.ApiException(status, "no answer");
            fails(() -> new Jira(Ctx.cfg, create).createSubtask(STORY, "x", "y"));
            check("jira: a create without an answer (" + status + ") is not sent again", create.count("POST") == 1);
        }
    }

    // gh as far as the sync uses it: pull requests by number and by branch.
    private record Gh(Map<String, Map<String, Object>> prs, List<String> asked) implements Ci.Gh {
        public Proc run(String... args) {
            String which = args[2].startsWith("--") ? sdlc.core.Git.branch() : args[2];
            asked.add(which);
            Map<String, Object> pr = prs.get(which);
            return pr == null ? new Proc(1, "", "no pull requests found") : new Proc(0, Json.write(pr), "");
        }
    }

    private static Map<String, Object> pr(int number, String state) {
        return Store.map("number", number, "url", "https://github.test/pull/" + number, "state", state);
    }

    private static void otherBranch(Path repo) {
        Site site = new Site(STORY, TASK);
        Fakes.Recorder said = new Fakes.Recorder();
        Gh gh = new Gh(new LinkedHashMap<>(), new ArrayList<>());
        Sync sync = new Sync(new Jira(Ctx.cfg, site), said, java.time.Clock.systemUTC(), gh);
        started();
        gh.prs().put("feature/PROJ-1-x", pr(7, "OPEN"));
        sync.run(STORY);
        check("merge: the open pull request of the story's branch moves both to In Review", site.status.equals(Map.of(STORY, "In Review", TASK, "In Review")) && site.said(STORY).size() == 1);
        TestRepo.git(repo, "switch", "-q", "develop");
        // The branch is gone after the merge: only the number finds it.
        gh.prs().clear();
        gh.prs().put("7", pr(7, "MERGED"));
        said.out.clear();
        sync.run(STORY);
        List<String> comments = site.said(STORY);
        check("merge: found by its number from develop, and told once: " + comments + said.out, comments.size() == 2 && comments.get(1).equals("[sdlc-bot] Pull request merged: https://github.test/pull/7. Please move the tickets to Done.")
                && !String.join("", said.out).contains("up to date"));
        sync.run(STORY);
        check("merge: a second sync adds nothing", site.said(STORY).size() == 2 && site.status.get(STORY).equals("In Review"));

        started();
        Site other = new Site(STORY, TASK);
        sync = new Sync(new Jira(Ctx.cfg, other), said, java.time.Clock.systemUTC(), gh);
        TestRepo.git(repo, "switch", "-q", "-c", "feature/PROJ-10-other");
        gh.prs().put("feature/PROJ-10-other", pr(8, "OPEN"));
        sync.run(STORY);
        check("merge: the pull request of another story's branch is not taken for this story's", other.said(STORY).isEmpty() && other.links.isEmpty() && other.status.get(STORY).equals("In Progress"));
        gh.prs().put("feature/PROJ-1-x", pr(9, "OPEN"));
        sync.run(STORY);
        check("merge: without a number the story's own branch finds it", other.links.equals(List.of("https://github.test/pull/9")) && other.status.get(STORY).equals("In Review"));
        gh.prs().clear();
        said.out.clear();
        sync.run(STORY);
        check("merge: a known pull request that cannot be read is said: " + said.out, said.out.size() == 1 && said.out.get(0).startsWith("Pull request #9 could not be read with gh"));
        gh.prs().put("9", pr(9, "CLOSED"));
        said.out.clear();
        sync.run(STORY);
        check("merge: closed without a merge is said, and moves nothing: " + said.out, said.out.size() == 1 && said.out.get(0).contains("closed without a merge") && other.status.get(STORY).equals("In Review"));
        gh.prs().put("feature/PROJ-1-x", pr(11, "MERGED"));
        sync.run(STORY);
        check("merge: the pull request that came after a closed one is found and told", other.said(STORY).stream().filter(c -> c.contains("merged: https://github.test/pull/11")).count() == 1);
        TestRepo.git(repo, "switch", "-q", "feature/PROJ-1-x");
    }

    // A story with one started task.
    private static void started() {
        Work.save(STORY, Store.map("story", STORY, "branch", "feature/PROJ-1-x", "tasks", Store.map(TASK, Store.map("id", "T1", "title", "Part", "status", "started", "reviews", new ArrayList<>()))));
    }
}
