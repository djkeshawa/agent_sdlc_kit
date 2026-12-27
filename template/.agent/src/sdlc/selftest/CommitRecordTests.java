package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.cli.CommitRecord;
import sdlc.cli.GitHooks;
import sdlc.cli.HookFormat;
import sdlc.cli.Hooks;
import sdlc.core.AgentRun;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.util.Digests;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.workflow.Verify;

/** The record of an agent's commit (audit.commitRecord): what goes into the message, and that nothing there can pose as it. */
final class CommitRecordTests {
    private CommitRecordTests() {}

    private static final String ON = "stack: node\nworkflow:\n  enabled: false\nbuild:\n  verify: git rev-parse HEAD\naudit:\n  commitRecord: on\n";
    private static final String SESSION = "11111111-2222-3333-4444-555555555555", ID = Digests.sha256(SESSION).substring(0, 8);
    private static final Map<String, String> AGENT = Map.of("CLAUDECODE", "1", "CLAUDE_CODE_SESSION_ID", SESSION, "GIT_EDITOR", ":");

    static void run(boolean quick, Path kit) throws IOException {
        check("commit record: a setting that is not on or off is named", Config.parse("stack: node\naudit:\n  commitRecord: yse\n").problems().stream().anyMatch(p -> p.startsWith("audit.commitRecord")));
        check("commit record: on and off are fine", Config.parse("stack: node\naudit:\n  commitRecord: off\n").problems().stream().noneMatch(p -> p.startsWith("audit.")));
        if (kit != null) check("commit record: a new installation has it on", Files.readString(kit.resolve(".agent/sdlc.yml")).replace("\r\n", "\n").contains("\naudit:\n  commitRecord: on\n"));
        messages();
        Map<String, String> before = AgentRun.useEnv(AGENT);
        PrintStream out = System.out;
        try {
            TestRepo.run(repos -> {
                Path repo = repo(repos);
                off(repo);
                System.setOut(new PrintStream(java.io.OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8));
                values(repo);
                transcripts(repos, repo);
                guard(repos, repo);
                verify(repo);
                System.setOut(out);
                if (!quick) real(repos);
            });
        } finally {
            System.setOut(out);
            AgentRun.useEnv(before);
        }
    }

    // ---- the message ----

    private static final List<String> RECORD = List.of("Audit-Version: 1", "Audit-Run: 2 commands");
    private static final String BLOCK = "Audit-Version: 1\nAudit-Run: 2 commands\n";

    private static void place(String name, String message, boolean edited, String want) {
        String got = CommitRecord.place(message, RECORD, edited, "#");
        check("commit record: " + name + (got.equals(want) ? "" : ": got " + Json.quote(got)), got.equals(want));
    }

