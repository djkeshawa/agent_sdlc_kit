package sdlc.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.util.Json;
import sdlc.util.SafeOut;

public final class AgentTools {
    static final List<String> EVENTS = List.of("PreToolUse:pre-tool-use", "PostToolUse:post-tool-use", "Stop:stop", "SessionStart:session-start");
    // The hook after a tool use has work only after a tool that changes files or runs a command (PowerShell: Claude Code on Windows;
    // Codex: Bash, and apply_patch also as Edit or Write). A read tool would only start the tool once more. The guard before a tool
    // use runs for every tool.
    static final String CHANGING_TOOLS = "Bash|PowerShell|Edit|MultiEdit|Write|NotebookEdit|apply_patch";

    record Agent(String name, String description, List<String> tools, String body) {}

    public record Prompt(String name, String description, String agent, String argumentHint, String body) {}

    // Copilot's own agent, not a custom one: the prompt's body is the instruction, in the chat the user typed it in.
    public static final String OWN_INSTRUCTIONS = "agent";

    // A name becomes a file path and a line of front matter: only names like the kit's own pass.
    static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");
    static final int NAME_MAX = 64;
    static final Set<String> DRAFTERS = Set.of("qe-designer", "designer");

    private AgentTools() {}

    // Every file config apply writes, with its text or the file of .github/skills it copies as it is, and what it reports. Worked out
    // before the first write: a source or a target it refuses leaves every file as it was. The last word for a file wins.
    public record Plan(Map<Path, String> files, Map<Path, Path> copies, List<String> lines) {
        void text(Path to, String text) {
            copies.remove(to);
            files.put(to, text);
        }

        void copy(Path to, Path from) {
            files.remove(to);
            copies.put(to, from);
        }
    }

    public static void apply() throws IOException {
        write(plan());
    }

    public static Plan plan() throws IOException {
        Plan plan = new Plan(new LinkedHashMap<>(), new LinkedHashMap<>(), new ArrayList<>());
        if (!generates()) return plan;
        List<Agent> agents = agents();
        List<Prompt> prompts = prompts();
        Map<String, Path> skills = skills();
        List<String> tools = Ctx.cfg.list("tools");
        if (tools.contains("claude")) claude(plan, agents, prompts, skills);
        if (tools.contains("codex")) codex(plan, agents, prompts, skills);
        for (Path f : plan.files().keySet()) Links.target(f);
        for (Path f : plan.copies().keySet()) Links.target(f);
        return plan;
    }

    public static void write(Plan plan) throws IOException {
        for (Map.Entry<Path, Path> c : plan.copies().entrySet()) {
            sdlc.util.Fs.makeParent(c.getKey());
            Files.write(c.getKey(), Files.readAllBytes(c.getValue()));
        }
        plan.files().forEach(Store::writeText);
        plan.lines().forEach(System.out::println);
    }

    private static boolean generates() {
        List<String> tools = Ctx.cfg.list("tools");
        return tools.contains("claude") || tools.contains("codex");
    }

    // A guard that cannot be found refuses the call: a cd out of the repository must not switch the guard off.
    static String hookCommand(String event, String tool) {
        String missing = event.equals("pre-tool-use")
                ? "echo \"Refused by project guardrail: the guard (.agent/bin/sdlc) was not found. Start the agent inside the repository.\" >&2; exit 2"
                : "exit 0";
        return "d=$(git -C \"${CLAUDE_PROJECT_DIR:-.}\" rev-parse --show-toplevel 2>/dev/null); "
                + "if [ -f \"$d/.agent/bin/sdlc\" ]; then sh \"$d/.agent/bin/sdlc\" hook " + event + " --for " + tool + "; else " + missing + "; fi";
    }

    static Map<String, Object> hooks(String tool) {
        Map<String, Object> hooks = new LinkedHashMap<>();
        for (String e : EVENTS) {
            String[] p = e.split(":");
            Map<String, Object> entry = new LinkedHashMap<>();
            if (p[0].endsWith("ToolUse")) entry.put("matcher", p[0].equals("PostToolUse") ? CHANGING_TOOLS : "*");
            entry.put("hooks", List.of(Store.map("type", "command", "command", hookCommand(p[1], tool), "timeout", p[0].equals("Stop") ? 120 : 30)));
            hooks.put(p[0], List.of(entry));
        }
        return hooks;
    }

