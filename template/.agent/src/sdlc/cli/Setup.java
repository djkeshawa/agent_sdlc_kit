package sdlc.cli;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.util.Http;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.workflow.IssueTracker;
import sdlc.workflow.Wiki;

public final class Setup {
    private Setup() {}

    static final String LESSONS = "docs/agent/lessons.md";
    // without the workflow nobody asks an agent to write down bugs, and the lines come with the start of a session
    static final String LESSONS_ALONE = """
            # Lessons

            What people told agents in this repository. One line each: first the file or folder, then the
            lesson. Agents add lines (see AGENTS.md) and are shown them when a session starts; people correct
            or remove them in review.

            """;
    static final String LESSONS_TEXT = """
            # Lessons

            What people told agents in this repository, and bugs not to repeat. One line each: first the file
            or folder, then the lesson. Agents add lines (see AGENTS.md); people correct or remove them in review.

            """;

    public static int setup(java.util.function.IntSupplier selfTest) throws IOException {
        System.out.println("Setting up the agent SDLC kit in " + Ctx.root);
        if (!Proc.run(Ctx.root, "git", "rev-parse", "--git-dir").ok()) throw new UsageException(Ctx.root + " is not a git repository");
        // setup writes these and makes the hooks runnable: not through a link
        for (String f : List.of(".gitignore", ".gitattributes", ".agent/local.env", ".agent/local.env.example", ".agent/bin/sdlc")) Links.target(Ctx.root.resolve(f));
        Path hooks = Ctx.root.resolve(".githooks");
        Links.none(hooks);
        if (Files.isDirectory(hooks)) for (Path h : sdlc.util.Fs.children(hooks)) Links.none(h);
        HooksPath.take().forEach(System.out::println);
        addLines(Ctx.root.resolve(".gitignore"), List.of("# agent SDLC kit (local only)", ".sdlc/", ".agent/local.env", ".agent/.build/"));
        addLines(Ctx.root.resolve(".gitattributes"), List.of("# agent SDLC kit: shell scripts keep LF, Windows scripts CRLF", ".githooks/* text eol=lf", ".agent/bin/sdlc text eol=lf", "*.cmd text eol=crlf"));
        System.out.println("- .gitignore / .gitattributes updated");
        Path env = Ctx.root.resolve(".agent/local.env");
        if (!Files.exists(env)) {
            Files.copy(Ctx.root.resolve(".agent/local.env.example"), env);
            System.out.println("- created .agent/local.env from the example: fill in your tokens");
        }
        ownerOnly(env);
        if (!Ctx.WINDOWS) {
            for (Path h : sdlc.util.Fs.children(hooks)) h.toFile().setExecutable(true);
            Ctx.root.resolve(".agent/bin/sdlc").toFile().setExecutable(true);
        }
        Files.createDirectories(Ctx.work());
        configApply();
        if (CommitRecord.on()) System.out.println("- audit record: the message of each commit a coding agent makes gets Audit- lines (agent and model, counts of commands and guard refusals, "
                + "verify, rules; no prompts, commands or file contents). Off: audit.commitRecord: off in .agent/sdlc.yml");
        if (lessons()) System.out.println("- created " + LESSONS + ": agents add the team's rules and bug lessons to it (AGENTS.md); commit it");
        List<String> problems = Ctx.cfg.problems();
        if (!problems.isEmpty()) {
            System.out.println("\nFix these in .agent/sdlc.yml:");
            problems.forEach(p -> System.out.println("  - " + p));
        }
        System.out.println();
        int self = selfTest.getAsInt();
        System.out.println("""

                Next:
                  1. Set your tokens in .agent/local.env. Keep this file out of Git.
                  2. On first installation, configure .agent/sdlc.yml, then run java .agent/Sdlc.java config apply
                  3. Run java .agent/Sdlc.java doctor and test the hooks in each agent you use (setup guide, step 8).

                First installation only:
                """ + (Ctx.cfg.workflow() ? """
                  4. Review and merge the kit on its own branch. A missing project profile is expected until the next step.
                  5. From the updated base, create a separate branch and run /analyse in %s.
                  6. Review and merge the profile before starting /feature. Run doctor again.\
                """.formatted(chats())
                : "  4. Review and merge the kit on its own branch. The workflow is off, so nothing else is needed."));
        return self;
    }

