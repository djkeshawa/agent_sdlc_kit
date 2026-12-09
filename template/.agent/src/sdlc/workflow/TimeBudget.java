package sdlc.workflow;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

import sdlc.core.Config;
import sdlc.core.Store;
import sdlc.core.Work;
import sdlc.util.Json;

// The time budget of a story (loops.time.maxMinutes, 0 = none): the agents see how much time they used and have left,
// and past the budget the tool starts no new task. The clock is the wall clock (UTC instants) the caller passes in:
// each command is a new process, so only a time every process can read survives from one command to the next, and a
// time the machine spent asleep counts as used. The start is written once, into the story's state under .sdlc/,
// which agents cannot edit, by the story's first task start. A start that cannot be read, that lies in the future,
// or that is missing although a task already started is a problem: no new task starts until a person fixes it.
public final class TimeBudget {
    public static final String KEY = "loops.time.maxMinutes";
    static final String FIELD = "timeBudget";
    static final String STARTED = "startedAt";
    // A start up to this far after now is read as now: a clock that a time server set back a little is no fault.
    static final Duration SKEW = Duration.ofMinutes(1);

    private TimeBudget() {}

    // budget: minutes, 0 = none. start: null before the first task start. problem: why the budget cannot be read, or "".
    public record View(int budget, Instant start, Duration used, String problem) {
        public boolean off() {
            return budget == 0 && problem.isEmpty();
        }

        public long usedMinutes() {
            return used.toMinutes();
        }

        public long leftMinutes() {
            return Math.max(0, budget - usedMinutes());
        }

        // At the limit or past it: no time is left to start a task.
        public boolean spent() {
            return problem.isEmpty() && budget > 0 && start != null && used.compareTo(Duration.ofMinutes(budget)) >= 0;
        }

        // The line the tool shows the agents; "" with no budget.
        public String line() {
            if (off()) return "";
            if (!problem.isEmpty()) return "Time budget: cannot be read, no new task starts: " + problem;
            String used = "time used: " + usedMinutes() + " min, left: " + leftMinutes() + " min";
            if (start == null) return "Time budget: " + used + " of " + budget + " (" + KEY + "; the clock starts at the story's first task start)";
            return "Time budget: " + used + " of " + budget + " (since " + start + ")" + (spent() ? ": spent, no new task starts; a started task may finish" : "");
        }
    }

    // The configured budget in minutes, or -1 when the value is not a whole number of minutes.
    public static int minutes(Config cfg) {
        String v = cfg.str(KEY, "0");
        if (!v.matches("[0-9]{1,6}")) return -1;
        return Integer.parseInt(v);
    }

    public static String configProblem(Config cfg) {
        return minutes(cfg) < 0 ? KEY + " is '" + cfg.str(KEY) + "': it must be a whole number of minutes, 0 for no budget" : "";
    }

    public static View of(Config cfg, Map<String, Object> state, Instant now) {
        int budget = minutes(cfg);
        if (budget < 0) return new View(0, null, Duration.ZERO, configProblem(cfg));
        if (budget == 0) return new View(0, null, Duration.ZERO, "");
        String story = Work.str(state.get("story"));
        String where = FIELD + "." + STARTED + " in .sdlc/" + story + "/state.json";
        Object rec = state.get(FIELD);
        Object raw = rec instanceof Map<?, ?> m ? m.get(STARTED) : null;
        if (raw == null) {
            if (rec != null || anyTaskStarted(state)) {
                return new View(budget, null, Duration.ZERO, "no start time is recorded (" + where + ") although " + (rec != null ? "the record is there" : "a task of " + story + " already started")
                        + ". A person writes the time the work started there, as \"" + STARTED + "\": \"2026-01-31T09:00:00Z\", or sets " + KEY + " to 0");
            }
            return new View(budget, null, Duration.ZERO, "");
        }
        Instant start;
        try {
            start = Instant.parse(raw.toString().strip());
        } catch (DateTimeParseException e) {
            return new View(budget, null, Duration.ZERO, "the start time '" + Work.str(raw) + "' (" + where + ") is not a time like 2026-01-31T09:00:00Z. A person corrects it");
        }
        if (start.isAfter(now.plus(SKEW))) {
            return new View(budget, start, Duration.ZERO, "the start time " + start + " (" + where + ") is after now (" + now + "): the clock was set back or the file was changed. A person corrects the clock or that time");
        }
        Duration used = start.isAfter(now) ? Duration.ZERO : Duration.between(start, now);
        return new View(budget, start, used, "");
    }

