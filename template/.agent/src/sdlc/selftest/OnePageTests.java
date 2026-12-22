package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.cli.Status;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Work;
import sdlc.util.Proc;
import sdlc.workflow.Approvals;
import sdlc.workflow.Gates;
import sdlc.workflow.Verify;
import sdlc.workflow.Workflow;

// The one-page route: a tracker type in gates.onePage needs one page of its own with one task, and no test design.
final class OnePageTests {
    private OnePageTests() {}

    private static final String RULES = "stack: java-maven\nproject:\n  team: pay\njira:\n  projectKeys: [PROJ]\nconfluence:\n  publish:\n    lld: {space: DEV}\n"
            + "    testDesign: {space: QE}\ngates:\n  approvers:\n    lld: [lead]\n    testDesign: [qe]\n";
    private static final String ON = RULES + "  onePage: [Bug]\n";

    private static Fakes.Tracker tracker;
    private static Fakes.Wiki wiki;
    private static Fakes.Recorder said;
    private static Workflow w;
    private static Path tmp;

    static void run(Path root) throws IOException {
        Config saved = Ctx.cfg;
        tmp = root;
        tracker = new Fakes.Tracker();
        wiki = new Fakes.Wiki();
        said = new Fakes.Recorder();
        w = new Workflow(tracker, wiki, said);
        try {
            Ctx.cfg = Config.parse(ON);
            // A story with both pages approved, the parent of the bugs below.
            publish("PROJ-30", 1);
            approveLld("PROJ-30");
            wiki.approvedTestDesign(tracker, "PROJ-30");
            oneTask();
            twoTasks();
            changedBetweenReads();
            parentOnly();
            otherTypes();
            unreadType();
            config();
        } finally {
            Ctx.cfg = saved;
        }
    }

    private static void oneTask() throws IOException {
        tracker.types.put("PROJ-31", "Bug");
        int code = cli("PROJ-31", "test-design");
        String out = out();
        check("one page: approval check test-design of a Bug says NOT NEEDED and exits 0", code == 0 && out.startsWith("NOT NEEDED: PROJ-31 is a Bug, which takes the one-page route"));
        check("one page: the NOT NEEDED answer names the template, the draft, the publish command and one task", out.contains(Approvals.ONE_PAGE)
                && out.contains(".sdlc/PROJ-31/drafts/lld.md") && out.contains("java .agent/Sdlc.java docs publish PROJ-31 lld --file .sdlc/PROJ-31/drafts/lld.md")
                && out.contains("with exactly one task") && out.contains("open questions to a person before the first publish"));
        int reads = tracker.typeReads;
        code = cli("PROJ-31", "lld");
        check("one page: the LLD command uses the type it just read", tracker.typeReads == reads + 1);
        check("one page: before the page, the next step is /design with the template, and no test design",
                code == 1 && err().contains("Next for PROJ-31: /design PROJ-31 (PROJ-31 is a Bug, which takes the one-page route: one page from " + Approvals.ONE_PAGE
                        + " with exactly one task, and no test design), then /feature PROJ-31.") && !err().contains("/test-design"));
        publish("PROJ-31", 1);
        String only = "This is the only approval for PROJ-31: a Bug takes the one-page route, so no test design and no QE approval follow.";
        check("one page: publishing says the page is the only approval, also in the approver's comment", out().contains(only) && lastComment("PROJ-31").contains(only));
        said.err.clear();
        check("one page: tasks create refuses the page before its approval, and does not ask for a test design",
                w.tasks.create("PROJ-31") == 1 && err().contains("LLD of PROJ-31 is NOT approved") && !err().contains("Test design"));
        approveLld("PROJ-31");
        said.out.clear();
        int before = tracker.created.size();
        check("one page: the approved page alone makes the task", w.tasks.create("PROJ-31") == 0 && tracker.created.size() == before + 1
                && out().contains("PROJ-31 is a Bug: it takes the one-page route (gates.onePage), so no test design is needed."));
        Map<String, Object> state = Work.state("PROJ-31");
        check("one page: the story state keeps the route, and no QA scenarios", "one-page".equals(state.get("route")) && Work.strings(state.get("qaScenarios")).isEmpty());
        check("one page: approval check test-design still answers NOT NEEDED once the page is approved", cli("PROJ-31", "test-design") == 0 && out().startsWith("NOT NEEDED:"));
        // A parent's test design with an integration scenario asks for no QA round of a bug on its own page.
        wiki.publish("QE", "", "PROJ-39 - Test scenarios", sdlc.util.Markdown.toStorage("# PROJ-39\n\n### TS-01 Billing end to end\n\n- Level: integration\n").storage());
        tracker.types.put("PROJ-36", "Bug");
        tracker.parent.put("PROJ-36", "PROJ-39");
        publish("PROJ-36", 1);
        approveLld("PROJ-36");
        check("one page: a bug under a story takes no QA scenarios from the story's test design", w.tasks.create("PROJ-36") == 0
                && Work.strings(Work.state("PROJ-36").get("qaScenarios")).isEmpty() && "one-page".equals(Work.state("PROJ-36").get("route")));
    }

