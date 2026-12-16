package sdlc.check;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import sdlc.check.JUnitXml.Case;
import sdlc.check.JUnitXml.Status;
import sdlc.check.MandateVerdict.State;
import sdlc.check.Runner.FileRun;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Json;
import sdlc.util.SafeOut;

record ReviewPlan(List<Requirement> requirements) {
    private static final int PLAN_BYTES = 65_536;
    private static final int SOURCE_BYTES = 1_000_000;
    private static final int EXTRA_TIMEOUT = 120;
    // An aggregate failure can contain runtime errors that these reports do not classify individually.
    private static final Set<String> ASSERTIONS = Set.of("AssertionError", "java.lang.AssertionError", "org.opentest4j.AssertionFailedError",
            "org.junit.ComparisonFailure", "org.junit.internal.ArrayComparisonFailure",
            "junit.framework.AssertionFailedError", "junit.framework.ComparisonFailure");

    private static final String TEST_SIDE = "a test or test helper", IN_GENERATED = "in a generated or dependency folder";
    private static final Set<String> GENERATED = Set.of("node_modules", "vendor", "deps", "dependencies", "target", "dist", "out", "build", "coverage");
    private static final Set<String> TEST_FOLDERS = Set.of("test", "tests", "__tests__", "__mocks__", "fixtures");
    private static final Set<String> TOOL_FOLDERS = Set.of("scripts", "config", "configs");
    private static final Set<String> TEST_WORDS = Set.of("test", "spec");
    // Matched as whole dot- or dash-separated words: jest.config.js and jest-setup.ts, never latest.js or rebuild.js.
    private static final Set<String> TOOL_WORDS = Set.of("config", "setup", "build", "gulpfile", "gruntfile", "webpack", "rollup", "vite",
            "jest", "babel", "eslint", "postcss", "tailwind");

    record Requirement(String id, String file, String name, Fault fault, long budgetMs) {}

    record Fault(String file, String find, String replace) {
        void apply(Path root, boolean write) throws IOException {
            Path target = inside(root, file, "known-fault source " + file);
            String original = read(target, SOURCE_BYTES);
            int at = original.indexOf(find);
            if (at < 0 || original.indexOf(find, at + 1) >= 0) {
                throw invalid("known fault in " + file + " needs exactly one literal match");
            }
            if (write) Files.writeString(target, original.substring(0, at) + replace + original.substring(at + find.length()),
                    StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.WRITE,
                    java.nio.file.StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        }
    }

