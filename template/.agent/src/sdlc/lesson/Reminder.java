package sdlc.lesson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import sdlc.check.Change;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.Trusted;
import sdlc.lesson.CodePattern.Hit;
import sdlc.lesson.Lesson.Finder;
import sdlc.util.SafeOut;

// Says a lesson when a change repeats its mistake, and only then: after an edit, at a commit and in sdlc check. Code that was there before the
// change is not the change's mistake and is not named.
public final class Reminder {
    private Reminder() {}

    private record Repeat(Lesson lesson, String path, int line, String code) {
        String place() {
            return SafeOut.oneLine(path) + ":" + line + "  " + SafeOut.oneLine(SafeOut.abbreviate(code, 160));
        }
    }

    // A lesson speaks only while its own lines still show the mistake and its correction. `lesson list` names one that lost its proof.
    static boolean proven(Lesson l) {
        return l.byTest() || (l.diff().isEmpty() ? !l.fix().isEmpty() : l.finder().shownByItsLines(l.files().get(0)));
    }

    private static List<Finder> finders(Lessons.Read read) {
        return read.lessons().stream().filter(l -> !l.byTest() && proven(l)).map(Lesson::finder).toList();
    }

    private static List<Repeat> repeats(List<Finder> finders, String path, String now, String before) {
        List<Repeat> out = new ArrayList<>();
        if (now == null || now.equals(before)) return out;
        for (Finder f : finders) {
            if (!f.watches(path)) continue;
            List<Hit> hits = f.hits(path, now);
            if (hits.isEmpty()) continue;
            String[] lines = now.split("\n", -1);
            for (Hit h : Lesson.added(hits, f.hits(path, before))) out.add(new Repeat(f.lesson, path, h.line(), lines[h.line() - 1].strip()));
        }
        return out;
    }

    // After an edit: what the files say now against the last commit. Each thing is said once in a session, so a place that is right as it is
    // does not come up again at every edit.
    public static List<String> afterEdit(List<String> paths, Object session) {
        Lessons.Read read = Lessons.ofCheckout();
        boolean plain = paths.contains(Lessons.PLAIN);
        if (read.lessons().isEmpty() && !plain) return List.of();
        List<Finder> finders = finders(read);
        Map<String, String> committed = finders.isEmpty() ? Map.of() : Git.prefetch(paths.stream().map(p -> "HEAD:" + p).toList());
        Told told = new Told(session);
        List<String> notes = new ArrayList<>();
        if (plain && told.first(PROVE)) notes.add(PROVE);
        for (String path : paths) {
            for (Repeat r : repeats(finders, path, Places.read(path), committed.get("HEAD:" + path))) if (told.first(r.lesson.say() + "\0" + path + "\0" + r.code)) notes.add(full(r));
            for (Lesson l : read.lessons()) {
                if (l.byTest() && l.finder().watches(path) && told.first(l.say())) {
                    notes.add("This team once corrected a mistake in " + SafeOut.oneLine(path) + ". Lesson: " + l.say() + "\nThe test " + SafeOut.oneLine(l.test()) + " fails when it comes back. Run it before you finish.");
                }
            }
        }
        told.save();
        return notes;
    }

    // Said when an agent writes a plain lesson, and not in the rules that every session reads.
    static final String PROVE = "Is this lesson about a mistake in code that you corrected? Then let the kit watch for it. Commit the fix and run\n"
            + "java .agent/Sdlc.java lesson learn <commit of the fix>\nWhen the lesson is proven, take its plain line out again. A rule that code cannot show stays here.";

    private static String full(Repeat r) {
        StringBuilder text = new StringBuilder("This edit repeats a mistake that this team already corrected.\n").append(r.place()).append("\nLesson: ").append(r.lesson.say());
        if (!r.lesson.diff().isEmpty()) text.append("\nIt was corrected like this").append(r.lesson.fix().isEmpty() ? "" : " in " + r.lesson.fix()).append(":\n").append(String.join("\n", r.lesson.diff()));
        return text.append("\nCorrect it now in the same way. If this place is right as it is, leave it and tell the person why.").toString();
    }

    private static final class Told {
        private final String session;
        private final Map<String, Object> said = new LinkedHashMap<>();
        private boolean more;

