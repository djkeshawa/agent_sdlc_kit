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

import sdlc.cli.GitHooks;
import sdlc.cli.HookFormat;
import sdlc.cli.Hooks;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.guard.Decision;
import sdlc.workflow.Checks;
import sdlc.workflow.Gates;
import sdlc.workflow.Verify;

// workflow.enabled: false. The guard and the checks work with no ticket, page, story or task, and stay as strict about the rest.
final class AloneTests {
    private AloneTests() {}

    private static final String OFF = "stack: node\nworkflow:\n  enabled: false\n", BUILD = "build:\n  verify: exit 0\n", CREATE = "gh pr create --base develop --title 'Print one label'";

    static void run() throws IOException {
        settings();
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-alone"), origin = repos.temp("sdlc-alone-origin");
            git(origin, "init", "-q", "--bare", "-b", "develop");
            git(repo, "init", "-q", "-b", "develop");
            write(repo, ".gitignore", ".sdlc/\n");
            write(repo, ".agent/sdlc.yml", OFF + BUILD);
            write(repo, "src/label.js", "exports.label = p => p.id;\n");
            write(repo, "tools/print.sh", "echo print\n");
            commit(repo, "Start");
            git(repo, "remote", "add", "origin", origin.toString());
            git(repo, "push", "-q", "origin", "develop");
            git(repo, "fetch", "-q", "origin");
            Ctx.init(repo);
            check("no workflow: a protected branch is still refused, and the way on names no ticket", edit("src/label.js").denied() && edit("src/label.js").reason().contains("git switch -c feature/short-name origin/develop"));
            git(repo, "switch", "-q", "-c", "one-label");
            write(repo, ".sdlc/current.json", "{\"story\":\"PAY-1\",\"task\":\"PAY-2\",\"branch\":\"one-label\"}");
            write(repo, ".sdlc/PAY-1/state.json", "{\"story\":\"PAY-1\",\"tasks\":{\"PAY-2\":{\"status\":\"started\",\"scope\":[\"src/other/**\"]}}}");
            edits(repo);
            runs(repo);
            commits(repo);
            pullRequest(repo);
            session(repo);
        });
    }

    private static void settings() {
        Config off = Config.parse(OFF), own = Config.parse(OFF + "git:\n  commitPattern: \"^[a-z]+: .+\"\n"), odd = Config.parse("workflow:\n  enabled: flase\n");
        check("no workflow: branch names and commit subjects are free, and nothing of Jira or Confluence is missing " + off.problems(),
                !off.workflow() && !off.codeNeedsTask() && off.str("git.branchPattern").equals(".*") && off.str("git.commitPattern").equals(".*") && off.problems().isEmpty());
        check("no workflow: the team's own commit rule stays", own.str("git.commitPattern").equals("^[a-z]+: .+") && own.str("git.branchPattern").equals(".*"));
        check("no workflow: org.yml can switch it off, and sdlc.yml on again", !Config.parseLayers("workflow:\n  enabled: false\n", "stack: node\n").workflow()
                && Config.parseLayers("workflow:\n  enabled: false\n", "workflow:\n  enabled: true\n").str("git.commitPattern").contains("[A-Z]"));
        check("workflow.enabled: a value nobody can read keeps the workflow on and is named", odd.workflow() && odd.codeNeedsTask() && odd.problems().stream().anyMatch(p -> p.startsWith("workflow.enabled must be true or false")));
        check("workflow.enabled: on unless switched off", Config.parse("stack: node\n").workflow() && Config.parse("stack: node\n").problems().stream().anyMatch(p -> p.startsWith("jira.url")));
    }

    private static Decision edit(String file) {
        return Gates.guard(null).files.checkEdit(List.of(file));
    }

    private static Decision shell(String command) {
        return Gates.guard(null).shell.check(command);
    }

    private static void edits(Path repo) {
        check("no workflow: code and tests need no task, also with an old task left open", edit("src/label.js").kind() == Decision.Kind.ALLOW && edit("test/label.test.js").kind() == Decision.Kind.ALLOW);
        check("no workflow: a build file still asks, a guardrail file and a credential file are still refused",
                edit("package.json").kind() == Decision.Kind.ASK && edit(".agent/sdlc.yml").denied() && edit(".env").denied());
    }

    private static void runs(Path repo) throws IOException {
        write(repo, "test/label.test.js", "require('../src/label');\n");
        write(repo, "test/seed.sh", "echo seed\n");
        write(repo, "src/fresh.js", "\n");
        write(repo, "src/label.js", "exports.label = p => `${p.id}`;\n");
        for (String free : List.of("node test/label.test.js", "node --test test/label.test.js", "node src/label.js", "sh tools/print.sh")) {
            Decision d = shell(free);
            check("no workflow: runs without a question: " + free + ": " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
        for (String asks : List.of("node src/fresh.js", "sh test/seed.sh", "node .sdlc/x.test.js", "node ../test/label.test.js")) {
            check("no workflow: a script nobody has reviewed still asks: " + asks, shell(asks).kind() == Decision.Kind.ASK);
        }
        if (TestRepo.linksMade(repo, "a test file that is a link")) {
            TestRepo.link(repo, "test/link.test.js", "../src/fresh.js");
            check("no workflow: a new test file that is a link asks", shell("node test/link.test.js").kind() == Decision.Kind.ASK);
            Files.delete(repo.resolve("test/link.test.js"));
        }
        write(repo, "tools/print.sh", "echo changed\n");
        check("no workflow: a changed script outside the code asks", shell("sh tools/print.sh").kind() == Decision.Kind.ASK);
        write(repo, "tools/print.sh", "echo print\n");
        Files.delete(repo.resolve("test/seed.sh"));
        Files.delete(repo.resolve("src/fresh.js"));
    }

    private static void commits(Path repo) throws IOException {
        Path message = repo.resolve(".sdlc/message");
        Files.writeString(message, "Print one label for each parcel\n");
        check("no workflow: a commit subject needs no issue key", quietly(() -> GitHooks.run("commit-msg", new String[] {message.toString()}, "")) == 0);
        Config saved = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: node\ngit:\n  commitPattern: \".*\"\n");
        check("with the workflow a commit subject names an issue, also under a free commit rule", quietly(() -> GitHooks.run("commit-msg", new String[] {message.toString()}, "")) == 1);
        Ctx.cfg = saved;
    }

    private static void pullRequest(Path repo) throws IOException {
        refused("uncommitted changes", "uncommitted changes");
        commit(repo, "Print one label for each parcel");
        refused("a build that was not verified", "the build was not verified");
        check("no workflow: verify passes", quietly(Verify::run) == 0);
        Decision ready = shell(CREATE);
        check("no workflow: a pull request opens with no story once the change is committed and verified: " + ready.reason(), ready.kind() == Decision.Kind.ALLOW);
        check("no workflow: check-pr takes a title with no issue key", Checks.prPolicy("Print one label", true).fails().isEmpty());
        check("no workflow: the push of the branch goes, a forced one and one to develop do not", shell("git push -u origin one-label").kind() == Decision.Kind.ALLOW
                && shell("git push --force origin one-label").denied() && shell("git push origin HEAD:develop").denied());
        change(repo, "test/label.test.js", "it.only('one label', () => {});\n", "a focused test", "switched off or focused");
        change(repo, "src/label.js", "const key = 'AKIA" + "QWERTYUIOPASDFGH';\n", "a secret", "Possible secrets added");
        git(repo, "reset", "-q", "--hard", "origin/develop");
        change(repo, "src/label.js", "exports.label = () => 1;\n", "main code with no test", "without test changes");
        Config saved = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: node\n" + BUILD);
        Files.delete(repo.resolve(".sdlc/current.json"));
        check("with the workflow the same change needs a story and a task", shell(CREATE).reason().startsWith("no story in progress") && edit("src/label.js").reason().startsWith("no active task"));
        check("with the workflow and no task a new test file asks", shell("node test/new.test.js").kind() == Decision.Kind.ASK);
        Ctx.cfg = saved;
    }

    private static void change(Path repo, String file, String text, String what, String said) throws IOException {
        write(repo, file, text);
        commit(repo, "Change " + file);
        quietly(Verify::run);
        refused(what, said);
    }

    private static void refused(String what, String said) {
        Decision d = shell(CREATE);
        check("no workflow: no pull request with " + what + ": " + d.reason(), d.denied() && d.reason().startsWith("the change is not ready for a pull request:") && d.reason().contains(said) && !d.reason().contains("story"));
    }

    private static void session(Path repo) throws IOException {
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        PrintStream out = System.out;
        System.setOut(new PrintStream(said, true, StandardCharsets.UTF_8));
        try {
            Hooks.run("session-start", "{\"cwd\":" + sdlc.util.Json.quote(repo.toString()) + "}", HookFormat.of("claude"), null);
        } finally {
            System.setOut(out);
        }
        String text = said.toString(StandardCharsets.UTF_8);
        check("no workflow: the first words of a session ask for no task and no approval: " + text, text.contains("works without the kit's workflow") && text.contains("docs/agent/lessons.md")
                && text.contains("Sdlc.java verify") && !text.contains("blocked") && !text.contains("PAY-1") && !text.contains("Humans approve") && !text.contains("task scope"));
    }

    private interface Step {
        int run() throws IOException;
    }

    private static int quietly(Step step) throws IOException {
        PrintStream out = System.out, err = System.err;
        PrintStream none = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        System.setOut(none);
        System.setErr(none);
        try {
            return step.run();
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }
}