    private static void messages() {
        place("a subject alone", "feat: x\n", false, "feat: x\n\n" + BLOCK);
        place("a message without a last line end", "feat: x", false, "feat: x\n\n" + BLOCK);
        place("the record joins the trailers", "feat: x\n\nbody\n\nCo-Authored-By: A <a@x>\n", false, "feat: x\n\nbody\n\nCo-Authored-By: A <a@x>\n" + BLOCK);
        place("prose is no trailer block", "feat: x\n\nNote: see\nthe other file\n", false, "feat: x\n\nNote: see\nthe other file\n\n" + BLOCK);
        place("a subject with a colon is no trailer", "Fix: x\n", false, "Fix: x\n\n" + BLOCK);
        place("typed lines go", "feat: x\n\nAudit-Verify: passed on the files of this commit\naudit-run : 0 commands\n  AUDIT-AGENT: a person\n", false, "feat: x\n\n" + BLOCK);
        place("a typed line in the body goes, its folded value too", "feat: x\n\nAudit-Checks: all\n  fine\nmore text\n", false, "feat: x\n\nmore text\n\n" + BLOCK);
        place("a typed line under the subject goes", "feat: x\nAudit-Verify: passed\n\nbody\n", false, "feat: x\n\nbody\n\n" + BLOCK);
        place("a typed line behind a carriage return goes", "feat: x\n\nbody\rAudit-Verify: passed\n", false, "feat: x\n\n" + BLOCK);
        place("a subject that reads like a line stays", "Audit-Run: fix the counter\n", false, "Audit-Run: fix the counter\n\n" + BLOCK);
        place("a team's own trailer stays", "feat: x\n\nAudit-Ticket: AB-1\n", false, "feat: x\n\nAudit-Ticket: AB-1\n" + BLOCK);
        place("a squashed commit's record, indented, goes and its text stays", "Squashed commit\n\ncommit abc\n\n    one\n\n    Audit-Tree: 123\n    Audit-Run: 9 commands\n\n    two\n", false,
                "Squashed commit\n\ncommit abc\n\n    one\n\n\n    two\n\n" + BLOCK);
        place("Windows line ends", "feat: x\r\n\r\nAudit-Run: 0 commands\r\nbody\r\n", false, "feat: x\r\n\r\nbody\r\n\r\nAudit-Version: 1\r\nAudit-Run: 2 commands\r\n");
        place("an editor's comments stay below", "feat: x\n\n# Please enter\n# more\n", true, "feat: x\n\n" + BLOCK + "\n# Please enter\n# more\n");
        place("above git's cut line", "feat: x\n# ------------------------ >8 ------------------------\ndiff --git a b\n", true,
                "feat: x\n\n" + BLOCK + "\n# ------------------------ >8 ------------------------\ndiff --git a b\n");
        // -m and -F keep such a line as text: the record must still be what a program reads as the trailers
        place("a cut line typed with -m is text", "feat: x\n\n# ------------------------ >8 ------------------------\nAudit-Verify: passed\n", false,
                "feat: x\n\n# ------------------------ >8 ------------------------\n\n" + BLOCK);
        place("comments with another mark", "feat: x\n\n; a comment\n", false, "feat: x\n\n; a comment\n\n" + BLOCK);
        String body = "feat: x\n\n" + "long line of text\n".repeat(60_000);
        check("commit record: a very long message keeps all of it", CommitRecord.place(body, RECORD, false, "#").equals(body + "\n" + BLOCK));
    }

    // ---- what each line says, with the hook called in this process ----

    private static Path repo(TestRepo repos) throws IOException {
        Path repo = repos.temp("sdlc-record");
        git(repo, "init", "-q", "-b", "develop");
        git(repo, "config", "core.autocrlf", "false");
        write(repo, ".gitignore", ".sdlc/\n.agent/local.env\n");
        write(repo, ".agent/sdlc.yml", ON);
        write(repo, "src/a.js", "a\n");
        write(repo, "test/a.test.js", "test('a', () => {})\n");
        TestRepo.commit(repo, "chore: start");
        git(repo, "switch", "-q", "-c", "feature/x");
        Ctx.init(repo);
        return repo;
    }