        Told(Object session) {
            this.session = session == null ? "" : session.toString();
            Map<String, Object> saved = this.session.isEmpty() ? Map.of() : Store.read(Ctx.work("lessons-told.json"));
            if (this.session.equals(saved.get("session")) && saved.get("said") instanceof Map<?, ?> m) m.forEach((k, v) -> said.put(k.toString(), v));
        }

        boolean first(String what) {
            boolean first = said.put(sdlc.util.Digests.sha256(what), true) == null;
            more |= first;
            return first;
        }

        void save() {
            if (more && !session.isEmpty()) Store.write(Ctx.work("lessons-told.json"), Store.map("session", session, "said", said));
        }
    }

    // At a commit: the staged files against the last commit, one line each.
    public static List<String> atCommit(List<String> staged) {
        Lessons.Read read = Lessons.ofCheckout();
        List<Finder> finders = finders(read);
        if (finders.isEmpty() || staged.isEmpty()) return List.of();
        List<String> objects = new ArrayList<>();
        for (String path : staged) if (finders.stream().anyMatch(f -> f.watches(path))) objects.addAll(List.of(":" + path, "HEAD:" + path));
        Map<String, String> texts = Git.prefetch(objects);
        List<String> out = new ArrayList<>();
        for (String path : staged) for (Repeat r : repeats(finders, path, texts.get(":" + path), texts.get("HEAD:" + path))) out.add("Repeats a corrected mistake: " + r.place() + "  (" + r.lesson.say() + ")");
        return out;
    }

    // The part of sdlc check on lessons. A repeated mistake fails the check. In CI the lessons are those of the base branch, as a change must not
    // take away the lesson it breaks.
    public static int check(Map<String, String> opt, int exit) {
        if (exit > 1 || List.of("pr-report", "landed", "since", "stop-hook", "mandate").stream().anyMatch(opt::containsKey)) return exit;
        Change change = Change.of(opt.get("base"));
        Lessons.Read before = Lessons.parse(change.before(Lessons.FILE)), after = Lessons.parse(change.after(Lessons.FILE)), read = Trusted.inCi() ? before : after;
        if (before.lessons().isEmpty() && after.lessons().isEmpty() && read.problems().isEmpty()) return exit;
        List<Repeat> repeats = new ArrayList<>();
        List<Finder> finders = finders(read);
        Map<String, String> moved = new LinkedHashMap<>();
        for (String path : change.paths("D")) if (finders.stream().anyMatch(f -> f.watches(path))) moved.put(path, change.before(path));
        for (Change.File file : change.files) {
            String path = file.path();
            if (file.status().equals("D") || change.submodules.contains(path) || finders.stream().noneMatch(f -> f.watches(path))) continue;
            // a file git shows as new may be one that this change takes away elsewhere
            String old = file.status().equals("A") ? moved.values().stream().filter(java.util.Objects::nonNull).reduce("", (a, b) -> a + "\n" + b) : change.before(path);
            repeats.addAll(repeats(finders, path, change.after(path), old));
        }
        java.io.PrintStream out = SafeOut.stream(System.out);
        out.println();
        out.println("Lessons of this team");
        for (Repeat r : repeats) {
            out.println("  PROBLEM  repeats a corrected mistake: " + r.place());
            out.println("           " + r.lesson.say() + (r.lesson.fix().isEmpty() ? "" : " (corrected in " + r.lesson.fix() + ")"));
        }
        for (Lesson l : read.lessons()) if (l.byTest() && change.files.stream().anyMatch(f -> l.finder().watches(f.path()))) out.println("  note     run " + l.test() + ": " + l.say());
        for (Lesson l : before.lessons()) if (!after.lessons().contains(l)) out.println("  note     this change removes or edits the lesson \"" + l.say() + "\"");
        for (String p : read.problems()) out.println("  note     not used: " + p);
        for (Lesson l : read.lessons()) if (!proven(l)) out.println("  note     lost its proof and says nothing: \"" + l.say() + "\" (see lesson list)");
        if (repeats.isEmpty()) out.println("  " + finders.size() + (finders.size() == 1 ? " lesson" : " lessons") + " watched, none repeated");
        return repeats.isEmpty() ? exit : 1;
    }
}
