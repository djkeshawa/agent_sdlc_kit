package sdlc.selftest;

import static sdlc.selftest.Asserts.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import sdlc.util.Json;
import sdlc.util.Yaml;

// The workflow of the advisory report on a pull request (.github/workflows/sdlc-pr-report.yml): the shape its trust boundary rests on, read from
// the file. Each rule is also shown to catch a fault planted in a copy of the file.
final class PrWorkflowTests {
    private PrWorkflowTests() {}

    static final String FILE = ".github/workflows/sdlc-pr-report.yml";
    static final String TESTS = "tests", REPORT = "report";
    private static final Set<String> READ = Set.of("read", "none");
    private static final Set<String> SHELLS = Set.of("bash", "sh", "pwsh", "powershell", "cmd", "python");
    private static final Pattern PINNED = Pattern.compile("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+(/[^@\\s]+)?@[0-9a-f]{40}");
    private static final Pattern USES_LINE = Pattern.compile("\\s*(-\\s+)?uses\\s*:.*");
    private static final Pattern VERSION = Pattern.compile(".*\\s#\\s*v\\d+\\.\\d+\\.\\d+\\b.*");
    private static final Pattern DIGEST = Pattern.compile("[^@\\s]+@sha256:[0-9a-f]{64}");
    // A command of the repository: a path of it, a sourced file, or a build or script tool that would run the repository's own files.
    private static final Pattern REPO_CODE = Pattern.compile("(^|[\\s;&|(`'\"])(\\./|\\.\\s|source\\s|(mvnw?|gradlew?|npm|npx|yarn|pnpm|node|java|javac|python3?|make|bash|sh)(\\s|$))");
    private static final Pattern BUILT_HERE = Pattern.compile("docker\\s+(build|buildx|load|import|compose)\\b|podman\\s+build\\b");

    record Flow(Map<String, Object> doc, List<String> raw) {}

    record Rule(String name, Predicate<Flow> ok) {}

    static final Rule TRIGGER = new Rule("it runs on pull_request and on nothing else, never on pull_request_target", PrWorkflowTests::onPullRequestOnly);
    static final Rule READ_ONLY = new Rule("its token can only read, in the workflow and in every job", PrWorkflowTests::readOnly);
    static final Rule TESTS_CLEAN = new Rule("the tests job has no secret, no token of its own, and keeps no credential in the checkout", PrWorkflowTests::testsClean);
    static final Rule UPLOAD = new Rule("the tests job keeps its reports also when the tests fail", PrWorkflowTests::uploadsAlways);
    static final Rule AFTER = new Rule("the report job runs after the tests job, also when that failed", PrWorkflowTests::reportAfterTests);
    static final Rule NOTHING = new Rule("the report job runs nothing of the repository: no build tool, no script or action of the checkout, no container of its own",
            PrWorkflowTests::runsNothing);
    static final Rule HISTORY = new Rule("the report job checks out the whole history, with no credential kept", PrWorkflowTests::fullHistory);
    static final Rule IMAGE = new Rule("the report job runs the tool from SDLC_IMAGE, pinned by a sha256 digest, and builds no image", PrWorkflowTests::pinnedImage);
    static final Rule OUTSIDE = new Rule("the report job reads the reports and writes the report outside the checkout, which it mounts read-only, and adds it to the step summary",
            PrWorkflowTests::outside);
    static final Rule PINS = new Rule("every action is pinned by a full commit id, with its version in a comment", PrWorkflowTests::pinnedActions);
    static final Rule BODY = new Rule("the pull request's text reaches the tool only through env, and no run script holds an expression", PrWorkflowTests::bodyThroughEnv);
    static final List<Rule> RULES = List.of(TRIGGER, READ_ONLY, TESTS_CLEAN, UPLOAD, AFTER, NOTHING, HISTORY, IMAGE, OUTSIDE, PINS, BODY);

