package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.Asserts.throwsUsage;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sdlc.Main;
import sdlc.cli.Audit;
import sdlc.cli.AuditPage;
import sdlc.cli.GitHooks;
import sdlc.core.AgentRun;
import sdlc.core.Ctx;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.workflow.Ci;
import sdlc.workflow.Verify;

/** `sdlc audit`: what it says of each kind of commit, that a forged record says nothing, and that another's text does no harm. */
final class AuditTests {
    private AuditTests() {}

    private static final String RULES = "stack: node\nworkflow:\n  enabled: false\nbuild:\n  verify: git check-ref-format a/b\n  verifyWindows: git check-ref-format a/b\naudit:\n  commitRecord: on\n"
            + "jira:\n  projectKeys: [PAY]\ngates:\n  botAccounts: [ci-helper]\n";
    private static final String PASSED = "passed on the files of this commit", CLEAN = "tests switched off 0; secret checks waived 0; guardrail files changed 0";
    private static final String QUIET = "3 commands; guard refused 0, asked a person 0";

    private static String said = "", html = "";

    static void run() throws IOException {
        // as a person, whatever runs the self tests; the tests of an agent's runs set its mark themselves
        Map<String, String> before = AgentRun.useEnv(Map.of());
        try {
            TestRepo.run(repos -> {
                Path repo = repo(repos);
                hook(repo);
                kinds(repo);
                forged(repo);
                counts(repo);
                unknownCounts(repo);
                truth(repo);
                brokenThenDocuments(repo);
                recordOff(repo);
                noKeys(repo);
                text(repos, repo);
                agentPage(repos, repo);
                ranges(repo);
                merges(repo);
                landed(repo);
                inner(repo);
                counted(repo);
                random(repo);
                joined(repo);
                partly(repos, repo);
                smaller(repos, repo);
                host(repo);
                unread(repo);
                many(repo);
            });
        } finally {
            AgentRun.useEnv(before);
        }
    }

    private static Path repo(TestRepo repos) throws IOException {
        Path repo = repos.temp("sdlc-audit");
        git(repo, "init", "-q", "-b", "main");
        git(repo, "config", "core.autocrlf", "false");
        git(repo, "config", "user.name", "Pat Doe");
        git(repo, "config", "user.email", "pat@example.com");
        git(repo, "config", "commit.gpgsign", "false");
        write(repo, ".gitignore", ".sdlc/\n");
        write(repo, ".agent/sdlc.yml", RULES);
        write(repo, "src/a.js", "a\n");
        TestRepo.commit(repo, "chore: start");
        git(repo, "switch", "-q", "-c", "feature/PAY-7-x");
        Ctx.init(repo);
        return repo;
    }

    private static String out(Path repo, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        return Proc.run(repo, cmd).out().strip();
    }

    // A branch from main with nothing on it yet.
    private static void fresh(Path repo, String branch) {
        TestRepo.reset(repo);
        git(repo, "switch", "-q", "-C", branch, "main");
    }

    private static int change;

    /** A commit of a new file whose message is the subject and what follows; TREE stands for the tree it holds. */
    private static String commit(Path repo, String subject, String after) throws IOException {
        return commit(repo, subject, after, "Pat Doe <pat@example.com>");
    }

