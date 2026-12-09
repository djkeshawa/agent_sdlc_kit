package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.cli.Status;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.Work;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.workflow.TimeBudget;
import sdlc.workflow.Workflow;

// The time budget (loops.time.maxMinutes), with a clock the tests set: under the budget, at the limit, past it, no budget,
// and a start time that cannot be trusted. The flow runs in a scratch repository of its own.
final class TimeBudgetTests {
    private TimeBudgetTests() {}

    static final Instant T0 = Instant.parse("2026-03-02T09:00:00Z");

    // A clock the test moves by hand.
    static final class HandClock extends Clock {
        Instant now = T0;

        @Override
        public ZoneId getZone() { return ZoneOffset.UTC; }

        @Override
        public Clock withZone(ZoneId zone) { return this; }

        @Override
        public Instant instant() { return now; }
    }

    static void run() throws IOException {
        views();
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path tmp = Files.createTempDirectory("sdlc-time").toRealPath();
        try {
            Files.createDirectories(tmp.resolve(".agent"));
            Proc.run(tmp, "git", "init", "-q", "-b", "feature/PROJ-9-time");
            Ctx.root = tmp;
            flow();
        } finally {
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(tmp);
        }
    }

    private static Config budget(String minutes) {
        return Config.parse("stack: java-maven\njira:\n  projectKeys: [PROJ]\ngates:\n  lld: off\ndelivery:\n  createSubtasks: false\n"
                + (minutes == null ? "" : "loops:\n  time:\n    maxMinutes: " + minutes + "\n"));
    }

