package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.delete;
import static sdlc.selftest.TestRepo.write;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import sdlc.cli.Setup;
import sdlc.cli.Upgrade;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;

// config apply takes the name of an agent or a prompt only as the kit writes its own: a name becomes a file path and a line of
// front matter. A value it writes into front matter or TOML stays one value on one line. A refused source changes no file.
final class ConfigApplyTests {
    private ConfigApplyTests() {}

    private static final String YML = "stack: java-maven\ntools: [claude, codex]\nagents:\n  helper:\n    model: 'GPT-5 (copilot)'\n";
    private static final String AGENT_FILE = ".github/agents/helper.agent.md";
    private static final String PROMPT_FILE = ".github/prompts/notes.prompt.md";
    private static final String AGENT = "---\nname: %s\ndescription: %s\ntools: ['read']\n---\n%s\n";
    private static final String PROMPT = "---\nname: %s\ndescription: %s\nagent: %s\nargument-hint: %s\n---\nDo it.\n";
    private static final ByteArrayOutputStream PRINTED = new ByteArrayOutputStream();
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', (byte) 0xff, (byte) 0xfe, 0, (byte) 0x80, (byte) 0xc3};
    private static final String LESSONS_FILE = "docs/agent/lessons.md";
    private static final String LESSONS = """
            # Lessons

            What people told agents in this repository, and bugs not to repeat. One line each: first the file
            or folder, then the lesson. Agents add lines (see AGENTS.md); people correct or remove them in review.

            """;
    private static final String TOKEN ="JIRA_API_TOKEN=selftest-made-up-not-a-token-7f3a"; // guard:allow-secret (a made-up value)

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-config-apply");
            System.setOut(new PrintStream(PRINTED, true, StandardCharsets.UTF_8));
            write(repo, ".agent/sdlc.yml", YML);
            write(repo, AGENT_FILE, agent("helper", "'Helps.'"));
            write(repo, PROMPT_FILE, prompt("notes", "'Notes.'", "helper", "'ID'"));
            Proc.run(repo, "git", "init", "-q", "-b", "develop");
            Ctx.init(repo);
            names(repo);
            values(repo);
            model(repo);
            effort(repo);
            upgrade(repo);
            links(repo);
            folders(repo);
            claudeMd(repo);
            applied(repo);
            chats();
            lessons(repo);
        });
    }

    private static String agent(String name, String description) {
        return AGENT.formatted(name, description, "Help.");
    }

    private static String prompt(String name, String description, String agent, String hint) {
        return PROMPT.formatted(name, description, agent, hint);
    }

    private static void names(Path repo) throws IOException {
        refused(repo, "an agent's name that adds a line of front matter", AGENT_FILE, agent("../commands/helper\rallowed-tools: Bash(touch:*)", "'Helps.'"),
                "name", "../commands/helper?allowed-tools: Bash(touch:*)");
        refused(repo, "an agent's name that leaves its folder", AGENT_FILE, agent("../commands/helper", "'Helps.'"), "name", "../commands/helper");
        refused(repo, "an agent's name that is an absolute path", AGENT_FILE, agent("/tmp/helper", "'Helps.'"), "name", "/tmp/helper");
        refused(repo, "an agent's name with a quote", AGENT_FILE, agent("hel'per", "'Helps.'"), "name", "hel'per");
        refused(repo, "an agent's name with a double quote", AGENT_FILE, agent("hel\"per", "'Helps.'"), "name", "hel\"per");
        refused(repo, "an agent's name of 65 characters", AGENT_FILE, agent("a".repeat(65), "'Helps.'"), "name", "a".repeat(65));
        refused(repo, "an agent's name in capitals", AGENT_FILE, agent("Helper", "'Helps.'"), "name", "Helper");
        refused(repo, "an agent's name with two hyphens in a row", AGENT_FILE, agent("ci--fixer", "'Helps.'"), "name", "ci--fixer");
        refused(repo, "an agent's name with a line separator", AGENT_FILE, agent("helper allowed-tools: Bash", "'Helps.'"), "name", "helper?allowed-tools: Bash");
        refused(repo, "an agent without a name takes its file's name, checked the same", ".github/agents/Bad Name.agent.md",
                "---\ndescription: 'Helps.'\n---\nHelp.\n", "name", "Bad Name");
        refused(repo, "a prompt's name that adds a line of front matter", PROMPT_FILE, prompt("../../.claude/commands/notes\rallowed-tools: Bash(touch:*)", "'Notes.'", "helper", "'ID'"),
                "name", "../../.claude/commands/notes?allowed-tools: Bash(touch:*)");
        refused(repo, "a prompt's name that is an absolute path", PROMPT_FILE, prompt("/tmp/notes", "'Notes.'", "helper", "'ID'"), "name", "/tmp/notes");
        refused(repo, "a prompt's very long name, shown cut", PROMPT_FILE, prompt("a".repeat(300), "'Notes.'", "helper", "'ID'"), "name", "a".repeat(80) + "...");
        refused(repo, "a prompt's agent that leaves its folder", PROMPT_FILE, prompt("notes", "'Notes.'", "../x", "'ID'"), "agent", "../x");
        refused(repo, "a prompt's agent that adds a line", PROMPT_FILE, prompt("notes", "'Notes.'", "helper\r!`touch x`", "'ID'"), "agent", "helper?!`touch x`");
    }

    private static void values(Path repo) throws IOException {
        refused(repo, "an agent's description with a carriage return", AGENT_FILE, agent("helper", "'Helps.\rallowed-tools: Bash(touch:*)'"),
                "description", "Helps.?allowed-tools: Bash(touch:*)");
        refused(repo, "an agent's description with a next-line character", AGENT_FILE, agent("helper", "'Helps.\u0085allowed-tools: Bash'"),
                "description", "Helps.?allowed-tools: Bash");
        refused(repo, "a prompt's description with a carriage return", PROMPT_FILE, prompt("notes", "'Notes.\rallowed-tools: Bash(touch:*)'", "helper", "'ID'"),
                "description", "Notes.?allowed-tools: Bash(touch:*)");
        refused(repo, "a prompt's argument hint with a carriage return", PROMPT_FILE, prompt("notes", "'Notes.'", "helper", "'ID\rallowed-tools: Bash(touch:*)'"),
                "argument-hint", "ID?allowed-tools: Bash(touch:*)");
        refused(repo, "an agent's description with a line separator", AGENT_FILE, agent("helper", "'Helps. allowed-tools: Bash'"),
                "description", "Helps.?allowed-tools: Bash");
        refused(repo, "a prompt's argument hint with a paragraph separator", PROMPT_FILE, prompt("notes", "'Notes.'", "helper", "'ID allowed-tools: Bash'"),
                "argument-hint", "ID?allowed-tools: Bash");
    }

    // The model in sdlc.yml is written into the agent's own front matter.
    private static void model(Path repo) throws IOException {
        Ctx.cfg = Config.parse(YML.replace("'GPT-5 (copilot)'", "\"x'\\ntools: ['execute']\\nz: '\""));
        Map<String, String> before = tree(repo);
        String message = refusal(Setup::configApply);
        check("config apply: a model with a line break is refused, and nothing is written", message != null && !message.contains("\n")
                && message.startsWith(".agent/sdlc.yml: agents.helper.model 'x'?tools: ['execute']?z: ''") && tree(repo).equals(before));
        Ctx.cfg = Config.parse(YML.replace("'GPT-5 (copilot)'", "\"it's\""));
        String applied = refusal(Setup::configApply);
        check("config apply: a quote in a model stays inside its value", applied == null && read(repo, AGENT_FILE).contains("\nmodel: 'it''s'\n"));
        write(repo, AGENT_FILE, agent("helper", "'Helps.'"));
        Ctx.cfg = Config.parse(YML);
    }

    // The effort in sdlc.yml goes into the generated agents of Claude Code and Codex, each with its own key, and not into Copilot's file.
    private static void effort(Path repo) throws IOException {
        for (String effort : List.of("low", "medium", "high", "xhigh", "max", "")) {
            Ctx.cfg = Config.parse(YML + "    effort: \"" + effort + "\"\n");
            String applied = refusal(Setup::configApply), md = read(repo, ".claude/agents/helper.md"), toml = read(repo, ".codex/agents/helper.toml");
            check("config apply: the effort " + (effort.isEmpty() ? "'' leaves the program its own" : effort + " goes to Claude Code and Codex, not to Copilot"), applied == null
                    && md.contains("\neffort: " + effort + "\n") != effort.isEmpty() && toml.contains("\nmodel_reasoning_effort = \"" + effort + "\"\n") != effort.isEmpty()
                    && md.contains("effort") != effort.isEmpty() && toml.contains("effort") != effort.isEmpty() && !read(repo, AGENT_FILE).contains("effort")
                    && Ctx.cfg.problems().stream().noneMatch(p -> p.startsWith("agents.")));
        }
        Map<String, String> before = tree(repo);
        for (String wrong : List.of("lowest", "Low", "low\\ntools: Bash")) {
            Ctx.cfg = Config.parse(YML + "    effort: \"" + wrong + "\"\n");
            String shown = wrong.replace("\\n", "?"), message = refusal(Setup::configApply), problem = "agents.helper.effort must be low, medium, high, xhigh or max, or empty for the program's own";
            check("config check names the wrong effort " + shown + ", and config apply writes nothing", Ctx.cfg.problems().contains(problem)
                    && message != null && message.equals(problem + ". It stands in .agent/sdlc.yml or .agent/org.yml. config apply wrote nothing.") && tree(repo).equals(before));
        }
        String gone = "    model: 'GPT-6 (copilot)'\n  gone:\n    effort: huge\n", yml = YML.replace("    model: 'GPT-5 (copilot)'\n", gone);
        for (String tools : List.of("[copilot]", "[claude, codex]")) {
            Ctx.cfg = Config.parse(yml.replace("[claude, codex]", tools));
            String message = refusal(Setup::configApply);
            check("config apply: with tools " + tools + " a wrong effort of an agent that has no file is refused before the first write", message != null
                    && message.startsWith("agents.gone.effort must be ") && tree(repo).equals(before) && Ctx.cfg.problems().stream().anyMatch(p -> p.startsWith("agents.gone.effort ")));
        }
        write(repo, AGENT_FILE, agent("other-name", "'Helps.'"));
        Ctx.cfg = Config.parse(YML + "    effort: high\n  other-name:\n    effort: max\n");
        String applied = refusal(Setup::configApply);
        check("config apply: model and effort are both read under the agent's file name, not its name", applied == null && read(repo, AGENT_FILE).contains("\nmodel: 'GPT-5 (copilot)'\n")
                && read(repo, ".claude/agents/other-name.md").contains("\neffort: high\n") && read(repo, ".codex/agents/other-name.toml").contains("\nmodel_reasoning_effort = \"high\"\n"));
        Files.delete(repo.resolve(".claude/agents/other-name.md"));
        Files.delete(repo.resolve(".codex/agents/other-name.toml"));
        write(repo, AGENT_FILE, agent("helper", "'Helps.'"));
        Ctx.cfg = Config.parse(YML);
    }

    // upgrade writes the model into the kit's agents too: it checks every file before it writes the first.
    private static void upgrade(Path repo) throws IOException {
        Path kit = Files.createTempDirectory("sdlc-config-apply-kit").toRealPath();
        try {
            write(kit, ".agent/Sdlc.java", "class Sdlc {}\n");
            write(kit, ".agent/org.yml", "gates:\n  lld: required\n");
            write(kit, AGENT_FILE, agent("helper", "'Helps.'"));
            Ctx.cfg = Config.parse(YML.replace("'GPT-5 (copilot)'", "\"x\\ntools: ['execute']\""));
            Map<String, String> before = tree(repo);
            String message = refusal(() -> Upgrade.run(kit.toString(), "r1", false));
            check("upgrade: a model with a line break is refused before the first kit file is written", message != null
                    && message.startsWith(".agent/sdlc.yml: agents.helper.model 'x?tools: ['execute']'") && tree(repo).equals(before));
        } finally {
            Ctx.cfg = Config.parse(YML);
            delete(kit);
        }
    }

    // A source read through a link could bring .agent/local.env or a file from outside into a copy that is committed; a copy
    // written through a link lands outside the repository, or over the file the link leads to.
    private static void links(Path repo) throws IOException {
        Path outside = Files.createTempDirectory("sdlc-config-apply-outside").toRealPath();
        try {
            write(repo, ".agent/local.env", TOKEN + "\n");
            write(repo, ".github/skills/demo/SKILL.md", "---\nname: demo\n---\nDemo.\n");
            write(repo, ".github/skills/demo/refs/more.md", "More.\n");
            write(repo, ".github/skills/demo/refs/deeper/most.md", "Most.\n");
            write(outside, "outside.txt", "outside, " + TOKEN + "\n");
            write(outside, "agent.md", agent("other", "'Other.'"));
            write(outside, "mcp.json", "{\"_generatedBy\": \"outside\"}\n");
            write(outside, "skills/far/SKILL.md", "---\nname: far\n---\nFar.\n");
            write(outside, "agents/other.agent.md", agent("other", "'Other.'"));
            write(outside, "prompts/other.prompt.md", prompt("other", "'Other.'", "helper", "'ID'"));
            Path empty = Files.createDirectories(outside.resolve("empty"));
            boolean made = linked(repo, outside, "a skill's file that is a link to .agent/local.env", ".github/skills/x/SKILL.md", Path.of("../../../.agent/local.env"),
                    ".github/skills/x/SKILL.md", Setup::configApply);
            if (!made) return; // no links can be made here (Windows without the right to make them)
            linked(repo, outside, "a skill's file that is a link out of the repository", ".github/skills/x/SKILL.md", outside.resolve("outside.txt"),
                    ".github/skills/x/SKILL.md", Setup::configApply);
            linked(repo, outside, "a skill's folder that is a link out of the repository", ".github/skills/demo/refs/away", outside.resolve("skills/far"),
                    ".github/skills/demo/refs/away", Setup::configApply);
            linked(repo, outside, "a folder of skills that is a link", ".github/skills", outside.resolve("skills"), ".github/skills", Setup::configApply);
            linked(repo, outside, "a folder of agents that is a link", ".github/agents", outside.resolve("agents"), ".github/agents", Setup::configApply);
            linked(repo, outside, "an agent that is a link", ".github/agents/other.agent.md", outside.resolve("agent.md"), ".github/agents/other.agent.md", Setup::configApply);
            linked(repo, outside, "a folder of prompts that is a link", ".github/prompts", outside.resolve("prompts"), ".github/prompts", Setup::configApply);
            linked(repo, outside, "a prompt that is a link to .agent/local.env", ".github/prompts/other.prompt.md", Path.of("../../.agent/local.env"),
                    ".github/prompts/other.prompt.md", Setup::configApply);
            linked(repo, outside, "a .claude that is a link out of the repository", ".claude", empty, ".claude", Setup::configApply);
            linked(repo, outside, "a copy of an agent that is a link to a file", ".claude/agents/helper.md", outside.resolve("outside.txt"), ".claude/agents/helper.md",
                    Setup::configApply);
            linked(repo, outside, "a .codex that is a link out of the repository", ".codex", empty, ".codex", Setup::configApply);
            linked(repo, outside, "a folder of Codex skills that is a link", ".agents/skills", empty, ".agents/skills", Setup::configApply);
            linked(repo, outside, "a .claude/settings.json that is a link", ".claude/settings.json", outside.resolve("outside.txt"), ".claude/settings.json",
                    Setup::configApply);
            linked(repo, outside, "a .vscode/mcp.json that is a link", ".vscode/mcp.json", outside.resolve("mcp.json"), ".vscode/mcp.json", Setup::configApply);
            Path kit = Files.createTempDirectory("sdlc-config-apply-kit").toRealPath();
            try {
                write(kit, ".agent/Sdlc.java", "class Sdlc {}\n");
                write(kit, AGENT_FILE, agent("helper", "'Helps.'"));
                linked(repo, outside, "upgrade, a folder of agents that is a link", ".github/agents", empty, ".github/agents", () -> Upgrade.run(kit.toString(), "r1", false));
                linked(repo, outside, "upgrade, a .agent/kit.version that is a link", ".agent/kit.version", outside.resolve("outside.txt"), ".agent/kit.version",
                        () -> Upgrade.run(kit.toString(), "r1", false));
            } finally {
                delete(kit);
            }
            linked(repo, outside, "setup, a .gitignore that is a link", ".gitignore", outside.resolve("outside.txt"), ".gitignore", () -> Setup.setup(() -> 0));
            linked(repo, outside, "setup, a git hook that is a link", ".githooks/extra", outside.resolve("outside.txt"), ".githooks/extra", () -> Setup.setup(() -> 0));
            linked(repo, outside, "setup, a .agent/local.env.example that is a link", ".agent/local.env.example", outside.resolve("outside.txt"), ".agent/local.env.example",
                    () -> Setup.setup(() -> 0));
        } finally {
            delete(outside);
        }
    }

    // Where the kit writes a file there is a file or nothing, and where it writes into a folder there is a folder or nothing.
    private static void folders(Path repo) throws IOException {
        folder(repo, ".github/agents/x.agent.md");
        folder(repo, ".github/prompts/x.prompt.md");
        blocked(repo, "a folder where a command is written", ".claude/commands/notes.md", false, Setup::configApply, " is not a file");
        blocked(repo, "a folder where .vscode/mcp.json is written", ".vscode/mcp.json", false, Setup::configApply, " is not a file");
        blocked(repo, "a folder where .claude/settings.json is read and written", ".claude/settings.json", false, Setup::configApply, " is not a file");
        blocked(repo, "a folder where a skill's file is copied", ".agents/skills/demo/SKILL.md", false, Setup::configApply, " is not a file");
        blocked(repo, "a file where the folder .codex is written into", ".codex", true, Setup::configApply, " is not a folder");
        Path kit = Files.createTempDirectory("sdlc-config-apply-kit").toRealPath();
        try {
            write(kit, ".agent/Sdlc.java", "class Sdlc {}\n");
            write(kit, AGENT_FILE, agent("helper", "'Helps.'"));
            blocked(repo, "upgrade, a folder where an agent is written", AGENT_FILE, false, () -> Upgrade.run(kit.toString(), "r1", false), " is not a file");
        } finally {
            delete(kit);
        }
        blocked(repo, "setup, a folder where .gitattributes is written", ".gitattributes", false, () -> Setup.setup(() -> 0), " is not a file");
        Files.write(repo.resolve(".github/skills/demo/logo.png"), PNG);
        String applied = refusal(Setup::configApply);
        boolean copied = true;
        for (String rel : List.of("demo/SKILL.md", "demo/refs/more.md", "demo/refs/deeper/most.md", "demo/logo.png"))
            for (String to : List.of(".claude/skills/", ".agents/skills/"))
                copied &= Files.isRegularFile(repo.resolve(to + rel)) && Files.mismatch(repo.resolve(to + rel), repo.resolve(".github/skills/" + rel)) == -1;
        check("config apply: a skill of plain folders and files, an image among them, is copied byte for byte", applied == null && copied);
    }

    // The thing in the way (a folder, or a file where a folder belongs) is refused in one line that names it, and nothing is written.
    private static void blocked(Path repo, String what, String rel, boolean asFile, Run run, String why) throws IOException {
        Path at = repo.resolve(rel);
        Path aside = at.resolveSibling(sdlc.util.Fs.name(at) + ".aside");
        boolean moved = Files.exists(at, LinkOption.NOFOLLOW_LINKS);
        if (moved) Files.move(at, aside);
        try {
            if (asFile) write(repo, rel, "in the way\n");
            else Files.createDirectories(at);
            Map<String, String> before = tree(repo);
            String message = refusal(run);
            check("config apply: " + what + " is refused in one line, and nothing is written", message != null && !message.contains("\n")
                    && message.startsWith(rel + why) && tree(repo).equals(before));
        } finally {
            if (asFile) Files.deleteIfExists(at);
            else delete(at);
            if (moved) Files.move(aside, at);
        }
    }

    // A CLAUDE.md that is a link is the team's own, most often to AGENTS.md: config apply leaves it as it is and goes on.
    private static void claudeMd(Path repo) throws IOException {
        Path claude = repo.resolve("CLAUDE.md");
        Path outside = Files.createTempDirectory("sdlc-config-apply-claude").toRealPath();
        write(repo, "AGENTS.md", "# rules\n");
        Files.deleteIfExists(claude);
        if (Files.isDirectory(repo.resolve(".claude"))) delete(repo.resolve(".claude"));
        try {
            try {
                Files.createSymbolicLink(claude, Path.of("AGENTS.md"));
            } catch (IOException | UnsupportedOperationException e) {
                return; // no links can be made here (Windows without the right to make them)
            }
            PRINTED.reset();
            String message = refusal(Setup::configApply);
            check("config apply: a CLAUDE.md that is a link to AGENTS.md is left as it is, and the rest is generated", message == null
                    && Files.isSymbolicLink(claude) && Files.readSymbolicLink(claude).toString().equals("AGENTS.md") && read(repo, "AGENTS.md").equals("# rules\n")
                    && Files.isRegularFile(repo.resolve(".claude/agents/helper.md")) && Files.isRegularFile(repo.resolve(".codex/agents/helper.toml"))
                    && PRINTED.toString(StandardCharsets.UTF_8).replace("\r\n", "\n").contains("- CLAUDE.md is a link to AGENTS.md: left as it is\n"));
            Map<String, String> before = tree(repo);
            check("config apply: a second run with CLAUDE.md a link changes nothing", refusal(Setup::configApply) == null && tree(repo).equals(before)
                    && Files.isSymbolicLink(claude));
            Files.delete(claude);
            write(outside, "rules.md", "# outside\n");
            Files.createSymbolicLink(claude, outside.resolve("rules.md"));
            Map<String, String> outsideBefore = tree(outside);
            PRINTED.reset();
            String other = refusal(Setup::configApply);
            check("config apply: a CLAUDE.md that is a link out of the repository is left as it is, with a line to make it bring in AGENTS.md", other == null
                    && tree(outside).equals(outsideBefore) && Files.isSymbolicLink(claude) && PRINTED.toString(StandardCharsets.UTF_8)
                            .contains("- CLAUDE.md is a link, not to AGENTS.md of this repository: left as it is. Make sure it brings in AGENTS.md"));
        } finally {
            Files.deleteIfExists(claude);
            delete(outside);
        }
    }

    // One line that names the link, and no file changes, in the repository or where the link leads; no file the run wrote holds the token.
    private static boolean linked(Path repo, Path outside, String what, String rel, Path target, String named, Run run) throws IOException {
        Path at = repo.resolve(rel);
        Path aside = at.resolveSibling(sdlc.util.Fs.name(at) + ".aside");
        boolean moved = Files.exists(at, LinkOption.NOFOLLOW_LINKS);
        if (moved) Files.move(at, aside);
        try {
            sdlc.util.Fs.makeParent(at);
            try {
                Files.createSymbolicLink(at, target);
            } catch (IOException | UnsupportedOperationException e) {
                return false;
            }
            Map<String, String> before = tree(repo), beforeOutside = tree(outside);
            String message = refusal(run);
            Map<String, String> after = tree(repo);
            boolean token = after.entrySet().stream().anyMatch(e -> !e.getKey().equals(".agent/local.env") && e.getValue().contains(TOKEN));
            check("links: " + what + " is refused, and nothing is written", message != null && !message.contains("\n") && message.startsWith(named + " is a link: ")
                    && after.equals(before) && tree(outside).equals(beforeOutside) && !token);
            return true;
        } finally {
            Files.deleteIfExists(at);
            if (moved) Files.move(aside, at);
        }
    }

    private static void folder(Path repo, String rel) throws IOException {
        Files.createDirectories(repo.resolve(rel));
        Map<String, String> before = tree(repo);
        String message = refusal(Setup::configApply);
        check("config apply: a folder named as an agent or a prompt (" + rel + ") is refused in one line, and nothing is written",
                message != null && message.startsWith(rel + " is not a file") && !message.contains("\n") && tree(repo).equals(before));
        Files.delete(repo.resolve(rel));
    }

    private static void applied(Path repo) throws IOException {
        String longest = "a" + "-b".repeat(31) + "c";
        write(repo, AGENT_FILE, AGENT.formatted("helper", "it's \"fine\"", "Help.\u007f"));
        write(repo, ".github/agents/" + longest + ".agent.md", agent(longest, "'Long.'"));
        write(repo, PROMPT_FILE, prompt("notes", "'Notes.'", "helper", "it's"));
        String message = refusal(Setup::configApply);
        check("config apply: a name of 64 lower-case letters, digits and single hyphens applies", message == null && longest.length() == 64
                && Files.isRegularFile(repo.resolve(".claude/agents/" + longest + ".md")) && Files.isRegularFile(repo.resolve(".codex/agents/" + longest + ".toml")));
        check("config apply: a quote in a description stays inside its value", read(repo, ".claude/agents/helper.md").contains("\ndescription: 'it''s \"fine\"'\n")
                && read(repo, ".claude/commands/notes.md").contains("\nargument-hint: 'it''s'\n"));
        boolean keys = true;
        for (String rel : List.of(".claude/agents/helper.md", ".claude/agents/" + longest + ".md", ".claude/commands/notes.md", ".agents/skills/notes/SKILL.md")) {
            String text = read(repo, rel);
            int end = text.indexOf("\n---\n", 3);
            if (!text.startsWith("---\n") || end < 0) {
                keys = false;
                continue;
            }
            for (String line : text.substring(4, end).split("[\r\n\u0085  ]", -1))
                keys &= line.matches("(name|description|tools|argument-hint): .*");
        }
        check("config apply: each generated front matter holds only the lines it means", keys);
        String toml = read(repo, ".codex/agents/helper.toml");
        check("config apply: a DEL in an agent's instructions is escaped in its TOML", toml.contains("developer_instructions = \"") && toml.contains("Help.\\u007f\\n\"\n") && !toml.contains("\u007f"));
        Files.delete(repo.resolve(".github/agents/" + longest + ".agent.md"));
        write(repo, AGENT_FILE, agent("Helper Agent", "'Helps.'"));
        Ctx.cfg = Config.parse("stack: java-maven\ntools: [copilot]\n");
        check("config apply: with Copilot only, no name becomes a path, and an agent's own name is left as Copilot takes it", refusal(Setup::configApply) == null);
        Ctx.cfg = Config.parse(YML);
        write(repo, AGENT_FILE, agent("helper", "'Helps.'"));
    }

    // setup and doctor tell where to type /analyse: in the chat of each tool that sdlc.yml names, not always Copilot Chat.
    private static void chats() {
        Ctx.cfg = Config.parse("stack: java-maven\ntools: [claude]\n");
        check("setup and doctor: with tools [claude], /analyse is typed in Claude Code", Setup.chats().equals("Claude Code"));
        Ctx.cfg = Config.parse("stack: java-maven\ntools: [copilot, claude, codex]\n");
        check("setup and doctor: with three tools, each chat is named", Setup.chats().equals("Copilot Chat or Claude Code or Codex"));
        Ctx.cfg = Config.parse("stack: java-maven\n");
        check("setup and doctor: with no tools line, the default [copilot] names Copilot Chat", Setup.chats().equals("Copilot Chat"));
        Ctx.cfg = Config.parse(YML);
    }

    // docs/agent/lessons.md holds the team's own lines: setup and upgrade create it where it is missing, and no command of the kit
    // writes over it, deletes it, or writes through a link to make it.
    private static void lessons(Path repo) throws IOException {
        Path lessons = repo.resolve(LESSONS_FILE);
        Files.createDirectories(repo.resolve(".githooks"));
        write(repo, ".agent/local.env.example", "JIRA_TOKEN=\n");
        Path kit = Files.createTempDirectory("sdlc-config-apply-kit").toRealPath();
        Path outside = Files.createTempDirectory("sdlc-config-apply-lessons").toRealPath();
        try {
            write(kit, ".agent/Sdlc.java", "class Sdlc {}\n");
            write(kit, AGENT_FILE, agent("helper", "'Helps.'"));
            Files.deleteIfExists(lessons);
            PRINTED.reset();
            String setup = refusal(() -> Setup.setup(() -> 0));
            check("lessons: setup creates docs/agent/lessons.md where it is missing, with the lines that say what it is", setup == null
                    && read(repo, LESSONS_FILE).equals(LESSONS) && PRINTED.toString(StandardCharsets.UTF_8).contains("- created " + LESSONS_FILE));
            byte[] team = (LESSONS + "- src/main/java/com/acme/orders: money is a BigDecimal, never a double\r\n").getBytes(StandardCharsets.UTF_8);
            Files.write(lessons, team);
            boolean same = true;
            for (Run run : List.<Run>of(() -> Setup.setup(() -> 0), Setup::configApply, () -> Upgrade.run(kit.toString(), "r1", true),
                    () -> Upgrade.run(kit.toString(), "r1", false))) {
                String message = refusal(run);
                same &= message == null && Arrays.equals(Files.readAllBytes(lessons), team);
            }
            check("lessons: setup, config apply, upgrade --check and upgrade leave a team's docs/agent/lessons.md byte for byte as it was", same);
            Files.delete(lessons);
            refusal(Setup::configApply);
            String checked = refusal(() -> Upgrade.run(kit.toString(), "r1", true));
            check("lessons: config apply and upgrade --check do not create docs/agent/lessons.md", checked == null && !Files.exists(lessons, LinkOption.NOFOLLOW_LINKS));
            PRINTED.reset();
            String upgraded = refusal(() -> Upgrade.run(kit.toString(), "r1", false));
            check("lessons: upgrade creates docs/agent/lessons.md where it is missing, in a repository set up before the file was in the kit", upgraded == null
                    && read(repo, LESSONS_FILE).equals(LESSONS) && PRINTED.toString(StandardCharsets.UTF_8).contains("added    " + LESSONS_FILE));
            Files.delete(lessons);
            Path folder = repo.resolve("docs/agent");
            Files.delete(folder);
            Path empty = Files.createDirectories(outside.resolve("empty"));
            boolean links = true;
            try {
                Files.createSymbolicLink(folder, empty);
            } catch (IOException | UnsupportedOperationException e) {
                links = false; // no links can be made here (Windows without the right to make them)
            }
            if (links) {
                skippedWay(repo, outside, kit, "a docs/agent that is a link out of the repository", "docs/agent", "docs/agent is a link");
                Files.delete(folder);
            }
            Files.delete(repo.resolve("docs"));
            write(repo, "docs", "a file of the team\n");
            skippedWay(repo, outside, kit, "a docs that is a file", "docs", "docs is not a folder");
            Files.delete(repo.resolve("docs"));
            Files.createDirectories(folder);
            if (!links) return;
            write(outside, "lessons.md", "# shared lessons\n");
            Files.createSymbolicLink(lessons, outside.resolve("lessons.md"));
            boolean kept = true;
            for (Run run : List.<Run>of(() -> Setup.setup(() -> 0), () -> Upgrade.run(kit.toString(), "r1", false)))
                kept &= refusal(run) == null && Files.isSymbolicLink(lessons) && Files.readString(outside.resolve("lessons.md")).equals("# shared lessons\n");
            check("lessons: a docs/agent/lessons.md that is a link is the team's: setup and upgrade leave it and what it leads to as they are", kept);
            Files.delete(lessons);
        } finally {
            delete(kit);
            delete(outside);
        }
    }

    // The lessons file is optional: where the way to it is not plain folders, setup and upgrade skip it with one line, write nothing
    // through the way, and finish (setup to its next steps, upgrade to its kit.version).
    private static void skippedWay(Path repo, Path outside, Path kit, String what, String rel, String said) throws IOException {
        Path way = repo.resolve(rel);
        boolean link = Files.isSymbolicLink(way);
        String text = link ? "" : Files.readString(way);
        Map<String, String> beforeOutside = tree(outside);
        String line = "- " + LESSONS_FILE + " skipped: " + said;
        PRINTED.reset();
        String setup = refusal(() -> Setup.setup(() -> 0));
        String printed = PRINTED.toString(StandardCharsets.UTF_8);
        boolean kept = link ? Files.isSymbolicLink(way) : Files.readString(way).equals(text);
        check("lessons: setup with " + what + " skips docs/agent/lessons.md with one line, writes nothing through it, and finishes", setup == null
                && printed.contains(line) && printed.contains("Next:") && kept && tree(outside).equals(beforeOutside));
        Files.deleteIfExists(repo.resolve(".agent/kit.version"));
        PRINTED.reset();
        String upgrade = refusal(() -> Upgrade.run(kit.toString(), "r1", false));
        printed = PRINTED.toString(StandardCharsets.UTF_8);
        kept = link ? Files.isSymbolicLink(way) : Files.readString(way).equals(text);
        check("lessons: upgrade with " + what + " skips docs/agent/lessons.md with one line, writes nothing through it, and pins the version", upgrade == null
                && printed.contains(line) && Files.isRegularFile(repo.resolve(".agent/kit.version")) && kept && tree(outside).equals(beforeOutside));
    }

    // The source is refused with one line that names the file, the field and the value, and no file of the repository changes.
    private static void refused(Path repo, String what, String rel, String text, String field, String shown) throws IOException {
        Path f = repo.resolve(rel);
        String saved = Files.exists(f) ? Files.readString(f) : null;
        write(repo, rel, text);
        Map<String, String> before = tree(repo);
        String message = refusal(Setup::configApply);
        boolean same = tree(repo).equals(before);
        if (saved == null) Files.delete(f);
        else write(repo, rel, saved);
        check("config apply: " + what + " is refused, and nothing is written", message != null && !message.contains("\n")
                && message.startsWith(rel + ": " + field + " '" + shown + "' ") && same);
    }

    private interface Run {
        int run() throws IOException;
    }

    private static String refusal(Run r) throws IOException {
        try {
            r.run();
            return null;
        } catch (UsageException e) {
            return e.getMessage();
        } catch (RuntimeException | IOException e) { // a source that is not refused may fail later, at a write: that is a failed check, not a crash of the self tests
            return "failed: " + e;
        }
    }

    private static Map<String, String> tree(Path repo) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.walk(repo)) {
            for (Path p : s.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).toList()) {
                String rel = repo.relativize(p).toString().replace('\\', '/');
                if (!rel.startsWith(".git/")) out.put(rel, new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1)); // every byte, an image too
            }
        }
        return out;
    }

    private static String read(Path repo, String rel) throws IOException {
        Path f = repo.resolve(rel);
        return Files.isRegularFile(f) ? Files.readString(f) : "";
    }
}
