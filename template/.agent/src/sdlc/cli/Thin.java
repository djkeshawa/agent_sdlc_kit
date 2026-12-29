package sdlc.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Fs;
import sdlc.util.Proc;

/**
 * Without the workflow an installed project holds only what it uses. The kit's sources, and the kit's own files of another tool, another
 * language or the workflow, are kept in .agent/src.zip: the sources at its root (Sdlc.java unpacks them to compile), the other files under
 * files/ by their place in the repository. config apply puts those files back before it generates, so it works as with everything there, and
 * with the workflow on the archive goes.
 */
public final class Thin {
    private Thin() {}

    static final String ARCHIVE = ".agent/src.zip", SHIPPED = ".agent/templates/alone/shipped.txt";
    private static final String SOURCES = ".agent/src/", FILES = "files/", MAIN = ".agent/src/sdlc/Main.java";
    private static final Set<String> KEPT_PROMPTS = Set.of("ticket-check", "fix-ci"), JAVA = Set.of("java-maven", "maven", "java", "java-gradle", "gradle");

    static boolean forStack(String name) {
        boolean java = JAVA.contains(Ctx.cfg.stack());
        return name.startsWith("java") ? java : !(name.startsWith("js-") || name.startsWith("js.")) || !java;
    }

    // Of a tool in tools: what is neither the workflow's nor another language's.
    private static boolean used(String path) {
        String[] part = path.split("/");
        String name = part[part.length > 3 ? 2 : part.length - 1];
        if (path.startsWith(".github/agents/")) return !AgentTools.FLOW_AGENTS.contains(name.replace(".agent.md", ""));
        if (path.startsWith(".github/prompts/")) return KEPT_PROMPTS.contains(name.replace(".prompt.md", ""));
        if (path.startsWith(".github/skills/")) return !AgentTools.FLOW_SKILLS.contains(name) && forStack(name);
        return forStack(name);
    }

    /** The lines of SHIPPED for the kit at root: what a file of another tool, language or the workflow holds as the kit ships it. */
    public static List<String> listing(Path kit) throws IOException {
        List<String> files = new ArrayList<>(List.of(".github/copilot-instructions.md", ".vscode/extensions.json", ".vscode/settings.json"));
        for (String dir : List.of("agents", "prompts", "instructions", "skills", "hooks")) {
            Path from = kit.resolve(".github").resolve(dir);
            if (Files.isDirectory(from)) for (Path f : Fs.sortedFiles(from)) files.add(Fs.relative(kit, f));
        }
        List<String> out = new ArrayList<>();
        for (String rel : files.stream().sorted().toList()) {
            if (!Files.isRegularFile(kit.resolve(rel))) continue;
            String text = Files.readString(kit.resolve(rel));
            out.add(Upgrade.hash(rel, text) + " " + rel);
            // Copilot's instructions are shipped in two forms: without the workflow config apply writes the short one
            String alone = rel.equals(".github/copilot-instructions.md") ? RulesText.of(kit, rel).in(text, false) : null;
            if (alone != null && !alone.equals(text)) out.add(Upgrade.hash(rel, alone) + " " + rel);
        }
        return out;
    }

