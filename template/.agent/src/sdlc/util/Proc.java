package sdlc.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

public record Proc(int code, String out, String err) {
    public static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win");

    public static final java.util.Map<String, String> ENV = new java.util.concurrent.ConcurrentHashMap<>();

    public static Proc run(Path dir, String... cmd) {
        return runWithInput(dir, null, 120, cmd);
    }

    public static Proc runWithInput(Path dir, String stdin, int timeoutSeconds, String... cmd) {
        return runWithEnv(dir, java.util.Map.of(), stdin, timeoutSeconds, cmd);
    }

    public static final int MAX_OUTPUT = 64 << 20;
    public static volatile int maxOutput = MAX_OUTPUT;
    public static final int BUILD_OUTPUT_END = 2 << 20;
    public interface Lines {
        void accept(String text, boolean endsLine);
    }

    public static final int TOO_MUCH_OUTPUT = 125;
    public static final int TIMED_OUT = -1; // no exit code of a program

    public static Proc runWithEnv(Path dir, java.util.Map<String, String> env, String stdin, int timeoutSeconds, String... cmd) {
        return exec(dir, env, stdin, timeoutSeconds, maxOutput, 0, null, null, cmd);
    }

    public static Proc runBuild(Path dir, java.util.Map<String, String> env, int timeoutSeconds, Lines outLines, Lines errLines, String... cmd) {
        return exec(dir, env, null, timeoutSeconds, BUILD_OUTPUT_END, BUILD_OUTPUT_END, outLines, errLines, cmd);
    }

    private static volatile java.util.function.Consumer<List<String>> started = cmd -> {};

    // The self tests' view of every program this process starts.
    public static void watch(java.util.function.Consumer<List<String>> watcher) {
        started = watcher == null ? cmd -> {} : watcher;
    }

    // A time by which every process started must have ended, where one is set (pass B of the check as a Stop hook): see start.
    public static final class Budget {
        private final long deadline;
        private final int least;
        private final java.util.function.LongSupplier clock;
        private volatile boolean cut;

        // deadline: on the clock, in nanoseconds; least: the fewest seconds a process is started with.
        public Budget(long deadline, int least, java.util.function.LongSupplier clock) {
            this.deadline = deadline;
            this.least = least;
            this.clock = clock;
        }

        // Whether a start was refused, a process ran out of the time it was given where that was less than its own, or work found the time gone.
        public boolean cut() {
            return cut;
        }

        // For work that starts no process (a walk of a folder): whether the time is gone; then the budget is cut.
        public boolean spent() {
            if (clock.getAsLong() < deadline) return false;
            cut = true;
            return true;
        }

        long left() {
            return (deadline - clock.getAsLong()) / 1_000_000_000L;
        }
    }

    // A seam of the self tests: told of each start of a process (or of a stand-in for one), with the budget it was started under (null: none), the
    // seconds left then, the seconds asked and the seconds given (0: not started); and when a budget is put in force and taken off.
    public interface Watcher {
        void started(Budget budget, long left, int asked, int given);

        void window(boolean open);
    }

    private static volatile Budget budget;
    private static volatile Watcher watcher;

    public static void watchStarts(Watcher w) {
        watcher = w;
    }

    public static Budget budget() {
        return budget;
    }

    // Runs the work with the budget in force (none where it is null), and the one before it after.
    public static <T> T within(Budget b, java.util.function.Supplier<T> work) {
        Budget was = budget;
        budget = b;
        Watcher w = watcher;
        if (w != null && b != null) w.window(true);
        try {
            return work.get();
        } finally {
            budget = was;
            if (w != null && b != null) w.window(false);
        }
    }

