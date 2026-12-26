package sdlc.lesson;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.check.Change;
import sdlc.check.ChangeHunk;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.UsageException;
import sdlc.lesson.CodePattern.Hit;
import sdlc.lesson.Lesson.Finder;
import sdlc.util.Proc;

// The change that corrected a mistake: a commit, or the edits not committed yet. A check is proven when it finds the mistake in the code before
// the change, finds less of it after, and finds none in what the change wrote.
final class Fix {
    static final int MAX_FILES = 400, MAX_CHARS = 1 << 20;
    private static final int SHORT = 12;

    record Place(String path, Hit hit) {}

    // gone: mistakes the fix took away. wrote: places in the fixed code that the check would call a mistake.
    record Proof(List<Place> gone, List<Place> wrote) {
        boolean proven() {
            return !gone.isEmpty() && wrote.isEmpty();
        }
    }

    final Change change;
    final String id;
    final Map<String, String> before = new LinkedHashMap<>(), after = new LinkedHashMap<>();

    private Fix(Change change, String id) {
        this.change = change;
        this.id = id;
        if (change.files.size() > MAX_FILES) throw new UsageException("this change has " + change.files.size() + " files. A lesson is learned from the commit that corrects one mistake");
        for (Change.File f : change.files) {
            if (f.path().equals(Lessons.FILE) || change.submodules.contains(f.path())) continue;
            if (!f.status().equals("A")) put(before, f.path(), change.before(f.path()));
            if (!f.status().equals("D")) put(after, f.path(), change.after(f.path()));
        }
    }

    private static void put(Map<String, String> texts, String path, String text) {
        if (usable(text) != null) texts.put(path, text);
    }

    // null for what is no text, or a very large one.
    static String usable(String text) {
        return text != null && text.length() <= MAX_CHARS && text.indexOf('\0') < 0 ? text : null;
    }

    // ref empty: what is not committed, else the last commit.
    static Fix of(String ref) {
        if (ref.isEmpty()) {
            Change open = Change.of("HEAD");
            boolean onlyLessons = open.files.stream().allMatch(f -> f.path().equals(Lessons.FILE) || f.path().equals(Lessons.PLAIN));
            if (!onlyLessons) return new Fix(open, "");
            ref = "HEAD";
        }
        String commit = ref.startsWith("-") ? "" : Git.commitId(ref);
        if (commit.isEmpty()) throw new UsageException(ref + " is not a commit of this repository. Name the commit that corrected the mistake");
        return new Fix(Change.ofCommit(commit), commit.substring(0, 12));
    }

    String name() {
        return id.isEmpty() ? "your open edits" : id;
    }

    Proof prove(Finder finder) {
        return new Proof(differ(finder, before, after), differ(finder, after, before));
    }

    // The hits in one side that the other side does not have, by their code over all files: moved code is no mistake made or mended.
    private static List<Place> differ(Finder finder, Map<String, String> here, Map<String, String> there) {
        List<Hit> others = new ArrayList<>();
        List<Place> places = new ArrayList<>();
        here.forEach((path, text) -> {
            if (finder.watches(path)) for (Hit h : finder.hits(path, text)) places.add(new Place(path, h));
        });
        if (places.isEmpty()) return places;
        there.forEach((path, text) -> {
            if (finder.watches(path)) others.addAll(finder.hits(path, text));
        });
        // same place first, so that of two equal hits the one that stayed is the one taken off
        List<String> left = new ArrayList<>(others.stream().map(Hit::code).toList());
        return places.stream().filter(p -> !left.remove(p.hit.code())).toList();
    }

    private static Proc diff(int context, List<String> range) {
        List<String> command = new ArrayList<>(List.of("git", "-c", "core.quotePath=false", "-c", "diff.algorithm=myers", "diff", "--unified=" + context, "--inter-hunk-context=0", "--no-color", "--no-ext-diff",
                "--no-textconv", "--no-renames", "--ignore-submodules=all", "--src-prefix=a/", "--dst-prefix=b/"));
        command.addAll(range);
        return Proc.run(Ctx.root, command.toArray(new String[0]));
    }

    private List<ChangeHunk.Hunk> hunks() {
        Proc diff = diff(3, List.of(change.base, change.head));
        if (!diff.ok()) throw new UsageException("git diff failed: " + diff.err().strip());
        return ChangeHunk.parse(diff.out()).hunks();
    }

    // The lines that a change wrote, by file, numbered as after it. A file git does not track is not in it; empty where git gives no answer.
    static Map<String, BitSet> written(List<String> range) {
        Map<String, BitSet> lines = new HashMap<>();
        Proc diff = diff(0, range);
        if (diff.ok()) for (ChangeHunk.Hunk h : ChangeHunk.parse(diff.out()).hunks()) lines.computeIfAbsent(h.path(), p -> new BitSet()).set(h.newStart(), h.newStart() + h.newCount());
        return lines;
    }

    // The few lines of the fix that show the mistake and its correction by themselves: the check finds it in the - side and not in the + side.
    List<String> lines(Lesson lesson, Proof proof) {
        List<ChangeHunk.Hunk> hunks = hunks();
        for (Place p : proof.gone) for (ChangeHunk.Hunk h : hunks) {
            if (!h.path().equals(p.path) || p.hit.line() < h.oldStart() || p.hit.lastLine() >= h.oldStart() + h.oldCount()) continue;
            int from = at(h, p.hit.line()), to = at(h, p.hit.lastLine()) + 1;
            List<String> all = h.lines();
            while (from > 0 && all.get(from - 1).charAt(0) != ' ') from--;
            while (to < all.size() && all.get(to).charAt(0) != ' ') to++;
            if (to - from <= SHORT && shows(lesson, p.path, all.subList(from, to))) return dedent(all.subList(from, to));
            if (all.size() <= Lesson.LINES && shows(lesson, p.path, all)) return dedent(all);
            int first = at(h, p.hit.line()), last = at(h, p.hit.lastLine()) + 1;
            for (int more = 0; more < Lesson.LINES; more++) {
                List<String> part = all.subList(Math.max(0, first - more / 2), Math.min(all.size(), last + more));
                if (shows(lesson, p.path, part) && part.stream().anyMatch(l -> l.charAt(0) == '+')) return dedent(part);
            }
        }
        return List.of();
    }

    private static int at(ChangeHunk.Hunk h, int oldLine) {
        int nr = h.oldStart() - 1;
        for (int i = 0; i < h.lines().size(); i++) if (h.lines().get(i).charAt(0) != '+' && ++nr == oldLine) return i;
        return h.lines().size() - 1;
    }

    private static boolean shows(Lesson l, String path, List<String> lines) {
        Lesson with = l.with(lines);
        return with.linesFit() && with.finder().shownByItsLines(path);
    }

    private static List<String> dedent(List<String> lines) {
        int least = Integer.MAX_VALUE;
        for (String l : lines) {
            String text = l.substring(1);
            if (!text.isBlank()) least = Math.min(least, text.length() - text.stripLeading().length());
        }
        int cut = least == Integer.MAX_VALUE ? 0 : least;
        return lines.stream().map(l -> l.charAt(0) + (l.length() > cut ? l.substring(1 + cut) : "")).map(String::stripTrailing).map(l -> l.isEmpty() ? " " : l).toList();
    }
}
