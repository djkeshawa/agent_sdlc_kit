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

    private static final String RULES = "stack: node\nworkflow:\n  enabled: false\nbuild:\n  verify: git update-index -q --refresh\naudit:\n  commitRecord: on\n"
            + "jira:\n  projectKeys: [PAY]\n";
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
                noKeys(repo);
                text(repos, repo);
                agentPage(repos, repo);
                ranges(repo);
                host(repo);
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
                {"a record in the body and another at the end", good + "\nmore text\n\n" + good},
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
        Map<String, String> person = AgentRun.useEnv(Map.of("CLAUDECODE", "1"));
        try {
            for (Map.Entry<String, Path> no : refused.entrySet()) {
                int code = run(repo, "audit", "main..HEAD", "--no-host", "--html", no.getValue().toString());
                check("audit: an agent's page is refused in one sentence, " + no.getKey() + ": " + code + " " + said,
                        code == 3 && !Files.exists(no.getValue()) && said.strip().lines().count() == 1);
            }
            check("audit: nothing was written outside", outside.toFile().list().length == 1 && outside.resolve("sub").toFile().list().length == 0);
            for (String yes : new String[] {"report.html", "reports/new/audit.html", "vendor/../report2.html"}) {
                check("audit: an agent's page inside the project is written, " + yes + ": " + said,
                        run(repo, "audit", "main..HEAD", "--no-host", "--html", repo.resolve(yes).toString()) == 0 && Files.exists(repo.resolve(yes).normalize()));
            }
        } finally {
            AgentRun.useEnv(person);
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

    // ---- what the git host says ----

    private static Ci.Gh gh(String head, String reviews, String checks, String commits) {
        return args -> new Proc(0, args[1].equals("list") ? "[{\"number\":5,\"headRefOid\":\"" + head + "\",\"mergeCommit\":null},{\"number\":6,\"headRefOid\":\"" + "2".repeat(40) + "\"}]"
                : "{\"number\":5,\"url\":\"u\",\"author\":{\"login\":\"pat\"},\"headRefOid\":\"" + head + "\",\"mergeCommit\":null,\"commits\":[" + commits + "],\"reviews\":["
                        + reviews + "],\"statusCheckRollup\":[" + checks + "]}", "");
    }

    private static String review(String login, String state, String at) {
        return "{\"author\":{\"login\":\"" + login + "\"},\"state\":\"" + state + "\",\"commit\":{\"oid\":\"" + at + "\"}}";
    }

    private static String listed(String id, String login) {
        return "{\"oid\":\"" + id + "\",\"authors\":[{\"login\":\"" + login + "\"}]}";
    }

    private static void host(Path repo) throws IOException {
        fresh(repo, "feature/host");
        String first = commit(repo, "feat: one", record(PASSED, QUIET, CLEAN)), head = commit(repo, "feat: two", record(PASSED, QUIET, CLEAN));
        String commits = listed(first, "pat") + "," + listed(head, "bob"), ann = review("ann", "APPROVED", head);
        Audit.Report r = Audit.report("", gh(head, ann + "," + review("ann", "COMMENTED", head), "{\"name\":\"build\",\"status\":\"COMPLETED\",\"conclusion\":\"SUCCESS\"}", commits));
        check("audit: approved by another person: " + r.verdict() + looks(r), r.verdict().endsWith(" Approved by another person.") && r.looks().isEmpty()
                && r.answers().get(2).answer().equals("Approved by another person. #5 by @ann (opened by @pat).")
                && r.answers().get(7).answer().contains("of #5: 1 passed (build)."));
        String[][] none = {
                {"nobody", "", "nobody has approved it"},
                {"the one who opened it", review("pat", "APPROVED", head), "@pat approved their own work"},
                {"an author of a commit", review("bob", "APPROVED", head), "@bob approved their own work"},
                {"an earlier commit", review("ann", "APPROVED", first), "@ann approved an earlier commit"},
                {"a bot", review("dependabot[bot]", "APPROVED", head), "a bot's approval does not count"},
                {"changes asked for", ann + "," + review("cy", "CHANGES_REQUESTED", head), "@cy asked for changes"},
                {"an approval taken back", ann + "," + review("ann", "DISMISSED", head), "nobody has approved it"}};
        for (String[] c : none) {
            r = Audit.report("", gh(head, c[1], "", commits));
            check("audit: no approval by another person, " + c[0] + ": " + r.verdict(), r.verdict().endsWith(" No approval by another person found.")
                    && looks(r).equals(List.of("approval")) && r.looks().get(0).why().contains(c[2]) && r.looks().get(0).ids().size() == 2);
        }
        r = Audit.report("", gh(head, ann, "{\"name\":\"build\",\"status\":\"COMPLETED\",\"conclusion\":\"FAILURE\"},{\"context\":\"lint\",\"state\":\"PENDING\"},"
                + "{\"name\":\"docs\",\"status\":\"COMPLETED\",\"conclusion\":\"SKIPPED\"}", commits));
        check("audit: checks that did not pass: " + r.looks(), looks(r).equals(List.of("host-checks")) && r.looks().get(0).why().equals("#5: build (failed), lint (not finished)"));
        commit(repo, "feat: not pushed", record(PASSED, QUIET, CLEAN));
        r = Audit.report("", gh(head, ann, "", commits));
        check("audit: an approval covers the pull request's commits only: " + r.verdict(), r.verdict().endsWith(" Approval by another person found for 2 of 3 commits.")
                && r.looks().get(0).ids().equals(List.of(last(r).id())));
        List<Object> many = new ArrayList<>();
        for (int i = 0; i < 200; i++) many.add(Map.of("number", 1000 + i, "headRefOid", "3".repeat(40)));
        r = Audit.report("", args -> new Proc(0, Json.write(many), ""));
        check("audit: where the host's list is cut, no approval is not claimed: " + r.verdict(), r.verdict().endsWith(" Approval of 3 commits not known.")
                && r.looks().get(0).sign().equals("?") && r.looks().get(0).why().contains("newest 200"));
        r = Audit.report("", args -> args[1].equals("list") ? new Proc(0, "[{\"number\":5,\"state\":\"OPEN\",\"headRefName\":\"feature/host\",\"headRefOid\":\"" + "4".repeat(40) + "\"}]", "")
                : gh("4".repeat(40), review("ann", "APPROVED", "4".repeat(40)), "", commits).run(args));
        check("audit: the branch's open pull request counts where the host is ahead: " + r.verdict(), r.verdict().endsWith(" Approval by another person found for 2 of 3 commits."));
        for (Ci.Gh broken : new Ci.Gh[] {args -> new Proc(127, "", "no such program"), args -> new Proc(1, "", "To get started, run: gh auth login\u001b"),
                args -> new Proc(0, "not JSON", ""), args -> new Proc(0, args[1].equals("list") ? "[{\"number\":5,\"headRefOid\":\"" + head + "\"}]" : "{}", "")}) {
            r = Audit.report("", broken);
            check("audit: a host that cannot be read leaves approval not known: " + r.looks(), r.verdict().endsWith(" Approval not known: the git host was not read.")
                    && looks(r).equals(List.of("approval-unknown")) && r.answers().get(2).known().equals("no") && !r.looks().get(0).why().contains("\u001b"));
        }
        fresh(repo, "feature/host");
        String only = commit(repo, "feat: one", record(PASSED, "3 commands; guard refused 1, asked a person 0", CLEAN));
        r = Audit.report("", gh(only, review("ann", "APPROVED", only), "", listed(only, "pat")));
        check("audit: where a refusal is all there is, nothing asks for a look: " + looks(r), looks(r).equals(List.of("refused"))
                && AuditPage.text(r).contains("Nothing in the records asks for a look.") && AuditPage.text(r).contains("For information: the guard refused 1 call"));
    }
}