    static ReviewPlan load(String value, Set<String> tests) {
        try {
            Path p = external(Path.of(value), "review plan"), repo = Ctx.root.toRealPath();
            if (p.startsWith(repo) || viaRepository(Path.of(value).toAbsolutePath(), repo)) {
                throw invalid("keep the review plan outside the repository");
            }
            return parse(read(p, PLAN_BYTES), tests);
        } catch (IOException | IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
    }

    static ReviewPlan forComparison(String value) throws IOException {
        return parse(read(external(Path.of(value), "review plan"), PLAN_BYTES), null);
    }

    static ReviewPlan parse(String json, Set<String> tests) {
        try {
            Map<String, Object> root = fields(Json.parseStrict(json), Set.of("version", "requirements"));
            if (!(root.get("version") instanceof Double n) || n != 1) throw invalid("version must be 1");
            Map<String, Object> specs = Json.obj(root.get("requirements"));
            if (specs.isEmpty() || specs.size() > 32) throw invalid("declare 1 to 32 requirements");
            List<Requirement> requirements = new ArrayList<>();
            int extras = 0;
            for (var entry : specs.entrySet()) {
                String id = entry.getKey();
                if (!id.matches("[A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+") || id.length() > 48) throw invalid("invalid requirement ID " + id);
                var spec = fields(entry.getValue(), Set.of("file", "case", "knownFault", "medianBudgetMs"));
                String file = string(spec, "file", 512, false);
                if (tests == null) {
                    if (!reviewerTestPath(file)) throw invalid(id + " has an invalid reviewer test path");
                } else if (!tests.contains(file)) {
                    throw invalid(id + " refers to an unloaded reviewer test " + file);
                }
                String name = spec.containsKey("case") ? string(spec, "case", 512, false) : "";
                Fault fault = spec.containsKey("knownFault") ? fault(spec.get("knownFault")) : null;
                long budget = spec.containsKey("medianBudgetMs") ? budget(spec.get("medianBudgetMs")) : 0;
                extras += (fault == null ? 0 : 1) + (budget == 0 ? 0 : 1);
                requirements.add(new Requirement(id, file, name, fault, budget));
            }
            if (extras > 4) throw invalid("at most four known faults and timing budgets combined");
            return new ReviewPlan(List.copyOf(requirements));
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
    }

    private static Map<String, Object> fields(Object value, Set<String> allowed) {
        var map = Json.obj(value);
        for (String key : map.keySet()) if (!allowed.contains(key)) throw invalid("unknown field " + key);
        return map;
    }

    private static String string(Map<String, Object> map, String key, int limit, boolean literal) {
        if (!(map.get(key) instanceof String s) || s.length() > limit || s.indexOf(0) >= 0
                || !StandardCharsets.UTF_8.newEncoder().canEncode(s)
                || !literal && (s.isBlank() || s.codePoints().anyMatch(Character::isISOControl))) {
            throw invalid("invalid " + key);
        }
        return s;
    }

    static boolean reviewerTestPath(String file) {
        return !file.isBlank() && file.length() <= 512 && file.indexOf('\\') < 0 && file.indexOf(':') < 0
                && file.codePoints().noneMatch(Character::isISOControl) && Integrity.isTestFile(file)
                && java.util.Arrays.stream(file.split("/", -1))
                        .noneMatch(p -> p.isEmpty() || p.equals(".") || p.equals("..")
                                || p.equalsIgnoreCase(".git") || p.equalsIgnoreCase("node_modules"));
    }

    private static long budget(Object value) {
        if (!(value instanceof Double n) || n != Math.rint(n) || n < 1 || n > 120_000) {
            throw invalid("medianBudgetMs must be a whole number from 1 to 120000");
        }
        return n.longValue();
    }

    private static Fault fault(Object value) {
        var spec = fields(value, Set.of("file", "find", "replace"));
        String file = string(spec, "file", 512, false);
        String find = string(spec, "find", 4096, true);
        String replace = string(spec, "replace", 4096, true);
        String why = notSource(file);
        if (why != null) throw invalid("invalid known fault for " + file + " (" + why + ")");
        if (find.isEmpty() || find.equals(replace)) throw invalid("invalid known fault for " + file);
        return new Fault(file, find, replace);
    }

    // Why a path is not production source a fault may go into, or null when it is.
    static String notSource(String path) {
        if (!path.matches(".*\\.(?:java|[cm]?[jt]s|[jt]sx)")) return "not a supported file type";
        String[] parts = path.split("/", -1);
        if (!path.matches("[A-Za-z0-9_-][A-Za-z0-9_./-]*") || Arrays.stream(parts).anyMatch(p -> p.isEmpty() || p.startsWith("."))) {
            return "not a plain repository-relative path";
        }
        if (Integrity.isTestFile(path) || Runners.Vitest.testSide(path)) return TEST_SIDE;
        String name = parts[parts.length - 1];
        List<String> folders = Arrays.stream(parts, 0, parts.length - 1).map(p -> p.toLowerCase(Locale.ROOT)).toList();
        if (path.endsWith(".java")) {
            if (name.equals("module-info.java") || name.equals("package-info.java")) return "not a supported file type";
            if (parts.length == 1) return null;
            int layout = ("/" + path).indexOf("/src/main/java/");
            if (layout < 0) return "a Java file outside src/main/java/";
            // Below src/main/java/ the layout makes a file production code, whatever its package or class is named.
            return Arrays.stream(path.substring(0, layout).toLowerCase(Locale.ROOT).split("/")).anyMatch(GENERATED::contains) ? IN_GENERATED : null;
        }
        if (folders.stream().anyMatch(GENERATED::contains)) return IN_GENERATED;
        List<String> words = Arrays.stream(parts).flatMap(p -> Arrays.stream(p.toLowerCase(Locale.ROOT).split("[.-]"))).toList();
        if (folders.stream().anyMatch(TEST_FOLDERS::contains) || words.stream().anyMatch(TEST_WORDS::contains)) return TEST_SIDE;
        if (folders.stream().anyMatch(TOOL_FOLDERS::contains) || words.stream().anyMatch(TOOL_WORDS::contains)) {
            return "a build or tool configuration file";
        }
        return null;
    }

    // A reviewer's file: links in the folders above it are the reviewer's own layout, so they are resolved
    // as the system does. The returned path has none, and the file itself must not be one.
    static Path external(Path path, String label) throws IOException {
        Path absolute = path.toAbsolutePath(), parent = absolute.getParent(), name = absolute.getFileName();
        if (parent == null || name == null) throw invalid(label + " must be a regular file");
        Path file = parent.toRealPath().resolve(name.toString());
        if (Files.isSymbolicLink(file)) throw invalid(label + " must not be a symbolic link");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw invalid(label + " must be a regular file");
        return file;
    }

    // A link inside the repository on the way to a reviewer's file is the project's to aim.
    static boolean viaRepository(Path absolute, Path repo) throws IOException {
        Path at = absolute.getRoot();
        if (at == null) return true;
        for (Path part : absolute) {
            Path parent = at;
            at = at.resolve(part);
            if (Files.isSymbolicLink(at) && parent.toRealPath().startsWith(repo)) return true;
        }
        return false;
    }

    // A repository-relative file: links above the base are not the repository's, but one below it could lead out.
    static Path inside(Path base, String file, String label) throws IOException {
        Path at = base.toRealPath();
        for (String part : file.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) throw invalid(label + " must be a plain repository-relative path");
            at = at.resolve(part);
            if (Files.isSymbolicLink(at)) throw invalid(label + " must not use symbolic links inside the repository");
        }
        if (!Files.isRegularFile(at, LinkOption.NOFOLLOW_LINKS)) throw invalid(label + " must be a regular file");
        return at;
    }

    static String read(Path path, int limit) throws IOException {
        try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(limit + 1);
            if (bytes.length > limit) throw invalid(path.getFileName() + " exceeds " + limit + " bytes");
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        }
    }

