package sdlc.guard;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import sdlc.util.Glob;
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
    // names of the arguments are the server's choice: under one for a file every value is a path, under one for a search or a text
    // none is, and under any other (a label, a topic, an address) only a value that looks like the path of a file.
    private enum Key { FILE, TEXT, BRANCH, OTHER }

    private static final Pattern FILE_WORD = Pattern.compile(".*(?<!pro)files?|.*paths?|file.*|path.*|uris?|dirs?|director(?:y|ies)|folders?");
    private static final Pattern TEXT_WORD = Pattern.compile("q|jql|cql|regex|.*(?:quer(?:y|ies)|search|patterns?|globs?|(?<!con)text|body|contents?|titles?|descriptions?|messages?|comments?|prompts?)");
    private static final Pattern LEFT_OUT = Pattern.compile("exclu.*|ignore.*");
    private static final Pattern BRANCH_WORD = Pattern.compile("refs?|shas?|heads?|base|branch(?:es)?|tags?|commits?|rev|revisions?");
    private static final Pattern NO_BRANCH = Pattern.compile("(?s)(?:.*[/:])?\\..*|[/~].*|[A-Za-z]:/.*"); // no part of a branch's name starts with a dot
    private static final Pattern ADDRESS = Pattern.compile("(?i)^[a-z][a-z0-9+.-]*://"), PORT = Pattern.compile("^[\\w.-]+:\\d+(?:/|$)"), HOST = Pattern.compile("^[\\w-]+(?:\\.[\\w-]+)+/");

    private static Key kind(String key) {
        List<String> words = rawWords(key);
        if (words.stream().anyMatch(LEFT_OUT.asMatchPredicate())) return Key.TEXT;
        List<String> telling = words.stream().filter(w -> TEXT_WORD.matcher(w).matches() || FILE_WORD.matcher(w).matches()).toList();
        if (!telling.isEmpty()) { // the last one says what the value is: searchPath and textFile are files, file_content is a text
            boolean text = TEXT_WORD.matcher(telling.get(telling.size() - 1)).matches();
            return !text ? Key.FILE : telling.stream().allMatch(TEXT_WORD.asMatchPredicate()) ? Key.TEXT : Key.OTHER;
        }
        return words.stream().anyMatch(BRANCH_WORD.asMatchPredicate()) ? Key.BRANCH : Key.OTHER;
    }

    public Decision files(Map<String, Object> args) {
        return files("", args);
    }

    private Decision files(String key, Object value) {
        Decision d = Decision.allow();
        if (value instanceof Map<?, ?> map) for (Map.Entry<?, ?> e : map.entrySet()) d = d.strictest(files(String.valueOf(e.getKey()), e.getValue()));
        else if (value instanceof List<?> list) for (Object item : list) d = d.strictest(files(key, item));
        else if (value instanceof String s) return file(kind(key), s);
        return d;
    }

    private Decision file(Key key, String given) {
        String value = given.strip(); // as many servers read it
        String address = value.replaceAll("[\\t\\r\\n]", "").replace('\\', '/'); // as a browser reads one
        boolean blank = address.chars().anyMatch(Character::isWhitespace);
        if (address.regionMatches(true, 0, "file:", 0, 5) && (!blank || key != Key.TEXT && address.startsWith("/", 5))) {
            String name = address.substring(5).replaceFirst("^//(localhost(?=/))?", "");
            return named(decoded(name)).strictest(named(decoded(name.replaceFirst("[?#].*", "")))); // local.env#x opens local.env
        }
        if (key == Key.TEXT) return Decision.allow();
        if (value.indexOf('\0') >= 0) return FileRules.NUL;
        if (ADDRESS.matcher(address).find() && !address.contains("/../")) return Decision.allow(); // a page of another system
        return key == Key.FILE || looksLikeFile(value, key) ? named(value) : Decision.allow();
    }

    private Decision named(String name) {
        Decision d = g.files.checkRead(List.of(name));
        if (d.denied() || !FileRules.isGlob(name) || !g.files.isSecretWord(name)) return d;
        return Decision.deny("`" + sdlc.util.SafeOut.oneLine(name) + "` takes in a file that holds credentials or hidden test data. Agents never read it.");
    }

    // secrets, feature/secrets/rotate and localhost:5173/secrets/list look like none; .agent/local.env, ~/keys/x, config/prod.env and
    // secrets/db.txt do, and so does any name there is a file of.
    private boolean looksLikeFile(String value, Key key) {
        String v = value.replace('\\', '/');
        if (key == Key.BRANCH && !NO_BRANCH.matcher(v).matches()) return false;
        if (FileRules.isFile(g.root, List.of(v))) return true;
        if (v.chars().anyMatch(Character::isWhitespace) || PORT.matcher(v).find() && !v.contains("/../")) return false;
        if (v.indexOf('/') < 0) return v.startsWith(".") && !FileRules.isGlob(v);
        String[] parts = v.split("/", -1);
        for (String part : parts) if (part.startsWith(".") || part.startsWith("~")) return true;
        if (value.indexOf('\\') >= 0 || v.matches("(?s)[A-Za-z]:/.*")) return true;
        Path top = parts[0].isEmpty() && !parts[1].isEmpty() ? FileRules.place(g.root, "/" + parts[1]) : null; // /home/me/x, but not the /api/v1/x of a web address
        if (top != null && Files.exists(top)) return true;
        String last = parts[parts.length - 1];
        if (Glob.any(g.cfg.list("paths.secret").stream().filter(p -> !p.endsWith("/**")).toList(), last)) return true; // keys/id_rsa, but not area/secrets
        return last.matches(".*\\.[A-Za-z][A-Za-z0-9]*") && !HOST.matcher(v).find();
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
