package sdlc.selftest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.util.Proc;

public final class SelfTest {
    private SelfTest() {}

    public static int run() throws IOException {
        return run(false, false);
    }

    /** quick: without the test classes that run `sdlc check` on scratch repositories. They are nine tenths of the time (each run
     *  of the check starts about forty git processes, and they run it some thousand times) and test nothing of the machine that
     *  the others do not: `setup` runs the quick ones, `selftest` all, `selftest --quick` the quick ones.
     *  kitTexts: also the wording of the kit's own texts (AGENTS.md, templates, agents, prompts). Only the kit's own runs ask for it
     *  (`selftest --kit-texts`, verify/run.sh): in a repository these texts are the team's, free to change. */
    public static int run(boolean quick, boolean kitTexts) throws IOException {
        Asserts.passed = 0;
        Asserts.failed = 0;
        // the tests run the tool's commands for a person in-process; an agent that runs selftest does not turn them away
        java.util.Map<String, String> savedEnv = sdlc.core.AgentRun.useEnv(java.util.Map.of());
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path tmp = Files.createTempDirectory("sdlc-selftest").toRealPath();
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
            MustPassTests.run(savedRoot);
            TextTests.run();
            WorkflowTests.run(tmp);
            HintCommentTests.run(kitTexts ? savedRoot : null);
            OnePageTests.run(tmp);
            ChildrenTests.run(tmp);
            if (kitTexts) OnePageTests.texts(savedRoot);
            if (!quick) OnePageTests.proof();
            RoundTests.run();
            MultiRepoTests.run(tmp);
            if (!quick) TrustTests.run();
            if (!quick) CheckTests.run();
            if (!quick) NamedFilesTests.run();
            if (!quick) GradleTests.run();
            if (!quick) IntegrityTests.run();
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
            if (!quick) LandedTests.run();
            if (!quick) VitestStartTests.run();
            SettingsTests.run();
            HookTests.run();
            ConfigApplyTests.run();
            UpgradeTests.run();
            LineBreakNameTests.run();
            if (!quick) QuotedNameTests.run();
            GitNameTests.run();
            CliTests.run();
            OptionsTests.run();
            AgentRunTests.run();
            TimeBudgetTests.run();
            if (kitTexts) PromptTests.run(savedRoot);
            PrWorkflowTests.run(savedRoot);
        } finally {
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            sdlc.core.AgentRun.useEnv(savedEnv);
            delete(tmp);
        }
        int failed = Asserts.failed;
        System.out.println((failed == 0 ? "SELFTEST PASSED" : "SELFTEST FAILED") + "  (" + Asserts.passed + " passed, " + failed + " failed"
                + (quick ? "; the quick ones: `java .agent/Sdlc.java selftest` runs all, in some minutes" : "") + ")");
        return failed == 0 ? 0 : 1;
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
