package sdlc.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Digests;
import sdlc.util.Fs;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/**
 * What the small start can add to a repository. A feature is a folder of packaging/start/features and nothing else:
 *   about.txt       one line what it is, then what it costs or creates
 *   files/PATH      a file of its own. It is never written over another one
 *   blocks/PATH     a text put between two marks at the end of a file that may be the team's own
 *   merge/PATH      JSON whose lists are added to those of a settings file
 * The program holds every text, so what was added is known without a record and comes out only where nobody changed it.
 */
final class Features {
    private Features() {}

    private static final String AGENTS = "AGENTS.md", CLAUDE = "CLAUDE.md";
    private static final java.util.regex.Pattern LONG_NUMBER = java.util.regex.Pattern.compile("(?<![\\w.\"])-?\\d{19,}");
    static final List<String> SMALL = List.of("check", "lessons");
    static final String LAUNCHER = ".agent/bin/sdlc";
    private static final String FOLDER = "features/";

    record Feature(String name, List<String> about, Map<String, String> files, Map<String, String> blocks, Map<String, String> merges) {}

    record Removed(List<String> gone, List<String> kept) {}

    private static List<Feature> all;
    private static String sum, url;

    static List<Feature> all() throws IOException {
        if (all != null) return all;
        Path self = self();
        Map<String, Map<String, String>> found = new TreeMap<>();
        try (JarFile jar = new JarFile(self.toFile())) {
            Manifest m = jar.getManifest();
            url = m == null || m.getMainAttributes().getValue("Sdlc-Url") == null ? "" : m.getMainAttributes().getValue("Sdlc-Url");
            for (var e : jar.stream().filter(e -> !e.isDirectory() && e.getName().startsWith(FOLDER)).toList()) {
                String[] at = e.getName().substring(FOLDER.length()).split("/", 2);
                if (at.length < 2) continue;
                try (InputStream in = jar.getInputStream(e)) {
                    found.computeIfAbsent(at[0], k -> new TreeMap<>()).put(at[1], new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        sum = java.util.HexFormat.of().formatHex(Digests.sha256().digest(Files.readAllBytes(self)));
        List<Feature> out = new ArrayList<>();
        found.forEach((name, texts) -> out.add(new Feature(name, texts.getOrDefault("about.txt", name).lines().toList(), under(texts, "files/"), under(texts, "blocks/"), under(texts, "merge/"))));
        // The small start first, in its own order
        out.sort(java.util.Comparator.comparingInt((Feature f) -> SMALL.contains(f.name) ? SMALL.indexOf(f.name) : SMALL.size()).thenComparing(Feature::name));
        return all = List.copyOf(out);
    }

    private static Map<String, String> under(Map<String, String> texts, String folder) {
        Map<String, String> out = new LinkedHashMap<>();
        texts.forEach((path, text) -> { if (path.startsWith(folder)) out.put(path.substring(folder.length()), text); });
        return out;
    }

    private static Path self() throws IOException {
        try {
            Path p = Path.of(Features.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(p)) return p;
        } catch (java.net.URISyntaxException e) {
            // said below
        }
        throw new UsageException("Run this from sdlc.jar (python3 packaging/start.py builds it).");
    }

    static List<Feature> byName(List<String> names) throws IOException {
        Set<Feature> out = new HashSet<>();
        String there = String.join(", ", names());
        for (String n : names) {
            Feature f = all().stream().filter(x -> x.name.equals(n)).findFirst()
                    .orElseThrow(() -> new UsageException("There is no feature " + SafeOut.oneLine(n) + ". There are " + there + "."));
            // Every feature with a command of the tool needs its launcher, which check brings
            if (!f.name.equals("check") && f.files.keySet().stream().noneMatch(LAUNCHER::equals) && uses(f)) out.addAll(byName(List.of("check")));
            out.add(f);
        }
        return all().stream().filter(out::contains).toList(); // always in one order, so taking them out and putting them back gives the same files
    }

    private static List<String> names() throws IOException {
        List<String> out = new ArrayList<>(all().stream().map(Feature::name).toList());
        out.add("workflow");
        return out;
    }

    private static boolean uses(Feature f) {
        return java.util.stream.Stream.of(f.files, f.blocks, f.merges).flatMap(m -> m.values().stream()).anyMatch(t -> t.contains(LAUNCHER));
    }

    static List<String> files(List<Feature> features) {
        Set<String> out = new LinkedHashSet<>();
        for (Feature f : features) for (var m : List.of(f.files, f.blocks, f.merges)) out.addAll(m.keySet());
        return List.copyOf(out);
    }

    static int list(PrintStream out) throws IOException {
        for (Feature f : all()) {
            out.println((installed(List.of(f)) ? "* " : "  ") + f.name + "  -  " + f.about.get(0));
            for (String more : f.about.subList(1, f.about.size())) out.println("      " + more);
            out.println("      Files: " + String.join(", ", files(List.of(f))));
        }
        out.println("  workflow  -  The full way from a Jira story to a reviewed pull request");
        out.println("      It asks for your Jira, Confluence and approvers, and adds about 240 files. Read docs/02-setup.md first.");
        out.println();
        out.println("* is in this repository. Add one: " + Start.command() + " add NAME");
        return 0;
    }

    // ---- texts

    private static String filled(String text) throws IOException {
        all();
        String stack = Files.exists(Ctx.root.resolve("pom.xml")) ? "java-maven" : Files.exists(Ctx.root.resolve("build.gradle")) || Files.exists(Ctx.root.resolve("build.gradle.kts"))
                || Files.exists(Ctx.root.resolve("settings.gradle")) || Files.exists(Ctx.root.resolve("settings.gradle.kts")) ? "java-gradle"
                : Files.exists(Ctx.root.resolve("package.json")) ? "node" : "java-maven";
        return text.replace("@SUM@", sum).replace("@URL@", url).replace("@STACK@", stack);
    }

    private static String ours(String path, String text) throws IOException {
        String t = filled(text);
        return path.endsWith(".cmd") ? t.replace("\r\n", "\n").replace("\n", "\r\n") : t;
    }

    // The two marks and the text between them. The first mark tells whether the file's own last line had an end.
    private static String[] marks(String path, String feature, boolean ended) {
        String word = "sdlc:" + feature, note = ended ? "" : " (the line above had no line end)";
        return path.endsWith(".md") ? new String[] {"<!-- " + word + note + " -->", "<!-- /" + word + " -->"} : new String[] {"# " + word + note, "# /" + word};
    }

    static String withBlock(String path, String feature, String text, String now) {
        String eol = now.contains("\r\n") ? "\r\n" : "\n";
        boolean ended = now.isEmpty() || now.endsWith("\n");
        String[] m = marks(path, feature, ended);
        String block = (m[0] + "\n" + text.strip() + "\n" + m[1] + "\n").replace("\n", eol);
        return now + (now.isEmpty() ? "" : (ended ? "" : eol) + eol) + block;
    }

    /** The file without the block: null where it has none, and an empty answer in changed[0] where somebody edited it. */
    static String withoutBlock(String path, String feature, String text, String now, boolean[] changed) {
        String eol = now.contains("\r\n") ? "\r\n" : "\n";
        for (boolean ended : new boolean[] {true, false}) {
            String[] m = marks(path, feature, ended);
            int at = now.indexOf(m[0] + eol);
            if (at < 0 || at > 0 && now.charAt(at - 1) != '\n') continue;
            String block = (m[0] + "\n" + text.strip() + "\n" + m[1] + "\n").replace("\n", eol);
            if (!now.startsWith(block, at)) {
                changed[0] = true;
                return now;
            }
            String before = now.substring(0, at), after = now.substring(at + block.length());
            // The empty line above came with the block. Where somebody moved the block below a line of text there is none to take.
            if (before.endsWith("\n" + eol) || before.equals(eol)) before = before.substring(0, before.length() - (ended ? 1 : 2) * eol.length());
            if (before.isEmpty() && after.startsWith(eol)) after = after.substring(eol.length());
            return before + after;
        }
        return null;
    }

    // ---- JSON settings

    private static Map<String, Object> json(String text) {
        return text.isBlank() ? new LinkedHashMap<>() : Json.obj(Json.parseStrict(text));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> merged(Map<String, Object> into, Map<String, Object> add, boolean takeOut) {
        Map<String, Object> out = new LinkedHashMap<>(into);
        add.forEach((k, v) -> {
            Object there = out.get(k);
            if (v instanceof Map<?, ?> m) {
                if (there != null && !(there instanceof Map<?, ?>)) throw new UsageException("its " + k + " is not in the form this program writes");
                Map<String, Object> inner = merged(there == null ? Map.of() : (Map<String, Object>) there, (Map<String, Object>) m, takeOut);
                if (inner.isEmpty()) out.remove(k);
                else out.put(k, inner);
            } else if (v instanceof List<?> l) {
                if (there != null && !(there instanceof List<?>)) throw new UsageException("its " + k + " is not in the form this program writes");
                List<Object> items = new ArrayList<>(there == null ? List.of() : (List<?>) there);
                List<String> known = new ArrayList<>(items.stream().map(Json::write).toList());
                for (Object item : l) {
                    int i = known.indexOf(Json.write(item));
                    if (takeOut && i >= 0) {
                        items.remove(i);
                        known.remove(i);
                    } else if (!takeOut && i < 0) items.add(item);
                }
                if (items.isEmpty()) out.remove(k);
                else out.put(k, items);
            } else if (!takeOut) out.putIfAbsent(k, v);
            else if (v.equals(there)) out.remove(k);
        });
        return out;
    }

    // ---- the repository

    private static Path target(String rel) {
        return Links.target(Ctx.root.resolve(rel));
    }

    private static String read(Path p) throws IOException {
        if (!Files.exists(p)) return null;
        String text = Fs.utf8(p, 4 << 20);
        if (text == null) throw new UsageException(Ctx.rel(p) + " is too large to change.");
        return text;
    }

    // AGENTS.md and CLAUDE.md are often one file under two names. The text then goes into the file, once.
    private static String place(String path) throws IOException {
        Path p = Ctx.root.resolve(path);
        if (!List.of(AGENTS, CLAUDE).contains(path) || !Files.isSymbolicLink(p) || !Files.isRegularFile(p)) return path;
        String to = Ctx.root.toRealPath().relativize(p.toRealPath()).toString();
        return List.of(AGENTS, CLAUDE).contains(to) ? to : path;
    }

    // CLAUDE.md is another name of AGENTS.md here, so it needs no line that leads there
    private static boolean alias(String path) throws IOException {
        return path.equals(CLAUDE) && place(CLAUDE).equals(place(AGENTS));
    }

    // Whether the file leads to AGENTS.md already, by a line of its own
    private static boolean leads(String text, String now) {
        return text.strip().equals("@" + AGENTS) && now != null && now.lines().anyMatch(l -> l.strip().equals(text.strip()));
    }

    // Git on Windows may have changed the line ends since
    private static boolean same(String now, String ours) {
        return now != null && now.replace("\r\n", "\n").equals(ours.replace("\r\n", "\n"));
    }

    // Settings are there to be changed: a file that still opens with this program's first line is this program's
    private static boolean settings(String path, String now, String ours) {
        return path.endsWith(".yml") && now.lines().findFirst().equals(ours.lines().findFirst());
    }

    static boolean installed(List<Feature> features) throws IOException {
        for (Feature f : features) {
            for (var e : f.files.entrySet()) if (read(target(e.getKey())) == null) return false;
            for (var e : f.blocks.entrySet()) {
                if (alias(e.getKey())) continue;
                String now = read(target(place(e.getKey())));
                if (now == null || !leads(e.getValue(), now) && withoutBlock(e.getKey(), f.name, e.getValue(), now, new boolean[1]) == null) return false;
            }
            for (var e : f.merges.entrySet()) {
                String now = read(target(e.getKey()));
                if (now == null || !merged(json(now), json(e.getValue()), false).equals(json(now))) return false;
            }
        }
        return true;
    }

    // Whether any file of the feature that starts the launcher is there still
    private static boolean starts(Feature f) throws IOException {
        for (var m : List.of(f.files, f.blocks, f.merges)) {
            for (var e : m.entrySet()) {
                if (!e.getValue().contains(LAUNCHER)) continue;
                String now = read(target(place(e.getKey())));
                if (now != null && now.contains(LAUNCHER) && (m != f.blocks || now.contains("sdlc:" + f.name))) return true;
            }
        }
        return false;
    }

    // The newest text that this file had in the project's history and that says the same as what is left now: its own bytes, not this program's form of them.
    private static String before(Path root, Path p, java.util.function.Predicate<String> same) {
        String rel = Ctx.rel(p);
        for (String id : Proc.run(root, "git", "log", "-n", "50", "--format=%H", "--", rel).out().lines().toList()) {
            Proc text = Proc.run(root, "git", "show", id + ":" + rel);
            try {
                if (text.ok() && same.test(text.out())) return text.out();
            } catch (IllegalArgumentException | UsageException e) {
                // not a form this program reads
            }
        }
        return null;
    }

    // Works out every file first. Where one is in the way nothing is written.
    static List<String> add(Path root, List<Feature> features) throws IOException {
        Map<String, String> write = new LinkedHashMap<>();
        List<String> wrong = new ArrayList<>();
        for (Feature f : features) {
            for (var e : f.files.entrySet()) {
                String now = read(target(e.getKey())), text = ours(e.getKey(), e.getValue());
                if (now == null) write.put(e.getKey(), text);
                else if (!same(now, text) && !settings(e.getKey(), now, text)) wrong.add(e.getKey());
            }
            for (var e : f.blocks.entrySet()) {
                String path = place(e.getKey()), now = write.containsKey(path) ? write.get(path) : read(target(path));
                boolean[] changed = {false};
                if (alias(e.getKey()) || leads(e.getValue(), now) && !now.contains("sdlc:" + f.name)) continue;
                if (now != null && withoutBlock(path, f.name, e.getValue(), now, changed) != null) {
                    if (changed[0]) wrong.add(path + " (its part sdlc:" + f.name + ")");
                    continue;
                }
                write.put(path, withBlock(path, f.name, e.getValue(), now == null ? "" : now));
            }
            for (var e : f.merges.entrySet()) {
                String path = e.getKey(), now = write.containsKey(path) ? write.get(path) : read(target(path));
                try {
                    if (now != null && LONG_NUMBER.matcher(now).find()) throw new UsageException("it holds a number too long to write back");
                    Map<String, Object> old = json(now == null ? "" : now), all = merged(old, json(e.getValue()), false);
                    if (!all.equals(old)) write.put(path, Json.pretty(all) + "\n");
                } catch (IllegalArgumentException | UsageException x) {
                    wrong.add(path + " (" + SafeOut.oneLine(String.valueOf(x.getMessage())) + ")");
                }
            }
        }
        if (!wrong.isEmpty()) {
            throw new UsageException("Nothing was added. These are here already and differ: " + String.join(", ", wrong)
                    + ". If another version of this program wrote them, take it out first with `sh " + LAUNCHER + " remove`.");
        }
        keep();
        for (var e : write.entrySet()) {
            Path p = target(e.getKey());
            Fs.makeParent(p);
            Files.writeString(p, e.getValue(), StandardCharsets.UTF_8);
            if (e.getKey().equals(LAUNCHER) && !p.toFile().setExecutable(true)) throw new IOException("cannot make " + LAUNCHER + " executable");
        }
        return List.copyOf(write.keySet());
    }

    // The launcher finds the program by its checksum in the person's own cache folder.
    private static void keep() throws IOException {
        all();
        Path jar = home().resolve(sum + ".jar"), self = self();
        if (Files.isRegularFile(jar) && java.util.HexFormat.of().formatHex(Digests.sha256().digest(Files.readAllBytes(jar))).equals(sum)) return;
        Files.createDirectories(home());
        Path part = Files.createTempFile(home(), "sdlc", ".part");
        try {
            Files.copy(self, part, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.move(part, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private static Path home() {
        String own = System.getenv("SDLC_HOME"), cache = System.getenv("XDG_CACHE_HOME");
        if (own != null && !own.isBlank()) return Path.of(own).toAbsolutePath();
        return (cache != null && !cache.isBlank() && !Ctx.WINDOWS ? Path.of(cache) : Path.of(System.getProperty("user.home"), ".cache")).resolve("sdlc").toAbsolutePath();
    }

    /** everything: no feature stays, so the launcher goes too. Else it stays while a feature that is left needs it. */
    static Removed remove(Path root, List<Feature> features, boolean everything) throws IOException {
        List<String> gone = new ArrayList<>(), kept = new ArrayList<>();
        if (!everything && features.stream().anyMatch(f -> f.files.containsKey(LAUNCHER))) {
            List<String> need = all().stream().filter(f -> !features.contains(f) && uses(f)).filter(f -> {
                try {
                    return starts(f);
                } catch (IOException e) {
                    return true;
                }
            }).map(Feature::name).toList();
            if (!need.isEmpty()) throw new UsageException("Nothing was taken out. " + String.join(" and ", need) + " needs check. Take " + (need.size() == 1 ? "it" : "them") + " out too: remove check " + String.join(" ", need));
        }
        for (Feature f : features) {
            for (var e : f.files.entrySet()) {
                Path p = target(e.getKey());
                String now = read(p);
                if (now == null) continue;
                if (same(now, ours(e.getKey(), e.getValue()))) drop(root, p, gone);
                else kept.add(e.getKey() + "  it is not as this program wrote it. Look at it, then delete it by hand");
            }
            for (var e : f.blocks.entrySet()) {
                if (alias(e.getKey())) continue;
                Path p = target(place(e.getKey()));
                String now = read(p);
                boolean[] changed = {false};
                String left = now == null ? null : withoutBlock(e.getKey(), f.name, e.getValue(), now, changed);
                if (left == null) continue;
                String own = !changed[0] && left.isEmpty() ? before(root, p, String::isBlank) : null; // an empty file of the project's own
                if (own != null) left = own;
                if (changed[0]) kept.add(e.getKey() + "  somebody changed the part sdlc:" + f.name + ". Take it out by hand");
                else if (left.isEmpty() && own == null) drop(root, p, gone);
                else {
                    Files.writeString(p, left, StandardCharsets.UTF_8);
                    gone.add(e.getKey() + " (the part sdlc:" + f.name + ")");
                }
            }
            for (var e : f.merges.entrySet()) {
                Path p = target(e.getKey());
                String now = read(p);
                if (now == null) continue;
                Map<String, Object> old = json(now), left = merged(old, json(e.getValue()), true);
                if (!any(old, json(e.getValue()))) continue;
                Map<String, Object> out = json(e.getValue());
                String own = before(root, p, t -> merged(json(t), out, true).equals(left) && !any(json(t), out));
                if (left.isEmpty() && own == null) drop(root, p, gone);
                else {
                    Files.writeString(p, own != null ? own : Json.pretty(left) + "\n", StandardCharsets.UTF_8);
                    gone.add(e.getKey() + " (its hooks)");
                }
            }
        }
        return new Removed(gone, kept);
    }

    // Whether any item of ours is in it
    private static boolean any(Object now, Object ours) {
        if (now instanceof Map<?, ?> n && ours instanceof Map<?, ?> o) return o.entrySet().stream().anyMatch(e -> any(n.get(e.getKey()), e.getValue()));
        if (now instanceof List<?> n && ours instanceof List<?> o) {
            Set<String> there = new HashSet<>(n.stream().map(Json::write).toList());
            return o.stream().map(Json::write).anyMatch(there::contains);
        }
        return now != null && now.equals(ours);
    }

    private static void drop(Path root, Path p, List<String> gone) throws IOException {
        gone.add(Ctx.rel(p));
        Files.delete(p);
        for (Path dir = Fs.parent(p); !dir.equals(root) && Fs.children(dir).isEmpty(); dir = Fs.parent(dir)) Files.delete(dir);
    }
}
