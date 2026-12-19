package sdlc.workflow;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Work;
import sdlc.util.Http;
import sdlc.util.Json;

// One child issue per planned id under a parent: the tasks of a story, the component stories of an epic. Jira knows no "[T1] under
// PAY-100", so every child is read before any is created, an id with two children is refused, and each create is marked in the
// state before it is sent: a create whose answer was lost is not sent again while Jira's search may still lag behind it.
final class Children {
    private Children() {}

    // recorded: the key an earlier run of this workspace kept for the id, blank when none.
    record Plan(String id, String summary, String description, String recorded) {}

    record Result(Map<String, String> keys, Set<String> created, Map<String, List<IssueTracker.Issue>> tagged) {}

    interface Maker {
        String make(Plan p);
    }

    // The key of each plan's child, creating the missing ones; null after a refusal, with nothing created.
    static Result ensure(Workflow w, String parent, Pattern tag, List<Plan> plans, Map<String, Object> state, boolean anyway, Maker maker) {
        Map<String, List<IssueTracker.Issue>> tagged = tagged(w, parent, tag);
        Map<String, Object> creating = new LinkedHashMap<>(Json.map(state.get("creating")));
        Map<String, String> keys = new LinkedHashMap<>();
        List<Plan> make = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (Plan p : plans) {
            List<IssueTracker.Issue> found = tagged.getOrDefault(p.id(), List.of());
            String recorded = p.recorded().isEmpty() ? Work.str(creating.get(p.id())) : p.recorded();
            if (found.size() == 1) {
                keys.put(p.id(), found.get(0).key());
            } else if (found.size() > 1 && found.stream().anyMatch(i -> i.key().equals(recorded))) {
                // Not switched: the task's state and progress are kept under its key. Every workspace prints the same conflict.
                keys.put(p.id(), recorded);
                w.console.err(conflict(p.id(), parent, found));
                if (!recorded.equals(lowest(found).key())) w.console.err("This workspace keeps using " + recorded + ", under which its work on [" + p.id() + "] is recorded.");
            } else if (found.size() > 1) {
                problems.add("[" + p.id() + "] has " + found.size() + " children of " + parent + ": " + shown(found) + ". Take [" + p.id()
                        + "] out of the summary of each one that is not meant in Jira, then run again.");
            } else if (!recorded.isEmpty()) {
                // A key Jira confirms is used, --create-anyway or not: the flag is for what Jira cannot confirm.
                IssueTracker.Issue i = w.issues.find(recorded);
                if (i != null && parent.equals(i.parent()) && p.id().equals(id(tag, i.summary()))) {
                    keys.put(p.id(), recorded);
                } else if (anyway) {
                    make.add(p);
                } else {
                    problems.add("[" + p.id() + "] was created before as " + recorded + ", which " + (i == null ? "Jira does not have"
                            : !parent.equals(i.parent()) ? "is not a child of " + parent : "no longer starts with [" + p.id() + "]") + ". A person checks the children of " + parent
                            + " in Jira; if [" + p.id() + "] is not there, the person runs again with --create-anyway.");
                }
            } else if (creating.containsKey(p.id()) && !anyway) {
                problems.add("An earlier run began to create [" + p.id() + "] and got no answer from Jira: it may have been created, and Jira's search can lag behind."
                        + " A person checks the children of " + parent + " in Jira: if [" + p.id() + "] is there, run again later; if not, the person runs again with --create-anyway.");
            } else {
                make.add(p);
            }
        }
        if (!problems.isEmpty()) {
            w.console.err("Nothing created under " + parent + ":\n- " + String.join("\n- ", problems));
            return null;
        }
        Set<String> created = new LinkedHashSet<>();
        for (Plan p : make) {
            mark(parent, creating, p.id(), "");
            String key;
            try {
                key = maker.make(p);
            } catch (Http.ApiException e) {
                // Jira said no (400 a field, 403 a permission): nothing was created, so the mark goes. A timeout, 408, 429 or 5xx leaves it.
                if (e.status >= 400 && e.status < 500 && e.status != 408 && e.status != 429) unmark(parent, creating, p.id());
                throw e;
            }
            mark(parent, creating, p.id(), key);
            keys.put(p.id(), key);
            created.add(p.id());
        }
        if (!created.isEmpty()) tagged = converge(w, parent, tag, created, keys);
        state.remove("creating");
        return new Result(keys, created, tagged);
    }

    // Another workspace may have made the same child in the same moment, which no lock here can see: after creating, the children are
    // read again, and of two with one id every workspace takes the one with the lowest number.
    private static Map<String, List<IssueTracker.Issue>> converge(Workflow w, String parent, Pattern tag, Set<String> created, Map<String, String> keys) {
        Map<String, List<IssueTracker.Issue>> again = tagged(w, parent, tag);
        for (String id : created) {
            List<IssueTracker.Issue> all = again.getOrDefault(id, List.of());
            if (all.size() < 2) continue;
            keys.put(id, lowest(all).key());
            w.console.err(conflict(id, parent, all));
        }
        return again;
    }

    // The same words in every workspace that sees these children: the lowest number is kept.
    private static String conflict(String id, String parent, List<IssueTracker.Issue> all) {
        String keep = lowest(all).key();
        List<String> others = all.stream().map(IssueTracker.Issue::key).filter(k -> !k.equals(keep)).toList();
        return "CONFLICT: [" + id + "] has " + all.size() + " children of " + parent + ": " + shown(all) + ". Keep " + keep + ", the lowest number, as every workspace"
                + " does: a person closes " + String.join(", ", others) + " in Jira and takes [" + id + "] out of " + (others.size() == 1 ? "its summary" : "their summaries")
                + " (if " + keep + " is not the task, for example an old issue, take [" + id + "] out of " + keep + "'s summary instead).";
    }

    private static IssueTracker.Issue lowest(List<IssueTracker.Issue> all) {
        return all.stream().min(Comparator.comparingLong(i -> number(i.key()))).orElseThrow();
    }

    private static void unmark(String parent, Map<String, Object> creating, String id) {
        creating.remove(id);
        save(parent, creating);
    }

    // Each create is written down before it is sent, and its key as soon as it comes back: a run that stops in between leaves the mark.
    private static void mark(String parent, Map<String, Object> creating, String id, String key) {
        creating.put(id, key);
        save(parent, creating);
    }

    private static void save(String parent, Map<String, Object> creating) {
        Map<String, Object> saved = Work.state(parent);
        saved.put("creating", creating);
        Work.save(parent, saved);
    }

    private static Map<String, List<IssueTracker.Issue>> tagged(Workflow w, String parent, Pattern tag) {
        Map<String, List<IssueTracker.Issue>> out = new LinkedHashMap<>();
        for (IssueTracker.Issue i : w.issues.children(parent)) {
            String id = id(tag, i.summary());
            if (id != null) out.computeIfAbsent(id, k -> new ArrayList<>()).add(i);
        }
        return out;
    }

    private static String id(Pattern tag, String summary) {
        Matcher m = tag.matcher(summary);
        return m.find() ? m.group(1) : null;
    }

    private static long number(String key) {
        try {
            return Long.parseLong(key.substring(key.lastIndexOf('-') + 1));
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }

    private static String shown(List<IssueTracker.Issue> issues) {
        List<String> out = new ArrayList<>();
        for (IssueTracker.Issue i : issues) out.add(i.key() + " (" + i.status() + ")");
        return String.join(", ", out);
    }
}