    static UsageException invalid(String message) {
        return new UsageException("Review plan: " + SafeOut.oneLine(message));
    }

    void requireStrictCoverage(Set<String> tests) {
        var covered = new java.util.HashSet<String>();
        for (Requirement r : requirements) {
            if (r.fault() == null) throw invalid("--strict-review requires a known fault for " + r.id());
            covered.add(r.file());
        }
        if (!covered.equals(tests)) throw invalid("--strict-review requires a mapping for every acceptance test file");
    }

    static boolean strictClean(FileRun run) {
        return run != null && !run.cases().isEmpty() && cleanMatch(run, run);
    }

    boolean times(String file) {
        return requirements.stream().anyMatch(r -> r.budgetMs() != 0 && r.file().equals(file));
    }

    boolean hasFault() {
        return requirements.stream().anyMatch(r -> r.fault() != null);
    }

    void validate(Path root, List<Runner> runners, Map<Runner, List<String>> groups) throws IOException {
        for (Requirement r : requirements) {
            boolean wholeFile = groups.entrySet().stream()
                    .anyMatch(group -> group.getKey() instanceof Standalone && group.getValue().contains(r.file()));
            if (wholeFile && !r.name().isEmpty()) throw invalid(r.id() + " uses a whole-file runner, omit case for " + r.file());
            Fault fault = r.fault();
            if (fault == null) continue;
            if (fault.file().endsWith(".java") && !fault.file().contains("/") && !(wholeFile && r.file().endsWith(".java"))) {
                throw invalid("root Java known-fault source requires a standalone Java reviewer test: " + fault.file());
            }
            if (runners.stream().anyMatch(runner -> runner.support(fault.file()) || runner.runs(root, fault.file()))) {
                throw invalid("known-fault source is a test or test support file: " + fault.file());
            }
            fault.apply(root, false);
        }
    }

    @FunctionalInterface
    interface Replay {
        Sample run(Requirement r, Fault fault, int timeout);
    }

    record Sample(FileRun run, long nanos, String error) {}

