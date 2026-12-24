package sdlc.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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

/** The limits of a small story on the one-page route: one task, and no API contract, security, build or database file. */
final class SmallStory {
    private SmallStory() {}

    // In the story's state: tasks create took it as a small story, so its real change is held to the limits too.
    static final String STATE = "smallStory";
    static final String LIMITS = "API contract, security, build or database file";

    private static final int MOST_NAMES = 2000;

    // What a file is a limit by: a glob of a setting, or a contract file of the catalog. except: a line of paths.fullRoute that takes files out again.
    // anyCase: a line of it in small letters takes any letter case.
    private record Rule(String glob, String from, boolean except, boolean anyCase) {
        static Rule fullRoute(String line) {
            boolean except = line.startsWith("!");
            String glob = except ? line.substring(1) : line;
            return new Rule(glob, "paths.fullRoute", except, glob.equals(glob.toLowerCase(Locale.ROOT)));
        }

        boolean takes(String path) {
            return Glob.any(List.of(glob), path) || anyCase && Glob.any(List.of(glob), path.toLowerCase(Locale.ROOT));
        }
    }

    private static List<Rule> rules(Catalog... catalogs) {
        List<Rule> out = new ArrayList<>();
        for (String line : Ctx.cfg.list("paths.fullRoute")) out.add(Rule.fullRoute(line));
        for (String glob : Ctx.cfg.list("paths.ask")) out.add(new Rule(glob, "paths.ask", false, false));
        String from = "a contract of " + Ctx.cfg.str("catalog.file", "catalog-info.yaml");
        for (Catalog c : catalogs) {
            // A catalog that cannot be read names no contract: without this a contract file would pass as any other.
            if (!c.problems.isEmpty()) throw new UsageException(c.problems.get(0));
            for (String file : c.contractFiles()) out.add(new Rule(file, from, false, false));
        }
        return out;
    }

    // In the order of the lines. The lines of paths.fullRoute come first, so an exception takes out no file of paths.ask and no contract of the catalog.
    private static String limit(List<Rule> rules, String path) {
        String from = null;
        for (Rule r : rules) if (r.except() == (from != null) && r.takes(path)) from = r.except() ? null : r.from();
        return from;
    }

    static boolean needsTestDesign() {
        return Ctx.cfg.str("gates.testDesign", "required").equals("required");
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
            for (String word : spelled(scope)) {
                for (String path : named(word)) {
                    String from = limit(rules, path);
                    if (from != null) return scope + " (" + from + ")";
                }
            }
            for (Rule r : rules) if (!r.except() && !wild(r.glob()) && Glob.any(List.of(scope), r.glob()) && limit(rules, r.glob()) != null) return r.glob() + " (" + r.from() + ", in its scope " + scope + ")";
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

    // The names of a scope with braces, as Glob reads them, and so the guard: {a} is a, a range is no range, and braces may stand in braces.
    private static List<String> spelled(String scope) {
        List<String> open = new ArrayList<>(List.of(Glob.normalize(scope))), out = new ArrayList<>();
        while (!open.isEmpty()) {
            String s = open.remove(open.size() - 1);
            int start = s.indexOf('{'), depth = 0, from = start + 1;
            if (start < 0) {
                out.add(s);
                if (out.size() > MOST_NAMES) throw new UsageException("the scope " + scope + " spells out more than " + MOST_NAMES + " names");
                continue;
            }
            List<String> parts = new ArrayList<>();
            int end = -1;
            for (int i = start; i < s.length() && end < 0; i++) {
                char c = s.charAt(i);
                if (c == '{') depth++;
                else if (c == '}' && --depth == 0) end = i;
                if (end == i || c == ',' && depth == 1) {
                    parts.add(s.substring(from, i));
                    from = i + 1;
                }
            }
            if (end < 0) throw new UsageException("the scope " + scope + " opens a brace that it does not close");
            for (String p : parts) open.add(s.substring(0, start) + p + s.substring(end + 1));
        }
        return out;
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
        String wayOut = needsTestDesign() ? "the story needs an approved test design (/test-design " + story + ")"
                : "the story takes the full route once its page names that file in the scope of the task and is published and approved again";
        return hits.isEmpty() ? null : SafeOut.oneLine(story + " took the one-page route as a small story, but its change touches " + String.join(", ", hits)
                + ". The one-page route takes no " + LIMITS + ": " + wayOut + ", then java .agent/Sdlc.java tasks create " + story + ".");
    }

    private static Catalog catalogAt(String commit) {
        String text = Trusted.read(commit, Fs.relative(Ctx.root, Catalog.file()));
        return Catalog.parse(text == null ? "" : text);
    }

    // Without renames git lists both names of a moved file. A contract counts by the catalog of this branch, as committed, and by the one it started from.
    private static List<String> hits(String base) {
        Proc start = Proc.run(Ctx.root, "git", "merge-base", base, "HEAD");
        if (!start.ok()) throw new UsageException("no commit in common with it here: run git fetch origin");
        List<Rule> rules = rules(catalogAt("HEAD"), catalogAt(start.out().strip()));
        Map<String, String> found = new LinkedHashMap<>();
        // A submodule counts whatever .gitmodules, which the change itself can write, says of it.
        Proc.Raw names = Proc.raw(Ctx.root, null, 120, "git", "diff", "--name-only", "-z", "--no-renames", "--ignore-submodules=none", base + "...HEAD");
        if (names.code() != 0) throw new UsageException("git diff failed (exit " + names.code() + ")");
        for (String file : GitQuote.names(names.out())) {
            String from = limit(rules, file);
            if (from != null) found.put(file, from);
        }
        return found.entrySet().stream().map(e -> e.getKey() + " (" + e.getValue() + ")").toList();
    }
}
