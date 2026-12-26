package sdlc.workflow;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.util.Fs;
import sdlc.util.Http;
import sdlc.util.Json;
import sdlc.util.Proc;

public final class Ci {
    private static final Pattern ERROR_LINE = Pattern.compile("(?i)(\\[ERROR\\]|BUILD FAILURE|FAILED|Tests run:.*(Failures: [1-9]|Errors: [1-9])|^ERROR:|npm ERR!|error TS\\d+|Error:|✕|● |FAIL |Exception|COMPILATION ERROR|Quality Gate|exit code [1-9])");
    private static final Pattern FIRST_ERROR = Pattern.compile("(?i).*(\\[ERROR\\]|\\bERROR\\b|\\bFAILED\\b|BUILD FAILURE|COMPILATION ERROR).*");
    private static final Pattern STAGE = Pattern.compile("\\[Pipeline\\] \\{ \\((.+?)\\)");

    private Ci() {}

    public record Check(String name, String bucket, String link, String description) {}

    /** The pull request, and the commit its checks are of ("" where gh does not say). */
    public record Pr(String number, String head) {}

    /** The GitHub CLI; the self tests pass their own. */
    public interface Gh {
        Proc run(String... args);
    }

    private static Proc gh(String... args) {
        List<String> cmd = new ArrayList<>(List.of("gh"));
        cmd.addAll(List.of(args));
        return Proc.run(Ctx.root, cmd.toArray(String[]::new));
    }

    private static List<Check> checks(String pr, Gh gh) {
        Proc p = gh.run("pr", "checks", pr, "--json", "name,state,bucket,link,description");
        if (p.out().isBlank()) {
            if (p.err().contains("no checks")) return List.of();
            throw new UsageException("gh pr checks failed: " + p.err().trim() + " (is gh installed and logged in? gh 2.40+ needed for --json)");
        }
        List<Check> out = new ArrayList<>();
        for (Object o : Json.list(Json.parse(p.out()))) out.add(new Check(Json.str(o, "name"), Json.str(o, "bucket"), Json.str(o, "link"), Json.str(o, "description")));
        return out;
    }

    private static Pr pr(Map<String, String> opt, Gh gh) {
        Pr pr = view(opt.getOrDefault("pr", ""), gh);
        if (!pr.head().isEmpty() && !pr.head().equals(Git.head())) {
            System.err.println("[sdlc] WARNING the PR head (" + shortId(pr.head()) + ") is not your local HEAD (" + Git.shortHead() + "): push first, or the checks are for an older commit.");
        }
        return pr;
    }

    // The pull request as it is now; without a number, the one of this branch.
    private static Pr view(String number, Gh gh) {
        String fields = "number,headRefOid";
        Proc p = number.isBlank() ? gh.run("pr", "view", "--json", fields) : gh.run("pr", "view", number, "--json", fields);
        String why = p.err().trim();
        if (p.ok()) {
            try {
                Object pr = Json.parse(p.out());
                if (!Json.str(pr, "number").isBlank()) return new Pr(Json.str(pr, "number"), Json.str(pr, "headRefOid").trim());
            } catch (RuntimeException e) {
                why = e.getMessage();
            }
        }
        throw new UsageException(why.contains("no pull requests found") ? "no pull request for branch " + Git.branch() + " (pass --pr <number>)" : "gh pr view failed: " + why + " (is gh installed and logged in?)");
    }

    // A state this tool does not know counts as open: it is no pass.
    private static long open(List<Check> cs) {
        return cs.stream().filter(c -> !List.of("pass", "skipping", "fail", "cancel").contains(c.bucket())).count();
    }

    public static int waitFor(IssueTracker issues, Map<String, String> opt) throws InterruptedException {
        return waitFor(issues, opt, Ci::gh, Math.max(10, Ctx.cfg.num("ci.pollSeconds", 30)) * 1000L);
    }