    boolean report(Map<String, FileRun> clean, Map<String, Long> initialTiming, Replay replay, int timeout, PrintStream out) {
        boolean passed = true;
        Map<String, List<Sample>> timings = new HashMap<>();
        int bound = Math.min(timeout, EXTRA_TIMEOUT);
        for (Requirement r : requirements) {
            FileRun run = clean.get(r.file());
            State state = outcome(r.file(), r.name(), run);
            String detail = state == State.SATISFIED ? "candidate tests passed" :
                    run == null ? "reviewer test produced no result" : MandateVerdict.why(run, r.file(), r.name());
            if (state == State.UNKNOWN && run != null && ambiguous(run.cases())) detail = "test results contain duplicate case identities";
            State whole = outcome(r.file(), "", run);
            if (r.fault() != null) {
                String result = "INCONCLUSIVE";
                if (state == State.SATISFIED && whole == State.SATISFIED) {
                    Sample fault = replay.run(r, r.fault(), bound);
                    result = detection(r, run, fault.run());
                    if (fault.error() != null) result += " | " + fault.error();
                }
                if (!result.equals("DETECTED") && state == State.SATISFIED) {
                    state = result.equals("SURVIVED") ? State.VIOLATED : State.UNKNOWN;
                }
                detail += " | known fault " + result;
            }
            if (r.budgetMs() != 0) {
                if (whole == State.SATISFIED) {
                    List<Sample> samples = timings.computeIfAbsent(r.file(),
                            file -> sample(r, run, initialTiming.get(file), replay, bound));
                    if (samples.stream().allMatch(s -> s.error() == null && cleanMatch(run, s.run()))) {
                        long nanos = samples.stream().mapToLong(Sample::nanos).sorted().skip(1).findFirst().orElseThrow();
                        detail += String.format(Locale.ROOT, " | median %.3f ms / %d ms (3 samples)", nanos / 1_000_000.0, r.budgetMs());
                        if (overBudget(nanos, r.budgetMs())) state = State.VIOLATED;
                    } else {
                        if (state == State.SATISFIED) state = State.UNKNOWN;
                        detail += " | timing INCONCLUSIVE (sample did not reproduce the clean suite)";
                    }
                } else {
                    if (state == State.SATISFIED) state = State.UNKNOWN;
                    detail += " | timing INCONCLUSIVE (clean suite required)";
                }
            }
            passed &= state == State.SATISFIED;
            String status = state == State.SATISFIED ? "PASS" : state == State.VIOLATED ? "FAIL" : "INCOMPLETE";
            out.println("REQUIREMENT | " + status + " | " + SafeOut.oneLine(r.id() + " | " + r.file()
                    + (r.name().isEmpty() ? "" : " # " + r.name()) + " | " + detail));
        }
        return passed;
    }

    private static List<Sample> sample(Requirement r, FileRun clean, Long initial, Replay replay, int bound) {
        List<Sample> samples = new ArrayList<>(3);
        if (initial != null && initial <= bound * 1_000_000_000L) samples.add(new Sample(clean, initial, null));
        while (samples.size() < 3) samples.add(replay.run(r, null, bound));
        return samples;
    }

    static boolean overBudget(long nanos, long ms) {
        return nanos > ms * 1_000_000L;
    }

    private static State outcome(String file, String name, FileRun run) {
        if (run != null && ambiguous(run.cases())) return State.UNKNOWN;
        return MandateVerdict.outcome(run, file, name);
    }

    private record Identity(String suite, String name) {
        Identity(Case c) { this(c.suite(), c.name()); }
    }

    private static boolean ambiguous(List<Case> cases) {
        return cases.stream().map(Identity::new).distinct().count() != cases.size();
    }

    private static Map<Identity, Case> byIdentity(FileRun run) {
        Map<Identity, Case> cases = new LinkedHashMap<>();
        for (Case c : run.cases()) cases.put(new Identity(c), c);
        return cases;
    }

    static boolean comparable(FileRun clean, FileRun replay) {
        return replay != null && replay.problem() == null && replay.unloaded() == null && replay.retriesUnknown() == null
                && replay.timedOut() == 0 && !replay.broken() && !ambiguous(replay.cases())
                && byIdentity(clean).keySet().equals(byIdentity(replay).keySet());
    }

    static boolean cleanMatch(FileRun clean, FileRun replay) {
        return comparable(clean, replay) && replay.cases().stream().allMatch(c -> c.status() == Status.PASSED && !c.retried());
    }

    static boolean assertion(Case c) {
        return c.status() == Status.FAILED && ASSERTIONS.contains(c.type());
    }

    static String detection(Requirement requirement, FileRun clean, FileRun fault) {
        if (!comparable(clean, fault)) return "INCONCLUSIVE";
        var selected = MandateVerdict.cases(clean, requirement.file(), requirement.name()).stream().map(Identity::new).toList();
        boolean detected = false;
        for (Case c : fault.cases()) {
            if (c.retried()) return "INCONCLUSIVE";
            if (c.status() == Status.PASSED) continue;
            if (!assertion(c) || !selected.contains(new Identity(c))) return "INCONCLUSIVE";
            detected = true;
        }
        return detected ? "DETECTED" : "SURVIVED";
    }
}