    // The tool on its own (the packaged sdlc) carries no workflow; the kit's run counts these checks (verify/selftest-count.txt).
    static void run(Path kit) throws IOException {
        Path file = kit.resolve(FILE);
        if (!Files.isRegularFile(file)) return;
        String text = Files.readString(file);
        Flow flow;
        try {
            flow = parse(text);
        } catch (IllegalArgumentException e) {
            check("pr workflow: " + FILE + " reads as YAML (" + e.getMessage() + ")", false);
            return;
        }
        check("pr workflow: " + FILE + " reads as YAML", true);
        for (Rule r : RULES) check("pr workflow: " + r.name(), r.ok().test(flow));
        planted(flow);
    }

    static Flow parse(String text) {
        return new Flow(Json.map(copy(Yaml.parse(text))), List.of(text.split("\\R")));
    }

    // Each fault, planted in a copy of the file, is caught by its rule.
    private static void planted(Flow flow) {
        fault(flow, TRIGGER, "a pull_request_target trigger", f -> Json.map(f.doc().get("on")).put("pull_request_target", null));
        fault(flow, TRIGGER, "the trigger pull_request_target in place of pull_request", f -> f.doc().put("on", "pull_request_target"));
        fault(flow, READ_ONLY, "contents: write", f -> Json.map(f.doc().get("permissions")).put("contents", "write"));
        fault(flow, READ_ONLY, "a job that may write to pull requests", f -> job(f, REPORT).put("permissions", Map.of("pull-requests", "write")));
        fault(flow, TESTS_CLEAN, "a secret in the tests job", f -> job(f, TESTS).put("env", Map.of("NPM_TOKEN", "${{ secrets.NPM_TOKEN }}")));
        fault(flow, TESTS_CLEAN, "a checkout of the tests job that keeps its credential", f -> with(step(f, TESTS, "actions/checkout@")).remove("persist-credentials"));
        fault(flow, UPLOAD, "an upload of the reports only when the tests pass", f -> step(f, TESTS, "actions/upload-artifact@").remove("if"));
        fault(flow, AFTER, "a report job that is skipped when the tests fail", f -> job(f, REPORT).remove("if"));
        fault(flow, NOTHING, "a report job that runs the Maven wrapper", f -> add(f, Map.of("run", "./mvnw -B verify")));
        fault(flow, NOTHING, "a report job that runs npm", f -> add(f, Map.of("run", "cd app && npm ci")));
        fault(flow, NOTHING, "a report job that uses an action of the checkout", f -> add(f, Map.of("uses", "./.github/actions/setup")));
        fault(flow, NOTHING, "a report job in a container", f -> job(f, REPORT).put("container", "node:22"));
        fault(flow, NOTHING, "a report job whose shell is a file of the checkout", f -> job(f, REPORT).put("defaults", Map.of("run", Map.of("shell", "./tools/sh {0}"))));
        fault(flow, HISTORY, "a shallow checkout in the report job", f -> with(step(f, REPORT, "actions/checkout@")).put("fetch-depth", "1"));
        fault(flow, IMAGE, "an image named by a tag", f -> Json.map(f.doc().get("env")).put("SDLC_IMAGE", "ghcr.io/your-org/sdlc:latest"));
        fault(flow, IMAGE, "an image built from the checkout", f -> add(f, Map.of("run", "docker build -t sdlc -f packaging/Dockerfile .")));
        fault(flow, OUTSIDE, "reports downloaded into the checkout", f -> with(step(f, REPORT, "actions/download-artifact@")).put("path", "sdlc-reports"));
        fault(flow, OUTSIDE, "a checkout mounted writable", f -> {
            Map<String, Object> s = step(f, REPORT, null);
            s.put("run", String.valueOf(s.get("run")).replace(":/repo:ro", ":/repo"));
        });
        fault(flow, PINS, "an action named by a tag", f -> step(f, TESTS, "actions/checkout@").put("uses", "actions/checkout@v7"));
        fault(flow, PINS, "a pin with no version in its comment", f -> f.raw().replaceAll(l -> USES_LINE.matcher(l).matches() ? l.replaceAll("\\s#.*", "") : l));
        fault(flow, BODY, "the pull request's text in a run script", f -> add(f, Map.of("run", "echo \"${{ github.event.pull_request.body }}\"")));
        fault(flow, BODY, "the pull request's text given to an action", f -> with(step(f, REPORT, "actions/download-artifact@")).put("name", "${{ github.event.pull_request.body }}"));
    }

