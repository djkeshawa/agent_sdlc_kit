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
import sdlc.util.Proc;

// The guard starts Java before every step of an agent. From one jar with an archive of its loaded classes (CDS) Java starts in about two thirds
// of the time. Without the workflow the first session makes both in .agent/.build. They are copies of the classes there: kit.stamp says of which
// and in which folder they were made, and bin/sdlc starts from the classes where it does not name the present ones and its own folder, as in a
// copy of the repository, or where making them failed.
public final class QuickStart {
    private QuickStart() {}

    // the words with which bin/sdlc starts the jar
    public static final List<String> OPTIONS = List.of("-Xshare:auto", "-Xlog:disable", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1");
    private static final String CALL = "{\"tool_name\":\"Bash\",\"tool_input\":{\"command\":\"git status\"}}", FAILED = "failed ";

    /** again: also where it is there or could not be made, and with more time than the hook at the start of a session has. */
    public static void refresh(boolean again) {
        Path build = Ctx.root.resolve(".agent/.build"), made = build.resolve("kit.stamp"), classes = build.resolve(".stamp");
        try {
            if (Ctx.cfg.workflow() || Proc.WINDOWS) { // Windows locks a file that a running hook has open
                for (String file : List.of("kit.stamp", "kit.jsa", "kit.jar")) Files.deleteIfExists(build.resolve(file));
                return;
            }
            if (!Files.isRegularFile(classes)) return;
            String stamp = Files.readString(classes).trim() + "\n" + build.toRealPath();
            if (!again && Files.isRegularFile(made) && Files.readString(made).endsWith(stamp)) return;
            Files.deleteIfExists(made);
            Files.writeString(made, make(build, again ? 120 : 10) ? stamp : FAILED + stamp);
        } catch (IOException e) {
            // the hooks start from the classes
        }
    }

    private static boolean make(Path build, int seconds) throws IOException {
        Path jar = build.resolve("kit.jar"), archive = build.resolve("kit.jsa"), part = build.resolve("kit-" + ProcessHandle.current().pid() + ".tmp");
        try {
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(part)); Stream<Path> files = Files.walk(build)) {
                out.setLevel(0);
                for (Path p : files.filter(f -> f.toString().endsWith(".class")).sorted().toList()) {
                    out.putNextEntry(new ZipEntry(sdlc.util.Fs.relative(build, p)));
                    Files.copy(p, out);
                    out.closeEntry();
                }
            }
            Files.deleteIfExists(archive);
            Files.move(part, jar, StandardCopyOption.REPLACE_EXISTING);
            // one run of the guard writes the archive, and one with the words of bin/sdlc shows that the hooks can start this way
            return starts(jar, "-XX:ArchiveClassesAtExit=" + archive, seconds) && Files.isRegularFile(archive) && starts(jar, "-XX:SharedArchiveFile=" + archive, seconds);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private static boolean starts(Path jar, String archive, int seconds) {
        List<String> cmd = new ArrayList<>(List.of(Ctx.javaBinary(), archive));
        cmd.addAll(OPTIONS);
        cmd.addAll(List.of("-cp", jar.toString(), "sdlc.Main", "hook", "pre-tool-use"));
        return Proc.raw(Ctx.root, CALL.getBytes(StandardCharsets.UTF_8), seconds, cmd.toArray(String[]::new)).code() == 0;
    }
}
