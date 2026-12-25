package sdlc.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.util.Http;
import sdlc.util.Json;

public final class Holdout {
    private static final Pattern TS = Pattern.compile("TS-[0-9]+");
    private static final Pattern TS_HEADING = Pattern.compile("(?m)^#{2,4}\\s*(TS-[0-9]+)[:.]?\\s+(.+?)\\s*$");
    private static final Pattern TS_BLOCK = Pattern.compile("(?ms)^#{2,4}\\s*(TS-[0-9]+)\\b.*?$(.*?)(?=^#{2,4}\\s|\\z)");
    private static final Pattern TS_SECTION = Pattern.compile("(?m)^(#{2,4})[ \\t]*TS-[0-9]+\\b[^\\n]*$");
    private static final Pattern TS_ANY = Pattern.compile("(?m)^#{2,4}[ \\t]*(TS-\\S*)");

    private static final Pattern VALID_ID = Pattern.compile("TS-[0-9]+[:.]?");
    private static final Pattern HELD = Pattern.compile("hold-?out\\W+(yes|true)");
    private static final Pattern HEADING = Pattern.compile("(?m)^(#{1,4})[ \\t]");

    private final Workflow w;

    Holdout(Workflow w) {
        this.w = w;
    }

    public record Result(String id, String title, String status) {}

    public int status(String story, String build) {
        if (story.isBlank()) story = Work.currentStory();
        if (story.isBlank()) throw new UsageException("usage: sdlc holdout status <STORY> [--build N]");
        String job = sdlc.util.Fs.stripTrailingSlashes(Ctx.cfg.str("holdout.jenkinsJob"));
        if (job.isBlank()) throw new UsageException("holdout.jenkinsJob is not set in .agent/sdlc.yml (QE's job that runs the hold-out tests)");
        if (Config.example(job) || Config.example(Ctx.cfg.str("ci.jenkins.url"))) throw new UsageException("holdout.jenkinsJob or ci.jenkins.url is still the shipped example address: a person must set both in .agent/sdlc.yml");
        if (!Ci.trustedJenkins(job)) throw new UsageException("holdout.jenkinsJob must be on ci.jenkins.url, so the Jenkins token goes nowhere else");
        String auth = Http.basic(Ctx.secret("JENKINS_USER", ""), Ctx.secret("JENKINS_TOKEN", ""));
        String b = build.isBlank() ? "lastCompletedBuild" : build.replaceAll("[^0-9]", "");
        Object report = Http.json("GET", job + "/" + b + "/testReport/api/json?tree=suites[cases[className,name,status]]", auth, null);
        Map<String, String> status = new TreeMap<>();
        int unnamed = 0;
        for (Object s : Json.list(Json.at(report, "suites"))) {
            for (Object c : Json.list(Json.at(s, "cases"))) {
                Matcher m = TS.matcher(Json.str(c, "className") + " " + Json.str(c, "name"));
                if (!m.find()) {
                    unnamed++;
                    continue;
                }
                String st = Json.str(c, "status");
                boolean ok = st.equals("PASSED") || st.equals("FIXED");
                boolean skipped = st.equals("SKIPPED");
                status.merge(m.group(), skipped ? "SKIPPED" : ok ? "PASS" : "FAIL", (x, y) -> x.equals("FAIL") || y.equals("FAIL") ? "FAIL" : x.equals("SKIPPED") || y.equals("SKIPPED") ? "SKIPPED" : "PASS");
            }
        }
        String md = w.docs.testDesign(story, "scenario titles");
        Map<String, String> titles = titles(md);
        List<String> marked = new ArrayList<>();
        Matcher block = TS_BLOCK.matcher(md);
        while (block.find()) if (marked(block.group(2))) marked.add(block.group(1));
        List<Result> results = new ArrayList<>();
        for (Map.Entry<String, String> e : status.entrySet()) results.add(new Result(e.getKey(), titles.getOrDefault(e.getKey(), ""), e.getValue()));
        List<String> missing = marked.stream().filter(id -> !status.containsKey(id)).toList();
        long pass = results.stream().filter(r -> r.status().equals("PASS")).count();
        StringBuilder sb = new StringBuilder("# Hold-out scenarios for " + story + "\n\nQE's job " + job + " build " + b
                + ". Only ids, titles and results are shown here: the hold-out tests and their inputs stay with QE.\n\n| Scenario | Title | Result |\n| --- | --- | --- |\n");
        for (Result r : results) sb.append("| ").append(r.id()).append(" | ").append(r.title()).append(" | ").append(r.status()).append(" |\n");
        for (String id : missing) sb.append("| ").append(id).append(" | ").append(titles.getOrDefault(id, "")).append(" | NOT RUN |\n");
        sb.append("\nHold-out: ").append(pass).append(" of ").append(results.size() + missing.size()).append(" scenario(s) pass");
        sb.append(Verify.current() ? ". Visible tests: the build passed for the current files (verify)." : ". Visible tests: not verified for the current files.");
        if (pass < results.size() + missing.size()) sb.append("\nA gap between visible and hold-out results means the code meets the tests it can see but not the requirement: review the failing scenarios' requirements, not the hidden tests.");
        if (unnamed > 0) sb.append("\n(").append(unnamed).append(" test(s) in the job name no TS-.. id and are not counted.)");
        sb.append('\n');
        Map<String, Object> state = Work.state(story);
        List<Object> rounds = Work.list(state, "holdout");
        rounds.add(Store.map("build", b, "pass", pass, "total", results.size() + missing.size(), "at", java.time.Instant.now().toString()));
        Work.save(story, state);
        Store.writeText(Work.storyDir(story).resolve("rounds").resolve("holdout-" + rounds.size() + ".md"), sb.toString());
        w.console.out(sb.toString());
        return pass == results.size() + missing.size() && !results.isEmpty() ? 0 : 1;
    }

