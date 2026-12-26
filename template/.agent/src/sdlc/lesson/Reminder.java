package sdlc.lesson;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import sdlc.check.Change;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.lesson.CodePattern.Hit;
import sdlc.lesson.Fix.Place;
import sdlc.lesson.Lesson.Finder;
import sdlc.util.SafeOut;

// Says a lesson when a change adds a place with its mistake, and only then: after an edit, at a commit and in sdlc check. It only informs: nothing
// here fails a check or stops a commit, whatever the file of the lessons holds.
public final class Reminder {
    private static final int SHOWN = 5, LIKENESS = 200, PAIRS = 100_000;

    private Reminder() {}

    // A file before and after a change; "" where there is none.
    private record Edited(String path, String before, String now) {}

    private record Repeat(Lesson lesson, String path, int line, String code) {
        String place() {
            return SafeOut.oneLine(path) + ":" + line + "  " + SafeOut.oneLine(SafeOut.abbreviate(code, 160));
        }
    }

    // Files of a change that a lesson watches. from, to: a commit, a tree or "" for the index; to null: as they are on disk.
    private static List<Edited> read(List<Finder> finders, Collection<String> paths, String from, String to) {
        List<String> watched = paths.stream().distinct().filter(p -> finders.stream().anyMatch(f -> f.watches(p))).toList();
        Map<String, String> before = texts(from, watched), now = new HashMap<>();
        if (to == null) for (String path : watched) now.put(path, Places.read(path));
        else now = texts(to, watched);
        List<Edited> files = new ArrayList<>();
        // a file too large to read on one side is left out: its old places would look new
        for (String path : watched) if (before.get(path) != null && now.get(path) != null) files.add(new Edited(path, before.get(path), now.get(path)));
        return files;
    }

    private static Map<String, String> texts(String ref, List<String> paths) {
        Map<String, String> texts = new HashMap<>();
        Git.readFiles(Ctx.root, ref, paths, (path, text) -> texts.put(path, text == null ? "" : Fix.usable(text)));
        return texts;
    }

    // The places are counted over all files of the change together, so code that was edited or moved is not new.
    private static List<Repeat> repeats(List<Finder> finders, List<Edited> files) {
        List<Repeat> out = new ArrayList<>();
        for (Finder f : finders) {
            List<Place> before = new ArrayList<>(), now = new ArrayList<>();
            Map<String, String> texts = new HashMap<>();
            for (Edited e : files) {
                if (!f.watches(e.path) || e.before.equals(e.now)) continue;
                for (Hit h : f.hits(e.path, e.before)) before.add(new Place(e.path, h));
                for (Hit h : f.hits(e.path, e.now)) now.add(new Place(e.path, h));
                texts.put(e.path, e.now);
            }
            List<Place> added = added(now, before);
            if (added.isEmpty() || !f.lesson.unproven().isEmpty()) continue;
            for (Place p : added) out.add(new Repeat(f.lesson, p.path(), p.hit().line(), texts.get(p.path()).split("\n", -1)[p.hit().line() - 1].strip()));
        }
        return out;
    }

    // As many places as the change adds. Each old place stands for one of now: the same code, else the code most like it, first in its own file.
    private static List<Place> added(List<Place> now, List<Place> before) {
        if (now.size() <= before.size()) return List.of();
        List<Place> left = now, old = before;
        List<Function<Place, String>> same = List.of(p -> p.path() + "\0" + p.hit().code(), p -> p.hit().code());
        for (Function<Place, String> key : same) {
            List<Place> rest = minus(left, old, key);
            old = minus(old, left, key);
            left = rest;
        }
        if ((long) old.size() * left.size() > PAIRS) return left.subList(old.size(), left.size());
        for (Place o : old) {
            Place most = left.get(0);
            for (Place p : left) if (likeness(o, p) > likeness(o, most)) most = p;
            left.remove(most);
        }
        return left;
    }

    private static List<Place> minus(List<Place> of, List<Place> taken, Function<Place, String> key) {
        Map<String, Integer> counts = new HashMap<>();
        for (Place p : taken) counts.merge(key.apply(p), 1, Integer::sum);
        List<Place> left = new ArrayList<>();
        for (Place p : of) if (counts.merge(key.apply(p), -1, Integer::sum) < 0) left.add(p);
        return left;
    }

    private static int likeness(Place a, Place b) {
        String x = a.hit().code(), y = b.hit().code();
        int most = Math.min(LIKENESS, Math.min(x.length(), y.length())), start = 0, end = 0;
        while (start < most && x.charAt(start) == y.charAt(start)) start++;
        while (end < most && x.charAt(x.length() - 1 - end) == y.charAt(y.length() - 1 - end)) end++;
        return start + end + (a.path().equals(b.path()) ? 2 * LIKENESS + 1 : 0);
    }

    private static List<Finder> finders(Lessons.Read read) {
        return read.lessons().stream().map(Lesson::finder).toList();
    }

    // Lessons are a help beside the work of a hook or a check: whatever goes wrong with them is one line of theirs.
    private static List<String> lines(Supplier<List<String>> lessons) {
        try {
            return lessons.get();
        } catch (RuntimeException e) {
            return List.of("The proven lessons could not be looked at: " + SafeOut.oneLine(SafeOut.abbreviate(String.valueOf(e.getMessage()), 200)));
        }
    }

    // After an edit: what the files say now against the last commit. Each thing is said once in a session, so a place that is right as it is
    // does not come up again at every edit.
    public static List<String> afterEdit(List<String> paths, Object session) {
        return lines(() -> edit(paths, session));
    }

