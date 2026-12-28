package sdlc.workflow;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
 * What an agent sees of a build. All the build prints goes to a file as it comes, so it is there also when the run is broken
 * off. The screen gets the tool's count of the tests, or after a failure the lines to repair it from.
 */
final class BuildLog {
    static final String NAME = ".sdlc/logs/verify.log";

    // lines: a log of this size is shown whole (SHORT where it names its failures); of named failures; of one of them; of errors; of the
    // end; of the end after named failures
    private static final int WHOLE = 80, SHORT = 40, NAMED = 80, EACH = 14, ERRORS = 15, TAIL = 60, END = 8;
    private static final int WIDTH = 300, READ = 2000, MOST_NAMED = 500;

    private static final Pattern ANSI = Pattern.compile("\u001B(\\[[0-?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(\u0007|\u001B\\\\)?|[@-_])");
    private static final Pattern NODE = Pattern.compile("^(?:#|ℹ) (tests|pass|fail|cancelled|skipped|todo) (\\d{1,9})$");
    // Jest, Vitest, Maven's line for a module, pytest, Gradle
    private static final Pattern TOTAL = Pattern.compile("^Tests:\\s.*\\d total$|^\\s*Tests\\s+\\d+ (passed|failed|skipped|todo)\\b.*\\(\\d+\\)$"
            + "|^\\[(INFO|WARNING|ERROR)\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+$"
            + "|^(=+ )?\\d+ (passed|failed|skipped)\\b.* in [\\d.]+ ?s\\b.*$|^\\d+ tests completed, ");
    // A line that names a failed test or a compile error: node --test, Jest, Vitest, Maven, Gradle, pytest, Go, javac, tsc, ESLint
    private static final Pattern NAMES = Pattern.compile("^\\s*not ok \\d|^\\s*✖ (?!\\d+ problem|failing tests)|^\\s*● (?!Console)|^\\s*FAIL\\s+\\S"
            + "|<<< (FAILURE|ERROR)!|^\\[ERROR\\]\\s+\\S|^\\S.* > .*\\bFAILED$|^FAILED \\S|^\\s*--- FAIL: |^\\* What went wrong:"
            + "|:\\d+(:\\d+)?:? (fatal )?error: |\\berror TS\\d+|^\\s+\\d+:\\d+\\s+error\\s");
    // Lines under such a line that belong to it, and lines that end them
    private static final Pattern MORE = Pattern.compile("^(\\s|$|[-+>^]|E |Caused by|[\\w.$]*(Error|Exception|Failure)\\b)");
    private static final Pattern PASSED = Pattern.compile("^\\s*(ok \\d|✔|✓)");
    private static final Pattern END_OF_ONE = Pattern.compile("^\\s*(▶|# Subtest|ℹ |\\[(INFO|WARNING)\\])|^(Test Suites:|Tests:|\\* Try:)|^⎯");
    private static final Pattern FRAMEWORK = Pattern.compile("node:internal|node:async_hooks|^\\s*at [\\w.$ ]+ \\((<anonymous>|index \\d+)\\)( \\{)?$"
            + "|^\\s*at (org\\.junit\\.|org\\.opentest4j\\.|java\\.base/|jdk\\.internal|org\\.apache\\.maven|org\\.gradle\\.|.*node_modules/)");
    private static final Pattern NOISE = Pattern.compile("^\\[ERROR\\]\\s*$|-> \\[Help \\d|^\\[ERROR\\] \\[Help \\d|To see the full stack trace|Re-run Maven using"
            + "|For more information about the errors|^\\[ERROR\\] (See |Please refer to )|^\\[INFO\\][ -]*$");
    private static final Pattern ERROR = Pattern.compile("(?i)(error|exception)\\b|\\b(failed|failure|fatal|panic|traceback|not found|cannot|can't|could not|denied|unresolved)\\b");
    private static final Pattern NONE = Pattern.compile("(?i)\\b0 (errors?|failed|failures)\\b|\\b(errors|failures|fail): 0\\b");

    private final Path file;
    private long from;

    private BuildLog(Path file) {
        this.file = file;
    }

