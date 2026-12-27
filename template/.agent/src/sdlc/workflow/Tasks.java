package sdlc.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    private static final Pattern QA = Pattern.compile("(?i)level\\W+(integration|e2e|end[- ]to[- ]end|contract|api)");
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
        return new ArrayList<>(tasksById(blockStorage(storage)).values());
    }

    static Map<String, Object> blockStorage(String storage) {
        for (String[] b : Markdown.codeBlocks(storage)) if (b[1].stripLeading().startsWith("# sdlc-tasks")) return Json.map(Yaml.parse(b[1]));
        throw new UsageException("the approved LLD page has no '# sdlc-tasks' code block");
    }

    public static List<Map<String, Object>> fromYaml(String yaml) {
        return new ArrayList<>(tasksById(Json.map(Yaml.parse(yaml))).values());
    }

    private static Map<String, Map<String, Object>> tasksById(Map<String, Object> block) {
        Object list = block.get("tasks");
        if (!(list instanceof List<?> l) || l.isEmpty()) throw new UsageException("'# sdlc-tasks' block needs a non-empty 'tasks:' list");
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Object o : l) {
            if (!(o instanceof Map<?, ?>)) throw new UsageException("each task must be a mapping with id, title, scope");
            Map<String, Object> task = Json.obj(o);
            String id = Work.str(task.get("id"));
            if (id.isBlank() || out.putIfAbsent(id, task) != null) throw new UsageException("every task needs a unique id (T1, T2 ...): " + task);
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
        if (!Ctx.cfg.workflow()) return w.console.fail(NONE);
        Approvals.Route route = w.approvals.route(story);
        if (route.unchecked()) return w.console.fail("Tasks NOT created. " + route.note());
        if (!route.note().isEmpty()) w.console.err(route.note());
        if (route.onePage()) w.console.out(story + " is a " + (route.small() ? "small " : "") + route.type() + ": it takes the one-page route (" + route.setting() + "), so no test design is needed.");
        boolean required = !route.onePage() && Ctx.cfg.str("gates.testDesign", "required").equals("required");
        var tests = required ? w.approvals.gate(story, "testDesign") : null;
        var design = w.approvals.gate(story, "lld", route);
        if (design == null || (required && tests == null)) return 1;
        Docs.Doc lld = design.doc();
        if (lld == null) throw new UsageException("no LLD found for " + story);
        Wiki.Page page = design.page();
        Map<String, Object> block = blockStorage(page.storage());
        var tasks = tasksById(block);
        boolean outgrown = route.onePage() && route.small() && SmallStory.outgrown(story, List.copyOf(tasks.values())) != null;
        if (route.onePage() && (outgrown || tasks.size() != 1 || !page.equals(w.wiki.page(lld.id())))) return w.console.fail("Tasks NOT created: the LLD of " + story + " changed while they were made. Run tasks create " + story + " again.");
        String lane = "";
        if (Lanes.enabled()) {
            List<List<String>> scopes = tasks.values().stream().map(t -> Work.strings(t.get("scope"))).toList();
            Lanes.Floor floor = Lanes.floor(w, story, scopes);
            List<String> problems = Lanes.problems(w, story, block, floor);
            if (!problems.isEmpty()) return w.console.fail("Tasks NOT created: the LLD does not fit its lane:\n- " + String.join("\n- ", problems));
            // problems already checked that this lane meets the floor.
            lane = Work.str(block.getOrDefault("lane", "patch")).strip();
            Store.write(Lanes.allowanceFile(story), Lanes.allowance(story, lane, floor));
            w.console.out("Contract changes this story may make: " + Ctx.rel(Lanes.allowanceFile(story)) + " (architects merge it first, in a pull request of its own: check-pr in CI reads it from the base branch)");
        }
        Map<String, Object> state = Work.state(story);
        if (!lane.isEmpty()) state.put("lane", lane);
        String newPage = DesignPage.changedBy(state, page);
        state.put("lld", DesignPage.taken(state, lld, page, w.clock.instant()));
        state.put("route", route.onePage() ? "one-page" : "full");
        state.remove(SmallStory.STATE);
        if (route.onePage() && route.small()) state.put(SmallStory.STATE, true);
        String scenarios = tests != null ? Markdown.toMarkdown(tests.page().storage())
                : route.onePage() ? "" : w.docs.testDesign(story, "QA scenarios");
        state.put("qaScenarios", qaScenarios(scenarios));
        Children.Result children = null;
        if (Ctx.cfg.bool("delivery.createSubtasks", true)) {
            // Keep the first Jira key recorded for each id, skipping local keys (STORY/T1).
            Map<String, String> plan = new LinkedHashMap<>();
            for (String id : tasks.keySet()) plan.put(id, null);
            Work.tasks(state).forEach((key, task) -> {
                if (Work.isKey(key) && Json.map(task).get("id") instanceof String id && plan.containsKey(id)) plan.putIfAbsent(id, key);
            });
            children = Children.ensure(w, story, TAG, plan, state, anyway, id -> {
                var t = tasks.get(id);
                String summary = "[" + id + "] " + t.get("title");
                String key = w.issues.createSubtask(story, summary, description(t, page));
                w.console.out("Created " + key + " " + summary);
                return key;
            });
            if (children == null) return 1;
        }
        for (var entry : tasks.entrySet()) {
            String id = entry.getKey();
            var t = entry.getValue();
            String key = children == null ? story + "/" + id : children.keys().get(id);
            if (children == null || !children.created().contains(id)) w.console.out("Exists  " + key + " [" + id + "] " + t.get("title"));
            Map<String, Object> ts = Work.taskState(state, key);
            ts.put("id", id);
            ts.put("title", t.get("title"));
            for (String field : List.of("scope", "scenarios", "acceptance", "dependsOn")) ts.put(field, Work.strings(t.get(field)));
            ts.putIfAbsent("status", "new");
        }
        Work.save(story, state);
        Work.setCurrent(story, "");
        if (!newPage.isEmpty()) w.console.out(newPage);
        Stops.approved(w, story, java.util.Arrays.asList(tests, design), tasks.size() + (tasks.size() == 1 ? " task is" : " tasks are") + " ready to start.");
        return w.console.done("\n" + tasks.size() + " task(s) for " + story + " from LLD v" + page.version() + (lane.isEmpty() ? "" : ", lane " + lane) + ". Start one with: java .agent/Sdlc.java task start <TASK-KEY>");
    }

    private static String description(Map<String, Object> t, Wiki.Page lld) {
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

    private static List<String> qaScenarios(String md) {
        List<String> out = new ArrayList<>();
        Matcher m = TS_LEVEL.matcher(md);
        while (m.find()) if (QA.matcher(m.group(2)).find()) out.add(m.group(1));
        return out;
    }

    private static final String NONE = "This project works without tasks (workflow.enabled: false in .agent/sdlc.yml): edit on a branch of its own, then run java .agent/Sdlc.java verify.";

    public int start(String taskKey) {
        if (!Ctx.cfg.workflow()) return w.console.fail(NONE);
        String story = storyOf(taskKey);
        if (story == null) throw new UsageException(taskKey + " is not a task of any story here. Run: java .agent/Sdlc.java tasks create <STORY>");
        String branch = Git.branch();
        if (!BranchRule.compiles()) return w.console.fail(BranchRule.broken());
        if (Ctx.cfg.isProtectedBranch(branch) || !names(branch, story)) {
            List<String> names = BranchRule.names(story);
            return w.console.fail(names.isEmpty() ? "Switch to the story's branch first. Its name contains " + story + " and matches git.branchPattern " + BranchRule.pattern() + "."
                    : "Switch to the story's branch first. Its name contains " + story + ", like " + BranchRule.forms(story) + ":\n  git switch -c " + names.get(0) + " origin/" + Ctx.cfg.baseBranch());
        }
        if (!BranchRule.ok(branch)) return w.console.fail(BranchRule.problem(branch));
        Map<String, Object> state = Work.state(story);
        if (!Ctx.cfg.str("gates.lld", "required").equals("off") && state.get("lld") instanceof Map<?, ?> lld) {
            Wiki.Page now = w.wiki.page(String.valueOf(lld.get("id")));
            if (!Approvals.hash(now.storage()).equals(lld.get("hash")))
                return w.console.fail("The LLD changed since the tasks were created (now v" + now.version() + "). Get it re-approved and run: java .agent/Sdlc.java tasks create " + story);
        }
        Map<String, Object> t = Work.taskState(state, taskKey);
        String stop = Loops.stopRefusal(story, taskKey, Work.list(t, "reviews"));
        if (!stop.isEmpty()) return w.console.fail(stop);
        // With one review for the whole story, after its last task, a dependency that is started is enough; with a review per task it must be approved.
        List<String> ready = Ctx.cfg.reviewEachTask() ? List.of("approved") : List.of("started", "approved");
        // Read each task at most once, stopping at the first unmet dependency in the requested order.
        Map<String, String> waiting = new LinkedHashMap<>();
        var remaining = Work.tasks(state).entrySet().iterator();
        for (String dep : Work.strings(t.get("dependsOn"))) {
            while (!waiting.containsKey(dep) && remaining.hasNext()) {
                var entry = remaining.next();
                var other = Json.obj(entry.getValue());
                if (other.get("id") instanceof String id && !ready.contains(Work.str(other.get("status")))) waiting.putIfAbsent(id, entry.getKey());
            }
            if (waiting.containsKey(dep))
                return w.console.fail(taskKey + " depends on " + dep + " (" + waiting.get(dep) + "), which is not " + (ready.size() == 1 ? "approved" : "started") + " yet.");
        }
        if (Lanes.enabled() && "cross-component".equals(state.get("lane"))) {
            String stale = Lanes.staleSlice(w, story);
            if (stale != null) return w.console.fail(stale);
        }
        if (Ctx.cfg.bool("tests.lockAcceptance", false) && !sdlc.core.Locks.hasStory(Ctx.root, story)) {
            return w.console.fail("QE has not locked " + story + "'s acceptance tests yet (tests.lockAcceptance): qa-verifier drafts them in .sdlc/" + story
                    + "/drafts/acceptance/, a QE person reviews and runs: java .agent/Sdlc.java tests lock " + story);
        }
        java.time.Instant now = w.clock.instant();
        TimeBudget.View time = TimeBudget.of(Ctx.cfg, story, state, now);
        String overBudget = TimeBudget.startRefusal(time, story, Work.str(t.get("status")));
        if (overBudget != null) return w.console.fail(overBudget);
        if (TimeBudget.recordStart(time, state, now)) time = TimeBudget.of(Ctx.cfg, state, now);
        if (!"approved".equals(t.get("status"))) t.put("status", "started");
        state.put("branch", branch);
        Work.save(story, state);
        Work.setCurrent(story, taskKey);
        Store.log("task", Store.map("action", "start", "story", story, "task", taskKey));
        Sync.Result jira = new Sync.Result();
        for (String key : List.of(taskKey, story)) {
            if (!Ctx.cfg.keyPattern().matcher(key).matches()) continue;
            try {
                w.sync.move(state, key, Ctx.cfg.str("jira.statuses.inProgress"), "OPEN".equals(Json.str(state, "pr.state")) ? IssueTracker.Cause.REWORK : IssueTracker.Cause.START, jira);
            } catch (RuntimeException e) {
                w.console.err("[sdlc] could not move " + key + " in Jira: " + e.getMessage());
            }
        }
        Work.save(story, state);
        jira.moved().forEach(w.console::out);
        jira.notes().forEach(w.console::err);
        w.console.out("Task " + taskKey + " [" + t.get("id") + "] " + t.get("title") + " started on " + branch + ".");
        w.console.out("Agents may edit only:\n  " + String.join("\n  ", Work.strings(t.get("scope"))));
        w.console.out("Acceptance criteria:\n  - " + String.join("\n  - ", Work.strings(t.get("acceptance"))));
        List<String> scenarios = Work.strings(t.get("scenarios"));
        if (!scenarios.isEmpty()) w.console.out("Test scenarios to link in " + Ctx.rel(Trace.linksFile(story)) + ": " + scenarios);
        if (!time.line().isEmpty()) w.console.out(time.line());
        if (!Ctx.cfg.reviewEachTask()) return w.console.done("Review: once for the whole story, after its last task (loops.review.each: story).");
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
        try {
            for (var d : sdlc.util.Fs.children(Ctx.work())) {
                if (java.nio.file.Files.exists(d.resolve("state.json")) && Work.tasks(Work.state(sdlc.util.Fs.name(d))).containsKey(taskKey)) return sdlc.util.Fs.name(d);
            }
        } catch (java.io.IOException | RuntimeException ignored) {
        }
        return null;
    }

    public int finish() {
        if (!Ctx.cfg.workflow()) return w.console.done(NONE);
        Map<String, Object> c = Work.current();
        String task = Work.str(c.get("task"));
        if (task.isBlank()) throw new UsageException("No task is active, so task finish has nothing to close. Start one with: java .agent/Sdlc.java task start <TASK>");
        String story = String.valueOf(c.getOrDefault("story", ""));
        Work.setCurrent(story, "");
        w.console.out("Task " + task + " closed locally; code edits need a started task again.");
        if (Work.isKey(story)) timeLine(story, Work.state(story));
        return 0;
    }

    public int list(String story) {
        if (!Ctx.cfg.workflow()) return w.console.done(NONE);
        if (story.isBlank()) story = Work.currentStory();
        if (story.isBlank()) throw new UsageException("usage: sdlc tasks list <STORY>");
        Map<String, Object> state = Work.state(story);
        if (Work.tasks(state).isEmpty()) return w.console.done(story + " has no tasks yet. Next: java .agent/Sdlc.java tasks create " + story + " (it needs the approved LLD).");
        Gates.summaryOf(state).forEach(w.console::out);
        timeLine(story, state);
        return 0;
    }

    private void timeLine(String story, Map<String, Object> state) {
        String line = TimeBudget.of(Ctx.cfg, story, state, w.clock.instant()).line();
        if (!line.isEmpty()) w.console.out(line);
    }
}