    private static void twoTasks() throws IOException {
        tracker.types.put("PROJ-32", "Bug");
        publish("PROJ-32", 2);
        String note = "PROJ-32 is a Bug, but its LLD has 2 tasks. The one-page route takes exactly one, so PROJ-32 also needs an approved test design.";
        check("two tasks: publishing says the bug also needs a test design, also in the approver's comment", out().contains(note) && lastComment("PROJ-32").contains(note)
                && !lastComment("PROJ-32").contains("only approval"));
        approveLld("PROJ-32");
        said.err.clear();
        check("two tasks: tasks create asks for the test design, and says why in one sentence",
                w.tasks.create("PROJ-32") == 1 && err().contains(note) && err().contains("Test design of PROJ-32 is NOT approved"));
        int reads = tracker.typeReads;
        check("two tasks: approval check test-design is the normal check, with the reason first", cli("PROJ-32", "test-design") == 1 && !out().contains("NOT NEEDED")
                && err().startsWith(note + "\nNOT APPROVED:"));
        check("two tasks: listing the next steps needs only one type lookup", tracker.typeReads == reads + 1);
        wiki.approvedTestDesign(tracker, "PROJ-32");
        check("two tasks: with the test design approved the tasks are made, on the full route",
                w.tasks.create("PROJ-32") == 0 && "full".equals(Work.state("PROJ-32").get("route")) && Work.tasks(Work.state("PROJ-32")).size() == 2);
    }

    // The route is read from the page once, the tasks a second time: a page edited in between to two tasks makes none on the one-page route.
    private static void changedBetweenReads() throws IOException {
        tracker.types.put("PROJ-40", "Bug");
        publish("PROJ-40", 1);
        approveLld("PROJ-40");
        String two = wiki.page(wiki.byTitle("DEV", "PROJ-32 - LLD - pay").id()).storage();
        wiki.read = p -> p == null || !"sdlc.workflow.Tasks".equals(StackWalker.getInstance().walk(s -> s.map(StackWalker.StackFrame::getClassName)
                .filter(c -> !c.startsWith("sdlc.selftest.")).findFirst().orElse(""))) ? p
                : new sdlc.workflow.Wiki.Page(p.id(), p.title(), p.space(), p.version(), two, p.url(), p.author());
        said.err.clear();
        int before = tracker.created.size();
        try {
            check("one page: a page that has two tasks by the time tasks create reads them makes no task", w.tasks.create("PROJ-40") == 1 && tracker.created.size() == before
                    && err().contains("Tasks NOT created: the LLD of PROJ-40 changed while they were made. Run tasks create PROJ-40 again."));
        } finally {
            wiki.read = p -> p;
        }
    }

    private static void parentOnly() {
        tracker.types.put("PROJ-33", "Bug");
        tracker.parent.put("PROJ-33", "PROJ-30");
        said.err.clear();
        int before = tracker.created.size();
        String own = "PROJ-33 is a Bug, which takes the one-page route: it needs its own LLD titled 'PROJ-33 - LLD - pay' in space DEV, and the LLD of a parent issue"
                + " does not count. Write it with /design PROJ-33";
        check("parent only: tasks create refuses a bug with only its parent's pages, and says it needs its own page",
                create("PROJ-33") == 1 && err().contains(own) && tracker.created.size() == before);
        check("parent only: approval check lld gives the same answer, with /design as the next step", cli("PROJ-33", "lld") == 1 && err().contains(own)
                && err().contains("Next for PROJ-33: /design PROJ-33 (PROJ-33 is a Bug"));
        tracker.types.put("PROJ-37", "Bug");
        check("one page: a bug with no page and no parent is told to write its own page", cli("PROJ-37", "lld") == 1
                && err().contains("PROJ-37 is a Bug, which takes the one-page route: it needs its own LLD titled 'PROJ-37 - LLD - pay' in space DEV. Write it with /design PROJ-37"));
    }

    private static void otherTypes() {
        int parentReads = tracker.parentReads, initialTypes = tracker.typeReads;
        check("direct pages: checking a story's own approved pages does not need its Jira ancestors",
                cli("PROJ-30", "lld") == 0 && cli("PROJ-30", "test-design") == 0 && tracker.parentReads == parentReads);
        check("direct pages: each command gets its own type exactly once", tracker.typeReads == initialTypes + 2);
        tracker.types.put("PROJ-34", "Story");
        tracker.parent.put("PROJ-34", "PROJ-30");
        said.out.clear();
        check("not in the list: a story still takes its parent's approved pages", w.tasks.create("PROJ-34") == 0 && out().contains("Test design of PROJ-30 APPROVED")
                && out().contains("LLD of PROJ-30 APPROVED") && "full".equals(Work.state("PROJ-34").get("route")));
        parentReads = tracker.parentReads;
        check("a missing test design still uses the parent's approved page", cli("PROJ-34", "test-design") == 0
                && out().startsWith("APPROVED: Test design") && tracker.parentReads == parentReads + 1);
        tracker.types.put("PROJ-35", "Bug");
        tracker.parent.put("PROJ-35", "PROJ-30");
        for (String rules : List.of(RULES, RULES + "  onePage: []\n")) {
            Ctx.cfg = Config.parse(rules);
            String how = rules.contains("onePage") ? "with an empty gates.onePage" : "without gates.onePage";
            int reads = tracker.typeReads;
            said.out.clear();
            check(how + ": a bug takes the full route as before, and its parent's pages count", w.tasks.create("PROJ-35") == 0 && out().contains("Test design of PROJ-30 APPROVED"));
            check(how + ": approval check test-design asks for the test design of a bug with none", cli("PROJ-37", "test-design") == 1
                    && err().contains("Next for PROJ-37: /test-design PROJ-37, then /design PROJ-37, then /feature PROJ-37."));
            check(how + ": the tracker is never asked for a type", tracker.typeReads == reads);
        }
        Ctx.cfg = Config.parse(ON.replace("approvers:", "lld: optional\n  approvers:"));
        int reads = tracker.typeReads;
        check("with gates.lld optional the route is off and the type is not read", cli("PROJ-37", "test-design") == 1 && !out().contains("NOT NEEDED") && tracker.typeReads == reads);
        Ctx.cfg = Config.parse(ON);
    }