    /** What the archive holds, by the place in the repository; empty without one. */
    static Map<String, byte[]> archived() throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> e : entries().entrySet()) out.put(place(e.getKey()), e.getValue());
        return out;
    }

    private static String place(String entry) {
        return entry.startsWith(FILES) ? entry.substring(FILES.length()) : SOURCES + entry;
    }

    private static Map<String, byte[]> entries() throws IOException {
        Map<String, byte[]> out = new TreeMap<>();
        Path zip = Ctx.root.resolve(ARCHIVE);
        if (!Files.isRegularFile(zip, LinkOption.NOFOLLOW_LINKS)) return out;
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                if (e.isDirectory()) continue;
                Path at = Ctx.root.resolve(place(e.getName())).normalize();
                if (!at.startsWith(Ctx.root) || e.getName().contains("..")) throw new UsageException(ARCHIVE + " holds a name that leads elsewhere: restore it from the last commit");
                out.put(e.getName(), in.readAllBytes());
            }
        }
        return out;
    }

    /**
     * Writes what the archive holds where nothing is; never over a file. With sources, those too, where .agent/src is not there.
     * Returns the files of the kit it wrote, the sources aside.
     */
    static Set<String> restore(boolean sources) throws IOException {
        boolean unpack = sources && !Files.isRegularFile(Ctx.root.resolve(MAIN));
        Map<String, byte[]> wanted = new LinkedHashMap<>();
        archived().forEach((rel, bytes) -> {
            if (unpack || !rel.startsWith(SOURCES)) wanted.put(rel, bytes);
        });
        for (String rel : wanted.keySet()) Links.target(Ctx.root.resolve(rel));
        Set<String> out = new TreeSet<>();
        for (Map.Entry<String, byte[]> e : wanted.entrySet()) {
            Path to = Ctx.root.resolve(e.getKey());
            if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) continue;
            Fs.makeParent(to);
            Files.write(to, e.getValue());
            if (!e.getKey().startsWith(SOURCES)) out.add(e.getKey());
        }
        return out;
    }

    /** Removes what the project does not use and packs, or with the workflow on undoes that. had: what restore wrote before. Says it in one line. */
    static void apply(Set<String> had) throws IOException {
        Path zip = Ctx.root.resolve(ARCHIVE), src = Ctx.root.resolve(SOURCES);
        if (Ctx.cfg.workflow()) {
            if (!Files.isRegularFile(zip, LinkOption.NOFOLLOW_LINKS)) return;
            restore(true);
            Files.delete(zip);
            System.out.println("- unpacked " + ARCHIVE + ": the workflow is on, so .agent/src and the kit's " + had.size() + " file(s) that were removed are back");
            return;
        }
        boolean loose = Files.isRegularFile(Ctx.root.resolve(MAIN));
        Map<String, byte[]> old = entries(), next = new TreeMap<>();
        if (loose) {
            for (Path p : Fs.sortedFiles(src)) next.put(Fs.relative(src, p), Files.readAllBytes(p));
        } else {
            old.forEach((name, bytes) -> {
                if (!name.startsWith(FILES)) next.put(name, bytes);
            });
        }
        if (next.isEmpty()) return; // no sources to keep an archive for
        // what was removed before and is still not there stays in the archive, whether or not restore was run first
        old.forEach((name, bytes) -> {
            if (name.startsWith(FILES) && !Files.exists(Ctx.root.resolve(place(name)), LinkOption.NOFOLLOW_LINKS)) next.put(name, bytes);
        });
        Set<String> gone = unused();
        for (String rel : gone) next.put(FILES + rel, Files.readAllBytes(Ctx.root.resolve(rel)));
        if (!same(old, next)) write(zip, next, loose ? src : null);
        if (!kept(zip, loose)) return;
        for (String rel : gone) {
            Path file = Ctx.root.resolve(rel);
            Files.delete(file);
            for (Path dir = Fs.parent(file); !dir.equals(Ctx.root) && Fs.children(dir).isEmpty(); dir = Fs.parent(dir)) Files.delete(dir);
        }
        if (loose) Fs.removeTree(src);
        List<String> said = new ArrayList<>();
        if (loose) said.add("packed .agent/src into " + ARCHIVE);
        long removed = gone.stream().filter(f -> !had.contains(f)).count(), back = had.stream().filter(f -> !gone.contains(f)).count();
        if (removed > 0) said.add("removed " + removed + " file(s) of the kit that this project does not use (kept in " + ARCHIVE + ")");
        if (back > 0) said.add("put back " + back + " file(s) of the kit from " + ARCHIVE);
        if (!said.isEmpty()) System.out.println("- " + String.join("; ", said));
    }

    // Many projects ignore *.zip: git would then take the sources away and not add the archive, and a fresh clone would have no kit. So the
    // archive is taken out of such a rule. Where that does not help (the rule names the folder .agent) the sources stay, unless git ignores them too.
    private static boolean kept(Path zip, boolean loose) throws IOException {
        if (!ignored(ARCHIVE)) return true;
        boolean local = loose && ignored(MAIN);
        if (local) return true;
        Setup.addLines(Links.target(Ctx.root.resolve(".gitignore")), List.of("!" + ARCHIVE));
        if (!ignored(ARCHIVE)) {
            System.out.println("- .gitignore: added !" + ARCHIVE + ", because a rule there ignored the kit's own file. Commit it with the archive");
            return true;
        }
        if (!loose) return true;
        Files.delete(zip);
        System.out.println("- .agent/src stays a folder: git ignores " + ARCHIVE + ", see git check-ignore -v " + ARCHIVE);
        return false;
    }

    private static boolean ignored(String rel) {
        return Proc.run(Ctx.root, "git", "check-ignore", "-q", "--", rel).ok();
    }

    // Only a file that holds what the kit shipped goes, line ends and an agent's model line aside.
    private static Set<String> unused() throws IOException {
        Set<String> out = new TreeSet<>();
        Path list = Ctx.root.resolve(SHIPPED);
        if (!Files.isRegularFile(list)) return out;
        boolean copilot = Ctx.cfg.list("tools").contains("copilot");
        for (String line : Files.readAllLines(list)) {
            String[] w = line.split(" ", 2);
            if (w.length < 2 || copilot && used(w[1])) continue;
            Path file = Links.target(Ctx.root.resolve(w[1]));
            if (Files.isRegularFile(file) && Upgrade.hash(w[1], Files.readString(file)).equals(w[0])) out.add(w[1]);
        }
        return out;
    }

    private static boolean same(Map<String, byte[]> a, Map<String, byte[]> b) {
        return a.keySet().equals(b.keySet()) && a.entrySet().stream().allMatch(e -> Arrays.equals(e.getValue(), b.get(e.getKey())));
    }

    // The same content gives the same bytes on one Java; an archive that holds it already is left as it is.
    private static void write(Path zip, Map<String, byte[]> entries, Path from) throws IOException {
        // also where the team's .gitattributes turns the line ends of every file
        Setup.addLines(Links.target(Ctx.root.resolve(".gitattributes")), List.of(ARCHIVE + " binary -filter")); // -filter: not into Git LFS with a *.zip of the project
        Path part = Ctx.root.resolve(ARCHIVE + ".tmp"), stamp = Ctx.root.resolve(".agent/.build/.stamp");
        boolean built = Files.isRegularFile(stamp) && Files.readString(stamp).trim().equals(sdlc.Main.fingerprint(from != null ? from : zip));
        try (OutputStream file = Files.newOutputStream(part); ZipOutputStream out = new ZipOutputStream(file)) {
            out.setLevel(9);
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry entry = new ZipEntry(e.getKey());
                entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
                out.putNextEntry(entry);
                out.write(e.getValue());
                out.closeEntry();
            }
        }
        Files.move(part, zip, StandardCopyOption.REPLACE_EXISTING);
        if (built) Files.writeString(stamp, sdlc.Main.fingerprint(zip)); // these classes are of the packed sources
    }
}