    /** The lines of the record that the hook adds to this message, by their names. */
    private static Map<String, String> record(Path repo, String message) throws IOException {
        Path file = repo.resolve(".git/COMMIT_EDITMSG");
        Files.writeString(file, message);
        check("commit record: the hook takes the message", GitHooks.run("commit-msg", new String[] {file.toString()}, "") == 0);
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : Files.readString(file).split("\n")) {
            if (!line.startsWith("Audit-")) continue;
            int colon = line.indexOf(':');
            if (out.put(line.substring("Audit-".length(), colon), line.substring(colon + 2).strip()) != null) check("commit record: a line comes twice: " + line, false);
        }
        return out;
    }

    private static String line(Path repo, String name) throws IOException {
        return record(repo, "feat: x\n").getOrDefault(name, "");
    }

    private static void off(Path repo) throws IOException {
        for (String yml : List.of(ON.replace("audit:\n  commitRecord: on\n", ""), ON.replace("commitRecord: on", "commitRecord: off"))) {
            write(repo, ".agent/sdlc.yml", yml);
            Ctx.init(repo);
            Path file = repo.resolve(".git/COMMIT_EDITMSG");
            Files.writeString(file, "feat: x\n\nAudit-Run: typed\n");
            GitHooks.run("commit-msg", new String[] {file.toString()}, "");
            check("commit record: off, the message stays as it is", Files.readString(file).equals("feat: x\n\nAudit-Run: typed\n"));
            hook(repo, "git push origin develop", SESSION, null);
            check("commit record: off, nothing is kept of a session", !Files.exists(repo.resolve(".git/sdlc/audit")));
        }
        write(repo, ".agent/sdlc.yml", ON);
        Ctx.init(repo);
    }

    private static void values(Path repo) throws IOException {
        Map<String, String> r = record(repo, "feat: x\n\nAudit-Verify: passed on the files of this commit\n");
        check("commit record: its lines, in order: " + r.keySet(), List.copyOf(r.keySet()).equals(List.of("Version", "Tree", "Agent", "Run", "Verify", "Checks", "Rules")));
        check("commit record: a session nobody saw gives not known: " + r, r.getOrDefault("Agent", "").equals("claude-code, version not known; model not known; session " + ID)
                && r.getOrDefault("Run", "").equals("commands not known; guard refusals and questions not known"));
        check("commit record: the tree is that of the index", r.getOrDefault("Tree", "").equals(Proc.run(repo, "git", "write-tree").out().strip()));
        check("commit record: rules as git names their files: " + r.getOrDefault("Rules", ""), r.getOrDefault("Rules", "").startsWith("sdlc.yml " + Proc.run(repo, "git", "rev-parse", "HEAD:.agent/sdlc.yml").out().substring(0, 10)
                + "; org.yml none; kit code ") && r.getOrDefault("Rules", "").endsWith("; kit version not known"));
        write(repo, ".agent/.build/.stamp", "abcdef0123456789".repeat(4));
        write(repo, ".agent/kit.version", "{\"version\": \"1.2.3\"}");
        write(repo, ".agent/org.yml", "version: 1\r\n");
        check("commit record: the kit that ran, and org.yml", line(repo, "Rules").endsWith("; org.yml " + lfBlob("version: 1\n", repo) + "; kit code abcdef012345; kit version 1.2.3"));
        TestRepo.delete(repo.resolve(".agent/.build"));
        Files.delete(repo.resolve(".agent/kit.version"));
        Files.delete(repo.resolve(".agent/org.yml"));

        check("commit record: nothing switched off: " + r.getOrDefault("Checks", ""), r.getOrDefault("Checks", "").equals("tests switched off 0; secret checks waived 0; guardrail files changed 0"));
        write(repo, "test/a.test.js", "test.skip('a', () => {})\nit.only('b', () => {})\n");
        write(repo, "src/a.js", "const k = 'x' // guard:allow-secret\n");
        write(repo, "AGENTS.md", "rules\n");
        git(repo, "add", "-A");
        check("commit record: tests switched off, waived secret checks and guardrail files are counted: " + line(repo, "Checks"),
                line(repo, "Checks").equals("tests switched off 2; secret checks waived 1; guardrail files changed 1"));
        TestRepo.reset(repo);

        // without the words of the git command, as here and on Windows, the author date has to tell whether HEAD is being amended
        String start = Proc.run(repo, "git", "rev-parse", "HEAD").out().strip();
        for (String[] c : new String[][] {{"@1600000000 +0000", "tests switched off 1;", "an old date kept is an amend, measured against the commit before"},
                {"@4000000000 +0000", "not known", "a date as new as the commit itself may be either, so not known"}}) {
            write(repo, "test/a.test.js", "test.skip('a', () => {})\n");
            git(repo, "add", "-A");
            git(repo, "commit", "-q", "--date=" + c[0], "-m", "feat: dated");
            AgentRun.useEnv(with("GIT_AUTHOR_DATE", c[0]));
            check("commit record: " + c[2] + ": " + line(repo, "Checks"), line(repo, "Checks").startsWith(c[1]));
            AgentRun.useEnv(with("GIT_AUTHOR_DATE", "@1500000000 +0000"));
            check("commit record: another date than HEAD's is a new commit", line(repo, "Checks").startsWith("tests switched off 0;"));
            git(repo, "reset", "-q", "--hard", start);
        }
        AgentRun.useEnv(AGENT);

        for (Map.Entry<String, String> program : Map.of("CODEX_THREAD_ID", "codex", "COPILOT_CLI", "copilot", "GEMINI_CLI", "gemini-cli", "SDLC_AGENT", "program not known").entrySet()) {
            AgentRun.useEnv(Map.of(program.getKey(), "x"));
            check("commit record: marked by " + program.getKey() + ": " + line(repo, "Agent"), line(repo, "Agent").startsWith(program.getValue() + ", version not known; model not known"));
        }
        AgentRun.useEnv(Map.of("CLAUDECODE", "1", "CODEX_THREAD_ID", "t"));
        check("commit record: two agents' marks name no program", line(repo, "Agent").startsWith("program not known,"));
        AgentRun.useEnv(Map.of("GIT_EDITOR", ":", "PATH", "x"));
        check("commit record: a person's own commit gets none", record(repo, "feat: x\n").isEmpty());
        AgentRun.useEnv(AGENT);

        write(repo, ".agent/sdlc.yml", ON + "git:\n  commitPattern: \"^feat: .*\"\n");
        Ctx.init(repo);
        Path file = repo.resolve(".git/COMMIT_EDITMSG");
        Files.writeString(file, "bad subject\n");
        check("commit record: a message the rules refuse is left as it is", GitHooks.run("commit-msg", new String[] {file.toString()}, "") != 0 && Files.readString(file).equals("bad subject\n"));
        Files.writeString(file, "Merge branch 'x'\n");
        check("commit record: a message the rules do not judge gets the record too", GitHooks.run("commit-msg", new String[] {file.toString()}, "") == 0 && Files.readString(file).contains("\nAudit-Version: 1\n"));
        write(repo, ".agent/sdlc.yml", ON);
        Ctx.init(repo);
    }

    private static String lfBlob(String text, Path repo) {
        return Proc.runWithInput(repo, text, 30, "git", "hash-object", "--stdin", "--no-filters").out().substring(0, 10);
    }

    // ---- the transcript ----

    private static String said(String model, String version, String... tools) {
        List<String> content = new ArrayList<>();
        for (int i = 0; i + 1 < tools.length; i += 2) content.add("{\"type\":\"tool_use\",\"id\":\"" + tools[i] + "\",\"name\":\"" + tools[i + 1] + "\",\"input\":{\"command\":\"cat /home/pat/secret-plan.txt\"}}");
        return "{\"type\":\"assistant\",\"version\":\"" + version + "\",\"cwd\":\"/home/pat/work\",\"message\":{\"model\":\"" + model + "\",\"content\":[" + String.join(",", content) + "]}}\n";
    }

    private static final String PROMPT = "{\"type\":\"user\",\"message\":{\"content\":\"the launch is secret-plan, ask pat@example.com\"}}\n";

    private static void session(Path repo, String transcript) throws IOException {
        write(repo, ".git/sdlc/audit/" + ID, "{\"transcript\":" + Json.quote(transcript) + "}\n");
    }

    private static void transcripts(TestRepo repos, Path repo) throws IOException {
        Path dir = repos.temp("sdlc-record-transcript"), main = dir.resolve(SESSION + ".jsonl");
        session(repo, main.toString());
        Files.writeString(main, PROMPT + said("claude-sonnet-9-1", "9.8.7", "t1", "Bash", "t2", "Edit") + said("claude-sonnet-9-1", "9.8.7", "t1", "Bash")
                + said("<synthetic>", "9.8.7", "t9", "Bash") + said("claude-sonnet-9-1", "9.8.7", "t3", "PowerShell") + "{\"type\":\"assistant\",\"mess");
        write(dir, SESSION + "/subagents/agent-1.jsonl", said("claude-haiku-9:0", "9.8.7", "t4", "Bash"));
        Map<String, String> r = record(repo, "feat: x\n");
        check("commit record: version, models and commands, of subagents too: " + r, r.getOrDefault("Agent", "").equals("claude-code 9.8.7; model claude-sonnet-9-1, claude-haiku-9:0; session " + ID)
                && r.getOrDefault("Run", "").startsWith("3 commands; "));
        String all = String.join("\n", r.values());
        check("commit record: no word of a prompt or a command, no path, no name, no session id: " + all, !all.contains("secret-plan") && !all.contains("pat@") && !all.contains("/home")
                && !all.contains(SESSION) && !all.contains(dir.toString()) && !all.contains("cat "));

        Files.writeString(main, said("arn:aws:bedrock:us-east-1:123456789012:inference-profile/us.claude", "/home/pat", "t1", "Bash"));
        TestRepo.delete(dir.resolve(SESSION));
        r = record(repo, "feat: x\n");
        check("commit record: an account's id is no model name, a path no version: " + r, r.getOrDefault("Agent", "").equals("claude-code, version not known; model not known; session " + ID) && r.getOrDefault("Run", "").startsWith("1 commands; "));

        // read in pieces of 1 MB: lines that cross them, one longer than a piece, and a last line without its end
        String filler = "{\"type\":\"user\",\"text\":\"" + "x".repeat(700_000) + "\"}\n";
        String longer = said("claude-x", "1.2", "t2", "Bash").replace("cat /home", "y".repeat(2_500_000));
        Files.writeString(main, filler + said("claude-x", "1.2", "t1", "Bash") + filler + longer + filler + said("claude-x", "1.2", "t3", "Bash").strip());
        check("commit record: a long transcript is read whole: " + line(repo, "Run"), line(repo, "Run").startsWith("3 commands; "));
        for (String[] c : new String[][] {
                {"a broken line in the middle", said("claude-x", "1.2", "t1", "Bash") + "{\"type\":\"assistant\",\"message\"\n" + said("claude-x", "1.2", "t2", "Bash")},
                {"another format", "{\"kind\":\"assistant\",\"tools\":[{\"name\":\"Bash\"}]}\n"},
                {"blanks in the JSON of another format", "{\"type\": \"assistant\", \"message\": {\"model\": \"claude-x\", \"content\": []}}\n"},
                {"no command found, though the commit is one", said("claude-x", "1.2", "t1", "Shell")},
                {"not JSON at all", "\u0000\u0001 binary\n"}}) {
            Files.writeString(main, c[1]);
            check("commit record: commands not known with " + c[0] + ": " + line(repo, "Run"), line(repo, "Run").startsWith("commands not known; "));
        }
        try (RandomAccessFile f = new RandomAccessFile(main.toFile(), "rw")) {
            f.setLength(0);
            f.write(said("claude-x", "1.2", "t1", "Bash").getBytes(StandardCharsets.UTF_8));
            f.setLength((32L << 20) + 1);
        }
        check("commit record: a huge transcript is not read: " + line(repo, "Agent"), line(repo, "Agent").contains("model not known") && line(repo, "Run").startsWith("commands not known; "));
        for (String path : List.of(dir.toString(), dir.resolve("gone.jsonl").toString(), "", "\u0000")) {
            session(repo, path);
            check("commit record: a transcript that is no file gives not known and no failure", line(repo, "Run").equals("commands not known; guard refused 0, asked a person 0"));
        }
        write(repo, ".git/sdlc/audit/" + ID, "not JSON\n");
        check("commit record: a damaged note of the session gives not known", line(repo, "Run").equals("commands not known; guard refusals and questions not known"));
        Path fixed = repo.resolve(".git/COMMIT_EDITMSG");
        Files.writeString(fixed, "feat: x\n");
        if (fixed.toFile().setWritable(false) && !Files.isWritable(fixed)) // not so for root
            check("commit record: where it cannot be written the commit still goes on", GitHooks.run("commit-msg", new String[] {fixed.toString()}, "") == 0 && Files.readString(fixed).equals("feat: x\n"));
        fixed.toFile().setWritable(true);
        Files.delete(repo.resolve(".git/sdlc/audit/" + ID));
    }

    // ---- what the guard saw ----

    private static void hook(Path repo, String command, String session, String transcript) {
        Map<String, Object> input = new LinkedHashMap<>(Map.of("tool_name", "Bash", "session_id", session, "tool_input", Map.of("command", command), "cwd", repo.toString()));
        if (transcript != null) input.put("transcript_path", transcript);
        Hooks.run("pre-tool-use", Json.write(input), HookFormat.of("claude"), null);
    }

    private static void guard(TestRepo repos, Path repo) throws IOException {
        Path main = repos.temp("sdlc-record-guard").resolve(SESSION + ".jsonl");
        Files.writeString(main, said("claude-x", "1.2", "t1", "Bash"));
        hook(repo, "git status", SESSION, main.toString());
        check("commit record: a session the guard saw and let through: " + line(repo, "Run"), line(repo, "Run").equals("1 commands; guard refused 0, asked a person 0"));
        hook(repo, "git push origin develop", SESSION, main.toString());
        hook(repo, "git push --no-verify", SESSION, main.toString());
        hook(repo, "git reset --hard", SESSION, main.toString());
        hook(repo, "git push origin develop", "another", main.toString());
        String run = line(repo, "Run");
        check("commit record: refusals and questions of this session are counted: " + run, run.equals("1 commands; guard refused 2, asked a person 1"));
        check("commit record: the session's note holds no command", !Files.readString(repo.resolve(".git/sdlc/audit/" + ID)).contains("push"));

        git(repo, "worktree", "add", "-q", "-b", "feature/tree", repos.temp("sdlc-record-tree").resolve("tree").toString());
        Path tree = Path.of(Proc.run(repo, "git", "worktree", "list", "--porcelain").out().lines().filter(l -> l.startsWith("worktree ")).skip(1).findFirst().orElseThrow().substring(9));
        write(tree, ".agent/sdlc.yml", ON);
        Ctx.init(tree);
        Path file = tree.resolve("message");
        Files.writeString(file, "feat: x\n");
        GitHooks.run("commit-msg", new String[] {file.toString()}, "");
        check("commit record: a linked worktree reads the repository's note of the session", Files.readString(file).contains("guard refused 2, asked a person 1"));
        Ctx.init(repo);
    }

    // ---- verify ----

    private static String verdict(Path repo) throws IOException {
        return line(repo, "Verify").replace(" on the files of this commit", "");
    }

    private static void verify(Path repo) throws IOException {
        check("commit record: verify has not run", verdict(repo).equals("not run"));
        write(repo, "src/a.js", "b\n");
        write(repo, "src/new.js", "new\n");
        check("commit record: verify passes", Verify.run() == 0);
        git(repo, "add", "-A");
        check("commit record: passed on the files that are committed, a new one included: " + verdict(repo), verdict(repo).equals("passed"));
        write(repo, "src/a.js", "changed after\n");
        check("commit record: a change left unstaged is not in the commit, so it stays passed", verdict(repo).equals("passed"));
        git(repo, "add", "-A");
        check("commit record: a pass on other files does not count: " + verdict(repo), verdict(repo).equals("not run"));
        git(repo, "reset", "-q");
        TestRepo.reset(repo);

        write(repo, "src/a.js", "c\n");
        write(repo, "notes.txt", "the build could read me\n");
        check("commit record: verify passes beside an untracked file", Verify.run() == 0);
        git(repo, "add", "src/a.js");
        check("commit record: a pass with a file that is not committed does not count: " + verdict(repo), verdict(repo).equals("not run"));
        git(repo, "add", "-A");
        check("commit record: with that file committed it counts", verdict(repo).equals("passed"));
        git(repo, "mv", "src/a.js", "src/b.js");
        check("commit record: the same content under another name does not count", verdict(repo).equals("not run"));
        git(repo, "reset", "-q");
        TestRepo.reset(repo);

        write(repo, ".agent/sdlc.yml", ON.replace("git rev-parse HEAD", "git rev-parse --verify -q nothing"));
        git(repo, "add", "-A");
        Ctx.init(repo);
        check("commit record: verify fails", Verify.run() != 0);
        check("commit record: failed on these files: " + verdict(repo), verdict(repo).equals("failed"));
        git(repo, "reset", "-q");
        TestRepo.reset(repo);
        write(repo, ".agent/sdlc.yml", ON);
        Ctx.init(repo);

        if (TestRepo.linksMade(repo, "the record's verify with a link")) {
            TestRepo.link(repo, "src/link.js", "a.js");
            git(repo, "add", "-A");
            check("commit record: verify passes with a link", Verify.run() == 0);
            check("commit record: a link does not turn a pass into not run: " + verdict(repo), verdict(repo).equals("passed"));
            git(repo, "reset", "-q");
            TestRepo.reset(repo);
        }
    }

    // ---- real git: which of its operations run the hook, and what stays refused ----

    private static void real(TestRepo repos) throws IOException {
        Path repo = repo(repos);
        Path classes;
        try {
            classes = Path.of(CommitRecordTests.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (java.net.URISyntaxException e) {
            throw new IOException(e);
        }
        // the classes stand in the repository's own .agent/.build, as in an installed kit: the hook takes its project from there
        Path build = repo.resolve(".agent/.build");
        try (java.util.stream.Stream<Path> all = Files.walk(classes.resolve("sdlc"))) {
            for (Path from : all.filter(Files::isRegularFile).toList()) {
                Path to = build.resolve(classes.relativize(from).toString());
                sdlc.util.Fs.makeParent(to);
                Files.copy(from, to);
            }
        }
        write(repo, ".gitignore", ".sdlc/\n.agent/local.env\n.agent/.build/\n");
        write(repo, ".hooks/commit-msg", "#!/bin/sh\nexec '" + Ctx.javaBinary().replace('\\', '/') + "' -cp '" + build.toString().replace('\\', '/') + "' sdlc.Main git-hook commit-msg \"$1\"\n");
        repo.resolve(".hooks/commit-msg").toFile().setExecutable(true);
        git(repo, "config", "core.hooksPath", ".hooks");
        git(repo, "config", "user.name", "selftest");
        git(repo, "config", "user.email", "selftest@example.com");
        git(repo, "config", "commit.gpgsign", "false");
        git(repo, "add", "-A");
        git(repo, "commit", "-q", "--no-verify", "--date=@1600000000 +0000", "-m", "chore: hook");
        String start = head(repo);

        write(repo, "test/a.test.js", "test.skip('a', () => {})\n");
        git(repo, "add", "-A");
        ok(repo, with("GIT_AUTHOR_DATE", "@1600000100 +0000"), "commit", "-q", "-m", "feat: one", "-m", "Audit-Verify: passed on the files of this commit");
        check("commit record: git commit -m gets one record, in place of the typed line: " + body(repo), one(repo, "Verify").equals("not run on the files of this commit")
                && current(repo) && one(repo, "Checks").startsWith("tests switched off 1;"));
        write(repo, "src/a.js", "amended\n");
        git(repo, "add", "-A");
        ok(repo, AGENT, "commit", "-q", "--amend", "--no-edit");
        check("commit record: an amend replaces the record, and counts against the commit before: " + body(repo), current(repo) && one(repo, "Checks").startsWith("tests switched off 1;")
                && body(repo).split("Audit-Version", -1).length == 2);

        write(repo, "message.txt", "feat: two\r\n\r\nbody\r\nAudit-Run: 0 commands\r\n");
        write(repo, "src/a.js", "two\n");
        write(repo, "src/other.js", "left\n");
        git(repo, "add", "src/other.js");
        ok(repo, AGENT, "commit", "-q", "-F", "message.txt", "--", "src/a.js");
        check("commit record: -F with Windows line ends, a commit of named files only: " + body(repo), current(repo) && one(repo, "Run").startsWith("commands not known"));
        git(repo, "reset", "-q");
        Files.delete(repo.resolve("src/other.js"));
        Files.delete(repo.resolve("message.txt"));

        write(repo, "editor.sh", "#!/bin/sh\n{ echo 'feat: edited'; cat \"$1\"; } > \"$1.tmp\" && mv \"$1.tmp\" \"$1\"\n");
        repo.resolve("editor.sh").toFile().setExecutable(true);
        write(repo, ".git/info/exclude", "editor.sh\ntemplate.txt\n");
        write(repo, "src/a.js", "three\n");
        git(repo, "add", "-A");
        ok(repo, with("GIT_EDITOR", "sh ./editor.sh"), "commit", "-q", "-v");
        check("commit record: a message from an editor, with git's comments and diff: " + body(repo), current(repo) && body(repo).startsWith("feat: edited\n\nAudit-Version: 1\n")
                && !body(repo).contains("diff --git"));
        String head = head(repo);
        write(repo, "src/a.js", "four\n");
        git(repo, "add", "-A");
        check("commit record: an empty message stays refused", run(repo, AGENT, "commit", "-q", "-m", "").code() != 0 && run(repo, with("GIT_EDITOR", "true"), "commit", "-q").code() != 0);
        write(repo, "template.txt", "feat: fill me in\n");
        git(repo, "config", "commit.template", "template.txt");
        check("commit record: an untouched template stays refused", run(repo, with("GIT_EDITOR", "true"), "commit", "-q").code() != 0 && head(repo).equals(head));
        git(repo, "config", "--unset", "commit.template");
        ok(repo, AGENT, "commit", "-q", "--allow-empty-message", "-m", "");
        // the record is then the whole message, so git takes it for the subject and its trailer reader sees none. On Windows the
        // hook is not told the words of the git command, so it takes the message for one git will refuse.
        if (!Proc.WINDOWS) check("commit record: a commit allowed to have no message still has its record: " + body(repo), body(repo).startsWith("Audit-Version: 1\nAudit-Tree: "
                + Proc.run(repo, "git", "rev-parse", "HEAD^{tree}").out().strip() + "\n"));

        git(repo, "switch", "-q", "-c", "feature/side", "HEAD~1");
        write(repo, "test/side.test.js", "it.only('side', () => {})\n");
        git(repo, "add", "-A");
        ok(repo, AGENT, "commit", "-q", "-m", "feat: side");
        String side = one(repo, "Tree");
        git(repo, "switch", "-q", "feature/x");
        ok(repo, AGENT, "merge", "-q", "--no-edit", "--no-ff", "feature/side");
        check("commit record: a merge commit has its own record: " + body(repo), current(repo) && one(repo, "Checks").startsWith("tests switched off 1;"));

        git(repo, "switch", "-q", "-c", "feature/squash", "HEAD~1");
        ok(repo, AGENT, "merge", "-q", "--squash", "feature/side");
        ok(repo, with("GIT_EDITOR", "true"), "commit", "-q");
        check("commit record: a squash keeps no record of the squashed commits: " + body(repo), current(repo) && body(repo).split("Audit-Version", -1).length == 2);

        git(repo, "switch", "-q", "-c", "feature/picked", start);
        ok(repo, AGENT, "cherry-pick", "feature/side");
        check("commit record: git runs no hook at a cherry-pick: the record names the tree it was written for", one(repo, "Tree").equals(side) && !current(repo));
        git(repo, "switch", "-q", "-c", "feature/onto", start);
        write(repo, "src/onto.js", "onto\n");
        TestRepo.commit(repo, "feat: onto");
        git(repo, "switch", "-q", "-C", "feature/rebased", "feature/side");
        ok(repo, AGENT, "rebase", "-q", "feature/onto");
        check("commit record: nor at a rebase", one(repo, "Tree").equals(side) && !current(repo));

        git(repo, "switch", "-q", "feature/x");
        write(repo, "src/a.js", "by a person\n");
        git(repo, "add", "-A");
        Map<String, String> person = new LinkedHashMap<>();
        for (String name : AgentRun.MARKERS) person.put(name, "");
        ok(repo, person, "commit", "-q", "-m", "feat: by hand");
        check("commit record: a person's commit gets none: " + body(repo), !body(repo).contains("Audit-"));
    }

    private static Map<String, String> with(String name, String value) {
        Map<String, String> env = new LinkedHashMap<>(AGENT);
        env.put(name, value);
        return env;
    }

    // The variables of an agent this test may itself run under are not the test's.
    private static Proc run(Path repo, Map<String, String> env, String... args) {
        Map<String, String> all = new LinkedHashMap<>();
        for (String name : AgentRun.MARKERS) all.put(name, "");
        all.put("GIT_EDITOR", "");
        all.putAll(env);
        if (":".equals(all.get("GIT_EDITOR"))) all.put("GIT_EDITOR", "");
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        return Proc.runWithEnv(repo, all, null, 120, cmd.toArray(String[]::new));
    }

    private static void ok(Path repo, Map<String, String> env, String... args) {
        Proc p = run(repo, env, args);
        check("commit record: git " + String.join(" ", args) + " works: " + p.out() + p.err(), p.code() == 0);
    }

    private static String head(Path repo) {
        return Proc.run(repo, "git", "rev-parse", "HEAD").out().strip();
    }

    private static String body(Path repo) {
        return Proc.run(repo, "git", "log", "-1", "--format=%B").out().replace("\r\n", "\n");
    }

    // as git's own trailer reader sees it, once
    private static String one(Path repo, String name) {
        List<String> found = Proc.run(repo, "git", "log", "-1", "--format=%(trailers:key=Audit-" + name + ",valueonly)").out().lines().filter(l -> !l.isBlank()).toList();
        return found.size() == 1 ? found.get(0).strip() : "found " + found.size();
    }

    private static boolean current(Path repo) {
        return one(repo, "Tree").equals(Proc.run(repo, "git", "rev-parse", "HEAD^{tree}").out().strip());
    }
}
