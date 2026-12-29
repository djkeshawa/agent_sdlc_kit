package sdlc.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import sdlc.core.Ctx;
import sdlc.util.Fs;
import sdlc.util.Proc;

// The guard starts Java before every step of an agent. From one jar with an archive of its loaded classes (CDS) Java starts in about two thirds
// of the time. Without the workflow the first session makes both in .agent/.build. They are copies of the classes there: kit.stamp says of which
// and in which folder they were made, and bin/sdlc starts from the classes where it does not name the present ones and its own folder, as in a
// copy of the repository, or where making them failed. Beside them lies a copy of the sources of these classes: bin/sdlc compares it with .agent/src.
public final class QuickStart {
    private QuickStart() {}

    // the words with which bin/sdlc starts the jar
    public static final List<String> OPTIONS = List.of("-Xshare:auto", "-Xlog:disable", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:-UsePerfData");
    private static final String CALL = "{\"tool_name\":\"Bash\",\"tool_input\":{\"command\":\"git status\"}}", FAILED = "failed ";

    /** again: also where it is there or could not be made, and with more time than the hook at the start of a session has. */
    public static void refresh(boolean again) {
        Path build = Ctx.root.resolve(".agent/.build"), made = build.resolve("kit.stamp"), classes = build.resolve(".stamp");
        try {
            if (Ctx.cfg.workflow() || Proc.WINDOWS) { // Windows locks a file that a running hook has open
                for (String file : List.of("kit.stamp", "kit.jsa", "kit.jar")) Files.deleteIfExists(build.resolve(file));
                Files.deleteIfExists(build.resolve("src.zip"));
                Fs.removeTree(build.resolve("src"));
                return;
            }
            if (!Files.isRegularFile(classes)) return;
            String stamp = Files.readString(classes).trim() + "\n" + build.toRealPath();
            if (!again && Files.isRegularFile(made) && Files.readString(made).endsWith(stamp)) return;
            Files.deleteIfExists(made);
            sources(build, Files.readString(classes).trim());
            Files.writeString(made, make(build, again ? 120 : 10) ? stamp : FAILED + stamp);
        } catch (IOException e) {
            // the hooks start from the classes
        }
    }

    // Kept only where these are the sources of the classes, by the fingerprint that was taken when they were compiled.
    private static void sources(Path build, String stamp) {
        Path from = Fs.parent(build).resolve("src"), to = build.resolve("src");
        Fs.removeTree(to);
        if (!Files.isDirectory(from)) {
            packed(from.resolveSibling("src.zip"), to.resolveSibling("src.zip"), stamp);
            return;
        }
        try (Stream<Path> files = Files.walk(from)) {
            for (Path p : files.filter(Files::isRegularFile).toList()) {
                Path copy = to.resolve(Fs.relative(from, p));
                Fs.makeParent(copy);
                Files.copy(p, copy);
            }
            if (sdlc.Main.fingerprint(to).equals(stamp)) return;
        } catch (IOException | java.io.UncheckedIOException e) {
            // without the copy Java compares the fingerprint at each start
        }
        Fs.removeTree(to);
    }

    private static void packed(Path from, Path to, String stamp) {
        try {
            Files.deleteIfExists(to);
            if (!Files.isRegularFile(from)) return;
            Files.copy(from, to);
            if (!sdlc.Main.fingerprint(to).equals(stamp)) Files.delete(to);
        } catch (IOException e) {
            // without the copy Java compares the fingerprint at each start
        }
    }

    private static boolean make(Path build, int seconds) throws IOException {
        Path jar = build.resolve("kit.jar"), archive = build.resolve("kit.jsa"), part = build.resolve("kit-" + ProcessHandle.current().pid() + ".tmp");
        try {
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(part)); Stream<Path> files = Files.walk(build)) {
                out.setLevel(0);
                for (Path p : files.filter(f -> f.toString().endsWith(".class")).sorted().toList()) {
                    out.putNextEntry(new ZipEntry(Fs.relative(build, p)));
                    Files.copy(p, out);
                    out.closeEntry();
                }
            }
            Files.deleteIfExists(archive);
            Files.move(part, jar, StandardCopyOption.REPLACE_EXISTING);
            // one run of the guard and of the commit hooks writes the archive, and one with the words of bin/sdlc shows that the hooks can start this way
            return starts(jar.toString(), "-XX:ArchiveClassesAtExit=" + archive, seconds, "sdlc.cli.QuickStart") && Files.isRegularFile(archive)
                    && starts(jar + ":" + build, "-XX:SharedArchiveFile=" + archive, seconds, "sdlc.Main", "hook", "pre-tool-use");
        } finally {
            Files.deleteIfExists(part);
        }
    }

    /** The run that writes the archive: what the hooks do at a commit, so that their classes are in it. It commits nothing and changes no file of the project. */
    public static void main(String[] args) throws IOException {
        Path home = Fs.parent(Fs.parent(Fs.parent(Path.of(System.getProperty("java.class.path")).toAbsolutePath())));
        int code = sdlc.Main.run(new String[] {"hook", "pre-tool-use"}, new String(System.in.readAllBytes(), StandardCharsets.UTF_8), home);
        if (code != 0) System.exit(code);
        Path message = Files.createTempFile("sdlc-commit", ".txt");
        try {
            Files.writeString(message, "chore: a message for the archive\n");
            sdlc.core.AgentRun.useEnv(java.util.Map.of("CLAUDECODE", "1", "CLAUDE_CODE_SESSION_ID", "archive", "GIT_EDITOR", ":"));
            Hooks.decide("Bash", java.util.Map.of("command", "git add -A && git commit -m \"feat: a\""));
            if (Ctx.cfg.str("build.preCommit").isBlank() && Ctx.cfg.str("build.preCommitWindows").isBlank()) GitHooks.preCommit(); // not the team's command
            GitHooks.commitMsg(message);
            CommitRecord.write(message);
        } catch (IOException | RuntimeException e) {
            // the classes that were loaded until then are in the archive
        } finally {
            Files.deleteIfExists(message);
        }
        System.exit(0);
    }

    private static boolean starts(String classPath, String archive, int seconds, String... words) {
        List<String> cmd = new ArrayList<>(List.of(Ctx.javaBinary(), archive));
        cmd.addAll(OPTIONS);
        cmd.addAll(List.of("-cp", classPath));
        cmd.addAll(List.of(words));
        return Proc.raw(Ctx.root, CALL.getBytes(StandardCharsets.UTF_8), seconds, cmd.toArray(String[]::new)).code() == 0;
    }
}
