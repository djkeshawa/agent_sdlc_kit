package sdlc.core;

import java.util.List;
import java.util.Map;

/**
 * Whether the tool runs under a coding agent, and the commands only a person runs. The shell guard reads a command as text
 * before the shell runs it, so words the shell makes on the way (a variable, a glob, xargs input) can hide what it becomes.
 * Here the words are final: the tool refuses a person's command when an agent started it, whatever spelling got it there.
 *
 * An agent is known by the variables its terminals carry. A person's own terminal has none of them; a person who types in an
 * agent's terminal (Claude Code's ! prefix) runs these commands in a terminal of their own instead.
 */
public final class AgentRun {
    /** Set by the agents themselves; SDLC_AGENT is the kit's own, for a team to set in an agent the list does not know. */
    public static final List<String> MARKERS = List.of("SDLC_AGENT", "CLAUDECODE", "CLAUDE_CODE_ENTRYPOINT", "CODEX_THREAD_ID", "CODEX_SANDBOX", "CODEX_CLI",
            "AI_AGENT", "COPILOT_AGENT", "COPILOT_CLI", "GITHUB_COPILOT_CLI_MODE", "GEMINI_CLI", "CURSOR_AGENT", "AGENT_CLI");

    private static Map<String, String> env = System.getenv();

    private AgentRun() {
    }

    /** For the self tests: the variables the tool reads in place of its own. */
    public static Map<String, String> useEnv(Map<String, String> replacement) {
        Map<String, String> before = env;
        env = Map.copyOf(replacement);
        return before;
    }

    /** The first marker of an agent among the variables, or null. A marker counts whatever its value, also an empty one. */
    public static String marker() {
        for (String m : MARKERS) if (env.containsKey(m)) return m;
        return null;
    }

    /**
     * What the command is, when only a person runs it, or null. The hooks are left out: the agent's IDE and git run them, inside
     * the agent's terminal. review record has its own check (Gate).
     */
    public static String personOnly(String[] a) {
        String c0 = a.length > 0 ? a[0] : "", c1 = a.length > 1 ? a[1] : "";
        boolean anyway = List.of(a).contains("--create-anyway");
        if ((c0.equals("tasks") || c0.equals("stories")) && c1.equals("create") && anyway) return c0 + " create --create-anyway";
        if (c0.equals("setup") || c0.equals("upgrade") || c0.equals("eval")) return c0;
        if (c0.equals("config") && c1.equals("apply") || c0.equals("tests") && c1.equals("lock") || c0.equals("mandate") && c1.equals("approve")) return c0 + " " + c1;
        return null;
    }

    /** Refuses a person's command when an agent runs the tool. */
    public static void check(String[] a) {
        String what = personOnly(a), marker = marker();
        if (what == null || marker == null) return;
        throw new UsageException("`" + what + "` is for a person, and this tool runs under a coding agent (" + marker + " is set). "
                + "Agent: stop and report this to the person; do not try another way. Person: run it yourself in a terminal of your own, outside the agent.");
    }
}
