package sdlc.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import sdlc.util.Digests;
import sdlc.util.Json;
import sdlc.util.Proc;

public final class Locks {
    private Locks() {}

    public static final String DIR = "docs/test-locks";

    public record Entry(String path, String hash, String story) {
        public String label() {
            return path + " (" + story + ")";
        }

        // Both the working tree and the index use null for an unreadable file and "" for a deletion.
        public void check(String content, List<String> problems) {
            if (content == null || content.isEmpty() || !content.equals(hash)) {
                problems.add(label() + ": " + (content == null ? "unreadable" : content.isEmpty() ? "deleted" : "changed"));
            }
        }

        public String workingHash(Path root) {
            Path file = root.resolve(path);
            try {
                return Files.isRegularFile(file) ? Locks.hash(Files.readAllBytes(file)) : "";
            } catch (IOException e) {
                return null;
            }
        }
    }

    // Keep entries and parse errors together. Each check reads a single, consistent view of the lock files.
    public record Snapshot(Map<String, Entry> entries, List<String> damaged) {
        public Snapshot {
            entries = Collections.unmodifiableMap(entries);
            damaged = List.copyOf(damaged);
        }

        public boolean isLocked(String rel) {
            return entries.containsKey(rel.replace('\\', '/'));
        }

        public List<String> broken(Path root) {
            List<String> out = new ArrayList<>(damaged);
            for (Entry e : entries.values()) e.check(e.workingHash(root), out);
            return out;
        }

        public List<String> loosened(Snapshot before) {
            List<String> out = new ArrayList<>(before.damaged());
            for (Entry e : before.entries().values()) {
                Entry n = entries.get(e.path());
                if (n == null) out.add(e.label() + ": lock removed");
                else if (!n.hash().equals(e.hash())) out.add(e.label() + ": lock changed");
            }
            return out;
        }
    }

    private record Cache(String signature, Snapshot locks) {}
    private static final Object LOCK = new Object();
    private static final Cache EMPTY = new Cache("", new Snapshot(Map.of(), List.of()));
    private static Cache cached = EMPTY;

    public static Snapshot current(Path root) {
        synchronized (LOCK) {
            return read(root);
        }
    }

    private static Snapshot read(Path root) {
        Path dir = root.resolve(DIR);
        if (!Files.isDirectory(dir)) {
            cached = EMPTY;
            return EMPTY.locks();
        }
        List<Path> files;
        StringBuilder sig = new StringBuilder(root.toString());
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
            for (Path f : files) {
                BasicFileAttributes a = Files.readAttributes(f, BasicFileAttributes.class);
                sig.append('|').append(f.getFileName()).append(':').append(a.lastModifiedTime().to(TimeUnit.NANOSECONDS)).append(':').append(a.size());
            }
        } catch (IOException e) {
            cached = EMPTY;
            return new Snapshot(Map.of(), List.of(DIR + " (lock folder): cannot be read"));
        }
        if (cached.signature().contentEquals(sig)) return cached.locks();
        Map<String, Entry> out = new LinkedHashMap<>();
        List<String> damaged = new ArrayList<>();
        for (Path f : files) {
            try {
                out.putAll(parse(Files.readString(f)));
            } catch (IOException | RuntimeException e) {
                // a damaged lock must not switch the protection off
                damaged.add(DIR + "/" + f.getFileName() + " (lock file): cannot be read");
            }
        }
        cached = new Cache(sig.toString(), new Snapshot(out, damaged));
        return cached.locks();
    }

    public static Map<String, Entry> locked(Path root) {
        return current(root).entries();
    }

    public static List<String> damaged(Path root) {
        return current(root).damaged();
    }

    static Map<String, Entry> parse(String json) {
        Map<String, Entry> out = new LinkedHashMap<>();
        Object root = Json.parse(json);
        String story = Json.str(root, "story");
        if (!(Json.at(root, "files") instanceof Map<?, ?> m)) throw new IllegalArgumentException("no files");
        for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), new Entry(String.valueOf(e.getKey()), String.valueOf(e.getValue()), story));
        return out;
    }

    public static boolean isLocked(Path root, String rel) {
        return current(root).isLocked(rel);
    }

    public static boolean hasStory(Path root, String story) {
        return Files.isRegularFile(root.resolve(DIR).resolve(story + ".json")) && damaged(root).stream().noneMatch(d -> d.startsWith(DIR + "/" + story + ".json "));
    }

    public static List<String> broken(Path root) {
        return current(root).broken(root);
    }

    // Read at the base branch: a pull request cannot loosen a lock by editing or deleting its own copy.
    public static Map<String, Entry> lockedAt(Path root, String ref, List<String> damaged) {
        Map<String, Entry> out = new LinkedHashMap<>();
        Proc ls = Proc.run(root, "git", "ls-tree", "-z", "--name-only", ref, DIR + "/");
        if (ls.code() != 0) {
            damaged.add(DIR + " (lock folder at " + ref + "): cannot be read");
            return out;
        }
        List<String> files = Stream.of(ls.out().split("\0")).filter(f -> f.endsWith(".json")).toList();
        Git.readFiles(root, ref, files, (f, text) -> {
            try {
                if (text == null) throw new IllegalStateException("missing lock file " + f);
                out.putAll(parse(text));
            } catch (RuntimeException e) {
                damaged.add(f + " (lock file at " + ref + "): cannot be read");
            }
        });
        return out;
    }

    public static Snapshot at(Path root, String ref) {
        List<String> damaged = new ArrayList<>();
        Map<String, Entry> entries = lockedAt(root, ref, damaged);
        return new Snapshot(entries, damaged);
    }

    public static List<String> loosened(Path root, String ref) {
        return current(root).loosened(at(root, ref));
    }

    public static String hash(byte[] content) {
        return hashText(new String(content, StandardCharsets.UTF_8));
    }

    public static String hashText(String content) {
        return Digests.sha256(content.replace("\r\n", "\n"));
    }
}
