package sdlc.lesson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.UsageException;
import sdlc.lesson.CodePattern.Hit;
import sdlc.lesson.Fix.Place;
import sdlc.lesson.Lesson.Finder;
import sdlc.util.Proc;

// Where else a check speaks: in the code as it is today, and in what past commits wrote.
final class Places {
    static final int COMMITS = 1000;
    private static final String NONE = "0".repeat(40);

    private Places() {}

    // One list per finder. The files git tracks or would add, as they are on disk.
    static List<List<Place>> today(List<Finder> finders) {
        Proc p = Proc.run(Ctx.root, "git", "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--deduplicate");
        if (!p.ok()) throw new UsageException("git ls-files failed: " + p.err().strip());
        List<List<Place>> found = new ArrayList<>();
        for (int i = 0; i < finders.size(); i++) found.add(new ArrayList<>());
        for (String path : new java.util.TreeSet<>(List.of(p.out().split("\0")))) {
            if (path.isEmpty() || finders.stream().noneMatch(f -> f.watches(path))) continue;
            String text = read(path);
            for (int i = 0; text != null && i < finders.size(); i++) {
                if (finders.get(i).watches(path)) for (Hit h : finders.get(i).hits(path, text)) found.get(i).add(new Place(path, h));
            }
        }
        return found;
    }

    // null: not a plain file of text, or a very large one.
    static String read(String path) {
        try {
            Path file = Ctx.root.resolve(path);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > Fix.MAX_CHARS) return null;
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            return text.indexOf('\0') < 0 ? text : null;
        } catch (IOException | java.nio.file.InvalidPathException e) {
            return null;
        }
    }

    // A commit that wrote what the check calls a mistake. later: after the fix.
    record Wrote(String id, String day, String subject, boolean later, String path, Hit hit) {}

    private record Entry(String path, String before, String after) {}

    // wrong: what the check speaks of. anyway: also where the code of --without keeps it quiet, so that a commit that only takes that code away wrote nothing.
    private record Hits(List<Hit> wrong, List<Hit> anyway) {}

    private record Commit(String id, String day, String subject, List<Entry> files) {}

    // The newest commits of this branch, merges left out: each stands for itself. The fix is no repeat.
    static List<List<Wrote>> history(List<Finder> finders, String fix) {
        List<List<Wrote>> found = new ArrayList<>();
        for (int i = 0; i < finders.size(); i++) found.add(new ArrayList<>());
        if (!Git.refExists("HEAD")) return found;
        List<Commit> commits = commits(finders);
        String self = fix.isEmpty() ? "" : Git.commitId(fix);
        Set<String> earlier = new HashSet<>(self.isEmpty() ? List.of() : Proc.run(Ctx.root, "git", "rev-list", self).out().lines().toList());
        Map<String, List<Hits>> hits = blobs(finders, commits);
        for (Commit c : commits) {
            if (c.id.equals(self)) continue;
            for (int i = 0; i < finders.size(); i++) {
                List<Hit> before = new ArrayList<>();
                for (Entry e : c.files) if (finders.get(i).watches(e.path)) before.addAll(hits(hits, e.before, i).anyway);
                Wrote first = null;
                for (Entry e : c.files) {
                    if (first != null || !finders.get(i).watches(e.path)) continue;
                    List<Hit> now = Lesson.added(hits(hits, e.after, i).wrong, before);
                    if (!now.isEmpty()) first = new Wrote(c.id, c.day, c.subject, !self.isEmpty() && !earlier.contains(c.id), e.path, now.get(0));
                }
                if (first != null) found.get(i).add(first);
            }
        }
        return found;
    }

    private static Hits hits(Map<String, List<Hits>> all, String blob, int finder) {
        List<Hits> of = all.get(blob);
        return of == null ? new Hits(List.of(), List.of()) : of.get(finder);
    }

    // Each version of a file is read once, whatever number of commits hold it.
    private static Map<String, List<Hits>> blobs(List<Finder> finders, List<Commit> commits) {
        Map<String, String> paths = new HashMap<>();
        Set<String> ids = new LinkedHashSet<>();
        for (Commit c : commits) for (Entry e : c.files) for (String id : List.of(e.before, e.after)) if (!id.equals(NONE)) {
            ids.add(id);
            paths.putIfAbsent(id, e.path);
        }
        Map<String, List<Hits>> hits = new HashMap<>();
        Git.readObjects(Ctx.root, List.copyOf(ids), id -> id, id -> null, (id, text) -> {
            if (text == null || text.length() > Fix.MAX_CHARS || text.indexOf('\0') >= 0) return;
            List<Hits> of = finders.stream().map(f -> new Hits(f.hits(paths.get(id), text), f.anyway(paths.get(id), text))).toList();
            if (of.stream().anyMatch(h -> !h.anyway.isEmpty())) hits.put(id, of);
        });
        return hits;
    }

    private static List<Commit> commits(List<Finder> finders) {
        Proc log = Proc.run(Ctx.root, "git", "log", "--no-merges", "-n", String.valueOf(COMMITS), "--raw", "--no-abbrev", "--no-renames", "-z", "--format=%x01%H%x02%cs%x02%s", "HEAD");
        List<Commit> commits = new ArrayList<>();
        if (!log.ok()) return commits;
        for (String part : log.out().split("\1")) {
            String[] fields = part.split("\0");
            String[] head = fields[0].split("\2", 3);
            if (head.length < 3) continue;
            List<Entry> files = new ArrayList<>();
            for (int i = 1; i + 1 < fields.length; i++) {
                String[] raw = fields[i].strip().split(" ");
                if (!fields[i].strip().startsWith(":") || raw.length < 5) continue;
                String path = fields[++i];
                boolean file = !raw[0].startsWith(":160") && !raw[1].startsWith("160") && !raw[1].startsWith("120");
                if (file && finders.stream().anyMatch(f -> f.watches(path))) files.add(new Entry(path, raw[2], raw[3]));
            }
            if (!files.isEmpty()) commits.add(new Commit(head[0], head[1], head[2], files));
        }
        return commits;
    }
}
