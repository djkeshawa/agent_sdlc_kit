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
import java.util.stream.Stream;

import sdlc.core.Ctx;
import sdlc.util.Proc;

/**
 * What an agent sees of a build. All the build prints goes to a file of the run's own as it comes, so it is there also when
 * the run is broken off. A pass shows the tool's count of the tests. A failure shows the log as it is, or its end: nothing
 * here reads which test failed or why.
 */
final class BuildLog implements AutoCloseable {
    // lines: a log of this size is shown whole; else its start, its end, and at the most this many of the rest that mention an error
    private static final int WHOLE = 200, START = 20, END = 150, MENTIONS = 20, KEPT = 5;
    private static final int START_OF_LINE = 350, END_OF_LINE = 150, READ = 4000; // characters shown of a longer line, and read of one
    // Claude Code shows about 10,000 characters of what a failing command prints and cuts the rest out of the middle
    private static final int MOST_SHOWN = 9000, KEPT_BYTES = 20 << 20;

    private static final Pattern NAMED = Pattern.compile("verify-\\d{8}-\\d{6}-\\d{3}-(\\d{1,18})\\.log");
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
            for (Path old : runs.subList(0, Math.max(0, runs.size() - KEPT))) if (!running(old)) Files.deleteIfExists(old);
            return log;
        } catch (IOException e) {
            return null;
        }
    }

    // by the number of its process in the name: the file of a run that is still going stays
    private static boolean running(Path log) {
        Matcher m = NAMED.matcher(String.valueOf(log.getFileName()));
        if (!m.matches()) return false;
        long pid = Long.parseLong(m.group(1));
        return pid != ProcessHandle.current().pid() && ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    // The run has ended and what is shown has been read: of a very large log only its end stays on disk.
    @Override
    public void close() {
        try {
            long size = Files.size(file);
            if (size <= KEPT_BYTES) return;
            byte[] end;
            try (var in = Files.newInputStream(file)) {
                in.skipNBytes(size - KEPT_BYTES);
                end = in.readNBytes(KEPT_BYTES);
            }
            Files.writeString(file, "[sdlc] only the last 20 MB of " + size + " bytes are kept\n");
            Files.write(file, end, StandardOpenOption.APPEND);
        } catch (IOException e) {
            // the log stays as it is
        }
    }

    String name() {
        return ".sdlc/logs/" + file.getFileName();
    }

    // Runs a command of the build and adds what it prints to the file.
    int run(String command, int seconds) {
        OutputStream to;
        try {
            from = Files.exists(file) ? Files.size(file) : 0;
            to = Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            from = 0;
            return Proc.shell(Ctx.root, command); // what could not be kept is seen
        }
        try (to) {
            return Proc.shell(Ctx.root, command, to, seconds);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // For the commit hook: the first two lines of the last command that mention an error, else its last two.
    List<String> firstFailing() {
        List<String> first = new ArrayList<>(), last = new ArrayList<>();
        read(at -> {
            String line = cut(at.text().strip(), 150, 50);
            if (line.isEmpty()) return;
            if (first.size() < 2 && (MENTION.matcher(line).find() || line.startsWith("not ok "))) first.add(line);
            last.add(line);
            if (last.size() > 2) last.remove(0);
        });
        return !first.isEmpty() ? first : !last.isEmpty() ? last : List.of("the command printed nothing");
    }

    // The counts the test tool itself printed in the last command, in one line; none where it says nothing.
    List<String> counts() {
        Map<String, Long> node = new LinkedHashMap<>();
        String[] total = {""};
        int[] totals = {0};
        read(at -> {
            String line = at.text();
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

    // What the last command printed: all of a short log, else its first lines, the lines left out that mention an error (the
    // first and the last of them where there are many) and its end. The end gives way from its start until the whole fits.
    List<String> failure() {
        List<At> start = new ArrayList<>();
        Deque<At> end = new ArrayDeque<>();
        List<At> first = new ArrayList<>();
        Deque<At> last = new ArrayDeque<>();
        int[] mentions = {0}; // lines left out that mention an error
        Consumer<At> leaveOut = at -> {
            if (!MENTION.matcher(at.text()).find()) return;
            mentions[0]++;
            if (first.size() < MENTIONS / 2) first.add(at);
            else {
                last.add(at);
                if (last.size() > MENTIONS / 2) last.removeFirst();
            }
        };
        boolean[] older = {false}; // lines were dropped from the start
        read(at -> {
            if (start.size() < START) start.add(at);
            else end.add(at);
            if (end.size() > WHOLE - START) {
                older[0] = true;
                leaveOut.accept(end.removeFirst());
            }
        });
        if (start.isEmpty()) return List.of("[sdlc] the command printed nothing.");
        List<String> whole = Stream.concat(start.stream(), end.stream()).map(At::text).toList();
        if (!older[0] && length(whole) <= MOST_SHOWN) return whole;
        while (end.size() > END) leaveOut.accept(end.removeFirst());
        List<String> out = excerpt(start, end, first, last, mentions[0]);
        while (length(out) > MOST_SHOWN && end.size() > 1) {
            leaveOut.accept(end.removeFirst());
            out = excerpt(start, end, first, last, mentions[0]);
        }
        return out;
    }

    private List<String> excerpt(List<At> start, Deque<At> end, List<At> first, Deque<At> last, int mentions) {
        List<String> out = new ArrayList<>();
        int shown = first.size() + last.size();
        out.add("[sdlc] the first " + start.size() + " lines"
                + (file.toFile().length() > KEPT_BYTES ? " (numbered as before the log was cut to its last " + (KEPT_BYTES >> 20) + " MB)" : "") + ":");
        start.forEach(at -> out.add(numbered(at)));
        if (shown > 0) {
            out.add("[sdlc] lines in the part left out that mention an error" + (mentions > shown ? " (the first and the last " + MENTIONS / 2 + " of " + mentions + ")" : "") + ":");
            first.forEach(at -> out.add(numbered(at)));
            last.forEach(at -> out.add(numbered(at)));
        }
        if (!end.isEmpty()) out.add("[sdlc] older lines are not shown. The end of the log:");
        end.forEach(at -> out.add(at.text()));
        return out;
    }

    // a line before the end: its number, and at the most 200 characters of it
    private static String numbered(At at) {
        return at.line() + ": " + cut(at.text(), 122, 60);
    }

    private static int length(List<String> lines) {
        return lines.stream().mapToInt(line -> line.length() + 1).sum();
    }

    // a long line keeps its start and its end
    private static String cut(String line, int start, int end) {
        return line.length() <= start + end ? line : line.substring(0, start) + " [sdlc: line cut] " + line.substring(line.length() - end);
    }

    // The lines of the last command, without colours; a carriage return alone ends a line on screen too. Each has the number
    // of its line in the file as `grep -n` counts it, by line feeds from the start. A long line keeps its start and its end.
    private void read(Consumer<At> each) {
        try (var bytes = Files.newInputStream(file)) {
            int number = 1;
            byte[] before = new byte[8192];
            for (long left = from; left > 0;) {
                int n = bytes.read(before, 0, (int) Math.min(left, before.length));
                if (n < 0) break;
                for (int i = 0; i < n; i++) if (before[i] == '\n') number++;
                left -= n;
            }
            Reader in = new InputStreamReader(bytes, StandardCharsets.UTF_8);
            char[] buf = new char[8192];
            StringBuilder line = new StringBuilder();
            boolean returned = false;
            for (int n; (n = in.read(buf)) >= 0;) {
                for (int i = 0; i < n; i++) {
                    char c = buf[i];
                    if (c == '\r' || c == '\n' && !returned) end(number, line, each);
                    else if (c != '\n') {
                        if (line.length() == 2 * READ) line.delete(READ, READ + READ / 2); // no line takes more memory than that
                        line.append(c);
                    }
                    if (c == '\n') number++;
                    returned = c == '\r';
                }
            }
            if (line.length() > 0) end(number, line, each);
        } catch (IOException e) {
            each.accept(new At(0, "[sdlc] the output could not be read from " + name() + ": " + e.getMessage()));
        }
    }

    private static void end(int number, StringBuilder line, Consumer<At> each) {
        String text = line.indexOf("\u001B") < 0 ? line.toString() : COLOUR.matcher(line).replaceAll("");
        each.accept(new At(number, cut(text, START_OF_LINE, END_OF_LINE)));
        line.setLength(0);
    }
}
