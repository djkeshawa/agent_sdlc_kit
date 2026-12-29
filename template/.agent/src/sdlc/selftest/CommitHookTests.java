package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.cli.GitHooks;
import sdlc.cli.HookFormat;
import sdlc.cli.Hooks;
import sdlc.core.AgentRun;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.guard.Decision;
import sdlc.util.Proc;
import sdlc.workflow.Verify;

// Without the workflow the hooks do what an agent else does by steps of its own: verify at its commit, say what the commit holds,
// and show the team's lessons.
final class CommitHookTests {
    private CommitHookTests() {}

    // each run of the build leaves a line in this file
    private static final String OFF = "stack: node\nworkflow:\n  enabled: false\ntests:\n  requireTestsForMainChanges: false\n", RUNS = ".sdlc/runs";

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-commit-hook"), message = repos.temp("sdlc-commit-message").resolve("msg");
            git(repo, "init", "-q", "-b", "develop");
            write(repo, ".gitignore", ".sdlc/\n");
            write(repo, "src/a.js", "exports.a = 1;\n");
            write(repo, "src/b.js", "exports.b = 1;\n");
            commit(repo, "Start");
            git(repo, "switch", "-q", "-c", "one");
            Ctx.init(repo);
            Config passes = build("echo ran>>" + RUNS);
            Ctx.cfg = passes;
            write(repo, "src/a.js", "exports.a = 2;\n");
            git(repo, "add", "src/a.js");
            String person = said(() -> GitHooks.run("pre-commit", new String[0], ""));
            check("commit hook: a person's commit is not verified and says nothing of it: " + person, runs(repo) == 0 && !person.contains("verify"));
            Files.writeString(message, "feat: a\n");
            String listed = said(() -> GitHooks.run("commit-msg", new String[] {message.toString()}, ""));
            check("commit hook: a person's commit gets no line on its files: " + listed, listed.isBlank());
            var saved = AgentRun.useEnv(Map.of("CLAUDECODE", "1", "CLAUDE_CODE_SESSION_ID", "s"));
            try {
                agent(repo, message, passes);
            } finally {
                AgentRun.useEnv(saved);
            }
        });
        lessons();
        tells();
    }

    private static void tells() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-tells");
            git(repo, "init", "-q", "-b", "develop");
            write(repo, ".gitignore", ".sdlc/\n");
            write(repo, "test/a.test.js", "it('a', () => {});\n");
            write(repo, "test/b.test.js", "it('b', () => {});\n");
            write(repo, "test/data.json", "{}\n");
            commit(repo, "Start");
            git(repo, "switch", "-q", "-c", "one");
            Ctx.init(repo);
            Ctx.cfg = Config.parse(OFF);
            git(repo, "mv", "test/b.test.js", "b.test.js");
            git(repo, "rm", "-q", "test/a.test.js", "test/data.json");
            String person = said(() -> GitHooks.run("pre-commit", new String[0], ""));
            var saved = AgentRun.useEnv(Map.of("CLAUDECODE", "1", "CLAUDE_CODE_SESSION_ID", "s"));
            try {
                String agent = said(() -> GitHooks.run("pre-commit", new String[0], ""));
                check("tells: a person's commit that deletes a test gets no such line: " + person, !person.contains("Tell the person"));
                check("tells: an agent's one names the deleted test, not the moved one or the data: " + agent,
                        agent.contains("Tell the person: this commit deletes test/a.test.js. Say why.") && !agent.contains("b.test.js") && !agent.contains("data.json"));
                git(repo, "reset", "-q", "--hard");
                write(repo, "test/a.test.js", "it.skip('a', () => {});\n");
                git(repo, "add", "-A");
                String off = said(() -> GitHooks.run("pre-commit", new String[0], ""));
                check("tells: a test switched off is named in the line: " + off, off.contains("Tell the person: this commit switches a test off in test/a.test.js. Say why."));
            } finally {
                AgentRun.useEnv(saved);
            }
        });
    }

    private static void agent(Path repo, Path message, Config passes) throws IOException {
        Ctx.cfg = Config.parse("stack: node\n" + verify("echo ran>>" + RUNS));
        String flow = said(() -> GitHooks.run("pre-commit", new String[0], ""));
        check("commit hook: with the workflow on an agent's commit runs no verify: " + flow, runs(repo) == 0);
        Ctx.cfg = build("");
        check("commit hook: without build.verify nothing is run or said", !said(() -> GitHooks.run("pre-commit", new String[0], "")).contains("verify"));
        Ctx.cfg = passes;
        int[] code = {1};
        String first = said(() -> code[0] = GitHooks.run("pre-commit", new String[0], ""));
        check("commit hook: an agent's commit runs verify and says in one line that it passed: " + first,
                code[0] == 0 && runs(repo) == 1 && first.lines().count() == 1 && first.startsWith("[sdlc] verify passed") && Verify.current());
        String again = said(() -> GitHooks.run("pre-commit", new String[0], ""));
        check("commit hook: a pass for what is committed is not run again: " + again, runs(repo) == 1 && again.startsWith("[sdlc] verify passed"));
        Files.writeString(message, "feat: a\n");
        String listed = said(() -> GitHooks.run("commit-msg", new String[] {message.toString()}, ""));
        check("commit hook: one line names the files of the commit: " + listed, listed.equals("[sdlc] committing 1 file: src/a.js; nothing left out\n"));

        write(repo, "src/b.js", "exports.b = 2;\n");
        write(repo, "src/new.js", "exports.c = 1;\n");
        write(repo, "notes.txt", "mine\n");
        String left = said(() -> GitHooks.run("pre-commit", new String[0], ""));
        check("commit hook: a file left out of the commit that the build reads: the result is not said of the commit: " + left,
                runs(repo) == 2 && left.lines().count() == 1 && left.contains("verify passed on the files on disk, not on this commit, which leaves out src/b.js, src/new.js"));
        String cached = said(() -> GitHooks.run("pre-commit", new String[0], ""));
        check("commit hook: nor is an earlier pass: " + cached, runs(repo) == 2 && cached.contains("not on this commit"));
        listed = said(() -> GitHooks.run("commit-msg", new String[] {message.toString()}, ""));
        check("commit hook: the files left out are named: " + listed, listed.equals("[sdlc] committing 1 file: src/a.js; left out: src/b.js, notes.txt, src/new.js\n"));
        Files.delete(repo.resolve("notes.txt"));
        Files.delete(repo.resolve("src/new.js"));
        git(repo, "checkout", "-q", "src/b.js");
        git(repo, "commit", "-q", "-m", "a");

        write(repo, "docs/agent/lessons.md", "# Lessons\n\n- src: a\n");
        git(repo, "add", "docs");
        String docs = said(() -> GitHooks.run("pre-commit", new String[0], ""));
        check("commit hook: a commit of documents alone runs no verify: " + docs, runs(repo) == 2 && !docs.contains("verify passed"));
        git(repo, "commit", "-q", "-m", "lessons");

        Ctx.cfg = Config.parse(OFF + verify("echo Error: the label is empty&& exit 3") + "audit:\n  commitRecord: true\n");
        write(repo, "src/a.js", "exports.a = 3;\n");
        git(repo, "add", "src/a.js");
        String red = said(() -> code[0] = GitHooks.run("pre-commit", new String[0], ""));
        check("commit hook: a red verify does not refuse the commit: " + red, code[0] == 0 && Files.exists(repo.resolve(".sdlc/verify-failed.json")) && !Verify.current());
        check("commit hook: it says so in two lines, with the first failing line and the log: " + red,
                red.lines().count() == 2 && red.contains("verify FAILED") && red.contains("the push will refuse") && red.contains("Error: the label is empty") && red.contains(".sdlc/logs/verify-"));
        Files.writeString(message, "feat: a\n");
        said(() -> GitHooks.run("commit-msg", new String[] {message.toString()}, ""));
        String record = Files.readString(message);
        check("commit hook: the record says that verify failed on these files: " + record, record.contains("Audit-Verify: failed on the files of this commit"));
        Files.delete(repo.resolve(".sdlc/verify-failed.json"));

        Ctx.cfg = build("echo x>>src/a.js");
        String writes = said(() -> code[0] = GitHooks.run("pre-commit", new String[0], ""));
        check("commit hook: a build that changes files gives no result, and the commit goes on: " + writes,
                code[0] == 0 && writes.lines().count() == 1 && writes.startsWith("[sdlc] verify says nothing of this commit: files changed while the build ran"));
        git(repo, "checkout", "-q", "src/a.js");

        if (Proc.WINDOWS || !Proc.run(repo, "sh", "-c", "command -v sleep").ok()) {
            System.out.println("(a verify that outlasts its time was not tried at a commit: sleep is not on the PATH, or this is Windows)");
            return;
        }
        Ctx.cfg = Config.parse(OFF + verify("sleep 30") + "  commitVerifySeconds: 1\n");
        write(repo, "src/a.js", "exports.a = 4;\n");
        git(repo, "add", "src/a.js");
        long start = System.nanoTime();
        String slow = said(() -> code[0] = GitHooks.run("pre-commit", new String[0], ""));
        long seconds = (System.nanoTime() - start) / 1_000_000_000L;
        check("commit hook: a verify that outlasts build.commitVerifySeconds is stopped: " + seconds + " s", code[0] == 0 && seconds < 20);
        check("commit hook: it is not run, neither passed nor failed, and the push runs it: " + slow, slow.lines().count() == 1 && slow.contains("did not finish within 1 s")
                && slow.contains("the push runs it") && !Files.exists(repo.resolve(".sdlc/verify-failed.json")) && !Verify.current());
        start = System.nanoTime();
        String next = said(() -> code[0] = GitHooks.run("pre-commit", new String[0], ""));
        check("commit hook: the next commit does not wait for that build again, and says so in one line: " + next, code[0] == 0 && next.lines().count() == 1
                && next.contains("verify not run: it did not finish within 1 s before") && (System.nanoTime() - start) / 1_000_000_000L < 20);
        Ctx.cfg = passes;
        check("commit hook: a changed verify command or time is tried again", said(() -> GitHooks.run("pre-commit", new String[0], "")).contains("verify passed"));
        Ctx.cfg = Config.parse(OFF + verify("sleep 30") + "  commitVerifySeconds: 1\n");
        write(repo, "src/a.js", "exports.a = 5;\n");
        git(repo, "add", "src/a.js");
        check("commit hook: and after a verify that was quick enough, the slow one too", said(() -> GitHooks.run("pre-commit", new String[0], "")).contains("did not finish within 1 s (build"));
    }

    private static void lessons() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-shown-lessons");
            git(repo, "init", "-q", "-b", "develop");
            Ctx.init(repo);
            Ctx.cfg = Config.parse(OFF);
            check("lessons: nothing is shown where there is no file", !start("session-start").contains("lessons of this team"));
            String seed = "# Lessons\n\nWhat people told agents in this repository, and bugs not to repeat. One line each: first the file\n"
                    + "or folder, then the lesson. Agents add lines (see AGENTS.md); people correct or remove them in review.\n\n";
            write(repo, "docs/agent/lessons.md", seed);
            check("lessons: nor where the file holds only what setup wrote", !start("session-start").contains("lessons of this team"));
            write(repo, "docs/agent/lessons.md", seed + "- src/pay: amounts are in cents\n");
            for (String event : List.of("session-start", "subagent-start")) {
                String shown = start(event);
                check("lessons: " + event + " shows the lines and the file: " + shown,
                        shown.contains("lessons of this team (docs/agent/lessons.md)") && shown.contains("src/pay: amounts are in cents") && !shown.contains("What people told agents"));
            }
            Ctx.cfg = Config.parse("stack: node\n");
            check("lessons: with the workflow on they are not shown", !start("session-start").contains("amounts are in cents"));
            Ctx.cfg = Config.parse(OFF);
            write(repo, "docs/agent/lessons.md", seed + "- old: first rule\n" + "- x: filler line\n".repeat(600) + "- new: last rule\n");
            String cut = start("session-start");
            check("lessons: a long file is cut, the newest lines stay and the file is named: " + cut.length(),
                    cut.length() < 6000 && cut.contains("new: last rule") && !cut.contains("old: first rule") && cut.contains("older lines are in docs/agent/lessons.md"));
            var chained = sdlc.workflow.Gates.guard(null).shell.check("git switch -c feature/x && echo '- src: a' >> docs/agent/lessons.md && git add -A && git commit -m \"feat: a\"", true);
            check("lessons: the guard lets the branch, the line and the commit go in one command: " + chained.reason(), chained.kind() == Decision.Kind.ALLOW);
            Path secret = repos.temp("sdlc-shown-secret").resolve("local.env");
            Files.writeString(secret, "TOKEN=abc123\n");
            Files.delete(repo.resolve("docs/agent/lessons.md"));
            try {
                Files.createSymbolicLink(repo.resolve("docs/agent/lessons.md"), secret);
            } catch (IOException | UnsupportedOperationException e) {
                return; // Windows without the right to make links
            }
            check("lessons: a file that is a link is not read", !start("session-start").contains("abc123"));
        });
    }

    private static String start(String event) throws IOException {
        return said(() -> Hooks.run(event, "{}", HookFormat.of("claude"), null));
    }

    private static Config build(String command) {
        return Config.parse(OFF + verify(command));
    }

    private static String verify(String command) {
        return "build:\n  verify: '" + command + "'\n  verifyWindows: '" + command + "'\n";
    }

    private static int runs(Path repo) throws IOException {
        Path file = repo.resolve(RUNS);
        return Files.exists(file) ? Files.readAllLines(file).size() : 0;
    }

    private interface Step {
        int run() throws IOException;
    }

    private static String said(Step step) throws IOException {
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        PrintStream out = System.out, err = System.err, both = new PrintStream(said, true, StandardCharsets.UTF_8);
        System.setOut(both);
        System.setErr(both);
        try {
            step.run();
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
        return said.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