    private static Map<String, Object> state(String start, String... statuses) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("story", "PROJ-9");
        Map<String, Object> tasks = new LinkedHashMap<>();
        for (int i = 0; i < statuses.length; i++) tasks.put("PROJ-9/T" + (i + 1), Store.map("id", "T" + (i + 1), "status", statuses[i]));
        s.put("tasks", tasks);
        if (start != null) s.put("timeBudget", Store.map("startedAt", start));
        return s;
    }

    private static void views() {
        Config b120 = budget("120");
        Config none = budget(null);

        // no budget: nothing shows and nothing is refused or written
        TimeBudget.View off = TimeBudget.of(none, state(null, "new"), T0);
        Map<String, Object> untouched = state(null, "started");
        check("time budget: with no budget set it is off and shows nothing", off.off() && off.line().isEmpty() && TimeBudget.minutes(none) == 0);
        check("time budget: with no budget set no task is refused and no start is written",
                TimeBudget.startRefusal(off, "PROJ-9", "new") == null && !TimeBudget.recordStart(off, untouched, T0) && !untouched.containsKey("timeBudget"));
        TimeBudget.View zero = TimeBudget.of(budget("0"), state("not a time", "started"), T0);
        check("time budget: 0 is no budget, and then a bad start time does not matter", zero.off() && zero.line().isEmpty()
                && TimeBudget.startRefusal(zero, "PROJ-9", "new") == null);

        // under the budget
        TimeBudget.View under = TimeBudget.of(b120, state(T0.toString(), "started", "new"), T0.plus(Duration.ofMinutes(37)).plusSeconds(59));
        check("time budget: under the budget it shows the time used and left", under.line().contains("time used: 37 min, left: 83 min")
                && under.line().contains("of 120") && !under.spent());
        check("time budget: under the budget a new task may start", TimeBudget.startRefusal(under, "PROJ-9", "new") == null);

        // at the limit
        TimeBudget.View before = TimeBudget.of(b120, state(T0.toString(), "started", "new"), T0.plus(Duration.ofMinutes(120)).minusSeconds(1));
        TimeBudget.View at = TimeBudget.of(b120, state(T0.toString(), "started", "new"), T0.plus(Duration.ofMinutes(120)));
        check("time budget: one second before the limit a new task may start", !before.spent() && TimeBudget.startRefusal(before, "PROJ-9", "new") == null
                && before.line().contains("time used: 119 min, left: 1 min"));
        String atLimit = TimeBudget.startRefusal(at, "PROJ-9", "new");
        check("time budget: at the limit no new task starts", at.spent() && atLimit != null && atLimit.startsWith("REFUSED: PROJ-9 used its time budget")
                && atLimit.contains("time used: 120 min, left: 0 min") && atLimit.contains("Hand over to the human"));

        // past the limit
        TimeBudget.View past = TimeBudget.of(b120, state(T0.toString(), "started", "new"), T0.plus(Duration.ofMinutes(185)));
        String pastWhy = TimeBudget.startRefusal(past, "PROJ-9", "new");
        check("time budget: past the limit no new task starts, and the refusal gives the reason and the hand-over", pastWhy != null
                && pastWhy.contains("time used: 185 min, left: 0 min") && pastWhy.contains("loops.time.maxMinutes: 120")
                && pastWhy.contains("java .agent/Sdlc.java retro PROJ-9"));
        check("time budget: past the limit the line says the budget is spent", past.line().contains("time used: 185 min, left: 0 min")
                && past.line().contains("spent, no new task starts"));
        check("time budget: past the limit a task already started or approved may go on", TimeBudget.startRefusal(past, "PROJ-9", "started") == null
                && TimeBudget.startRefusal(past, "PROJ-9", "approved") == null);

        // a start time that cannot be trusted: fail closed, never a crash
        TimeBudget.View garbled = TimeBudget.of(b120, state("yesterday at nine", "started", "new"), T0);
        String garbledWhy = TimeBudget.startRefusal(garbled, "PROJ-9", "new");
        check("time budget: a start time that is not a time refuses a new task and says where it is", garbledWhy != null
                && garbledWhy.contains("cannot be read") && garbledWhy.contains("'yesterday at nine'") && garbledWhy.contains(".sdlc/PROJ-9/state.json")
                && garbled.line().startsWith("Time budget: cannot be read"));
        Map<String, Object> numeric = state(null, "started");
        numeric.put("timeBudget", Store.map("startedAt", 12.5));
        Map<String, Object> notAMap = state(null, "started");
        notAMap.put("timeBudget", "2026-03-02T09:00:00Z");
        check("time budget: a start that is a number, or a record that is not a mapping, refuses a new task",
                TimeBudget.startRefusal(TimeBudget.of(b120, numeric, T0), "PROJ-9", "new") != null
                && TimeBudget.startRefusal(TimeBudget.of(b120, notAMap, T0), "PROJ-9", "new") != null);
        TimeBudget.View future = TimeBudget.of(b120, state(T0.plus(Duration.ofHours(3)).toString(), "started", "new"), T0);
        String futureWhy = TimeBudget.startRefusal(future, "PROJ-9", "new");
        check("time budget: a start time in the future refuses a new task", futureWhy != null && futureWhy.contains("is after now")
                && !TimeBudget.recordStart(future, state(null), T0));
        TimeBudget.View skew = TimeBudget.of(b120, state(T0.plusSeconds(30).toString(), "started"), T0);
        check("time budget: a start up to a minute ahead (a clock set back a little) reads as no time used", skew.problem().isEmpty()
                && skew.usedMinutes() == 0 && skew.leftMinutes() == 120);
        TimeBudget.View missing = TimeBudget.of(b120, state(null, "approved", "new"), T0);
        String missingWhy = TimeBudget.startRefusal(missing, "PROJ-9", "new");
        check("time budget: a start time missing although a task started refuses a new task", missingWhy != null
                && missingWhy.contains("no start time is recorded") && TimeBudget.startRefusal(missing, "PROJ-9", "approved") == null);
        Map<String, Object> emptied = state(null, "new");
        emptied.put("timeBudget", new LinkedHashMap<String, Object>());
        check("time budget: an emptied record refuses a new task, even before any task started",
                TimeBudget.startRefusal(TimeBudget.of(b120, emptied, T0), "PROJ-9", "new") != null);

        // before the first task start: no start yet, the full budget is left
        TimeBudget.View fresh = TimeBudget.of(b120, state(null, "new", "new"), T0);
        check("time budget: before the first task start the full budget is left and the clock has not started", fresh.problem().isEmpty()
                && fresh.line().contains("time used: 0 min, left: 120 min") && fresh.line().contains("first task start")
                && TimeBudget.startRefusal(fresh, "PROJ-9", "new") == null);

        // the budget itself
        for (String bad : new String[] {"two hours", "-5", "1.5", "120m", "9999999"}) {
            Config c = budget(bad);
            TimeBudget.View v = TimeBudget.of(c, state(T0.toString(), "started"), T0);
            check("time budget: '" + bad + "' is no whole number of minutes: a new task is refused and config check names it", TimeBudget.minutes(c) == -1
                    && TimeBudget.startRefusal(v, "PROJ-9", "new") != null && v.line().contains("loops.time.maxMinutes")
                    && c.problems().stream().anyMatch(p -> p.startsWith("loops.time.maxMinutes must be a whole number")));
        }
        check("time budget: config check finds nothing wrong with a budget of 120 or none",
                b120.problems().stream().noneMatch(p -> p.contains("loops.time")) && none.problems().stream().noneMatch(p -> p.contains("loops.time")));
    }

    private static void flow() throws IOException {
        HandClock clock = new HandClock();
        Fakes.Recorder said = new Fakes.Recorder();
        Workflow w = new Workflow(new Fakes.Tracker(), new Fakes.Wiki(), said, clock);
        Ctx.cfg = budget("60");
        Work.save("PROJ-9", state(null, "new", "new", "new", "new"));

        check("time budget flow: the first task start starts the clock at the clock's time", w.tasks.start("PROJ-9/T1") == 0
                && T0.toString().equals(startedAt())
                && said.out.contains("Time budget: time used: 0 min, left: 60 min of 60 (since " + T0 + ")"));
        clock.now = T0.plus(Duration.ofMinutes(30));
        said.out.clear();
        check("time budget flow: a later task start keeps the first start and shows the time left", w.tasks.start("PROJ-9/T2") == 0
                && T0.toString().equals(startedAt())
                && said.out.stream().anyMatch(l -> l.contains("time used: 30 min, left: 30 min")));
        said.out.clear();
        w.tasks.list("PROJ-9");
        boolean listed = said.out.stream().anyMatch(l -> l.contains("time used: 30 min, left: 30 min"));
        said.out.clear();
        w.tasks.finish();
        check("time budget flow: tasks list and task finish show the time used and left", listed
                && said.out.stream().anyMatch(l -> l.contains("time used: 30 min, left: 30 min")));

        clock.now = T0.plus(Duration.ofMinutes(60));
        said.err.clear();
        int refused = w.tasks.start("PROJ-9/T3");
        check("time budget flow: at the limit task start refuses a new task, says why and hands over", refused == 1
                && String.join("\n", said.err).contains("REFUSED: PROJ-9 used its time budget (time used: 60 min, left: 0 min")
                && String.join("\n", said.err).contains("Hand over to the human"));
        check("time budget flow: the refused task stays new and is not the current task",
                "new".equals(Json.obj(Work.tasks(Work.state("PROJ-9")).get("PROJ-9/T3")).get("status")) && !"PROJ-9/T3".equals(Work.current().get("task")));
        clock.now = T0.plus(Duration.ofMinutes(95));
        said.out.clear();
        check("time budget flow: past the limit a task already started may start again to finish", w.tasks.start("PROJ-9/T2") == 0
                && said.out.stream().anyMatch(l -> l.contains("time used: 95 min, left: 0 min") && l.contains("spent")));
        check("time budget flow: past the limit status shows the time used and left", status().contains("Time budget: time used: ")
                && status().contains("spent, no new task starts"));

        // the hook after a tool use carries the line at most once in ten minutes
        Store.write(Ctx.work("current.json"), Store.map("story", "PROJ-9", "task", "PROJ-9/T2"));
        Files.deleteIfExists(Ctx.work("time-note.json"));
        String first = TimeBudget.hookNote(clock.now);
        String soon = TimeBudget.hookNote(clock.now.plus(Duration.ofMinutes(9)));
        String later = TimeBudget.hookNote(clock.now.plus(Duration.ofMinutes(10)));
        check("time budget flow: the hook after a tool use shows the time, then not again within ten minutes", first.contains("time used: 95 min")
                && soon.isEmpty() && later.contains("time used: 105 min"));

        // a start time that cannot be trusted, in the state a person or another tool wrote
        Map<String, Object> st = Work.state("PROJ-9");
        st.put("timeBudget", Store.map("startedAt", T0.plus(Duration.ofDays(2)).toString()));
        Work.save("PROJ-9", st);
        said.err.clear();
        check("time budget flow: a start time in the future refuses a new task, never a crash", w.tasks.start("PROJ-9/T4") == 1
                && String.join("\n", said.err).contains("is after now"));
        st.put("timeBudget", Store.map("startedAt", "noon"));
        Work.save("PROJ-9", st);
        said.err.clear();
        check("time budget flow: a start time that is not a time refuses a new task", w.tasks.start("PROJ-9/T4") == 1
                && String.join("\n", said.err).contains("is not a time"));
        check("time budget flow: status shows that the budget cannot be read", status().contains("Time budget: cannot be read"));
        Files.writeString(Work.storyDir("PROJ-9").resolve("state.json"), "{ not json");
        said.err.clear();
        check("time budget flow: a state file that cannot be read refuses a new task, and does not start the clock again", w.tasks.start("PROJ-9/T4") == 1
                && String.join("\n", said.err).contains("state.json cannot be read") && !Work.state("PROJ-9").containsKey("timeBudget"));

        // no budget: the same flow as before the time budget
        Ctx.cfg = budget(null);
        Work.save("PROJ-9", state(null, "new", "new"));
        said.out.clear();
        said.err.clear();
        check("time budget flow: with no budget a task starts at any time, nothing is written or shown", w.tasks.start("PROJ-9/T1") == 0
                && !Work.state("PROJ-9").containsKey("timeBudget") && said.out.stream().noneMatch(l -> l.contains("Time budget"))
                && !status().contains("Time budget") && TimeBudget.hookNote(clock.now.plus(Duration.ofDays(1))).isEmpty());
    }

    // The recorded start, or "" when there is none: a fault that writes no record fails a check, not the whole run.
    private static String startedAt() {
        return Work.state("PROJ-9").get("timeBudget") instanceof Map<?, ?> m ? String.valueOf(m.get("startedAt")) : "";
    }

    private static String status() {
        PrintStream out = System.out;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        System.setOut(new PrintStream(sink, true, StandardCharsets.UTF_8));
        try {
            Status.run();
        } finally {
            System.setOut(out);
        }
        return sink.toString(StandardCharsets.UTF_8);
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