    // As of(), for a story on disk: a state file that is there but cannot be read would read as a story with no start
    // and no started task, so the clock would start again; with a budget set that is a problem, not a fresh start.
    public static View of(Config cfg, String story, Map<String, Object> state, Instant now) {
        View v = of(cfg, state, now);
        if (v.off() || !v.problem().isEmpty()) return v;
        java.nio.file.Path file = Work.storyDir(story).resolve("state.json");
        try {
            if (java.nio.file.Files.exists(file) && !(Json.parse(java.nio.file.Files.readString(file)) instanceof Map<?, ?>)) throw new IllegalArgumentException("not a JSON object");
        } catch (java.io.IOException | RuntimeException e) {
            return new View(v.budget(), null, Duration.ZERO, ".sdlc/" + story + "/state.json cannot be read (" + e.getMessage() + "), so the start time is not known. A person repairs it");
        }
        return v;
    }

    static boolean anyTaskStarted(Map<String, Object> state) {
        for (Object t : Work.tasks(state).values()) {
            String status = Work.str(Json.obj(t).get("status"));
            if (!status.isEmpty() && !status.equals("new")) return true;
        }
        return false;
    }

    // Why the task may not start, or null. A task that started before (status started or approved) may go on:
    // the budget stops new work, not the work already begun.
    public static String startRefusal(View v, String story, String taskStatus) {
        if (v.off()) return null;
        boolean begun = "started".equals(taskStatus) || "approved".equals(taskStatus);
        if (!v.problem().isEmpty() && !begun) {
            return "REFUSED: the time budget of " + story + " cannot be read: " + v.problem() + ". No new task starts until then. Hand over to the human.";
        }
        if (v.spent() && !begun) {
            return "REFUSED: " + story + " used its time budget (time used: " + v.usedMinutes() + " min, left: 0 min, " + KEY + ": " + v.budget()
                    + "). No new task starts; a task already started may finish. Hand over to the human (java .agent/Sdlc.java retro " + story + ").";
        }
        return null;
    }

    // The hook after a tool use carries the time line at most once in NOTE_EVERY, so an agent sees its time without a
    // line on every tool use. The stamp lives in .sdlc/, like the other state.
    static final Duration NOTE_EVERY = Duration.ofMinutes(10);

    public static String hookNote(Instant now) {
        String story = Work.currentStory();
        if (!Work.isKey(story)) return "";
        View v = of(sdlc.core.Ctx.cfg, story, Work.state(story), now);
        if (v.off() || v.start() == null && v.problem().isEmpty()) return "";
        java.nio.file.Path stamp = sdlc.core.Ctx.work("time-note.json");
        if (!noteDue(Store.read(stamp), now)) return "";
        Store.write(stamp, Store.map("at", now.toString()));
        return v.line();
    }

    static boolean noteDue(Map<String, Object> stamp, Instant now) {
        try {
            Instant last = Instant.parse(Work.str(stamp.get("at")));
            return last.isAfter(now) || !last.plus(NOTE_EVERY).isAfter(now);
        } catch (DateTimeParseException e) {
            return true;
        }
    }

    // Writes the start into the state once, at the story's first task start with a budget set. Returns whether it wrote.
    public static boolean recordStart(View v, Map<String, Object> state, Instant now) {
        if (v.off() || !v.problem().isEmpty() || v.start() != null) return false;
        state.put(FIELD, Store.map(STARTED, now.toString()));
        return true;
    }
}