    private static List<String> edit(List<String> paths, Object session) {
        Lessons.Read read = Lessons.ofCheckout();
        boolean plain = paths.contains(Lessons.PLAIN) && Lessons.there();
        if (read.empty() && !plain) return List.of();
        Told told = new Told(session);
        List<String> notes = new ArrayList<>();
        if (plain && told.first(PROVE)) notes.add(PROVE);
        for (String p : read.problems()) if (told.first(p)) notes.add("A proven lesson is not used: " + p);
        Map<Lesson, List<Repeat>> fresh = new LinkedHashMap<>();
        for (Repeat r : ofEdit(finders(read), paths)) if (told.first(r.lesson.say() + "\0" + r.path + "\0" + r.code)) fresh.computeIfAbsent(r.lesson, l -> new ArrayList<>()).add(r);
        fresh.forEach((lesson, repeats) -> notes.add(full(lesson, repeats)));
        told.save();
        return notes;
    }

    // The other open edits are read only where the edited files hold more places than before: the code may come from one of them.
    private static List<Repeat> ofEdit(List<Finder> finders, List<String> paths) {
        List<Edited> files = read(finders, paths, "HEAD", null);
        List<Repeat> repeats = repeats(finders, files);
        if (repeats.isEmpty()) return repeats;
        Set<String> all = new LinkedHashSet<>(paths);
        all.addAll(Git.names("diff", "--name-only", "-z", "--no-renames", "HEAD"));
        all.addAll(Git.names("ls-files", "--others", "--exclude-standard", "-z"));
        return repeats(finders, read(finders, all, "HEAD", null)).stream().filter(r -> paths.contains(r.path)).toList();
    }

    // Said when an agent writes a plain lesson, and not in the rules that every session reads.
    static final String PROVE = "Is this lesson about a mistake in code that you corrected? Then let the kit watch for it. Commit the fix and run\n"
            + "java .agent/Sdlc.java lesson learn <commit of the fix> --find '<code of the mistake>' --say \"<what to do instead>\"\n"
            + "When the lesson is proven, take its plain line out again. A rule that code cannot show stays here.";

    private static String full(Lesson lesson, List<Repeat> repeats) {
        StringBuilder text = new StringBuilder("This edit repeats a mistake that this team already corrected.\n");
        for (Repeat r : repeats.subList(0, Math.min(SHOWN, repeats.size()))) text.append(r.place()).append('\n');
        if (repeats.size() > SHOWN) text.append("and ").append(repeats.size() - SHOWN).append(" more\n");
        return text.append("Lesson: ").append(lesson.say()).append("\nIt was corrected like this").append(lesson.fix().isEmpty() ? "" : " in " + lesson.fix()).append(":\n").append(String.join("\n", lesson.diff()))
                .append("\nCorrect it now in the same way. If this place is right as it is, leave it and tell the person why.").toString();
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
            if (!more || session.isEmpty()) return;
            try {
                Store.write(Ctx.work("lessons-told.json"), Store.map("session", session, "said", said));
            } catch (java.io.UncheckedIOException ignored) {
                // said again at the next edit
            }
        }
    }

    // At a commit: the staged files, deleted ones too, against the last commit, one line each.
    public static List<String> atCommit(List<String> staged) {
        return lines(() -> {
            Lessons.Read read = Lessons.ofCheckout();
            List<Finder> finders = finders(read);
            List<String> out = new ArrayList<>();
            for (Repeat r : repeats(finders, read(finders, staged, "HEAD", ""))) out.add("Repeats a corrected mistake: " + r.place() + "  (" + r.lesson.say() + ")");
            for (String p : read.problems()) out.add("A proven lesson is not used: " + p);
            return out.stream().map(SafeOut::oneLine).toList();
        });
    }

    // The part of sdlc check on lessons, printed after the check has its result, which it does not see.
    public static void check(Map<String, String> opt) {
        if (List.of("pr-report", "landed", "since", "stop-hook", "mandate").stream().anyMatch(opt::containsKey)) return;
        List<String> lines = lines(() -> ofChange(Change.of(opt.get("base"))));
        if (lines.isEmpty()) return;
        PrintStream out = SafeOut.stream(System.out);
        out.println();
        out.println("Lessons of this team (for information: they never change the result of the check)");
        for (String line : lines) out.println("  " + line);
    }

    private static List<String> ofChange(Change change) {
        Lessons.Read before = Lessons.parse(change.before(Lessons.FILE)), now = Lessons.ofCheckout();
        List<String> out = new ArrayList<>();
        if (before.empty() && now.empty()) return out;
        List<Finder> finders = finders(now);
        List<String> paths = change.files.stream().map(Change.File::path).filter(p -> !change.submodules.contains(p)).toList();
        List<Repeat> repeats = repeats(finders, read(finders, paths, change.base, change.head));
        for (Repeat r : repeats) {
            out.add("REPEATED  " + r.place());
            out.add("          " + r.lesson.say() + (r.lesson.fix().isEmpty() ? "" : " (corrected in " + r.lesson.fix() + ")"));
        }
        for (Lesson l : before.lessons()) if (!now.lessons().contains(l)) out.add("note      this change removes or edits the lesson \"" + l.say() + "\"");
        for (String p : now.problems()) out.add("note      not used: " + p);
        int proven = 0;
        for (Lesson l : now.lessons()) {
            String why = l.unproven();
            if (why.isEmpty()) proven++;
            else out.add("note      not proven, so it says nothing: \"" + l.say() + "\" (" + why + ")");
        }
        if (repeats.isEmpty()) out.add(proven + (proven == 1 ? " lesson" : " lessons") + " watched, none repeated");
        return out;
    }
}
