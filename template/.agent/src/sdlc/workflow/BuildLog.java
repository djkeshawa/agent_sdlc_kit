package sdlc.workflow;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.util.Proc;

/**
 * What an agent sees of a build. All the build prints goes to a file of the run's own as it comes, so it is there also when
 * the run is broken off. A pass shows the tool's count of the tests. A failure shows the log as it is, or its end: nothing
 * here reads which test failed or why.
 */
final class BuildLog {
    // lines: a log of this size is shown whole; else its end, and at the most this many of the rest that mention an error
    private static final int WHOLE = 200, END = 150, MENTIONS = 20, KEPT = 5;
    private static final int START_OF_LINE = 350, END_OF_LINE = 150, READ = 4000; // characters shown of a longer line, and read of one

    private static final Pattern NAMED = Pattern.compile("verify-\\d{8}-\\d{6}-\\d{3}-\\d+\\.log");
    private static final Pattern COLOUR = Pattern.compile("\u001B(\\[[0-?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(\u0007|\u001B\\\\)?|[@-_])");
    // the first letter is looked at before the words: a build of a million lines passes through here
    private static final Pattern MENTION = Pattern.compile("(?i)(?=[cdefnptu])(?:(error|exception)s?\\b|(?<!\\w)(fail(s|ed|ure|ures)?|fatal|panic|traceback|not found|cannot|can't|could not|denied|unresolved)\\b)");
    private static final Pattern NODE = Pattern.compile("^(?:#|ℹ) (tests|pass|fail|cancelled|skipped|todo) (\\d{1,9})$");
    // the line of counts of Jest, Vitest, Maven (one for each module) and pytest
    private static final Pattern TOTAL = Pattern.compile("^Tests:\\s.*\\d total$|^\\s*Tests\\s+\\d+ (passed|failed|skipped|todo)\\b.*\\(\\d+\\)$"
            + "|^\\[(INFO|WARNING|ERROR)\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+$"
            + "|^(=+ )?\\d+ (passed|failed|skipped)\\b.* in [\\d.]+ ?s\\b.*$");

    private final Path file;
    private long from;

    private BuildLog(Path file) {
        this.file = file;
    }

