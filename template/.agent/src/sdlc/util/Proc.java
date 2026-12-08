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

    public static Proc exec(Path dir, java.util.Map<String, String> env, String stdin, int timeoutSeconds, int head, int tail,
            Lines outLines, Lines errLines, String... cmd) {
        Ran r = launch(dir, env, stdin == null ? null : stdin.getBytes(StandardCharsets.UTF_8), timeoutSeconds, head, tail, outLines, errLines, cmd);
        if (r.out() == null) return new Proc(r.code(), "", r.error());
        if (r.error() != null) return new Proc(r.code(), r.out().text(), r.error());
        if (tail == 0 && (r.out().dropped() > 0 || r.err().dropped() > 0)) {
            return new Proc(TOO_MUCH_OUTPUT, "", "its output is larger than " + (head >> 20) + " MB: " + String.join(" ", cmd));
        }
        return new Proc(r.code(), r.out().text(), r.err().text());
    }

    // A program whose input and output are bytes, not text: file names exactly as git holds them, whatever their encoding.
    public record Raw(int code, byte[] out, byte[] err) {
        public Raw {
            out = out.clone();
            err = err.clone();
        }

        @Override
        public byte[] out() {
            return out.clone();
        }

        @Override
        public byte[] err() {
            return err.clone();
        }
    }

    public static Raw raw(Path dir, java.util.Map<String, String> env, byte[] stdin, int timeoutSeconds, String... cmd) {
        Ran r = launch(dir, env, stdin, timeoutSeconds, maxOutput, 0, null, null, cmd);
        if (r.out() == null || r.error() != null) return new Raw(r.code(), new byte[0], new byte[0]);
        if (r.out().dropped() > 0) return new Raw(TOO_MUCH_OUTPUT, new byte[0], new byte[0]);
        return new Raw(r.code(), r.out().bytes(), r.err().bytes());
    }

    private record Ran(int code, Kept out, Kept err, String error) {}

    private static Ran launch(Path dir, java.util.Map<String, String> env, byte[] stdin, int timeoutSeconds, int head, int tail,
            Lines outLines, Lines errLines, String... cmd) {
        started.accept(java.util.Collections.unmodifiableList(java.util.Arrays.asList(cmd.clone())));
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile());
            pb.environment().putAll(ENV);
            env.forEach((k, v) -> {
                if (v == null || v.isEmpty()) pb.environment().remove(k);
                else pb.environment().put(k, v);
            });
            Process p = pb.start();
            Thread writer = new Thread(() -> {
                try (OutputStream o = p.getOutputStream()) {
                    if (stdin != null) o.write(stdin);
                } catch (IOException ignored) {
                }
            });
            Kept out = new Kept(head, tail, outLines);
            Kept err = new Kept(head, tail, errLines);
            Thread readErr = new Thread(() -> copy(p.getErrorStream(), err));
            Thread readOut = new Thread(() -> copy(p.getInputStream(), out));
            for (Thread t : List.of(writer, readErr, readOut)) t.setDaemon(true);
            writer.start();
            readErr.start();
            readOut.start();
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
                return new Ran(124, out, err, "timeout after " + timeoutSeconds + " s");
            }
            readOut.join(5000);
            readErr.join(5000);
            writer.join(5000);
            return new Ran(p.exitValue(), out, err, null);
        } catch (IOException e) {
            return new Ran(127, null, null, e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Ran(130, null, null, "interrupted");
        }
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
        private final int head;
        private final byte[] ring;
        private final ByteArrayOutputStream first = new ByteArrayOutputStream();
        private long total;
        private final Lines listener;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();

        Kept(int head, int tail, Lines listener) {
            this.head = head;
            this.ring = new byte[tail];
            this.listener = listener;
        }

        private void lines(byte[] buf, int n) {
            for (int i = 0; i < n; i++) {
                if (buf[i] != '\n') {
                    line.write(buf[i]);
                    if (line.size() >= 16384) {
                        byte[] piece = line.toByteArray();
                        listener.accept(new String(piece, StandardCharsets.UTF_8), false);
                        line.reset();
                        line.write(piece, piece.length - 512, 512);
                    }
                    continue;
                }
                listener.accept(line.toString(StandardCharsets.UTF_8), true);
                line.reset();
            }
        }

        synchronized void end() {
            if (listener != null && line.size() > 0) {
                listener.accept(line.toString(StandardCharsets.UTF_8), true);
                line.reset();
            }
        }

        synchronized void write(byte[] buf, int n) {
            int at = 0;
            if (total < head) {
                at = (int) Math.min(n, head - total);
                first.write(buf, 0, at);
            }
            for (int i = at; i < n && ring.length > 0; i++) ring[(int) ((total + i - head) % ring.length)] = buf[i];
            if (listener != null) lines(buf, n);
            total += n;
        }

        synchronized long dropped() {
            return Math.max(0, total - head - ring.length);
        }

        synchronized byte[] bytes() {
            return first.toByteArray();
        }

        synchronized String text() {
            if (total <= head) return first.toString(StandardCharsets.UTF_8);
            long past = total - head;
            int kept = (int) Math.min(past, ring.length);
            byte[] last = new byte[kept];
            for (int i = 0; i < kept; i++) last[i] = ring[(int) ((past - kept + i) % ring.length)];
            String gap = dropped() == 0 ? "" : "\n... " + dropped() + " bytes of output left out here ...\n";
            return first.toString(StandardCharsets.UTF_8) + gap + new String(last, StandardCharsets.UTF_8);
        }
    }

    public static int shell(Path dir, String line) {
        return inherit(dir, WINDOWS ? List.of("cmd", "/c", line) : List.of("sh", "-c", line));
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