    static void claude(Plan plan, List<Agent> agents, List<Prompt> prompts, Map<String, Path> skills) throws IOException {
        Path root = Ctx.root;
        Path settings = Links.target(root.resolve(".claude/settings.json")); // read before it is written
        Map<String, Object> s = Files.exists(settings) ? Json.obj(Json.parse(Files.readString(settings))) : new LinkedHashMap<>();
        s.put("hooks", hooks("claude"));
        plan.text(settings, Json.pretty(s) + "\n");
        for (Agent a : agents) {
            StringBuilder fm = new StringBuilder("---\nname: " + a.name() + "\ndescription: " + yamlString(a.description()) + "\n");
            List<String> mapped = claudeTools(a.tools());
            if (mapped != null) fm.append("tools: ").append(String.join(", ", mapped)).append('\n');
            else {
                // An agent a command starts must not load that command as a skill: it would start itself again.
                List<String> deny = new ArrayList<>();
                if (!a.tools().contains("agent")) deny.add("Task");
                if (!self(a, prompts).isEmpty()) deny.add("Skill");
                if (!deny.isEmpty()) fm.append("disallowedTools: ").append(String.join(", ", deny)).append('\n');
            }
            plan.text(root.resolve(".claude/agents/" + a.name() + ".md"), fm + "---\n" + generated() + self(a, prompts) + a.body());
        }
        for (Prompt p : prompts) {
            String body = p.agent().equals(OWN_INSTRUCTIONS) ? "The user typed after the command: $ARGUMENTS\n\n" + p.body()
                    : p.agent().equals("orchestrator")
                    ? "You are the orchestrator for: $ARGUMENTS\nFollow `.claude/agents/orchestrator.md` exactly: read that file yourself now, do not start an orchestrator subagent. Start the other agents it names as subagents (Task tool); never edit code yourself.\n"
                    : (before(p.agent()).isEmpty() ? "Use the `" + p.agent() + "` subagent for: $ARGUMENTS\n"
                    : "Key: $ARGUMENTS\n" + before(p.agent()) + "Going on: use the `" + p.agent() + "` subagent for that key. ")
                    + "Give it " + given(p.agent(), "the key") + ". When it finishes, report its result to the user as it is.\n";
            plan.text(root.resolve(".claude/commands/" + p.name() + ".md"),
                    "---\ndescription: " + yamlString(p.description()) + "\nargument-hint: " + yamlString(p.argumentHint()) + "\n---\n" + generated() + body);
        }
        skills.forEach((rel, from) -> plan.copy(root.resolve(".claude/skills").resolve(rel), from));
        Path claudeMd = root.resolve("CLAUDE.md");
        String import_ = "@AGENTS.md";
        if (Files.isSymbolicLink(claudeMd)) plan.lines().add(linkedClaudeMd(claudeMd));
        else if (!Files.exists(Links.target(claudeMd))) plan.text(claudeMd, "# Claude Code\n\nThe rules for every agent in this repository:\n\n" + import_ + "\n");
        else if (!Files.readString(claudeMd).contains(import_)) plan.text(claudeMd, Files.readString(claudeMd).stripTrailing() + "\n\n" + import_ + "\n");
        plan.lines().add("- Claude Code: .claude/settings.json hooks, .claude/agents, .claude/commands, .claude/skills, CLAUDE.md -> AGENTS.md");
    }

    // A CLAUDE.md that is a link (often to AGENTS.md) is the team's own: it is neither read nor written.
    private static String linkedClaudeMd(Path claudeMd) {
        boolean toAgents;
        try {
            toAgents = claudeMd.toRealPath().equals(Ctx.root.resolve("AGENTS.md").toRealPath());
        } catch (IOException e) {
            toAgents = false;
        }
        return toAgents ? "- CLAUDE.md is a link to AGENTS.md: left as it is"
                : "- CLAUDE.md is a link, not to AGENTS.md of this repository: left as it is. Make sure it brings in AGENTS.md (the line @AGENTS.md).";
    }

    public static List<String> claudeTools(List<String> copilot) {
        Set<String> out = new LinkedHashSet<>();
        for (String t : copilot) {
            switch (t) {
                case "read" -> out.addAll(List.of("Read", "Grep", "Glob"));
                case "search" -> out.addAll(List.of("Grep", "Glob"));
                case "edit" -> out.addAll(List.of("Edit", "Write", "MultiEdit"));
                case "execute" -> out.add("Bash");
                case "todo" -> out.add("TodoWrite");
                case "agent" -> out.add("Task");
                case "web" -> out.addAll(List.of("WebFetch", "WebSearch"));
                default -> {
                    if (t.endsWith("/*")) return null;
                }
            }
        }
        return new ArrayList<>(out);
    }

