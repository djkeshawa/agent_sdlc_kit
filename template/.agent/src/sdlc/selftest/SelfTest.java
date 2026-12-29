package sdlc.selftest;

import static sdlc.selftest.TestRepo.delete;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.util.Proc;

public final class SelfTest {
    private SelfTest() {}

    public static int run() throws IOException {
        return run(false, false);
    }

    /** For every git the tests start: after a commit git may run its maintenance in the background (on macOS it does), which makes
     *  and removes files below .git while a test reads or removes the folder. After the settings the caller's own environment has. */
    private static java.util.Map<String, String> noMaintenance(String count) {
        int n = count == null || !count.matches("\\d{1,4}") ? 0 : Integer.parseInt(count);
        return java.util.Map.of("GIT_CONFIG_COUNT", "" + (n + 2), "GIT_CONFIG_KEY_" + n, "maintenance.auto", "GIT_CONFIG_VALUE_" + n, "false",
                "GIT_CONFIG_KEY_" + (n + 1), "gc.auto", "GIT_CONFIG_VALUE_" + (n + 1), "0");
    }

    /** quick: without the test classes that run `sdlc check` on scratch repositories. They are nine tenths of the time (each run
     *  of the check starts about forty git processes, and they run it some thousand times) and test nothing of the machine that
     *  the others do not: `setup` runs the quick ones, `selftest` all, `selftest --quick` the quick ones.
     *  kitTexts: also the wording of the kit's own texts (AGENTS.md, templates, agents, prompts). Only the kit's own runs ask for it
     *  (`selftest --kit-texts`, verify/run.sh): in a repository these texts are the team's, free to change. */
    public static int run(boolean quick, boolean kitTexts) throws IOException {
        Asserts.passed = 0;
        Asserts.failed = 0;
        Asserts.kitTexts = kitTexts;
        // the tests run the tool's commands for a person in-process; an agent that runs selftest does not turn them away
        java.util.Map<String, String> savedEnv = sdlc.core.AgentRun.useEnv(java.util.Map.of());
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        java.util.Map<String, String> quiet = noMaintenance(System.getenv("GIT_CONFIG_COUNT"));
        Proc.ENV.putAll(quiet);
        Path tmp = Files.createTempDirectory("sdlc-selftest").toRealPath();
        // a test keeps to itself what it makes the tool say: `setup` would show it to a person as if setup had failed
        PrintStream err = System.err;
        ByteArrayOutputStream stray = new ByteArrayOutputStream();
        if (kitTexts) System.setErr(new PrintStream(new OutputStream() {
            @Override
            public void write(int b) {
                stray.write(b);
                err.write(b);
            }
        }, true, java.nio.charset.Charset.defaultCharset()));
        try {
            Files.createDirectories(tmp.resolve(".agent"));
            Files.writeString(tmp.resolve(".agent/sdlc.yml"), "stack: java-maven\njira:\n  projectKeys: [PROJ]\nci:\n  jenkins:\n    url: https://ci.x.com\n");
            Files.writeString(tmp.resolve(".agent/local.env"), "JIRA_TOKEN=selftest-not-a-token\n");
            Files.writeString(tmp.resolve("AGENTS.md"), "# rules\n");
            Files.createDirectories(tmp.resolve("src/main/java/demo"));
            Files.writeString(tmp.resolve("src/main/java/demo/A.java"), "class A {}\n");
            Files.createDirectories(tmp.resolve(".sdlc/PROJ-1/drafts"));
            Files.write(tmp.resolve(".sdlc/PROJ-1/drafts/mindmap.png"), new byte[] {(byte) 0x89, 'P', 'N', 'G'});
            Files.createDirectories(tmp.resolve("scripts"));
            Files.writeString(tmp.resolve("scripts/build.mjs"), "console.log('build')\n");
            Proc.run(tmp, "git", "init", "-q", "-b", "develop");
            Proc.run(tmp, "git", "add", "scripts/build.mjs", "src/main/java/demo/A.java");
            Proc.run(tmp, "git", "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null",
                    "commit", "-q", "-m", "chore(PROJ-1): selftest fixture");
            Ctx.init(tmp);
            ParsingTests.run();
            YamlTests.run();
            JavaGuardTests.run(tmp);
            NodeGuardTests.run(tmp);
            SecretShapeTests.run();
            SecretFormTests.run();
            HooksPathTests.run();
            MaskedLinesTests.run();
            MustPassTests.run(savedRoot, kitTexts);
            TextTests.run();
            WorkflowTests.run(tmp);
            HintCommentTests.run(kitTexts ? savedRoot : null);
            OnePageTests.run(tmp);
            ChildrenTests.run(tmp);
            if (kitTexts) OnePageTests.texts(savedRoot);
            if (!quick) OnePageTests.proof();
            if (!quick) OnePageTests.change();
            RoundTests.run();
            JiraFlowTests.run();
            PageVersionTests.run();
            MultiRepoTests.run(tmp);
            if (!quick) TrustTests.run();
            if (!quick) CheckTests.run();
            if (!quick) NamedFilesTests.run();
            if (!quick) GradleTests.run();
            if (!quick) IntegrityTests.run();
            WhereElseTests.run();
            MandateTests.run();
            if (!quick) MandateFlowTests.run();
            if (!quick) BuildLogicTests.run();
            if (!quick) OtherCaseTests.run();
            if (!quick) LinkedNamesTests.run();
            if (!quick) PrReportTests.run();
            if (!quick) ApprovalTests.run();
            ReviewModeTests.run();
            if (!quick) PlanningTests.run(tmp);
            ChangeHunkTests.run();
            OldBugsTests.run(quick);
            if (!quick) LandedTests.run();
            if (!quick) VitestStartTests.run();
            SettingsTests.run();
            HookTests.run();
            if (!quick) LessonTests.run();
            ManifestTests.run();
            AloneTests.run();
            AloneTextTests.run();
            CommitHookTests.run();
            BuildLogTests.run();
            HookStartTests.run(savedRoot, quick);
            CommitRecordTests.run(quick, kitTexts ? savedRoot : null);
            AuditTests.run();
            ConfigApplyTests.run();
            UpgradeTests.run();
            LineBreakNameTests.run();
            LineReadingTests.run();
            if (!quick) QuotedNameTests.run();
            GitNameTests.run();
            NestedGitTests.run();
            GitSpellingTests.run();
            VerifiedFilesTests.run();
            CliTests.run();
            OptionsTests.run();
            AgentRunTests.run();
            LoadedCodeTests.run();
            CodeFilesTests.run();
            ProgramOutputTests.run();
            GuardHoleTests.run();
            HiddenCommandTests.run();
            SubmoduleProgramTests.run();
            TimeBudgetTests.run();
            if (kitTexts) PromptTests.run(savedRoot);
            if (kitTexts) AloneTextTests.texts(savedRoot);
            PrWorkflowTests.run(savedRoot);
            // on Windows a folder that a test made read-only cannot be removed, and the tool rightly says so
            if (kitTexts && !Proc.WINDOWS) Asserts.check("the self tests print nothing on stderr", stray.size() == 0);
        } finally {
            System.setErr(err);
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            sdlc.core.AgentRun.useEnv(savedEnv);
            Proc.ENV.keySet().removeAll(quiet.keySet());
            delete(tmp);
        }
        int failed = Asserts.failed;
        System.out.println((failed == 0 ? "SELFTEST PASSED" : "SELFTEST FAILED") + "  (" + Asserts.passed + " passed, " + failed + " failed"
                + (quick ? "; the quick ones: `java .agent/Sdlc.java selftest` runs all, in some minutes" : "") + ")");
        return failed == 0 ? 0 : 1;
    }
}
