package sdlc.check;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.SafeOut;

/** Reviewer-supplied tests. Snapshot them before the project runs and use a separate, after-only checkout. */
final class Acceptance {
    private final Map<String, byte[]> tests = new LinkedHashMap<>();

    private ReviewPlan plan;
    private boolean strict;

    private Acceptance() {}

    static Acceptance load(String folder) {
        return load(folder, null);
    }

    static Acceptance load(String folder, String reviewPlan) {
        return load(folder, reviewPlan, false);
    }

    static Acceptance load(String folder, String reviewPlan, boolean strict) {
        if (strict && (folder == null || reviewPlan == null)) {
            throw ReviewPlan.invalid("--strict-review needs --acceptance DIR and --review-plan FILE");
        }
        if (reviewPlan != null && (folder == null || reviewPlan.isBlank() || reviewPlan.equals("true"))) {
            throw new UsageException("--review-plan FILE needs --acceptance DIR.");
        }
        if (folder == null) return null;
        if (folder.isBlank() || folder.equals("true")) throw new UsageException("--acceptance needs an external test directory.");
        Acceptance suite = new Acceptance();
        try {
            Path path = Path.of(folder);
            if (Files.isSymbolicLink(path)) throw new UsageException("The acceptance directory must not be a symbolic link: " + folder);
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new UsageException("Expected an acceptance directory: " + folder);
            Path root = path.toRealPath(), project = Ctx.root.toRealPath();
            if (root.startsWith(project) || project.startsWith(root) || ReviewPlan.viaRepository(path.toAbsolutePath(), project)) throw new UsageException("Keep the acceptance directory separate from the repository.");
            long bytes = 0;
            try (var paths = Files.walk(root)) {
                List<Path> entries = paths.limit(1026).sorted().toList();
                if (entries.size() > 1025) throw new UsageException("Acceptance directory exceeds 1024 entries.");
                for (Path p : entries) {
                    String file = root.relativize(p).toString().replace(java.io.File.separatorChar, '/');
                    if (file.isEmpty()) continue;
                    if (file.substring(file.lastIndexOf('/') + 1).matches("(?i)\\.git|node_modules") || file.contains("\\")) throw invalid(file);
                    if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) continue;
                    if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || !Integrity.isTestFile(file)) throw invalid(file);
                    try (var in = Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS)) {
                        byte[] content = in.readNBytes(10_000_001 - (int) bytes);
                        bytes += content.length;
                        if (bytes > 10_000_000) throw new UsageException("Acceptance tests exceed 10 MB.");
                        suite.tests.put(file, content);
                    }
                }
            }
            if (suite.tests.isEmpty()) throw new UsageException("The acceptance directory contains no tests.");
            if (reviewPlan != null) suite.plan = ReviewPlan.load(reviewPlan, suite.tests.keySet());
            suite.strict = strict;
            if (strict) suite.plan.requireStrictCoverage(suite.tests.keySet());
            return suite;
        } catch (IOException | java.io.UncheckedIOException e) {
            throw new UsageException("Cannot read acceptance tests: " + e.getMessage());
        }
    }

    private static UsageException invalid(String file) {
        return new UsageException("Expected only new, regular acceptance test files: " + file);
    }

    void requireNoFault() {
        if (plan.hasFault()) throw ReviewPlan.invalid("known faults are unavailable with an active mandate");
    }

    void preflight(Change change, List<Runner> runners) {
        try (Scratch copy = Scratch.of(change.head, "review-preflight")) {
            var groups = prepare(copy, runners);
            if (plan != null) plan.validate(copy.dir, runners, groups);
        } catch (IOException e) {
            throw ReviewPlan.invalid(e.getMessage());
        }
    }

    void overlay(Scratch copy) throws IOException {
        for (String file : tests.keySet()) {
            Path target = copy.dir.resolve(file).normalize();
            Path parent = target.getParent();
            if (parent == null || !parent.startsWith(copy.dir)) throw invalid(file);
            Path at = copy.dir;
            for (Path part : copy.dir.relativize(parent)) {
                at = at.resolve(part);
                if (Files.isSymbolicLink(at)) throw invalid(file);
            }
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new UsageException("Acceptance test would replace a project path: " + file);
            Files.createDirectories(parent);
            Files.write(target, tests.get(file), StandardOpenOption.CREATE_NEW);
        }
    }

    private Map<Runner, List<String>> prepare(Scratch copy, List<Runner> runners) throws IOException {
        overlay(copy);
        Map<Runner, List<String>> groups = new LinkedHashMap<>();
        for (String file : tests.keySet()) {
            Runner owner = runners.stream().filter(r -> r.runs(copy.dir, file)).findFirst()
                    .orElseThrow(() -> new UsageException("No supported runner for acceptance test: " + file));
            groups.computeIfAbsent(owner, key -> new ArrayList<>()).add(file);
        }
        return groups;
    }

    private ReviewPlan.Sample replay(Change change, List<Runner> runners, ReviewPlan.Requirement requirement,
            ReviewPlan.Fault fault, int timeout) {
        String file = requirement.file();
        try (Scratch copy = Scratch.of(change.head, "review-replay")) {
            if (fault != null) fault.apply(copy.dir, true);
            var group = prepare(copy, runners);
            Runner runner = group.entrySet().stream().filter(e -> e.getValue().contains(file)).findFirst().orElseThrow().getKey();
            long start = System.nanoTime();
            var run = runner.run(copy.dir, List.of(file), timeout).get(file);
            return new ReviewPlan.Sample(run, System.nanoTime() - start, run == null ? "no result" : run.problem());
        } catch (IOException | UsageException e) {
            return new ReviewPlan.Sample(null, 0, e.getMessage());
        }
    }

    record Result(boolean passed, Acceptance suite, Map<Runner, List<String>> groups, Map<String, Runner.FileRun> observed) {}

    boolean check(Change change, List<Runner> runners, int timeout, PrintStream out) {
        return run(change, runners, timeout, out).passed();
    }

    Result run(Change change, List<Runner> runners, int timeout, PrintStream out) {
        try (Scratch copy = Scratch.of(change.head, "acceptance")) {
            var groups = prepare(copy, runners);
            Map<String, Runner.FileRun> observed = new LinkedHashMap<>();
            Map<String, Long> initialTiming = new LinkedHashMap<>();
            boolean passed = true;
            for (var group : groups.entrySet()) {
                String only = groups.size() == 1 && group.getValue().size() == 1 ? group.getValue().get(0) : null;
                boolean timed = plan != null && only != null && plan.times(only);
                long start = timed ? System.nanoTime() : 0;
                var results = group.getKey().run(copy.dir, group.getValue(), timeout);
                if (timed) initialTiming.put(only, System.nanoTime() - start);
                for (String file : group.getValue()) {
                    Runner.FileRun run = results.get(file);
                    var state = MandateVerdict.outcome(run, file, "");
                    if (strict && state == MandateVerdict.State.SATISFIED && !ReviewPlan.strictClean(run)) {
                        state = MandateVerdict.State.UNKNOWN;
                    }
                    if (!strict || state == MandateVerdict.State.SATISFIED) observed.put(file, run);
                    boolean ok = state == MandateVerdict.State.SATISFIED;
                    passed &= ok;
                    String result = ok ? "PASS" : state == MandateVerdict.State.VIOLATED ? "FAIL" : "INCOMPLETE";
                    out.println("ACCEPTANCE | " + result + " | " + SafeOut.oneLine(file));
                    if (run == null) continue;
                    if (run.problem() != null) out.println("  " + SafeOut.oneLine(run.problem()));
                    for (var c : run.cases()) if (c.status() != JUnitXml.Status.PASSED || c.retried()) {
                        out.println("  " + SafeOut.oneLine(c.name()) + " | " + (c.retried() ? "RETRIED" : c.status()));
                    }
                }
            }
            if (plan != null) passed &= plan.report(observed, initialTiming,
                    (r, fault, bound) -> replay(change, runners, r, fault, bound), timeout, out);
            return new Result(passed, this, groups, observed);
        } catch (IOException e) {
            throw new UsageException("Cannot prepare acceptance tests: " + e.getMessage());
        }
    }
}
