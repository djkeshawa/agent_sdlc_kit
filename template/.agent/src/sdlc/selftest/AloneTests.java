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
import sdlc.cli.Setup;
import sdlc.cli.Status;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.guard.Decision;
import sdlc.workflow.Checks;
import sdlc.workflow.Ci;
import sdlc.workflow.Gates;
import sdlc.workflow.Verify;

// workflow.enabled: false. The guard and the checks work with no ticket, page, story or task, and stay as strict about the rest.
final class AloneTests {
    private AloneTests() {}

    private static final String OFF = "stack: node\nworkflow:\n  enabled: false\n", BUILD = "build:\n  verify: exit 0\n  verifyWindows: exit 0\n", CREATE = "gh pr create --base develop --title 'Print one label'";

    static void run() throws IOException {
        var env = Trusted.env;
        Trusted.env = name -> null; // a pull request's run on GitHub names a base branch of its own
        try {
            all();
        } finally {
            Trusted.env = env;
        }
    }

    private static void all() throws IOException {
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
            readyBranch(repos, repo);
            String first = said(() -> hook(repo, "session-start", ",\"source\":\"resume\""));
            check("no workflow: a resumed session on a protected branch is told to make one, without a key: " + first, first.contains("PROTECTED - before editing, create a branch named like feature/short-name)") && !first.contains("KEY"));
            Config free = Ctx.cfg;
            Ctx.cfg = Config.parse(OFF + "git:\n  branchPattern: \"^(feat|fix)/[a-z-]+$\"\n");
            String rule = "a name that matches git.branchPattern ^(feat|fix)/[a-z-]+$", ownHook = said(() -> GitHooks.run("pre-commit", new String[0], ""));
            check("no workflow, and the team's own branch rule: the way on names that rule, and no name it refuses: " + edit("src/label.js").reason() + ownHook,
                    edit("src/label.js").reason().endsWith("git switch -c <name> origin/develop, with " + rule) && ownHook.contains(rule) && !ownHook.contains("feature/") && !ownHook.contains("KEY"));
            String shown = said(Status::run);
            check("no workflow, and the team's own branch rule: status names that rule: " + shown, shown.contains("that matches git.branchPattern ^(feat|fix)/[a-z-]+$)") && !shown.contains("short-name"));
            Ctx.cfg = free;
            check("no workflow: a protected branch is still refused, and the way on names no ticket", edit("src/label.js").denied() && edit("src/label.js").reason().contains("git switch -c feature/short-name origin/develop"));
            git(repo, "switch", "-q", "-c", "one-label");
            write(repo, ".sdlc/current.json", "{\"story\":\"PAY-1\",\"task\":\"PAY-2\",\"branch\":\"one-label\"}");
            write(repo, ".sdlc/PAY-1/state.json", "{\"story\":\"PAY-1\",\"tasks\":{\"PAY-2\":{\"status\":\"started\",\"scope\":[\"src/other/**\"]}}}");
            edits(repo);
            runs(repo);
            quotedWords(repo);
            commits(repo);
            pullRequest(repo);
            session(repo);
            ends(repo);
            commands(repo);
            judgedByBase(repo);
        });
    }

    private static void readyBranch(TestRepo repos, Path repo) throws IOException {
        String start = ",\"source\":\"startup\"";
        String said = said(() -> hook(repo, "session-start", start));
        String made = sdlc.core.Git.branch();
        check("ready branch: a start on a clean protected branch is on a branch of its own: " + made + " " + said, made.matches("work/\\d{4}-\\d\\d-\\d\\d-[0-9a-f]{4}")
                && said.contains("Branch: " + made + " (your own, made from develop at this start and switched to)") && !said.contains("PROTECTED"));
        said(() -> hook(repo, "session-start", start));
        said(() -> hook(repo, "session-start", ",\"source\":\"resume\""));
        check("ready branch: a second start and a resumed one make no other", sdlc.core.Git.branch().equals(made) && branches(repo) == 2);
        git(repo, "switch", "-q", "develop");
        for (String source : List.of("resume", "compact")) said(() -> hook(repo, "session-start", ",\"source\":\"" + source + "\""));
        check("ready branch: nor does one back on the protected branch", sdlc.core.Git.branch().equals("develop") && branches(repo) == 2);
        git(repo, "branch", "-q", "-D", made);
        write(repo, "notes.txt", "a new file\n");
        said(() -> hook(repo, "session-start", start));
        check("ready branch: with a change in the tree nothing is done", sdlc.core.Git.branch().equals("develop") && branches(repo) == 1);
        Files.delete(repo.resolve("notes.txt"));
        git(repo, "switch", "-q", "--detach");
        said(() -> hook(repo, "session-start", start));
        check("ready branch: nor on a detached HEAD", !sdlc.util.Proc.run(repo, "git", "symbolic-ref", "-q", "HEAD").ok() && branches(repo) == 1); // Git.branch() reads a CI's variables here
        git(repo, "switch", "-q", "-c", "mine");
        Path linked = repos.temp("sdlc-alone-linked").resolve("tree");
        git(repo, "worktree", "add", "-q", linked.toString(), "develop");
        Ctx.init(linked);
        said(() -> hook(linked, "session-start", start));
        check("ready branch: nor in a linked worktree", sdlc.core.Git.branch().equals("develop") && branches(repo) == 2);
        Ctx.init(repo);
        said(() -> hook(repo, "session-start", start));
        check("ready branch: nor on another branch", sdlc.core.Git.branch().equals("mine") && branches(repo) == 2);
        git(repo, "worktree", "remove", "--force", linked.toString());
        git(repo, "switch", "-q", "develop");
        git(repo, "branch", "-q", "-D", "mine");
        Config free = Ctx.cfg;
        Ctx.cfg = Config.parse(OFF + "git:\n  branchPattern: \"^(feat|fix)/[a-z-]+$\"\n");
        said(() -> hook(repo, "session-start", start));
        check("ready branch: where the team's rule refuses the neutral name, none is made", sdlc.core.Git.branch().equals("develop") && branches(repo) == 1);
        Ctx.cfg = free;
        Ctx.cfg = Config.parse(OFF + "git:\n  sessionBranch: false\n");
        said(() -> hook(repo, "session-start", start));
        check("ready branch: git.sessionBranch: false makes none", sdlc.core.Git.branch().equals("develop") && branches(repo) == 1);
        Ctx.cfg = free;
        said(() -> Hooks.run("session-start", "{}", HookFormat.of("codex"), null));
        check("ready branch: none for a program without a hook at the end of a session", sdlc.core.Git.branch().equals("develop") && branches(repo) == 1);
        unusedBranch(repo);
    }

    // A session that leaves nothing on its branch leaves no branch.
    private static void unusedBranch(Path repo) throws IOException {
        String start = ",\"source\":\"startup\"", end = ",\"reason\":\"other\"";
        said(() -> hook(repo, "session-start", start));
        for (String reason : List.of("clear", "resume")) said(() -> hook(repo, "session-end", ",\"reason\":\"" + reason + "\""));
        check("own branch: a session that goes on after clear or resume keeps it", branches(repo) == 2 && !sdlc.core.Git.branch().equals("develop"));
        said(() -> hook(repo, "session-end", end));
        check("own branch: the end of a session with nothing done goes back and deletes it", sdlc.core.Git.branch().equals("develop") && branches(repo) == 1);
        said(() -> hook(repo, "session-start", start));
        String made = sdlc.core.Git.branch();
        write(repo, "notes.txt", "a new file\n");
        said(() -> hook(repo, "session-end", end));
        check("own branch: with a change in the tree it stays", sdlc.core.Git.branch().equals(made));
        commit(repo, "Keep a note");
        said(() -> hook(repo, "session-end", end));
        check("own branch: with a commit of its own it stays", sdlc.core.Git.branch().equals(made) && branches(repo) == 2);
        git(repo, "switch", "-q", "develop");
        git(repo, "branch", "-q", "empty-of-mine");
        git(repo, "switch", "-q", "-c", "work/2026-01-02-0a1b");
        git(repo, "config", "branch.work/2026-01-02-0a1b.sdlcfrom", "develop");
        git(repo, "switch", "-q", "develop");
        said(() -> hook(repo, "session-start", start));
        String next = sdlc.core.Git.branch();
        check("own branch: a later start deletes an empty one the kit left, and no other: " + branches(repo), !branchThere(repo, "work/2026-01-02-0a1b") && branchThere(repo, made)
                && branchThere(repo, "empty-of-mine") && branches(repo) == 4);
        said(() -> hook(repo, "session-end", end));
        said(() -> hook(repo, "session-start", start));
        git(repo, "branch", "-m", "feature/named");
        said(() -> hook(repo, "session-end", end));
        check("own branch: one that a person renamed is theirs and stays: " + sdlc.core.Git.branch(), sdlc.core.Git.branch().equals("feature/named"));
        git(repo, "switch", "-q", "develop");
        said(() -> hook(repo, "session-start", start));
        said(() -> hook(repo, "session-end", end));
        check("own branch: at a later start too", branchThere(repo, "feature/named") && branches(repo) == 4);
        git(repo, "branch", "-q", "-D", "feature/named");
        Path linked = repo.resolveSibling(repo.getFileName() + "-tree");
        git(repo, "branch", "-q", "work/2026-01-02-0c2d", "develop");
        git(repo, "config", "branch.work/2026-01-02-0c2d.sdlcfrom", "develop");
        git(repo, "worktree", "add", "-q", linked.toString(), "work/2026-01-02-0c2d");
        said(() -> hook(repo, "session-start", start));
        check("own branch: one that another worktree has checked out stays", branchThere(repo, "work/2026-01-02-0c2d") && !next.equals("develop"));
        said(() -> hook(repo, "session-end", end));
        git(repo, "worktree", "remove", "--force", linked.toString());

        said(() -> hook(repo, "session-start", start));
        String waits = sdlc.core.Git.branch();
        git(repo, "worktree", "add", "-q", linked.toString(), "develop");
        write(linked, "kept.txt", "the team's\n");
        commit(linked, "Add a file");
        git(repo, "worktree", "remove", "--force", linked.toString());
        write(repo, ".git/info/exclude", "kept.txt\n");
        write(repo, "kept.txt", "a person's own\n");
        said(() -> hook(repo, "session-end", end));
        check("own branch: an ignored file that going back would overwrite keeps the session where it is: " + sdlc.core.Git.branch(),
                sdlc.core.Git.branch().equals(waits) && Files.readString(repo.resolve("kept.txt")).equals("a person's own\n"));
        Files.delete(repo.resolve("kept.txt"));
        said(() -> hook(repo, "session-end", end));
        check("own branch: without it the session goes back", sdlc.core.Git.branch().equals("develop") && !branchThere(repo, waits));
        git(repo, "reset", "-q", "--hard", "HEAD~1");
        write(repo, ".git/info/exclude", "");
        for (String left : List.of("work/2026-01-02-0c2d", "empty-of-mine", made)) git(repo, "branch", "-q", "-D", left);
    }

    private static boolean branchThere(Path repo, String name) {
        return sdlc.util.Proc.run(repo, "git", "rev-parse", "-q", "--verify", "refs/heads/" + name).ok();
    }

    private static long branches(Path repo) throws IOException {
        return sdlc.util.Proc.run(repo, "git", "branch", "--list", "--format=%(refname:short)").out().lines().filter(b -> !b.startsWith("(")).count();
    }

    private static void settings() {
        Config off = Config.parse(OFF), own = Config.parse(OFF + "git:\n  commitPattern: \"^[a-z]+: .+\"\n"), odd = Config.parse("workflow:\n  enabled: flase\n");
        check("no workflow: branch names and commit subjects are free, and nothing of Jira or Confluence is missing " + off.problems(),
                !off.workflow() && !off.codeNeedsTask() && off.str("git.branchPattern").equals(".*") && off.str("git.commitPattern").equals(".*") && off.problems().isEmpty());
        check("no workflow: the team's own commit rule stays", own.str("git.commitPattern").equals("^[a-z]+: .+") && own.str("git.branchPattern").equals(".*"));
        check("no workflow: org.yml can switch it off, and sdlc.yml on again", !Config.parseLayers("workflow:\n  enabled: false\n", "stack: node\n").workflow()
                && Config.parseLayers("workflow:\n  enabled: false\n", "workflow:\n  enabled: true\n").str("git.commitPattern").contains("[A-Z]"));
        check("workflow.enabled: a value nobody can read keeps the workflow on and is named", odd.workflow() && odd.codeNeedsTask() && odd.problems().stream().anyMatch(p -> p.startsWith("workflow must be written as two lines")));
        for (String wrong : List.of("workflow: false\n", "workflow.enabled: false\n", "workflow:\n  enable: false\n", "workflow:\n  Enabled: false\n", "workflow:\n  enabled:\n", "workflow:\n  enabled: \"\"\n", "workflow:\n  enabled: [false]\n")) {
            Config c = Config.parse(wrong);
            check("workflow.enabled written another way keeps the workflow on, and config check says so: " + wrong.strip().replaceAll("\\s+", " "),
                    c.workflow() && c.problems().stream().anyMatch(p -> p.startsWith("workflow must be written as two lines") && p.endsWith("the workflow is on")));
        }
        for (String no : List.of("False", "no", "off", "\"false\"")) check("workflow.enabled: " + no + " switches it off", Config.parse("workflow:\n  enabled: " + no + "\n").problems().isEmpty());
        check("no workflow: guard.requireTaskForCodeEdits: true asks for no task, as there are none", !Config.parse(OFF + "guard:\n  requireTaskForCodeEdits: true\n").codeNeedsTask());
        check("no workflow: a broken branch or commit rule is still named", Config.parse(OFF + "git:\n  branchPattern: \"(\"\n  commitPattern: \"(\"\n").problems().size() == 2
                && Config.parse(OFF + "git:\n  branchPattern: \"(\"\n").ownBranch("").contains("until a person corrects it"));
        check("no workflow: lanes, which need an LLD, are named", Config.parse(OFF + "lanes:\n  enabled: true\n").problems().stream().anyMatch(p -> p.startsWith("lanes.enabled needs the workflow")));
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
        for (String program : List.of("bun", "deno run")) check("no workflow: a new test runs with " + program, shell(program + " test/label.test.js").kind() == Decision.Kind.ALLOW);
        Config node = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: java-maven\nworkflow:\n  enabled: false\n");
        check("no workflow: a new test runs with java, and a new class of the main code asks", shell("java -cp target/classes src/test/java/a/LabelTest.java").kind() == Decision.Kind.ALLOW
                && shell("java -cp target/classes src/main/java/a/Label.java").kind() == Decision.Kind.ASK);
        Ctx.cfg = node;
        for (String free : List.of("node test/label.test.js", "node --test test/label.test.js", "node src/label.js", "sh tools/print.sh")) {
            Decision d = shell(free);
            check("no workflow: runs without a question: " + free + ": " + d.reason(), d.kind() == Decision.Kind.ALLOW);
        }
        for (String asks : List.of("node src/fresh.js", "sh test/seed.sh", "sh test/label.test.js", "perl test/label.test.js", "source test/label.test.js", "node .sdlc/x.test.js", "node ../test/label.test.js")) {
            check("no workflow: a script nobody has reviewed still asks: " + asks, shell(asks).kind() == Decision.Kind.ASK);
        }
        if (TestRepo.linksMade(repo, "a test file that is a link")) {
            TestRepo.link(repo, "test/link.test.js", "../src/fresh.js");
            check("no workflow: a new test file that is a link asks", shell("node test/link.test.js").kind() == Decision.Kind.ASK);
            Files.delete(repo.resolve("test/link.test.js"));
            TestRepo.link(repo, "test/drafts", "../.sdlc/PAY-1");
            write(repo, ".sdlc/PAY-1/d.test.js", "\n");
            check("no workflow: a new test behind a folder that is a link asks", shell("node test/drafts/d.test.js").kind() == Decision.Kind.ASK);
            Files.delete(repo.resolve("test/drafts"));
        }
        write(repo, "tools/print.sh", "echo changed\n");
        check("no workflow: a changed script outside the code asks, with no word of a task", shell("sh tools/print.sh").kind() == Decision.Kind.ASK && !shell("sh tools/print.sh").reason().contains("task"));
        write(repo, "tools/print.sh", "echo print\n");
        Files.delete(repo.resolve("test/seed.sh"));
        Files.delete(repo.resolve("src/fresh.js"));
    }

    // Between single quotes the shell runs no `...`: one plain word there is no command where every command of the line only keeps text.
    private static void quotedWords(Path repo) {
        List<String> kept = List.of("sed -i 's/`src/files`/x/' src/label.js", "grep -n '`src/files`' src/label.js | head -3", "git commit -m 'Say what `src/files` is' && git status", "echo '- `src/files`: one file for each reader' && npm test");
        for (String line : kept) check("no workflow: a plain word in backticks between single quotes is no command: " + line + ": " + bash(line).reason(), bash(line).kind() == Decision.Kind.ALLOW);
        for (String line : List.of("echo \"`src/files`\"", "echo '`src/files`' \"`src/files`\"", "echo '`src/files`'`src/files`", "echo '`src/files`' | sh", "echo '`src/files`' | crontab -", "echo '`src/files`' | parallel", ". <(echo '`src/files`')",
                "eval 'echo `src/files`'", "bash -c 'echo `src/files`'", "trap '`src/files`' EXIT", "printf -v PROMPT_COMMAND '`src/files`'", "sed '1e `src/files`' src/label.js", "sed 's|a|`src/files`|e' src/label.js", "git grep -O'`src/files`' x",
                "A='`src/files`' sed -n 1p src/label.js", "echo '`src/files`'\n`src/files`", "echo '`src/files --all`'", "awk '`src/files`' src/label.js", "alias g='echo `src/files`'; g '`src/files`'")) {
            check("no workflow: a word in backticks that may run, or that is more than one word, still asks: " + line, bash(line).kind() == Decision.Kind.ASK);
        }
        Config off = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: node\nguard:\n  requireTaskForCodeEdits: false\n");
        for (String line : kept) check("with the workflow a word in backticks between single quotes still asks: " + line, bash(line).kind() != Decision.Kind.ALLOW);
        Ctx.cfg = off;
    }

    private static Decision bash(String command) {
        return Gates.guard(null).shell.check(command, true);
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
        for (String step : List.of("java .agent/Sdlc.java ci failures", "java .agent/Sdlc.java ci wait", "git push origin HEAD")) {
            check("no workflow: a step of /fix-ci runs without a question: " + step + ": " + shell(step).reason(), shell(step).kind() == Decision.Kind.ALLOW);
        }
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
        String text = said(() -> hook(repo, "session-start", ""));
        check("no workflow: the first words of a session ask for no task and no approval: " + text, text.contains("works without the kit's workflow")
                && text.contains("your commit runs the build and says the result") && !text.contains("blocked") && !text.contains("PAY-1") && !text.contains("Humans approve") && !text.contains("task scope"));
    }

    // The end of a session asks for the project's own tests on the code as it is, or for verify. With the workflow only verify counts.
    private static void ends(Path repo) throws IOException {
        Files.deleteIfExists(repo.resolve(".sdlc/verify.json"));
        write(repo, "src/label.js", "exports.label = () => 2;\n");
        check("no workflow: a session does not end on code whose tests did not run, and hears which ones to run", stops(repo).contains("since its tests last ran. Run `java .agent/Sdlc.java verify` now"));
        for (String no : List.of("git commit -m 'npm test passes'", "echo npm test", "cat > src/x.md <<'EOF'\nnpm test\nEOF", "npm install", "node --test test/label.test.js", "npx vitest run test/label.test.js", "mvn -q -Dtest=LabelTest test", "npm test -- -t 'one label'")) {
            ran(repo, no, "");
            check("no workflow: this runs no tests, or a part of them only, so the session does not end: " + no, stops(repo).contains("\"block\""));
        }
        ran(repo, "npm test", ",\"tool_response\":{\"interrupted\":true}");
        ran(repo, "npm test", ",\"tool_response\":{\"exit_code\":1}");
        hook(repo, "post-tool-use", ",\"tool_name\":\"Bash\",\"tool_input\":{\"command\":\"npm test\",\"run_in_background\":true}");
        check("no workflow: tests that were stopped, failed or run in the background do not count", stops(repo).contains("\"block\""));
        ran(repo, "npm test 2>&1 | tail -5", ",\"tool_response\":{\"interrupted\":false}");
        check("no workflow: a session ends after the project's own tests: " + stops(repo), stops(repo).isEmpty());
        write(repo, "docs/agent/lessons.md", "- src: labels are plain\n");
        check("no workflow: a line in the lessons after the tests asks for nothing", stops(repo).isEmpty());
        check("no workflow: a pull request still needs verify after the project's own tests", shell(CREATE).denied() && Verify.last().isEmpty());
        verifies(repo);
        Config off = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: node\n" + BUILD);
        ran(repo, "npm test", "");
        check("with the workflow the project's own tests do not end a session", stops(repo).contains("The code changed since the last passing build. Run `java .agent/Sdlc.java verify` now"));
        Ctx.cfg = off;
        write(repo, "src/label.js", "exports.label = () => 3;\n");
        check("no workflow: code changed after the tests asks again", stops(repo).contains("\"block\""));
        for (String all : List.of("npm run test", "timeout 60 npm test", "CI=1 pnpm test", "node --test", "node --test test/*.test.js", "npx vitest run", "./mvnw -q verify", "cd web && gradle test", "exit 0")) {
            check("no workflow: this runs the project's tests: " + all, Verify.isTest(all));
        }
        String edited = said(() -> hook(repo, "post-tool-use", ",\"tool_name\":\"Edit\",\"tool_input\":{\"file_path\":\"src/label.js\"}"));
        check("no workflow: an edit of main code brings no note: " + edited, edited.isEmpty());
        Ctx.cfg = Config.parse("stack: node\nverify:\n  ignore: []\n");
        check("with the workflow the note after an edit of main code stays", said(() -> hook(repo, "post-tool-use", ",\"tool_name\":\"Edit\",\"tool_input\":{\"file_path\":\"src/label.js\"}")).contains("You changed main code (src/label.js)."));
        Ctx.cfg = off;
        git(repo, "checkout", "-q", "--", "src/label.js");
        Files.delete(repo.resolve("docs/agent/lessons.md"));
    }

    // A pass of verify counts as a run of the tests, for the code it read; a failure takes back what was noted of that code.
    private static void verifies(Path repo) throws IOException {
        write(repo, "src/label.js", "exports.label = () => 5;\n");
        check("no workflow: verify passes", said(() -> Verify.run()).contains("VERIFY PASSED"));
        write(repo, "docs/agent/lessons.md", "- src: labels are plain\n- src: and short\n");
        check("no workflow: a session ends after verify and a line in the lessons: " + stops(repo), stops(repo).isEmpty());
        write(repo, "src/label.js", "exports.label = () => 6;\n");
        check("no workflow: code changed after verify asks again", stops(repo).contains("\"block\""));
        Config off = Ctx.cfg;
        ran(repo, "npm test", "");
        Ctx.cfg = Config.parse(OFF + BUILD.replace("exit 0", "exit 1"));
        check("no workflow: verify fails", said(() -> Verify.run()).contains("VERIFY FAILED"));
        Ctx.cfg = off;
        write(repo, "docs/agent/lessons.md", "- src: labels are plain\n");
        check("no workflow: a session does not end where verify failed on the code after the tests ran: " + stops(repo), stops(repo).contains("\"block\""));
        Files.delete(repo.resolve(".sdlc/verify.json"));
        Files.delete(repo.resolve(".sdlc/verify-failed.json"));
    }

    private static void ran(Path repo, String command, String more) throws IOException {
        said(() -> hook(repo, "post-tool-use", ",\"tool_name\":\"Bash\",\"tool_input\":{\"command\":" + sdlc.util.Json.quote(command) + "}" + more));
    }

    // Each question of the Stop hook counts; the counts are cleared, so that every one is the first.
    private static String stops(Path repo) throws IOException {
        Files.deleteIfExists(repo.resolve(".sdlc/stop-blocks.json"));
        return said(() -> hook(repo, "stop", ""));
    }

    private static int hook(Path repo, String name, String more) {
        return Hooks.run(name, "{\"cwd\":" + sdlc.util.Json.quote(repo.toString()) + more + "}", HookFormat.of("claude"), null);
    }

    // What a person or an agent reads from the tool's own commands: no way that leads to Jira, a story or a task.
    private static void commands(Path repo) throws IOException {
        String after = said(() -> hook(repo, "post-tool-use", ",\"tool_name\":\"Bash\",\"tool_input\":{\"command\":\"gh pr create --title x\"}"));
        check("no workflow: after gh pr create the note speaks of the pull request only: " + after, after.contains("No open pull request was found for this branch. Read the output") && !after.contains("Jira") && !after.contains("STORY"));
        var open = Hooks.prNote(Map.of("number", "7", "state", "OPEN"));
        check("no workflow: an open pull request is named, and the next step is its CI: " + open, open.equals("Pull request #7 is open. Now wait for CI: java .agent/Sdlc.java ci wait"));
        String red = said(() -> Ci.digest(null, new Ci.Pr("7", ""), List.of(new Ci.Check("build", "fail", "", "compile error")), false));
        check("no workflow: a failed CI result asks for no review: " + red, red.contains("RESULT: FAILED - fix the causes above (never the checks), then push."));
        Fakes.Recorder told = new Fakes.Recorder();
        var none = new sdlc.workflow.Workflow(null, null, told);
        int start = none.tasks.start("PAY-2"), list = none.tasks.list("PAY-1");
        check("no workflow: tasks create is refused, and task finish ends, with the same words", none.tasks.create("PAY-1") != 0 && none.tasks.finish() == 0 && told.err.remove(1).equals(told.err.get(0)) && told.out.remove(1).equals(told.out.get(0)));
        check("no workflow: task start is refused and tasks list ends, both with the way to work", start != 0 && list == 0 && told.err.size() == 1 && told.out.size() == 1
                && told.err.get(0).contains("works without tasks") && told.out.get(0).contains("works without tasks"));
        String status = said(Status::run);
        check("no workflow: status names what a pull request still needs: " + status, status.contains("Pull request: not ready\n  - ") && status.contains("without test changes") && !status.contains("Story"));
        git(repo, "reset", "-q", "--hard", "origin/develop");
        quietly(Verify::run);
        check("no workflow: status says when a pull request can be opened", said(Status::run).contains("Pull request: READY"));
        String config = said(Setup::configCheck);
        check("config check says that the workflow is off, and nothing of its gates: " + config, config.contains("\nWorkflow: off (workflow.enabled: false)") && !config.contains("Gates:") && config.contains("Configuration OK."));
        String doctor = said(() -> Setup.doctor(null, null));
        check("no workflow: doctor looks at no Jira, Confluence or project profile: " + doctor, doctor.contains("not needed (workflow.enabled: false)") && !doctor.contains("FAIL  Jira") && !doctor.contains("FAIL  Confluence")
                && !doctor.contains("FAIL  project profile"));
        Config own = Ctx.cfg;
        Ctx.cfg = Config.parse(OFF + BUILD + "ci:\n  jenkins: {url: \"https://jenkins.yourcompany.com\"}\n  sonar: {url: \"https://sonar.yourcompany.com\", projectKey: x}\n");
        String example = said(() -> Setup.doctor(null, null));
        Ctx.cfg = own;
        check("doctor does not look at the Jenkins and the SonarQube of the shipped example: " + example, !example.contains("SonarQube") && !example.contains("Jenkins"));
        git(repo, "switch", "-q", "develop");
        String hint = said(() -> GitHooks.run("pre-commit", new String[0], ""));
        check("no workflow: the pre-commit hook on a protected branch names a branch without a key: " + hint, hint.contains("protected branch 'develop'") && hint.contains("git switch -c feature/short-name") && !hint.contains("KEY"));
        git(repo, "switch", "-q", "one-label");
        Config saved = Ctx.cfg;
        Ctx.cfg = Config.parse("stack: node\n");
        check("config check says that the workflow is on", said(Setup::configCheck).contains("\nWorkflow: on\nGates: "));
        Ctx.cfg = saved;
    }

    // A pull request that switches the workflow off is judged by the base branch, where it is on.
    private static void judgedByBase(Path repo) throws IOException {
        git(repo, "switch", "-q", "develop");
        write(repo, ".agent/sdlc.yml", "stack: node\n" + BUILD);
        commit(repo, "Switch the workflow on");
        git(repo, "push", "-q", "origin", "develop");
        git(repo, "fetch", "-q", "origin");
        git(repo, "switch", "-q", "-c", "loose");
        write(repo, ".agent/sdlc.yml", OFF + BUILD);
        commit(repo, "Switch the workflow off");
        Ctx.init(repo);
        var env = Trusted.env;
        try {
            Trusted.env = name -> name.equals("CI") ? "true" : name.equals("GITHUB_BASE_REF") ? "develop" : "";
            List<String> fails = Checks.prPolicy("No key", true).fails();
            check("a pull request that switches the workflow off is judged with it on: " + fails, fails.stream().anyMatch(f -> f.contains("does not match the naming rule")) && fails.stream().anyMatch(f -> f.contains("names no Jira issue"))
                    && fails.stream().anyMatch(f -> f.contains("commit subjects do not follow")));
        } finally {
            Trusted.env = env;
        }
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