    public static int waitFor(IssueTracker issues, Map<String, String> opt, Gh gh, long pollMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + Ctx.cfg.num("ci.waitMinutes", 60) * 60_000L;
        Pr seen = pr(opt, gh);
        String pr = seen.number();
        System.out.println("Waiting for the checks of PR #" + pr + " (up to " + Ctx.cfg.num("ci.waitMinutes", 60) + " min) ...");
        int empty = 0;
        while (true) {
            List<Check> cs = checks(pr, gh);
            long pending = open(cs);
            String left = "Still " + pending + " check(s) pending";
            if (cs.isEmpty()) empty++;
            if (!cs.isEmpty() && pending == 0) {
                // The checks are of the commit seen before them only when it is the head after them too.
                Pr now = view(pr, gh);
                if (now.head().isEmpty() || now.head().equals(seen.head())) return digest(issues, now, cs, true);
                left = "PR #" + pr + " has moved to commit " + shortId(now.head());
                System.out.println(left + " during the wait: waiting for the checks of that commit ...");
                seen = now;
                empty = 0;
            }
            if (cs.isEmpty() && empty > 10) {
                System.err.println("No checks reported on PR #" + pr + " after " + empty * pollMillis / 1000 + " s. Is Jenkins building pull requests?");
                return 2;
            }
            if (System.currentTimeMillis() > deadline) {
                System.err.println(left + " after the wait limit (ci.waitMinutes). Run again later: java .agent/Sdlc.java ci wait");
                return 2;
            }
            Thread.sleep(pollMillis);
        }
    }

    public static int failures(IssueTracker issues, Map<String, String> opt) {
        return failures(issues, opt, Ci::gh);
    }

    public static int failures(IssueTracker issues, Map<String, String> opt, Gh gh) {
        Pr seen = pr(opt, gh);
        for (int read = 0; read < 2; read++) {
            List<Check> cs = checks(seen.number(), gh);
            Pr now = view(seen.number(), gh);
            if (now.head().isEmpty() || now.head().equals(seen.head())) return digest(issues, now, cs, false);
            seen = now;
        }
        System.out.println("RESULT: NOT KNOWN - PR #" + seen.number() + " moved to another commit each time its checks were read. Wait for them: java .agent/Sdlc.java ci wait");
        return 2;
    }

    public static int status(IssueTracker issues, Map<String, String> opt) {
        for (Check c : checks(pr(opt, Ci::gh).number(), Ci::gh)) System.out.printf("%-8s %-40s %s%n", c.bucket(), c.name(), c.link());
        return 0;
    }