    static void codex(Plan plan, List<Agent> agents, List<Prompt> prompts, Map<String, Path> skillFiles) {
        Path root = Ctx.root;
        plan.text(root.resolve(".codex/hooks.json"), Json.pretty(Store.map("hooks", hooks("codex"))) + "\n");
        for (Agent a : agents) {
            String toml = "# " + generated().trim() + "\n"
                    + "name = " + tomlString(a.name()) + "\n"
                    + "description = " + tomlString(a.description()) + "\n"
                    + (a.tools().contains("edit") || a.tools().contains("execute") ? "" : "sandbox_mode = \"read-only\"\n")
                    + "developer_instructions = " + tomlString(self(a, prompts) + a.body()) + "\n";
            plan.text(root.resolve(".codex/agents/" + a.name() + ".toml"), toml);
        }
        Path skills = root.resolve(".agents/skills");
        skillFiles.forEach((rel, from) -> plan.copy(skills.resolve(rel), from));
        List<String> commands = new ArrayList<>();
        for (Prompt p : prompts) {
            commands.add("/" + p.name());
            String body = p.agent().equals(OWN_INSTRUCTIONS) ? p.body()
                    : p.agent().equals("orchestrator")
                    ? "You are the orchestrator. Follow the developer_instructions in `.codex/agents/orchestrator.toml` exactly, for the story the user named: read them yourself now, do not start an orchestrator subagent. Start the other agents it names (designer, qe-designer, implementer, reviewer, qa-verifier, ci-fixer) as subagents by name; never edit code yourself.\n"
                    : before(p.agent()) + (before(p.agent()).isEmpty() ? "Start" : "Going on: start") + " the `" + p.agent() + "` agent (`.codex/agents/" + p.agent() + ".toml`) as a subagent with "
                    + given(p.agent(), "the key the user named") + ", then report its result as it is.\n";
            plan.text(skills.resolve(p.name()).resolve("SKILL.md"), "---\nname: " + p.name() + "\ndescription: " + yamlString(p.description()
                    + " Use when the user types /" + p.name() + " " + p.argumentHint() + " or asks for this step.") + "\n---\n" + generated() + body);
        }
        plan.lines().add("- Codex: .codex/hooks.json, .codex/agents/*.toml, .agents/skills (skills and " + String.join(", ", commands) + "); AGENTS.md is read natively");
        plan.lines().add("  Codex asks you once to trust the hooks; check with: codex, then a guarded command (docs/02 step 8)");
    }

    static List<Agent> agents() throws IOException {
        List<Agent> out = new ArrayList<>();
        for (Path f : list(Ctx.root.resolve(".github/agents"), ".agent.md")) {
            String[] fm = frontMatter(Files.readString(f));
            Map<String, String> m = fields(fm[0]);
            out.add(new Agent(name(f, "name", m.getOrDefault("name", sdlc.util.Fs.name(f).replace(".agent.md", ""))),
                    line(f, "description", unquote(m.getOrDefault("description", ""))), listValue(m.getOrDefault("tools", "")), fm[1].strip() + "\n"));
        }
        return out;
    }

    public static List<Prompt> prompts() throws IOException {
        List<Prompt> out = new ArrayList<>();
        for (Path f : list(Ctx.root.resolve(".github/prompts"), ".prompt.md")) {
            String[] fm = frontMatter(Files.readString(f));
            Map<String, String> m = fields(fm[0]);
            out.add(new Prompt(name(f, "name", m.getOrDefault("name", sdlc.util.Fs.name(f).replace(".prompt.md", ""))),
                    line(f, "description", unquote(m.getOrDefault("description", ""))), name(f, "agent", m.getOrDefault("agent", "orchestrator")),
                    line(f, "argument-hint", unquote(m.getOrDefault("argument-hint", ""))), fm[1].strip() + "\n"));
        }
        return out;
    }

