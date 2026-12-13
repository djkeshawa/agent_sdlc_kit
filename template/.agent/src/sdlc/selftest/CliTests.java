package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

import sdlc.Main;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Proc;

// The words of a command: a word the tool does not know changes nothing.
final class CliTests {
    private CliTests() {}

    private static final String RULES = "stack: java-maven\njira:\n  projectKeys: [PROJ]\ngates:\n  lld: off\n";
    private static final String TASK = "{\"story\": \"PROJ-9\", \"task\": \"PROJ-9/T1\"}\n";

    private static int code;
    private static String out = "";
    private static String err = "";

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Function<String, String> savedEnv = Trusted.env;
        Path repo = Files.createTempDirectory("sdlc-cli").toRealPath();
        try {
            Trusted.env = name -> null;
            Files.createDirectories(repo.resolve(".agent"));
            Files.writeString(repo.resolve(".agent/sdlc.yml"), RULES);
            Proc.run(repo, "git", "init", "-q", "-b", "feature/PROJ-9-refunds");
            commit(repo, "README.md");
            taskWords(repo);
        } finally {
            Trusted.env = savedEnv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
        }
    }

    // Only start starts and only finish finishes a task: `task help` lost the active task of a trial.
    private static void taskWords(Path repo) throws IOException {
        Path current = repo.resolve(".sdlc/current.json");
        Files.createDirectories(current.getParent());
        Files.writeString(current, TASK);
        main(repo, "", "task", "help");
        check("task words: task help prints the task lines of the usage and keeps the active task", code == 0 && err.isEmpty()
                && out.contains("task start <TASK> | task finish") && out.contains("tasks create|list <STORY>") && !out.contains("docs find")
                && Files.readString(current).equals(TASK));
        for (String[] words : List.of(new String[] {"task", "status"}, new String[] {"task"}, new String[] {"task", "--help"})) {
            main(repo, "", words);
            check("task words: `" + String.join(" ", words) + "` is refused with one line of usage, exit 3, and keeps the active task", code == 3 && out.isEmpty()
                    && err.lines().count() == 1 && err.startsWith("usage: ") && err.contains("task start <TASK> | task finish") && Files.readString(current).equals(TASK));
        }
        main(repo, "", "task", "finish");
        check("task words: task finish still closes the task", code == 0 && Files.readString(current).contains("\"task\": \"\""));
    }

    private static void commit(Path repo, String file) throws IOException {
        Files.writeString(repo.resolve(file), "x\n");
        Proc.run(repo, "git", "add", file);
        Proc.run(repo, "git", "-c", "user.name=t", "-c", "user.email=t@x", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "chore(PROJ-1): start");
    }

    private static void main(Path repo, String stdin, String... args) {
        PrintStream so = System.out, se = System.err;
        ByteArrayOutputStream o = new ByteArrayOutputStream(), e = new ByteArrayOutputStream();
        System.setOut(new PrintStream(o, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(e, true, StandardCharsets.UTF_8));
        try {
            code = Main.run(args, stdin, repo);
        } finally {
            System.setOut(so);
            System.setErr(se);
        }
        out = o.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        err = e.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }
}
