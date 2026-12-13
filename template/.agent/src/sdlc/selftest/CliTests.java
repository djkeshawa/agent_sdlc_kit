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
    private static final String STATE = "{\"story\": \"PROJ-9\", \"tasks\": {\"PROJ-9/T1\": {\"id\": \"T1\", \"title\": \"Refunds\", \"scope\": [\"src/**\"], \"status\": \"%s\"}}}\n";

    private static int code;
    private static String out = "";
    private static String err = "";

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Function<String, String> savedEnv = Trusted.env;
        Path repo = Files.createTempDirectory("sdlc-cli").toRealPath();
        Path source = Files.createTempDirectory("sdlc-cli-source").toRealPath();
        try {
            Trusted.env = name -> null;
            Files.createDirectories(repo.resolve(".agent"));
            Files.writeString(repo.resolve(".agent/sdlc.yml"), RULES);
            Proc.run(repo, "git", "init", "-q", "-b", "feature/PROJ-9-refunds");
            commit(repo, "README.md");
            taskWords(repo);
            otherWords(repo, source);
        } finally {
            Trusted.env = savedEnv;
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
            delete(source);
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

    // The other commands with a word that changes something: an unknown word records no review or QA round and fetches no repository.
    private static void otherWords(Path repo, Path source) throws IOException {
        Path current = repo.resolve(".sdlc/current.json"), state = repo.resolve(".sdlc/PROJ-9/state.json");
        Files.writeString(current, TASK);
        Files.createDirectories(state.getParent());
        Files.writeString(state, STATE.formatted("started"));
        Files.writeString(repo.resolve(".sdlc/PROJ-9/review.md"), "VERDICT: APPROVE\n");
        Files.writeString(repo.resolve(".sdlc/PROJ-9/qa.md"), "VERDICT: PASS\n");
        String before = Files.readString(state), qa = repo.resolve(".sdlc/PROJ-9/qa.md").toString();
        main(repo, "", "review", "check", "PROJ-9/T1", "--file", repo.resolve(".sdlc/PROJ-9/review.md").toString());
        check("command words: `review check` records no review, with one line of usage and exit 3", code == 3 && err.lines().count() == 1
                && err.startsWith("usage: ") && err.contains("review record <TASK|STORY> --file <report>") && Files.readString(state).equals(before));
        main(repo, "", "qa", "PROJ-9", "--file", qa);
        check("command words: `qa PROJ-9` records no QA round, with one line of usage and exit 3", code == 3 && err.lines().count() == 1
                && err.startsWith("usage: ") && err.contains("qa record [<STORY>] --file <report>") && Files.readString(state).equals(before));
        main(repo, "", "qa", "--file", qa);
        check("command words: `qa --file` records no QA round", code == 3 && Files.readString(state).equals(before));
        main(repo, "", "qa", "record", "PROJ-9", "--file", qa);
        check("command words: qa record still records the round", code == 0 && Files.readString(state).contains("\"verdict\": \"PASS\""));
        main(repo, "", "review", "help");
        check("command words: review help still prints the planning commands", code == 0 && out.contains("Local reviewer planning"));

        // Without the objects folder an earlier self test lends to every git it starts: the clone reads only the source's own objects.
        java.util.Map<String, String> own = java.util.Map.of("GIT_ALTERNATE_OBJECT_DIRECTORIES", "");
        Files.writeString(source.resolve("catalog-info.yaml"), "x\n");
        Proc.runWithEnv(source, own, null, 60, "git", "init", "-q", "-b", "main");
        Proc.runWithEnv(source, own, null, 60, "git", "add", "-A");
        Proc.runWithEnv(source, own, null, 60, "git", "-c", "user.name=t", "-c", "user.email=t@x", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "chore(PROJ-1): start");
        Files.writeString(repo.resolve(".agent/sdlc.yml"), RULES + "github:\n  relatedRepos:\n    - {name: orders, url: \"" + source.toUri() + "\"}\n");
        main(repo, "", "repos", "help");
        check("command words: `repos help` fetches no repository, with one line of usage and exit 3", code == 3 && err.lines().count() == 1
                && err.startsWith("usage: ") && err.contains("repos sync") && !Files.exists(repo.resolve(".sdlc/repos/orders")));
        main(repo, "", "repos");
        check("command words: `repos` alone fetches no repository", code == 3 && !Files.exists(repo.resolve(".sdlc/repos/orders")));
        main(repo, "", "repos", "sync");
        check("command words: repos sync still makes the local copy", code == 0 && Files.exists(repo.resolve(".sdlc/repos/orders/catalog-info.yaml")));
        Files.writeString(repo.resolve(".agent/sdlc.yml"), RULES);
        Files.delete(current);
    }

    private static void commit(Path repo, String file) throws IOException {
        Files.writeString(repo.resolve(file), "x\n");
        Proc.run(repo, "git", "add", "-A");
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