    // The files of .github/skills by their place in it, copied as they are (a skill may hold an image). A link there, to a file or a
    // folder, is refused, not followed.
    private static Map<String, Path> skills() throws IOException {
        Map<String, Path> out = new LinkedHashMap<>();
        Path from = Links.none(Ctx.root.resolve(".github/skills"));
        if (!Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS)) return out;
        try (Stream<Path> s = Files.walk(from)) {
            for (Path f : s.toList()) {
                oddName(f);
                Links.none(f);
                if (Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)) out.put(from.relativize(f).toString(), f);
            }
        }
        return out;
    }

    // The agents or prompts of a .github folder: each a file of its own, not a link and not a folder.
    static List<Path> list(Path dir, String suffix) throws IOException {
        Links.none(dir);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return List.of();
        List<Path> out;
        try (Stream<Path> s = Files.list(dir)) {
            out = s.toList();
        }
        for (Path f : out) oddName(f);
        out = out.stream().filter(p -> sdlc.util.Fs.name(p).endsWith(suffix)).sorted().toList();
        for (Path f : out) {
            Links.none(f);
            if (!Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS))
                throw new UsageException(shown(Links.rel(f)) + " is not a file (a folder?): an agent or a prompt is one file. Rename or move it; config apply wrote nothing.");
        }
        return out;
    }

    // The guard and check-pr refuse a name with a line break or a control character; config apply does not turn one into a file of an agent.
    private static void oddName(Path f) {
        String rel = Links.rel(f);
        if (SafeOut.breaksLine(rel))
            throw new UsageException(shown(rel) + " has a line break or a control character in its name (shown as ?). Rename or remove it; config apply wrote nothing.");
    }

    public static String[] frontMatter(String text) {
        if (!text.startsWith("---")) return new String[] {"", text};
        int end = text.indexOf("\n---", 3);
        if (end < 0) return new String[] {"", text};
        int bodyStart = text.indexOf('\n', end + 4);
        return new String[] {text.substring(3, end), bodyStart < 0 ? "" : text.substring(bodyStart + 1)};
    }

    public static Map<String, String> fields(String fm) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : fm.split("\n")) {
            int c = line.indexOf(':');
            if (c > 0 && !line.startsWith(" ")) m.put(line.substring(0, c).trim(), line.substring(c + 1).trim());
        }
        return m;
    }

    public static List<String> listValue(String v) {
        List<String> out = new ArrayList<>();
        String s = v.replace("[", "").replace("]", "");
        for (String p : s.split(",")) if (!unquote(p.trim()).isBlank()) out.add(unquote(p.trim()));
        return out;
    }

    public static String unquote(String s) {
        String t = s.trim();
        if (t.length() >= 2 && (t.startsWith("'") && t.endsWith("'"))) return t.substring(1, t.length() - 1).replace("''", "'");
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) return t.substring(1, t.length() - 1);
        return t;
    }

    static String name(Path file, String field, String value) {
        if (value.length() <= NAME_MAX && NAME.matcher(value).matches()) return value;
        throw refused(file, field, value, "is not a name: use lower-case letters, digits and single hyphens, starting with a letter, at most " + NAME_MAX + " characters");
    }

    static String line(Path file, String field, String value) {
        if (!breaksLine(value)) return value;
        throw refused(file, field, value, "holds a line break or a control character");
    }

    // Some readers of front matter end a line at CR, NEL or U+2028 too, not only at LF.
    static boolean breaksLine(String value) {
        return value.codePoints().anyMatch(c -> c != '\t' && (Character.isISOControl(c) || c == 0x2028 || c == 0x2029));
    }

    private static UsageException refused(Path file, String field, String value, String why) {
        return new UsageException(shown(Links.rel(file)) + ": " + field + " '" + shown(value) + "' " + why
                + ". config apply wrote nothing.");
    }

    // One line for the terminal: a line break or a control character shows as ?, a long value is cut.
    static String shown(String s) {
        String cut = s.length() > 80 ? s.substring(0, 80) + "..." : s;
        return SafeOut.oneLine(cut);
    }

    static String yamlString(String s) {
        return "'" + s.replace("'", "''") + "'";
    }

    // TOML takes the escapes of JSON, but not a DEL as it is.
    static String tomlString(String s) {
        return Json.write(s).replace("\u007f", "\\u007f");
    }

    // A subagent can run the command that starts it, and so start itself again: the agent of a command is told it is that agent.
    private static String self(Agent a, List<Prompt> prompts) {
        List<String> commands = prompts.stream().filter(p -> p.agent().equals(a.name())).map(p -> "/" + p.name()).toList();
        return commands.isEmpty() ? "" : "You are the `" + a.name() + "` agent already: do these steps yourself. Never run " + String.join(" or ", commands)
                + " and never start another `" + a.name() + "` agent.\n";
    }

    // The two agents that draft a page for a person's approval get that person's decisions; any other agent, the reviewer above all, only the key.
    private static String given(String agent, String key) {
        return DRAFTERS.contains(agent) ? key + " and, word for word, every answer and decision the person gave in this chat about this ticket, a \"your call\" too" : "only " + key;
    }

    // The designer stops at once without an approved test design: the command checks it before it starts one.
    private static String before(String agent) {
        return agent.equals("designer") ? "Before you start the designer, run `java .agent/Sdlc.java approval check <KEY> test-design` for the key the user named. Go on only if its answer starts"
                + " with `APPROVED:` or `NOT NEEDED:` (exit 0), or `gates.testDesign` in .agent/sdlc.yml is `optional` or `off`. Else stop and report the check's answer as it is: it names the next step. Do not start the designer.\n" : "";
    }

    private static String generated() {
        return "<!-- generated by `java .agent/Sdlc.java config apply` from .github; edit the source there -->\n";
    }
}
