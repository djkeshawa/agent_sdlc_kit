package sdlc.workflow;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.util.Digests;
import sdlc.util.Http;
import sdlc.util.Json;

public final class Mistakes {
    // One log per round. Every event belongs to the commit recorded for that round.
    private final String story;
    final String head, commit;

    Mistakes(String story) {
        this(story, Git.head());
    }

    Mistakes(String story, String head) {
        this.story = story;
        this.head = head;
        commit = head.substring(0, Math.min(7, head.length()));
    }

    void found(String task, String source, int round, String category, String location, String summary) {
        String id = source + ":" + Digests.sha256(story + task + source + summary.trim().toLowerCase()).substring(0, 10);
        Store.log("mistakes", Store.map("event", "found", "id", id, "story", story, "task", task, "source", source, "round", round,
                "category", category, "location", location, "summary", summary, "commit", commit));
    }

    // A story review closes findings in task order, then the story's own review findings.
    int reviewed(List<String> tasks, boolean wholeStory) {
        Map<String, List<Map<String, Object>>> byTask = new HashMap<>();
        for (var m : open()) {
            if (m.get("task") instanceof String task) byTask.computeIfAbsent(task, k -> new ArrayList<>()).add(m);
        }
        int n = 0;
        for (String task : tasks) n += fix(byTask.remove(task), List.of("review", "qa", "ci", "sonar"));
        return wholeStory ? n + fix(byTask.get(story), List.of("review")) : n;
    }

    void fixAll(List<String> sources) {
        fix(open(), sources);
    }

    private int fix(Collection<Map<String, Object>> mistakes, List<String> sources) {
        if (mistakes == null) return 0;
        int n = 0;
        for (var m : mistakes) {
            if (!sources.contains(String.valueOf(m.get("source")))) continue;
            Store.log("mistakes", Store.map("event", "fixed", "id", m.get("id"), "story", story, "task", m.get("task"), "source", m.get("source"), "fixedIn", commit));
            n++;
        }
        return n;
    }

    private Collection<Map<String, Object>> open() {
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> e : Store.readLog("mistakes")) {
            if (!story.equals(e.get("story"))) continue;
            String id = String.valueOf(e.get("id"));
            if ("found".equals(e.get("event"))) byId.put(id, e);
            if ("fixed".equals(e.get("event"))) byId.remove(id);
        }
        return byId.values();
    }

    public static int retro(IssueTracker issues, String story, boolean comment) {
        List<Map<String, Object>> all = Store.readLog("mistakes").stream().filter(e -> story.isEmpty() || story.equals(e.get("story"))).toList();
        Map<String, Integer> bySource = new TreeMap<>();
        Map<String, Integer> byCategory = new TreeMap<>();
        Map<String, String> fixedIn = new LinkedHashMap<>();
        List<Map<String, Object>> found = new ArrayList<>();
        for (Map<String, Object> e : all) {
            if ("found".equals(e.get("event"))) {
                found.add(e);
                bySource.merge(String.valueOf(e.get("source")), 1, Integer::sum);
                String cat = String.valueOf(e.getOrDefault("category", ""));
                if (!cat.isBlank() && !cat.equals("null")) byCategory.merge(cat, 1, Integer::sum);
            } else if ("fixed".equals(e.get("event"))) {
                fixedIn.put(String.valueOf(e.get("id")), String.valueOf(e.get("fixedIn")));
            }
        }
        List<Map<String, Object>> decisions = Store.readLog("guard-decisions").stream().filter(e -> story.isEmpty() || story.equals(e.get("story"))).toList();
        List<String> refusals = reasons(decisions, "DENY"), unanswered = reasons(decisions, "UNANSWERED");
        StringBuilder sb = new StringBuilder();
        sb.append("Retro for ").append(story.isEmpty() ? "all stories" : story).append('\n');
        sb.append("Mistakes found: ").append(found.size()).append(", fixed: ").append(found.stream().filter(f -> fixedIn.containsKey(String.valueOf(f.get("id")))).count())
                .append(", hook refusals: ").append(refusals.size()).append(", questions nobody could answer: ").append(unanswered.size()).append('\n');
        sb.append("By source: ").append(bySource).append('\n');
        if (!byCategory.isEmpty()) sb.append("By rule/category: ").append(byCategory).append('\n');
        if (!story.isEmpty()) {
            sb.append("Loops:\n");
            for (String line : Gates.summary(story)) sb.append("  ").append(line).append('\n');
        }
        sb.append("\nDetails:\n");
        for (Map<String, Object> f : found) {
            String fix = fixedIn.get(String.valueOf(f.get("id")));
            sb.append(String.format("- [%s r%s] %s %s %s -> %s%n", f.get("source"), Json.str(f, "round"), f.getOrDefault("task", ""), loc(f), f.get("summary"),
                    fix == null ? "OPEN" : "fixed in " + fix));
        }
        grouped(sb, "Hook refusals (what agents tried):", refusals);
        grouped(sb, "Questions nobody could answer (refused: no person was there, or the agent's program cannot ask):", unanswered);
        System.out.println(sb);
        if (comment && !story.isEmpty()) issues.comment(story, Approvals.BOT_MARK + " Retro\n{noformat}\n" + sb + "{noformat}", false);
        return 0;
    }

    private static List<String> reasons(List<Map<String, Object>> decisions, String kind) {
        return decisions.stream().filter(e -> kind.equals(e.get("decision"))).map(e -> String.valueOf(e.get("reason"))).toList();
    }

    private static void grouped(StringBuilder sb, String title, List<String> reasons) {
        if (reasons.isEmpty()) return;
        Map<String, Integer> counts = new TreeMap<>();
        for (String reason : reasons) counts.merge(Http.abbreviate(reason, 80), 1, Integer::sum);
        sb.append('\n').append(title).append('\n');
        counts.forEach((k, v) -> sb.append("- ").append(v).append("x ").append(k).append('\n'));
    }

    private static String loc(Map<String, Object> f) {
        Object l = f.get("location");
        return l == null || l.toString().isBlank() || l.toString().equals("null") ? "" : "(" + l + ")";
    }
}