    private static void unreadType() {
        tracker.typeDown = true;
        try {
            said.err.clear();
            check("type not read: the full route, said in one line", cli("PROJ-37", "test-design") == 1
                    && err().startsWith("Could not read the type of PROJ-37 from Jira (the tracker is down), so it takes the full route: a test design and an LLD.\nNOT APPROVED:"));
        } finally {
            tracker.typeDown = false;
        }
        tracker.types.put("PROJ-38", " ");
        check("type empty: the full route, said in one line", cli("PROJ-38", "test-design") == 1
                && err().startsWith("Jira gives no type for PROJ-38, so it takes the full route: a test design and an LLD."));
    }

    private static void config() {
        Config optional = Config.parse(ON.replace("approvers:", "lld: optional\n  approvers:"));
        check("config check: a non-empty gates.onePage needs gates.lld required", optional.problems().stream().anyMatch(p -> p.startsWith("gates.onePage names [Bug], but gates.lld is optional")));
        check("config check: gates.onePage with gates.lld required is fine", Config.parse(ON).problems().stream().noneMatch(p -> p.contains("onePage")));
        check("config check: an empty gates.onePage is fine with gates.lld off", Config.parse(RULES.replace("approvers:", "lld: off\n  approvers:"))
                .problems().stream().noneMatch(p -> p.contains("onePage")));
    }

    // The kit's own texts: the template the route names makes one task with no scenario to link, and the shipped sdlc.yml takes bugs this way.
    static void texts(Path kit) throws IOException {
        Path template = kit.resolve(Approvals.ONE_PAGE);
        if (!Files.isRegularFile(kit.resolve(".github/prompts/mandate.prompt.md"))) return;
        List<Map<String, Object>> tasks = sdlc.workflow.Tasks.parse(Files.readString(template));
        check("one page: the template has exactly one task, with no scenarios line (no test links asked)", tasks.size() == 1 && !tasks.get(0).containsKey("scenarios"));
        Path yml = kit.resolve(".agent/sdlc.yml");
        check("one page: the shipped sdlc.yml sends bugs the one-page route", Config.parse(Files.readString(yml)).list("gates.onePage").equals(List.of("Bug")));
    }

    private static int create(String key) {
        try {
            return w.tasks.create(key);
        } catch (sdlc.core.UsageException e) {
            said.err.add(e.getMessage());
            return -1;
        }
    }

    private static int cli(String key, String type) {
        said.out.clear();
        said.err.clear();
        return w.approvals.cli("check", key, Approvals.fromCli(type));
    }

    private static void publish(String key, int tasks) throws IOException {
        StringBuilder md = new StringBuilder("# " + key + " - LLD - pay\n\n```yaml\n# sdlc-tasks\ntasks:\n");
        for (int i = 1; i <= tasks; i++) {
            md.append("  - id: T").append(i).append("\n    title: Part ").append(i).append("\n    scope: [src/main/java/com/acme/bill/Part").append(i)
                    .append(".java]\n    acceptance:\n      - Given a rollover, then 3 units\n");
        }
        Path draft = tmp.resolve(".sdlc/" + key + "/drafts/lld.md");
        sdlc.util.Fs.makeParent(draft);
        Files.writeString(draft, md.append("```\n").toString());
        said.out.clear();
        said.err.clear();
        w.docs.publish(key, "lld", draft);
    }

    private static void approveLld(String key) {
        tracker.say(key, Approvals.line(key, "lld", wiki.page(wiki.byTitle("DEV", key + " - LLD - pay").id())), "lead", false);
    }

    private static String lastComment(String key) {
        List<sdlc.workflow.IssueTracker.Comment> cs = tracker.comments.get(key);
        return cs.get(cs.size() - 1).body();
    }

    private static String out() {
        return String.join("\n", said.out);
    }

    private static String err() {
        return String.join("\n", said.err);
    }

