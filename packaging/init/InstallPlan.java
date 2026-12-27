package sdlc.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarFile;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Fs;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/** Generate in isolation. Only absent files and two append-only Git files can change. */
final class InstallPlan {
    static final String LOCAL = ".agent/local.env";
    static final String CONFIG = ".agent/sdlc.yml";
    static final String PENDING = ".sdlc/init.pending";
    static final List<String> EXECUTABLE = List.of(".agent/bin/sdlc", ".githooks/pre-commit", ".githooks/commit-msg", ".githooks/pre-push");
    private static final List<String> APPEND = List.of(".gitignore", ".gitattributes");
    private final Path root;
    private final Map<String, byte[]> add = new TreeMap<>();
    private final Map<String, byte[]> original = new TreeMap<>();
    private final List<String> conflicts = new ArrayList<>();
    private final List<String> modes = new ArrayList<>();

    InstallPlan(Path root) { this.root = root; }

    static Path target(String rel) {
        Path p = Ctx.root.resolve(rel).normalize();
        if (!p.startsWith(Ctx.root) || p.startsWith(Ctx.root.resolve(".git"))) throw new UsageException("Invalid installation path");
        return Links.target(p);
    }

    private void offer(String rel, byte[] desired) throws IOException {
        Path p = target(rel);
        if (Files.exists(p)) {
            if (rel.equals(LOCAL)) return;
            byte[] old = Files.readAllBytes(p);
            original.put(rel, old);
            if (Arrays.equals(old, desired)) return;
            if (rel.endsWith(".md") && new String(old, StandardCharsets.UTF_8).replace("\r\n", "\n")
                    .equals(new String(desired, StandardCharsets.UTF_8).replace("\r\n", "\n"))) return;
            if (!APPEND.contains(rel) || !Arrays.equals(old, 0, old.length, desired, 0, Math.min(old.length, desired.length))) {
                conflicts.add(rel);
                return;
            }
        }
        add.put(rel, desired);
    }