    // null where no file can be made there: then the build prints as it does for a person. The newest few runs keep their files.
    static BuildLog open() {
        try {
            Path logs = Ctx.work("logs");
            Files.createDirectories(logs);
            String at = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC).format(Instant.now());
            BuildLog log = new BuildLog(Files.createFile(logs.resolve("verify-" + at + "-" + ProcessHandle.current().pid() + ".log")));
            List<Path> runs = new ArrayList<>();
            try (DirectoryStream<Path> all = Files.newDirectoryStream(logs)) {
                for (Path path : all) if (NAMED.matcher(String.valueOf(path.getFileName())).matches()) runs.add(path);
            }
            runs.sort(null);
            for (Path old : runs.subList(0, Math.max(0, runs.size() - KEPT))) Files.deleteIfExists(old);
            return log;
        } catch (IOException e) {
            return null;
        }
    }

    String name() {
        return ".sdlc/logs/" + file.getFileName();
    }

    // Runs a command of the build and adds what it prints to the file.
    int run(String command) {
        OutputStream to;
        try {
            from = Files.exists(file) ? Files.size(file) : 0;
            to = Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            from = 0;
            return Proc.shell(Ctx.root, command); // what could not be kept is seen
        }
        try (to) {
            return Proc.shell(Ctx.root, command, to);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // The counts the test tool itself printed in the last command, in one line; none where it says nothing.
    List<String> counts() {
        Map<String, Long> node = new LinkedHashMap<>();
        String[] total = {""};
        int[] totals = {0};
        read(line -> {
            Matcher m = NODE.matcher(line);
            if (m.find()) node.merge(m.group(1), Long.parseLong(m.group(2)), Long::sum);
            else if (TOTAL.matcher(line).find()) {
                total[0] = line.strip();
                totals[0]++;
            }
        });
        StringBuilder out = new StringBuilder();
        if (node.containsKey("tests")) {
            node.forEach((name, n) -> {
                if (n > 0 || name.equals("fail")) out.append(out.isEmpty() ? "" : ", ").append(name).append(' ').append(n);
            });
        }
        if (totals[0] > 0) out.append(out.isEmpty() ? "" : "; ").append(total[0]).append(totals[0] > 1 ? "  (the last of " + totals[0] + " such lines)" : "");
        return out.isEmpty() ? List.of() : List.of("[sdlc] " + out);
    }

    private record At(int line, String text) {}

    // What the last command printed: all of a short log, else its end, and before that the lines left out that mention an error,
    // the first and the last of them where there are many.
    List<String> failure() {
        Deque<At> end = new ArrayDeque<>();
        List<At> first = new ArrayList<>();
        Deque<At> last = new ArrayDeque<>();
        int[] count = {0, 0}; // lines; lines left out that mention an error
        Consumer<At> leaveOut = at -> {
            if (!MENTION.matcher(at.text()).find()) return;
            count[1]++;
            if (first.size() < MENTIONS / 2) first.add(at);
            else {
                last.add(at);
                if (last.size() > MENTIONS / 2) last.removeFirst();
            }
        };
        read(line -> {
            end.add(new At(++count[0], line));
            if (end.size() > WHOLE) leaveOut.accept(end.removeFirst());
        });
        int lines = count[0];
        if (lines == 0) return List.of("[sdlc] the command printed nothing.");
        if (lines <= WHOLE) return end.stream().map(At::text).toList();
        while (end.size() > END) leaveOut.accept(end.removeFirst());
        List<String> out = new ArrayList<>();
        if (count[1] > 0) {
            int shown = first.size() + last.size();
            out.add("[sdlc] lines in the part left out that mention an error" + (count[1] > shown ? " (the first and the last " + MENTIONS / 2 + " of " + count[1] + ")" : "") + ":");
            first.forEach(at -> out.add(at.line() + ": " + at.text()));
            last.forEach(at -> out.add(at.line() + ": " + at.text()));
        }
        out.add("[sdlc] the last " + END + " lines:");
        end.forEach(at -> out.add(at.text()));
        out.add("[sdlc] " + (lines - END - first.size() - last.size()) + " of " + lines + " lines are not shown.");
        return out;
    }

    // The lines of the last command, without colours; a carriage return alone ends a line too. A long line keeps its start and end.
    private void read(Consumer<String> each) {
        try (var bytes = Files.newInputStream(file)) {
            bytes.skipNBytes(from);
            Reader in = new InputStreamReader(bytes, StandardCharsets.UTF_8);
            char[] buf = new char[8192];
            StringBuilder line = new StringBuilder();
            boolean returned = false;
            for (int n; (n = in.read(buf)) >= 0;) {
                for (int i = 0; i < n; i++) {
                    char c = buf[i];
                    if (c == '\r' || c == '\n' && !returned) end(line, each);
                    else if (c != '\n') {
                        if (line.length() == 2 * READ) line.delete(READ, READ + READ / 2); // no line takes more memory than that
                        line.append(c);
                    }
                    returned = c == '\r';
                }
            }
            if (line.length() > 0) end(line, each);
        } catch (IOException e) {
            each.accept("[sdlc] the output could not be read from " + name() + ": " + e.getMessage());
        }
    }

    private static void end(StringBuilder line, Consumer<String> each) {
        String text = line.indexOf("\u001B") < 0 ? line.toString() : COLOUR.matcher(line).replaceAll("");
        each.accept(text.length() <= START_OF_LINE + END_OF_LINE ? text
                : text.substring(0, START_OF_LINE) + " [sdlc: line cut] " + text.substring(text.length() - END_OF_LINE));
        line.setLength(0);
    }
}