    // The PR gate of a one-page ticket: verify runs the change's tests before and after it (the stand-in runner here) for the files it verified.
    static void proof() throws IOException {
        Config savedCfg = Ctx.cfg;
        Path savedRoot = Ctx.root;
        Path repo = Files.createTempDirectory("sdlc-one-page").toRealPath();
        try {
            Path origin = repo.resolve("origin.git");
            Path r = repo.resolve("work");
            Files.createDirectories(r);
            write(r, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PROJ]\nbuild:\n  verify: \"true\"\n  verifyWindows: \"exit 0\"\n"); // the stack's Windows command is mvnw.cmd
            write(r, ".gitignore", ".sdlc/\n");
            write(r, "prod.txt", "v1\n");
            write(r, "checks/bug.t", "kept: pass\n");
            // An abstract test file and the files that extend it, as sdlc check's self tests have them: halves runs in each of broken.t and sound.t.
            write(r, "cn/base.t", "abstract\nzero: pass\n");
            write(r, "cn/broken.t", "extends: cn/base.t\n");
            write(r, "cn/mid.t", "abstract\nextends: cn/base.t\n");
            write(r, "cn/sound.t", "extends: cn/mid.t\nimport FIX;\n");
            Proc.run(repo, "git", "init", "-q", "--bare", "-b", "develop", origin.toString());
            git(r, "init", "-q", "-b", "develop");
            git(r, "add", "-A");
            git(r, "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "base");
            git(r, "remote", "add", "origin", origin.toString());
            git(r, "push", "-q", "origin", "develop");
            git(r, "switch", "-q", "-c", "bugfix/PROJ-41-rollover");
            Ctx.init(r);
            sdlc.check.Check.proofRunners("stand-in");
            Work.save("PROJ-41", new java.util.LinkedHashMap<>(Map.of("route", "one-page")));
            Work.setCurrent("PROJ-41", "");
            String exit = ". Add a test that fails without the fix. If the fix cannot be tested that way, stop and tell the person: they open the pull request.";
            String refusal = "PROJ-41 takes the one-page route, and no test fails before the change and passes after it: its 1 new test passes before and after it;"
                    + " 1 test that was there before passes before and after it" + exit;

            write(r, "prod.txt", "FIX\n");
            write(r, "checks/bug.t", "kept: pass\nfixed: needs FIX\nstays: pass\n");
            String said = verify();
            check("proof: verify of a one-page story runs its tests before and after the change, and says what it found",
                    said.contains("1 fail before the change and pass after it, 1 new and 1 older pass on both sides, 0 could not be judged"));
            check("proof: a test that fails before the fix opens the gate, though another new one passes on both sides",
                    Verify.proof("PROJ-41").refusal() == null && Verify.proof("PROJ-41").warning() == null && !String.join("\n", gate()).contains("one-page route"));

            write(r, "checks/bug.t", "kept: pass\nstays: pass\n");
            check("proof: the result of an older tree does not open the gate", Verify.proof("PROJ-41").refusal() == null
                    && String.join("\n", gate()).contains("the build was not verified for the current files"));
            verify();
            check("proof: with no new test that fails before the fix, the PR gate refuses, says what it saw and names the way out", gate().contains(refusal)
                    && Verify.proof("PROJ-41").warning() == null);
            check("proof: check-pr gives no warning then, the gate refuses", sdlc.workflow.Checks.prPolicy(null, false).warns().stream().noneMatch(x -> x.contains("PROJ-41")));
            write(r, "checks/bug.t", "kept: pass\nfixed: needs FIX\n");
            check("proof: once a file changed, that refusal is of an older tree: the gate asks for verify again", Verify.proof("PROJ-41").refusal() == null
                    && !gate().contains(refusal) && gate().contains("the build was not verified for the current files (java .agent/Sdlc.java verify)"));
            write(r, "checks/bug.t", "kept: pass\nstays: pass\n");

            // A file that changes while verify measures: what was measured is no longer the tree verify stores, so nothing is stored.
            sdlc.check.Check.beforeProof(() -> {
                try {
                    write(r, "checks/bug.t", "kept: pass\nfixed: needs FIX\nstays: pass\n");
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            try {
                said = verify();
            } finally {
                sdlc.check.Check.beforeProof(() -> {});
            }
            write(r, "checks/bug.t", "kept: pass\nstays: pass\n");
            check("proof: a file changed while verify ran the tests before and after the change: verify fails and stores nothing, so the gate still refuses",
                    said.contains("files changed while the build ran; run verify again.") && !said.contains("VERIFY PASSED") && gate().contains(refusal));
            verify();

            // The base of the measure is the project's: a CI variable on the agent's own command line does not move it.
            java.util.function.Function<String, String> env = sdlc.core.Trusted.env;
            try {
                for (String name : List.of("CHANGE_TARGET", "GITHUB_BASE_REF")) {
                    sdlc.core.Trusted.env = v -> v.equals(name) ? "nope" : env.apply(v);
                    said = verify();
                    check("proof: " + name + " of the command line does not set the base of the measure: the change against develop is measured, and the gate refuses",
                            said.contains("VERIFY PASSED") && gate().contains(refusal) && "origin/develop".equals(proofMap().get("base")));
                }
                sdlc.core.Trusted.env = v -> v.equals("SDLC_BASE_BRANCH") ? "nope" : env.apply(v);
                said = verify();
                String fetch = "verify could not run the tests of PROJ-41 before and after the change: the base branch origin/nope is not in this checkout: fetch it first"
                        + " (git fetch origin). Then run java .agent/Sdlc.java verify again.";
                check("proof: a usage error of the measure (a base branch that is not here) passes verify, and the gate refuses with it", said.contains("VERIFY PASSED")
                        && fetch.equals(Verify.proof("PROJ-41").refusal()) && gate().contains(fetch) && Verify.proof("PROJ-41").warning() == null);

                // A local branch named origin/develop at the branch's first commit does not move the base: it is read from refs/remotes/origin. Against
                // that commit, where prod.txt is BROKEN, the weak test would fail before the change.
                write(r, "prod.txt", "BROKEN\n");
                git(r, "add", "prod.txt");
                git(r, "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "x");
                String x = Proc.run(r, "git", "rev-parse", "HEAD").out().strip();
                write(r, "prod.txt", "FIX\n");
                write(r, "checks/bug.t", "kept: pass\nweak: fails-with BROKEN\n");
                git(r, "branch", "origin/develop", x);
                for (String person : List.of("", "develop")) {
                    sdlc.core.Trusted.env = v -> v.equals("SDLC_BASE_BRANCH") && !person.isEmpty() ? person : env.apply(v);
                    said = verify();
                    check("proof: a local branch origin/develop does not move the base" + (person.isEmpty() ? "" : " that SDLC_BASE_BRANCH names")
                            + ": the new test passes on both sides, and the gate refuses", said.contains("VERIFY PASSED") && refusal.equals(Verify.proof("PROJ-41").refusal())
                            && "origin/develop".equals(proofMap().get("base")));
                }
                sdlc.core.Trusted.env = v -> sdlc.core.Trusted.BASE_VARIABLES.contains(v) ? null : env.apply(v);
                String develop = Proc.run(r, "git", "rev-parse", "refs/remotes/origin/develop").out().strip();
                sdlc.check.Change local = sdlc.check.Change.of(null);
                check("sdlc check: a local branch origin/develop does not move its base either", develop.equals(local.base) && "origin/develop".equals(local.baseName));
                git(r, "branch", "-D", "-q", "origin/develop");
                git(r, "update-ref", "-d", "refs/remotes/origin/develop");
                check("sdlc check: with no origin/develop fetched it still takes the local branch develop", "develop".equals(sdlc.check.Change.of(null).baseName));
                sdlc.core.Trusted.env = env;
                said = verify();
                check("proof: with no origin/develop fetched, the local branch develop is not the base: the gate refuses until it is fetched", said.contains("VERIFY PASSED")
                        && ("verify could not run the tests of PROJ-41 before and after the change: the base branch origin/develop is not in this checkout: fetch it first"
                        + " (git fetch origin). Then run java .agent/Sdlc.java verify again.").equals(Verify.proof("PROJ-41").refusal()));
                git(r, "fetch", "-q", "origin");

                // A proof counts only against the base the gate would measure against now: one of the branch's own pushed commit, where prod.txt is
                // BROKEN, measured while SDLC_BASE_BRANCH named it, does not count once the variable is gone.
                git(r, "push", "-q", "origin", "HEAD:refs/heads/bugfix/PROJ-41-rollover");
                git(r, "fetch", "-q", "origin");
                java.util.function.Function<String, String> none = v -> sdlc.core.Trusted.BASE_VARIABLES.contains(v) ? null : env.apply(v);
                sdlc.core.Trusted.env = v -> v.equals("SDLC_BASE_BRANCH") ? "bugfix/PROJ-41-rollover" : none.apply(v);
                said = verify();
                boolean own = said.contains("1 fail before the change and pass after it") && "origin/bugfix/PROJ-41-rollover".equals(proofMap().get("base"));
                check("proof: a proof measured against the base the gate measures against opens it", own && Verify.proof("PROJ-41").refusal() == null
                        && Verify.proof("PROJ-41").warning() == null);
                sdlc.core.Trusted.env = none;
                String moved = "verify measured the tests of PROJ-41 before and after the change against origin/bugfix/PROJ-41-rollover, not against origin/develop,"
                        + " the base it measures against now: run java .agent/Sdlc.java verify again.";
                check("proof: the same proof against another base than the gate's refuses, and names both bases", own && moved.equals(Verify.proof("PROJ-41").refusal())
                        && gate().contains(moved) && Verify.proof("PROJ-41").warning() == null);
                sdlc.core.Trusted.env = v -> v.equals("SDLC_BASE_BRANCH") ? "a..b" : none.apply(v);
                check("proof: with a base variable that names no branch at the gate, the gate cannot tell the base and refuses",
                        ("verify cannot tell the base it measures the tests of PROJ-41 against: SDLC_BASE_BRANCH does not hold a branch name: a..b."
                        + " Then run java .agent/Sdlc.java verify again.").equals(Verify.proof("PROJ-41").refusal()));
                sdlc.core.Trusted.env = none;
                said = verify();
                check("proof: verify again measures against origin/develop, where the weak test passes on both sides: the gate refuses",
                        "origin/develop".equals(proofMap().get("base")) && refusal.equals(Verify.proof("PROJ-41").refusal()));

                // A replace ref over the base commit, to a commit whose prod.txt is BROKEN, does not change the tree the tests run against before the change.
                String fake = Proc.run(r, "git", "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false", "commit-tree", "-m", "y",
                        "HEAD^{tree}").out().strip();
                git(r, "replace", develop, fake);
                boolean replaced = "BROKEN".equals(Proc.run(r, "git", "show", develop + ":prod.txt").out().strip());
                try {
                    said = verify();
                    check("proof: a replace ref over the base commit does not change the measure: the weak test passes on both sides, and the gate refuses",
                            replaced && said.contains("0 fail before the change and pass after it") && refusal.equals(Verify.proof("PROJ-41").refusal())
                            && !Proc.ENV.containsKey("GIT_NO_REPLACE_OBJECTS"));
                } finally {
                    git(r, "replace", "-d", develop);
                }
                sdlc.core.Trusted.env = env;
                write(r, "checks/bug.t", "kept: pass\nstays: pass\n");
                verify();
            } finally {
                sdlc.core.Trusted.env = env;
            }

            write(r, "checks/bug.t", "kept: pass and more\n");
            verify();
            check("proof: a test that was there before and passes before and after the change, edited or not, does not open the gate: it refuses and says so",
                    ("PROJ-41 takes the one-page route, and no test fails before the change and passes after it: 1 test that was there before passes before and after it" + exit)
                    .equals(Verify.proof("PROJ-41").refusal()));
            write(r, "checks/bug.t", "kept: pass\n");
            verify();
            check("proof: a change with no test does not open the gate: it refuses and says so",
                    ("PROJ-41 takes the one-page route, and no test fails before the change and passes after it: the change against origin/develop has no test" + exit)
                    .equals(Verify.proof("PROJ-41").refusal()) && Verify.proof("PROJ-41").warning() == null);
            write(r, "checks/off.t", "skips: skip\n");
            verify();
            check("proof: a new test that is skipped does not open the gate either",
                    ("PROJ-41 takes the one-page route, and no test fails before the change and passes after it: 1 other test is skipped, moved, or not passing after it" + exit)
                    .equals(Verify.proof("PROJ-41").refusal()));
            Files.delete(r.resolve("checks/off.t"));
            write(r, "checks/bug.t", "kept: pass\nlater: skip\n");
            verify();
            check("proof: a skipped test added to a test file that was there is a skipped test, not one that could not be judged: the gate refuses",
                    ("PROJ-41 takes the one-page route, and no test fails before the change and passes after it: 1 test that was there before passes before and after it;"
                    + " 1 other test is skipped, moved, or not passing after it" + exit).equals(Verify.proof("PROJ-41").refusal()) && Verify.proof("PROJ-41").warning() == null);
            write(r, "checks/bug.t", "kept: pass\nfixed: jsthrows-unless FIX TypeError - twice is not a function\n");
            verify();
            String absent = Verify.proof("PROJ-41").warning();
            check("proof: a test that threw before the change as what it calls did not exist yet still warns, and nothing is refused", Verify.proof("PROJ-41").refusal() == null
                    && absent != null && absent.startsWith("1 test(s) of PROJ-41 could not be judged before and after the change (checks/bug.t: before the change it threw TypeError"));
            write(r, "checks/bug.t", "kept: pass\n");

            write(r, "checks/bug.t", "kept: pass\nthrows: error-unless FIX\n");
            said = verify();
            check("proof: a test that fails before the change by an exception and passes after it is a proof: the gate opens",
                    said.contains("1 fail before the change and pass after it") && Verify.proof("PROJ-41").refusal() == null && Verify.proof("PROJ-41").warning() == null);
            write(r, "checks/bug.t", "kept: pass\n");
            write(r, "cn/base.t", "abstract\nzero: pass\nhalves: needs FIX\n");
            verify();
            check("proof: a test of an abstract file counts in each file that extends it, also where it fails before the change only in another one",
                    proofMap().get("failBefore") instanceof Number n && n.longValue() == 2 && Verify.proof("PROJ-41").refusal() == null);
            write(r, "cn/base.t", "abstract\nzero: pass\n");
            verify();

            // The test that proves the fix must be there, unchanged, at the gate: verify's fingerprint leaves out folders such as build/.
            write(r, "checks/build/proof.t", "fixed: needs FIX\n");
            List<List<String>> lookups = new java.util.ArrayList<>();
            Proc.watch(cmd -> { if (cmd.contains("rev-parse") && cmd.get(cmd.size() - 1).endsWith(":checks/build/proof.t")) lookups.add(cmd); });
            try {
                said = verify();
            } finally {
                Proc.watch(null);
            }
            check("proof reuses the changed test's blob id from the measured tree", lookups.isEmpty());
            check("proof: verify keeps the test files that prove the fix, with a hash of each", said.contains("1 fail before the change and pass after it")
                    && proofMap().get("proofFiles") instanceof Map<?, ?> kept && kept.keySet().equals(java.util.Set.of("checks/build/proof.t"))
                    && Verify.proof("PROJ-41").refusal() == null && Verify.proof("PROJ-41").warning() == null);
            String again = ": run java .agent/Sdlc.java verify again.";
            Files.delete(r.resolve("checks/build/proof.t"));
            check("proof: the proving test deleted after verify, in a folder the fingerprint leaves out: the gate refuses and names it", Verify.current()
                    && ("PROJ-41 takes the one-page route, and checks/build/proof.t, the test file that failed before the change and passed after it, was deleted after verify ran it" + again)
                    .equals(Verify.proof("PROJ-41").refusal()));
            write(r, "checks/build/proof.t", "fixed: needs FIX\nmore: pass\n");
            check("proof: the proving test changed after verify: the gate refuses and names it", Verify.current()
                    && ("PROJ-41 takes the one-page route, and checks/build/proof.t, the test file that failed before the change and passed after it, changed after verify ran it" + again)
                    .equals(Verify.proof("PROJ-41").refusal()));
            write(r, "checks/build/proof.t", "fixed: needs FIX\n");
            check("proof: the proving test as verify ran it opens the gate again", Verify.proof("PROJ-41").refusal() == null);
            proofGroup(r, again);
            Map<String, Object> unkept = new java.util.LinkedHashMap<>(Verify.last());
            Map<Object, Object> measured = new java.util.LinkedHashMap<>(proofMap());
            measured.remove("proofFiles");
            unkept.put("proof", measured);
            sdlc.core.Store.write(Ctx.work("verify.json"), unkept);
            check("proof: a verify.json of the earlier version with a test that fails before the change refuses: verify did not keep its file",
                    ("PROJ-41 takes the one-page route, and verify did not keep which test file failed before the change and passed after it" + again).equals(Verify.proof("PROJ-41").refusal()));
            Files.delete(r.resolve("checks/build/proof.t"));
            verify();

            // A verify.json of the version before passBothOld, other and base were kept reads as it is.
            Map<String, Object> older = new java.util.LinkedHashMap<>(Verify.last());
            older.put("proof", new java.util.LinkedHashMap<>(Map.of("failBefore", 0, "passBoth", 0, "unclear", 0, "why", "", "noRunner", List.of(), "seconds", 1)));
            sdlc.core.Store.write(Ctx.work("verify.json"), older);
            check("proof: a verify.json of the earlier version reads, and a change with no test refuses",
                    ("PROJ-41 takes the one-page route, and no test fails before the change and passes after it: the change has no test" + exit).equals(Verify.proof("PROJ-41").refusal()));

            write(r, "checks/slow.t", "hangs: timeout\n");
            verify();
            String unclear = Verify.proof("PROJ-41").warning();
            check("proof: a test that could not be judged warns, and nothing is refused", Verify.proof("PROJ-41").refusal() == null && unclear != null
                    && unclear.startsWith("1 test(s) of PROJ-41 could not be judged before and after the change (checks/slow.t: ")
                    && unclear.endsWith("). A person checks that a test fails without the fix."));
            java.util.function.Function<String, String> runner = sdlc.core.Trusted.env;
            sdlc.core.Trusted.env = v -> sdlc.core.Trusted.BASE_VARIABLES.contains(v) ? null : runner.apply(v); // a CI runner's own base is not this project's
            try {
                check("proof: check-pr prints the warning", sdlc.workflow.Checks.prPolicy(null, false).warns().contains(unclear));
                List<List<String>> commands = new java.util.ArrayList<>();
                Proc.watch(commands::add);
                String status = TestOutput.stdout(Status::run);
                check("proof: status reports the current build and its warning without making it a refusal",
                        status.contains("Build verified for the current files: yes") && status.contains("WARN  " + unclear) && !status.contains("- " + unclear));
                check("proof: status scans the tree once for the build, the PR gate and the warning",
                        commands.stream().filter(c -> c.contains("--stdin-paths")).count() == 1);
            } finally {
                Proc.watch(null);
                sdlc.core.Trusted.env = runner;
            }

            Files.delete(r.resolve("checks/slow.t"));
            String changed = TestOutput.stdout(Status::run);
            check("proof: the next status drops the obsolete warning and refuses the changed tree",
                    changed.contains("Build verified for the current files: no") && !changed.contains(unclear) && changed.contains("- the build was not verified"));
            write(r, "checks/bug.t", "kept: pass\n");
            write(r, "src/bill.test.js", "test('rollover', () => {})\n");
            verify();
            check("proof: with no runner for the test file, a warning names it and nothing is refused", Verify.proof("PROJ-41").refusal() == null
                    && "no test of PROJ-41 was run before and after the change: no runner here runs src/bill.test.js. A person checks that a test fails without the fix."
                    .equals(Verify.proof("PROJ-41").warning()));
            write(r, "checks/bug.t", "kept: pass\nstays: pass\n");
            verify();
            check("proof: and where other tests ran and none fails before the change, the warning says what they showed",
                    Verify.proof("PROJ-41").refusal() == null && ("no test of PROJ-41 that ran fails before the change and passes after it (its 1 new test passes before and after it;"
                    + " 1 test that was there before passes before and after it): no runner here runs src/bill.test.js. A person checks that a test fails without the fix.")
                    .equals(Verify.proof("PROJ-41").warning()));
            write(r, "checks/bug.t", "kept: pass\n");

            sdlc.check.Check.proofRunners("fails");
            write(r, "src/bill.test.js", "test('rollover', () => { expect(1).toBe(1) })\n");
            check("proof: an engine that fails does not fail verify, and warns", verify().contains("VERIFY PASSED") && Verify.proof("PROJ-41").refusal() == null
                    && Verify.proof("PROJ-41").warning().startsWith("the tests of PROJ-41 could not be run before and after the change (IllegalStateException: planted)"));
            sdlc.check.Check.proofRunners("stand-in");

            Work.save("PROJ-41", new java.util.LinkedHashMap<>(Map.of("route", "full")));
            write(r, "src/bill.test.js", "test('rollover', () => {})\n");
            check("proof: a story on the full route is not measured", !verify().contains("one-page route") && !Verify.last().containsKey("proof")
                    && Verify.proof("PROJ-41").refusal() == null);
            Map<String, Object> saved = Verify.last();
            Ctx.cfg = Config.parse(Files.readString(r.resolve(".agent/sdlc.yml")) + "  mutation: \"echo altered > prod.txt\"\n");
            TestOutput ran = TestOutput.merged(Verify::run);
            said = ran.out();
            check("verify: a mutation command that leaves source changes does not certify the build", ran.code() == 1 && said.contains("VERIFY REFUSED: files changed while the mutation command")
                    && !said.contains("VERIFY PASSED") && saved.equals(Verify.last()) && !Verify.current());
            write(r, "prod.txt", "FIX\n");
            Ctx.cfg = Config.parse(Files.readString(r.resolve(".agent/sdlc.yml")) + "  mutation: \"echo no mutant survived\"\n");
            ran = TestOutput.merged(Verify::run);
            said = ran.out();
            check("verify: a mutation command that changes nothing certifies the build", ran.code() == 0 && said.contains("VERIFY PASSED") && !saved.equals(Verify.last()) && Verify.current());
            Ctx.init(r);
            verify();
            Work.save("PROJ-41", new java.util.LinkedHashMap<>(Map.of("route", "one-page")));
            check("proof: a verify that measured nothing for a one-page story does not open the gate",
                    gate().contains("verify did not run the tests of PROJ-41 before and after the change: run java .agent/Sdlc.java verify"));
        } finally {
            sdlc.check.Check.proofRunners("");
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            sdlc.check.Check.removeLeft();
            try (java.util.stream.Stream<Path> s = Files.walk(repo)) {
                for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true); // git's objects are read-only, and Windows deletes no read-only file
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static void proofGroup(Path r, String again) throws IOException {
        List<List<String>> lookups = new java.util.ArrayList<>();
        String other = "checks/build/second proof.t";
        write(r, other, "another: needs FIX\n");
        verify();
        Proc.watch(cmd -> { if (cmd.contains("hash-object")) lookups.add(cmd); });
        try {
            check("proof: one tree hash and one Git read cover all proving tests, including a space in the path",
                    proofMap().get("proofFiles") instanceof Map<?, ?> files && files.size() == 2
                    && Verify.proof("PROJ-41").refusal() == null && lookups.size() == 2);
        } finally {
            Proc.watch(null);
        }
        write(r, other, "another: pass\n");
        String changed = "PROJ-41 takes the one-page route, and " + other + ", the test file that failed before the change and passed after it, changed after verify ran it" + again;
        check("proof: a later file with different contents is still named", Verify.current() && changed.equals(Verify.proof("PROJ-41").refusal()));
        Files.delete(r.resolve(other));
        check("proof: a missing test after another is named", Verify.current()
                && ("PROJ-41 takes the one-page route, and " + other + ", the test file that failed before the change and passed after it, was deleted after verify ran it" + again)
                .equals(Verify.proof("PROJ-41").refusal()));
        write(r, "checks/build/proof.t", "fixed: pass\n");
        check("proof: an earlier change takes precedence over a later deletion",
                changed.replace(other, "checks/build/proof.t").equals(Verify.proof("PROJ-41").refusal()));
        write(r, "checks/build/proof.t", "fixed: needs FIX\n");
        Files.createDirectory(r.resolve(other));
        check("proof: Git cannot read the group, so the gate reports the unreadable file", changed.equals(Verify.proof("PROJ-41").refusal()));
        Files.delete(r.resolve(other));
    }

    private static Map<?, ?> proofMap() {
        return Verify.last().get("proof") instanceof Map<?, ?> m ? m : Map.of();
    }

    private static List<String> gate() {
        return Gates.prProblems("PROJ-41", null);
    }

    private static String verify() {
        return TestOutput.merged(Verify::run).out();
    }

    private static void git(Path r, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Proc.run(r, cmd);
    }
}