    private static void fault(Flow flow, Rule rule, String what, Consumer<Flow> plant) {
        boolean caught;
        try {
            Flow copy = new Flow(Json.map(copy(flow.doc())), new ArrayList<>(flow.raw()));
            plant.accept(copy);
            caught = !rule.ok().test(copy);
        } catch (RuntimeException e) {
            caught = false;
        }
        check("pr workflow: " + what + " is caught (" + rule.name() + ")", caught);
    }

    private static void add(Flow f, Map<String, Object> step) {
        Json.list(job(f, REPORT).get("steps")).add(step);
    }

    private static boolean onPullRequestOnly(Flow f) {
        Object on = f.doc().get("on");
        if (on instanceof String s) return s.equals("pull_request");
        if (on instanceof List<?> l) return l.equals(List.of("pull_request"));
        return on instanceof Map<?, ?> m && m.keySet().equals(Set.of("pull_request"));
    }

    private static boolean readOnly(Flow f) {
        if (!(f.doc().get("permissions") instanceof Map<?, ?> top) || top.isEmpty() || !READ.containsAll(top.values())) return false;
        for (Object j : jobs(f).values()) {
            Object p = Json.map(j).get("permissions");
            if (p != null && !(p instanceof Map<?, ?> m && READ.containsAll(m.values()))) return false;
        }
        return true;
    }

    private static boolean testsClean(Flow f) {
        Map<String, Object> job = jobs(f).containsKey(TESTS) ? job(f, TESTS) : null;
        if (job == null) return false;
        String all = String.valueOf(job);
        if (all.contains("secrets.") || all.contains("github.token")) return false;
        List<Map<String, Object>> checkouts = uses(f, TESTS, "actions/checkout@");
        return !checkouts.isEmpty() && checkouts.stream().allMatch(s -> "false".equals(with(s).get("persist-credentials")));
    }

    private static boolean uploadsAlways(Flow f) {
        return uses(f, TESTS, "actions/upload-artifact@").stream().anyMatch(s -> String.valueOf(s.get("if")).contains("always()"));
    }

    private static boolean reportAfterTests(Flow f) {
        Map<String, Object> job = job(f, REPORT);
        Object needs = job.get("needs");
        boolean after = TESTS.equals(needs) || needs instanceof List<?> l && l.contains(TESTS);
        return after && String.valueOf(job.get("if")).contains("always()");
    }

    private static boolean runsNothing(Flow f) {
        Map<String, Object> job = job(f, REPORT);
        if (job.isEmpty() || job.containsKey("container") || job.containsKey("services") || job.containsKey("uses")) return false;
        if (!knownShell(Json.map(job.get("defaults")).get("run")) || !knownShell(Json.map(f.doc().get("defaults")).get("run"))) return false;
        for (Map<String, Object> s : steps(f, REPORT)) {
            String uses = String.valueOf(s.getOrDefault("uses", ""));
            if (uses.startsWith("./") || uses.startsWith("docker://") || !knownShell(s)) return false;
            if (REPO_CODE.matcher(String.valueOf(s.getOrDefault("run", ""))).find()) return false;
        }
        return true;
    }

    // A shell of the runner, by its name: a path in its place would be a file of the checkout.
    private static boolean knownShell(Object holder) {
        Object shell = Json.map(holder).get("shell");
        return shell == null || SHELLS.contains(String.valueOf(shell).strip().split("\\s+")[0]);
    }

    private static boolean fullHistory(Flow f) {
        List<Map<String, Object>> checkouts = uses(f, REPORT, "actions/checkout@");
        return !checkouts.isEmpty() && checkouts.stream().allMatch(s -> "0".equals(with(s).get("fetch-depth")) && "false".equals(with(s).get("persist-credentials")));
    }

    private static boolean pinnedImage(Flow f) {
        String image = String.valueOf(Json.map(f.doc().get("env")).get("SDLC_IMAGE"));
        String run = runs(f, REPORT);
        return DIGEST.matcher(image).matches() && run.contains("docker run") && run.contains("\"$SDLC_IMAGE\" check --pr-report") && !BUILT_HERE.matcher(run).find();
    }

