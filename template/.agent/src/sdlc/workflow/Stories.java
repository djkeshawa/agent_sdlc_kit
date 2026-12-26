package sdlc.workflow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.util.Json;

public final class Stories {
    static final Pattern PREFIX = Pattern.compile("^\\[([a-z0-9][a-z0-9._-]*)\\]");

    private final Workflow w;

    Stories(Workflow w) {
        this.w = w;
    }

    public int create(String epic) {
        return create(epic, false);
    }

    // anyway: create a story again although an earlier create may have worked (--create-anyway, after a person checked Jira).
    public int create(String epic, boolean anyway) {
        var solution = w.approvals.gate(epic, "solution");
        if (solution == null) return 1;
        Docs.Doc d = solution.doc();
        if (d == null) throw new UsageException("no solution design found for " + epic);
        if (!d.key().equals(epic)) throw new UsageException("the solution design belongs to " + d.key() + ", not " + epic + ": run stories create " + d.key());
        Wiki.Page page = solution.page();
        Solution s = Solution.parseStorage(page.storage());
        List<String> problems = s.problems(Catalog.load());
        if (!problems.isEmpty()) return w.console.fail("The approved solution design has problems; fix the page, get it approved again:\n- " + String.join("\n- ", problems));
        Map<String, Object> state = Work.state(epic);
        Map<String, Object> stories = Json.obj(state.computeIfAbsent("stories", k -> new LinkedHashMap<String, Object>()));
        String type = Ctx.cfg.str("jira.issueTypes.story", "Story");
        Map<String, String> plan = new LinkedHashMap<>(), createdHashes = new LinkedHashMap<>();
        for (String name : s.componentNames()) plan.put(name, Work.str(Json.map(stories.get(name)).get("key")));
        Children.Result r = Children.ensure(w, epic, PREFIX, plan, state, anyway, name -> {
            String slice = s.slice(name), hash = Solution.hashSlice(slice);
            String key = w.issues.createChild(epic, type, summary(s.components.get(name)), description(slice, hash, page));
            createdHashes.put(name, hash);
            w.console.out("Created " + key + " [" + name + "] slice " + hash);
            return key;
        });
        if (r == null) return 1;
        int changed = 0;
        for (String name : plan.keySet()) {
            boolean made = r.created().contains(name);
            String slice = made ? "" : s.slice(name);
            String hash = made ? createdHashes.get(name) : Solution.hashSlice(slice);
            String key = r.keys().get(name);
            Map<String, Object> rec = Json.obj(stories.computeIfAbsent(name, k -> new LinkedHashMap<String, Object>()));
            if (!made && !rec.isEmpty() && !hash.equals(rec.get("slice"))) {
                w.issues.commentOnce(key, Approvals.BOT_MARK + " Solution design v" + page.version() + " changed this story's slice (" + rec.get("slice") + " -> " + hash + "). "
                        + "Its LLD must be updated (solutionSlice: " + hash + ") and approved again before more tasks start.\n{noformat}" + slice + "{noformat}");
                w.console.out("Changed " + key + " [" + name + "] slice " + rec.get("slice") + " -> " + hash + " (commented: LLD must be re-approved)");
                changed++;
            } else if (!made) {
                w.console.out("Exists  " + key + " [" + name + "] slice " + hash);
            }
            rec.put("key", key);
            rec.put("slice", hash);
            rec.put("role", s.components.get(name).role());
        }
        int created = r.created().size();
        for (Map.Entry<String, List<IssueTracker.Issue>> e : r.tagged().entrySet()) {
            if (s.components.containsKey(e.getKey())) continue;
            for (IssueTracker.Issue i : e.getValue()) w.console.err("Note: " + i.key() + " [" + e.getKey() + "] is no longer in the solution design. A human decides whether to close it.");
        }
        state.put("solution", Store.map("id", page.id(), "version", page.version(), "hash", Approvals.hash(page.storage()), "url", page.url()));
        Work.save(epic, state);
        Stops.approved(w, epic, List.of(solution), plan.size() + (plan.size() == 1 ? " story is" : " stories are") + " ready for design.");
        w.console.out("\n" + plan.size() + " component stor" + (plan.size() == 1 ? "y" : "ies") + " for " + epic + " (" + created + " created, " + changed + " changed) from solution design v" + page.version() + ".");
        return w.console.done("Each team: java .agent/Sdlc.java docs pull <STORY>, then /design <STORY>. Progress: java .agent/Sdlc.java feature status " + epic);
    }

    private static String summary(Solution.Component c) {
        String s = "[" + c.name() + "] " + (c.change().isBlank() ? "change" : c.change());
        return s.length() > 240 ? s.substring(0, 237) + "..." : s;
    }

    private static String description(String slice, String hash, Wiki.Page page) {
        return "Created by sdlc from the approved solution design [" + page.title() + " v" + page.version() + "|" + page.url() + "].\n\n"
                + "h3. This component's slice\n{noformat}" + slice + "{noformat}\n\n"
                + "The LLD of this story carries {{solutionSlice: " + hash + "}} and {{lane: cross-component}} in its sdlc-tasks block. "
                + "Contracts: add or remove only what the slice provides; anything else is a solution change request.";
    }
}
