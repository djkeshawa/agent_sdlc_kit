package sdlc.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import sdlc.check.Change;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Trusted;
import sdlc.core.UsageException;
import sdlc.core.Work;
import sdlc.util.Fs;
import sdlc.util.GitQuote;
import sdlc.util.Glob;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.util.SafeOut;
import sdlc.util.ShellWords;

/** The limits of a small story on the one-page route: one task, and no API contract, security, build or database file. */
final class SmallStory {
    private SmallStory() {}

    // In the story's state: tasks create took it as a small story, so its real change is held to the limits too.
    static final String STATE = "smallStory";
    static final String LIMITS = "API contract, security, build or database file";

    // What a file is a limit by: a glob of a setting, or a contract file of the catalog.
    private record Rule(String glob, String from) {
        boolean takes(String path) {
            return Glob.any(List.of(glob), path);
        }
    }

    private static List<Rule> rules(Catalog... catalogs) {
        List<Rule> out = new ArrayList<>();
        for (String setting : List.of("paths.fullRoute", "paths.ask")) for (String glob : Ctx.cfg.list(setting)) out.add(new Rule(glob, setting));
        String from = "a contract of " + Ctx.cfg.str("catalog.file", "catalog-info.yaml");
        for (Catalog c : catalogs) {
            // A catalog that cannot be read names no contract: without this a contract file would pass as any other.
            if (!c.problems.isEmpty()) throw new UsageException(c.problems.get(0));
            for (String file : c.contractFiles()) out.add(new Rule(file, from));
        }
        return out;
    }

    private static String limit(List<Rule> rules, String path) {
        for (Rule r : rules) if (r.takes(path)) return r.from();
        return null;
    }

    /** Why these tasks are not a small story's, to follow "KEY is a Story, but "; null when they are. */
    static String outgrown(String story, List<Map<String, Object>> tasks) {
        if (tasks.size() != 1) return "its LLD has " + tasks.size() + " tasks. The one-page route takes exactly one";
        Map<String, Object> task = tasks.get(0);
        String id = Work.str(task.get("id"));
        Set<String> made = new LinkedHashSet<>();
        for (Object t : Work.tasks(Work.state(story)).values()) made.add(Work.str(Json.map(t).get("id")));
        made.removeAll(List.of(id, ""));
        if (!made.isEmpty()) return "its LLD names task " + id + " after " + String.join(", ", made) + " was made. The one-page route takes exactly one";
        String hit = scopeHit(Work.strings(task.get("scope")));
        return hit == null ? null : "task " + id + " may change " + hit + ". The one-page route takes no " + LIMITS;
    }

    // Both ways: a scope that names a limit file, there or not yet, and the files here that the scope takes.
    private static String scopeHit(List<String> scopes) {
        List<Rule> rules = rules(Catalog.own());
        for (String scope : scopes) {
            for (String word : ShellWords.braces(scope)) {
                for (String path : named(Glob.normalize(word.strip()))) {
                    String from = limit(rules, path);
                    if (from != null) return scope + " (" + from + ")";
                }
            }
            for (Rule r : rules) if (!wild(r.glob()) && Glob.any(List.of(scope), r.glob())) return r.glob() + " (" + r.from() + ", in its scope " + scope + ")";
        }
        var taken = Glob.matching(scopes);
        for (String file : here()) {
            String from = taken.test(file) ? limit(rules, file) : null;
            if (from != null) return SafeOut.oneLine(file) + " (" + from + ", in its scope " + scopes.stream().filter(s -> Glob.any(List.of(s), file)).findFirst().orElse("") + ")";
        }
        return null;
    }

    private static boolean wild(String glob) {
        return glob.indexOf('*') >= 0 || glob.indexOf('?') >= 0 || glob.indexOf('{') >= 0;
    }

    // The path a scope spells out. A wildcard stands for a plain name or for nothing: what it takes beyond that shows in the files here, and in the change.
    private static Set<String> named(String scope) {
        Set<String> out = new LinkedHashSet<>();
        for (String folders : List.of("", "x/")) for (String name : List.of("x", "")) {
            out.add(scope.replace("**/", folders).replace("**", name).replace("*", name).replace("?", "x"));
        }
        return out;
    }

    // Tracked files, and new ones git does not ignore.
    private static List<String> here() {
        Proc.Raw files = Proc.raw(Ctx.root, null, 120, "git", "ls-files", "-z", "-c", "-o", "--exclude-standard");
        if (files.code() != 0) throw new UsageException("git ls-files failed (exit " + files.code() + ")");
        return GitQuote.names(files.out());
    }

    static boolean isSmall(String story) {
        return !story.isEmpty() && Verify.onePage(story) && Boolean.TRUE.equals(Work.state(story).get(STATE));
    }

    /** Why the change on this branch is more than a small story may make, with the way out; null when it is not, or the story is on another route. */
    static String refusal(String story) {
        if (!isSmall(story)) return null;
        String base = "";
        Set<String> hits = new TreeSet<>();
        try {
            // As the proof of the one-page route: against the project's base as fetched, which no CI variable or local branch moves.
            base = Change.projectBaseName();
            String ref = "refs/remotes/" + base;
            hits.addAll(Git.withoutReplacements(() -> hits(ref)));
        } catch (RuntimeException e) {
            return SafeOut.oneLine("the change of " + story + " could not be compared" + (base.isEmpty() ? "" : " with " + base) + ", so it is not known to be a small story's: " + e.getMessage());
        }
        return hits.isEmpty() ? null : SafeOut.oneLine(story + " took the one-page route as a small story, but its change touches " + String.join(", ", hits)
                + ". The one-page route takes no " + LIMITS + ": the story needs an approved test design (/test-design " + story + "), then java .agent/Sdlc.java tasks create " + story + ".");
    }

    // Without renames git lists both names of a moved file. A contract counts by the catalog the branch started from too.
    private static List<String> hits(String base) {
        Proc start = Proc.run(Ctx.root, "git", "merge-base", base, "HEAD");
        if (!start.ok()) throw new UsageException("no commit in common with it here: run git fetch origin");
        String before = Trusted.read(start.out().strip(), Fs.relative(Ctx.root, Catalog.file()));
        List<Rule> rules = rules(Catalog.own(), Catalog.parse(before == null ? "" : before));
        Map<String, String> found = new LinkedHashMap<>();
        for (String file : Git.changes(base + "...HEAD").all()) {
            String from = limit(rules, file);
            if (from != null) found.put(file, from);
        }
        return found.entrySet().stream().map(e -> e.getKey() + " (" + e.getValue() + ")").toList();
    }
}