    private static boolean outside(Flow f) {
        List<Map<String, Object>> downloads = uses(f, REPORT, "actions/download-artifact@");
        String run = runs(f, REPORT);
        return !downloads.isEmpty() && downloads.stream().allMatch(s -> String.valueOf(with(s).get("path")).startsWith("${{ runner.temp }}/"))
                && run.contains("$RUNNER_TEMP") && run.contains("--out /") && run.contains("--reports /") && run.contains(":/repo:ro")
                && run.contains(">> \"$GITHUB_STEP_SUMMARY\"") && run.contains("-e GITHUB_BASE_REF") && run.contains("-e SDLC_PR_BODY");
    }

    private static boolean pinnedActions(Flow f) {
        List<String> all = new ArrayList<>();
        for (Map.Entry<String, Object> j : jobs(f).entrySet()) {
            Object reusable = Json.map(j.getValue()).get("uses");
            if (reusable != null) all.add(String.valueOf(reusable));
            for (Map<String, Object> s : steps(f, j.getKey())) if (s.containsKey("uses")) all.add(String.valueOf(s.get("uses")));
        }
        if (all.isEmpty() || !all.stream().allMatch(u -> PINNED.matcher(u).matches())) return false;
        return f.raw().stream().filter(l -> USES_LINE.matcher(l).matches()).allMatch(l -> VERSION.matcher(l).matches());
    }

    private static boolean bodyThroughEnv(Flow f) {
        List<String[]> strings = new ArrayList<>();
        strings(f.doc(), "", strings);
        boolean reaches = false;
        for (String[] kv : strings) {
            String key = kv[0], value = kv[1];
            if (key.endsWith("/run") && value.contains("${{")) return false;
            if (value.contains("pull_request.body") || value.contains("pull_request.title")) {
                if (!key.matches(".*/env/[A-Za-z_][A-Za-z0-9_]*")) return false;
                reaches |= key.startsWith("/jobs/" + REPORT + "/") && key.endsWith("/env/SDLC_PR_BODY") && value.equals("${{ github.event.pull_request.body }}");
            }
        }
        return reaches;
    }

    // Every string of the document with its path, list items as their index: /jobs/report/steps/3/env/SDLC_PR_BODY.
    private static void strings(Object node, String path, List<String[]> out) {
        if (node instanceof Map<?, ?> m) for (Map.Entry<?, ?> e : m.entrySet()) strings(e.getValue(), path + "/" + e.getKey(), out);
        else if (node instanceof List<?> l) for (int i = 0; i < l.size(); i++) strings(l.get(i), path + "/" + i, out);
        else if (node != null) out.add(new String[] {path, String.valueOf(node)});
    }

    private static Map<String, Object> jobs(Flow f) {
        return Json.map(f.doc().get("jobs"));
    }

    private static Map<String, Object> job(Flow f, String name) {
        return Json.map(jobs(f).get(name));
    }

    private static List<Map<String, Object>> steps(Flow f, String job) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object s : Json.list(job(f, job).get("steps"))) out.add(Json.map(s));
        return out;
    }

    private static List<Map<String, Object>> uses(Flow f, String job, String action) {
        return steps(f, job).stream().filter(s -> String.valueOf(s.getOrDefault("uses", "")).startsWith(action)).toList();
    }

    // The first step of the job that uses the action; with null, the step that runs the tool.
    private static Map<String, Object> step(Flow f, String job, String action) {
        for (Map<String, Object> s : steps(f, job)) {
            if (action == null ? String.valueOf(s.getOrDefault("run", "")).contains("docker run") : String.valueOf(s.getOrDefault("uses", "")).startsWith(action)) return s;
        }
        throw new IllegalStateException("no such step in " + job);
    }

    private static Map<String, Object> with(Map<String, Object> step) {
        return Json.map(step.get("with"));
    }

    private static String runs(Flow f, String job) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> s : steps(f, job)) if (s.get("run") != null) sb.append(s.get("run")).append('\n');
        return sb.toString();
    }

    private static Object copy(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> c = new LinkedHashMap<>();
            m.forEach((k, v) -> c.put(String.valueOf(k), copy(v)));
            return c;
        }
        if (o instanceof List<?> l) {
            List<Object> c = new ArrayList<>();
            for (Object v : l) c.add(copy(v));
            return c;
        }
        return o;
    }
}
