package sdlc.cli;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import sdlc.util.Fs;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/** Only values intended for review in Git belong in this interview. */
final class Questions {
    // Keep interactive answers in the host encoding, including non-UTF-8 JDK 17 consoles.
    private final BufferedReader input = new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset()));
    private final Path root;

    Questions(Path root) { this.root = root; }

    String ask(String label, String fallback, Predicate<String> valid) throws IOException {
        while (true) {
            System.out.print(label + (fallback.isEmpty() ? "" : " [" + SafeOut.oneLine(fallback) + "]") + " > ");
            System.out.flush();
            String answer = input.readLine();
            if (answer == null || answer.strip().equals(":quit")) throw new EOFException();
            answer = answer.isBlank() ? fallback : answer.strip();
            if (answer.length() <= 500 && answer.codePoints().noneMatch(SafeOut::unprintable) && valid.test(answer)) return answer;
            System.out.println("Invalid value. Try again or type :quit.");
        }
    }

    String text(String label, String fallback) throws IOException {
        return ask(label, fallback, s -> !s.isBlank());
    }

    private String list(String label, String fallback, String pattern, boolean optional) throws IOException {
        String raw = ask(label, fallback, s -> optional && s.isEmpty() || s.matches(pattern + "(?: *, *" + pattern + ")*"));
        return raw.isEmpty() ? "[]" : Json.write(List.of(raw.split(" *, *")).stream().distinct().toList());
    }

    private String url(String label, String fallback, boolean optional) throws IOException {
        return ask(label + (optional ? " (optional)" : "") + " HTTPS URL", fallback, s -> {
            if (optional && s.isEmpty()) return true;
            try {
                URI u = URI.create(s);
                return "https".equals(u.getScheme()) && u.getHost() != null && u.getUserInfo() == null
                        && u.getQuery() == null && u.getFragment() == null;
            } catch (IllegalArgumentException e) {
                return false;
            }
        }).replaceAll("/+$", "");
    }

    String detected() {
        List<String> found = new ArrayList<>();
        if (Files.isRegularFile(root.resolve("pom.xml"))) found.add("java-maven");
        if (List.of("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts").stream()
                .anyMatch(f -> Files.isRegularFile(root.resolve(f)))) found.add("java-gradle");
        if (Files.isRegularFile(root.resolve("package.json"))) found.add("node");
        System.out.println("Detected builds " + found + (Files.isRegularFile(root.resolve("tsconfig.json")) ? " (TypeScript)" : ""));
        return found.size() == 1 ? found.get(0) : "";
    }

    record Settings(String owner, String yaml) {}

    Settings owner(String detected) throws IOException {
        System.out.println("1. Project and review. Answers go into Git. Never enter tokens. Use :quit to cancel.");
        String stack = ask("Stack (java-maven, java-gradle, node)", detected, s -> s.matches("java-maven|java-gradle|node"));
        String name = text("Project name", Fs.name(root));
        String team = text("Team", name);
        String base = Proc.run(root, "git", "symbolic-ref", "--short", "refs/remotes/origin/HEAD").out().strip().replaceFirst("^origin/", "");
        if (base.isBlank()) base = Proc.run(root, "git", "show-ref", "--verify", "--quiet", "refs/heads/develop").ok() ? "develop" : "main";
        base = ask("Delivery base branch", base, s -> s.matches("[A-Za-z0-9_][A-Za-z0-9_./-]*") && Proc.run(root, "git", "check-ref-format", "--branch", s).ok());
        String host = ask("GitHub host", "github.com", s -> s.matches("[A-Za-z0-9][A-Za-z0-9.-]*"));
        String owner = ask("Code reviewer (@org/team or @user)", "", s -> s.matches("@[A-Za-z0-9-]+(?:/[A-Za-z0-9_.-]+)?"));
        String tools = list("Agents (copilot, claude, codex, comma-separated)", "copilot", "(?:copilot|claude|codex)", false);

        System.out.println("2. Jira and Confluence. Separate multiple keys with commas.");
        String deployment = ask("Atlassian deployment (cloud or datacenter)", "cloud", s -> s.matches("cloud|datacenter"));
        String jira = url("Jira", "", false);
        String keys = list("Jira project keys (e.g. PAY)", "", "[A-Z][A-Z0-9]+", false);
        String task = text("Sub-task type", "Sub-task");
        String progress = text("Active status", "In Progress");
        String review = text("Review status", "In Review");
        String done = text("Closed status", "Done");
        String wiki = url("Confluence", deployment.equals("cloud") ? jira + "/wiki" : "", false);
        String spaces = list("Search space keys", "", "[a-zA-Z0-9_-]+", false);
        String qe = ask("Test design space", Json.list(Json.parse(spaces)).get(0).toString(), s -> s.matches("[a-zA-Z0-9_-]+"));
        String qeParent = ask("Test design parent page ID", "", s -> s.matches("[1-9][0-9]*"));
        String dev = ask("Low-level design space", qe, s -> s.matches("[a-zA-Z0-9_-]+"));
        String devParent = ask("Low-level design parent page ID", "", s -> s.matches("[1-9][0-9]*"));

        System.out.println("3. Approvals and CI. Use account IDs for Cloud or usernames for Data Center.");
        System.out.println("All approval gates remain required. Blank approver lists allow any eligible human.");
        String id = "[a-zA-Z0-9_.:@-]+";
        String leads = list("QE approvers", "", id, true);
        String tech = list("Technical approvers", "", id, true);
        String bots = list("Bot accounts excluded from approvals", "", id, true);
        System.out.println("Leave optional URLs blank to use GitHub checks alone.");
        String jenkins = url("Jenkins", "", true);
        String sonar = url("SonarQube", "", true);
        String sonarKey = sonar.isEmpty() ? "" : text("SonarQube project key", name);
        String yaml = """
                # Team configuration. Run java .agent/Sdlc.java config check after edits.
                stack: %s
                audit:
                  commitRecord: on   # Audit- lines on commits a coding agent makes (docs/06)
                project:
                  name: %s
                  team: %s
                delivery:
                  baseBranch: %s
                git:
                  protectedBranches+: [%s]
                github:
                  host: %s
                tools: %s
                jira:
                  deployment: %s
                  url: %s
                  projectKeys: %s
                  issueTypes:
                    task: %s
                  statuses:
                    inProgress: %s
                    inReview: %s
                    done: %s
                confluence:
                  url: %s
                  searchSpaces: %s
                  publish:
                    testDesign:
                      space: %s
                      parentId: %s
                    lld:
                      space: %s
                      parentId: %s
                gates:
                  approvers:
                    testDesign: %s
                    lld: %s
                  botAccounts: %s
                ci:
                  jenkins:
                    url: %s
                  sonar:
                    url: %s
                    projectKey: %s
                """.formatted(stack, Json.quote(name), Json.quote(team), Json.quote(base), Json.quote(base), Json.quote(host), tools,
                deployment, Json.quote(jira), keys, Json.quote(task), Json.quote(progress), Json.quote(review), Json.quote(done),
                Json.quote(wiki), spaces, Json.quote(qe), Json.quote(qeParent), Json.quote(dev), Json.quote(devParent), leads, tech, bots,
                Json.quote(jenkins), Json.quote(sonar), Json.quote(sonarKey));
        return new Settings(owner, yaml);
    }
}
