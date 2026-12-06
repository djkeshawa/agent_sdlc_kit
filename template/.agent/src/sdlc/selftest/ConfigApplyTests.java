package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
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

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-config-apply").toRealPath();
        PrintStream out = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            write(repo, ".agent/sdlc.yml", YML);
            write(repo, AGENT_FILE, agent("helper", "'Helps.'"));
            write(repo, PROMPT_FILE, prompt("notes", "'Notes.'", "helper", "'ID'"));
            Proc.run(repo, "git", "init", "-q", "-b", "develop");
            Ctx.init(repo);
            names(repo);
            values(repo);
            model(repo);
            upgrade(repo);
            applied(repo);
        } finally {
            System.setOut(out);
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
        }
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
        check("config apply: a DEL in an agent's instructions is escaped in its TOML", toml.contains("developer_instructions = \"Help.\\u007f\\n\"") && !toml.contains("\u007f"));
        Files.delete(repo.resolve(".github/agents/" + longest + ".agent.md"));
        write(repo, AGENT_FILE, agent("Helper Agent", "'Helps.'"));
        Ctx.cfg = Config.parse("stack: java-maven\ntools: [copilot]\n");
        check("config apply: with Copilot only, no name becomes a path, and an agent's own name is left as Copilot takes it", refusal(Setup::configApply) == null);
        Ctx.cfg = Config.parse(YML);
        write(repo, AGENT_FILE, agent("helper", "'Helps.'"));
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
        } catch (RuntimeException e) { // a source that is not refused may fail later, at a write: that is a failed check, not a crash of the self tests
            return "failed: " + e;
        }
    }

    private static Map<String, String> tree(Path repo) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.walk(repo)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                String rel = repo.relativize(p).toString().replace('\\', '/');
                if (!rel.startsWith(".git/")) out.put(rel, Files.readString(p));
            }
        }
        return out;
    }

    private static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        sdlc.util.Fs.makeParent(f);
        Files.writeString(f, text);
    }

    private static String read(Path repo, String rel) throws IOException {
        Path f = repo.resolve(rel);
        return Files.isRegularFile(f) ? Files.readString(f) : "";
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