    // Where a person types /analyse: the chat of each tool that `tools:` in sdlc.yml names.
    public static String chats() {
        List<String> names = new ArrayList<>();
        for (String t : Ctx.cfg.list("tools")) {
            String name = switch (t) {
                case "copilot" -> "Copilot Chat";
                case "claude" -> "Claude Code";
                case "codex" -> "Codex";
                default -> "";
            };
            if (!name.isEmpty() && !names.contains(name)) names.add(name);
        }
        return names.isEmpty() ? "your coding agent" : String.join(" or ", names);
    }

    // The team's lessons are its own lines: setup and upgrade create the file where nothing is, and never write over what is there.
    // The file is optional: a way to it that is not plain folders, or a failed write, skips it with a line and the command goes on.
    static boolean lessons() {
        Path file = Ctx.root.resolve(LESSONS);
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return false;
        Path at = Ctx.root;
        for (String part : List.of("docs", "agent")) {
            at = at.resolve(part);
            if (Files.isSymbolicLink(at)) return skipped(Ctx.rel(at) + " is a link, and the kit writes no file through a link");
            if (Files.exists(at, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) return skipped(Ctx.rel(at) + " is not a folder");
        }
        try {
            sdlc.util.Fs.makeParent(file);
            Files.writeString(file, Ctx.cfg.workflow() ? LESSONS_TEXT : LESSONS_ALONE, StandardOpenOption.CREATE_NEW);
            return true;
        } catch (FileAlreadyExistsException e) {
            return false;
        } catch (IOException e) {
            return skipped("it could not be written (" + e + ")");
        }
    }

    private static boolean skipped(String why) {
        System.out.println("- " + LESSONS + " skipped: " + why + ". Make it yourself if you want it (docs/02-setup.md, step 7)");
        return false;
    }

    static void addLines(Path file, List<String> lines) throws IOException {
        List<String> have = Files.exists(file) ? Files.readAllLines(file) : new ArrayList<>();
        StringBuilder add = new StringBuilder();
        for (String l : lines) if (!have.contains(l)) add.append(l).append('\n');
        if (add.length() == 0) return;
        String prefix = Files.exists(file) && Files.size(file) > 0 && !Files.readString(file).endsWith("\n") ? "\n" : "";
        Files.writeString(file, (Files.exists(file) ? Files.readString(file) : "") + prefix + add);
    }

    public static int configCheck() {
        List<String> problems = Ctx.cfg.problems();
        System.out.println("Stack: " + Ctx.cfg.stack() + "   verify: " + Ctx.cfg.verifyCommand());
        if (Files.exists(Ctx.root.resolve(".agent/org.yml"))) System.out.println("Layers: built-in defaults < stack preset < .agent/org.yml < .agent/sdlc.yml");
        Path kit = Ctx.root.resolve(".agent/kit.version");
        if (Files.exists(kit)) System.out.println("Kit: " + sdlc.core.Store.read(kit).getOrDefault("version", "?") + " (sdlc upgrade)");
        System.out.println("Jira: " + Ctx.cfg.str("jira.url") + " " + Ctx.cfg.projectKeys() + " (" + (Ctx.cfg.cloud() ? "cloud" : "data center") + ")");
        System.out.println("Confluence: " + Ctx.cfg.str("confluence.url") + " search " + Ctx.cfg.list("confluence.searchSpaces"));
        System.out.println("Workflow: " + (Ctx.cfg.workflow() ? "on" : "off (workflow.enabled: false): only the guard, the checks, /ticket-check and " + LESSONS));
        if (Ctx.cfg.workflow()) System.out.println("Gates: test design " + Ctx.cfg.str("gates.testDesign") + ", LLD " + Ctx.cfg.str("gates.lld"));
        if (Ctx.cfg.workflow()) System.out.println("Loops: review " + Ctx.cfg.num("loops.review.min", 1) + ".." + Ctx.cfg.num("loops.review.max", 3) + " per " + (Ctx.cfg.reviewEachTask() ? "task" : "story") + ", QA max " + Ctx.cfg.num("loops.qa.max", 3) + ", CI max " + Ctx.cfg.num("loops.ci.max", 3));
        problems.forEach(p -> System.out.println("PROBLEM " + p));
        System.out.println(problems.isEmpty() ? "Configuration OK." : problems.size() + " problem(s).");
        return problems.isEmpty() ? 0 : 1;
    }

    public static int configApply() throws IOException {
        java.util.Set<String> had = Thin.restore(false); // the kit's files that an earlier apply removed, so that this one works with all there
        Map<Path, String> updates = new LinkedHashMap<>();
        for (Path f : AgentTools.list(Ctx.root.resolve(".github/agents"), ".agent.md")) {
            String text = Files.readString(f);
            String updated = setModel(text, model(agentName(f)));
            if (!updated.equals(text)) updates.put(f, updated);
        }
        AgentTools.Plan plan = AgentTools.plan();
        Path mcp = Links.target(Ctx.root.resolve(".vscode/mcp.json"));
        boolean generate = !Files.exists(mcp) || Files.readString(mcp).contains("\"_generatedBy\"");
        for (Map.Entry<Path, String> u : updates.entrySet()) {
            Files.writeString(u.getKey(), u.getValue());
            String model = model(agentName(u.getKey()));
            System.out.println("- " + agentName(u.getKey()) + ": model " + (model.isBlank() ? "(the model picker's choice)" : model));
        }
        AgentTools.write(plan);
        Thin.apply(had);
        QuickStart.refresh(true);
        if (!Ctx.cfg.workflow() && !Ctx.cfg.list("tools").contains("copilot")) {
            if (generate && Files.deleteIfExists(mcp)) System.out.println("- .vscode/mcp.json removed: tools has no copilot");
            Path editor = sdlc.util.Fs.parent(mcp);
            if (Files.isDirectory(editor) && sdlc.util.Fs.children(editor).isEmpty()) Files.delete(editor);
        } else if (generate) {
            Store.writeText(mcp, Json.pretty(mcpConfig()) + "\n");
            System.out.println("- .vscode/mcp.json generated (Atlassian" + (Ctx.cfg.bool("mcp.servers.github", true) ? ", GitHub" : "") + (sonarMcp() ? ", SonarQube" : "") + ", all read-only)");
        } else {
            System.out.println("- .vscode/mcp.json kept (yours; delete it to regenerate)");
        }
        return 0;
    }

    private static String agentName(Path file) {
        return sdlc.util.Fs.name(file).replace(".agent.md", "");
    }

    // The model goes into the agent's front matter: a line break in it would add a key of its own.
    static String model(String agent) {
        String model = Ctx.cfg.str("agents." + agent + ".model");
        if (!AgentTools.breaksLine(model)) return model;
        throw new UsageException(".agent/sdlc.yml: agents." + AgentTools.shown(agent) + ".model '" + AgentTools.shown(model)
                + "' holds a line break or a control character. Nothing was written.");
    }

    public static String setModel(String text, String model) {
        if (!text.startsWith("---")) return text;
        int end = text.indexOf("\n---", 3);
        if (end < 0) return text;
        List<String> lines = new ArrayList<>(List.of(text.substring(0, end).split("\n", -1)));
        lines.removeIf(l -> l.startsWith("model:"));
        if (!model.isBlank()) {
            String value = model.contains(",") ? "[" + String.join(", ", Stream.of(model.split(",")).map(s -> AgentTools.yamlString(s.trim())).toList()) + "]"
                    : AgentTools.yamlString(model);
            int at = 1;
            for (int i = 0; i < lines.size(); i++) if (lines.get(i).startsWith("description:")) at = i + 1;
            lines.add(at, "model: " + value);
        }
        return String.join("\n", lines) + text.substring(end);
    }

    private static boolean sonarMcp() {
        return Ctx.cfg.bool("mcp.servers.sonarqube", true) && !Ctx.cfg.sonarUrl().isEmpty();
    }

    static Map<String, Object> mcpConfig() {
        Map<String, Object> servers = new LinkedHashMap<>();
        List<Object> inputs = new ArrayList<>();
        if (Ctx.cfg.bool("mcp.servers.atlassian", true)) {
            if (Ctx.cfg.cloud()) {
                servers.put("atlassian", Store.map("type", "http", "url", "https://mcp.atlassian.com/v2/mcp"));
            } else {
                inputs.add(Store.map("type", "promptString", "id", "jira-pat", "description", "Jira personal access token (read access is enough)", "password", true));
                inputs.add(Store.map("type", "promptString", "id", "confluence-pat", "description", "Confluence personal access token (read access is enough)", "password", true));
                servers.put("atlassian", Store.map("type", "stdio", "command", "docker",
                        "args", List.of("run", "-i", "--rm", "-e", "JIRA_URL", "-e", "JIRA_PERSONAL_TOKEN", "-e", "CONFLUENCE_URL", "-e", "CONFLUENCE_PERSONAL_TOKEN", "-e", "READ_ONLY_MODE", "ghcr.io/sooperset/mcp-atlassian:latest"),
                        "env", Store.map("JIRA_URL", Ctx.cfg.str("jira.url"), "JIRA_PERSONAL_TOKEN", "${input:jira-pat}", "CONFLUENCE_URL", Ctx.cfg.str("confluence.url"),
                                "CONFLUENCE_PERSONAL_TOKEN", "${input:confluence-pat}", "READ_ONLY_MODE", "true")));
            }
        }
        if (Ctx.cfg.bool("mcp.servers.github", true)) {
            String host = Ctx.cfg.str("github.host", "github.com");
            if (host.equals("github.com")) {
                servers.put("github", Store.map("type", "http", "url", "https://api.githubcopilot.com/mcp/readonly"));
            } else {
                inputs.add(Store.map("type", "promptString", "id", "github-pat", "description", "GitHub Enterprise token (read-only repo access)", "password", true));
                servers.put("github", Store.map("type", "stdio", "command", "docker",
                        "args", List.of("run", "-i", "--rm", "-e", "GITHUB_PERSONAL_ACCESS_TOKEN", "-e", "GITHUB_HOST", "-e", "GITHUB_READ_ONLY", "ghcr.io/github/github-mcp-server"),
                        "env", Store.map("GITHUB_PERSONAL_ACCESS_TOKEN", "${input:github-pat}", "GITHUB_HOST", "https://" + host, "GITHUB_READ_ONLY", "1")));
            }
        }
        if (sonarMcp()) {
            inputs.add(Store.map("type", "promptString", "id", "sonar-token", "description", "SonarQube user token", "password", true));
            servers.put("sonarqube", Store.map("type", "stdio", "command", "docker",
                    "args", List.of("run", "-i", "--rm", "-e", "SONARQUBE_TOKEN", "-e", "SONARQUBE_URL", "mcp/sonarqube"),
                    "env", Store.map("SONARQUBE_TOKEN", "${input:sonar-token}", "SONARQUBE_URL", Ctx.cfg.sonarUrl())));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("_generatedBy", "sdlc config apply - edit .agent/sdlc.yml and re-run, or delete this key to keep manual edits");
        if (!inputs.isEmpty()) out.put("inputs", inputs);
        out.put("servers", servers);
        return out;
    }

    private static void ownerOnly(Path file) {
        try {
            Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException e) {
        }
    }

    private static boolean readableByOthers(Path file) {
        try {
            var p = Files.getPosixFilePermissions(file);
            return p.contains(java.nio.file.attribute.PosixFilePermission.GROUP_READ) || p.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_READ);
        } catch (UnsupportedOperationException | IOException e) {
            return false;
        }
    }

    private static boolean hooksCurrent(Path settings, String tool) {
        try {
            String text = Files.readString(settings);
            return text.contains(Json.write(AgentTools.hookCommand("pre-tool-use", tool)));
        } catch (IOException e) {
            return false;
        }
    }

    public static int doctor(IssueTracker issues, Wiki wiki) {
        int bad = 0;
        bad += line("Java " + Runtime.version().feature(), Runtime.version().feature() >= 17, "JDK 17+ needed");
        bad += line("git", Proc.run(Ctx.root, "git", "--version").ok(), "install git");
        bad += line("git hooks active", GitHooks.active(), "run: java .agent/Sdlc.java setup");
        Proc gh = Proc.run(Ctx.root, "gh", "auth", "status");
        bad += line("gh (GitHub CLI) logged in", gh.ok(), "install gh and run: gh auth login (needed for PRs and the CI loop)");
        if (!Ctx.cfg.cloud()) line("docker (for the Data Center MCP server)", Proc.run(Ctx.root, "docker", "--version").ok(), "optional: install Docker, or use uvx (see docs)");
        List<String> problems = Ctx.cfg.problems();
        bad += line("sdlc.yml", problems.isEmpty(), String.join("; ", problems));
        Path env = Ctx.root.resolve(".agent/local.env");
        if (Files.exists(env)) bad += line(".agent/local.env readable by you only", !readableByOthers(env), "run: chmod 600 .agent/local.env");
        for (String[] t : new String[][] {{"claude", ".claude/settings.json", "Claude Code"}, {"codex", ".codex/hooks.json", "Codex"}}) {
            Path settings = Ctx.root.resolve(t[1]);
            if (Files.exists(settings)) bad += line(t[2] + " hooks up to date", hooksCurrent(settings, t[0]), "run: java .agent/Sdlc.java config apply");
        }
        boolean workflow = Ctx.cfg.workflow();
        if (workflow) {
            bad += check("Jira login", issues::login);
            bad += check("Confluence", () -> {
                wiki.ping();
                return "reachable";
            });
        } else line("Jira, Confluence and the project profile are not needed (workflow.enabled: false)", true, "");
        if (!Ctx.cfg.jenkinsUrl().isEmpty()) {
            if (Ctx.secret("JENKINS_TOKEN", "").isBlank()) line("Jenkins API token", false, "set JENKINS_USER and JENKINS_TOKEN in .agent/local.env to read failed builds");
            else bad += check("Jenkins", () -> {
                Http.json("GET", Ctx.cfg.jenkinsUrl() + "/api/json?tree=mode", Http.basic(Ctx.secret("JENKINS_USER", ""), Ctx.secret("JENKINS_TOKEN", "")), null);
                return "reachable";
            });
        }
        if (!Ctx.cfg.sonarUrl().isEmpty()) {
            if (Ctx.secret("SONAR_TOKEN", "").isBlank()) line("SonarQube token (none: only public projects can be read)", true, "");
            else bad += check("SonarQube", () -> {
                Object r = Http.json("GET", Ctx.cfg.sonarUrl() + "/api/authentication/validate", Http.basic(Ctx.secret("SONAR_TOKEN", ""), ""), null);
                if (!"true".equals(Json.str(r, "valid"))) throw new IllegalStateException("token not valid");
                return "token valid";
            });
        }
        if (workflow) bad += line("project profile (" + Ctx.cfg.str("analyse.output") + ")", Files.exists(Ctx.root.resolve(Ctx.cfg.str("analyse.output"))), "after merging the kit, run /analyse in " + chats() + " on a separate branch and merge the profile before /feature");
        System.out.println(bad == 0 ? "\nAll good." : "\n" + bad + " problem(s). See the troubleshooting guide.");
        return bad == 0 ? 0 : 1;
    }

    private static int check(String what, java.util.concurrent.Callable<String> p) {
        try {
            return line(what + ": " + p.call(), true, "");
        } catch (Exception e) {
            return line(what, false, e.getMessage());
        }
    }

    private static int line(String what, boolean ok, String fix) {
        System.out.println((ok ? "OK    " : "FAIL  ") + what + (ok || fix.isBlank() ? "" : "  ->  " + fix));
        return ok ? 0 : 1;
    }
}