    public static int digest(IssueTracker issues, Pr seen, List<Check> cs, boolean record) {
        String pr = seen.number(), local = Git.head(), of = seen.head();
        List<Check> failed = cs.stream().filter(c -> c.bucket().equals("fail") || c.bucket().equals("cancel")).toList();
        StringBuilder sb = new StringBuilder("# CI result for PR #" + pr + " at " + (of.isEmpty() ? "an unknown commit" : shortId(of)) + "\n\n");
        for (Check c : cs) sb.append("- ").append(c.bucket().toUpperCase(Locale.ROOT)).append(" ").append(c.name()).append(c.link().isBlank() ? "" : " - " + c.link()).append('\n');
        List<String[]> mistakes = new ArrayList<>();
        for (Check c : failed) {
            sb.append("\n## Failed: ").append(c.name()).append("\n\n");
            if (!c.description().isBlank()) sb.append(c.description()).append("\n\n");
            if (isJenkins(c.link())) jenkins(c, sb, mistakes);
            else mistakes.add(new String[] {"ci", "check", c.name(), c.name() + " failed: " + c.description()});
        }
        boolean gateHolds = sonar(pr, sb, mistakes);
        long open = open(cs);
        boolean red = !failed.isEmpty() || mistakes.stream().anyMatch(m -> m[0].equals("sonar-gate"));
        boolean ofHead = !of.isEmpty() && of.equals(local);
        boolean green = !red && ofHead && !cs.isEmpty() && open == 0 && gateHolds;
        String wait = "java .agent/Sdlc.java ci wait";
        sb.append("\nRESULT: ");
        if (green) sb.append("GREEN");
        else if (red) sb.append("FAILED - fix the causes above (never the checks), ").append(Ctx.cfg.workflow() ? "get the fix reviewed, " : "").append("then push.")
                .append(open == 0 ? "" : " " + open + " check(s) have not ended yet and may fail too.");
        else if (of.isEmpty()) sb.append("NOT KNOWN - gh does not say which commit the checks are of (no headRefOid in gh pr view). Update gh, then run: ").append(wait);
        else if (!ofHead) sb.append("NOT KNOWN - the checks are of commit ").append(shortId(of)).append(", not of your local HEAD ").append(shortId(local))
                .append(". Push first (or pull, where the pull request is ahead), then run: ").append(wait);
        else if (cs.isEmpty()) sb.append("NOT KNOWN - no check is reported on PR #").append(pr).append(", so nothing says that it is green. Wait for the checks: ").append(wait);
        else if (open > 0) sb.append("NOT KNOWN - ").append(open).append(" of ").append(cs.size()).append(" check(s) have not ended, and none has failed so far. Wait for them: ").append(wait);
        else sb.append("NOT KNOWN - no check failed, but SonarQube's quality gate could not be read, or has not passed (see above). No SonarQube, or an edition without pull request analysis: a person must set ci.sonar.url to \"\" in .agent/sdlc.yml. Else make it readable, then run: ").append(wait);
        sb.append('\n');
        String story = Work.currentStory();
        if (record && red && of.isEmpty()) sb.append("\n(Not recorded: a CI round belongs to a commit, and gh does not say which one these checks are of.)\n");
        else if (record && (green || red) && !story.isEmpty()) {
            Map<String, Object> state = Work.state(story);
            List<Object> rounds = Work.list(state, "ci");
            Mistakes log = new Mistakes(story, of);
            // Failed rounds count against loops.ci.max, so a second failed round for the commit of the round before it is a duplicate.
            if (!green && Loops.sameCommit(Gates.last(rounds), log.head)) {
                sb.append("\n(Not recorded: CI round ").append(rounds.size()).append(" was already recorded for this commit (").append(log.commit)
                        .append("). A failed round is for a new commit: fix the causes, get the fix reviewed and pushed, then wait for CI again. This did not use up a round; failed rounds used: ")
                        .append(Gates.failedCi(rounds)).append(" of ").append(Ctx.cfg.num("loops.ci.max", 3)).append(".)\n");
                System.out.println(sb);
                return 1;
            }
            int round = rounds.size() + 1;
            Path file = Work.storyDir(story).resolve("inbox").resolve("ci-round-" + round + ".md");
            Store.writeText(file, sb.toString());
            rounds.add(Store.map("round", round, "commit", log.commit, "commitId", log.head, "result", green ? "green" : "failed", "pr", pr, "file", Ctx.rel(file), "at", Instant.now().toString()));
            Work.save(story, state);
            for (String[] m : mistakes) log.found("", m[0].startsWith("sonar") ? "sonar" : "ci", round, m[1], m[2], m[3]);
            if (green) log.fixAll(List.of("ci", "sonar"));
            sb.append("\n(Saved as ").append(Ctx.rel(file)).append("; CI round ").append(round).append(", failed rounds used: ").append(Gates.failedCi(rounds))
                    .append(" of ").append(Ctx.cfg.num("loops.ci.max", 3)).append(".)\n");
            if (red && Gates.failedCi(rounds) >= Ctx.cfg.num("loops.ci.max", 3)) sb.append("STOP: the CI fix loop used all its failed rounds (loops.ci.max). Fix nothing more: hand over to the human (java .agent/Sdlc.java retro ").append(story).append(").\n");
            System.out.println(sb);
            // Jira gets no comment for each round: the agent's tries tell a reader nothing to act on. It hears of the first green and of a stop.
            Stops.afterRound(issues, story);
            if (green) greenNoted(issues, story, pr);
            return green ? 0 : 1;
        }
        System.out.println(sb);
        return green ? 0 : red ? 1 : 2;
    }