    // The one place where the time of a process is decided, for every process and for the stand-in runner of the self tests: where no budget is in
    // force, the seconds asked; else the less of those and the seconds left, and 0 (not started, and the budget cut) where fewer than its least are left.
    public static int start(int timeoutSeconds) {
        Budget b = budget;
        int given = timeoutSeconds;
        long left = Long.MAX_VALUE;
        if (b != null) {
            left = b.left();
            given = left < b.least ? 0 : (int) Math.min(timeoutSeconds, left);
            if (given < 1) b.cut = true;
        }
        Watcher w = watcher;
        if (w != null) w.started(b, left, timeoutSeconds, given);
        return given;
    }

    // A process that ran out of the time it was given: where that was less than the time asked, the budget ran out.
    public static void ranOut(int given, int asked) {
        Budget b = budget;
        if (b != null && given < asked) b.cut = true;
    }

    public static Proc exec(Path dir, java.util.Map<String, String> env, String stdin, int asked, int head, int tail,
            Lines outLines, Lines errLines, String... cmd) {
        Ran r = launch(dir, env, stdin == null ? null : stdin.getBytes(StandardCharsets.UTF_8), asked, head, tail, outLines, errLines, cmd);
        if (r.out() == null) return new Proc(r.code(), "", r.error());
        if (r.error() != null) return new Proc(r.code(), r.out().text(), r.error());
        if (tail == 0 && (r.out().dropped() > 0 || r.err().dropped() > 0)) {
            return new Proc(TOO_MUCH_OUTPUT, "", "its output is larger than " + (head >> 20) + " MB: " + String.join(" ", cmd));
        }
        return new Proc(r.code(), r.out().text(), r.err().text());
    }

    // A speculative query: give the caller its own bytes, or null to retry if either stream exceeded the limit.
    public static byte[] capture(Path dir, String... cmd) {
        Ran r = launch(dir, java.util.Map.of(), null, 120, maxOutput, 0, null, null, cmd);
        return r.code() == 0 && r.error() == null && r.out().dropped() == 0 && r.err().dropped() == 0 ? r.out().bytes() : null;
    }

    // A program whose input and output are bytes, not text: file names exactly as git holds them, whatever their encoding. err: why it gave no answer.
    public record Raw(int code, byte[] out, String err) {
        public Raw {
            out = out.clone();
        }

        @Override
        public byte[] out() {
            return out.clone();
        }
    }

    public static Raw raw(Path dir, byte[] stdin, int timeoutSeconds, String... cmd) {
        return raw(dir, stdin, timeoutSeconds, maxOutput, cmd);
    }

    // Bound a speculative read without changing the limit of any other command.
    public static Raw raw(Path dir, byte[] stdin, int timeoutSeconds, int limit, String... cmd) {
        Ran r = launch(dir, java.util.Map.of(), stdin, timeoutSeconds, Math.min(limit, maxOutput), 0, null, null, cmd);
        if (r.out() == null || r.error() != null) return new Raw(r.code(), new byte[0], r.error());
        if (r.out().dropped() > 0) return new Raw(TOO_MUCH_OUTPUT, new byte[0], "its output is too large");
        return new Raw(r.code(), r.out().bytes(), r.err().text());
    }

    private static final java.util.regex.Pattern OTHER_FOLDER = java.util.regex.Pattern.compile("OLDPWD|INIT_CWD|PROJECT_CWD|PNPM_SCRIPT_SRC_DIR|npm_(?:package|lifecycle)_.*|npm_config_(?:local_prefix|dir)");

    private static final java.util.regex.Pattern REPOSITORY = java.util.regex.Pattern.compile("GIT_(?:DIR|WORK_TREE|INDEX_FILE|COMMON_DIR|OBJECT_DIRECTORY|ALTERNATE_OBJECT_DIRECTORIES|PREFIX|NAMESPACE)");

    private record Ran(int code, Kept out, Kept err, String error) {}

