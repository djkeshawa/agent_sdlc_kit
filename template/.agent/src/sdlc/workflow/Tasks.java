package sdlc.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.BranchRule;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.guard.FileRules;
import sdlc.util.Glob;
import sdlc.util.Json;
import sdlc.util.Markdown;
import sdlc.util.ShellWords;
import sdlc.util.Yaml;

public final class Tasks {
    private static final Pattern FENCED = Pattern.compile("(?s)```ya?ml\\s*\\n(#\\s*sdlc-tasks.*?)```");
    private static final Pattern TS_LEVEL = Pattern.compile("(?im)^#{2,4}\\s*(TS-[0-9]+)\\b.*?$((?:(?!^#{2,4}\\s*TS-).)*)", Pattern.DOTALL);
    private static final Pattern NOTE = Pattern.compile("\\s\\([^)]*\\)\\s*$");

    private final Workflow w;

    Tasks(Workflow w) {
        this.w = w;
    }

    public static List<Map<String, Object>> parse(String markdown) {
        Matcher m = FENCED.matcher(markdown);
        if (!m.find()) throw new UsageException("the LLD has no work breakdown: a ```yaml code block starting with '# sdlc-tasks' (see .agent/templates/lld.md)");
        return fromYaml(m.group(1));
    }

    public static List<Map<String, Object>> parseStorage(String storage) {
        return fromYaml(blockText(storage));
    }

    private static String blockText(String storage) {
        for (String[] b : Markdown.codeBlocks(storage)) if (b[1].stripLeading().startsWith("# sdlc-tasks")) return b[1];
        throw new UsageException("the approved LLD page has no '# sdlc-tasks' code block");
    }

