package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.Asserts.throwsUsage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import sdlc.Main;
import sdlc.core.AgentRun;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.UsageException;

/** The tool refuses a person's command when a coding agent runs it, whatever spelling brought the words there. */
final class AgentRunTests {
    private AgentRunTests() {
    }

    static void run() {
        Map<String, String> saved = AgentRun.useEnv(Map.of());
        try {
            for (String[] person : List.of(new String[] {"tasks", "create", "PAY-9", "--create-anyway"}, new String[] {"tasks", "create", "--create-anyway", "PAY-9"},
                    new String[] {"stories", "create", "E-1", "--create-anyway"}, new String[] {"setup"}, new String[] {"upgrade", "--check"},
                    new String[] {"config", "apply"}, new String[] {"tests", "lock", "PAY-9"}, new String[] {"mandate", "approve", "fix-search"},
                    new String[] {"eval", "collect", "E-1"}, new String[] {"eval", "score"})) {
                String shown = String.join(" ", person);
                check("a person's command is known: " + shown, AgentRun.personOnly(person) != null);
                AgentRun.useEnv(Map.of());
                check("a person runs it in their own terminal: " + shown, !throwsUsage(() -> AgentRun.check(person)));
                for (String marker : AgentRun.MARKERS) {
                    AgentRun.useEnv(Map.of(marker, "1"));
                    check("refused under an agent (" + marker + "): " + shown, throwsUsage(() -> AgentRun.check(person)));
                }
                AgentRun.useEnv(Map.of("CLAUDECODE", ""));
                check("an emptied marker still counts: " + shown, throwsUsage(() -> AgentRun.check(person)));
            }
            AgentRun.useEnv(Map.of("CODEX_THREAD_ID", "t-1"));
            for (String[] agent : List.of(new String[] {"tasks", "create", "PAY-9"}, new String[] {"stories", "create", "E-1"}, new String[] {"task", "start", "PAY-10"},
                    new String[] {"status"}, new String[] {"verify"}, new String[] {"tests", "status"}, new String[] {"mandate", "check"}, new String[] {"config", "check"},
                    new String[] {"hook", "pre-tool-use"}, new String[] {"git-hook", "pre-commit"}, new String[] {"review", "record", "PAY-10"}, new String[] {"jira", "get", "PAY-9"})) {
                check("an agent runs its own commands: " + String.join(" ", agent), AgentRun.personOnly(agent) == null && !throwsUsage(() -> AgentRun.check(agent)));
            }
            AgentRun.useEnv(Map.of("PATH", "/usr/bin", "TERM_PROGRAM", "vscode", "HOME", "/home/x"));
            check("a person's VS Code terminal is no agent", AgentRun.marker() == null);
            AgentRun.useEnv(Map.of("AI_AGENT", "github_copilot_vscode_agent"));
            try {
                AgentRun.check(new String[] {"tasks", "create", "PAY-9", "--create-anyway"});
                check("the refusal is thrown", false);
            } catch (UsageException e) {
                check("the refusal names the command, the marker, and tells the agent to stop", e.getMessage().contains("`tasks create --create-anyway`")
                        && e.getMessage().contains("AI_AGENT") && e.getMessage().contains("stop and report") && e.getMessage().contains("terminal of your own"));
            }
            // the tool itself, run as a command: setup under an agent stops before it writes anything (exit 3, the usage exit)
            Path root = Ctx.root;
            Config cfg = Ctx.cfg;
            AgentRun.useEnv(Map.of("CLAUDECODE", "1"));
            try {
                boolean before = Files.exists(root.resolve(".gitattributes"));
                TestOutput ran = TestOutput.both(() -> Main.run(new String[] {"setup"}, "", root));
                check("sdlc setup under an agent exits 3, says it is for a person and writes nothing: " + ran.err(), ran.code() == 3 && ran.err().contains("`setup` is for a person")
                        && Files.exists(root.resolve(".gitattributes")) == before);
            } finally {
                Ctx.root = root;
                Ctx.cfg = cfg;
            }
        } finally {
            AgentRun.useEnv(saved);
        }
    }
}
