package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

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

    // a build that prints nothing, for what a build prints goes past the streams this test keeps to itself, and that writes
    // nothing: git update-index --refresh fails when the index is locked and any file in it is due to be read again
    private static final String ON = "stack: node\nworkflow:\n  enabled: false\nbuild:\n  verify: git check-ref-format a/b\n  verifyWindows: git check-ref-format a/b\naudit:\n  commitRecord: on\n";
    private static final String SESSION = "11111111-2222-3333-4444-555555555555", ID = Digests.sha256(SESSION).substring(0, 8);
    private static final Map<String, String> AGENT = Map.of("CLAUDECODE", "1", "CLAUDE_CODE_SESSION_ID", SESSION, "GIT_EDITOR", ":");
    private static boolean pipes, stops, submodules;
    private static final String NOTHING = "sh -c :"; // an editor that writes nothing, also where no `true` is on the PATH

    static void run(boolean quick, Path kit) throws IOException {
        check("commit record: a setting that is not on or off is named", Config.parse("stack: node\naudit:\n  commitRecord: yse\n").problems().stream().anyMatch(p -> p.startsWith("audit.commitRecord")));
        check("commit record: on and off are fine", Config.parse("stack: node\naudit:\n  commitRecord: off\n").problems().stream().noneMatch(p -> p.startsWith("audit.")));
        if (kit != null) check("commit record: a new installation has it on", Files.readString(kit.resolve(".agent/sdlc.yml")).replace("\r\n", "\n").contains("\naudit:\n  commitRecord: on\n"));
        messages();
        Map<String, String> before = AgentRun.useEnv(AGENT);
        PrintStream out = System.out, err = System.err;
        try (PrintStream quiet = new PrintStream(java.io.OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8)) {
            TestRepo.run(repos -> {
                Path repo = repo(repos);
                // said before the streams are kept from the screen
                pipes = !Proc.WINDOWS && programs(repo, "mkfifo", "cat");
                stops = !quick && !Proc.WINDOWS && programs(repo, "sleep", "cat");
                // git-submodule is a shell script; Git for Windows brings what it needs
                submodules = Proc.WINDOWS || programs(repo, "basename", "sed", "uname");
                if (!quick && Proc.WINDOWS) System.out.println("(an untouched template given with -t is not tried on Windows, which does not tell git's words)");
                // setup runs these tests: the refusals they provoke would read as something wrong with the new installation
                System.setOut(quiet);
                System.setErr(quiet);
                off(repo);
                refusals(repo);
                values(repo);
                transcripts(repos, repo);
                guard(repos, repo);
                verify(repos, repo);
                if (!quick) real(repos);
            });
        } finally {
            System.setOut(out);
            System.setErr(err);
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
        place("Windows line ends", "feat: x\r\n\r\nbody\r\n", false, "feat: x\r\n\r\nbody\r\n\r\nAudit-Version: 1\r\nAudit-Run: 2 commands\r\n");
        place("an editor's comments stay below", "feat: x\n\n# Please enter\n# more\n", true, "feat: x\n\n" + BLOCK + "\n# Please enter\n# more\n");
        place("with -m a line of # is text and stays above", "feat: x\n\n#123 is fixed\n", false, "feat: x\n\n#123 is fixed\n\n" + BLOCK);
        String cut = "# ------------------------ >8 ------------------------\ndiff --git a b\n";
        place("above git's cut line", "feat: x\n" + cut, true, "feat: x\n\n" + BLOCK + "\n" + cut);
        // GIT_EDITOR=: with an editor's message: nothing says so but the cut line, after which nothing is read
        place("above the cut line and its comments without an editor", "feat: x\n\n# Please enter\n" + cut, false, "feat: x\n\n" + BLOCK + "\n# Please enter\n" + cut);
        String body = "feat: x\n\n" + "long line of text\n".repeat(60_000);
        check("commit record: a very long message keeps all of it", CommitRecord.place(body, RECORD, false, "#").equals(body + "\n" + BLOCK));
    }

    // ---- what the hook refuses, and what it replaces ----

    private static final String TYPED = "Audit-Verify: passed on the files of this commit", CUT = "# ------------------------ >8 ------------------------";

    private static boolean refused(Path repo, String message) throws IOException {
        Path file = repo.resolve(".git/COMMIT_EDITMSG");
        Files.writeString(file, message);
        return GitHooks.run("commit-msg", new String[] {file.toString()}, "") != 0 && Files.readString(file).equals(message);
    }

    private static final String OLD = "Audit-Version: 1\nAudit-Tree: 1111\nAudit-Agent: claude-code 1.0; model not known; session 00000000\nAudit-Run: 9 commands; guard refused 0, asked a person 0\n"
            + "Audit-Verify: passed on the files of this commit\nAudit-Checks: tests switched off 0; secret checks waived 0; guardrail files changed 0\nAudit-Rules: sdlc.yml 0; org.yml none; kit code 0; kit version 1\n";

    private static void refusals(Path repo) throws IOException {
        for (String[] c : new String[][] {
                {"a typed line among the trailers", "feat: x\n\n" + TYPED + "\n"},
                {"as the subject", TYPED + "\n"},
                {"behind a carriage return in the subject", "feat: x\r" + TYPED + "\n"},
                {"behind a carriage return in the body", "feat: x\n\nbody\r" + TYPED + "\n"},
                {"behind a line separator", "feat: x\u2028" + TYPED + "\n"},
                {"behind a vertical tab", "feat: x\u000B" + TYPED + "\n"},
                {"in another case, with a blank before the colon", "feat: x\n\naudit-VERIFY : passed\n"},
                {"indented", "feat: x\n\n   " + TYPED + "\n"},
                {"after a no-break space", "feat: x\n\n\u00a0" + TYPED + "\n"},
                {"under a comment, with a typed cut line after it", "# note\n\n" + TYPED + "\n\n" + CUT + "\n"},
                {"after a typed cut line", "feat: x\n\n" + CUT + "\n\n" + TYPED + "\n"},
                {"alone, one line of a record", "feat: x\n\nAudit-Version: 1\n\none\n\ntwo\n\nthree\n\nfour\n"},
                {"in a record that is not whole", "feat: x\n\n" + OLD.replace("Audit-Tree: 1111\n", "")},
                {"beside a whole record", "feat: x\n\n" + TYPED + "\n\n" + OLD}}) {
            check("commit record: refused, a line that reads as the record's " + c[0], refused(repo, c[1]));
        }
        check("commit record: refused, an empty message", refused(repo, "\n"));
        check("commit record: refused, a message of comments only", refused(repo, "# Please enter the message\n#\n"));
        check("commit record: refused, only a sign-off", refused(repo, "\nSigned-off-by: A <a@x>\n"));
        check("commit record: refused, a diff below the cut line alone", refused(repo, "\n" + CUT + "\ndiff --git a b\n"));
        check("commit record: refused, only an older record", refused(repo, OLD));

        for (String[] c : new String[][] {
                {"a team's own trailer", "feat: x\n\nAudit-Ticket: AB-1\n"},
                {"a line that names one further on", "docs: the Audit-Verify: line\n\nsee Audit-Verify: in docs\n"},
                {"a diff that holds such lines", "feat: x\n\n" + CUT + "\ndiff --git a b\n Audit-Version: 1\n+Audit-Tree: 2\n-Audit-Run: 3\n"}}) {
            check("commit record: recorded, " + c[0], record(repo, c[1]).containsKey("Version"));
        }
        for (String[] c : new String[][] {
                {"an amend's record", "feat: x\n\nbody\n\n" + OLD}, {"with Windows line ends", "feat: x\r\n\r\n" + OLD.replace("\n", "\r\n")},
                {"two squashed commits' records, indented", "Squashed commit of the following:\n\n    one\n\n" + OLD.replace("Audit-", "    Audit-") + "\n    two\n\n" + OLD.replace("Audit-", "    Audit-")}}) {
            record(repo, c[1]);
            String now = Files.readString(repo.resolve(".git/COMMIT_EDITMSG"));
            check("commit record: replaced, " + c[0] + ": " + now, now.split("Audit-Version", -1).length == 2 && !now.contains("9 commands") && now.startsWith(c[1].substring(0, 9))
                    && (!c[1].contains("two") || now.contains("    one\n") && now.contains("    two\n")));
        }

        Path file = repo.resolve(".git/COMMIT_EDITMSG"), next = repo.resolve(".git/COMMIT_EDITMSG.sdlc-new");
        Files.createDirectories(next.resolve("in-the-way")); // so the record cannot be written beside the message
        Files.writeString(file, "feat: x\n");
        int code = GitHooks.run("commit-msg", new String[] {file.toString()}, "");
        check("commit record: where it cannot be written the commit still goes on", code == 0 && Files.readString(file).equals("feat: x\n"));
        check("commit record: but not with an older record left in it", refused(repo, "feat: x\n\n" + OLD));
        TestRepo.delete(next);
        if (Files.exists(Path.of("/dev/full")) && TestRepo.linksMade(repo, "the record's write that stops")) {
            Files.createSymbolicLink(next, Path.of("/dev/full")); // the write stops: no space is left
            check("commit record: a write that stops gives no record", record(repo, "feat: x\n").isEmpty());
            check("commit record: and leaves no file beside the message", !Files.exists(next, LinkOption.NOFOLLOW_LINKS));
            Files.deleteIfExists(next);
        }
        encodings(repo);
        for (String[] m : new String[][] {{"as written", "feat: x\n\n" + BLOCK}, {"beside a second one", "feat: x\n\n" + BLOCK + TYPED + "\n"}}) {
            check("commit record: read back " + m[0], CommitRecord.readable(m[1].getBytes(StandardCharsets.UTF_8), RECORD) == m[0].equals("as written"));
        }
        check("commit record: read back where the record is no trailer block", !CommitRecord.readable(("feat: x\n\n" + BLOCK + "\nmore text\n").getBytes(StandardCharsets.UTF_8), RECORD));
        git(repo, "config", "trailer.separators", "=");
        check("commit record: a setting of this machine alone does not refuse a commit", record(repo, "feat: x\n").containsKey("Version"));
        git(repo, "config", "--unset", "trailer.separators");
        git(repo, "config", "core.commentChar", "A");
        check("commit record: refused where git would take the record for comments", refused(repo, "feat: x\n"));
        git(repo, "config", "core.commentChar", ";");
        check("commit record: refused, a message of comments of another comment sign", refused(repo, "; Please enter the message\n;\n"));
        check("commit record: refused, a record that a clone would take for what follows a cut line", refused(repo, "feat: x\n\n" + CUT + "\n"));
        check("commit record: a line of # is text under another comment sign", record(repo, "feat: x\n\n#1 is fixed\n").containsKey("Version"));
        git(repo, "config", "--unset", "core.commentChar");

        AgentRun.useEnv(Map.of("GIT_EDITOR", ":"));
        Files.writeString(file, "feat: x\n\n" + TYPED + "\n");
        check("commit record: a person's message is never touched", GitHooks.run("commit-msg", new String[] {file.toString()}, "") == 0 && Files.readString(file).equals("feat: x\n\n" + TYPED + "\n"));
        AgentRun.useEnv(AGENT);
    }

    private static void encodings(Path repo) throws IOException {
        for (String kept : List.of("UTF-8", "utf8", "US-ASCII", "ISO-8859-1", "iso8859-15", "windows-1252")) {
            git(repo, "config", "i18n.commitEncoding", kept);
            check("commit record: recorded in " + kept, record(repo, "feat: x\n").containsKey("Version"));
        }
        for (String other : List.of("CP037", "UTF-7", "UTF-16", "UTF-8//IGNORE", "ISO-2022-JP", "EBCDIC-US")) {
            git(repo, "config", "i18n.commitEncoding", other);
            check("commit record: no commit of an agent in " + other, refused(repo, "feat: x\n"));
        }
        AgentRun.useEnv(Map.of("GIT_EDITOR", ":"));
        Path file = repo.resolve(".git/COMMIT_EDITMSG");
        Files.writeString(file, "feat: x\n");
        check("commit record: a person's commit in another encoding goes on", GitHooks.run("commit-msg", new String[] {file.toString()}, "") == 0);
        AgentRun.useEnv(AGENT);
        git(repo, "config", "--unset", "i18n.commitEncoding");
    }

    // ---- what each line says, with the hook called in this process ----

    private static Path repo(TestRepo repos) throws IOException {
        Path repo = repos.temp("sdlc-record");
        git(repo, "init", "-q", "-b", "develop");
        git(repo, "config", "core.autocrlf", "false");
        identity(repo);
        write(repo, ".gitignore", ".sdlc/\n.agent/local.env\n");
        write(repo, ".agent/sdlc.yml", ON);
        write(repo, "src/a.js", "a\n");
        write(repo, "test/a.test.js", "test('a', () => {})\n");
        TestRepo.commit(repo, "chore: start");
        git(repo, "switch", "-q", "-c", "feature/x");
        Ctx.init(repo);
        return repo;
    }

    private static void identity(Path repo) {
        git(repo, "config", "user.name", "selftest");
        git(repo, "config", "user.email", "selftest@example.com");
        git(repo, "config", "commit.gpgsign", "false");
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
        Map<String, String> r = record(repo, "feat: x\n");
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
        for (String[] v : new String[][] {{"v0.1.1-692-g9e3d51b5-dirty", "v0.1.1-692-g9e3d51b5-dirty"}, {"9e3d51b5", "9e3d51b5"}, {"v1.0.0-rc1", "v1.0.0-rc1"},
                {"/home/pat/kit", "not known"}, {"acme-secret-build", "not known"}, {"1.2 for pat@example.com", "not known"}}) {
            write(repo, ".agent/kit.version", "{\"version\": " + Json.quote(v[0]) + "}");
            check("commit record: kit version " + v[0], line(repo, "Rules").endsWith("; kit version " + v[1]));
        }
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
        write(dir, SESSION + "/subagents/agent-1.jsonl", said("claude-haiku-9", "9.8.7", "t4", "Bash"));
        Map<String, String> r = record(repo, "feat: x\n");
        check("commit record: version, models and commands, of subagents too: " + r, r.getOrDefault("Agent", "").equals("claude-code 9.8.7; model claude-sonnet-9-1, claude-haiku-9; session " + ID)
                && r.getOrDefault("Run", "").startsWith("3 commands; "));
        String all = String.join("\n", r.values());
        check("commit record: no word of a prompt or a command, no path, no name, no session id: " + all, !all.contains("secret-plan") && !all.contains("pat@") && !all.contains("/home")
                && !all.contains(SESSION) && !all.contains(dir.toString()) && !all.contains("cat "));

        TestRepo.delete(dir.resolve(SESSION));
        for (String[] m : new String[][] {{"claude-3-5-haiku-20241022", "claude-3-5-haiku-20241022"}, {"claude-opus-4-1-20250805", "claude-opus-4-1-20250805"}, {"claude-sonnet-4-6[1m]", "claude-sonnet-4-6[1m]"},
                {"arn:aws:bedrock:us-east-1:123456789012:inference-profile/us.claude", "other model"}, {"us.anthropic.claude-sonnet-4-5-v1:0", "other model"},
                {"acme-secret-model", "other model"}, {"claude-acme-internal", "other model"}, {"claude-sonnet-4-5-for-pat", "other model"}}) {
            Files.writeString(main, said(m[0], "9.8.7", "t1", "Bash"));
            check("commit record: model " + m[0] + " reads " + m[1], line(repo, "Agent").equals("claude-code 9.8.7; model " + m[1] + "; session " + ID));
        }
        for (String version : List.of("/home/pat", "9.8.7-pat.1", "9")) {
            Files.writeString(main, said("claude-opus-4-1", version, "t1", "Bash"));
            check("commit record: no plain version number is not known: " + version, line(repo, "Agent").startsWith("claude-code, version not known; "));
        }
        check("commit record: a transcript is not read past its time", sdlc.cli.Transcript.read(main.toString(), 0).commands() == -1
                && sdlc.cli.Transcript.read(main.toString(), 60_000).commands() == 1);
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
        Files.delete(repo.resolve(".git/sdlc/audit/" + ID));
        if (TestRepo.linksMade(repo, "the record's note of a session through a link")) {
            write(dir, "note", "{\"transcript\":\"\"}\n");
            Files.createSymbolicLink(repo.resolve(".git/sdlc/audit/" + ID), dir.resolve("note"));
            check("commit record: a note that is a link is not read: " + line(repo, "Run"), line(repo, "Run").equals("commands not known; guard refusals and questions not known"));
            Files.delete(repo.resolve(".git/sdlc/audit/" + ID));
        }
        if (pipes) {
            Path pipe = dir.resolve("pipe.jsonl");
            write(dir, "said", said("claude-x", "1.2", "t1", "Bash"));
            check("commit record: a named pipe is made", Proc.run(dir, "mkfifo", pipe.toString()).ok());
            session(repo, pipe.toString());
            // the writer waits for a reader, which only a kit that reads a pipe would be
            Process writer = new ProcessBuilder("sh", "-c", "exec cat said > pipe.jsonl").directory(dir.toFile()).start();
            String piped = line(repo, "Run"); // once: a second reader would wait for a writer that is gone
            check("commit record: a transcript that is a pipe is not read: " + piped, piped.startsWith("commands not known; "));
            writer.destroyForcibly();
            Files.delete(repo.resolve(".git/sdlc/audit/" + ID));
        }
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
        check("commit record: refusals and questions of this session are counted: " + run, run.equals("1 commands; guard refused 2, asked 1 (discard work), allowed not known"));
        Map<String, Object> unattended = new LinkedHashMap<>(Map.of("tool_name", "Bash", "session_id", SESSION, "tool_input", Map.of("command", "git reset --hard"), "cwd", repo.toString(), "permission_mode", "dontAsk"));
        Hooks.run("pre-tool-use", Json.write(unattended), HookFormat.of("claude"), null);
        check("commit record: a question nobody could answer counts as refused: " + line(repo, "Run"), line(repo, "Run").equals("1 commands; guard refused 3, asked 1 (discard work), allowed not known"));
        check("commit record: the session's note holds no command", !Files.readString(repo.resolve(".git/sdlc/audit/" + ID)).contains("push"));

        git(repo, "worktree", "add", "-q", "-b", "feature/tree", repos.temp("sdlc-record-tree").resolve("tree").toString());
        Path tree = Path.of(Proc.run(repo, "git", "worktree", "list", "--porcelain").out().lines().filter(l -> l.startsWith("worktree ")).skip(1).findFirst().orElseThrow().substring(9));
        write(tree, ".agent/sdlc.yml", ON);
        Ctx.init(tree);
        Path file = tree.resolve("message");
        Files.writeString(file, "feat: x\n");
        GitHooks.run("commit-msg", new String[] {file.toString()}, "");
        check("commit record: a linked worktree reads the repository's note of the session", Files.readString(file).contains("guard refused 3, asked 1 (discard work), allowed not known"));
        Ctx.init(repo);
        answers(repo, main);
    }

    // What each call that needed a yes was about, as a kind, and whether it then ran, which the transcript says.
    private static void answers(Path repo, Path main) throws IOException {
        Files.delete(repo.resolve(".git/sdlc/audit/" + ID));
        Map<String, Object> ran = Map.of("tool_name", "Bash", "tool_input", Map.of("command", "git branch -D secret-plan")),
                edit = Map.of("tool_name", "Edit", "tool_input", Map.of("file_path", repo.resolve("tsconfig.json").toString(), "old_string", "a", "new_string", "secret-plan")),
                network = Map.of("tool_name", "Bash", "tool_input", Map.of("command", "curl https://secret-plan.invalid"));
        int n = 0;
        for (Map<String, Object> call : List.of(ran, edit, network)) {
            Map<String, Object> input = new LinkedHashMap<>(call);
            input.putAll(Map.of("session_id", SESSION, "cwd", repo.toString(), "transcript_path", main.toString(), "tool_use_id", "a" + ++n));
            Hooks.run("pre-tool-use", Json.write(input), HookFormat.of("claude"), null);
        }
        String asked = "guard refused 0, asked 3 (branch change, build file, network), allowed ", calls = said("claude-x", "1.2", "a1", "Bash", "a2", "Edit", "a3", "Bash");
        String yes = result("a1", "\"content\":\"done\"", ""), no = result("a2", "\"content\":\"Needs human approval: secret-plan\",\"is_error\":true", ",\"toolDenialKind\":\"user-rejected\""),
                failed = result("a3", "\"content\":\"Exit code 6\",\"is_error\":true", ",\"toolUseResult\":\"Error: Exit code 6\"");
        Files.writeString(main, calls + yes + no + failed);
        String run = line(repo, "Run");
        check("commit record: what needed a yes, and what then ran, a command that failed too: " + run, run.equals("2 commands; " + asked + "2"));
        check("commit record: and no word or path of what was asked about", !run.contains("secret") && !run.contains("tsconfig")
                && !Files.readString(repo.resolve(".git/sdlc/audit/" + ID)).matches("(?s).*(secret-plan|tsconfig|curl).*"));
        // a program from before toolDenialKind says it in the result
        Files.writeString(main, calls + yes + result("a2", "\"content\":\"The user doesn't want to proceed with this tool use. The tool use was rejected\",\"is_error\":true", "") + failed);
        check("commit record: a refusal told in the result's words: " + line(repo, "Run"), line(repo, "Run").equals("2 commands; " + asked + "2"));
        for (String[] c : new String[][] {{"a call with no result yet", calls + yes + no},
                {"a call that was interrupted, whatever its result says", calls + yes + no + result("a3", "\"content\":\"Exit code 137\",\"is_error\":true", ",\"toolDenialKind\":\"interrupted\"")},
                {"an error that does not say whether the call ran", calls + yes + no + result("a3", "\"content\":\"something else\",\"is_error\":true", "")}}) {
            Files.writeString(main, c[1]);
            check("commit record: " + c[0] + " gives not known: " + line(repo, "Run"), line(repo, "Run").equals("2 commands; " + asked + "not known"));
        }
        // a denial that only the entry's kind tells, not the words of the result
        Files.writeString(main, calls + yes + no + result("a3", "\"content\":\"Permission for this action was denied by the Claude Code auto mode classifier.\",\"is_error\":true",
                ",\"toolDenialKind\":\"automode-blocked\""));
        check("commit record: a call that the auto mode blocked did not run: " + line(repo, "Run"), line(repo, "Run").equals("2 commands; " + asked + "1"));
        write(main.resolveSibling(SESSION).resolve("subagents"), "agent-1.jsonl", failed);
        Files.writeString(main, calls + yes + no);
        check("commit record: a subagent's result counts: " + line(repo, "Run"), line(repo, "Run").equals("2 commands; " + asked + "2"));
        TestRepo.delete(main.resolveSibling(SESSION));
    }

    private static String result(String id, String part, String beside) {
        return "{\"type\":\"user\",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"" + id + "\"," + part + "}]}" + beside + "}\n";
    }

    // ---- verify ----

    private static String verdict(Path repo) throws IOException {
        return line(repo, "Verify").replace(" on the files of this commit", "");
    }

    // A pass stays where only documents came after it (paths.doc), and the record says that they did.
    private static void documentsAfter(Path repo) throws IOException {
        for (String[] c : new String[][] {{"documents written after verify", "docs/how.md", "README.md", "passed; only documents changed since"},
                {"the lessons file written after verify", "docs/agent/lessons.md", "", "passed; only documents changed since"},
                {"code written after verify beside a document", "docs/how.md", "src/a.js", "passed on other files"},
                {"a guardrail file written after verify", ".agent/sdlc.yml", "", "passed on other files"}}) {
            write(repo, "src/a.js", "after\n");
            check("commit record: verify passes for " + c[0], Verify.run() == 0);
            for (String path : new String[] {c[1], c[2]}) {
                if (!path.isEmpty()) write(repo, path, (path.endsWith(".yml") ? ON : "") + "# written after\n");
            }
            git(repo, "add", "-A");
            check("commit record: " + c[0] + ": " + verdict(repo), verdict(repo).equals(c[3]));
            if (c[3].startsWith("passed;")) {
                // a later run that failed on the same code takes the pass away, whatever documents came with it
                String passed = Files.readString(repo.resolve(".sdlc/verify.json"));
                write(repo, ".sdlc/verify-failed.json", passed.replaceFirst("\"tree\"\\s*:\\s*\"[0-9a-f]+\"", "\"tree\": \"1\"").replaceFirst("\"at\"\\s*:\\s*\"[^\"]*\"", "\"at\": \"2999-01-01T00:00:00Z\""));
                check("commit record: and a later failure on that code is said: " + verdict(repo), verdict(repo).equals("failed on other files"));
                Files.delete(repo.resolve(".sdlc/verify-failed.json"));
            }
            git(repo, "reset", "-q");
            TestRepo.reset(repo);
            Ctx.init(repo);
        }
    }

    /** Runs verify on the files as they are, stages what is named and says what the record then says; the repository is as before. */
    private static void verified(Path repo, String name, String want, String... stage) throws IOException {
        check("commit record: verify passes for " + name, Verify.run() == 0);
        if (stage.length > 0) git(repo, stage);
        String got = verdict(repo);
        check("commit record: " + name + " reads " + want + ": " + got, got.equals(want));
        git(repo, "reset", "-q");
        TestRepo.reset(repo);
        Files.deleteIfExists(repo.resolve(".sdlc/verify.json"));
    }

    private static void verify(TestRepo repos, Path repo) throws IOException {
        check("commit record: verify has not run: " + line(repo, "Verify"), line(repo, "Verify").equals("not run"));
        write(repo, "data.log", "one\n");
        write(repo, "run.sh", "#!/bin/sh\n");
        TestRepo.commit(repo, "chore: more files");

        write(repo, "src/a.js", "b\n");
        write(repo, "src/new.js", "new\n");
        verified(repo, "a change and a new file, both committed", "passed", "add", "-A");
        documentsAfter(repo);
        write(repo, "src/a.js", "b\n");
        check("commit record: verify passes", Verify.run() == 0);
        git(repo, "add", "-A");
        write(repo, "src/a.js", "changed after\n");
        check("commit record: a change left unstaged is not in the commit, so it stays passed", verdict(repo).equals("passed"));
        git(repo, "add", "-A");
        check("commit record: a change staged after verify is not what passed: " + verdict(repo), verdict(repo).equals("passed on other files"));
        git(repo, "reset", "-q");
        TestRepo.reset(repo);

        write(repo, "src/a.js", "c\n");
        write(repo, "notes.txt", "the build could read me\n");
        verified(repo, "a file that is not committed", "passed on other files", "add", "src/a.js");
        write(repo, "src/a.js", "c\n");
        write(repo, "dist/gen.js", "built\n");
        verified(repo, "an untracked file in an output folder", "passed on other files", "add", "src/a.js");
        write(repo, "data.log", "two\n");
        write(repo, "src/a.js", "c\n");
        verified(repo, "a tracked file that verify's own print leaves out", "passed on other files", "add", "src/a.js");
        write(repo, "src/empty.js", "");
        git(repo, "add", "-N", "src/empty.js");
        write(repo, "src/a.js", "c\n");
        git(repo, "add", "src/a.js");
        verified(repo, "a file that is only meant to be added", "passed on other files");
        write(repo, "src/a.js", "c\n");
        git(repo, "add", "src/a.js");
        check("commit record: verify passes before the mode changes", Verify.run() == 0);
        git(repo, "update-index", "--chmod=+x", "run.sh");
        check("commit record: a mode changed after verify: " + verdict(repo), verdict(repo).equals("passed on other files"));
        git(repo, "reset", "-q");
        TestRepo.reset(repo);
        git(repo, "mv", "src/a.js", "src/b.js");
        check("commit record: the same content under another name: " + verdict(repo), verdict(repo).equals("passed on other files"));
        git(repo, "reset", "-q");
        TestRepo.reset(repo);
        for (String flag : List.of("--assume-unchanged", "--skip-worktree")) {
            git(repo, "update-index", flag, "run.sh");
            write(repo, "run.sh", "#!/bin/sh\necho changed\n");
            write(repo, "src/a.js", "c\n");
            verified(repo, "a file git was told not to look at (" + flag + ")", "not known", "add", "src/a.js");
            git(repo, "update-index", flag.replace("--", "--no-"), "run.sh");
            TestRepo.reset(repo);
        }
        // git tells a file of the same size, written in the same moment as the index, by the index's own time: the copy must keep it
        git(repo, "config", "core.trustctime", "false");
        java.nio.file.attribute.FileTime then = java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L);
        write(repo, "src/a.js", "p\n");
        Files.setLastModifiedTime(repo.resolve("src/a.js"), then);
        git(repo, "add", "src/a.js");
        Files.setLastModifiedTime(repo.resolve(".git/index"), then);
        write(repo, "src/a.js", "q\n");
        Files.setLastModifiedTime(repo.resolve("src/a.js"), then);
        write(repo, ".git/index.lock", ""); // another git at work, so that nothing here can write the index anew
        check("commit record: verify passes", Verify.run() == 0);
        Files.delete(repo.resolve(".git/index.lock"));
        check("commit record: a change in the same moment as the index is seen: " + verdict(repo), verdict(repo).equals("passed on other files"));
        git(repo, "config", "--unset", "core.trustctime");
        git(repo, "reset", "-q");
        TestRepo.reset(repo);

        write(repo, ".agent/sdlc.yml", ON.replace("git check-ref-format a/b", "git rev-parse --verify -q nothing"));
        git(repo, "add", "-A");
        Ctx.init(repo);
        check("commit record: verify fails", Verify.run() != 0);
        check("commit record: failed on these files: " + verdict(repo), verdict(repo).equals("failed"));
        String failed = Files.readString(repo.resolve(".sdlc/verify-failed.json"));
        write(repo, ".sdlc/verify.json", failed.replaceFirst("\"at\"\\s*:\\s*\"[^\"]*\"", "\"at\": \"2000-01-01T00:00:00Z\""));
        check("commit record: a later failure beats an earlier pass on the same files: " + verdict(repo), verdict(repo).equals("failed"));
        write(repo, ".sdlc/verify.json", failed.replaceFirst("\"at\"\\s*:\\s*\"[^\"]*\"", "\"at\": \"2999-01-01T00:00:00Z\""));
        check("commit record: and a later pass beats an earlier failure: " + verdict(repo), verdict(repo).equals("passed"));
        Files.delete(repo.resolve(".sdlc/verify.json"));
        git(repo, "reset", "-q");
        TestRepo.reset(repo);
        check("commit record: a failure on other files: " + verdict(repo), verdict(repo).equals("failed on other files"));
        Files.delete(repo.resolve(".sdlc/verify-failed.json"));
        write(repo, ".agent/sdlc.yml", ON);
        Ctx.init(repo);

        write(repo, ".sdlc/verify.json", "{\"fingerprint\": \"x\", \"at\": \"2026-01-01T00:00:00Z\"}");
        check("commit record: a result of a kit that noted no tree: " + verdict(repo), verdict(repo).equals("not known"));
        check("commit record: verify passes", Verify.run() == 0);
        String blob = Proc.run(repo, "git", "rev-parse", "HEAD:src/a.js").out().strip();
        Proc.runWithInput(repo, "0 " + "0".repeat(40) + "\tsrc/a.js\n100644 " + blob + " 1\tsrc/a.js\n100644 " + blob + " 2\tsrc/a.js\n", 30, "git", "update-index", "--index-info");
        check("commit record: an index git cannot write as a tree: " + line(repo, "Tree") + ", " + verdict(repo), line(repo, "Tree").equals("not known") && verdict(repo).equals("not known"));
        git(repo, "reset", "-q", "--hard");
        Files.delete(repo.resolve(".sdlc/verify.json"));
        throwaway(repo);

        if (TestRepo.linksMade(repo, "the record's verify with a link")) {
            TestRepo.link(repo, "src/link.js", "a.js");
            verified(repo, "a link", "passed", "add", "-A");
        }

        if (submodules) submodule(repos, repo);
    }

    private static void submodule(TestRepo repos, Path repo) throws IOException {
        Path sub = repos.temp("sdlc-record-sub");
        git(sub, "init", "-q", "-b", "main");
        identity(sub);
        write(sub, "s.js", "1\n");
        TestRepo.commit(sub, "chore: s");
        git(repo, "-c", "protocol.file.allow=always", "submodule", "add", "-q", sub.toString(), "lib");
        identity(repo.resolve("lib"));
        TestRepo.commit(repo, "chore: a submodule");
        write(repo, "src/a.js", "c\n");
        verified(repo, "a submodule as it is committed", "passed", "add", "src/a.js");
        write(repo, "lib/s.js", "dirty\n");
        write(repo, "src/a.js", "c\n");
        verified(repo, "a submodule with a change of its own", "not known", "add", "src/a.js");
        git(repo.resolve("lib"), "checkout", "-q", "--", ".");
        write(repo, "lib/untracked.js", "new\n");
        write(repo, "src/a.js", "c\n");
        verified(repo, "a submodule with an untracked file", "not known", "add", "src/a.js");
        Files.delete(repo.resolve("lib/untracked.js"));
        write(repo.resolve("lib"), "s.js", "2\n");
        TestRepo.commit(repo.resolve("lib"), "chore: s2");
        write(repo, "src/a.js", "c\n");
        verified(repo, "a submodule moved and not staged", "passed on other files", "add", "src/a.js");
        git(repo, "submodule", "update", "-q");
        write(repo, "src/a.js", "c\n");
        git(repo, "add", "src/a.js");
        check("commit record: verify passes", Verify.run() == 0);
        write(repo.resolve("lib"), "s.js", "3\n");
        TestRepo.commit(repo.resolve("lib"), "chore: s3");
        git(repo, "add", "lib");
        check("commit record: a submodule moved after verify: " + verdict(repo), verdict(repo).equals("passed on other files"));
        git(repo, "reset", "-q", "--hard");
        git(repo, "submodule", "update", "-q");
        git(repo, "submodule", "deinit", "-q", "-f", "lib");
        write(repo, "src/a.js", "c\n");
        verified(repo, "a submodule that is not checked out", "not known", "add", "src/a.js");
    }

    // What verify makes to learn the tree of the work tree: nothing of it stays, and where it cannot be made the record says so.
    private static void throwaway(Path repo) throws IOException {
        Path temporary = Path.of(System.getProperty("java.io.tmpdir"));
        long mark = System.nanoTime();
        String name = "src/unseen-" + mark + ".js";
        write(repo, name, "unseen " + mark + "\n");
        Path old = temporary.resolve("sdlc-tree" + mark + "1"), young = temporary.resolve("sdlc-tree" + mark + "2"), named = temporary.resolve("sdlc-tree-kept-" + mark);
        for (Path dir : List.of(old, young, named)) {
            Files.createDirectories(dir.resolve("objects"));
            if (dir != young) Files.setLastModifiedTime(dir, FileTime.from(Instant.now().minusSeconds(2 * 86400)));
        }
        check("commit record: verify passes", Verify.run() == 0);
        check("commit record: a new file's content is not written into the repository",
                !Proc.run(repo, "git", "cat-file", "-e", Proc.run(repo, "git", "hash-object", name).out().strip()).ok());
        check("commit record: a folder an earlier verify left a day ago is removed", !Files.exists(old));
        check("commit record: one of today and one of another name stay", Files.exists(young) && Files.exists(named));
        for (Path dir : List.of(young, named)) TestRepo.delete(dir);
        try (java.util.stream.Stream<Path> all = Files.list(temporary)) {
            List<Path> left = all.filter(d -> String.valueOf(d.getFileName()).matches("sdlc-tree[0-9]+") && holds(d.resolve("index"), "unseen-" + mark)).toList();
            check("commit record: verify leaves no folder in the temporary folder: " + left, left.isEmpty());
        }
        Files.delete(repo.resolve(name));
        Files.delete(repo.resolve(".sdlc/verify.json"));

        write(repo, "src/a.js", "c\n");
        try (RandomAccessFile f = new RandomAccessFile(repo.resolve("big.bin").toFile(), "rw")) {
            f.setLength((50L << 20) + 1);
        }
        verified(repo, "new files over 50 MB together", "not known", "add", "src/a.js");
        write(repo, "src/a.js", "c\n");
        git(repo, "init", "-q", "inner"); // a repository without a commit: git add refuses the whole work tree
        verified(repo, "a work tree git cannot add", "not known", "add", "src/a.js");
        TestRepo.delete(repo.resolve("inner"));
    }

    private static boolean holds(Path file, String text) {
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1).contains(text);
        } catch (IOException e) {
            return false;
        }
    }

    // A verify in a process of its own, stopped by TERM while git adds: a clean filter holds that one git command, and no other.
    private static void stopped(TestRepo repos, Path repo, Path classes) throws IOException {
        Path temporary = repos.temp("sdlc-record-term");
        git(repo, "config", "filter.slow.clean", "test -z \"$GIT_OBJECT_DIRECTORY\" || sleep 60; cat");
        write(repo, ".git/info/attributes", "*.slow filter=slow\n");
        write(repo, "src/x.slow", "x\n");
        Process verify = new ProcessBuilder(Ctx.javaBinary(), "-Djava.io.tmpdir=" + temporary, "-cp", classes.toString(), "sdlc.Main", "verify")
                .directory(repo.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        List<ProcessHandle> started = List.of();
        try {
            for (int i = 0; i < 1200 && verify.isAlive() && started.stream().noneMatch(p -> p.info().command().orElse("").endsWith("sleep")); i++) {
                Thread.sleep(50);
                started = verify.descendants().toList();
            }
            check("commit record: verify is held while git adds", verify.isAlive() && files(temporary).size() == 1);
            verify.destroy();
            check("commit record: a stopped verify ends", verify.waitFor(30, TimeUnit.SECONDS));
            for (ProcessHandle p : started) p.onExit().completeOnTimeout(null, 10, TimeUnit.SECONDS).join();
            check("commit record: and ends the git it started", started.stream().noneMatch(p -> p.isAlive() && !GradleTests.zombie(p.pid())));
            check("commit record: and takes its folder along: " + files(temporary), files(temporary).isEmpty());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            started.forEach(ProcessHandle::destroyForcibly);
            verify.destroyForcibly();
            Files.delete(repo.resolve("src/x.slow"));
            Files.delete(repo.resolve(".git/info/attributes"));
            git(repo, "config", "--unset", "filter.slow.clean");
        }
    }

    private static List<String> files(Path dir) throws IOException {
        try (java.util.stream.Stream<Path> all = Files.list(dir)) {
            return all.map(p -> String.valueOf(p.getFileName())).filter(n -> n.startsWith("sdlc-tree")).toList();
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
        Path build = repo.resolve(".agent/.build"), path = build;
        if (Files.isRegularFile(classes)) { // a bundle: the kit is one jar, kept under the name of the hooks' jar
            path = build.resolve("kit.jar");
            sdlc.util.Fs.makeParent(path);
            Files.copy(classes, path);
        } else {
            try (java.util.stream.Stream<Path> all = Files.walk(classes.resolve("sdlc"))) {
                for (Path from : all.filter(Files::isRegularFile).toList()) {
                    Path to = build.resolve(classes.relativize(from).toString());
                    sdlc.util.Fs.makeParent(to);
                    Files.copy(from, to);
                }
            }
        }
        write(repo, ".gitignore", ".sdlc/\n.agent/local.env\n.agent/.build/\n");
        write(repo, ".hooks/commit-msg", "#!/bin/sh\nexec '" + Ctx.javaBinary().replace('\\', '/') + "' -cp '" + path.toString().replace('\\', '/') + "' sdlc.Main git-hook commit-msg \"$1\"\n");
        repo.resolve(".hooks/commit-msg").toFile().setExecutable(true);
        git(repo, "config", "core.hooksPath", ".hooks");
        git(repo, "add", "-A");
        git(repo, "commit", "-q", "--no-verify", "--date=@1600000000 +0000", "-m", "chore: hook");
        String start = head(repo);

        write(repo, "test/a.test.js", "test.skip('a', () => {})\n");
        git(repo, "add", "-A");
        no(repo, AGENT, "a typed line", "commit", "-q", "-m", "# note", "-m", TYPED, "-m", CUT);
        no(repo, AGENT, "a typed line by --trailer", "commit", "-q", "-m", "feat: one", "--trailer", TYPED);
        no(repo, AGENT, "a typed line by a trailer's short name", "-c", "trailer.v.key=Audit-Verify", "commit", "-q", "-m", "feat: one", "--trailer", "v=passed");
        ok(repo, with("GIT_AUTHOR_DATE", "@1600000100 +0000"), "commit", "-q", "-m", "feat: one");
        check("commit record: git commit -m gets one record: " + body(repo), one(repo, "Verify").equals("not run")
                && current(repo) && one(repo, "Checks").startsWith("tests switched off 1;"));
        write(repo, "src/a.js", "amended\n");
        git(repo, "add", "-A");
        ok(repo, AGENT, "commit", "-q", "--amend", "--no-edit");
        check("commit record: an amend replaces the record, and counts against the commit before: " + body(repo), current(repo) && one(repo, "Checks").startsWith("tests switched off 1;")
                && body(repo).split("Audit-Version", -1).length == 2);

        write(repo, "src/a.js", "with the word\n");
        git(repo, "add", "-A");
        ok(repo, AGENT, "commit", "-q", "-m", "--amend");
        check("commit record: a message that is the word --amend is no amend: " + body(repo), one(repo, "Checks").startsWith("tests switched off 0;"));
        write(repo, "src/a.js", "caf\n");
        git(repo, "add", "-A");
        Files.write(repo.resolve("latin.txt"), "feat: caf\u00e9\n".getBytes(StandardCharsets.ISO_8859_1));
        ok(repo, AGENT, "commit", "-q", "-F", "latin.txt");
        check("commit record: a message in another encoding is committed, with its record", current(repo));
        Files.delete(repo.resolve("latin.txt"));
        write(repo, "message.txt", "feat: two\r\n\r\nbody\r\n");
        write(repo, "src/a.js", "two\n");
        write(repo, "src/other.js", "left\n");
        git(repo, "add", "src/other.js");
        ok(repo, AGENT, "commit", "-q", "-F", "message.txt", "--", "src/a.js");
        check("commit record: -F with Windows line ends, a commit of named files only: " + body(repo), current(repo) && one(repo, "Run").startsWith("commands not known"));
        git(repo, "reset", "-q");
        Files.delete(repo.resolve("src/other.js"));
        Files.delete(repo.resolve("message.txt"));

        write(repo, "editor.sh", "#!/bin/sh\nhad=$(git cat-file blob $(git hash-object -w --no-filters \"$1\")) && printf 'feat: edited\\n%s\\n' \"$had\" > \"$1\"\n");
        repo.resolve("editor.sh").toFile().setExecutable(true);
        write(repo, ".git/info/exclude", "editor.sh\ntemplate.txt\n");
        write(repo, "src/a.js", "three\n");
        git(repo, "add", "-A");
        ok(repo, with("GIT_EDITOR", "sh ./editor.sh"), "commit", "-q", "-v");
        check("commit record: a message from an editor, with git's comments and diff: " + body(repo), current(repo) && body(repo).startsWith("feat: edited\n\nAudit-Version: 1\n")
                && !body(repo).contains("diff --git"));
        write(repo, "src/a.js", "four\n");
        git(repo, "add", "-A");
        no(repo, AGENT, "an empty message", "commit", "-q", "-m", "");
        no(repo, AGENT, "an empty message that git would allow", "commit", "-q", "--allow-empty-message", "-m", "");
        no(repo, with("GIT_EDITOR", NOTHING), "an editor that wrote nothing", "commit", "-q");
        no(repo, with("GIT_EDITOR", ":"), "no editor and no message", "commit", "-q");
        write(repo, "template.txt", "feat: fill me in\n");
        // Windows does not tell the hook git's words, so the kit cannot know which file -t names
        if (!Proc.WINDOWS) {
            no(repo, with("GIT_EDITOR", NOTHING), "an untouched template given with -t", "commit", "-q", "-t", "template.txt");
            no(repo, with("GIT_EDITOR", NOTHING), "an untouched template given with --templ=", "commit", "-q", "--templ=template.txt");
        }
        git(repo, "config", "commit.template", "template.txt");
        no(repo, with("GIT_EDITOR", NOTHING), "an untouched template of the settings", "commit", "-q");
        git(repo, "config", "--unset", "commit.template");
        git(repo, "config", "core.commentChar", ";");
        ok(repo, AGENT, "commit", "-q", "-m", "feat: another comment sign");
        check("commit record: read with another comment sign too", current(repo));
        git(repo, "config", "--unset", "core.commentChar");
        no(repo, AGENT, "a message in an encoding a clone reads differently", "-c", "i18n.commitEncoding=CP037", "commit", "-q", "--allow-empty", "-m", "feat: x");
        no(repo, AGENT, "a record hidden from a clone by another comment sign", "-c", "core.commentChar=;", "commit", "-q", "--allow-empty", "-m", "feat: x", "-m", CUT);
        ok(repo, with("GIT_EDITOR", ":"), "commit", "-q", "--amend", "-v");
        check("commit record: GIT_EDITOR=: with --amend -v leaves the record where it is seen: " + body(repo), current(repo) && body(repo).split("Audit-Version", -1).length == 2);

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
        ok(repo, with("GIT_EDITOR", NOTHING), "commit", "-q");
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
        if (stops) stopped(repos, repo, build);
    }

    // A test that needs a program the PATH does not hold is left out, with a line that says so.
    private static boolean programs(Path repo, String... names) {
        for (String name : names) {
            if (!Proc.run(repo, "sh", "-c", "command -v " + name).ok()) {
                System.out.println("(a commit record test was not run: " + name + " is not on the PATH)");
                return false;
            }
        }
        return true;
    }

    private static Map<String, String> with(String name, String value) {
        Map<String, String> env = new LinkedHashMap<>(AGENT);
        env.remove("GIT_EDITOR");
        env.put(name, value);
        return env;
    }

    // The variables of an agent this test may itself run under are not the test's.
    private static Proc run(Path repo, Map<String, String> env, String... args) {
        Map<String, String> all = new LinkedHashMap<>();
        for (String name : AgentRun.MARKERS) all.put(name, "");
        all.put("GIT_EDITOR", "");
        all.putAll(env);
        if (env == AGENT) all.put("GIT_EDITOR", ""); // git itself says ":" to the hook of a commit without an editor
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        return Proc.runWithEnv(repo, all, null, 120, cmd.toArray(String[]::new));
    }

    private static void no(Path repo, Map<String, String> env, String name, String... args) {
        String head = head(repo);
        Proc p = run(repo, env, args);
        check("commit record: no commit with " + name + ": " + p.out() + p.err(), p.code() != 0 && head(repo).equals(head) && p.err().contains("[sdlc commit-msg] BLOCKED"));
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