    private static Ran launch(Path dir, java.util.Map<String, String> env, byte[] stdin, int asked, int head, int tail,
            Lines outLines, Lines errLines, String... cmd) {
        started.accept(java.util.Collections.unmodifiableList(java.util.Arrays.asList(cmd.clone())));
        int timeoutSeconds = start(asked);
        if (timeoutSeconds < 1) return new Ran(124, null, null, "not started: too little time was left");
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile());
            // These name the folder that this program was started from. What a build or a test writes there would land in the project and not in its copy.
            // Git names the repository so to its hooks, and this program may run in one. Only its own Git commands mean that repository.
            boolean git = cmd[0].equals("git");
            pb.environment().keySet().removeIf(k -> OTHER_FOLDER.matcher(k).matches() || !git && REPOSITORY.matcher(k).matches());
            pb.environment().put("PWD", dir.toAbsolutePath().toString());
            pb.environment().putAll(ENV);
            env.forEach((k, v) -> {
                if (v == null || v.isEmpty()) pb.environment().remove(k);
                else pb.environment().put(k, v);
            });
            Process p = pb.start();
            Runnable input = () -> {
                try (OutputStream o = p.getOutputStream()) {
                    if (stdin != null) o.write(stdin);
                } catch (IOException ignored) {
                }
            };
            // Only a write can fill the pipe. Most Git commands just need EOF.
            Thread writer = stdin == null || stdin.length == 0 ? null : background(input);
            if (writer == null) input.run();
            Kept out = new Kept(head, tail, outLines);
            Kept err = new Kept(head, tail, errLines);
            Thread readErr = background(() -> copy(p.getErrorStream(), err));
            Thread readOut = background(() -> copy(p.getInputStream(), out));
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
                ranOut(timeoutSeconds, asked);
                return new Ran(124, out, err, "timeout after " + timeoutSeconds + " s");
            }
            readOut.join(5000);
            readErr.join(5000);
            if (writer != null) writer.join(5000);
            return new Ran(p.exitValue(), out, err, null);
        } catch (IOException e) {
            return new Ran(127, null, null, e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Ran(130, null, null, "interrupted");
        }
    }

    private static Thread background(Runnable task) {
        Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    // Reads past what is kept: a child must never block on a full pipe.
    private static void copy(InputStream in, Kept out) {
        byte[] buf = new byte[8192];
        try {
            for (int n; (n = in.read(buf)) >= 0;) out.write(buf, n);
        } catch (IOException ignored) {
        }
        out.end();
    }

    static final class Kept {
        private static final int PIECE = 16384, OVERLAP = 512;
        private final int head, tail;
        private final ByteArrayOutputStream first = new ByteArrayOutputStream();
        private byte[] ring;
        private long total;
        private final Lines listener;
        private byte[] line;
        private int used;

        Kept(int head, int tail, Lines listener) {
            this.head = head;
            // Keep the usual small build output in first alone. Preserve the old array semantics for invalid limits.
            if (tail < 0 || head < 0) ring = new byte[tail];
            this.tail = tail;
            this.listener = listener;
        }

        // Split very long lines into overlapping pieces so that a diagnostic spanning a boundary is still seen.
        private void emit(boolean end) {
            listener.accept(new String(line, 0, used, StandardCharsets.UTF_8), end);
            if (!end) System.arraycopy(line, used - OVERLAP, line, 0, OVERLAP);
            used = end ? 0 : OVERLAP;
        }

        private void lines(byte[] buf, int n) {
            for (int at = 0; at < n;) {
                int from = at, limit = Math.min(n, at + PIECE - used);
                while (at < limit && buf[at] != '\n') at++;
                boolean endsLine = at < limit;
                if (used == 0 && endsLine) listener.accept(new String(buf, from, at - from, StandardCharsets.UTF_8), true);
                else {
                    if (line == null) line = new byte[PIECE];
                    System.arraycopy(buf, from, line, used, at - from);
                    used += at - from;
                    if (used == PIECE || endsLine) emit(endsLine);
                }
                if (endsLine) at++;
            }
        }

        synchronized void end() {
            if (used > 0) emit(true);
        }

        synchronized void write(byte[] buf, int n) {
            int at = 0;
            if (total < head) {
                at = (int) Math.min(n, head - total);
                first.write(buf, 0, at);
            }
            // Only the last tail bytes of a chunk can survive. Copy up to the wrap, then from the start.
            int keep = Math.min(n - at, tail);
            if (keep > 0) {
                if (ring == null) ring = new byte[tail];
                int pos = (int) ((total + n - head - keep) % tail);
                int firstPart = Math.min(keep, tail - pos);
                System.arraycopy(buf, n - keep, ring, pos, firstPart);
                System.arraycopy(buf, n - keep + firstPart, ring, 0, keep - firstPart);
            }
            if (listener != null) lines(buf, n);
            total += n;
        }

        synchronized long dropped() {
            return Math.max(0, total - head - tail);
        }

        synchronized byte[] bytes() {
            return first.toByteArray();
        }

        synchronized String text() {
            String prefix = first.toString(StandardCharsets.UTF_8);
            if (total <= head) return prefix;
            long skip = dropped();
            String gap = skip == 0 ? "" : "\n... " + skip + " bytes of output left out here ...\n";
            if (tail == 0) return prefix + gap;
            int pos = (int) (skip % tail);
            byte[] last = ring;
            if (pos != 0) {
                last = new byte[tail];
                System.arraycopy(ring, pos, last, 0, tail - pos);
                System.arraycopy(ring, 0, last, tail - pos, pos);
            }
            return prefix + gap + new String(last, 0, (int) Math.min(total - head, tail), StandardCharsets.UTF_8);
        }
    }

    public static int shell(Path dir, String line) {
        return inherit(dir, WINDOWS ? List.of("cmd", "/c", line) : List.of("sh", "-c", line));
    }

    // As shell, with all the program prints copied to `to` as it comes, both streams in one, in place of the screen. The program writes to a pipe,
    // as it does under an agent's tool: a script that opens /dev/stderr by its name must not empty a file of ours.
    public static int shell(Path dir, String line, OutputStream to) {
        return shell(dir, line, to, 0);
    }

    // As above, and with seconds > 0 the program is stopped after that time (TIMED_OUT), with all it started. It is then run from a commit
    // hook, whose variables must not lead the program's own git commands into the commit.
    public static int shell(Path dir, String line, OutputStream to, int seconds) {
        List<String> cmd = WINDOWS ? List.of("cmd", "/c", line) : List.of("sh", "-c", line);
        started.accept(java.util.Collections.unmodifiableList(new java.util.ArrayList<>(cmd)));
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectInput(ProcessBuilder.Redirect.INHERIT).redirectErrorStream(true);
            if (seconds > 0) pb.environment().keySet().removeIf(k -> REPOSITORY.matcher(k).matches());
            Process p = pb.start();
            Thread copy = background(() -> pass(p.getInputStream(), to));
            boolean ended = seconds <= 0 || p.waitFor(seconds, TimeUnit.SECONDS);
            if (!ended) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
            }
            int code = ended ? p.waitFor() : TIMED_OUT;
            copy.join(5000); // a process the build left behind may hold the pipe open
            return code;
        } catch (IOException e) {
            System.err.println("cannot run " + cmd + ": " + e.getMessage());
            return 127;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 130;
        }
    }

    // Reads on where a piece cannot be written (a full disk): a child must never block on a full pipe.
    private static void pass(InputStream in, OutputStream to) {
        byte[] buf = new byte[8192];
        try {
            for (int n; (n = in.read(buf)) >= 0;) {
                try {
                    to.write(buf, 0, n);
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    static int inherit(Path dir, List<String> cmd) {
        started.accept(java.util.Collections.unmodifiableList(new java.util.ArrayList<>(cmd)));
        try {
            return new ProcessBuilder(cmd).directory(dir.toFile()).inheritIO().start().waitFor();
        } catch (IOException e) {
            System.err.println("cannot run " + cmd + ": " + e.getMessage());
            return 127;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 130;
        }
    }

    public boolean ok() {
        return code == 0;
    }
}