    // The test design as the agents' read-only copy in .sdlc/<STORY>/sources has it: a scenario marked hold-out keeps its heading (id and
    // title, as the hold-out digest shows them); its text (level, steps, data) stays with QE. Its section ends at the next heading of its
    // own level or a higher one, so headings inside it go with it.
    public static String withoutHeldOut(String md) {
        return visible(md).text();
    }

    /** How many scenarios withoutHeldOut hides: counted by the same sections, so the two never disagree. */
    public static int count(String md) {
        return visible(md).hidden();
    }

    record Visible(String text, int hidden) {}

    static Visible visible(String md) {
        Matcher h = TS_SECTION.matcher(md), next = HEADING.matcher(md);
        StringBuilder sb = new StringBuilder();
        int copied = 0, from = 0, hidden = 0;
        while (h.find(from)) {
            boolean found = next.find(h.end());
            while (found && next.group(1).length() > h.group(1).length()) found = next.find();
            int end = found ? next.start() : md.length();
            from = h.end();
            if (!marked(md.substring(h.end(), end))) continue;
            sb.append(md, copied, h.start()).append(h.group()).append("\n\n- Hold-out: text kept from the implementer\n\n");
            copied = from = end;
            hidden++;
        }
        return new Visible(hidden == 0 ? md : sb.append(md, copied, md.length()).toString(), hidden);
    }

    /**
     * The ids of scenario headings that are not TS- and digits only (TS-08b, TS-8.1): the trace, the tasks and the gates read no other.
     * One colon or full stop behind the digits ("### TS-08: title") is no fault: every reader of the id stops at the digits.
     */
    public static List<String> badIds(String md) {
        Set<String> bad = new LinkedHashSet<>();
        Matcher h = TS_ANY.matcher(md);
        while (h.find()) if (!VALID_ID.matcher(h.group(1)).matches()) bad.add(h.group(1));
        return new ArrayList<>(bad);
    }

    /** The title of each scenario by its id, the first heading of an id counts; "### TS-08: title" is read like "### TS-08 title". */
    public static Map<String, String> titles(String md) {
        Map<String, String> titles = new LinkedHashMap<>();
        Matcher h = TS_HEADING.matcher(md);
        while (h.find()) titles.putIfAbsent(h.group(1), h.group(2));
        return titles;
    }

    private static boolean marked(String body) {
        return HELD.matcher(body.toLowerCase(java.util.Locale.ROOT)).find();
    }
}
