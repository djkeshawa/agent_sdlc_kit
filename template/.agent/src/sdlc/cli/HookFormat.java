package sdlc.cli;

import java.util.Map;

import sdlc.core.Store;

public enum HookFormat {
    COPILOT, STRICT;

    public static HookFormat of(String tool) {
        return "claude".equals(tool) || "codex".equals(tool) ? STRICT : COPILOT;
    }

    public Map<String, Object> permission(String word, String reason) {
        return output(Store.map("hookEventName", "PreToolUse", "permissionDecision", word, "permissionDecisionReason", reason));
    }

    public Map<String, Object> context(String event, String text) {
        return output(Store.map("hookEventName", event, "additionalContext", text));
    }

    public Map<String, Object> block(String reason) {
        return this == STRICT ? Store.map("decision", "block", "reason", reason)
                : output(Store.map("hookEventName", "Stop", "decision", "block", "reason", reason));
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
