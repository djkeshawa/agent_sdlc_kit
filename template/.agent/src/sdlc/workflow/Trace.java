package sdlc.workflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.core.Work;

public final class Trace {
    private static final Pattern ROW = Pattern.compile("^\\|\\s*(TS-[0-9]+)\\s*\\|\\s*([^|]+?)\\s*\\|.*$");

    private Trace() {}

    static Path linksFile(String story) {
        return Ctx.root.resolve(Ctx.cfg.str("trace.dir", "docs/test-links") + "/" + story + ".md");
    }

    static Set<String> required(String story) {
        Set<String> out = new LinkedHashSet<>();
        for (Object t : Work.tasks(Work.state(story)).values()) {
            if (t instanceof Map<?, ?> m) out.addAll(Work.strings(m.get("scenarios")));
        }
        return out;
    }

    public static List<String> problems(String story) {
        return problems(story, required(story), new ArrayList<>());
    }

    private static List<String> problems(String story, Set<String> needed, List<String> exceptions) {
        List<String> out = new ArrayList<>();
        if (needed.isEmpty()) return out;
        Path links = linksFile(story);
        if (!Files.exists(links)) return List.of("no link file " + Ctx.rel(links) + " (one table row per test scenario)");
        record Link(String file, String test) {}
        Map<String, Link> rows = new LinkedHashMap<>();
        Map<String, Set<String>> pending = new LinkedHashMap<>();
        Map<String, Set<String>> missing = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(links)) {
                Matcher r = ROW.matcher(line.trim());
                if (!r.matches() || !needed.contains(r.group(1))) continue;
                String target = r.group(2).replace("`", "").trim();
                int hash = target.indexOf('#');
                String file = hash < 0 ? target : target.substring(0, hash).trim();
                String test = hash < 0 ? "" : target.substring(hash + 1).trim();
                rows.put(r.group(1), target.isBlank() ? null : new Link(file, test));
            }
            for (Link link : rows.values()) {
                if (link != null) pending.computeIfAbsent(link.file(), k -> new LinkedHashSet<>()).add(link.test());
            }
            for (String ts : needed) {
                Link link = rows.get(ts);
                if (link == null) {
                    out.add(ts + ": no row");
                    continue;
                }
                String file = link.file(), test = link.test();
                String lower = file.toLowerCase(Locale.ROOT);
                if (lower.startsWith("manual:") || lower.startsWith("other-repo:") || lower.startsWith("n/a:")) {
                    exceptions.add(ts);
                    continue;
                }
                // On first use check every distinct test in the suite. Retain only the missing names.
                Set<String> tests = pending.remove(file);
                if (tests != null) missing.put(file, missingTests(Ctx.root.resolve(file), tests));
                Set<String> absent = missing.get(file);
                if (absent == null) out.add(ts + ": test file " + file + " does not exist");
                else if (absent.contains(test)) out.add(ts + ": test '" + test + "' not found in " + file);
            }
        } catch (IOException e) {
            out.add("cannot read " + Ctx.rel(links) + ": " + e.getMessage());
        }
        return out;
    }

    private static Set<String> missingTests(Path file, Set<String> tests) throws IOException {
        if (!Files.isRegularFile(file)) return null;
        String body = Files.readString(file);
        tests.removeIf(name -> name.isEmpty() || mentions(body, name));
        return tests;
    }

    private static final Pattern BOUNDARY = Pattern.compile("\\b");
    private static final Pattern ARGUMENTS = Pattern.compile("\\s*\\(");

    private static boolean mentions(String body, String test) {
        // Look behind the candidate offset for the same word boundary as the whole-file expression.
        Matcher word = BOUNDARY.matcher(body).useTransparentBounds(true);
        Matcher args = ARGUMENTS.matcher(body);
        for (int i = body.indexOf(test); i >= 0; i = body.indexOf(test, i + 1)) {
            int end = i + test.length();
            if (i > 0 && end < body.length() && body.charAt(i - 1) == body.charAt(end) && "'\"`".indexOf(body.charAt(end)) >= 0) return true;
            if (args.region(end, body.length()).lookingAt() && word.region(i, body.length()).lookingAt()) return true;
        }
        return false;
    }

    public static int run(String story) {
        if (story.isBlank()) story = Work.currentStory();
        if (story.isBlank()) throw new UsageException("usage: sdlc trace <STORY>");
        Set<String> req = required(story);
        List<String> exceptions = new ArrayList<>();
        List<String> p = problems(story, req, exceptions);
        p.forEach(x -> System.out.println("MISSING " + x));
        if (!exceptions.isEmpty()) System.out.println("No local test link (manual, other-repo or n/a): " + exceptions);
        System.out.println(p.isEmpty() ? "TRACE OK: " + req.size() + " scenario link(s) for " + story + ". Test execution and assertions are not checked."
                : "TRACE FAILED (" + p.size() + ")");
        return p.isEmpty() ? 0 : 1;
    }
}