    private static void greenNoted(IssueTracker issues, String story, String pr) {
        try {
            if (Ctx.cfg.workflow()) issues.commentOnce(story, Approvals.BOT_MARK + " CI is green for pull request #" + pr + ". Waiting for a person: review and merge it.");
        } catch (RuntimeException e) {
            System.out.println("(Could not comment on Jira: " + e.getMessage() + ")");
        }
    }

    private static String shortId(String id) {
        return id.substring(0, Math.min(7, id.length()));
    }

    // Why a server gave nothing to read: also an answer that is no JSON, and an address that is none.
    private static String unread(RuntimeException e, String setting) {
        return e instanceof Http.ApiException ? e.getMessage() : setting + " gave no answer that can be read (" + e.getMessage() + "): a login page, or an address without https:// or its base path?";
    }

    private static boolean isJenkins(String link) {
        String j = Ctx.cfg.jenkinsUrl();
        return !link.isBlank() && (!j.isBlank() && link.startsWith(j) || link.contains("/job/"));
    }

    public static String buildUrl(String link) {
        String u = link.replaceAll("/display/redirect/?$", "/").replaceAll("/console(Full|Text)?/?$", "/");
        Matcher m = Pattern.compile("^(.*/job/[^/]+/\\d+)/?").matcher(u);
        return m.find() ? m.group(1) + "/" : u.endsWith("/") ? u : u + "/";
    }

