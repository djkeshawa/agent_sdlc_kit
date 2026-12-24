package sdlc.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.util.Json;
import sdlc.util.Proc;

public final class Work {
    public record Task(String key, String story, String id, String title, List<String> scope, List<String> scenarios, List<String> acceptance) {}

    private Work() {}

    private static final java.util.regex.Pattern KEY = java.util.regex.Pattern.compile("^[A-Z][A-Z0-9_]*-[0-9]+$");

    // Only a real Jira key, so a key from the command line can never point outside .sdlc.
    public static Path storyDir(String story) {
        if (!isKey(story)) throw new UsageException("'" + story + "' is not a Jira issue key (like PAY-123)");
        return Ctx.work(story);
    }

    public static boolean isKey(String s) {
        return s != null && KEY.matcher(s).matches();
    }

    public static Map<String, Object> current() {
        return Store.read(Ctx.work("current.json"));
    }

    /** The story in progress. Without the workflow there is none, also when an older one was left open. */
    public static String currentStory() {
        if (!Ctx.cfg.workflow()) return "";
        return String.valueOf(current().getOrDefault("story", ""));
    }

    public static void setCurrent(String story, String task) {
        Map<String, Object> c = Store.map("story", story, "task", task, "branch", Git.branch(), "since", java.time.Instant.now().toString());
        Store.write(Ctx.work("current.json"), c);
    }

    public static Map<String, Object> state(String story) {
        Map<String, Object> s = Store.read(storyDir(story).resolve("state.json"));
        s.putIfAbsent("story", story);
        s.putIfAbsent("tasks", new LinkedHashMap<String, Object>());
        s.putIfAbsent("qa", new ArrayList<Object>());
        s.putIfAbsent("ci", new ArrayList<Object>());
        return s;
    }

    public static void save(String story, Map<String, Object> state) {
        Store.write(storyDir(story).resolve("state.json"), state);
    }

    public static Map<String, Object> tasks(Map<String, Object> state) {
        return Json.obj(state.get("tasks"));
    }

    public static Map<String, Object> taskState(Map<String, Object> state, String key) {
        Map<String, Object> t = tasks(state);
        Object v = t.get(key);
        if (v instanceof Map<?, ?>) return Json.obj(v);
        Map<String, Object> fresh = new LinkedHashMap<>();
        fresh.put("reviews", new ArrayList<Object>());
        t.put(key, fresh);
        return fresh;
    }

    public static List<Object> list(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof List<?>) return Json.list(v);
        List<Object> l = new ArrayList<>();
        m.put(key, l);
        return l;
    }

    public static Task currentTask() {
        if (!Ctx.cfg.workflow()) return null;
        Map<String, Object> c = current();
        String story = String.valueOf(c.getOrDefault("story", ""));
        String key = String.valueOf(c.getOrDefault("task", ""));
        if (story.isEmpty() || key.isEmpty()) return null;
        // A task is active only on the branch it was started on; the story stays current, so its gates stay as strict.
        String branch = str(c.get("branch"));
        if (!branch.isEmpty() && !branch.equals(branchInUse())) return null;
        Map<String, Object> t = Json.obj(tasks(state(story)).getOrDefault(key, new LinkedHashMap<>()));
        if (t.isEmpty() || !"started".equals(t.get("status")) && !"approved".equals(t.get("status"))) return null;
        return toTask(story, key, t);
    }

    /** The branch the current story and its task were saved on, when that is not the branch in use; empty otherwise. */
    public static String savedOnOtherBranch() {
        String branch = str(current().get("branch"));
        return branch.isEmpty() || branch.equals(branchInUse()) ? "" : branch;
    }

    // A rebase detaches HEAD; git keeps the name of the branch it rebases in head-name. That name comes before the branch a CI system names
    // for a detached checkout (GITHUB_HEAD_REF, CHANGE_BRANCH), which Git.branch falls back to.
    static String branchInUse() {
        Proc head = Proc.run(Ctx.root, "git", "symbolic-ref", "--short", "-q", "HEAD");
        if (head.ok()) return head.out().trim();
        String rebased = rebasedBranch();
        return rebased.isEmpty() ? Git.branch() : rebased;
    }

    private static String rebasedBranch() {
        Proc p = Proc.run(Ctx.root, "git", "rev-parse", "--git-path", "rebase-merge/head-name", "--git-path", "rebase-apply/head-name");
        if (!p.ok()) return "";
        for (String f : p.out().strip().split("\\R")) {
            try {
                String name = Files.readString(Ctx.root.resolve(f.strip())).strip();
                if (name.startsWith("refs/heads/")) return name.substring("refs/heads/".length());
            } catch (IOException | RuntimeException e) {
            }
        }
        return "";
    }

    static Task toTask(String story, String key, Map<String, Object> t) {
        return new Task(key, story, str(t.get("id")), str(t.get("title")), strings(t.get("scope")), strings(t.get("scenarios")), strings(t.get("acceptance")));
    }

    public static List<String> strings(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> l) for (Object x : l) if (x != null && !x.toString().isBlank()) out.add(x.toString().trim());
        return out;
    }

    public static List<String> exact(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> l) for (Object x : l) if (x != null && !x.toString().isEmpty()) out.add(x.toString());
        return out;
    }

    public static String str(Object o) {
        return o == null ? "" : o.toString();
    }
}
