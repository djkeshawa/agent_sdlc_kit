package sdlc.selftest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** The exit code and separate streams of an in-process command. Restore both streams even on failure. */
record TestOutput(int code, String out, String err) {
    interface Command {
        int run() throws IOException;
    }

    static String stdout(Command command) {
        return run(command, new ByteArrayOutputStream(), null).out();
    }

    static TestOutput both(Command command) {
        return run(command, new ByteArrayOutputStream(), new ByteArrayOutputStream());
    }

    static TestOutput merged(Command command) {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        return run(command, all, all);
    }

    private static TestOutput run(Command command, ByteArrayOutputStream stdout, ByteArrayOutputStream stderr) {
        PrintStream out = System.out, err = System.err;
        try {
            System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
            if (stderr != null) System.setErr(stderr == stdout ? System.out : new PrintStream(stderr, true, StandardCharsets.UTF_8));
            return new TestOutput(command.run(), text(stdout), stderr == null || stderr == stdout ? "" : text(stderr));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            System.setOut(out);
            if (stderr != null) System.setErr(err);
        }
    }

    private static String text(ByteArrayOutputStream stream) {
        return stream.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