    // The author is given to git itself: GIT_AUTHOR_NAME in the environment would win over the repository's user.name.
    private static String commit(Path repo, String subject, String after, String author) throws IOException {
        write(repo, "src/f" + ++change + ".js", "x" + change + "\n");
        git(repo, "add", "-A");
        // by a file: where Java's own encoding is ASCII, another letter in a program's argument would be lost
        Path message = repo.resolve(".git/AUDIT_MSG");
        Files.writeString(message, subject + (after.isEmpty() ? "" : "\n\n" + after.replace("TREE", out(repo, "write-tree"))));
        git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "--author=" + author, "-F", message.toString());
        return out(repo, "rev-parse", "HEAD");
    }

    private static String record(String verify, String run, String checks) {
        return record("TREE", "session 1234abcd", verify, run, checks);
    }

    private static String record(String tree, String session, String verify, String run, String checks) {
        return "Audit-Version: 1\nAudit-Tree: " + tree + "\nAudit-Agent: claude-code 2.1.4; model claude-sonnet-5-5; " + session + "\nAudit-Run: " + run
                + "\nAudit-Verify: " + verify + "\nAudit-Checks: " + checks + "\nAudit-Rules: sdlc.yml f732d9be16; org.yml none; kit code b25655e53e15; kit version 1.2.3\n";
    }

    private static Audit.Report report() {
        return Audit.report("main..HEAD", null);
    }

    private static List<String> looks(Audit.Report r) {
        return r.looks().stream().map(Audit.Look::kind).toList();
    }

    private static Audit.Commit last(Audit.Report r) {
        return r.commits().get(r.commits().size() - 1);
    }

    // The record that the hook writes today is read as one: the two cannot drift apart unseen.
    private static void hook(Path repo) throws IOException {
        fresh(repo, "feature/hook");
        Map<String, String> person = AgentRun.useEnv(Map.of("CLAUDECODE", "1", "CLAUDE_CODE_SESSION_ID", "s", "GIT_EDITOR", ":"));
        PrintStream out = System.out;
        try (PrintStream quiet = new PrintStream(java.io.OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8)) {
            System.setOut(quiet);
            for (String want : new String[] {"NOT_RUN", "PASSED"}) {
                write(repo, "src/hook.js", want + "\n");
                git(repo, "add", "-A");
                if (want.equals("PASSED")) Verify.run();
                Path message = repo.resolve(".git/COMMIT_EDITMSG");
                Files.writeString(message, "feat: by the hook\n\nCo-Authored-By: Claude <noreply@anthropic.com>\n");
                GitHooks.run("commit-msg", new String[] {message.toString()}, "");
                git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-F", message.toString());
                Audit.Commit c = last(report());
                check("audit: a record the hook wrote is valid and reads " + want + ": " + c, c.by() == Audit.By.AGENT && c.tests().name().equals(want));
            }
        } finally {
            System.setOut(out);
            AgentRun.useEnv(person);
        }
    }

    private static void kinds(Path repo) throws IOException {
        fresh(repo, "feature/clean");
        commit(repo, "feat(PAY-7): one", record(PASSED, QUIET, CLEAN));
        Audit.Report r = report();
        check("audit: one tested agent commit: " + r.verdict(), r.verdict().equals("1 commit: 1 by an AI agent, tested on exactly its files. Approval not known: the git host was not read.")
                && looks(r).equals(List.of("approval-unknown")));
        commit(repo, "docs: by hand", "");
        r = report();
        check("audit: a commit with no sign of an agent is no fault: " + last(r), last(r).by().name().equals("NO_SIGN_OF_AGENT") && last(r).tests() == Audit.Tests.NONE && last(r).notes().isEmpty()
                && r.looks().stream().noneMatch(l -> l.ids().contains(last(report()).id())));
        for (String mark : new String[] {"Co-Authored-By: Claude Sonnet 5.6 <noreply@anthropic.com>\n", "Assisted-by: an agent\n",
                "Co-authored-by: Copilot <175728472+Copilot@users.noreply.github.com>\n", "\uD83E\uDD16 Generated with [Claude Code](https://claude.com/claude-code)\n"}) {
            commit(repo, "feat: no record", mark);
            check("audit: an agent's mark without a record: " + mark, last(report()).by() == Audit.By.UNRECORDED && looks(report()).contains("no-record"));
        }
        for (String mark : new String[] {"Co-Authored-By: Claude Dupont <claude@example.com>\n", "See: the Claude docs\n"}) {
            commit(repo, "feat: by hand", mark);
            check("audit: no agent's mark: " + mark, last(report()).by().name().equals("NO_SIGN_OF_AGENT"));
        }
        for (String[] who : new String[][] {{"Claude <claude@example.com>", "NO_SIGN_OF_AGENT"}, {"Claude <noreply@anthropic.com>", "UNRECORDED"},
                {"copilot-swe-agent[bot] <1+Copilot@users.noreply.github.com>", "UNRECORDED"}}) {
            commit(repo, "feat: by " + who[0], "", who[0]);
            check("audit: an agent as the author is told by its address, not by a first name: " + who[0], last(report()).by().name().equals(who[1]));
        }

        fresh(repo, "feature/merge");
        git(repo, "switch", "-q", "-c", "feature/side");
        commit(repo, "feat: side", "");
        git(repo, "switch", "-q", "feature/merge");
        commit(repo, "feat: here", "");
        git(repo, "-c", "core.hooksPath=/dev/null", "merge", "-q", "--no-ff", "-m", "Merge branch 'feature/side'", "feature/side");
        check("audit: a merge is told apart: " + report().verdict(), last(report()).by() == Audit.By.MERGE && report().verdict().startsWith("3 commits (1 a merge): "));
        commit(repo, "feat: by the agent", record(PASSED, QUIET, CLEAN));
        check("audit: the count says how many show no sign of an agent: " + report().verdict(),
                report().verdict().contains("1 by an AI agent, tested on exactly its files; 3 with no sign of an agent."));

        fresh(repo, "feature/tests");
        commit(repo, "feat: not run", record("not run", QUIET, CLEAN));
        commit(repo, "feat: other files", record("passed on other files", QUIET, CLEAN));
        commit(repo, "feat: failed", record("failed on the files of this commit", QUIET, CLEAN));
        commit(repo, "feat: no tree", record("not known", "session 1234abcd", PASSED, QUIET, CLEAN));
        commit(repo, "feat: carried over", record("1".repeat(40), "session 1234abcd", PASSED, QUIET, "tests switched off 3; secret checks waived 0; guardrail files changed 0"));
        commit(repo, "feat: unmarked", "Co-Authored-By: Codex <noreply@openai.com>\n");
        r = report();
        List<Audit.Tests> tests = r.commits().stream().map(Audit.Commit::tests).toList();
        check("audit: a test result counts only for exactly these files: " + tests, tests.equals(List.of(Audit.Tests.NOT_RUN, Audit.Tests.OTHER_FILES,
                Audit.Tests.FAILED, Audit.Tests.NOT_KNOWN, Audit.Tests.STALE, Audit.Tests.NOT_KNOWN)));
        check("audit: what needs a look, worst first: " + looks(r), looks(r).equals(List.of("failed", "no-record", "other-tree", "other-files", "not-tested", "approval-unknown")));
        check("audit: failed tests carry the sign of a failure", r.looks().stream().map(Audit.Look::sign).toList().equals(List.of("!!", "!", "!", "!", "!", "?")));
        commit(repo, "feat: typed", "Audit-Verify: " + PASSED + "\n");
        check("audit: failed tests come before a record that is not valid: " + looks(report()), looks(report()).subList(0, 3).equals(List.of("failed", "invalid", "no-record")));
        check("audit: none of them counts as tested: " + r.verdict(), r.verdict().startsWith("6 commits: 6 by an AI agent, 1 with failed tests, 5 with no test result for their files. "));
        check("audit: a record for other files tells nothing of this commit's checks", !looks(r).contains("tests-off")
                && r.answers().get(9).answer().startsWith("In 4 records: tests switched off 0") && r.answers().get(9).answer().contains("Not known for 2 other agent commits"));
    }

    // Typed, doubled, cut and changed records are not records, whatever they say.
    private static void forged(Path repo) throws IOException {
        String good = record(PASSED, QUIET, CLEAN);
        String[][] cases = {
                {"two records", good + good},
                {"a typed line beside a record", good + "Audit-Verify: " + PASSED + "\n"},
                {"two records with a line of dashes between", good + "\n---\n" + good.replace("Audit-Version: 1", "Audit-Version: 2")},
                {"a record that is not in git's trailer block", good + "\nand a sentence after it.\n"},
                {"a line behind a carriage return", "text\rAudit-Verify: " + PASSED + "\n\n" + good},
                {"a line behind a line separator", "text\u2028Audit-Verify: " + PASSED + "\n\n" + good},
                {"a line short", good.replace("Audit-Tree: ", "Tree: ")},
                {"lines out of order", good.replace("Audit-Version: 1\n", "") + "Audit-Version: 1\n"},
                {"a name in another case", good.replace("Audit-Verify", "audit-verify")},
                {"another version", good.replace("Audit-Version: 1", "Audit-Version: 2")},
                {"more words in a line", good.replace(PASSED, PASSED + " (all of them)")},
                {"a continued line", good.replace(PASSED + "\n", PASSED + "\n and more\n")},
                {"a tree that is no tree", good.replace("TREE", "abc")},
                {"a count that is no number", good.replace("guard refused 0", "guard refused none")},
                {"one line alone", "Audit-Verify: " + PASSED + "\n"}};
        for (String[] c : cases) {
            fresh(repo, "feature/forged");
            commit(repo, "feat: x", c[1]);
            Audit.Report r = report();
            check("audit: not a valid record, " + c[0] + ": " + last(r).by(), last(r).by() == Audit.By.INVALID && last(r).record() == null
                    && looks(r).get(0).equals("invalid") && r.looks().get(0).sign().equals("!!") && r.verdict().contains("1 commit has a record that is not valid"));
        }
        fresh(repo, "feature/forged");
        commit(repo, "docs: the Audit-Verify: line", "A commit's Audit-Verify: line is explained here.\n");
        check("audit: a line that only names one is text", last(report()).by().name().equals("NO_SIGN_OF_AGENT"));
        commit(repo, "feat: with more trailers", good + "Signed-off-by: Pat <pat@example.com>\n");
        check("audit: other trailers beside a record are fine", last(report()).by() == Audit.By.AGENT);
        git(repo, "config", "core.commentChar", "A");
        check("audit: this computer's comment sign does not hide a record", last(report()).by() == Audit.By.AGENT);
        git(repo, "config", "--unset", "core.commentChar");
    }

    private static void counts(Path repo) throws IOException {
        fresh(repo, "feature/counts");
        commit(repo, "feat: a", record(PASSED, "3 commands; guard refused 1, asked a person 0", CLEAN));
        String second = commit(repo, "feat: b", record(PASSED, "8 commands; guard refused 2, asked a person 1", "tests switched off 2; secret checks waived 0; guardrail files changed 0"));
        commit(repo, "feat: c", record(PASSED, "9 commands; guard refused 2, asked a person 1", "tests switched off 0; secret checks waived 1; guardrail files changed 0"));
        commit(repo, "feat: d", record("TREE", "session abcd1234", PASSED, "1 commands; guard refused 1, asked a person 0",
                "tests switched off 0; secret checks waived 0; guardrail files changed 4"));
        Audit.Report r = report();
        check("audit: switched-off tests, waived checks, guardrail files, approval, and refusals last: " + looks(r),
                looks(r).equals(List.of("tests-off", "secret-waived", "guardrail", "approval-unknown", "refused")));
        check("audit: a session's counts run on, so they are not added up: " + r.looks().get(4).title(),
                r.looks().get(4).title().equals("For information: the guard refused 3 calls") && r.looks().get(4).ids().size() == 3
                        && r.answers().get(5).answer().startsWith("10 shell commands in 2 sessions"));
        check("audit: a refusal is the guard at work, not a fault", r.looks().get(4).sign().equals("i") && r.looks().get(4).why().startsWith("The guard did its work."));
        check("audit: each look names its commits", r.looks().get(0).ids().equals(List.of(second)));
        fresh(repo, "feature/refused");
        commit(repo, "feat: refused once", record(PASSED, "3 commands; guard refused 1, asked a person 0", CLEAN));
        Path info = repo.resolve(".git/info.html");
        check("audit: a refusal alone marks no commit and asks for no look", run(repo, "audit", "main..HEAD", "--no-host", "--html", info.toString()) == 0
                && said.contains("\n ok  ") && said.contains(" i  For information: the guard refused 1 call") && Files.readString(info).contains("sign info"));
        check("audit: twelve answers, each with its source; what is not recorded is said so: " + r.answers().size(), r.answers().size() == 12
                && r.answers().stream().allMatch(a -> !a.source().isEmpty()) && r.answers().get(8).known().equals("no") && r.answers().get(2).known().equals("no")
                && r.answers().get(2).source().equals("not known") && r.limits().get(0).contains("cannot prove"));
        check("audit: the ticket of the subject, as typed", r.answers().get(0).answer().startsWith("No ticket is named")
                && last(r).notes().equals(List.of("4 guardrail files changed")));
        fresh(repo, "feature/PAY-9-ticket");
        commit(repo, "feat(PAY-7): one", "");
        commit(repo, "feat: two", "");
        check("audit: tickets of subjects and branch: " + report().answers().get(0).answer(),
                report().answers().get(0).answer().startsWith("PAY-7, PAY-9, named in 1 of 2 commit subjects."));
        check("audit: the branch stood on names no ticket of a range that ends elsewhere", Audit.report("main..HEAD~1", null).answers().get(0).answer().startsWith("PAY-7, named in 1 of 1 commit subject."));
    }

    // A count may be missing for some commits and there for others: the numbers are then not all of them. A commit whose session
    // is not known (Copilot) is a commit here, never a session.
    private static void unknownCounts(Path repo) throws IOException {
        fresh(repo, "feature/unknown-counts");
        String none = "commands not known; guard refusals and questions not known";
        commit(repo, "feat: a", record(PASSED, "2 commands; guard refused 1, asked a person 0", CLEAN));
        String said = "2 shell commands in 1 session, counted up to the last commit here. ", rest = "The commands themselves are not in the commits.";
        String refused = "The guard refused 1 call; none needed a person's yes in these sessions. ", after = "The calls themselves are not in the commits.";
        Audit.Report r = report();
        check("audit: with every count known, none is said to be missing: " + r.answers().get(5).answer() + r.answers().get(6).answer(),
                r.answers().get(5).answer().equals(said + rest) && r.answers().get(6).answer().equals(refused + after));
        commit(repo, "feat: b", record(PASSED, none, CLEAN));
        r = report();
        check("audit: a later commit of a counted session whose count is not known is said: " + r.answers().get(5).answer(),
                r.answers().get(5).answer().equals(said + "For 1 of the commits here the number is not known. " + rest));
        check("audit: and so are its refusals and questions: " + r.answers().get(6).answer(),
                r.answers().get(6).answer().equals(refused + "For 1 of the commits here the numbers are not known. " + after));
        for (String subject : new String[] {"feat: c", "feat: d"}) {
            commit(repo, subject, record("TREE", "session not known", PASSED, none, CLEAN).replace("claude-code 2.1.4", "copilot, version not known"));
        }
        r = report();
        check("audit: commits with no session known are counted as commits, not as sessions: " + r.answers().get(5).answer(),
                r.answers().get(5).answer().equals(said + "For 3 of the commits here the number is not known. " + rest));
        check("audit: and for refusals and questions: " + r.answers().get(6).answer(),
                r.answers().get(6).answer().equals(refused + "For 3 of the commits here the numbers are not known. " + after));
    }

    // What a report said that misled, from the reading of saved runs: a red run, a question nobody answered, a deleted test, a
    // pass that documents came after, and a rule that was written down.
    private static void truth(Path repo) throws IOException {
        fresh(repo, "feature/red");
        commit(repo, "feat: red", record("failed on other files", QUIET, CLEAN));
        Audit.Report r = report();
        check("audit: a red run is not said as a pass is: " + last(r).tests() + looks(r), last(r).tests().name().equals("FAILED_BEFORE")
                && looks(r).equals(List.of("failed-before", "approval-unknown")) && r.looks().get(0).sign().equals("!!"));
        check("audit: a red run is counted: " + r.verdict(), r.verdict().startsWith("1 commit: 1 by an AI agent, 1 with failed tests. "));
        check("audit: a red run shows in the answers: " + r.answers().get(7).answer(), r.answers().get(7).answer().contains("The last test run before 1 of them had failed."));
        String text = AuditPage.text(r), page = html(repo);
        check("audit: a red run carries the sign of a failure: " + text, text.contains("\n !!  ") && text.contains("last test run failed") && page.contains("sign bad")
                && page.contains("last test run failed"));

        fresh(repo, "feature/asked");
        commit(repo, "feat: a", record(PASSED, "4 commands; guard refused 0, asked 1 (build file), allowed 1", CLEAN));
        commit(repo, "feat: b", record(PASSED, "6 commands; guard refused 0, asked 3 (build file, branch change), allowed 1", CLEAN));
        r = report();
        String answer = r.answers().get(6).answer();
        check("audit: what needed a yes, and how it ended: " + answer, last(r).by() == Audit.By.AGENT && answer.startsWith("The guard refused 0 calls. 3 calls needed a person's yes "
                + "in these sessions (build file, branch change): 1 allowed, 2 not allowed.") && !answer.contains("asked a person"));
        fresh(repo, "feature/asked-old");
        commit(repo, "feat: a", record(PASSED, "4 commands; guard refused 1, asked a person 2", CLEAN));
        commit(repo, "feat: b", record("TREE", "session abcd1234", PASSED, "4 commands; guard refused 0, asked 1 (network), allowed not known", CLEAN));
        answer = report().answers().get(6).answer();
        check("audit: a line from before says that the outcome is not recorded: " + answer, answer.startsWith("The guard refused 1 call. 3 calls needed a person's yes in these sessions "
                + "(network): outcome not recorded for 2, not known for 1.") && !answer.contains("asked a person"));
        fresh(repo, "feature/asked-old");
        commit(repo, "feat: a", record(PASSED, "4 commands; guard refused 0, asked a person 1", CLEAN));
        answer = report().answers().get(6).answer();
        check("audit: an old line alone: " + answer, answer.startsWith("The guard refused 0 calls. 1 call needed a person's yes in these sessions: outcome not recorded."));
        for (String run : new String[] {"4 commands; guard refused 0, asked 1 (rm -rf /), allowed 0", "4 commands; guard refused 0, asked 1 (), allowed 0",
                "4 commands; guard refused 0, asked 1, allowed 0"}) {
            fresh(repo, "feature/asked-typed");
            commit(repo, "feat: typed", record(PASSED, run, CLEAN));
            check("audit: a kind the kit does not write is not read: " + run, last(report()).by() == Audit.By.INVALID);
        }

        fresh(repo, "feature/only-docs");
        commit(repo, "feat: a", record("passed; only documents changed since", QUIET, CLEAN));
        r = report();
        check("audit: a pass that documents came after stands, and is said so: " + last(r).tests() + looks(r) + r.verdict(), last(r).tests().name().equals("DOCS_SINCE")
                && looks(r).equals(List.of("approval-unknown")) && AuditPage.text(r).contains("passed; only documents changed since") && AuditPage.text(r).contains("\n ok  ")
                && r.verdict().startsWith("1 commit: 1 by an AI agent, passed before only its documents changed. ") && r.answers().get(7).answer().contains("1 more had passed before only documents changed."));

        fresh(repo, "feature/deleted");
        write(repo, "test/old.test.js", "test('old', () => {})\n");
        write(repo, "test/moved.test.js", "test('moved', () => {\n  one()\n  two()\n})\n");
        git(repo, "add", "-A");
        git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "test: two\n\n" + record(out(repo, "write-tree"), "session 1234abcd", PASSED, QUIET, CLEAN));
        git(repo, "rm", "-q", "test/old.test.js");
        git(repo, "mv", "test/moved.test.js", "test/named.test.js");
        git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "refactor: drop\n\n" + record(out(repo, "write-tree"), "session 1234abcd", PASSED, QUIET, CLEAN));
        r = report();
        check("audit: a deleted test file is told, as no fault: " + looks(r) + last(r).notes(), looks(r).equals(List.of("approval-unknown", "tests-deleted"))
                && r.looks().get(1).sign().equals("i") && r.looks().get(1).title().equals("For information: 1 test file deleted") && r.looks().get(1).ids().equals(List.of(last(r).id()))
                && last(r).notes().equals(List.of("test files deleted: 1")));
        text = AuditPage.text(r);
        check("audit: on its own line in the answers: " + text, text.contains("\n       - test files deleted: 1") && text.contains("\n ok  " + last(r).id().substring(0, 9)));

        fresh(repo, "feature/rules");
        String head = "# Lessons\n\nWhat people told agents in this repository, and bugs not to repeat. One line each: first the file\n"
                + "or folder, then the lesson. Agents add lines (see AGENTS.md); people correct or remove them in review.\n\n";
        write(repo, "docs/agent/lessons.md", head);
        git(repo, "add", "-A");
        git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "docs: lessons\n\n" + record(out(repo, "write-tree"), "session 1234abcd", PASSED, QUIET, CLEAN));
        check("audit: the file's own heading is no rule: " + report().answers().get(8).answer(), report().answers().get(8).known().equals("no") && !AuditPage.text(report()).contains("\n       - "));
        write(repo, "docs/agent/lessons.md", head + "- src/: sick pay is <b>half</b> \u001b[2J\n" + "- src/: " + "long ".repeat(80) + "\n");
        git(repo, "add", "-A");
        git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "docs: a rule\n\nCo-Authored-By: Claude <noreply@anthropic.com>\n");
        r = report();
        Audit.Answer rule = r.answers().get(8);
        text = AuditPage.text(r);
        List<String> listed = text.lines().filter(l -> l.startsWith("       - ")).toList();
        check("audit: the lines added to the lessons file, with commit and date: " + text, rule.known().equals("part") && !rule.answer().startsWith("Not recorded") && listed.size() == 2
                && listed.get(0).matches("       - " + last(r).id().substring(0, 9) + " [0-9]{4}-[0-9]{2}-[0-9]{2}, agent's commit: - src/: sick pay.*") && !text.replaceAll("\\s+", " ").contains("long ".repeat(60)));
        page = html(repo);
        check("audit: the JSON of the rules", run(repo, "audit", "main..HEAD", "--no-host", "--json") == 0);
        check("audit: a rule's text is shown as all text of others is", !text.contains("\u001b") && text.contains("<U+001B>") && !page.contains("<b>half") && page.contains("&lt;b&gt;half")
                && !page.contains("\u001b") && !said.contains("\u001b") && said.contains("sick pay"));
    }

    // A commit of documents alone says nothing of the code under it: where that changed after the last passing verify, the report does
    // not say that the tests had passed, whoever committed the change.
    private static void brokenThenDocuments(Path repo) throws IOException {
        Map<String, String> person = AgentRun.useEnv(Map.of("CLAUDECODE", "1", "CLAUDE_CODE_SESSION_ID", "s", "GIT_EDITOR", ":"));
        PrintStream out = System.out;
        try (PrintStream quiet = new PrintStream(java.io.OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8)) {
            System.setOut(quiet);
            for (boolean byAgent : new boolean[] {true, false}) {
                String who = byAgent ? "an agent" : "a person";
                fresh(repo, "feature/broken");
                write(repo, "src/a.js", "works\n");
                git(repo, "add", "-A");
                check("audit: verify passes before the code is broken", Verify.run() == 0);
                write(repo, "src/a.js", "broken by " + who + "\n");
                git(repo, "add", "-A");
                if (byAgent) agentCommits(repo, "feat: broken");
                else git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "feat: broken");
                write(repo, "docs/agent/lessons.md", "- src/: a note\n");
                git(repo, "add", "-A");
                agentCommits(repo, "docs: a note");
                Audit.Report r = report();
                String lessons = last(r).id(), text = AuditPage.text(r);
                check("audit: documents over code that " + who + " broke are not said to have passed: " + last(r).record().verify() + r.verdict(),
                        last(r).record().verify().equals("passed on other files") && last(r).tests() == Audit.Tests.OTHER_FILES && !r.verdict().contains("passed before")
                        && !r.answers().get(7).answer().contains("had passed before"));
                check("audit: and stand under what needs a look, with no tick: " + text, r.looks().stream().anyMatch(l -> l.kind().equals("other-files") && l.ids().contains(lessons))
                        && !text.contains("\n ok  " + lessons.substring(0, 9)));
            }
        } finally {
            System.setOut(out);
            AgentRun.useEnv(person);
        }
    }

    private static void agentCommits(Path repo, String subject) throws IOException {
        Path message = repo.resolve(".git/COMMIT_EDITMSG");
        Files.writeString(message, subject + "\n\nCo-Authored-By: Claude <noreply@anthropic.com>\n");
        GitHooks.run("commit-msg", new String[] {message.toString()}, "");
        git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-F", message.toString());
    }

    private static String html(Path repo) throws IOException {
        Path page = repo.resolve(".git/truth.html");
        check("audit: the page is written", run(repo, "audit", "main..HEAD", "--no-host", "--html", page.toString()) == 0);
        return Files.readString(page);
    }

    // A project from before the setting has none: the report says why new commits show no record.
    private static void recordOff(Path repo) throws IOException {
        fresh(repo, "feature/record-off");
        commit(repo, "feat: x", "");
        String how = " New commits get no record here: to turn it on, put commitRecord: on under audit: in .agent/sdlc.yml.";
        check("audit: with the record on, nothing is said of the setting: " + report().verdict(), !report().verdict().contains("commitRecord"));
        for (String setting : new String[] {"", "audit:\n  commitRecord: off\n"}) {
            write(repo, ".agent/sdlc.yml", RULES.replace("audit:\n  commitRecord: on\n", setting));
            Ctx.init(repo);
            check("audit: with the record missing or off, the report says how to turn it on: " + report().verdict(), report().verdict().endsWith(how)
                    && run(repo, "audit", "main..HEAD", "--no-host") == 0 && said.replaceAll("\\s+", " ").contains(how.strip()));
        }
        write(repo, ".agent/sdlc.yml", RULES);
        Ctx.init(repo);
    }

    // With no jira.projectKeys a ticket is taken only from where one is written, never a UTF-8 from the middle of a sentence.
    private static void noKeys(Path repo) throws IOException {
        fresh(repo, "feature/UTF-8-and-JKL-4-x");
        write(repo, ".agent/sdlc.yml", RULES.replace("jira:\n  projectKeys: [PAY]\n", ""));
        Ctx.init(repo);
        for (String subject : new String[] {"feat(ABC-1): one", "DEF-2: two", "[GHI-3] three", "fix!: read UTF-8 and SHA-256", "UTF-8: decode it",
                "docs: see ISO-8859 and MNO-5", "fix(SHA-256): hash", "[CVE-2026] patch", "chore(deps): bump"}) commit(repo, subject, "");
        String answer = report().answers().get(0).answer();
        check("audit: without configured keys, a ticket is taken only from where one is written: " + answer,
                answer.startsWith("ABC-1, DEF-2, GHI-3, JKL-4, named in 3 of 9 commit subjects."));
        write(repo, ".agent/sdlc.yml", RULES);
        Ctx.init(repo);
    }

    private static int run(Path repo, String... args) {
        PrintStream out = System.out, err = System.err;
        var bytes = new java.io.ByteArrayOutputStream();
        try (PrintStream to = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            System.setOut(to);
            System.setErr(to);
            return Main.run(args, "", repo);
        } finally {
            System.setOut(out);
            System.setErr(err);
            said = bytes.toString(StandardCharsets.UTF_8);
        }
    }

    // Another's text stays text: in the terminal, the page and the JSON.
    private static void text(TestRepo repos, Path repo) throws IOException {
        fresh(repo, "feature/text");
        String evil = "feat: \u001b[2J<script>alert(1)</script> \u202Egnp.exe \"'&";
        commit(repo, evil, "", "Eve' onload='x & co <eve@example.com>");
        Path page = repos.temp("sdlc-audit-page").resolve("audit.html");
        check("audit: the command ends well: " + said, run(repo, "audit", "main..HEAD", "--no-host", "--html", page.toString()) == 0);
        check("audit: the terminal shows control characters and runs none", said.contains("<U+001B>") && said.contains("<U+202E>") && !said.contains("\u001b") && !said.contains("\u202E"));
        html = Files.readString(page);
        check("audit: the page escapes every text", !html.contains("<script") && !html.contains("<img") && html.contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                && html.contains("Eve&#39; onload=&#39;x &amp; co") && html.contains("&quot;&#39;&amp;") && !html.contains("\u001b") && !html.contains("\u202E"));
        check("audit: the page needs nothing from anywhere", !html.matches("(?s).*(<script|<link|<img|<iframe|\\ssrc=\"|url\\(|@import|href=\"(?!#)).*")
                && html.contains("default-src 'none'") && html.contains("prefers-color-scheme:dark") && html.contains("@media print") && html.contains("width=device-width"));
        check("audit: an earlier page of its own is replaced", run(repo, "audit", "main..HEAD", "--no-host", "--html", page.toString()) == 0 && Files.readString(page).equals(html));
        Path other = page.resolveSibling("other.html");
        Files.writeString(other, "<p>mine</p>");
        check("audit: no other file is written over: " + said, run(repo, "audit", "--html", other.toString()) == 3 && Files.readString(other).equals("<p>mine</p>"));
        check("audit: only a .html file is written: " + said, run(repo, "audit", "--html", repo.resolve("AGENTS.md").toString()) == 3 && !Files.exists(repo.resolve("AGENTS.md")));
        if (TestRepo.linksMade(repo, "the audit page through a link")) {
            Path link = page.resolveSibling("link.html");
            Files.createSymbolicLink(link, page);
            check("audit: not through a link", run(repo, "audit", "--html", link.toString()) == 3);
        }
        check("audit: JSON", run(repo, "audit", "main..HEAD", "--no-host", "--json") == 0);
        Map<String, Object> json = Json.obj(Json.parseStrict(said));
        check("audit: the JSON holds the subject as it is, escaped", Json.str(Json.list(json.get("commits")).get(0), "subject").equals(evil) && !said.contains("\u202E")
                && Json.str(json, "verdict").startsWith("1 commit: none shows a sign of an AI agent.") && Json.list(json.get("questions")).size() == 12);
        check("audit: the record knows no sign of an agent, not a person", Json.str(Json.list(json.get("commits")).get(0), "by").equals("no_sign_of_agent")
                && !said.contains("by a person, no record") && !said.contains("a person's or") && !html.contains("by a person, no record") && !html.contains("a person&#39;s or")
                && html.contains("no sign of an agent") && Json.str(Json.list(json.get("questions")).get(3), "answer").contains("No sign of an agent: 1."));
        check("audit: each answer names a source, with no agent commit too", Json.list(json.get("questions")).stream().noneMatch(q -> Json.str(q, "source").isEmpty()));
        check("audit: an option it does not read runs nothing", run(repo, "audit", "--all") == 3 && run(repo, "audit", "a..b", "c") == 3);
        fresh(repo, "feature/many");
        for (int i = 0; i < 14; i++) commit(repo, "feat: " + i, record("not run", QUIET, CLEAN));
        check("audit: a long list of commits is cut where it needs a look, and only there", run(repo, "audit", "main..HEAD", "--no-host", "--html", page.toString()) == 0
                && said.contains("and 8 more") && Files.readString(page).contains("and 2 more</li>") && Files.readString(page).contains(">feat: 13</h3>"));
        check("audit: a row says the test result first", said.matches("(?s).*\n                not tested: verify not run \\| [^|\n]+ \\| claude-code 2\\.1\\.4.*")
                && Files.readString(page).contains("<p class=\"facts\"><span class=\"result\">not tested: verify not run</span><span><code>")
                && Files.readString(page).contains(".facts .result{color:var(--ink)}"));
    }

    // Under an agent's mark the page stays where the guard would let the agent write: our own command is no way round it.
    private static void agentPage(TestRepo repos, Path repo) throws IOException {
        fresh(repo, "feature/agent-page");
        commit(repo, "feat: one", record(PASSED, QUIET, CLEAN));
        Path outside = repos.temp("sdlc-audit-outside");
        Files.createDirectories(outside.resolve("sub"));
        Map<String, Path> refused = new java.util.LinkedHashMap<>();
        refused.put("an absolute path outside", outside.resolve("a.html"));
        refused.put("a way up and out", repo.resolve("..").resolve(outside.getFileName()).resolve("b.html"));
        refused.put("a guardrail folder", repo.resolve(".agent/c.html"));
        refused.put("a guardrail folder in other letters", repo.resolve(".Claude/d.html"));
        refused.put("the git folder", repo.resolve(".git/e.html"));
        refused.put("another git folder below", repo.resolve("vendor/.GIT/f.html"));
        if (TestRepo.linksMade(repo, "the agent's audit page through links")) {
            TestRepo.link(repo, "out.html", outside.resolve("g.html").toString());
            TestRepo.link(repo, "docs-out", outside.toString());
            TestRepo.link(repo, "docs-guard", repo.resolve(".agent").toString());
            TestRepo.link(repo, "deep", outside.resolve("sub").toString());
            TestRepo.link(repo, "gone", outside.resolve("not-there").toString());
            refused.put("a link that leads out", repo.resolve("out.html"));
            refused.put("a link in a parent folder", repo.resolve("docs-out/h.html"));
            refused.put("a link to a guardrail folder", repo.resolve("docs-guard/i.html"));
            refused.put("a way up behind a link", repo.resolve("deep").resolve("..").resolve("j.html"));
            refused.put("a link to nowhere", repo.resolve("gone/k.html"));
        }
        // a pattern of the team's own with capitals holds the page too, however the folder is typed
        write(repo, ".agent/sdlc.yml", RULES + "paths:\n  protected+: [Web/**]\n  agentWritable+: [Web/drafts/**]\n");
        refused.put("a protected pattern with capitals", repo.resolve("Web/x.html"));
        refused.put("its folder in other letters", repo.resolve("web/y.html"));
        Map<String, String> person = AgentRun.useEnv(Map.of("CLAUDECODE", "1"));
        try {
            for (Map.Entry<String, Path> no : refused.entrySet()) {
                int code = run(repo, "audit", "main..HEAD", "--no-host", "--html", no.getValue().toString());
                check("audit: an agent's page is refused in one sentence, " + no.getKey() + ": " + code + " " + said,
                        code == 3 && !Files.exists(no.getValue()) && said.strip().lines().count() == 1);
            }
            check("audit: nothing was written outside", outside.toFile().list().length == 1 && outside.resolve("sub").toFile().list().length == 0);
            for (String yes : new String[] {"report.html", "reports/new/audit.html", "vendor/../report2.html", "Web/drafts/d.html", "website/s.html"}) {
                check("audit: an agent's page inside the project is written, " + yes + ": " + said,
                        run(repo, "audit", "main..HEAD", "--no-host", "--html", repo.resolve(yes).toString()) == 0 && Files.exists(repo.resolve(yes).normalize()));
            }
        } finally {
            AgentRun.useEnv(person);
            write(repo, ".agent/sdlc.yml", RULES);
        }
        for (String name : new String[] {"a.html", "c.html"}) {
            Path where = name.equals("a.html") ? outside.resolve(name) : repo.resolve(".agent").resolve(name);
            check("audit: a person writes where they like: " + where, run(repo, "audit", "main..HEAD", "--no-host", "--html", where.toString()) == 0 && Files.exists(where));
        }
    }

    private static void ranges(Path repo) throws IOException {
        fresh(repo, "feature/range");
        String one = commit(repo, "feat: one", "");
        git(repo, "-c", "tag.gpgsign=false", "tag", "v1");
        commit(repo, "feat: two", "");
        commit(repo, "feat: three", "");
        git(repo, "-c", "tag.gpgsign=false", "tag", "v2");
        check("audit: by default this branch against the main branch", Audit.report("", null).commits().size() == 3 && Audit.report("", null).range().equals("feature/range since main"));
        check("audit: a range between two tags, and from one up to HEAD", Audit.report("v1..v2", null).commits().size() == 2 && Audit.report(one, null).commits().size() == 2
                && Audit.report("v1..", null).commits().size() == 2 && Audit.report("v1..v2", null).commits().get(0).subject().equals("feat: two"));
        for (String bad : new String[] {"nothing", "main...HEAD", "-all", "main..--all"}) check("audit: no range: " + bad, throwsUsage(() -> Audit.report(bad, null)));
        check("audit: an empty range says so", Audit.report("HEAD..HEAD", null).verdict().equals("No commits in this range."));

        List<String> started = new ArrayList<>();
        Proc.watch(cmd -> started.add(cmd.get(0)));
        try {
            Audit.report("", null);
        } finally {
            Proc.watch(null);
        }
        check("audit: a few git processes, whatever the number of commits: " + started.size(), started.size() <= 10);
    }

    private static final String APPROVES = "APPROVED", FINE = "{\"name\":\"build\",\"status\":\"COMPLETED\",\"conclusion\":\"SUCCESS\"}";

    private static void merge(Path repo, String branch) {
        git(repo, "-c", "core.hooksPath=/dev/null", "merge", "-q", "--no-ff", "-m", "Merge branch '" + branch + "'", branch);
    }

    private static void file(Path repo, String path, String text, String message) throws IOException {
        write(repo, path, text);
        git(repo, "add", "-A");
        git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", message);
    }

    // A merge is a change to approve, and to read, where it holds lines that neither side has.
    private static void merges(Path repo) throws IOException {
        String lines = "1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n11\n12\n";
        fresh(repo, "feature/merges");
        file(repo, "both.txt", lines, "chore: both");
        git(repo, "switch", "-q", "-C", "feature/other");
        file(repo, "both.txt", lines.replace("12\n", "twelve\n"), "feat: the other side");
        git(repo, "switch", "-q", "feature/merges");
        file(repo, "both.txt", lines.replace("1\n2\n", "one\n2\n"), "feat: this side");
        merge(repo, "feature/other");
        Audit.Report r = report();
        check("audit: a merge of both sides of one file changes nothing itself: " + looks(r), last(r).merge() && !last(r).changes() && !looks(r).contains("merge"));
        String side = out(repo, "rev-parse", "HEAD^1"), clean = last(r).id();
        r = Audit.report("", gh(pull(1, "OPEN", side, List.of(node(side, "pat"), node(out(repo, "rev-parse", "HEAD^2"), "pat"), node(out(repo, "rev-parse", "HEAD~2"), "pat")),
                List.of(review("ann", APPROVES, side)))));
        check("audit: nor does it cover a last commit that changes nothing itself: " + r.looks(), r.verdict().contains("Approval not known: the last commits")
                && r.looks().stream().anyMatch(l -> l.kind().equals("approval-unknown") && l.ids().equals(List.of(clean))));
        git(repo, "reset", "-q", "--hard", "HEAD~1");
        git(repo, "merge", "-q", "--no-ff", "--no-commit", "feature/other");
        file(repo, "src/slipped.js", "slipped in\n", "Merge branch 'feature/other'");
        r = report();
        check("audit: a merge with changes of its own needs a look and is something to approve: " + looks(r), last(r).changes() && looks(r).get(0).equals("merge")
                && r.looks().get(0).ids().equals(List.of(last(r).id())));
        String merge = last(r).id(), before = out(repo, "rev-parse", "HEAD~1");
        r = Audit.report("HEAD~1..HEAD", gh(pull(1, "OPEN", before, List.of(node(before, "pat")), List.of(review("ann", APPROVES, before)))));
        check("audit: an approval of the commit before such a merge does not cover it: " + r.verdict(), r.verdict().contains("Approval not known: the last commits")
                && r.looks().stream().anyMatch(l -> l.kind().equals("approval-unknown") && l.ids().contains(merge)));
        // a range of one merge: there is something to approve only where the merge brings lines of its own
        String one = out(repo, "rev-parse", "HEAD~1"), main = out(repo, "rev-parse", "main");
        for (String[] c : new String[][] {{one + "^{tree}", "Merge commits only"}, {"HEAD^{tree}", "Approval not known"}}) {
            String made = out(repo, "commit-tree", c[0], "-p", one, "-p", main, "-m", "Merge branch 'main'");
            r = Audit.report(one + ".." + made, gh(pull(1, "OPEN", one, List.of(node(one, "pat")), List.of(review("ann", APPROVES, one)))));
            check("audit: a range of one merge, " + c[1] + ": " + r.verdict(), r.commits().size() == 1 && r.verdict().contains(c[1]));
        }
    }

    // The merge commit that GitHub names is covered by the approval only where it holds no lines of its own.
    private static void landed(Path repo) throws IOException {
        fresh(repo, "feature/landed");
        String head = commit(repo, "feat: one", record(PASSED, QUIET, CLEAN)), main = out(repo, "rev-parse", "main");
        Map<String, Object> pull = pull(1, "MERGED", head, List.of(node(head, "pat")), List.of(review("ann", APPROVES, head)));
        for (String how : new String[] {"a clean merge", "a squash", "a merge with a line of its own"}) {
            git(repo, "switch", "-q", "-C", "feature/onto", main);
            git(repo, "merge", "-q", how.equals("a squash") ? "--squash" : "--no-ff", "--no-commit", head);
            boolean own = how.endsWith("own");
            if (own) write(repo, "src/slipped.js", "slipped in\n");
            git(repo, "add", "-A");
            git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "Merge #1, " + how);
            String landed = out(repo, "rev-parse", "HEAD");
            pull.put("mergeCommit", Map.of("oid", landed));
            // GitHub links the commit to the pull request by the query too, or does not
            for (String linked : new String[] {"", landed}) {
                pull.put("landed", linked);
                Audit.Report r = Audit.report("main..HEAD", gh(pull));
                check("audit: the merge commit of a pull request, " + how + ": " + r.verdict() + r.looks(), !own ? r.verdict().contains("Approved on GitHub by @ann") && !looks(r).contains("approval-unknown")
                        : r.verdict().endsWith(" Approval not known: the merge of #1 changes files itself.") && r.answers().get(2).known().equals("part")
                                && r.looks().stream().anyMatch(l -> l.kind().equals("approval-unknown") && l.ids().equals(List.of(landed))));
            }
            pull.put("landed", "");
            if (how.equals("a squash")) unjudged(head, landed);
            if (own) released(pull, head, landed);
        }
    }

    // A pull request that cannot be judged leaves its squash not known: an author with no account, more commits or more reviews than were given.
    private static void unjudged(String head, String landed) {
        List<Map<String, Object>> reviews = List.of(review("ann", APPROVES, head)), named = List.of(node(head, "pat"));
        for (Map<String, Object> odd : List.of(pull(1, "MERGED", head, List.of(node(head, "")), reviews), more(pull(1, "MERGED", head, named, reviews), "commits"),
                more(pull(1, "MERGED", head, named, reviews), "reviews"))) {
            odd.put("mergeCommit", Map.of("oid", landed));
            Audit.Report r = Audit.report("main..HEAD", gh(odd));
            check("audit: a squash of a pull request that cannot be judged is not known: " + r.verdict() + r.looks(), r.verdict().endsWith(" Approval not known.")
                    && r.answers().get(2).known().equals("no") && !looks(r).contains("approval"));
        }
    }

    // Another pull request lists the merge, as a release from develop to main does: only an approval of one that lists it covers the merge.
    private static void released(Map<String, Object> pull, String head, String landed) {
        List<Map<String, Object>> listed = List.of(node(head, "pat"), node(landed, "pat"));
        for (String state : new String[] {"OPEN", "CLOSED"}) {
            Audit.Report r = Audit.report("main..HEAD", gh(pull, pull(2, state, landed, listed, List.of())));
            check("audit: a release pull request that nobody approved, " + state + ", covers no merge with lines of its own: " + r.verdict(),
                    r.verdict().endsWith(" Approval not known: the merge of #1 changes files itself.") && r.answers().get(2).known().equals("part"));
        }
        Map<String, Object> release = pull(2, "OPEN", landed, listed, List.of(review("ann", APPROVES, landed)));
        for (Audit.Report r : List.of(Audit.report("main..HEAD", gh(pull, release)), Audit.report("main..HEAD", gh(pull, pull(3, "CLOSED", landed, listed, List.of()), release)))) {
            check("audit: a release pull request that was approved covers the merge it lists, beside one that was not: " + r.verdict() + r.looks(),
                    r.verdict().contains("Approved on GitHub") && !looks(r).contains("approval-unknown") && r.answers().get(2).known().equals("yes"));
        }
        Map<String, Object> twin = pull(3, "MERGED", head, List.of(node(head, "pat")), List.of(review("ann", APPROVES, head)));
        twin.put("mergeCommit", Map.of("oid", landed));
        Audit.Report r = Audit.report("main..HEAD", gh(pull, twin));
        check("audit: the merge commit of two approved pull requests that neither lists: " + r.verdict(), r.verdict().endsWith(" Approval not known: the merge of #3, #1 changes files itself."));
    }

    // A merge inside the branch, with lines of its own, is one of the pull request's commits: it was reviewed with them.
    private static void inner(Path repo) throws IOException {
        fresh(repo, "feature/side");
        String side = commit(repo, "feat: side", "");
        fresh(repo, "feature/inner");
        String first = commit(repo, "feat: one", "");
        git(repo, "merge", "-q", "--no-ff", "--no-commit", side);
        write(repo, "src/resolved.js", "r\n");
        git(repo, "add", "-A");
        git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "Merge side");
        String head = out(repo, "rev-parse", "HEAD");
        Audit.Report r = Audit.report("main..HEAD", gh(pull(1, "OPEN", head, List.of(node(first, "pat"), node(side, "pat"), node(head, "pat")), List.of(review("ann", APPROVES, head)))));
        check("audit: a merge of the pull request's own is approved with it: " + r.verdict(), r.verdict().contains("Approved on GitHub by @ann") && r.answers().get(2).known().equals("yes"));
    }

    // A fixup leaves the record of one commit on the changes of two: the counts are the record's own, and the report says so.
    private static void counted(Path repo) throws IOException {
        fresh(repo, "feature/counted");
        write(repo, "test/a.test.js", "it.skip('refunds', () => {});\n");
        commit(repo, "feat: both", record(PASSED, QUIET, CLEAN));
        Audit.Report r = report();
        String footer = AuditPage.text(r).replaceAll("\\s+", " ");
        check("audit: the counts of a record are not claimed as the commit's: " + r.answers().get(9).answer(), r.answers().get(9).answer().contains("a fixup or a squash can leave them short")
                && footer.contains("A record's counts are of what was staged when it was written"));
    }

    // Histories made at random: the numbers of the first sentence are git's own, also of merges that carry an agent's mark.
    private static void random(Path repo) throws IOException {
        java.util.Random random = new java.util.Random(7);
        for (int history = 0; history < 6; history++) {
            fresh(repo, "feature/random");
            int agents = 0;
            for (int n = 0; n < 5; n++) {
                boolean agent = random.nextBoolean();
                if (random.nextBoolean()) commit(repo, "feat: " + n, agent ? record(PASSED, QUIET, CLEAN) : "");
                else {
                    git(repo, "switch", "-q", "-C", "feature/side");
                    commit(repo, "feat: side " + n, "");
                    git(repo, "switch", "-q", "feature/random");
                    git(repo, "-c", "core.hooksPath=/dev/null", "merge", "-q", "--no-ff", "-m", "Merge side " + n + (agent ? "\n\nCo-Authored-By: Claude <noreply@anthropic.com>" : ""), "feature/side");
                }
                if (agent) agents++;
            }
            String all = out(repo, "rev-list", "--count", "main..HEAD"), merges = out(repo, "rev-list", "--merges", "--count", "main..HEAD");
            String start = Audit.report("main..HEAD", null).verdict();
            check("audit: history " + history + " is counted as git counts it, " + all + " and " + merges + ": " + start, start.startsWith(all + (all.equals("1") ? " commit" : " commits")
                    + (merges.equals("0") ? "" : merges.equals("1") ? " (1 a merge)" : " (" + merges + " merges)") + ": ")
                    && start.contains(agents == 0 ? "none shows a sign" : agents + " by an AI agent"));
        }
    }

    // A squash copies whole records into the body: they are of other commits, and no forgery.
    private static void joined(Path repo) throws IOException {
        String good = record(PASSED, QUIET, CLEAN);
        String[][] cases = {
                {"2 commits", "* feat: a\n\n" + good + "\n* feat: b\n\n" + good},
                {"2 commits", good + "\nmore text\n\n" + good},
                {"1 commit", good + "\nCo-authored-by: Bob <bob@example.com>\n"}};
        for (String[] c : cases) {
            fresh(repo, "feature/joined");
            commit(repo, "feat: squashed (#1)", c[1]);
            Audit.Report r = report();
            check("audit: a squash is told from a forged record, " + c[0] + ": " + last(r), last(r).by().name().equals("JOINED") && last(r).record() == null
                    && looks(r).get(0).equals("joined") && r.looks().get(0).sign().equals("!") && !looks(r).contains("invalid")
                    && last(r).notes().get(0).equals("joined from " + c[0] + "; their records say nothing about these files")
                    && r.verdict().contains("1 by an AI agent, with no test result for its files.") && r.answers().get(3).answer().contains("several commits joined: 1."));
        }
    }

    // What keeps the report from the whole range is said first; nothing this repository holds turns a record into another.
    private static void partly(TestRepo repos, Path repo) throws IOException {
        fresh(repo, "feature/partly");
        String one = commit(repo, "feat: one", record("failed on the files of this commit", QUIET, CLEAN)), two = commit(repo, "feat: two", "");
        String other = out(repo, "commit-tree", one + "^{tree}", "-p", one + "^", "-m", "feat: nothing to see");
        git(repo, "replace", one, other);
        check("audit: a replaced commit is read as it is: " + report().verdict(), report().verdict().contains("with failed tests"));
        git(repo, "replace", "-d", one);
        Path grafts = repo.resolve(".git/info/grafts");
        Files.writeString(grafts, two + " " + out(repo, "rev-parse", "main") + "\n");
        check("audit: grafts are said first: " + report().verdict(), report().verdict().startsWith("Not all of the range may be seen: grafts change"));
        Files.delete(grafts);
        Path shallow = repo.resolve(".git/shallow");
        Files.writeString(shallow, one + "\n");
        check("audit: a shallow checkout is said first: " + report().verdict(), report().verdict().startsWith("Not all of the range may be seen: this checkout is shallow"));
        Files.delete(shallow);
        check("audit: a whole checkout warns of nothing: " + report().verdict(), report().verdict().startsWith("2 commits: "));
        check("audit: a range written backwards is called so: " + Audit.report("HEAD..main", null).verdict(),
                Audit.report("HEAD..main", null).verdict().equals("No commits in this range: main is already part of HEAD. Was the range written backwards?"));
    }

    private static void smaller(TestRepo repos, Path repo) throws IOException {
        fresh(repo, "feature/smaller");
        commit(repo, "feat: unknown checks", record(PASSED, QUIET, "not known"));
        Audit.Report r = report();
        check("audit: what was switched off not being known needs a look, and gets no tick: " + looks(r), looks(r).get(0).equals("checks-not-known")
                && AuditPage.text(r).contains("\n  !  "));
        fresh(repo, "feature/refused");
        String base = out(repo, "rev-parse", "HEAD");
        commit(repo, "feat: later", record(PASSED, "9 commands; guard refused 5, asked a person 0", CLEAN));
        git(repo, "switch", "-q", "-C", "feature/earlier", base);
        commit(repo, "feat: earlier", record(PASSED, "3 commands; guard refused 2, asked a person 0", CLEAN));
        git(repo, "switch", "-q", "feature/refused");
        merge(repo, "feature/earlier");
        r = report();
        check("audit: one count of refusals everywhere: " + r.looks() + r.answers().get(6).answer(), r.looks().stream().anyMatch(l -> l.title().endsWith("refused 5 calls"))
                && r.answers().get(6).answer().startsWith("The guard refused 5 calls"));
        fresh(repo, "feature/who");
        for (String who : new String[] {"claude[bot] <209825114+claude[bot]@users.noreply.github.com>", "Copilot <198982749+Copilot@users.noreply.github.com>"}) {
            commit(repo, "feat: x", "", who);
            check("audit: an agent as the author: " + who, last(report()).by().name().equals("UNRECORDED"));
        }
        commit(repo, "feat: x", "Co-authored-by: gemini-cli <218195315+gemini-cli@users.noreply.github.com>\n");
        check("audit: Gemini as a co-author", last(report()).by().name().equals("UNRECORDED"));
        write(repo, "src/empty.js", "x\n");
        git(repo, "add", "-A");
        git(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "--allow-empty-message", "-m", "");
        check("audit: a commit with no subject says so", last(report()).subject().equals("(no subject)"));
        check("audit: the page says what verify, guardrail files and a hook are", AuditPage.text(report()).contains("Guardrail files are the rules")
                && AuditPage.text(report()).replaceAll("\\s+", " ").contains("A merge that drops one side's change is not seen."));
        Path dir = repos.temp("sdlc-audit-write"), page = dir.resolve("a.html");
        Files.writeString(page, "<!-- notes --><meta name=\"generator\" content=\"sdlc audit\">mine");
        check("audit: a file that only names the command is not its page: " + said, run(repo, "audit", "--no-host", "--html", page.toString()) == 3
                && Files.readString(page).endsWith("mine"));
        Files.delete(page);
        check("audit: written, and nothing left beside it: " + said, run(repo, "audit", "--no-host", "--html", page.toString()) == 0 && dir.toFile().list().length == 1);
        String first = Files.readString(page);
        if (page.toFile().setWritable(false) && !Files.isWritable(page)) {
            check("audit: a page made read-only is left: " + said, run(repo, "audit", "main..HEAD~1", "--no-host", "--html", page.toString()) == 3
                    && Files.readString(page).equals(first));
            page.toFile().setWritable(true);
        }
        if (dir.toFile().setWritable(false) && !Files.isWritable(dir)) {
            check("audit: where the new page cannot be written, the old one stays: " + said, run(repo, "audit", "main..HEAD~1", "--no-host", "--html", page.toString()) == 3
                    && said.contains("what was there is unchanged") && Files.readString(page).equals(first));
        }
        dir.toFile().setWritable(true);
    }

    // ---- what GitHub says ----

    private static Map<String, Object> map(String json) {
        return Json.obj(Json.parseStrict(json));
    }

    private static Map<String, Object> node(String id, String login) {
        return map("{\"commit\":{\"oid\":\"" + id + "\",\"authors\":{\"totalCount\":1,\"nodes\":[{\"email\":\"a@example.com\",\"user\":" + (login.isEmpty() ? "null" : "{\"login\":\"" + login + "\"}") + "}]}}}");
    }

    private static Map<String, Object> review(String login, String state, String at) {
        return review(login, state, at, "MEMBER", "User");
    }

    private static Map<String, Object> review(String login, String state, String at, String role, String kind) {
        return map("{\"state\":\"" + state + "\",\"authorAssociation\":\"" + role + "\",\"author\":{\"__typename\":\"" + kind + "\",\"login\":\"" + login + "\"},\"commit\":{\"oid\":\"" + at + "\"}}");
    }

    private static Map<String, Object> pull(int number, String state, String head, List<Map<String, Object>> commits, List<Map<String, Object>> reviews, String... checks) {
        return map("{\"number\":" + number + ",\"state\":\"" + state + "\",\"headRefOid\":\"" + head + "\",\"mergeCommit\":null,\"author\":{\"login\":\"pat\"},\"commits\":{\"totalCount\":"
                + commits.size() + ",\"nodes\":" + Json.write(commits) + "},\"reviews\":{\"totalCount\":" + reviews.size() + ",\"nodes\":" + Json.write(reviews)
                + "},\"tip\":{\"nodes\":[{\"commit\":{\"statusCheckRollup\":{\"contexts\":{\"totalCount\":" + checks.length + ",\"nodes\":[" + String.join(",", checks) + "]}}}}]}}");
    }

    private static Proc said(Object repository) {
        return new Proc(0, Json.write(Map.of("data", Map.of("repository", repository))), "");
    }

    /** gh as it answers: the list, then GraphQL by commit and by number. A commit is linked to the pull requests that hold it. */
    private static Ci.Gh gh(Map<?, ?>... pulls) {
        return args -> {
            if (args[1].equals("list")) {
                return new Proc(0, Json.write(java.util.Arrays.asList(pulls)), "");
            }
            Map<String, Object> repository = new java.util.LinkedHashMap<>(Map.of("nameWithOwner", "o/r"));
            for (String arg : args) {
                if (!arg.matches("c[0-9]+=[0-9a-f]+")) continue;
                String[] c = arg.split("=");
                List<Object> in = new ArrayList<>();
                for (Map<?, ?> p : pulls) {
                    if (Json.write(p.get("commits")).contains(c[1]) || c[1].equals(p.get("headRefOid")) || c[1].equals(p.get("landed"))) {
                        in.add(Map.of("number", p.get("number"), "baseRepository", Map.of("nameWithOwner", p.containsKey("repo") ? p.get("repo") : "o/r")));
                    }
                }
                repository.put(c[0], Map.of("associatedPullRequests", Map.of("nodes", in)));
            }
            for (Map<?, ?> p : pulls) repository.put("p" + Json.str(p, "number"), p);
            return said(repository);
        };
    }

    private static void host(Path repo) throws IOException {
        fresh(repo, "feature/host");
        String first = commit(repo, "feat: one", record(PASSED, QUIET, CLEAN)), head = commit(repo, "feat: two", record(PASSED, QUIET, CLEAN));
        List<Map<String, Object>> commits = List.of(node(first, "pat"), node(head, "bob"));
        Map<String, Object> ann = review("ann", APPROVES, head);
        Audit.Report r = Audit.report("", gh(pull(5, "OPEN", head, commits, List.of(ann, review("ann", "COMMENTED", head)), FINE)));
        check("audit: approved, said as GitHub shows it: " + r.verdict() + looks(r), r.verdict().endsWith(" Approved on GitHub by @ann (member), who is not the author.")
                && r.looks().isEmpty() && r.answers().get(2).answer().equals("Approved on GitHub by @ann (member), who is not the author. #5 approved on GitHub by @ann (member).")
                && r.answers().get(2).known().equals("yes") && r.answers().get(7).answer().contains("of #5: 1 passed (build)."));
        Object[][] none = {
                {"nobody", List.of(), "nobody has approved it"},
                {"the one who opened it", List.of(review("pat", APPROVES, head)), "@pat approved their own work"},
                {"an author of a commit", List.of(review("Bob", APPROVES, head)), "approved their own work"},
                {"an earlier commit", List.of(review("ann", APPROVES, first)), "@ann approved " + first.substring(0, 9) + ", not the last commit"},
                {"a bot by its name", List.of(review("dependabot[bot]", APPROVES, head)), "is a bot"},
                {"a bot by GitHub's word", List.of(review("github-actions", APPROVES, head, "NONE", "Bot")), "@github-actions is a bot"},
                {"a bot of gates.botAccounts", List.of(review("CI-Helper", APPROVES, head)), "@CI-Helper is a bot"},
                {"a stranger", List.of(review("eve", APPROVES, head, "NONE", "User")), "GitHub shows no role of theirs"},
                {"a past contributor", List.of(review("eve", APPROVES, head, "CONTRIBUTOR", "User")), "GitHub shows no role of theirs"},
                {"changes asked for", List.of(ann, review("cy", "CHANGES_REQUESTED", head)), "@cy asked for changes"},
                {"an approval taken back", List.of(ann, review("ann", "DISMISSED", head)), "nobody has approved it"}};
        for (Object[] c : none) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> reviews = (List<Map<String, Object>>) c[1];
            r = Audit.report("", gh(pull(5, "OPEN", head, commits, reviews)));
            check("audit: no approval found, " + c[0] + ": " + r.verdict() + r.looks(), r.verdict().endsWith(" No approval found on GitHub.")
                    && looks(r).equals(List.of("approval")) && r.looks().get(0).why().contains((String) c[2]) && r.looks().get(0).ids().size() == 2);
        }
        Object[][] aside = {{"troll", "NONE", "User", "no role in this project"}, {"coderabbitai", "NONE", "Bot", "a bot"}, {"ci-helper", "MEMBER", "User", "a bot"}};
        for (Object[] c : aside) {
            r = Audit.report("", gh(pull(5, "OPEN", head, commits, List.of(ann, review((String) c[0], "CHANGES_REQUESTED", head, (String) c[1], (String) c[2])))));
            check("audit: changes asked for by " + c[0] + " are named and stop nothing: " + r.verdict() + r.answers().get(2).answer(), r.verdict().contains("Approved on GitHub by @ann")
                    && r.answers().get(2).answer().contains("@" + c[0] + " asked for changes, which does not stop an approval: " + c[3]));
        }
        r = Audit.report("", gh(pull(5, "MERGED", head, commits, List.of(ann, review("cy", "CHANGES_REQUESTED", head)))));
        check("audit: a member's asked changes cancel the approvals of a merged pull request too: " + r.verdict(), r.verdict().endsWith(" No approval found on GitHub."));
        Map<String, Object> based = pull(5, "OPEN", head, commits, List.of(ann));
        based.put("baseRefName", "develop");
        r = Audit.report("", gh(based));
        check("audit: the branch a pull request goes into is named with its approval: " + r.verdict(), r.verdict().endsWith(" by @ann (member, into develop), who is not the author.")
                && r.answers().get(2).answer().contains("#5 approved on GitHub by @ann (member, into develop)."));
        Map<String, Object> many = node(first, "pat");
        Json.obj(Json.at(many, "commit.authors")).put("totalCount", 11);
        r = Audit.report("", gh(pull(5, "OPEN", head, List.of(many, node(head, "bob")), List.of(ann))));
        check("audit: a commit with more authors than GitHub gave: " + r.verdict(), r.verdict().endsWith(" Approval not known."));
        r = Audit.report("", gh(pull(5, "CLOSED", head, commits, List.of(ann))));
        check("audit: a pull request closed without a merge approves nothing: " + r.looks(), r.verdict().endsWith(" No approval found on GitHub.")
                && r.looks().get(0).why().contains("closed without a merge"));
        r = Audit.report("", gh(pull(5, "MERGED", head, commits, List.of(ann)), pull(6, "OPEN", head, commits, List.of(review("cy", "CHANGES_REQUESTED", head)))));
        check("audit: changes asked for on another open pull request beat an approval: " + r.verdict(), r.verdict().endsWith(" No approval found on GitHub.")
                && r.looks().get(0).why().contains("#6: @cy asked for changes"));
        r = Audit.report("", gh(pull(5, "MERGED", head, commits, List.of(ann)), pull(6, "CLOSED", head, commits, List.of(review("cy", "CHANGES_REQUESTED", head)),
                run("build", "ci", "2026-01-01T10:00:00Z", "FAILURE"))));
        check("audit: a pull request closed without a merge neither blocks an approval nor shows its checks: " + r.verdict() + r.looks(),
                r.verdict().contains("Approved on GitHub by @ann") && r.looks().isEmpty());
        Object[][] unsure = {
                {"an author GitHub names no account for", pull(5, "OPEN", head, List.of(node(first, ""), node(head, "bob")), List.of(ann)), "whether @ann is an author"},
                {"a reviewer of no known kind", pull(5, "OPEN", head, commits, List.of(review("ann", APPROVES, head, "MEMBER", "Mannequin"))), "what kind of account @ann is"},
                {"more commits than were given", more(pull(5, "OPEN", head, commits, List.of(ann)), "commits"), "only some of its commits"},
                {"more reviews than were given", more(pull(5, "OPEN", head, commits, List.of(ann)), "reviews"), "only some of its reviews"}};
        for (Object[] c : unsure) {
            @SuppressWarnings("unchecked")
            Map<String, Object> one = (Map<String, Object>) c[1];
            r = Audit.report("", gh(one));
            check("audit: approval not known, " + c[0] + ": " + r.verdict() + r.looks(), r.verdict().endsWith(" Approval not known.") && looks(r).equals(List.of("approval-unknown"))
                    && r.looks().get(0).sign().equals("?") && r.looks().get(0).why().contains((String) c[2]) && r.answers().get(2).known().equals("no"));
        }
        Map<String, Object> agent = map("{\"commit\":{\"oid\":\"" + first + "\",\"authors\":{\"totalCount\":1,\"nodes\":[{\"email\":\"noreply@anthropic.com\",\"user\":null}]}}}");
        r = Audit.report("", gh(pull(5, "OPEN", head, List.of(agent, node(head, "bob")), List.of(ann))));
        check("audit: an agent's own address as an author leaves nobody unknown: " + r.verdict(), r.verdict().contains("Approved on GitHub by @ann"));
        Map<String, Object> linked = pull(9, "MERGED", "5".repeat(40), List.of(node("6".repeat(40), "bob")), List.of(review("ann", APPROVES, "5".repeat(40))));
        Ci.Gh rebased = args -> {
            Proc p = gh(linked).run(args);
            if (args[1].equals("list") || !Json.write(List.of((Object[]) args)).contains("associatedPullRequests")) return p;
            Object in = Map.of("associatedPullRequests", Map.of("nodes", List.of(Map.of("number", 9, "baseRepository", Map.of("nameWithOwner", "o/r")))));
            return said(Map.of("nameWithOwner", "o/r", "c0", in, "c1", in));
        };
        r = Audit.report("", rebased);
        check("audit: new commits of a rebase find their pull request by commit: " + r.verdict() + r.looks(), r.verdict().contains("Approved on GitHub by @ann"));
        Map<String, Object> elsewhere = pull(5, "OPEN", "7".repeat(40), commits, List.of(review("ann", APPROVES, "7".repeat(40))));
        elsewhere.put("repo", "stranger/r");
        r = Audit.report("", gh(elsewhere));
        check("audit: a pull request of another repository does not count: " + r.verdict(), r.verdict().contains("Approval not known"));

        r = Audit.report("", gh(pull(5, "OPEN", head, commits, List.of(ann),
                run("build", "ci", "2026-01-01T11:00:00Z", "SUCCESS"), run("build", "ci", "2026-01-01T10:00:00Z", "FAILURE"), run("build", "nightly", "2026-01-01T09:00:00Z", "CANCELLED"),
                run("scan", "ci", "2026-01-01T10:00:00Z", "NEUTRAL"), run("e2e", "ci", "2026-01-01T10:00:00Z", "SKIPPED"), run("unit", "ci", "2026-01-01T10:00:00Z", "SUCCESS"),
                "{\"name\":\"unit\",\"status\":\"QUEUED\",\"checkSuite\":{\"workflowRun\":{\"workflow\":{\"name\":\"ci\"}}}}", "{\"context\":\"lint\",\"state\":\"ERROR\"}")));
        Audit.Report again = Audit.report("", gh(pull(5, "OPEN", head, commits, List.of(ann), run("build", "ci", "2026-01-01T10:00:00Z", "FAILURE"),
                run("build", "ci", "2026-01-01T11:00:00Z", "SUCCESS"))));
        check("audit: a failed run asks for a look also where a later run of its name passed: " + again.looks(), again.looks().stream().anyMatch(l -> l.why().equals("#5: build: failed, passed")));
        check("audit: every run of a check in its own word, a failed one never hidden by a later one: " + r.answers().get(7).answer(), r.answers().get(7).answer()
                .contains("of #5: 2 passed (build, unit); 2 failed (build, lint); 1 cancelled (build); 1 neutral (scan); 1 skipped (e2e); 1 not finished (unit)."));
        check("audit: skipped and neutral ask for no look: " + r.looks(), looks(r).equals(List.of("host-checks"))
                && r.looks().get(0).why().equals("#5: build: passed, failed, cancelled; unit: passed, not finished; lint: failed"));
        r = Audit.report("", gh(pull(5, "OPEN", head, List.of(node(head, "bob")), List.of())));
        check("audit: some not approved and some not known, each said once: " + r.verdict() + r.looks(), r.verdict().endsWith(" Approval on GitHub: none found for 1, not known for 1.")
                && looks(r).equals(List.of("approval", "approval-unknown")) && !r.looks().get(0).why().contains("no pull request")
                && r.looks().get(1).why().equals("no pull request was found for 1 commit"));
        commit(repo, "feat: not pushed", record(PASSED, QUIET, CLEAN));
        r = Audit.report("", gh(pull(5, "OPEN", head, commits, List.of(ann))));
        check("audit: an approval says nothing of commits made after it here: " + r.verdict(), r.verdict().endsWith(" Approval not known: the last commits are on no pull request that GitHub shows.")
                && looks(r).equals(List.of("approval-unknown")) && r.looks().get(0).ids().equals(List.of(last(r).id()))
                && r.looks().get(0).why().equals("no pull request was found for 1 commit") && r.answers().get(2).known().equals("part"));
        fresh(repo, "feature/host");
        String only = commit(repo, "feat: one", record(PASSED, "3 commands; guard refused 1, asked a person 0", CLEAN));
        r = Audit.report("", gh(pull(5, "OPEN", only, List.of(node(only, "pat")), List.of(review("ann", APPROVES, only)))));
        check("audit: where a refusal is all there is, nothing asks for a look: " + looks(r), looks(r).equals(List.of("refused"))
                && AuditPage.text(r).contains("Nothing in the records asks for a look.") && AuditPage.text(r).contains("For information: the guard refused 1 call"));
    }

    private static Map<String, Object> more(Map<String, Object> pull, String part) {
        Json.obj(pull.get(part)).put("totalCount", 101);
        return pull;
    }

    private static String run(String name, String workflow, String started, String conclusion) {
        return "{\"name\":\"" + name + "\",\"status\":\"COMPLETED\",\"conclusion\":\"" + conclusion + "\",\"startedAt\":\"" + started
                + "\",\"checkSuite\":{\"workflowRun\":{\"workflow\":{\"name\":\"" + workflow + "\"}}}}";
    }

    // Whatever gh answers, the report is made, approval reads not known, and gh's own words are not passed on.
    private static void unread(Path repo) throws IOException {
        fresh(repo, "feature/unread");
        String head = commit(repo, "feat: one", record(PASSED, QUIET, CLEAN));
        Map<String, Object> pull = pull(5, "OPEN", head, List.of(node(head, "pat")), List.of());
        Ci.Gh good = gh(pull);
        Ci.Gh[] broken = {args -> new Proc(127, "", "no such program"), args -> new Proc(124, "", "timeout after 30 s"),
                args -> new Proc(1, "", "To get started, run: gh auth login token ghp_secret\u001b"), args -> new Proc(1, "", "HTTP 500 ghp_secret"),
                args -> new Proc(0, "not JSON", ""), args -> new Proc(0, "", ""), args -> new Proc(0, "null", ""), args -> new Proc(0, "{}", ""),
                args -> new Proc(0, "[{\"number\":5,\"headRefOid\":\"" + head + "\"", ""),
                args -> args[1].equals("list") ? good.run(args) : new Proc(0, "{\"data\":null}", ""),
                args -> args[1].equals("list") ? good.run(args) : new Proc(0, "{\"errors\":[{\"message\":\"ghp_secret\"}],\"data\":{\"repository\":{\"nameWithOwner\":\"o/r\"}}}", ""),
                args -> args[1].equals("list") ? good.run(args) : new Proc(0, good.run(args).out().replace("\"reviews\"", "\"others\""), ""),
                args -> args[1].equals("list") ? good.run(args) : new Proc(0, good.run(args).out().substring(0, 40), ""),
                // no pull request is listed, so only the answer to the query can tell that nothing was read
                args -> new Proc(0, args[1].equals("list") ? "[]" : "{\"data\":null}", ""),
                args -> new Proc(0, args[1].equals("list") ? "[]" : "{\"errors\":[{}],\"data\":{\"repository\":{\"nameWithOwner\":\"o/r\"}}}", ""),
                // a pull request whose state is missing may be a closed one
                args -> args[1].equals("list") ? good.run(args) : new Proc(0, good.run(args).out().replace("\"state\":\"OPEN\",", ""), "")};
        for (int i = 0; i < broken.length; i++) {
            Audit.Report r = Audit.report("", broken[i]);
            check("audit: an answer of gh that cannot be read leaves approval not known, " + i + ": " + r.looks(), r.verdict().endsWith(" Approval not known: the git host was not read.")
                    && looks(r).equals(List.of("approval-unknown")) && r.answers().get(2).known().equals("no") && !r.looks().get(0).why().contains("ghp_"));
        }
        check("audit: what failed is told by its kind", Audit.report("", broken[2]).looks().get(0).why().endsWith("gh is not signed in"));
    }

    private static void many(Path repo) throws IOException {
        fresh(repo, "feature/many-pulls");
        Map<?, ?>[] pulls = new Map<?, ?>[21];
        for (int i = 0; i < 21; i++) {
            String id = commit(repo, "feat: " + i, "");
            pulls[i] = pull(i + 1, "MERGED", id, List.of(node(id, "pat")), List.of(review("ann", APPROVES, id)));
        }
        Audit.Report r = Audit.report("", gh(pulls));
        check("audit: of many pull requests the newest 20 are read, and that is said first: " + r.verdict(), r.verdict().startsWith(
                "Not all of the range may be seen: only the newest 20 of 21 pull requests were read. ") && r.verdict().contains("20 of 21 commits approved, not known for 1."));
        String at = out(repo, "rev-parse", "HEAD");
        for (int i = 0; i < 80; i++) at = out(repo, "commit-tree", at + "^{tree}", "-p", at, "-m", "feat: more " + i);
        git(repo, "reset", "-q", "--soft", at);
        int[] asked = {0};
        r = Audit.report("", args -> {
            for (String arg : args) if (arg.matches("c[0-9]+=.*")) asked[0]++;
            return gh(pulls[0]).run(args);
        });
        check("audit: a commit that was not looked up is not said to have no pull request: " + r.looks(), r.looks().stream().noneMatch(l -> l.why().contains("no pull request")));
        check("audit: of a long range the newest 100 commits are looked up, and that is said first: " + asked[0] + " " + r.verdict(), asked[0] == 100
                && r.verdict().startsWith("Not all of the range may be seen: only the newest 100 commits were looked up on GitHub. 101 commits: "));
    }
}
