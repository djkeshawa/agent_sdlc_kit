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
import sdlc.workflow.IssueTracker.Pull;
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
            buttonNames();
            twoSteps();
            startingPoint();
            sharedAccount();
            readyNames();
            secondCopy();
            fewerCalls();
            languages();
            noWay();
            told();
            oneFails();
            ciStop();
            otherStops();
            busy();
            lostAnswers();
            otherBranch(repo);
            anotherLook(repo);
            withoutMarks();
        });
    }

    // Jira as far as the kit uses it: statuses with their category, the history of each issue, transitions and comments.
    static final class Site implements Jira.Transport {
        // Every status by its name in the history; Jira may show another one (shownAs: renamed, or in the reader's language).
        final Map<String, String> status = new LinkedHashMap<>(), shownAs = new LinkedHashMap<>(), buttons = new LinkedHashMap<>();
        final List<String> known = new ArrayList<>(List.of("To Do", "In Progress", "In Review", "Done"));
        boolean ids = true, marks = true, noHistory;
        final Map<String, List<Map<String, Object>>> history = new LinkedHashMap<>();
        final Map<String, List<Map<String, Object>>> comments = new LinkedHashMap<>();
        final List<String> links = new ArrayList<>(), calls = new ArrayList<>();
        List<String> offered = List.of("To Do", "In Progress", "In Review", "Done", "Blocked");
        int shown = Integer.MAX_VALUE;
        // Before the call is done: throws for one that Jira refused. After it: throws for one that Jira did and whose answer is lost.
        BiFunction<String, String, RuntimeException> before = (method, path) -> null, after = (method, path) -> null;
        final List<Long> pauses = new ArrayList<>();
        java.util.function.Function<Object, RuntimeException> beforeBody = body -> null;
        private int last = 1000;
        java.time.Instant now = java.time.Instant.parse("2026-01-10T08:00:00.500Z");
        // Whether a comment is of that time as well, not of the real one.
        boolean ownTime;

        public void pause(long seconds) {
            pauses.add(seconds);
        }

        Site(String... keys) {
            for (String key : keys) status.put(key, "To Do");
        }

        String id(String name) {
            if (!known.contains(name)) known.add(name);
            return String.valueOf(10 + known.indexOf(name));
        }

        String shown(String name) {
            return shownAs.getOrDefault(name, name);
        }

        void set(String key, String to, String who) {
            set(key, to, who, null);
        }

        private void set(String key, String to, String who, Object mark) {
            Map<String, Object> h = Store.map("id", String.valueOf(++last), "author", Store.map("displayName", who, "accountId", who, "name", who), "created", now.toString().replace("Z", "+0000"),
                    "items", new ArrayList<>(List.of(Store.map("field", "status", "fromString", status.get(key), "toString", to))));
            if (ids) Json.obj(Json.list(h.get("items")).get(0)).putAll(Map.of("from", id(status.get(key)), "to", id(to)));
            if (marks && mark != null) h.put("historyMetadata", mark);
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
            String now = (ownTime ? this.now.atOffset(java.time.ZoneOffset.UTC) : java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ"));
            comments.computeIfAbsent(key, k -> new ArrayList<>()).add(Store.map("id", String.valueOf(++last), "body", body,
                    "author", Store.map("displayName", who, "accountId", who), "created", now, "updated", now));
        }

        final Map<String, String> categories = new LinkedHashMap<>();

        private String category(String status) {
            if (categories.containsKey(status)) return categories.get(status);
            return List.of("To Do", "Backlog", "On Hold").contains(status) ? "new" : List.of("Done", "Cancelled", "Won't Do").contains(status) ? "done" : "indeterminate";
        }

        public Object call(String method, String path, Object body) {
            calls.add(method + " " + path);
            RuntimeException refused = before.apply(method, path);
            if (refused == null && body != null) refused = beforeBody.apply(body);
            if (refused != null) throw refused;
            Object answer = answer(method, path, body);
            RuntimeException lost = after.apply(method, path);
            if (lost != null) throw lost;
            return answer;
        }

        private Object answer(String method, String path, Object body) {
            if (path.equals("/rest/api/2/myself")) return Store.map("accountId", "bot");
            if (path.equals("/rest/api/2/project/PROJ/statuses")) {
                List<Object> all = new ArrayList<>();
                for (String name : known) all.add(Store.map("id", ids ? id(name) : "", "name", shown(name)));
                return ids ? new ArrayList<>(List.of(Store.map("name", "Story", "statuses", all))) : new ArrayList<>();
            }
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
                for (int i = 0; i < offered.size(); i++) out.add(Store.map("id", String.valueOf(i), "name", buttons.getOrDefault(offered.get(i), "Go to " + offered.get(i)),
                        "to", ids ? Store.map("name", shown(offered.get(i)), "id", id(offered.get(i))) : Store.map("name", offered.get(i))));
                return Store.map("transitions", out);
            }
            if (sub.equals("transitions")) {
                set(key, offered.get(Integer.parseInt(Json.str(body, "transition.id"))), "bot", Json.at(body, "historyMetadata"));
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
            Map<String, Object> now = Store.map("name", shown(status.get(key)), "statusCategory", Store.map("key", category(status.get(key))));
            if (ids) now.put("id", id(status.get(key)));
            Map<String, Object> out = Store.map("key", key, "fields", Store.map("status", now));
            if (!noHistory) out.put("changelog", Store.map("histories", part, "total", past.size()));
            return out;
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
        forget();
        Site site = new Site(STORY);
        Jira jira = new Jira(Ctx.cfg, site);
        check("jira, " + on + ": the ordinary way is moved as before, and a second time nothing", jira.forward(STORY, "In Progress").moved() && jira.forward(STORY, "In Review").moved()
                && jira.forward(STORY, "In Review").equals(IssueTracker.Move.NOTHING) && jira.forward(STORY, "In Progress").equals(IssueTracker.Move.NOTHING) && site.status.get(STORY).equals("In Review"));
        for (String set : List.of("Blocked", "Cancelled", "Won't Do", "Ready for QA")) {
            Site s = new Site(STORY);
            forget();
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
            forget();
            s.set(STORY, "In Progress", "Ann Lee");
            check("jira, " + on + ": back in In Progress after " + set + " the kit goes on", new Jira(Ctx.cfg, s).forward(STORY, "In Review").moved() && s.status.get(STORY).equals("In Review"));
        }
        forget();
        site.set(STORY, "In Progress", "Ann Lee");
        IssueTracker.Move back = jira.forward(STORY, "In Review");
        check("jira, " + on + ": a reviewer's move back to In Progress stays: " + back.note(), !back.moved() && back.note().contains("moved back from 'In Review' to 'In Progress' in Jira by Ann Lee.")
                && back.note().contains("move " + STORY + " to In Review in Jira") && site.status.get(STORY).equals("In Progress"));
        site.set(STORY, "To Do", "Ann Lee");
        back = jira.forward(STORY, "In Progress");
        check("jira, " + on + ": a move back to To Do stays: " + back.note(), !back.moved() && back.note().contains("moved back from 'In Review' to 'To Do' in Jira by Ann Lee.") && site.status.get(STORY).equals("To Do"));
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
        for (String parked : List.of("Parked", "On Hold", "Waiting for customer", "Blockiert")) {
            site = new Site(STORY);
            site.set(STORY, parked, "Ann Lee");
            String note = new Jira(Ctx.cfg, site).start(STORY, "In Progress", () -> Pull.NONE).note();
            check("jira: " + parked + " is no status that work starts from, whatever Jira counts it as, and the setting for it is named: " + note, site.status.get(STORY).equals(parked)
                    && note.contains("is '" + parked + "' in Jira, set by Ann Lee.") && note.endsWith("If work may start from '" + parked + "', a person adds it to jira.statuses.ready in .agent/sdlc.yml."));
        }
        Config ready = Config.parse(RULES.formatted("cloud") + "  statuses:\n    ready: [Blockiert]\n");
        check("jira: a status of jira.statuses.ready is one", new Jira(ready, site).start(STORY, "In Progress", () -> Pull.NONE).moved());
        site = new Site(STORY);
        site.status.put(STORY, "Neu");
        check("jira: work starts from the status that an issue was created with", new Jira(Ctx.cfg, site).start(STORY, "In Progress", () -> Pull.NONE).moved());
        site.set(STORY, "Done", "Ann Lee");
        site.set(STORY, "Neu", "Ann Lee");
        check("jira: a task start takes a reopened issue, a sync does not", !new Jira(Ctx.cfg, site).forward(STORY, "In Progress").moved() && new Jira(Ctx.cfg, site).start(STORY, "In Progress", () -> Pull.NONE).moved());
        check("jira: and then the work goes on, though it was Done before", new Jira(Ctx.cfg, site).forward(STORY, "In Review").moved());
        site = new Site(STORY);
        site.categories.put("Selected for Development", "new");
        for (String s : List.of("In Progress", "Backlog", "Selected for Development")) site.set(STORY, s, "Ann Lee");
        check("jira: a task start takes an issue that was planned anew", new Jira(Ctx.cfg, site).start(STORY, "In Progress", () -> Pull.NONE).moved());
        site = new Site(STORY);
        site.noHistory = true;
        site.set(STORY, "Blocked", "Ann Lee");
        check("jira: without a history nobody knows how an issue was created, so Blocked stays", !new Jira(Ctx.cfg, site).start(STORY, "In Progress", () -> Pull.NONE).moved());
    }

    // This copy of the repository forgets what it moved: what is left is what a second copy knows, which is Jira's own history.
    private static void forget() {
        try {
            Files.deleteIfExists(Ctx.work("jira-moves.json"));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    // A button "In Progress" that leads to a status "Doing", as the kit finds it by the button's name.
    private static void buttonNames() {
        for (int copy = 0; copy < 3; copy++) {
            forget();
            Site site = new Site(STORY);
            site.ids = copy != 2;
            site.marks = copy == 1;
            site.offered = List.of("To Do", "Doing", "Checking", "Done");
            site.buttons.putAll(Map.of("Doing", "In Progress", "Checking", "In Review"));
            String how = List.of(" (this copy remembers)", " (a second copy)", " (without ids)").get(copy);
            boolean started = new Jira(Ctx.cfg, site).start(STORY, "In Progress", () -> Pull.NONE).moved() && site.status.get(STORY).equals("Doing");
            if (copy == 1) forget();
            check("jira: the kit knows the status that its move led to" + how, started && new Jira(Ctx.cfg, site).forward(STORY, "In Progress").equals(IssueTracker.Move.NOTHING));
            check("jira: and goes on from it" + how, new Jira(Ctx.cfg, site).forward(STORY, "In Review").moved() && site.status.get(STORY).equals("Checking"));
            if (copy == 1) forget();
            check("jira: and leaves it at the next status as well" + how, new Jira(Ctx.cfg, site).forward(STORY, "In Review").equals(IssueTracker.Move.NOTHING));
            site.set(STORY, "To Do", "Ann Lee");
            site.set(STORY, "Doing", "Ann Lee");
            check("jira: a person's move back to it stays" + how, !new Jira(Ctx.cfg, site).forward(STORY, "In Review").moved() && site.status.get(STORY).equals("Doing"));
        }
        forget();
        Site site = new Site(STORY);
        site.offered = List.of("Doing", "In Progress");
        site.buttons.put("Doing", "In Progress");
        check("jira: the name of a status counts before the name of a button", new Jira(Ctx.cfg, site).start(STORY, "In Progress", () -> Pull.NONE).moved() && site.status.get(STORY).equals("In Progress"));
        Site strict = new Site(STORY);
        strict.beforeBody = body -> Json.at(body, "historyMetadata") != null ? new Http.ApiException(400, "400: historyMetadata") : null;
        check("jira: a Jira that takes no mark still gets the move", new Jira(Ctx.cfg, strict).start(STORY, "In Progress", () -> Pull.NONE).moved() && strict.status.get(STORY).equals("In Progress"));
    }

    // In Review -> To Do -> In Progress: each change alone looks like a step forward.
    private static void twoSteps() {
        for (String between : List.of("To Do", "Changes Requested")) {
            for (boolean marks : new boolean[] {true, false}) {
                forget();
                Site site = new Site(STORY);
                site.marks = marks;
                Jira jira = new Jira(Ctx.cfg, site);
                jira.start(STORY, "In Progress", () -> Pull.NONE);
                jira.forward(STORY, "In Review");
                site.set(STORY, between, "Ann Lee");
                site.set(STORY, "In Progress", "Ann Lee");
                String note = jira.forward(STORY, "In Review").note();
                check("jira: a move back by " + between + " to In Progress stays, " + (marks ? "with" : "without") + " the mark in the history: " + note, site.status.get(STORY).equals("In Progress")
                        && note.contains("moved back from 'In Review' to 'In Progress' in Jira by Ann Lee.") && note.contains("move " + STORY + " to In Review in Jira"));
                site.set(STORY, "In Review", "Ann Lee");
                check("jira: put to In Review by the person, it is in step again (" + between + ")", jira.forward(STORY, "In Review").equals(IssueTracker.Move.NOTHING));
            }
        }
    }

    // What a person did before the task start is where the work begins, not a move back.
    private static void startingPoint() {
        for (List<String> before : List.of(List.of("In Progress", "In Review", "Done", "To Do", "In Progress"), List.of("In Progress", "In Review", "In Progress"))) {
            for (Pull start : List.of(Pull.NONE, Pull.OPEN)) {
                forget();
                Site site = new Site(STORY);
                Jira jira = new Jira(Ctx.cfg, site);
                for (String s : before) site.set(STORY, s, "Ann Lee");
                check("jira: before the task start, " + before + " by a person is left by a sync", !jira.forward(STORY, "In Review").moved());
                jira.start(STORY, "In Progress", () -> start);
                check("jira: after the task start (" + start + ") it is where the work begins", jira.forward(STORY, "In Review").moved() && site.status.get(STORY).equals("In Review"));
                site.set(STORY, "In Progress", "Ann Lee");
                check("jira: and a move back after that stays (" + start + ")", !jira.forward(STORY, "In Review").moved());
            }
        }
        for (boolean closed : new boolean[] {true, false}) {
            for (Pull start : List.of(Pull.NONE, Pull.OPEN)) {
                forget();
                Site site = new Site(STORY);
                Jira jira = new Jira(Ctx.cfg, site);
                jira.start(STORY, "In Progress", () -> Pull.NONE);
                jira.forward(STORY, "In Review");
                for (String s : closed ? List.of("Done", "To Do", "In Progress") : List.of("In Progress")) site.set(STORY, s, "Ann Lee");
                jira.start(STORY, "In Progress", () -> start);
                boolean goesOn = closed || start == Pull.NONE;
                check("jira: work that the kit had in review, " + (closed ? "closed and opened again" : "sent back") + " by a person, " + (goesOn ? "goes on" : "stays") + " after a task start (" + start + ")",
                        jira.forward(STORY, "In Review").moved() == goesOn);
            }
        }
    }

    // A person who uses the account of the kit, listed as a bot or not, with a Jira that keeps the mark or not.
    private static void sharedAccount() {
        Config bot = Config.parse(RULES.formatted("cloud") + "gates:\n  botAccounts: [bot]\n");
        for (Config cfg : List.of(bot, Ctx.cfg)) {
            for (boolean marks : new boolean[] {true, false}) {
                String how = (cfg == bot ? " (a bot account, " : " (not listed as a bot, ") + (marks ? "marks kept)" : "no marks)");
                forget();
                Site site = new Site(STORY);
                site.marks = marks;
                Jira jira = new Jira(cfg, site);
                for (String s : List.of("In Progress", "In Review", "To Do")) site.set(STORY, s, "bot");
                jira.start(STORY, "In Progress", () -> Pull.NONE);
                check("jira: what the account did before the kit's own move does not hold the work" + how, jira.forward(STORY, "In Review").moved());
                for (String s : List.of("To Do", "In Progress")) site.set(STORY, s, "bot");
                check("jira: a person's move back in two steps with the kit's account stays" + how, !jira.forward(STORY, "In Review").moved() && site.status.get(STORY).equals("In Progress"));
                if (!marks) continue;
                forget();
                check("jira: also in a copy that only has the marks" + how, !new Jira(cfg, site).forward(STORY, "In Review").moved() && site.status.get(STORY).equals("In Progress"));
            }
        }
        forget();
        Site site = new Site(STORY);
        site.marks = false;
        for (String s : List.of("In Progress", "In Review", "To Do")) site.set(STORY, s, "Ann Lee");
        site.set(STORY, "In Progress", "bot");
        check("jira: a copy without memory and marks takes a move forward by the bot for the kit's", new Jira(bot, site).forward(STORY, "In Review").moved());
    }

    private static void readyNames() {
        for (String name : List.of("Ready", "Ready for Dev", "READY_FOR_DEV", "Ready to start", "Refined", "Sprint Backlog", "Approved", "Selected for Development", "Planned", "Groomed", "Open", "New", "Reopened", "Next up",
                "To-Do", "Zu erledigen")) {
            check("jira: work starts from " + name, starts(name, "new"));
        }
        for (String name : List.of("Triage", "In Analysis", "Parked", "Waiting for customer", "Not ready", "Open - Blocked", "Ready for QA", "Ready for UAT", "Ready for Deployment", "Ready to Deploy", "Ready for Production",
                "Acceptance", "Sign-off", "Validation", "PR Approved", "Ready for development review")) {
            check("jira: work does not start from " + name + ", though Jira counts it as to do", !starts(name, "new"));
        }
        for (String category : List.of("indeterminate", "done")) {
            check("jira: nor from Approved or Ready for Dev where Jira counts them as " + category, !starts("Approved", category) && !starts("Ready for Dev", category));
        }
        check("jira: without a category only the exact names count", starts("Refined", "") && !starts("Ready for Dev", ""));
    }

    // The reviewer sends the story back while the pull request is open, and the task is started again in a copy that has only Jira's history.
    private static void secondCopy() {
        for (String to : List.of("In Progress", "To Do")) {
            for (Pull pull : Pull.values()) {
                String how = " (back to " + to + ", pull request " + pull + ")";
                forget();
                Site site = new Site(STORY);
                Jira jira = new Jira(Ctx.cfg, site);
                jira.start(STORY, "In Progress", () -> Pull.NONE);
                jira.forward(STORY, "In Review");
                site.set(STORY, to, "Ann Lee");
                forget();
                IssueTracker.Move m = jira.start(STORY, "In Progress", () -> pull);
                check("jira: a task start in a second copy leaves or puts the story in In Progress" + how, site.status.get(STORY).equals("In Progress"));
                check("jira: it says so when the pull request cannot be read" + how + ": " + m.note(), (pull == Pull.UNKNOWN) == m.note().contains("gh gives no answer whether its pull request is still open"));
                IssueTracker.Move next = jira.forward(STORY, "In Review");
                check("jira: the next sync returns it to the review only without an open pull request" + how, next.moved() == (pull == Pull.NONE));
                if (pull == Pull.NONE) continue;
                check("jira: and names the person's move" + how + ": " + next.note(), next.note().contains("was moved back from 'In Review' to '" + to + "' in Jira by Ann Lee."));
                forget();
                check("jira: nor does a third copy return it" + how, !new Jira(Ctx.cfg, site).forward(STORY, "In Review").moved());
                site.set(STORY, "In Review", "Ann Lee");
                site.set(STORY, "In Progress", "Bob");
                check("jira: after a person's own In Review a later move back stays as well" + how, !new Jira(Ctx.cfg, site).forward(STORY, "In Review").moved());
            }
        }
        int[] asked = {0};
        forget();
        Site site = new Site(STORY);
        new Jira(Ctx.cfg, site).start(STORY, "In Progress", () -> {
            asked[0]++;
            return Pull.OPEN;
        });
        check("jira: an ordinary task start does not ask the host", asked[0] == 0 && site.status.get(STORY).equals("In Progress"));
    }

    private static void openPull() {
        started();
        Map<String, Object> state = Work.state(STORY);
        Map<String, Pull> answers = new LinkedHashMap<>();
        answers.put("[]", Pull.NONE);
        answers.put("[{\"headRefName\":\"feature/PROJ-10-x\",\"title\":\"feat(PROJ-10): x\"}]", Pull.NONE);
        answers.put("[{\"headRefName\":\"feature/PROJ-1-other\",\"title\":\"x\"}]", Pull.OPEN);
        answers.put("[{\"headRefName\":\"dev/refunds\",\"title\":\"feat(PROJ-1): x\"}]", Pull.OPEN);
        answers.put("[{\"headRefName\":\"dev/refunds\",\"title\":\"feat(" + TASK + "): x\"}]", Pull.OPEN);
        answers.put("not json", Pull.UNKNOWN);
        answers.put("", Pull.UNKNOWN);
        answers.forEach((out, expected) -> check("merge: the host's open pull requests " + out + " mean " + expected,
                new Sync(new Jira(Ctx.cfg, new Site(STORY)), new Fakes.Recorder(), java.time.Clock.systemUTC(), args -> new Proc(out.isEmpty() ? 1 : 0, out, "")).pull(STORY, state) == expected));
    }

    private static boolean starts(String name, String category) {
        forget();
        Site site = new Site(STORY);
        site.categories.put(name, category);
        site.set(STORY, name, "Ann Lee");
        return new Jira(Ctx.cfg, site).start(STORY, "In Progress", () -> Pull.NONE).moved();
    }

    // At the end of a turn nothing is asked twice: neither the history of an issue that is in step nor the names of the statuses.
    private static void fewerCalls() {
        forget();
        Site site = new Site(STORY, TASK);
        Jira jira = new Jira(Ctx.cfg, site);
        for (String key : List.of(STORY, TASK)) jira.start(key, "In Progress", () -> Pull.NONE);
        site.set(TASK, "Blocked", "Ann Lee");
        jira.forward(TASK, "In Progress");
        site.calls.clear();
        new Jira(Ctx.cfg, site).forward(STORY, "In Progress");
        check("jira: an issue in step costs one call: " + site.calls, site.calls.size() == 1);
        site.calls.clear();
        boolean left = !new Jira(Ctx.cfg, site).inHook().forward(TASK, "In Progress").moved();
        check("jira: an issue that a person stopped costs one call in a hook: " + site.calls, left && site.calls.size() == 1);
        site.set(TASK, "Parked", "Ann Lee");
        site.calls.clear();
        new Jira(Ctx.cfg, site).inHook().forward(TASK, "In Progress");
        check("jira: a status that the last look did not know is looked up: " + site.calls, site.calls.stream().anyMatch(c -> c.endsWith("/project/PROJ/statuses")));
    }

    // The history keeps the names of the site's language, the issue has those of the reader's.
    private static void languages() {
        Config german = Config.parse(RULES.formatted("cloud") + "  statuses:\n    inProgress: In Arbeit\n    inReview: In Pr\u00fcfung\n    done: Fertig\n");
        for (boolean marks : new boolean[] {true, false}) {
            forget();
            Site site = new Site(STORY);
            site.marks = marks;
            site.shownAs.putAll(Map.of("To Do", "Zu erledigen", "In Progress", "In Arbeit", "In Review", "In Pr\u00fcfung", "Done", "Fertig"));
            Jira jira = new Jira(german, site);
            check("jira: the ordinary way with translated names", jira.start(STORY, "In Arbeit", () -> Pull.NONE).moved() && jira.forward(STORY, "In Pr\u00fcfung").moved());
            site.set(STORY, "In Progress", "Ann Lee");
            forget();
            check("jira: a move back is seen by the ids of a history in another language", !new Jira(german, site).forward(STORY, "In Pr\u00fcfung").moved() && site.status.get(STORY).equals("In Progress"));
        }
        Site renamed = new Site(STORY);
        renamed.set(STORY, "In Progress", "Ann Lee");
        renamed.shownAs.put("In Progress", "Doing");
        check("jira: a status that has another name since then is still known by its id", new Jira(Ctx.cfg, renamed).forward(STORY, "In Review").moved());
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
        turns();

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

    // Green, red, red, green, as rounds that the state holds; each is followed by a sync.
    private static void turns() {
        Config saved = Ctx.cfg;
        Ctx.cfg = Config.parse(RULES.formatted("cloud") + "loops:\n  ci: {max: 9}\n");
        started();
        Site site = new Site(STORY, TASK);
        Workflow w = new Workflow(new Jira(Ctx.cfg, site), new Fakes.Wiki(), new Fakes.Recorder());
        List<Integer> comments = new ArrayList<>();
        List<Object> rounds = new ArrayList<>();
        for (String result : List.of("failed", "green", "green", "failed", "failed", "green")) {
            int n = rounds.size() + 1;
            rounds.add(Store.map("round", n, "commit", "c" + n, "result", result, "pr", "7", "at", "2026-12-24T0" + n + ":00:00Z"));
            Map<String, Object> state = Work.state(STORY);
            state.put("ci", rounds);
            Work.save(STORY, state);
            if (n == 4) {
                site.before = (method, path) -> new Http.ApiException(0, "cannot reach jira.test");
                TestOutput.stdout(() -> {
                    Stops.afterRound(new Jira(Ctx.cfg, site), STORY);
                    return 0;
                });
                site.before = (method, path) -> null;
            }
            w.sync.run(STORY);
            w.sync.run(STORY);
            comments.add(site.said(STORY).size());
        }
        List<String> said = site.said(STORY);
        check("ci: only a turn is a comment, and a red round before any green one is none: " + comments + said, comments.equals(List.of(0, 1, 1, 2, 2, 3))
                && said.get(1).equals("[sdlc-bot] CI was green and has failed since for pull request #7 (commit c4, 2026-12-24 04:00 UTC). Please do not merge it yet.")
                && said.get(2).equals("[sdlc-bot] CI is green again for pull request #7 (commit c6, 2026-12-24 06:00 UTC). Waiting for a person: review and merge it."));
        Map<String, Object> state = Work.state(STORY);
        rounds.add(Store.map("round", 7, "commit", "c7", "result", "failed", "pr", "8", "at", "2026-12-24T07:00:00Z"));
        state.put("ci", rounds);
        Work.save(STORY, state);
        w.sync.run(STORY);
        check("ci: a green round of another pull request says nothing of this one: " + site.said(STORY), site.said(STORY).size() == 3);
        Ctx.cfg = saved;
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
            String no = fails(() -> new Jira(Ctx.cfg, create).createSubtask(STORY, "x", "y"));
            check("jira: a create without an answer (" + status + ") fails and is not sent again: " + no, no.contains("no answer") && create.count("POST") == 1);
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
        nextBranch(repo);
        renamedBranch(repo);
        otherNameOnHost(repo);
        openPull();
    }

    private static Map<String, Object> pr(int number, String state, String head) {
        Map<String, Object> pr = pr(number, state);
        pr.put("headRefName", head);
        return pr;
    }

    // The first part of the story is merged, and the next task goes on in a new branch with its own pull request.
    private static void nextBranch(Path repo) {
        Site site = new Site(STORY, TASK, "PROJ-3");
        Gh gh = new Gh(new LinkedHashMap<>(), new ArrayList<>());
        Sync sync = new Sync(new Jira(Ctx.cfg, site), new Fakes.Recorder(), java.time.Clock.systemUTC(), gh);
        started();
        gh.prs().put("feature/PROJ-1-x", pr(7, "MERGED", "feature/PROJ-1-x"));
        gh.prs().put("7", pr(7, "MERGED", "feature/PROJ-1-x"));
        sync.run(STORY);
        TestRepo.git(repo, "switch", "-q", "-c", "feature/PROJ-1-part2");
        Map<String, Object> state = Work.state(STORY);
        state.put("branch", "feature/PROJ-1-part2");
        Work.tasks(state).put("PROJ-3", Store.map("id", "T2", "title", "Next", "status", "started", "reviews", new ArrayList<>()));
        Work.save(STORY, state);
        sync.run(STORY);
        check("merge: the merge of the first part does not put the next task to In Review: " + site.status, site.status.equals(Map.of(STORY, "In Review", TASK, "In Review", "PROJ-3", "In Progress")));
        state = Work.state(STORY);
        state.put("qa", rounds("verdict", "FAIL", 3));
        Work.save(STORY, state);
        sync.run(STORY);
        check("merge: nor does it hide that the next part waits for a person", site.said(STORY).stream().filter(c -> c.contains("the QA scenarios failed")).count() == 1);
        state = Work.state(STORY);
        state.remove("qa");
        Work.save(STORY, state);
        gh.prs().put("feature/PROJ-1-part2", pr(8, "OPEN", "feature/PROJ-1-part2"));
        TestRepo.git(repo, "switch", "-q", "develop");
        sync.run(STORY);
        check("merge: the pull request of the next part is found from develop", site.links.contains("https://github.test/pull/8") && site.status.get("PROJ-3").equals("In Review"));
        gh.prs().put("8", pr(8, "MERGED", "feature/PROJ-1-part2"));
        sync.run(STORY);
        sync.run(STORY);
        List<String> merges = site.said(STORY).stream().filter(c -> c.contains("Pull request merged")).toList();
        check("merge: the merge of the second pull request is told as well, each once: " + merges, merges.size() == 2 && merges.get(0).contains("/pull/7.") && merges.get(1).contains("/pull/8."));
        TestRepo.git(repo, "switch", "-q", "feature/PROJ-1-x");
        TestRepo.git(repo, "branch", "-q", "-D", "feature/PROJ-1-part2");
    }

    // The host has the branch under another name than this copy, and the kit may close the tickets.
    private static void otherNameOnHost(Path repo) {
        Config saved = Ctx.cfg;
        Ctx.cfg = Config.parse(RULES.formatted("cloud") + "  agentMayClose: true\n");
        for (String from : List.of("feature/PROJ-1-x", "develop")) {
            forget();
            Site site = new Site(STORY, TASK);
            Gh gh = new Gh(new LinkedHashMap<>(), new ArrayList<>());
            Sync sync = new Sync(new Jira(Ctx.cfg, site), new Fakes.Recorder(), java.time.Clock.systemUTC(), gh);
            started();
            gh.prs().put("feature/PROJ-1-x", pr(7, "OPEN", "dev/refunds"));
            sync.run(STORY);
            gh.prs().put("feature/PROJ-1-x", pr(7, "MERGED", "dev/refunds"));
            gh.prs().put("7", pr(7, "MERGED", "dev/refunds"));
            TestRepo.git(repo, "switch", "-q", from);
            if (from.equals("develop")) gh.prs().remove("feature/PROJ-1-x");
            sync.run(STORY);
            check("merge: the issues are closed though the host's branch has another name, from " + from + ": " + site.status, site.status.equals(Map.of(STORY, "Done", TASK, "Done")));
        }
        TestRepo.git(repo, "switch", "-q", "feature/PROJ-1-x");
        Ctx.cfg = saved;
    }

    // A commit with nothing in it, made at this time.
    private static String commitAt(Path repo, String at) {
        Proc.runWithEnv(repo, Map.of("GIT_COMMITTER_DATE", at, "GIT_AUTHOR_DATE", at), "", 30, "git", "-c", "user.name=t", "-c", "user.email=t@example.test", "commit", "-q", "--allow-empty", "--no-verify", "-m", "fix(PROJ-2): x");
        return sdlc.core.Git.head();
    }

    // A person moved the story back in review: who hears that the changes are in.
    private static void anotherLook(Path repo) {
        Config saved = Ctx.cfg;
        for (String deployment : List.of("cloud", "datacenter")) {
            Ctx.cfg = Config.parse(RULES.formatted(deployment) + "loops:\n  ci: {max: 9}\n");
            forget();
            Site site = new Site(STORY, TASK);
            site.ownTime = true;
            Jira jira = new Jira(Ctx.cfg, site);
            Fakes.Recorder said = new Fakes.Recorder();
            Gh gh = new Gh(new LinkedHashMap<>(), new ArrayList<>());
            Sync sync = new Sync(jira, said, java.time.Clock.systemUTC(), gh);
            started();
            Work.setCurrent(STORY, TASK);
            gh.prs().put("feature/PROJ-1-x", pr(7, "OPEN"));
            String how = " (" + deployment + ")", old = commitAt(repo, "2026-01-10T09:00:00Z");
            sync.run(STORY);
            digest(jira, old, true);
            int before = site.said(STORY).size();
            site.now = java.time.Instant.parse("2026-01-10T10:00:00.500Z");
            site.set(STORY, "In Progress", "Ann Lee");
            sync.run(STORY);
            said.out.clear();
            sync.run(STORY);
            check("again: moved back and nothing new, it is only still not moved" + how + ": " + said.out, said.out.equals(List.of("Still not moved in Jira: PROJ-1 (In Progress).")));
            String out = digest(jira, old, true);
            check("again: another green run of the same commit is no news" + how + ": " + out, site.said(STORY).size() == before && !out.contains("another look"));
            // The person looks at it once more meanwhile: what counts is when it left the review.
            site.now = java.time.Instant.parse("2026-01-10T12:00:00.500Z");
            site.set(STORY, "To Do", "Bob");
            site.set(STORY, "In Progress", "Bob");
            String fix = commitAt(repo, "2026-01-10T11:00:00Z"), line = "PROJ-1 was moved back in Jira by Ann Lee. The changes are in and CI is green: ready for another look. The kit leaves the status to a person: move PROJ-1 to In Review.";
            digest(jira, fix, false);
            check("again: nor is a red one of a new commit" + how, site.said(STORY).stream().noneMatch(c -> c.contains("another look")));
            before = site.said(STORY).size();
            out = digest(jira, fix, true);
            List<String> all = site.said(STORY);
            check("again: a new commit with a green CI is one comment, to the person who moved it back, with the pull request" + how + ": " + all, all.size() == before + 1 && all.get(before).equals("[sdlc-bot] [~"
                    + (deployment.equals("cloud") ? "accountid:" : "") + "Ann Lee] The changes after the move back of 2026-01-10 10:00 UTC are in and CI is green: ready for another look. Pull request: https://github.test/pull/7"
                    + "\nThe kit leaves the status to you; move PROJ-1 to In Review."));
            check("again: ci wait says it" + how + ": " + out, out.contains("Jira: " + line));
            String status = TestOutput.stdout(sdlc.cli.Status::run);
            check("again: status says it" + how + ": " + status, status.contains("\nJira: " + line + "\n"));
            said.out.clear();
            sync.run(STORY);
            check("again: sync says it instead of only that the issue is left" + how + ": " + said.out, said.out.equals(List.of(line)));
            Map<String, Object> state = Work.state(STORY);
            state.remove("readySaid");
            state.remove("back");
            Work.save(STORY, state);
            forget();
            List<String> first = sync.update(STORY).notes();
            site.calls.clear();
            List<String> second = sync.update(STORY).notes();
            check("again: the end of a turn that sees it first tells the person once, and then no comments are read" + how + ": " + first + second, first.equals(List.of(line)) && second.isEmpty() && site.count("GET /rest/api/2/issue/PROJ-1/comment") == 0);
            digest(jira, fix, true);
            check("again: it is said once, also from a second copy" + how, site.said(STORY).size() == before + 1 && site.status.get(STORY).equals("In Progress"));
            site.set(STORY, "In Review", "Ann Lee");
            said.out.clear();
            sync.run(STORY);
            check("again: moved on by the person, all is in step" + how + ": " + said.out, said.out.equals(List.of("Jira is up to date for PROJ-1.")) && !Work.state(STORY).containsKey("back"));
            // The next round, of the task and the story, moved back with the kit's account and by a person.
            site.now = java.time.Instant.parse("2026-01-10T14:00:00Z");
            site.set(STORY, "In Progress", "bot");
            site.set(TASK, "In Progress", "Bob");
            out = digest(jira, commitAt(repo, "2026-01-10T14:00:00Z"), true);
            all = site.said(STORY);
            check("again: the next move back is a comment of its own, one for the story and its task, and the kit's account is not addressed" + how + ": " + all, all.size() == before + 2 && all.get(before + 1).startsWith("[sdlc-bot] [~"
                    + (deployment.equals("cloud") ? "accountid:" : "") + "Bob] The changes after the move back of 2026-01-10 14:00 UTC are in") && all.get(before + 1).endsWith("move PROJ-1, PROJ-2 to In Review.") && site.said(TASK).isEmpty());
            check("again: a commit that a sync did not see before is found by ci wait alone" + how + ": " + out, out.contains("PROJ-1, PROJ-2 were moved back in Jira by Bob and bot."));
            site.set(STORY, "In Review", "Bob");
            site.set(TASK, "In Review", "Bob");
            site.now = java.time.Instant.parse("2026-01-10T15:00:00Z");
            site.set(TASK, "In Progress", "Bob");
            digest(jira, commitAt(repo, "2026-01-10T16:00:00Z"), true);
            check("again: only the task moved back: the comment is there" + how + ": " + site.said(TASK), site.said(TASK).size() == 1 && site.said(STORY).size() == before + 2);
            gh.prs().put("feature/PROJ-1-x", pr(7, "MERGED"));
            sync.run(STORY);
            check("again: nothing waits for a look after the merge" + how, Stops.readyLine(STORY, Work.state(STORY)).isEmpty());
        }
        accepted(repo, true);
        accepted(repo, false);
        Ctx.cfg = saved;
        try {
            Files.deleteIfExists(Ctx.work("current.json"));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    // Moved back together, with one commit for all, then accepted one after the other, in this copy and in one that started another task.
    private static void accepted(Path repo, boolean story) {
        forget();
        List<String> all = story ? List.of(STORY, TASK, "PROJ-3", "PROJ-4") : List.of(TASK, "PROJ-3", "PROJ-4");
        Site site = new Site(STORY, TASK, "PROJ-3", "PROJ-4");
        site.ownTime = true;
        Jira jira = new Jira(Ctx.cfg, site);
        Gh gh = new Gh(new LinkedHashMap<>(), new ArrayList<>());
        gh.prs().put("feature/PROJ-1-x", pr(7, "OPEN"));
        Sync sync = new Sync(jira, new Fakes.Recorder(), java.time.Clock.systemUTC(), gh);
        started();
        Map<String, Object> state = Work.state(STORY);
        for (String key : List.of("PROJ-3", "PROJ-4")) Work.tasks(state).put(key, Store.map("id", key, "title", "Part", "status", "started", "reviews", new ArrayList<>()));
        Work.save(STORY, state);
        sync.run(STORY);
        for (int i = 0; i < all.size(); i++) {
            site.now = java.time.Instant.parse("2026-01-11T10:0" + i + ":00Z");
            site.set(all.get(i), "In Progress", "Ann Lee");
        }
        site.now = java.time.Instant.parse("2026-01-11T12:00:00Z");
        digest(jira, commitAt(repo, "2026-01-11T11:00:00Z"), true);
        java.util.function.LongSupplier looks = () -> site.status.keySet().stream().flatMap(k -> site.said(k).stream()).filter(c -> c.contains("another look")).count();
        long once = looks.getAsLong();
        state = Work.state(STORY);
        for (String key : List.of("PROJ-3", "back", "readySaid")) (key.equals("PROJ-3") ? Work.tasks(state) : state).remove(key);
        Map<String, Object> here = Work.state(STORY);
        Work.save(STORY, state);
        sync.run(STORY);
        String how = story ? " (the story and its tasks)" : " (only tasks)";
        check("again: a second copy with other tasks does not repeat it" + how, once == 1 && looks.getAsLong() == 1);
        Work.save(STORY, here);
        List<Long> counts = new ArrayList<>();
        for (String key : story ? List.of("PROJ-4", "PROJ-3", STORY) : List.of(TASK, "PROJ-3")) {
            site.set(key, "In Review", "Ann Lee");
            sync.run(STORY);
            counts.add(looks.getAsLong());
        }
        check("again: nor does it come again when they are accepted one after the other" + how + ": " + counts, counts.stream().allMatch(n -> n == 1));
    }

    // A Jira that keeps no marks: a task start in a second copy, after a reviewer's move back, with the kit's account named as a bot or not.
    private static void withoutMarks() {
        Config bot = Config.parse(RULES.formatted("cloud") + "gates:\n  botAccounts: [bot]\n");
        for (Config cfg : List.of(bot, Ctx.cfg)) {
            for (String to : List.of("In Progress", "To Do")) {
                for (Pull pull : List.of(Pull.OPEN, Pull.NONE)) {
                    String how = " (back to " + to + ", pull request " + pull + (cfg == bot ? ", a bot account)" : ", no bot account)");
                    forget();
                    Site site = new Site(STORY);
                    site.marks = false;
                    Jira jira = new Jira(cfg, site);
                    jira.start(STORY, "In Progress", () -> Pull.NONE);
                    jira.forward(STORY, "In Review");
                    site.set(STORY, to, "Ann Lee");
                    forget();
                    IssueTracker.Move m = jira.start(STORY, "In Progress", () -> pull);
                    check("no marks: the setting is named only where it is needed" + how + ": " + m.note(), (cfg != bot && pull == Pull.OPEN) == m.note().contains("a person adds the kit's account to gates.botAccounts in .agent/sdlc.yml"));
                    IssueTracker.Move next = jira.forward(STORY, "In Review");
                    check("no marks: a task start in a second copy keeps the move back while the pull request is open" + how + ": " + next.note(), next.moved() == (pull == Pull.NONE));
                    if (pull == Pull.NONE) continue;
                    check("no marks: and names the person" + how, next.note().contains("was moved back from 'In Review' to '" + to + "' in Jira by Ann Lee.") && next.back().mention().equals("[~accountid:Ann Lee]"));
                    forget();
                    check("no marks: nor does a third copy move it on" + how, !new Jira(cfg, site).forward(STORY, "In Review").moved());
                }
            }
        }
        forget();
        Site site = new Site(STORY);
        site.marks = false;
        for (String s : List.of("In Progress", "In Review")) site.set(STORY, s, "bot");
        for (String s : List.of("Done", "To Do")) site.set(STORY, s, "Ann Lee");
        site.set(STORY, "In Progress", "bot");
        check("no marks: a start after the issue was closed and opened again begins anew", new Jira(bot, site).forward(STORY, "In Review").moved());
    }

    private static void renamedBranch(Path repo) {
        Site site = new Site(STORY, TASK);
        Gh gh = new Gh(new LinkedHashMap<>(), new ArrayList<>());
        Sync sync = new Sync(new Jira(Ctx.cfg, site), new Fakes.Recorder(), java.time.Clock.systemUTC(), gh);
        started();
        TestRepo.git(repo, "switch", "-q", "-c", "spike");
        gh.prs().put("spike", pr(5, "OPEN", "spike"));
        sync.run(STORY);
        check("merge: a branch without a key beside the story's own is not the story's", site.links.isEmpty() && site.status.get(STORY).equals("In Progress"));
        TestRepo.git(repo, "switch", "-q", "feature/PROJ-1-x");
        TestRepo.git(repo, "branch", "-m", "refunds-v2");
        gh.prs().put("refunds-v2", pr(6, "OPEN", "refunds-v2"));
        sync.run(STORY);
        check("merge: the story's branch, renamed without the key, still finds its pull request", site.links.equals(List.of("https://github.test/pull/6")) && site.status.get(STORY).equals("In Review")
                && Json.str(Work.state(STORY), "branch").equals("refunds-v2"));
        TestRepo.git(repo, "branch", "-m", "feature/PROJ-1-x");
        TestRepo.git(repo, "branch", "-q", "-D", "spike");
    }

    // A story with one started task.
    private static void started() {
        Work.save(STORY, Store.map("story", STORY, "branch", "feature/PROJ-1-x", "tasks", Store.map(TASK, Store.map("id", "T1", "title", "Part", "status", "started", "reviews", new ArrayList<>()))));
    }
}