    // The installer JAR contains tracked files only. Do not use a checkout as a template.
    private static void unpack(Path dir) throws IOException {
        try (JarFile jar = new JarFile(Path.of(GuidedInit.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toFile())) {
            for (var entry : jar.stream().filter(e -> !e.isDirectory() && e.getName().startsWith("template/")).toList()) {
                Path to = dir.resolve(entry.getName().substring("template/".length())).normalize();
                if (!to.startsWith(dir) || to.startsWith(dir.resolve(".git"))) throw new IOException("Invalid template entry");
                Fs.makeParent(to);
                try (var in = jar.getInputStream(entry)) { Files.copy(in, to); }
            }
        } catch (java.net.URISyntaxException e) {
            throw new IOException(e);
        }
    }

    void owner(Questions.Settings settings) throws IOException {
        Path dir = Files.createTempDirectory("sdlc-init-").toRealPath();
        try {
            unpack(dir);
            if (!Proc.run(dir, "git", "init", "--template=", "-q").ok()) throw new IOException("Cannot prepare temporary Git checkout");
            Files.writeString(dir.resolve(CONFIG), settings.yaml());
            Path owners = dir.resolve(".github/CODEOWNERS");
            Files.writeString(owners, Files.readString(owners).replace("@your-org/tech-leads", settings.owner()));
            for (String rel : APPEND) if (Files.exists(target(rel))) Files.copy(target(rel), dir.resolve(rel));
            // Use the same model, hook, MCP and ignore generation as setup. Run the self-test once on application.
            PrintStream output = System.out;
            try (PrintStream quiet = new PrintStream(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8)) {
                Ctx.init(dir);
                System.setOut(quiet);
                Setup.setup(() -> 0);
            } finally {
                System.setOut(output);
                Ctx.initWithoutSettings(root);
            }
            try (var paths = Files.walk(dir)) {
                for (Path p : paths.filter(Files::isRegularFile).sorted().toList()) {
                    if (p.startsWith(dir.resolve(".git")) || p.startsWith(dir.resolve(".sdlc"))) continue;
                    String rel = Fs.relative(dir, p);
                    if (rel.equals(Setup.LESSONS) && Files.exists(target(rel))) continue;
                    offer(rel, Files.readAllBytes(p));
                }
            }
        } finally {
            if (!Fs.removeTree(dir)) System.err.println("Remove the temporary template at " + dir);
        }
    }

    void join() throws IOException {
        for (String rel : List.of(CONFIG, ".agent/Sdlc.java", ".agent/local.env.example", ".agent/src/sdlc/Main.java")) {
            if (!Files.isRegularFile(target(rel))) throw new UsageException("Incomplete team checkout. Missing " + rel);
        }
        for (String path : List.of(CONFIG, ".agent/org.yml")) {
            if (Files.isRegularFile(target(path))) original.put(path, Files.readAllBytes(target(path)));
        }
        requireIgnored();
        if (!Files.exists(target(LOCAL))) offer(LOCAL, Files.readAllBytes(target(".agent/local.env.example")));
        if (!Files.exists(target(".vscode/mcp.json"))) {
            offer(".vscode/mcp.json", (Json.pretty(Setup.mcpConfig()) + "\n").getBytes(StandardCharsets.UTF_8));
        }
        AgentTools.Plan tools = AgentTools.plan();
        for (var e : tools.files().entrySet()) offer(Ctx.rel(e.getKey()), e.getValue().getBytes(StandardCharsets.UTF_8));
        for (var e : tools.copies().entrySet()) offer(Ctx.rel(e.getKey()), Files.readAllBytes(e.getValue()));
    }

    void inspect() {
        for (String rel : EXECUTABLE) {
            Path p = target(rel);
            if (!add.containsKey(rel) && !Files.isRegularFile(p)) throw new UsageException("Missing " + rel);
            if (!Ctx.WINDOWS && !Files.isExecutable(p)) modes.add(rel);
        }
        Map<String, Integer> counts = new TreeMap<>();
        for (String path : add.keySet()) counts.merge(path.split("/")[0], 1, Integer::sum);
        System.out.println("Files to create or extend by location " + counts);
        for (String path : APPEND) if (original.containsKey(path) && add.containsKey(path)) System.out.println("Append missing kit lines to " + path);
        System.out.println(add.containsKey(LOCAL) ? "Create a private .agent/local.env from the example." : "Keep existing .agent/local.env untouched.");
        System.out.println("Use .sdlc/ for local state. Set core.hooksPath to .githooks for this clone, including linked worktrees.");
        if (!modes.isEmpty()) System.out.println("Make executable " + modes);
        if (!conflicts.isEmpty()) {
            conflicts.forEach(path -> System.out.println("CONFLICT  " + SafeOut.oneLine(path)));
            throw new UsageException("Existing files differ. Merge them manually using docs/02-setup.md. Nothing was written.");
        }
    }

    void details() { add.keySet().forEach(s -> System.out.println("  " + SafeOut.oneLine(s))); }

    private void requireIgnored() {
        for (String path : List.of(LOCAL, PENDING, ".agent/.build/.stamp")) {
            if (!Proc.run(root, "git", "check-ignore", "--quiet", "--", path).ok())
                throw new UsageException("Make sure Git ignores " + path + " before continuing.");
        }
    }

    private void write(String rel) throws IOException {
        Path p = target(rel);
        byte[] bytes = add.get(rel);
        Fs.makeParent(p);
        if (original.containsKey(rel)) {
            byte[] old = original.get(rel);
            if (!Arrays.equals(Files.readAllBytes(p), old)) throw new UsageException(rel + " changed during preview. Run again.");
            Files.write(p, Arrays.copyOfRange(bytes, old.length, bytes.length), StandardOpenOption.APPEND);
        } else if (rel.equals(LOCAL) && !Ctx.WINDOWS) {
            Files.createFile(p, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.write(p, bytes);
        } else Files.write(p, bytes, StandardOpenOption.CREATE_NEW);
    }

    void apply(Questions.Settings settings, boolean resume) throws IOException {
        for (var entry : original.entrySet()) {
            if (!Arrays.equals(Files.readAllBytes(target(entry.getKey())), entry.getValue()))
                throw new UsageException(entry.getKey() + " changed during preview. Run again.");
        }
        for (String rel : add.keySet()) if (!original.containsKey(rel) && Files.exists(target(rel)))
            throw new UsageException(rel + " appeared during preview. Run again.");
        if (add.containsKey(".gitignore")) write(".gitignore");
        requireIgnored();
        Fs.makeParent(target(PENDING));
        if (settings != null && !resume) {
            Files.writeString(target(PENDING), settings.owner() + "\n" + settings.yaml(), StandardOpenOption.CREATE_NEW);
        }
        for (String rel : add.keySet()) if (!rel.equals(".gitignore")) write(rel);
        for (String rel : modes) {
            if (!target(rel).toFile().setExecutable(true)) throw new IOException("Cannot make executable " + rel);
        }
        if (!Proc.run(root, "git", "config", "--local", "core.hooksPath", ".githooks").ok()
                || !Proc.run(root, "git", "config", "--get", "core.hooksPath").out().strip().equals(".githooks"))
            throw new UsageException("Could not activate .githooks. Check Git configuration and run again.");
        for (String rel : EXECUTABLE) {
            if (Proc.run(root, "git", "check-ignore", "--quiet", "--", rel).ok())
                System.out.println("Your .gitignore hides " + rel + ". Without it every hook of your team refuses. Stage it with: git add -f " + rel);
        }
        if (settings != null) Files.delete(target(PENDING));
    }
}