    static Map<String, Object> blockStorage(String storage) {
        Object root = Yaml.parse(blockText(storage));
        return root instanceof Map<?, ?> ? Json.obj(root) : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> fromYaml(String yaml) {
        Object root = Yaml.parse(yaml);
        Object list = root instanceof Map<?, ?> r ? r.get("tasks") : null;
        if (!(list instanceof List<?> l) || l.isEmpty()) throw new UsageException("'# sdlc-tasks' block needs a non-empty 'tasks:' list");
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> t)) throw new UsageException("each task must be a mapping with id, title, scope");
            Map<String, Object> task = (Map<String, Object>) t;
            String id = Work.str(task.get("id"));
            if (id.isBlank() || !ids.add(id)) throw new UsageException("every task needs a unique id (T1, T2 ...): " + task);
            if (Work.str(task.get("title")).isBlank()) throw new UsageException(id + ": title is missing");
            List<String> scope = Work.strings(task.get("scope"));
            if (scope.isEmpty()) throw new UsageException(id + ": scope (allowed paths) is missing");
            for (String s : scope) {
                if (NOTE.matcher(s).find()) throw new UsageException(id + ": scope '" + s + "' ends with a note in brackets. A scope line is a path or a glob"
                        + " and nothing more: the guard compares it as written, so no file would match it. Remove the note.");
                if (tooBroad(s)) throw new UsageException(id + ": scope '" + s + "' is too broad or outside the repository (name at least "
                        + Ctx.cfg.num("guard.minScopeDepth", 2) + " folders before the first wildcard, e.g. " + scopeExample() + ")");
            }
            task.put("acceptance", lines(task.get("acceptance")));
            if (Work.strings(task.get("acceptance")).isEmpty()) throw new UsageException(id + ": acceptance criteria are missing");
            out.add(task);
        }
        return out;
    }

    // Acceptance criteria are text. YAML reads a list item with ': ' in it ("- then it has no node: import") as a map of one key:
    // such an item is put back as the text it was written as, so it is not shown as {then it has no node=import}.
    private static Object lines(Object acceptance) {
        if (!(acceptance instanceof List<?> l)) return acceptance;
        List<Object> out = new ArrayList<>();
        for (Object x : l) {
            if (x instanceof Map<?, ?> m && m.size() == 1) {
                Map.Entry<?, ?> e = m.entrySet().iterator().next();
                if (e.getValue() == null || e.getValue() instanceof String) {
                    out.add(e.getKey() + ":" + (e.getValue() == null ? "" : " " + e.getValue()));
                    continue;
                }
            }
            out.add(x);
        }
        return out;
    }

    public static boolean tooBroad(String scope) {
        int min = Ctx.cfg.num("guard.minScopeDepth", 2);
        for (String s : ShellWords.braces(scope)) {
            String n = Glob.normalize(s.strip());
            if (n.isEmpty() || n.startsWith("/") || n.startsWith("~") || n.matches("^[A-Za-z]:.*") || n.equals("..") || n.startsWith("../") || n.contains("/../")) return true;
            if (!FileRules.isGlob(n)) continue;
            int depth = 0;
            for (String seg : n.split("/")) {
                if (FileRules.isGlob(seg)) break;
                depth++;
            }
            if (depth < min) return true;
        }
        return false;
    }

    private static String scopeExample() {
        return Ctx.cfg.stack().startsWith("node") ? "src/refund/**" : "src/main/java/com/acme/refund/**";
    }

    private static final Pattern TAG = Pattern.compile("^\\[(T[0-9A-Za-z_-]+)\\]");

    public int create(String story) {
        return create(story, false);
    }

    // anyway: create a task again although an earlier create may have worked (--create-anyway, after a person checked Jira).
    public int create(String story, boolean anyway) {
        Approvals.Route route = w.approvals.route(story);
        if (!route.note().isEmpty()) w.console.err(route.note());
        if (route.onePage()) w.console.out(story + " is a " + route.type() + ": it takes the one-page route (gates.onePage), so no test design is needed.");
        boolean testDesign = route.onePage() || !Ctx.cfg.str("gates.testDesign", "required").equals("required") || w.approvals.gate(story, "testDesign");
        if (!w.approvals.gate(story, "lld") || !testDesign) return 1;
        Docs.Doc lld = w.docs.own(story, "lld", !route.listed());
        if (lld == null) throw new UsageException("no LLD found for " + story);
        Wiki.Page page = w.wiki.page(lld.id());
        List<Map<String, Object>> tasks = parseStorage(page.storage());
        if (route.onePage() && tasks.size() != 1) {
            w.console.err("Tasks NOT created: the LLD of " + story + " changed while they were made. Run tasks create " + story + " again.");
            return 1;
        }
        String lane = "";
        if (Lanes.enabled()) {
            Map<String, Object> block = blockStorage(page.storage());
            List<List<String>> scopes = new ArrayList<>();
            for (Map<String, Object> t : tasks) scopes.add(Work.strings(t.get("scope")));
            List<String> problems = Lanes.problems(w, story, block, scopes);
            if (!problems.isEmpty()) {
                w.console.err("Tasks NOT created: the LLD does not fit its lane:\n- " + String.join("\n- ", problems));
                return 1;
            }
            String declared = Work.str(block.getOrDefault("lane", "patch")).strip();
            Lanes.Floor floor = Lanes.floor(w, story, scopes);
            lane = Lanes.rank(declared) >= Lanes.rank(floor.lane()) ? declared : floor.lane();
            Store.write(Lanes.allowanceFile(story), Lanes.allowance(story, lane, floor));
            w.console.out("Contract changes this story may make: " + Ctx.rel(Lanes.allowanceFile(story)) + " (architects merge it first, in a pull request of its own: check-pr in CI reads it from the base branch)");
        }
        Map<String, Object> state = Work.state(story);
        if (!lane.isEmpty()) state.put("lane", lane);
        state.put("lld", Store.map("key", lld.key(), "id", page.id(), "version", page.version(), "hash", Approvals.hash(page.storage()), "url", page.url()));
        state.put("route", route.onePage() ? "one-page" : "full");
        state.put("qaScenarios", route.onePage() ? List.of() : qaScenarios(story));
        boolean subtasks = Ctx.cfg.bool("delivery.createSubtasks", true);
        Map<String, String> keys = new LinkedHashMap<>();
        Set<String> created = Set.of();
        if (subtasks) {
            List<Children.Plan> plans = new ArrayList<>();
            for (Map<String, Object> t : tasks) {
                String id = Work.str(t.get("id"));
                plans.add(new Children.Plan(id, "[" + id + "] " + t.get("title"), description(story, t, page), recorded(state, id)));
            }
            Children.Result r = Children.ensure(w, story, TAG, plans, state, anyway, p -> {
                String key = w.issues.createSubtask(story, p.summary(), p.description());
                w.console.out("Created " + key + " " + p.summary());
                return key;
            });
            if (r == null) return 1;
            keys = r.keys();
            created = r.created();
        }
        for (Map<String, Object> t : tasks) {
            String id = Work.str(t.get("id"));
            String key = subtasks ? keys.get(id) : story + "/" + id;
            if (!created.contains(id)) w.console.out("Exists  " + key + " [" + id + "] " + t.get("title"));
            Map<String, Object> ts = Work.taskState(state, key);
            ts.put("id", id);
            ts.put("title", t.get("title"));
            ts.put("scope", Work.strings(t.get("scope")));
            ts.put("scenarios", Work.strings(t.get("scenarios")));
            ts.put("acceptance", Work.strings(t.get("acceptance")));
            ts.put("dependsOn", Work.strings(t.get("dependsOn")));
            ts.putIfAbsent("status", "new");
        }
        Work.save(story, state);
        Work.setCurrent(story, "");
        w.console.out("\n" + tasks.size() + " task(s) for " + story + " from LLD v" + page.version() + (lane.isEmpty() ? "" : ", lane " + lane) + ". Start one with: java .agent/Sdlc.java task start <TASK-KEY>");
        return 0;
    }

    // The Jira key an earlier run kept for this id; a local id (STORY/T1, delivery.createSubtasks: false) is none.
    private static String recorded(Map<String, Object> state, String id) {
        for (Map.Entry<String, Object> e : Work.tasks(state).entrySet()) {
            if (Work.isKey(e.getKey()) && id.equals(Json.map(e.getValue()).get("id"))) return e.getKey();
        }
        return "";
    }

    private static String description(String story, Map<String, Object> t, Wiki.Page lld) {
        StringBuilder sb = new StringBuilder();
        sb.append("Created by sdlc from the approved LLD [").append(lld.title()).append(" v").append(lld.version()).append("|").append(lld.url()).append("].\n\n");
        sb.append("h3. Acceptance criteria\n");
        for (String a : Work.strings(t.get("acceptance"))) sb.append("* ").append(a).append('\n');
        List<String> sc = Work.strings(t.get("scenarios"));
        if (!sc.isEmpty()) sb.append("\nh3. Test scenarios\n").append(String.join(", ", sc)).append('\n');
        sb.append("\nh3. Allowed paths\n");
        for (String s : Work.strings(t.get("scope"))) sb.append("* {{").append(s).append("}}\n");
        return sb.toString();
    }

    private List<String> qaScenarios(String story) {
        List<String> out = new ArrayList<>();
        try {
            Docs.Doc td = w.docs.own(story, "testDesign");
            if (td == null) return out;
            String md = Markdown.toMarkdown(w.wiki.page(td.id()).storage());
            Matcher m = TS_LEVEL.matcher(md);
            while (m.find()) if (m.group(2).toLowerCase().matches("(?s).*level\\W+(integration|e2e|end[- ]to[- ]end|contract|api).*")) out.add(m.group(1));
        } catch (RuntimeException e) {
            w.console.err("[sdlc] could not read the test design for QA scenarios: " + e.getMessage());
        }
        return out;
    }

    public int start(String taskKey) {
        String story = storyOf(taskKey);
        if (story == null) throw new UsageException(taskKey + " is not a task of any story here. Run: java .agent/Sdlc.java tasks create <STORY>");
        String branch = Git.branch();
        if (!BranchRule.compiles()) {
            w.console.err(BranchRule.broken());
            return 1;
        }
        if (Ctx.cfg.isProtectedBranch(branch) || !names(branch, story)) {
            List<String> names = BranchRule.names(story);
            w.console.err(names.isEmpty() ? "Switch to the story's branch first. Its name contains " + story + " and matches git.branchPattern " + BranchRule.pattern() + "."
                    : "Switch to the story's branch first. Its name contains " + story + ", like " + BranchRule.forms(story) + ":\n  git switch -c " + names.get(0) + " origin/" + Ctx.cfg.baseBranch());
            return 1;
        }
        if (!BranchRule.ok(branch)) {
            w.console.err(BranchRule.problem(branch));
            return 1;
        }
        Map<String, Object> state = Work.state(story);
        if (!Ctx.cfg.str("gates.lld", "required").equals("off") && state.get("lld") instanceof Map<?, ?> lld) {
            Wiki.Page now = w.wiki.page(String.valueOf(lld.get("id")));
            if (!Approvals.hash(now.storage()).equals(lld.get("hash"))) {
                w.console.err("The LLD changed since the tasks were created (now v" + now.version() + "). Get it re-approved and run: java .agent/Sdlc.java tasks create " + story);
                return 1;
            }
        }
        Map<String, Object> t = Work.taskState(state, taskKey);
        // With one review for the whole story, after its last task, a dependency that is started is enough; with a review per task it must be approved.
        List<String> ready = Ctx.cfg.reviewEachTask() ? List.of("approved") : List.of("started", "approved");
        for (String dep : Work.strings(t.get("dependsOn"))) {
            for (Map.Entry<String, Object> e : Work.tasks(state).entrySet()) {
                if (dep.equals(Json.obj(e.getValue()).get("id")) && !ready.contains(Work.str(Json.obj(e.getValue()).get("status")))) {
                    w.console.err(taskKey + " depends on " + dep + " (" + e.getKey() + "), which is not " + (ready.size() == 1 ? "approved" : "started") + " yet.");
                    return 1;
                }
            }
        }
        if (Lanes.enabled() && "cross-component".equals(state.get("lane"))) {
            String stale = Lanes.staleSlice(w, story);
            if (stale != null) {
                w.console.err(stale);
                return 1;
            }
        }
        if (Ctx.cfg.bool("tests.lockAcceptance", false) && !sdlc.core.Locks.hasStory(Ctx.root, story)) {
            w.console.err("QE has not locked " + story + "'s acceptance tests yet (tests.lockAcceptance): qa-verifier drafts them in .sdlc/" + story
                    + "/drafts/acceptance/, a QE person reviews and runs: java .agent/Sdlc.java tests lock " + story);
            return 1;
        }
        java.time.Instant now = w.clock.instant();
        TimeBudget.View time = TimeBudget.of(Ctx.cfg, story, state, now);
        String overBudget = TimeBudget.startRefusal(time, story, Work.str(t.get("status")));
        if (overBudget != null) {
            w.console.err(overBudget);
            return 1;
        }
        if (TimeBudget.recordStart(time, state, now)) time = TimeBudget.of(Ctx.cfg, state, now);
        if (!"approved".equals(t.get("status"))) t.put("status", "started");
        state.put("branch", branch);
        Work.save(story, state);
        Work.setCurrent(story, taskKey);
        Store.log("task", Store.map("action", "start", "story", story, "task", taskKey));
        for (String key : List.of(taskKey, story)) {
            if (!Ctx.cfg.keyPattern().matcher(key).matches()) continue;
            try {
                if (w.issues.forward(key, Ctx.cfg.str("jira.statuses.inProgress"))) w.console.out(key + " -> " + Ctx.cfg.str("jira.statuses.inProgress"));
            } catch (RuntimeException e) {
                w.console.err("[sdlc] could not move " + key + " in Jira: " + e.getMessage());
            }
        }
        w.console.out("Task " + taskKey + " [" + t.get("id") + "] " + t.get("title") + " started on " + branch + ".");
        w.console.out("Agents may edit only:\n  " + String.join("\n  ", Work.strings(t.get("scope"))));
        w.console.out("Acceptance criteria:\n  - " + String.join("\n  - ", Work.strings(t.get("acceptance"))));
        if (!Work.strings(t.get("scenarios")).isEmpty()) w.console.out("Test scenarios to link in " + Ctx.rel(Trace.linksFile(story)) + ": " + Work.strings(t.get("scenarios")));
        if (!time.line().isEmpty()) w.console.out(time.line());
        if (!Ctx.cfg.reviewEachTask()) {
            w.console.out("Review: once for the whole story, after its last task (loops.review.each: story).");
            return 0;
        }
        String unreviewed = fewReviews(state, taskKey);
        if (!unreviewed.isEmpty()) w.console.out(unreviewed);
        return 0;
    }

    // A warning, no refusal: the tasks started before this one that have fewer review rounds than loops.review.min (the PR gate refuses them later).
    private static String fewReviews(Map<String, Object> state, String taskKey) {
        int min = Ctx.cfg.num("loops.review.min", 1);
        List<String> few = new ArrayList<>();
        for (Map.Entry<String, Object> e : Work.tasks(state).entrySet()) {
            Map<String, Object> other = Json.obj(e.getValue());
            if (e.getKey().equals(taskKey) || !List.of("started", "approved").contains(Work.str(other.get("status")))) continue;
            int rounds = Work.list(other, "reviews").size();
            if (rounds < min) few.add(e.getKey() + " [" + Work.str(other.get("id")) + "] has " + rounds + " of " + min + " review rounds");
        }
        return few.isEmpty() ? "" : "WARNING: " + String.join(", ", few) + " (loops.review.min): review it again before the pull request, which needs them.";
    }

    // The story's own key in the branch's name, not a longer key that holds it: PAY-10 is in feature/PAY-10-x, not in feature/PAY-100-x.
    static boolean names(String branch, String story) {
        return Pattern.compile("(?<![A-Za-z0-9])" + Pattern.quote(story) + "(?![0-9])").matcher(branch).find();
    }

    static String storyOf(String taskKey) {
        String cur = Work.currentStory();
        if (!cur.isEmpty() && Work.tasks(Work.state(cur)).containsKey(taskKey)) return cur;
        if (taskKey.contains("/")) return taskKey.substring(0, taskKey.indexOf('/'));
        try (var dirs = java.nio.file.Files.list(Ctx.work())) {
            for (java.nio.file.Path d : dirs.toList()) {
                if (java.nio.file.Files.exists(d.resolve("state.json")) && Work.tasks(Work.state(sdlc.util.Fs.name(d))).containsKey(taskKey)) return sdlc.util.Fs.name(d);
            }
        } catch (java.io.IOException | RuntimeException ignored) {
        }
        return null;
    }

    public int finish() {
        Map<String, Object> c = Work.current();
        String task = Work.str(c.get("task"));
        if (task.isBlank()) throw new UsageException("No task is active, so task finish has nothing to close. Start one with: java .agent/Sdlc.java task start <TASK>");
        Work.setCurrent(String.valueOf(c.getOrDefault("story", "")), "");
        w.console.out("Task " + task + " closed locally; code edits need a started task again.");
        timeLine(Work.str(c.get("story")));
        return 0;
    }

    public int list(String story) {
        if (story.isBlank()) story = Work.currentStory();
        if (story.isBlank()) throw new UsageException("usage: sdlc tasks list <STORY>");
        if (Work.tasks(Work.state(story)).isEmpty()) {
            w.console.out(story + " has no tasks yet. Next: java .agent/Sdlc.java tasks create " + story + " (it needs the approved LLD).");
            return 0;
        }
        for (String line : Gates.summary(story)) w.console.out(line);
        timeLine(story);
        return 0;
    }

    private void timeLine(String story) {
        if (!Work.isKey(story)) return;
        String line = TimeBudget.of(Ctx.cfg, story, Work.state(story), w.clock.instant()).line();
        if (!line.isEmpty()) w.console.out(line);
    }
}
