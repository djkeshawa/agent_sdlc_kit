package sdlc.guard;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.util.Json;

public final class McpRules {
    private static final Set<String> READ_VERBS = Set.of("get", "search", "list", "fetch", "read", "lookup", "find", "query", "view", "show", "describe", "download", "discover", "whoami", "info", "analyze", "analyse", "check");
    private static final Set<String> WRITE_VERBS = Set.of("create", "update", "edit", "delete", "remove", "transition", "add", "post", "upload", "link", "move", "assign", "set", "write", "publish", "merge", "push", "close", "approve", "submit", "archive", "rename", "destructive", "comment", "reply", "resolve", "dismiss", "fork", "request", "change", "toggle", "mark",
            "run", "rerun", "cancel", "dispatch", "trigger", "start", "stop", "enable", "disable", "lock", "unlock", "invite", "import", "send",
            "install", "uninstall", "revoke", "grant", "restore", "retry", "deploy", "redeploy", "release", "transfer", "star", "unstar", "watch",
            "unwatch", "pin", "unpin", "label", "convert", "sync", "reopen", "apply", "save", "put", "patch", "insert", "replace", "clear", "reset",
            "execute", "exec", "invoke", "call", "reject", "vote", "subscribe", "unsubscribe", "share", "attach", "detach", "bulk");

    private final Guard g;

    McpRules(Guard g) {
        this.g = g;
    }

    public boolean isExternal(String tool) {
        String lower = tool.toLowerCase(Locale.ROOT);
        for (String hint : g.cfg.list("mcp.serverHints")) if (lower.contains(hint.toLowerCase(Locale.ROOT))) return true;
        return false;
    }

    public Decision check(String tool) {
        if (g.cfg.bool("mcp.allowWrites", false)) return Decision.allow();
        List<String> words = words(tool);
        if (words.contains("destructive") || words.contains("write") && !words.contains("read")) return deny(tool);
        List<String> actions = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            String w = words.get(i);
            boolean verb = READ_VERBS.contains(w) || WRITE_VERBS.contains(w);
            boolean joined = i > 0 && (words.get(i - 1).equals("or") || words.get(i - 1).equals("and"));
            if (verb && (actions.isEmpty() || joined)) actions.add(w);
        }
        if (actions.isEmpty()) return Decision.ask("`" + sdlc.util.SafeOut.oneLine(tool) + "` is an MCP action the guard does not recognise as a read. Approve only if it changes nothing.");
        if (actions.stream().anyMatch(WRITE_VERBS::contains)) return deny(tool);
        return Decision.allow();
    }

    // An MCP server may read files of this computer: a credentials file it is given is refused, as for the agent's own tools. The
    // names of the arguments are the server's choice, so any value may be a path, but for those that hold a search or a text.
    private static final Pattern PATH_KEY = Pattern.compile("path|file|uri|dir|folder");
    private static final Pattern TEXT_KEY = Pattern.compile("^q$|query|jql|cql|search|pattern|regex|exclude|ignore|text|body|content|title|description|message|comment|prompt");

    public Decision files(Map<String, Object> args) {
        return files("", args);
    }

    private Decision files(String key, Object value) {
        Decision d = Decision.allow();
        if (value instanceof Map<?, ?> map) for (Map.Entry<?, ?> e : map.entrySet()) d = d.strictest(files(String.valueOf(e.getKey()).toLowerCase(Locale.ROOT), e.getValue()));
        else if (value instanceof List<?> list) for (Object item : list) d = d.strictest(files(key, item));
        else if (value instanceof String s) {
            boolean path = PATH_KEY.matcher(key).find();
            if (TEXT_KEY.matcher(key).find() || !path && s.chars().anyMatch(Character::isWhitespace)) return d;
            String name = s;
            if (s.regionMatches(true, 0, "file:", 0, 5)) name = decoded(s.substring(5).replaceFirst("^//(localhost(?=/))?", ""));
            else if (s.contains("://")) return d; // a page of another system
            d = g.files.checkRead(List.of(name));
            if (!d.denied() && FileRules.isGlob(name) && g.files.isSecretWord(name)) d = Decision.deny("`" + sdlc.util.SafeOut.oneLine(name) + "` takes in a file that holds credentials or hidden test data. Agents never read it.");
        }
        return d;
    }

    private static String decoded(String uri) {
        try {
            return URLDecoder.decode(uri.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) { // a % that stands for itself
            return uri;
        }
    }

    private static Decision deny(String tool) {
        return Decision.deny("`" + sdlc.util.SafeOut.oneLine(tool) + "` writes to an external system. Agents read through MCP and write through the audited tool, "
                + "e.g. java .agent/Sdlc.java jira comment <KEY> --file <file>, or gh pr create for pull requests.");
    }

    static List<String> words(String tool) {
        List<String> w = rawWords(tool);
        int i = w.indexOf("execute");
        if (i >= 0 && i + 1 < w.size() && w.get(i + 1).equals("read")) w.remove(i);
        return w;
    }

    private static List<String> rawWords(String tool) {
        String spaced = tool.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replaceAll("[^A-Za-z0-9]+", " ");
        List<String> out = new ArrayList<>();
        for (String w : spaced.toLowerCase(Locale.ROOT).trim().split("\\s+")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    public Decision subagent(String tool, Map<String, Object> args) {
        String lower = tool.toLowerCase(Locale.ROOT);
        // Codex 0.179 names its tool "collaborationspawn_agent" to a hook: the tool's group and its name in one word.
        if (!lower.contains("subagent") && !(lower.endsWith("spawn_agent") && !isExternal(tool)) && !lower.equals("agent") && !lower.equals("task")) return null;
        String text = Json.write(args).toLowerCase(Locale.ROOT);
        if (text.contains("implementer") || text.contains("ci-fixer")) return g.gate.anotherFixRound();
        return Decision.allow();
    }
}