    // null where no file can be made there: then the build prints as it does for a person.
    static BuildLog open() {
        try {
            Files.createDirectories(Ctx.work("logs"));
            Path file = Ctx.work("logs", "verify.log");
            Files.deleteIfExists(file); // a new file each run: never one more run's worth, and never through a link left there
            Files.createFile(file);
            return new BuildLog(file);
        } catch (IOException e) {
            return null;
        }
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
                total[0] = cut(line.strip());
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

    // What to repair the last command from. A short log is all of it; else the failures it names; else its first errors and its end.
    List<String> failure() {
        List<String> head = new ArrayList<>();
        Deque<At> tail = new ArrayDeque<>();
        List<At> errors = new ArrayList<>();
        Map<String, List<At>> named = new LinkedHashMap<>();
        List<At> one = new ArrayList<>();
        String[] before = {""};
        int[] count = {0, 0, 0}; // lines; lines that look like an error; lines under the open failure
        read(line -> {
            int n = ++count[0];
            if (n <= WHOLE) head.add(cut(line));
            tail.add(new At(n, cut(line)));
            if (tail.size() > TAIL) tail.removeFirst();
            if (NOISE.matcher(line).find()) {
                keep(named, one);
            } else {
                if (ERROR.matcher(line).find() && !NONE.matcher(line).find() && !PASSED.matcher(line).find()) {
                    count[1]++;
                    if (errors.size() < ERRORS) errors.add(new At(n, cut(line)));
                }
                if (NAMES.matcher(line).find()) {
                    keep(named, one);
                    if (before[0].startsWith("test at ")) one.add(new At(n - 1, cut(before[0])));
                    one.add(new At(n, cut(line)));
                    count[2] = 0;
                } else if (!one.isEmpty()) {
                    if ((count[2]++ == 0 || MORE.matcher(line).find()) && !PASSED.matcher(line).find() && !END_OF_ONE.matcher(line).find()) {
                        if (!line.isBlank() && one.size() < EACH && !FRAMEWORK.matcher(line).find()) one.add(new At(n, cut(line)));
                    } else {
                        keep(named, one);
                    }
                }
            }
            before[0] = line;
        });
        keep(named, one);
        int lines = count[0];
        if (lines == 0) return List.of("[sdlc] the command printed nothing.");
        List<String> out = new ArrayList<>();
        if (lines <= (named.isEmpty() ? WHOLE : SHORT)) {
            out.addAll(head);
            return out;
        }
        java.util.Set<Integer> shown = new java.util.HashSet<>();
        if (!named.isEmpty()) {
            int first = named.values().iterator().next().get(0).line(), used = 0, failures = 0;
            List<At> above = errors.stream().filter(at -> at.line() < first).limit(5).toList();
            out.addAll(counts());
            if (!above.isEmpty()) show(out, "[sdlc] lines above them that look like an error:", above, shown, true);
            out.add("[sdlc] the failures the log names:");
            for (List<At> block : named.values()) {
                if (used > 0 && used + block.size() > NAMED) break;
                show(out, null, block, shown, false);
                used += block.size();
                failures++;
            }
            if (named.size() > failures) out.add("[sdlc] " + (named.size() - failures) + " more of them are in the log.");
            List<At> end = tail.stream().filter(at -> !shown.contains(at.line()) && !at.text().isBlank() && !NOISE.matcher(at.text()).find()
                    && !FRAMEWORK.matcher(at.text()).find()).toList();
            show(out, "[sdlc] the end of the output:", end.subList(Math.max(0, end.size() - END), end.size()), shown, false);
        } else {
            int last = tail.getFirst().line();
            List<At> above = errors.stream().filter(at -> at.line() < last).toList();
            if (!above.isEmpty()) {
                show(out, "[sdlc] the first lines that look like an error, with their line numbers (lines like these in the whole output: " + count[1] + "):", above, shown, true);
            }
            show(out, "[sdlc] the last " + tail.size() + " lines:", List.copyOf(tail), shown, false);
        }
        out.add("[sdlc] " + (lines - shown.size()) + " of " + lines + " lines are not shown.");
        return out;
    }

    private static void show(List<String> out, String title, List<At> lines, java.util.Set<Integer> shown, boolean numbered) {
        if (title != null) out.add(title);
        for (At at : lines) {
            out.add(numbered ? at.line() + ": " + at.text() : at.text());
            shown.add(at.line());
        }
    }

    // One failure may be named twice (a list, then the details): the longer of the two is kept, in the place of the first.
    private static void keep(Map<String, List<At>> named, List<At> one) {
        if (one.isEmpty()) return;
        String key = one.get(one.get(0).text().startsWith("test at ") ? 1 : 0).text().strip().replaceAll(" \\([\\d.]+ ?m?s\\)", "");
        List<At> had = named.get(key);
        if (had == null ? named.size() < MOST_NAMED : had.size() < one.size()) named.put(key, List.copyOf(one));
        one.clear();
    }

    private static String cut(String line) {
        return line.length() <= WIDTH ? line : line.substring(0, WIDTH) + " ...";
    }

    // The lines of the last command, without colours. Only the start of a very long line is read; a progress line counts as its last state.
    private void read(Consumer<String> each) {
        try (InputStream bytes = Files.newInputStream(file)) {
            bytes.skipNBytes(from);
            Reader in = new InputStreamReader(bytes, StandardCharsets.UTF_8);
            char[] buf = new char[8192];
            StringBuilder line = new StringBuilder();
            boolean again = false; // a carriage return was read: what follows writes the line anew
            for (int n; (n = in.read(buf)) >= 0;) {
                for (int i = 0; i < n; i++) {
                    char c = buf[i];
                    if (c == '\n') {
                        each.accept(ANSI.matcher(line).replaceAll(""));
                        line.setLength(0);
                        again = false;
                    } else if (c == '\r') {
                        again = true;
                    } else {
                        if (again) line.setLength(0);
                        again = false;
                        if (line.length() < READ) line.append(c);
                    }
                }
            }
            if (!line.isEmpty()) each.accept(ANSI.matcher(line).replaceAll(""));
        } catch (IOException e) {
            each.accept("[sdlc] the output could not be read from " + NAME + ": " + e.getMessage());
        }
    }
}