    // Check links are set by whoever reports a status: the Jenkins token goes only to the configured Jenkins.
    public static boolean trustedJenkins(String link) {
        String j = Ctx.cfg.jenkinsUrl();
        if (j.isBlank() || link.isBlank()) return false;
        try {
            URI a = URI.create(link);
            URI b = URI.create(j);
            if (a.getScheme() == null || b.getScheme() == null || a.getHost() == null || b.getHost() == null || a.getUserInfo() != null) return false;
            String pa = a.getPath() == null ? "" : a.getPath();
            String pb = b.getPath() == null ? "" : Fs.stripTrailingSlashes(b.getPath());
            return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost()) && port(a) == port(b)
                    && (pb.isEmpty() || pa.equals(pb) || pa.startsWith(pb + "/"));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static int port(URI u) {
        if (u.getPort() > 0) return u.getPort();
        return "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
    }

    private static void jenkins(Check c, StringBuilder sb, List<String[]> mistakes) {
        String user = Ctx.secret("JENKINS_USER", "");
        String token = Ctx.secret("JENKINS_TOKEN", "");
        String url = buildUrl(c.link());
        boolean trusted = trustedJenkins(url);
        if (!trusted || token.isBlank()) {
            if (!trusted) sb.append("(Not reading this log: ").append(Http.host(url)).append(" is not ci.jenkins.url (https:// included) in .agent/sdlc.yml, so the Jenkins token is not sent there. Open: ").append(url).append("console)\n");
            else sb.append("(Set JENKINS_USER and JENKINS_TOKEN in .agent/local.env to read the log here. Open: ").append(url).append("console)\n");
            mistakes.add(new String[] {"ci", "jenkins", c.name(), c.name() + " failed"});
            return;
        }
        String auth = Http.basic(user, token);
        boolean anyTest = false;
        try {
            Object report = Http.json("GET", url + "testReport/api/json?tree=suites[cases[className,name,status,errorDetails]]", auth, null);
            for (Object s : Json.list(Json.at(report, "suites"))) {
                for (Object tc : Json.list(Json.at(s, "cases"))) {
                    String st = Json.str(tc, "status");
                    if (!st.equals("FAILED") && !st.equals("REGRESSION")) continue;
                    anyTest = true;
                    String name = Json.str(tc, "className") + "#" + Json.str(tc, "name");
                    String err = Http.abbreviate(Json.str(tc, "errorDetails").replaceAll("\\s+", " "), 300);
                    sb.append("- Failed test `").append(name).append("`: ").append(err).append('\n');
                    mistakes.add(new String[] {"ci", "test", name, "test " + name + " failed: " + err});
                }
            }
        } catch (RuntimeException e) {
            if (!(e instanceof Http.ApiException a) || a.status != 404) sb.append("(Jenkins test report: ").append(unread(e, "ci.jenkins.url")).append(")\n");
        }
        try {
            String log = Http.text("GET", url + "consoleText", auth, null, "text/plain");
            if (log.length() > 600_000) log = log.substring(log.length() - 600_000);
            String stage = "";
            String failingStage = "";
            List<String> errors = new ArrayList<>();
            List<String> lines = java.util.Arrays.asList(log.split("\n"));
            Matcher st = STAGE.matcher(""), error = ERROR_LINE.matcher("");
            for (String line : lines) {
                if (line.contains("[Pipeline]")) {
                    if (st.reset(line).find()) stage = st.group(1);
                } else if (error.reset(line).find()) {
                    if (failingStage.isEmpty()) failingStage = stage;
                    if (errors.size() < 60) errors.add(line.length() > 300 ? line.substring(0, 300) : line);
                    if (errors.size() == 60 && !failingStage.isEmpty()) break;
                }
            }
            if (!failingStage.isEmpty()) sb.append("\nFirst failing stage: **").append(failingStage).append("**\n");
            if (!errors.isEmpty()) sb.append("\n```text\n").append(String.join("\n", errors)).append("\n```\n");
            else sb.append("\nLast lines of the log:\n```text\n").append(String.join("\n", lines.subList(Math.max(0, lines.size() - 40), lines.size()))).append("\n```\n");
            if (!anyTest) mistakes.add(new String[] {"ci", failingStage.isEmpty() ? "jenkins" : "stage:" + failingStage, c.name(), c.name() + " failed" + (errors.isEmpty() ? "" : ": " + Http.abbreviate(firstError(errors).trim(), 200))});
        } catch (RuntimeException e) {
            sb.append("(Jenkins console log: ").append(unread(e, "ci.jenkins.url")).append(")\n");
            if (!anyTest) mistakes.add(new String[] {"ci", "jenkins", c.name(), c.name() + " failed"});
        }
    }

    public static String firstError(List<String> lines) {
        Matcher error = FIRST_ERROR.matcher("");
        for (String line : lines) if (error.reset(line).matches()) return line;
        return lines.get(0);
    }

    public static String measureValue(Object m) {
        String period = Json.str(m, "period.value");
        if (!period.isBlank()) return period;
        List<Object> periods = Json.list(Json.at(m, "periods"));
        if (!periods.isEmpty()) period = Json.str(periods.get(0), "value");
        return period.isBlank() ? Json.str(m, "value") : period;
    }

    public static String componentPath(String component, String projectKey) {
        if (component.startsWith(projectKey + ":")) return component.substring(projectKey.length() + 1);
        int colon = component.lastIndexOf(':');
        return colon < 0 ? component : component.substring(colon + 1);
    }

    // Whether the quality gate passed, or no SonarQube is configured. A failed gate is among the mistakes; one that could not be read is not.
    private static boolean sonar(String pr, StringBuilder sb, List<String[]> mistakes) {
        String url = Ctx.cfg.sonarUrl();
        String key = Ctx.cfg.str("ci.sonar.projectKey");
        String token = Ctx.secret("SONAR_TOKEN", "");
        if (url.isBlank() || key.isBlank()) return true;
        boolean passed = false;
        String auth = token.isBlank() ? null : Http.basic(token, "");
        String project = Http.enc(key) + "&pullRequest=" + Http.enc(pr);
        try {
            Object gate = Http.json("GET", url + "/api/qualitygates/project_status?projectKey=" + project, auth, null);
            String status = Json.str(gate, "projectStatus.status");
            if (status.isEmpty()) throw new IllegalArgumentException("no quality gate in it");
            passed = status.equals("OK") || status.equals("WARN");
            sb.append("\n## SonarQube quality gate: ").append(status).append("\n\n");
            for (Object c : Json.list(Json.at(gate, "projectStatus.conditions"))) {
                if (!Json.str(c, "status").equals("ERROR")) continue;
                String line = Json.str(c, "metricKey") + " = " + Json.str(c, "actualValue") + " (threshold " + Json.str(c, "comparator") + " " + Json.str(c, "errorThreshold") + ")";
                sb.append("- FAILED condition: ").append(line).append('\n');
                mistakes.add(new String[] {"sonar-gate", Json.str(c, "metricKey"), "", "quality gate condition failed: " + line});
            }
            if (status.equals("ERROR") && mistakes.stream().noneMatch(m -> m[0].equals("sonar-gate"))) mistakes.add(new String[] {"sonar-gate", "quality-gate", "", "quality gate failed, with no condition named"});
            Object issues = Http.json("GET", url + "/api/issues/search?componentKeys=" + project + "&resolved=false&ps=100", auth, null);
            List<Object> list = Json.list(Json.at(issues, "issues"));
            if (!list.isEmpty()) sb.append("\nNew issues (").append(list.size()).append("):\n");
            for (Object i : list) {
                String comp = componentPath(Json.str(i, "component"), key);
                String loc = comp + (Json.str(i, "line").isBlank() ? "" : ":" + Json.str(i, "line"));
                sb.append("- [").append(Json.str(i, "severity")).append(" ").append(Json.str(i, "type")).append(" ").append(Json.str(i, "rule")).append("] ")
                        .append(loc).append(" - ").append(Json.str(i, "message")).append('\n');
                mistakes.add(new String[] {"sonar", Json.str(i, "rule"), loc, Json.str(i, "message")});
            }
            // Sonar sorts new_* metrics by their period, or the server returns nothing.
            Object tree = Http.json("GET", url + "/api/measures/component_tree?component=" + project
                    + "&metricKeys=" + Http.enc("new_coverage,new_uncovered_lines,new_duplicated_lines_density")
                    + "&strategy=leaves&s=metricPeriod&metricSort=new_uncovered_lines&metricPeriodSort=1&metricSortFilter=withMeasuresOnly&asc=false&ps=15", auth, null);
            List<Object> comps = Json.list(Json.at(tree, "components"));
            if (!comps.isEmpty() && status.equals("ERROR")) {
                sb.append("\nFiles with uncovered new lines:\n");
                for (Object c : comps) {
                    StringBuilder ms = new StringBuilder();
                    String uncovered = "";
                    for (Object m : Json.list(Json.at(c, "measures"))) {
                        String metric = Json.str(m, "metric"), v = measureValue(m);
                        if (metric.equals("new_uncovered_lines")) uncovered = v;
                        ms.append(metric).append('=').append(v).append(' ');
                    }
                    if (uncovered.isBlank() || uncovered.matches("0+(\\.0+)?")) continue;
                    sb.append("- ").append(Json.str(c, "path")).append(": ").append(ms.toString().trim()).append('\n');
                }
            }
        } catch (RuntimeException e) {
            String why = e instanceof Http.ApiException a && a.status == 404 ? "404 Not Found: no analysis of this pull request, another ci.sonar.projectKey than the server's, or a wrong ci.sonar.url." : unread(e, "ci.sonar.url");
            sb.append("\n(SonarQube: ").append(why).append(token.isBlank() ? " Private project? Set SONAR_TOKEN in .agent/local.env." : "").append(")\n");
        }
        return passed;
    }
}
