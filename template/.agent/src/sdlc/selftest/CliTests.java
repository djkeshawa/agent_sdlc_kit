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
import sdlc.core.BranchRule;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Proc;
import sdlc.workflow.Approvals;
import sdlc.workflow.Workflow;

// The words of a command: a word the tool does not know changes nothing. The branch rule in words, and the next step of a ticket with no page.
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
            branchRule(repo);
            branchRefusals(repo);
            commitWords(repo);
            noTasks(repo);
            otherBranch(repo);
            nextStep(repo);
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
        sdlc.util.Fs.makeParent(current);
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
        check("task words: task finish still closes the task, by its key", code == 0 && Files.readString(current).contains("\"task\": \"\"")
                && out.startsWith("Task PROJ-9/T1 closed locally;"));
        String after = Files.readString(current);
        main(repo, "", "task", "finish");
        String none = "No task is active, so task finish has nothing to close. Start one with: java .agent/Sdlc.java task start <TASK>";
        check("task words: task finish with no active task says so and exits 3, as other wrong uses do", code == 3 && out.isEmpty() && err.strip().equals(none)
                && Files.readString(current).equals(after));
        Files.delete(current);
        main(repo, "", "task", "finish");
        check("task words: task finish with no saved work at all says the same", code == 3 && err.strip().equals(none) && !Files.exists(current));
    }

    // The other commands with a word that changes something: an unknown word records no review or QA round and fetches no repository.
    private static void otherWords(Path repo, Path source) throws IOException {
        Path current = repo.resolve(".sdlc/current.json"), state = repo.resolve(".sdlc/PROJ-9/state.json");
        Files.writeString(current, TASK);
        sdlc.util.Fs.makeParent(state);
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

    private static void branchRule(Path repo) {
        Ctx.root = repo;
        Ctx.cfg = Config.parse(RULES);
        String rule = Ctx.cfg.str("git.branchPattern");
        check("branch rule: a fix/ branch gets the bugfix/ name the rule takes, made with git switch -c", BranchRule.problem("fix/PROJ-9-meter-wrap").equals("Branch 'fix/PROJ-9-meter-wrap' does not match git.branchPattern "
                + rule + ". Make a branch with a valid name: git switch -c bugfix/PROJ-9-meter-wrap"));
        check("branch rule: a feat/ branch gets feature/", BranchRule.problem("feat/PROJ-9-refunds").endsWith("git switch -c feature/PROJ-9-refunds"));
        check("branch rule: a key of another project, and capitals and a blank in the rest", BranchRule.problem("fix/WB-512-Meter Wrap").endsWith("git switch -c bugfix/WB-512-meter-wrap"));
        check("branch rule: a name of the key alone gets the first prefix", BranchRule.problem("PROJ-9").endsWith("git switch -c feature/PROJ-9"));
        String noKey = BranchRule.problem("my-branch");
        check("branch rule: a name with no key gets the rule and the forms it takes with <KEY>, no key that looks real and no command", !noKey.contains("git switch")
                && noKey.contains("Name it like feature/<KEY>-short-name, or the same with bugfix/, hotfix/ or chore/.") && !noKey.contains("PROJ-123"));
        Ctx.cfg = Config.parse(RULES + "git:\n  branchPattern: \"^(feat|fix)/[A-Z]+-[0-9]+$\"\n");
        check("branch rule: the prefixes of a team's own rule, and a name the rule takes", BranchRule.problem("bugfix/PROJ-9-wrap").endsWith("git switch -c fix/PROJ-9")
                && BranchRule.forms("PROJ-9").equals("feat/PROJ-9, or the same with fix/"));
        Ctx.cfg = Config.parse(RULES + "git:\n  branchPattern: \"^team-[0-9]+$\"\n");
        check("branch rule: with a rule no prefix fits, only the rule", BranchRule.problem("fix/PROJ-9").equals("Branch 'fix/PROJ-9' does not match git.branchPattern ^team-[0-9]+$.")
                && BranchRule.forms("PROJ-9").isEmpty());
        Ctx.cfg = Config.parse(RULES);
        boolean noRename = true;
        for (String b : List.of("fix/PROJ-9-x", "PROJ-9", "x", "release-1")) noRename &= !BranchRule.problem(b).contains("branch -m");
        check("branch rule: never git branch -m, which the guard stops", noRename);
    }

    // The same words in the git hooks, in task start before it changes anything, and the forms where status asks for a branch.
    private static void branchRefusals(Path repo) throws IOException {
        Proc.run(repo, "git", "switch", "-q", "-c", "fix/PROJ-9-meter-wrap");
        Files.writeString(repo.resolve("notes.md"), "x\n");
        Proc.run(repo, "git", "add", "notes.md");
        String fix = "git switch -c bugfix/PROJ-9-meter-wrap";
        main(repo, "", "git-hook", "pre-commit");
        check("branch refusals: pre-commit names the valid branch and the command", code == 1 && err.contains("BLOCKED Branch 'fix/PROJ-9-meter-wrap' does not match") && err.contains(fix));
        main(repo, "refs/heads/fix/PROJ-9-meter-wrap 1111111 refs/heads/fix/PROJ-9-meter-wrap 0000000\n", "git-hook", "pre-push");
        check("branch refusals: pre-push names the valid branch and the command", code == 1 && err.contains("BLOCKED Branch 'fix/PROJ-9-meter-wrap' does not match") && err.contains(fix));
        Proc.run(repo, "git", "reset", "-q");

        Ctx.root = repo;
        Ctx.cfg = Config.parse(RULES);
        Path state = repo.resolve(".sdlc/PROJ-9/state.json"), current = repo.resolve(".sdlc/current.json");
        Files.writeString(state, STATE.formatted("new"));
        Fakes.Recorder said = new Fakes.Recorder();
        Workflow w = new Workflow(new Fakes.Tracker(), new Fakes.Wiki(), said);
        check("branch refusals: task start refuses a branch the rule does not take, with the same words, and changes nothing", w.tasks.start("PROJ-9/T1") == 1
                && said.err.equals(List.of(BranchRule.problem("fix/PROJ-9-meter-wrap"))) && Files.readString(state).equals(STATE.formatted("new")) && !Files.exists(current));
        boolean otherKey = true;
        for (String other : List.of("feature/PROJ-90-meter-wrap", "feature/XPROJ-9-meter-wrap")) {
            Proc.run(repo, "git", "switch", "-q", "-c", other);
            said.err.clear();
            otherKey &= w.tasks.start("PROJ-9/T1") == 1 && String.join("\n", said.err).startsWith("Switch to the story's branch first. Its name contains PROJ-9,")
                    && Files.readString(state).equals(STATE.formatted("new")) && !Files.exists(current);
        }
        check("branch refusals: task start of PROJ-9 refuses the branch of a longer key that holds it (PROJ-90, XPROJ-9), and changes nothing", otherKey);
        Proc.run(repo, "git", "switch", "-q", "-c", "feature/PROJ-9");
        check("branch refusals: task start starts on a name that ends with the key", w.tasks.start("PROJ-9/T1") == 0 && Files.readString(current).contains("PROJ-9/T1"));
        Files.delete(current);
        Proc.run(repo, "git", "switch", "-q", "-c", "bugfix/PROJ-9-meter-wrap");
        check("branch refusals: task start starts on the valid name", w.tasks.start("PROJ-9/T1") == 0 && Files.readString(current).contains("PROJ-9/T1"));
        Proc.run(repo, "git", "switch", "-q", "-c", "develop");
        said.err.clear();
        check("branch refusals: on a protected branch task start names the forms the rule takes", w.tasks.start("PROJ-9/T1") == 1
                && String.join("\n", said.err).contains("like feature/PROJ-9-short-name, or the same with bugfix/, hotfix/ or chore/")
                && String.join("\n", said.err).contains("git switch -c feature/PROJ-9-short-name origin/develop"));
        main(repo, "", "status");
        check("branch refusals: status on a protected branch with a current story names that story's branch", code == 0
                && out.startsWith("Branch: develop (PROTECTED - before editing, create a branch named like feature/PROJ-9-short-name, or the same with bugfix/, hotfix/ or chore/)\n"));
        Files.delete(current);
        main(repo, "", "status");
        check("branch refusals: status on a protected branch names the forms the rule takes", code == 0
                && out.startsWith("Branch: develop (PROTECTED - before editing, create a branch named like feature/<KEY>-short-name, or the same with bugfix/, hotfix/ or chore/)\n")
                && !out.contains("PROJ-123"));
        Files.writeString(repo.resolve(".agent/sdlc.yml"), RULES + "git:\n  branchPattern: \"^(feature\"\n");
        main(repo, "", "status");
        String broken = "git.branchPattern in .agent/sdlc.yml is not a valid regular expression: `^(feature`. A person must fix it: agents do not edit .agent/.";
        check("branch refusals: status with a rule that is no regular expression says so in plain words, and gives it as no rule to follow", code == 0
                && out.startsWith("Branch: develop (PROTECTED - no branch is allowed until a person fixes git.branchPattern)\n" + broken + "\n")
                && !out.contains("matches git.branchPattern"));
        main(repo, "{}", "hook", "session-start");
        check("branch refusals: session start with a rule that is no regular expression gives the context, with the plain sentence and no rule to follow", code == 0
                && out.contains("additionalContext") && out.contains("PROTECTED") && out.contains(broken) && !out.contains("matches git.branchPattern")
                && out.contains("work only on a branch that git.branchPattern takes, once a person fixes it;") && !err.contains("hook error"));
        brokenRule(repo, w, said, current);
        Files.writeString(repo.resolve(".agent/sdlc.yml"), RULES);
    }

    // A rule that is no regular expression: each place that judges a branch refuses it in plain words, never with the regex error.
    private static void brokenRule(Path repo, Workflow w, Fakes.Recorder said, Path current) throws IOException {
        String broken = "git.branchPattern in .agent/sdlc.yml is not a valid regular expression: `^(feature`. A person must fix it: agents do not edit .agent/.";
        Proc.run(repo, "git", "switch", "-q", "bugfix/PROJ-9-meter-wrap");
        Ctx.root = repo;
        Ctx.cfg = Config.parse(RULES + "git:\n  branchPattern: \"^(feature\"\n");
        said.err.clear();
        boolean started;
        try {
            started = w.tasks.start("PROJ-9/T1") != 0 && said.err.equals(List.of(broken)) && !Files.exists(current);
        } catch (RuntimeException e) {
            started = false;
        }
        check("branch rule that is no regular expression: task start refuses in plain words", started);
        boolean elsewhere = true;
        Proc.run(repo, "git", "branch", "feature/PROJ-10-other");
        for (String b : List.of("develop", "feature/PROJ-10-other")) {
            Proc.run(repo, "git", "switch", "-q", b);
            said.err.clear();
            elsewhere &= w.tasks.start("PROJ-9/T1") == 1 && said.err.equals(List.of(broken)) && !Files.exists(current);
        }
        check("branch rule that is no regular expression: task start on a protected branch, or one that does not name the story, refuses in the same plain words", elsewhere);
        Proc.run(repo, "git", "switch", "-q", "bugfix/PROJ-9-meter-wrap");
        check("branch rule that is no regular expression: the rule takes no branch, and its refusal is the plain sentence", !BranchRule.ok("bugfix/PROJ-9-x")
                && BranchRule.problem("bugfix/PROJ-9-x").equals(broken));
        Files.writeString(current, TASK);
        Proc.run(repo, "git", "update-ref", "refs/remotes/origin/develop", "develop");
        main(repo, "", "status");
        check("branch rule that is no regular expression: status of an active story lists it as a gap of the pull request", code == 0
                && out.contains("PR gate: not ready") && out.substring(out.indexOf("PR gate: not ready")).contains(broken)
                && !(out + err).contains("PatternSyntax") && !(out + err).contains("Unclosed group"));
        main(repo, "", "check-pr");
        check("branch rule that is no regular expression: check-pr fails it as a check", code != 0 && (out + err).contains(broken)
                && !(out + err).contains("PatternSyntax") && !(out + err).contains("Unclosed group"));
        Files.writeString(repo.resolve("notes.md"), "y\n");
        Proc.run(repo, "git", "add", "notes.md");
        main(repo, "", "git-hook", "pre-commit");
        check("branch rule that is no regular expression: pre-commit blocks in plain words", code == 1 && err.contains("BLOCKED " + broken) && !err.contains("Unclosed group"));
        Proc.run(repo, "git", "switch", "-q", "develop");
        main(repo, "", "git-hook", "pre-commit");
        check("branch rule that is no regular expression: pre-commit on a protected branch names no branch to make, only the plain sentence",
                code == 1 && err.contains("BLOCKED You are on protected branch 'develop'. " + broken) && !err.contains("git switch -c"));
        Proc.run(repo, "git", "switch", "-q", "bugfix/PROJ-9-meter-wrap");
        String commitRule = "git.commitPattern in .agent/sdlc.yml is not a valid regular expression: `^(feat`. A person must fix it: agents do not edit .agent/.";
        Files.writeString(repo.resolve(".agent/sdlc.yml"), RULES + "git:\n  commitPattern: \"^(feat\"\n");
        // a commit above the base, so that check-pr has a subject to judge
        Proc.run(repo, "git", "-c", "user.name=t", "-c", "user.email=t@x", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "feat(PROJ-9): notes");
        main(repo, "", "check-pr");
        check("commit rule that is no regular expression: check-pr fails it in plain words, also with a commit above the base", code != 0 && (out + err).contains("FAIL  " + commitRule)
                && (out + err).contains("PASS  Branch ") && !(out + err).contains("PatternSyntax") && !(out + err).contains("Unclosed group"));
        Proc.run(repo, "git", "reset", "-q", "HEAD~1");
        Path msg = repo.resolve(".git/COMMIT_EDITMSG");
        Files.writeString(msg, "feat(PROJ-9): add refunds\n");
        main(repo, "", "git-hook", "commit-msg", msg.toString());
        check("commit rule that is no regular expression: the commit-msg hook refuses in plain words", code == 1 && err.contains("BLOCKED " + commitRule)
                && !err.contains("hook error") && !err.contains("Unclosed group"));
        main(repo, "", "config", "check");
        check("commit rule that is no regular expression: config check names it", code != 0 && out.contains("git.commitPattern is not a valid regular expression"));
        Proc.run(repo, "git", "reset", "-q");
        Proc.run(repo, "git", "update-ref", "-d", "refs/remotes/origin/develop");
        Files.delete(current);
    }

    // The commit-msg hook shows its example only where the configured rule takes it, else the rule itself.
    private static void commitWords(Path repo) throws IOException {
        Path msg = repo.resolve(".git/COMMIT_EDITMSG");
        Files.writeString(msg, "wip\n");
        main(repo, "", "git-hook", "commit-msg", msg.toString());
        check("commit words: with the default rule the hook shows the example the rule takes", code == 1 && err.contains("must look like:  feat(PROJ-123): add refund endpoint"));
        String rule = "^\\[PROJ-[0-9]+\\] .{5,}$";
        Files.writeString(repo.resolve(".agent/sdlc.yml"), RULES + "git:\n  commitPattern: \"^\\\\[PROJ-[0-9]+\\\\] .{5,}$\"\n");
        main(repo, "", "git-hook", "commit-msg", msg.toString());
        check("commit words: with a team's own rule the hook shows the rule, not an example it refuses", code == 1 && err.contains("Commit subject 'wip' must match git.commitPattern " + rule)
                && !err.contains("feat(PROJ-123)"));
        Files.writeString(msg, "[PROJ-9] add refunds\n");
        main(repo, "", "git-hook", "commit-msg", msg.toString());
        check("commit words: a subject the team's rule takes passes", code == 0);
        Files.writeString(repo.resolve(".agent/sdlc.yml"), RULES);
    }

    // The guard's refusal without a task points to tasks list: for a ticket with none, it says so and names the step that makes them.
    private static void noTasks(Path repo) {
        Ctx.root = repo;
        Ctx.cfg = Config.parse(RULES);
        Fakes.Recorder said = new Fakes.Recorder();
        Workflow w = new Workflow(new Fakes.Tracker(), new Fakes.Wiki(), said);
        check("tasks list: a ticket without tasks gets one line that names tasks create and the approved LLD it needs", w.tasks.list("PROJ-77") == 0
                && said.out.equals(List.of("PROJ-77 has no tasks yet. Next: java .agent/Sdlc.java tasks create PROJ-77 (it needs the approved LLD).")) && said.err.isEmpty());
    }

    // A session on another branch than the saved task's reads that the task is not here, not as if that story were the work.
    private static void otherBranch(Path repo) throws IOException {
        Path state = repo.resolve(".sdlc/PROJ-9/state.json"), current = repo.resolve(".sdlc/current.json");
        sdlc.util.Fs.makeParent(state);
        Files.writeString(state, STATE.formatted("started"));
        Files.writeString(current, "{\"story\": \"PROJ-9\", \"task\": \"PROJ-9/T1\", \"branch\": \"feature/PROJ-9-refunds\"}\n");
        Proc.run(repo, "git", "switch", "-q", "feature/PROJ-9-refunds");
        main(repo, "", "status");
        check("other branch: on the task's own branch status shows the task", code == 0 && out.contains("\nActive task: PROJ-9/T1 [T1] Refunds\n") && !out.contains("belongs to branch"));
        Proc.run(repo, "git", "switch", "-q", "-c", "bugfix/PROJ-10-meter");
        String line = "Story PROJ-9: its task PROJ-9/T1 belongs to branch feature/PROJ-9-refunds; this branch has no active task (code edits blocked)."
                + " To go on with it: git switch feature/PROJ-9-refunds.";
        main(repo, "", "status");
        check("other branch: status says the saved task belongs to its branch and this one has none", code == 0 && out.contains("\n" + line + "\n") && !out.contains("Active task:"));
        main(repo, "{}", "hook", "session-start");
        check("other branch: the session's start says the same", code == 0 && out.contains(line));
        Files.writeString(current, "{\"story\": \"PROJ-9\", \"task\": \"\", \"branch\": \"feature/PROJ-9-refunds\"}\n");
        main(repo, "", "status");
        check("other branch: a story with no started task, saved on another branch, says so too", code == 0
                && out.contains("\nStory PROJ-9 belongs to branch feature/PROJ-9-refunds; this branch has no active task (code edits blocked)."
                        + " To go on with it: git switch feature/PROJ-9-refunds.\n"));
        Files.writeString(current, "{\"story\": \"PROJ-9\", \"task\": \"PROJ-9/T1\", \"branch\": \"feature/PROJ-9-merged\"}\n");
        main(repo, "", "status");
        check("other branch: a branch that is gone, here and on origin, is not named to git switch; tasks list is the next step", code == 0
                && out.contains("\nStory PROJ-9: its task PROJ-9/T1 belongs to branch feature/PROJ-9-merged, which is gone (neither here nor on origin); this branch has no active"
                        + " task (code edits blocked). To see what is left of the story: java .agent/Sdlc.java tasks list PROJ-9.\n") && !out.contains("git switch"));
        Proc.run(repo, "git", "update-ref", "refs/remotes/origin/feature/PROJ-9-merged", "HEAD");
        main(repo, "", "status");
        check("other branch: a branch only origin has is named to git switch, which makes it local", code == 0
                && out.contains(" belongs to branch feature/PROJ-9-merged; this branch has no active task (code edits blocked). To go on with it: git switch feature/PROJ-9-merged.\n"));
        Proc.run(repo, "git", "update-ref", "-d", "refs/remotes/origin/feature/PROJ-9-merged");
        Files.writeString(current, "{\"story\": \"PROJ-9\", \"task\": \"PROJ-9/T1\"}\n");
        main(repo, "", "status");
        check("other branch: a task saved without its branch stays active anywhere, as before", code == 0 && out.contains("\nActive task: PROJ-9/T1 [T1] Refunds\n"));
        Files.delete(current);
    }

    // approval check of a ticket with no page ends with the steps still open for it, in order, as the gates are set.
    private static void nextStep(Path repo) {
        Ctx.root = repo;
        String rules = "stack: java-maven\nproject:\n  team: pay\njira:\n  projectKeys: [PROJ]\nconfluence:\n  publish:\n    lld: {space: DEV}\n    testDesign: {space: QE}\n";
        Ctx.cfg = Config.parse(rules);
        Fakes.Tracker tracker = new Fakes.Tracker();
        Fakes.Wiki wiki = new Fakes.Wiki();
        Fakes.Recorder said = new Fakes.Recorder();
        Workflow w = new Workflow(tracker, wiki, said);
        check("next step: approval check of a missing LLD ends with every step, in order", w.approvals.cli("check", "PROJ-9", "lld") == 1
                && last(said).equals("Next for PROJ-9: /test-design PROJ-9, then /design PROJ-9, then /feature PROJ-9."));
        check("next step: approval check of a missing test design ends the same", w.approvals.cli("check", "PROJ-9", "testDesign") == 1
                && last(said).equals("Next for PROJ-9: /test-design PROJ-9, then /design PROJ-9, then /feature PROJ-9."));
        String td = wiki.publish("QE", "", "PROJ-9 - Test scenarios", "<p>TS-01</p>").id();
        check("next step: a test design that is not approved yet is a person's step", w.approvals.cli("check", "PROJ-9", "lld") == 1
                && last(said).equals("Next for PROJ-9: a person approves the test design, then /design PROJ-9, then /feature PROJ-9."));
        tracker.say("PROJ-9", Approvals.line("PROJ-9", "testDesign", wiki.page(td)), "lead", false);
        check("next step: an approved test design is no step", w.approvals.cli("check", "PROJ-9", "lld") == 1
                && last(said).equals("Next for PROJ-9: /design PROJ-9, then /feature PROJ-9."));
        Ctx.cfg = Config.parse(rules + "gates:\n  testDesign: off\n");
        check("next step: with gates.testDesign off there is no test design step", w.approvals.cli("check", "PROJ-10", "lld") == 1
                && last(said).equals("Next for PROJ-10: /design PROJ-10, then /feature PROJ-10."));
        Ctx.cfg = Config.parse(rules + "gates:\n  testDesign: optional\n");
        wiki.publish("QE", "", "PROJ-12 - Test scenarios", "<p>TS-01</p>");
        check("next step: with gates.testDesign optional a test design that is not approved is no person's step", w.approvals.cli("check", "PROJ-12", "lld") == 1
                && last(said).equals("Next for PROJ-12: /design PROJ-12, then /feature PROJ-12."));
        Ctx.cfg = Config.parse(rules);
        wiki.publish("DEV", "", "PROJ-11 - LLD - pay", "<p>T1</p>");
        said.err.clear();
        check("next step: a page that is there but not approved gets the approval line, no next step", w.approvals.cli("check", "PROJ-11", "lld") == 1
                && said.err.stream().noneMatch(l -> l.startsWith("Next for")));
    }

    private static String last(Fakes.Recorder said) {
        return said.err.isEmpty() ? "" : said.err.get(said.err.size() - 1);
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
