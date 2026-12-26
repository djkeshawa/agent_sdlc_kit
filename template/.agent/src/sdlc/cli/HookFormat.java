package sdlc.cli;

import java.util.Map;

import sdlc.core.Store;

public enum HookFormat {
    COPILOT, STRICT, CODEX;

    // No name: the hooks file of Copilot has none. An unknown name gets no question, as nobody knows what its program does with one.
    public static HookFormat of(String tool) {
        return tool == null || tool.equals("copilot") ? COPILOT : tool.equals("claude") ? STRICT : CODEX;
    }

    /** Whether the tool puts a hook's question to a person. Codex does not: it reports the "ask" as unsupported and runs the call (its test unsupported_permission_decision_fails_open). */
    boolean asks() {
        return this != CODEX;
    }

    public Map<String, Object> permission(String word, String reason) {
        return output(Store.map("hookEventName", "PreToolUse", "permissionDecision", word, "permissionDecisionReason", reason));
    }

    public Map<String, Object> context(String event, String text) {
        return output(Store.map("hookEventName", event, "additionalContext", text));
    }

    public Map<String, Object> block(String reason) {
        return this != COPILOT ? Store.map("decision", "block", "reason", reason)
                : output(Store.map("hookEventName", "Stop", "decision", "block", "reason", reason));
    }

    /** A line the program shows the person, not the agent. */
    static Map<String, Object> tell(Map<String, Object> output, String text) {
        if (!text.isEmpty()) output.put("systemMessage", text);
        return output;
    }

    // Copilot also reads the decision or context at the top level.
    private Map<String, Object> output(Map<String, Object> event) {
        Map<String, Object> out = Store.map();
        if (this == COPILOT) {
            out.putAll(event);
            out.remove("hookEventName");
        }
        out.put("hookSpecificOutput", event);
        return out;
    }
}
