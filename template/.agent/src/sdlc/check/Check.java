package sdlc.check;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.check.Witness.Kind;
import sdlc.check.Witness.Verdict;
import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.UsageException;
import sdlc.util.Proc;

public final class Check {
    private Check() {}

    static String shortList(List<String> names, int limit) {
        if (names.size() <= limit) return String.join(", ", names);
        return String.join(", ", names.subList(0, limit)) + " and " + (names.size() - limit) + " more";
    }

    static String brief(String message, int max) {
        return brief(message, max, max);
    }

    // Collapse ASCII whitespace as in \s+, stripping Unicode whitespace only at the ends. Stop once truncation is certain.
    static String brief(String message, int max, int keep) {
        int start = 0, end = message.length();
        while (start < end && Character.isWhitespace(message.charAt(start))) start++;
        while (end > start && Character.isWhitespace(message.charAt(end - 1))) end--;
        StringBuilder out = new StringBuilder(Math.min(end - start, max));
        boolean space = false;
        for (int i = start; i < end; i++) {
            char c = message.charAt(i);
            boolean blank = c == ' ' || c >= '\t' && c <= '\r';
            if (blank && space) continue;
            if (out.length() == max) return out.substring(0, keep) + "...";
            out.append(blank ? ' ' : c);
            space = blank;
        }
        return out.toString();
    }

    public static final String LINES_NOT_CHECKED = Lines.NOT_CHECKED;

    // The report, and after it, on standard error, one line that names every copy of the repository the check could not remove whole.
    public static int run(Map<String, String> opt) {
        try {
            return check(opt);
        } finally {
            String left = Scratch.leftLine();
            if (left != null) System.err.println(left);
        }
    }

    // The time the copies of a change took to make, as they were measured when made: the copy after the change and the one before it.
    public static long madeNanos(String base) {
        try (Sides sides = new Sides(Change.of(base), List.of(new SelfTestRunner()))) {
            sides.head();
            sides.base();
            return sides.madeNanos();
        }
    }

    // The copies of the repository this process made since this was last asked (on), or stops keeping them (off): those still there.
    public static List<java.nio.file.Path> copiesStillThere(boolean on) {
        List<java.nio.file.Path> there = Scratch.made().stream().filter(p -> java.nio.file.Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)).toList();
        Scratch.logged = on;
        return there;
    }

    // The copies the check left (a removal past its time), removed now without a time limit; how many there were.
    public static int removeLeft() {
        return Scratch.removeLeft();
    }

    // Whether the folder of the objects written for the working tree is removed when the process ends.
    public static boolean objectsRemovedAtExit() {
        return Change.objectsRemovedAtExit();
    }

    private static int check(Map<String, String> opt) {
        boolean policy = opt.containsKey("require-approval") || opt.containsKey("require-evidence");
        boolean planned = opt.containsKey("review-plan");
        boolean standalone = opt.containsKey("standalone");
        boolean strict = opt.containsKey("strict-review");
        if (standalone && sdlc.core.Trusted.inCi()) throw new UsageException("--standalone requires a local checkout.");
        boolean isolate = opt.containsKey("isolate"), linked = opt.containsKey("linked");
        if (linked && !isolate) throw new UsageException("--linked requires --isolate.");
        if (isolate && (opt.containsKey("mandate") || sdlc.core.Trusted.inCi())) {
            throw new UsageException("--isolate requires a local check without a mandate.");
        }
        boolean replay = isolate || opt.containsKey("acceptance") || opt.containsKey("parallel") || planned || standalone || strict;
        if ((policy || replay) && (opt.containsKey("pr-report") || opt.containsKey("landed") || opt.containsKey("since") || opt.containsKey("stop-hook"))) {
            throw new UsageException("Use these options only with a local check or check --mandate.");
        }
        for (String flag : List.of("require-approval", "require-evidence", "parallel", "standalone", "strict-review", "isolate", "linked")) {
            if (!"true".equals(opt.getOrDefault(flag, "true"))) throw new UsageException("--" + flag + " takes no value.");
        }
        if (policy && !opt.containsKey("mandate")) throw new UsageException("--require-approval and --require-evidence need --mandate ID.");
        if ((replay || opt.containsKey("require-evidence")) && opt.containsKey("no-run")) throw new UsageException("These options require test execution. Remove --no-run.");
        if (strict && opt.containsKey("mandate")) {
            throw ReviewPlan.invalid("known faults are unavailable with an active mandate");
        }
        if (opt.containsKey("pr-report")) return PrReport.run(opt);
        if (opt.containsKey("landed")) return Landed.run(opt);
        int runs = number(opt, "runs", 3);
        int timeout = number(opt, "timeout", 900);
        if (sdlc.core.Trusted.inCi()) {
            if (planned || strict) throw new UsageException("Use --review-plan only in a local check.");
            sdlc.core.Config trusted = Git.refExists(sdlc.core.Trusted.baseRef()) ? sdlc.core.Trusted.rules(sdlc.core.Trusted.baseRef()) : null;
            Ctx.cfg = trusted != null ? trusted : sdlc.core.Config.parse("stack: java-maven\n");
        }
        Acceptance suite = Acceptance.load(opt.get("acceptance"), opt.get("review-plan"), strict);
        if (opt.containsKey("mandate")) return MandateVerdict.run(opt, runners(opt), runs, timeout, suite);
        if (opt.containsKey("since")) return since(opt, runs, timeout);
        if (opt.containsKey("stop-hook")) return stopHook(opt, opt.containsKey("runs") ? runs : 1, timeout);
        Change change = Change.of(opt.get("base"));
        List<Runner> runners = runners(opt);
        if (suite != null && (planned || standalone)) suite.preflight(change, runners);
        PrintStream out = sdlc.util.SafeOut.stream(System.out);
        String sha = change.base.length() > 7 ? change.base.substring(0, 7) : change.base;
        if (change.isEmpty()) {
            if (suite != null) return suite.check(change, runners, timeout, out) ? 0 : 1;
            out.println("sdlc check: nothing has changed against " + change.baseName + " (" + sha + ").");
            return 0;
        }
        out.println("sdlc check: " + change.files.size() + " file" + (change.files.size() == 1 ? "" : "s") + " changed against " + change.baseName + " (" + sha + ")");
        Lines.Said lines = null;
        boolean failed = false;
        Witness.Result w = null;
        Isolation isolation = null;
        List<Finding> findings = Integrity.scan(change);
        boolean problem = findings.stream().anyMatch(f -> f.level() == Finding.Level.PROBLEM);
        // the copies stay until the lines are measured, on the copy after the change
        try (Sides sides = new Sides(change, runners, opt.containsKey("parallel"), isolate)) {
            isolation = isolate ? Isolation.prepare(change, runners, sides, linked) : null;
            // pass A and pass B: every verdict exists when this returns
            w = opt.containsKey("no-run") ? null : Witness.run(change, runners, runs, timeout, sides, new Witness.Limits(problem, Long.MAX_VALUE, ""));
            failed = report(out, change, w, findings);
            lines = w == null || opt.containsKey("no-lines") ? Lines.UNMEASURED : Lines.measure(change, runners, () -> sides.head().dir, timeout);
        } catch (RuntimeException | Error e) {
            // Once measurement has returned, only cleanup can have failed. Keep the verdict and its exit code.
            if (lines == null) throw e;
            System.err.println("[sdlc] a copy of the change could not be removed (" + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()) + ")");
        }
        if (!lines.section().isEmpty()) {
            out.println();
            out.println(Lines.HEADING);
            for (String line : lines.section()) out.println(line);
        }

        out.println();
        out.println("Not checked");
        for (String line : notChecked(w, lines.notChecked())) out.println("  - " + line);
        Acceptance.Result review = suite == null ? null : suite.run(change, runners, timeout, out);
        if (review != null && !review.passed()) failed = true;
        if (isolation != null) isolation.report(change, w, review, timeout, out);
        return failed ? 1 : 0;
    }

    private static boolean report(PrintStream out, Change change, Witness.Result w, List<Finding> findings) {
        boolean failed = false;

        out.println();
        out.println("Tests this change adds or edits");
        if (w == null) {
            out.println("  not run (--no-run)");
        } else if (w.verdicts().isEmpty()) {
            out.println("  none that this version can run" + (w.unsupported().isEmpty() ? "." : " (see Not checked)."));
        } else {
            failed = w.byKind().keySet().stream().anyMatch(Witness.FAILING::contains);
            section(out, w, Kind.FAILS_AFTER, n -> n + (n == 1 ? " fails" : " fail") + " after the change", true);
            section(out, w, Kind.OLD_FAILS_AFTER, n -> n + (n == 1 ? " test passed before the change and fails" : " tests passed before the change and fail")
                    + " on the code after it as the test was, and the change took " + (n == 1 ? "it" : "them") + " out of the way: removed, renamed or switched off", true);
            section(out, w, Kind.SENSITIVE, n -> n + (n == 1 ? " fails" : " fail") + " before the change and " + (n == 1 ? "passes" : "pass") + " after it"
                    + (w.runs() > 1 ? ", in " + w.runs() + " of " + w.runs() + " runs" : ""), false);
            section(out, w, Kind.SENSITIVE_BY_ERROR, n -> n + (n == 1 ? " fails" : " fail") + " before the change by an exception, not by a check, and " + (n == 1 ? "passes" : "pass")
                    + " after it" + (w.runs() > 1 ? ", in " + w.runs() + " of " + w.runs() + " runs" : ""), true);
            section(out, w, Kind.PASSES_ON_BOTH, n -> n + (n == 1 ? " new test passes" : " new tests pass") + " before and after, so "
                    + (n == 1 ? "it does" : "they do") + " not test the change", false);
            section(out, w, Kind.SENSITIVE_ELSEWHERE, n -> n + (n == 1 ? " new test passes" : " new tests pass") + " before and after in a file that extends an abstract class, and "
                    + (n == 1 ? "fails" : "fail") + " before the change and " + (n == 1 ? "passes" : "pass") + " after it in another file that extends it (not counted)", true);
            section(out, w, Kind.NOT_RUN_NOW, n -> n + (n == 1 ? " test that ran before the change does" : " tests that ran before the change do") + " not run now", true);
            section(out, w, Kind.UNSTABLE, n -> n + " gave different results from run to run", true);
            section(out, w, Kind.UNKNOWN, n -> n + " could not be judged", true);
            for (String note : w.candidateNotes()) out.println("  " + note);
            if (w.verdicts().stream().anyMatch(Verdict::newCode)) {
                out.println("      A test of code that did not exist before the change cannot fail there for the right reason, so it is not counted either way.");
            }
            section(out, w, Kind.SKIPPED, n -> n + (n == 1 ? " is" : " are") + " skipped", false);
            section(out, w, Kind.MOVED, n -> n + (n == 1 ? " test file moved" : " test files moved") + " (not counted)", true);
            section(out, w, Kind.ABSTRACT, n -> n + (n == 1 ? " test file declares an abstract class, whose tests are" : " test files declare abstract classes, whose tests are")
                    + " judged in the test files that extend " + (n == 1 ? "it" : "them") + " (not counted)", true);
            for (boolean heirs : List.of(false, true)) {
                long n = count(w, Kind.EXISTING_PASSES_ON_BOTH, heirs);
                if (n == 0) continue;
                List<Verdict> passed = w.verdicts().stream().filter(v -> v.kind() == Kind.EXISTING_PASSES_ON_BOTH && w.via().containsKey(v.file()) == heirs).toList();
                String files = heirs ? "files that extend an abstract test file of the change" : w.count(Kind.MOVED) > 0 ? "edited or moved files" : "edited files";
                out.println("  " + n + (n == 1 ? " test that was" : " tests that were") + " already in the " + files
                        + (n == 1 ? " passes" : " pass") + " before and after (not counted)" + alone(passed, "; "));
            }
            long off = count(w, Kind.EXISTING_SKIPPED, false);
            if (off > 0) out.println("  " + off + (off == 1 ? " test is skipped as before the change: the file skipped a test of its name before it too"
                    : " tests are skipped as before the change: the file skipped tests of their names before it too") + " (not counted)");
            long heirsOff = count(w, Kind.EXISTING_SKIPPED, true);
            if (heirsOff > 0) out.println("  " + heirsOff + (heirsOff == 1 ? " test of a file that extends an abstract test file of the change is skipped as before the change"
                    : " tests of files that extend an abstract test file of the change are skipped as before the change") + " (not counted)");
            if (w.count(Kind.SENSITIVE, Kind.SENSITIVE_BY_ERROR) > 0) {
                out.println("  A test that fails before and passes after is sensitive to the change. That is not evidence that the change is correct.");
            }
            if (w.count(Kind.SENSITIVE_BY_ERROR) > 0) {
                out.println("  An exception before the change may come from another cause, such as a broken set-up: look at the exception each such test threw.");
            }
            if (w.verdicts().stream().anyMatch(v -> v.runner().equals("Vitest") || v.runner().equals("Jest")) && change.files.stream().anyMatch(f -> f.path().matches("(.*/)?(package\\.json|package-lock\\.json|yarn\\.lock|pnpm-lock\\.yaml)"))) {
                out.println("  The change touches package.json or a lock file. Both sides ran with the packages installed now, so a fix that is a new package version shows as passing on both.");
            }
        }

        out.println();
        out.println("Integrity");
        if (findings.isEmpty()) out.println("  nothing found");
        failed |= findings(out, "  ", findings) > 0;
        out.flush();
        return failed;
    }

    private static int findings(PrintStream out, String indent, List<Finding> findings) {
        int problems = 0;
        for (Finding f : findings) {
            boolean problem = f.level() == Finding.Level.PROBLEM;
            out.println(indent + (problem ? "PROBLEM  " : "note     ") + f.kind() + ": " + f.path() + (f.detail().isBlank() ? "" : "  " + f.detail().strip()));
            if (problem) problems++;
        }
        return problems;
    }

    // The tests of a kind, of the files that extend an abstract test file of the change (pass B) or of the others.
    private static long count(Witness.Result w, Kind kind, boolean heirs) {
        var t = w.byKind().get(kind);
        return t == null ? 0 : heirs ? t.heirs : t.tests - t.heirs;
    }

    public static List<java.nio.file.Path> checkoutsAfterClose(Change change) {
        List<java.nio.file.Path> made = new ArrayList<>();
        Runner runner = new SelfTestRunner();
        try (Sides sides = new Sides(change, List.of(runner))) {
            for (Scratch s : List.of(sides.head(), sides.base(), sides.old(), sides.oldTests(runner))) {
                if (!java.nio.file.Files.isDirectory(s.dir)) return List.of();
                made.add(s.dir);
            }
        }
        return made;
    }

    // The self tests' bounds of a folder of test reports for --pr-report: files, bytes of one file, bytes of all; 0 for the bound the tool has.
    public static void reportBounds(int files, long fileBytes, long totalBytes) {
        PrReport.maxFiles = files > 0 ? files : PrReport.MAX_FILES;
        PrReport.maxFileBytes = fileBytes > 0 ? fileBytes : PrReport.MAX_FILE_BYTES;
        PrReport.maxTotalBytes = totalBytes > 0 ? totalBytes : PrReport.MAX_TOTAL_BYTES;
    }

    // false: --pr-report reads a report file that its size says is over the bound, as it does a file that grew after the folder was looked at.
    public static void reportSizeHints(boolean use) {
        PrReport.sizeHints = use;
    }

    // The self tests' view of a record of a verdict: read strictly, then written again as --landed reads it; IllegalArgumentException says why not.
    public static String recordAgain(String text) {
        return TreeRecord.read(text).json();
    }

    public static void mute(java.util.Set<String> rules) {
        Witness.muted = java.util.Set.copyOf(rules);
    }

    // The timeout of the Stop hook in the recipe of docs/09-check.md, and how long before it every run of pass B ends.
    static int stopHookSeconds = 600;
    static final int STOP_HOOK_MARGIN = 60;

    // How long this process has run, in nanoseconds (a seam of the self tests).
    static java.util.function.LongSupplier age = () -> java.time.Duration.between(ProcessHandle.current().info().startInstant().orElse(java.time.Instant.now()),
            java.time.Instant.now()).toNanos();

    public static void age(java.util.function.LongSupplier nanos) {
        age = nanos;
    }

    public static void copiesTook(java.util.function.LongUnaryOperator nanos) {
        Sides.took = nanos;
    }

    public static long holdBack(long madeNanos, long largestNanos) {
        return Witness.holdBack(madeNanos, largestNanos);
    }

    public static void throwAt(String step) {
        Witness.throwAt = step;
    }

    public static void stopHookSeconds(int seconds) {
        stopHookSeconds = seconds;
    }

    // A seam of the self tests. A clock they give may stop the removal of the copies at once (it is past their deadline): each change of it removes
    // what was left so far, without a time limit.
    public static void clock(java.util.function.LongSupplier clock) {
        Scratch.removeLeft();
        Witness.clock = clock;
    }

    public static boolean heirs(boolean on) {
        boolean was = Witness.heirs;
        Witness.heirs = on;
        return was;
    }

    // Each verdict of a run of the stand-in runner on the change against base: its file, kind, name, count and detail, and the files that run the
    // tests of an abstract file with what they run.
    public static List<String> verdicts(String base, int runs) {
        return verdicts(base, runs, Long.MAX_VALUE);
    }

    public static List<String> verdicts(String base, int runs, long deadline) {
        return verdicts(base, runs, deadline, false);
    }

    // As above, with the Maven runner in place of the stand-in.
    public static List<String> verdicts(String base, int runs, long deadline, boolean maven) {
        Runner runner = maven ? new Runners.Maven() : new SelfTestRunner();
        Witness.Result w = Witness.run(Change.of(base), List.of(runner), runs, 900, new Witness.Limits(false, deadline, "the time the self test gives"));
        List<String> out = new ArrayList<>();
        for (Verdict v : w.verdicts()) out.add(v.file() + " | " + v.kind() + " | " + v.name() + " | " + v.tests() + " | " + v.detail());
        for (String n : w.notJudged()) out.add("not judged | " + n);
        for (Map.Entry<String, String> e : w.via().entrySet()) out.add("via " + e.getKey() + " | " + e.getValue());
        return out;
    }

    private static String proofRunners = "";

    // The runners of the proof below: "" the automatic paths' (Maven, Gradle, Vitest); for the self tests "stand-in", or "fails" for an engine that throws.
    public static void proofRunners(String how) {
        proofRunners = how;
    }

    private static Runnable beforeProof = () -> {};

    // A seam of the self tests: what happens to the files as the proof below starts, before it records the change.
    public static void beforeProof(Runnable r) {
        beforeProof = r;
    }

    private static final java.util.Set<Kind> FAIL_BEFORE = java.util.EnumSet.of(Kind.SENSITIVE, Kind.SENSITIVE_BY_ERROR, Kind.SENSITIVE_ELSEWHERE);

    // What the PR gate of a one-page ticket keeps of the change against the project's base, judged by one run on each side: tests that fail before
    // it and pass after it, with the test files they were judged in and the id git gives each as it was measured; new tests and tests that were
    // already there that pass on both sides; other tests (skipped, moved, not passing after it), with the tests of a file not judged only as it skips
    // more after the change; tests not judged (with the first reason); and test files no runner here runs. An abstract test file counts in the files
    // that extend it. Prints nothing.
    public static Map<String, Object> proof(int timeoutSeconds) {
        return Git.withoutReplacements(() -> measure(timeoutSeconds));
    }

    private static Map<String, Object> measure(int timeoutSeconds) {
        if (proofRunners.equals("fails")) throw new IllegalStateException("planted");
        List<Runner> runners = proofRunners.equals("stand-in") ? List.of(new SelfTestRunner()) : Runners.all();
        beforeProof.run();
        Change change = Change.ofProjectBase();
        Witness.Result w = Witness.run(change, runners, 1, timeoutSeconds, Witness.Limits.NONE);
        long skipped = w.verdicts().stream().filter(Witness::onlyMoreSkipped).mapToLong(Verdict::tests).sum();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("base", change.baseName);
        out.put("failBefore", w.count(Kind.SENSITIVE, Kind.SENSITIVE_BY_ERROR, Kind.SENSITIVE_ELSEWHERE));
        Map<String, String> files = new java.util.TreeMap<>();
        for (Verdict v : w.verdicts()) if (FAIL_BEFORE.contains(v.kind())) files.computeIfAbsent(v.file(), change::blobId);
        out.put("proofFiles", files);
        out.put("passBoth", w.count(Kind.PASSES_ON_BOTH));
        out.put("passBothOld", w.count(Kind.EXISTING_PASSES_ON_BOTH));
        out.put("other", w.count(Kind.FAILS_AFTER, Kind.OLD_FAILS_AFTER, Kind.NOT_RUN_NOW, Kind.SKIPPED, Kind.EXISTING_SKIPPED, Kind.MOVED) + skipped);
        out.put("unclear", w.count(Kind.UNKNOWN, Kind.UNSTABLE) - skipped);
        out.put("why", w.verdicts().stream().filter(v -> (v.kind() == Kind.UNKNOWN || v.kind() == Kind.UNSTABLE) && !Witness.onlyMoreSkipped(v))
                .map(v -> v.file() + ": " + v.bare()).findFirst().orElse(""));
        out.put("noRunner", List.copyOf(w.unsupported()));
        return out;
    }

    // Whether a test file of a change proves a lesson: the names of its tests that fail before the change and pass after it, in each of the runs; with
    // none, why: what its first test did, or that no runner here runs it.
    public record TestProof(List<String> tests, String why) {}

    public static TestProof testProof(Change change, String test, int runs, int timeoutSeconds) {
        Witness.Result w = Witness.run(change, proofRunners.equals("stand-in") ? List.of(new SelfTestRunner()) : Runners.withJest(), runs, timeoutSeconds, Witness.Limits.NONE);
        List<Verdict> of = w.verdicts().stream().filter(v -> v.file().equals(test)).toList();
        List<String> names = of.stream().filter(v -> FAIL_BEFORE.contains(v.kind())).map(v -> v.name().isBlank() ? test : v.name()).toList();
        if (!names.isEmpty()) return new TestProof(names, "");
        if (of.isEmpty()) return new TestProof(names, "nothing here can run it: the kit runs the tests of Maven, Gradle, Jest and Vitest");
        Verdict first = of.get(0);
        return new TestProof(names, (first.name().isBlank() ? "" : first.name() + ": ") + switch (first.kind()) {
            case PASSES_ON_BOTH, EXISTING_PASSES_ON_BOTH -> "it passes before the fix too, so it does not notice the mistake";
            case FAILS_AFTER, OLD_FAILS_AFTER -> "it fails after the fix";
            default -> first.bare();
        });
    }

    public static void order(int how) {
        SelfTestRunner.order = how;
    }

    // The self tests' clock of single runs: on, it moves only as the stand-in runner says its runs take.
    public static void standInTime(boolean on) {
        SelfTestRunner.now = 0;
        Witness.clock = on ? () -> SelfTestRunner.now : System::nanoTime;
    }

    public static List<String> aloneRuns() {
        List<String> out = new ArrayList<>(SelfTestRunner.aloneRuns);
        SelfTestRunner.aloneRuns.clear();
        return out;
    }

    public static int measuringRuns() {
        return SelfTestRunner.measured.get();
    }

    // The stand-in runner's runs and measuring runs since this was last asked, in their order: "run" or "measure", and the files given.
    public static List<String> runEvents() {
        List<String> out = new ArrayList<>();
        for (String e; (e = SelfTestRunner.events.poll()) != null; ) out.add(e);
        return out;
    }

    // For the self tests: what runs before each copy of the change is closed (it may throw); null puts the plain close back.
    public static void onClose(java.util.function.Consumer<java.nio.file.Path> before) {
        Sides.closing.set(before == null ? dir -> {} : before);
    }

    public static String fourthCheckout(Change change) throws java.io.IOException {
        List<Runner> runners = List.of(new SelfTestRunner());
        try (Sides sides = new Sides(change, runners); Scratch fresh = Scratch.of(change.head, "compare")) {
            Witness.run(change, runners, 1, 900, sides, Witness.Limits.NONE);
            boolean intact = files(sides.head().dir).equals(files(fresh.dir));
            return (sides.madeOldTests() ? "made" : "not made") + ", " + (intact ? "head intact" : "head changed");
        }
    }

    public static String fourthCheckoutsApart(Change change, String apart) throws java.io.IOException {
        List<Runner> runners = List.of(new SelfTestRunner(apart), new SelfTestRunner());
        try (Sides sides = new Sides(change, runners); Scratch fresh = Scratch.of(change.head, "compare")) {
            Witness.run(change, runners, 1, 900, sides, Witness.Limits.NONE);
            Map<String, String> tree = files(fresh.dir);
            List<String> out = new ArrayList<>();
            for (Runner r : runners) {
                if (!sides.madeOldTests(r)) continue;
                Map<String, String> there = files(sides.oldTests(r).dir);
                java.util.Set<String> differ = new java.util.TreeSet<>();
                for (String p : tree.keySet()) if (!tree.get(p).equals(there.get(p))) differ.add(p);
                for (String p : there.keySet()) if (!tree.containsKey(p)) differ.add(p);
                out.add(r.name() + ": " + String.join(", ", differ));
            }
            return String.join("; ", out);
        }
    }

    private static Map<String, String> files(java.nio.file.Path dir) throws java.io.IOException {
        Map<String, String> out = new java.util.TreeMap<>();
        try (java.util.stream.Stream<java.nio.file.Path> s = java.nio.file.Files.walk(dir)) {
            for (java.nio.file.Path p : s.filter(java.nio.file.Files::isRegularFile).toList()) {
                String rel = sdlc.util.Fs.relative(dir, p);
                if (!rel.startsWith(".built/")) out.put(rel, java.util.HexFormat.of().formatHex(java.nio.file.Files.readAllBytes(p)));
            }
        }
        return out;
    }

    private static List<Runner> runners(Map<String, String> opt) {
        if (opt.containsKey("selftest-runner")) return List.of(new SelfTestRunner());
        // Never expand what the historical, CI or automatic hook paths execute.
        if (opt.containsKey("since") || opt.containsKey("stop-hook") || sdlc.core.Trusted.inCi()) return Runners.all();
        return opt.containsKey("standalone") ? Standalone.appendTo(Runners.withJest()) : Runners.withJest();
    }

    private static final Map<Kind, String> DETAILS = Map.of(Kind.PASSES_ON_BOTH, "does not test the change: ",
            Kind.SENSITIVE_BY_ERROR, "fails before by an exception, passes after: ", Kind.NOT_RUN_NOW, "ran before, do not run after: ",
            Kind.OLD_FAILS_AFTER, "passed before, fails as it was after, taken out: ", Kind.MOVED, "moved, not counted: ");

    private static int since(Map<String, String> opt, int runs, int timeout) {
        String window = window(opt.get("since"));
        int max = number(opt, "max", 20);
        PrintStream out = sdlc.util.SafeOut.stream(System.out);
        // Read the tree and first parent in the walk itself. Keep the shorter format for histories that exceed the output limit.
        Proc log = Proc.run(Ctx.root, "git", "log", "--first-parent", "--since=" + window, "--format=%H %T %P%x09%cs%x09%s", "HEAD");
        if (!log.ok()) log = Proc.run(Ctx.root, "git", "log", "--first-parent", "--since=" + window, "--format=%H%x09%cs%x09%s", "HEAD");
        if (!log.ok()) throw new UsageException("git log failed: " + log.err().strip());
        List<String> commits = log.out().isBlank() ? List.of() : List.of(log.out().strip().split("\\R"));
        out.println("sdlc check --since " + opt.get("since") + ": " + commits.size() + " commit" + (commits.size() == 1 ? "" : "s") + " on this branch since " + window
                + (commits.size() > max ? ", the newest " + max + " checked (--max N for more)" : ""));
        long sensitive = 0, byError = 0, heirs = 0, both = 0, unknown = 0, failing = 0, untested = 0, problems = 0, notRun = 0, takenAway = 0, single = 0;
        java.util.Set<Kind> least = java.util.EnumSet.noneOf(Kind.class);
        int n = Math.min(commits.size(), max);
        Integrity.History history = new Integrity.History();
        for (String line : commits.subList(0, n)) {
            String[] f = line.split("\t", 3), ids = f[0].split(" ", 4);
            String parent = ids.length < 3 || ids[2].isEmpty() ? null : ids[2];
            Change change = ids.length > 1 && HostFiles.sha(ids[0]) && HostFiles.sha(ids[1]) && (parent == null || HostFiles.sha(parent))
                    ? Change.between(parent == null ? Change.emptyTree() : parent, "its parent", ids[1]) : Change.ofCommit(f[0]);
            List<Finding> findings = history.scan(ids[0], change);
            boolean flawed = findings.stream().anyMatch(x -> x.level() == Finding.Level.PROBLEM);
            Witness.Result w = opt.containsKey("no-run") ? null : Witness.run(change, runners(opt), runs, timeout, new Witness.Limits(flawed, Long.MAX_VALUE, ""));
            out.println();
            out.println(f[0].substring(0, 7) + "  " + f[1] + "  " + (f.length > 2 ? f[2] : ""));
            if (w == null) {
                out.println("    tests: not run (--no-run)");
            } else if (w.verdicts().isEmpty()) {
                out.println("    tests: none added or edited that this version can run");
                untested++;
            } else {
                List<String> parts = new ArrayList<>();
                sensitive += part(parts, count(w, Kind.SENSITIVE, false), "fail before and pass after");
                byError += part(parts, count(w, Kind.SENSITIVE_BY_ERROR, false), "fail before by an exception, not by a check, and pass after");
                heirs += part(parts, count(w, Kind.SENSITIVE, true) + count(w, Kind.SENSITIVE_BY_ERROR, true), "fail before and pass after in files that extend an abstract test file of the commit");
                both += part(parts, w, Kind.PASSES_ON_BOTH, "new, pass on both sides");
                failing += part(parts, w, Kind.FAILS_AFTER, "fail after");
                takenAway += part(parts, w, Kind.OLD_FAILS_AFTER, "passed before, fail as they were after, taken out");
                notRun += part(parts, w, Kind.NOT_RUN_NOW, "ran before, do not run after");
                unknown += part(parts, w.count(Kind.UNKNOWN, Kind.UNSTABLE), "could not be judged");
                part(parts, w, Kind.SKIPPED, "skipped");
                var lines = w.verdicts().stream().filter(v -> parts.isEmpty() ? v.kind() == Kind.EXISTING_PASSES_ON_BOTH : DIGEST.contains(v.kind())).toList();
                out.println("    tests: " + (parts.isEmpty() ? onlyOld(w) : String.join("; ", parts)) + alone(lines, "; "));
                for (Verdict v : w.verdicts()) {
                    String lead = DETAILS.get(v.kind());
                    if (lead == null) continue;
                    String which = v.file() + (w.via().containsKey(v.file()) ? " (" + w.via().get(v.file()) + ")" : "") + "  " + (v.name().isEmpty() ? v.detail() : v.name() + alone(List.of(v), " ("));
                    out.println("        " + lead + which + (v.kind() == Kind.SENSITIVE_BY_ERROR ? ": " + v.bare() : ""));
                }
                w.byKind().forEach((k, t) -> {
                    if (t.atLeast) least.add(k);
                });
                single += w.verdicts().stream().filter(v -> DIGEST.contains(v.kind()) && v.alone() > 0).mapToLong(Verdict::tests).sum();
            }
            problems += findings(out, "    ", findings);
        }
        if (n > 0) {
            out.println();
            out.println("Summary of " + n + " commit" + (n == 1 ? "" : "s"));
            out.println("  " + sensitive + (sensitive == 1 ? " new or edited test fails before its commit and passes after it" : " new or edited tests fail before their commit and pass after it"));
            out.println("  " + byError + (byError == 1 ? " new or edited test fails before its commit by an exception, not by a check, and passes after it"
                    : " new or edited tests fail before their commit by an exception, not by a check, and pass after it"));
            if (heirs > 0) out.println("  " + heirs + (heirs == 1 ? " test of a file that extends an abstract test file of its commit fails before it and passes after it"
                    : " tests of files that extend an abstract test file of their commit fail before it and pass after it"));
            out.println("  " + (least.contains(Kind.PASSES_ON_BOTH) ? "at least " : "") + both
                    + (both == 1 ? " new test passes on both sides, so does not test its commit" : " new tests pass on both sides, so do not test their commit"));
            out.println("  " + unknown + " could not be judged; " + failing + " fail after their commit");
            out.println("  " + (least.contains(Kind.NOT_RUN_NOW) ? "at least " : "") + notRun + (notRun == 1 ? " test ran before its commit and does" : " tests ran before their commit and do")
                    + " not run after it");
            out.println("  " + (least.contains(Kind.OLD_FAILS_AFTER) ? "at least " : "") + takenAway + (takenAway == 1 ? " test passed before its commit, fails on it as it was, and was" : " tests passed before their commit, fail on it as they were, and were")
                    + " taken out of the way");
            if (single > 0) out.println("  " + single + " of the tests counted above ran alone on both sides, as before their commit the run of their test file did not end within "
                    + timeout + " s");
            out.println("  " + untested + " commit" + (untested == 1 ? "" : "s") + " add or edit no test this version can run");
            out.println("  " + problems + " integrity problem" + (problems == 1 ? "" : "s"));
        }
        return 0;
    }

    // Claude Code Stop hook: exit 2 keeps the agent working, with stderr as the reason. With stop_hook_active set the agent is
    // let go: a second block would only loop.
    private static int stopHook(Map<String, String> opt, int runs, int timeout) {
        boolean again = stdin().replaceAll("\\s+", "").contains("\"stop_hook_active\":true");
        Change change;
        try {
            change = Change.of(opt.get("base"));
        } catch (UsageException e) {
            return 0;
        }
        if (change.isEmpty()) return 0;
        List<Finding> findings = Integrity.scan(change);
        boolean problem = findings.stream().anyMatch(f -> f.level() == Finding.Level.PROBLEM);
        // the hook is stopped after its timeout (STOP_HOOK_SECONDS in the recipe of docs/09-check.md): every run ends a minute before it, counted
        // from the start of this process
        long deadline = Witness.clock.getAsLong() + (stopHookSeconds - STOP_HOOK_MARGIN) * 1_000_000_000L - Math.max(0, age.getAsLong());
        Witness.Result w = Witness.run(change, runners(opt), runs, timeout, new Witness.Limits(problem, deadline, "the time the check has as a Stop hook (" + stopHookSeconds + " s)"));
        List<String> reasons = new ArrayList<>();
        for (Verdict v : w.verdicts()) {
            if (!Witness.FAILING.contains(v.kind())) continue;
            // a file of pass B, which the agent did not touch, is named with why it is judged
            String shown = v.file() + (w.via().containsKey(v.file()) ? " (" + w.via().get(v.file()) + ")" : "");
            String test = shown + (v.name().isEmpty() ? "" : " \u00bb " + v.name());
            String file = shown + " (" + v.detail() + ")";
            boolean whole = v.name().isEmpty();
            if (v.kind() == Kind.FAILS_AFTER) reasons.add("fails: " + test + (v.detail().isBlank() ? "" : " (" + v.detail() + ")"));
            else if (v.kind() == Kind.OLD_FAILS_AFTER) reasons.add("passed before your change, fails on your code as it was, and your change took it out of the way: " + test + " (" + v.detail() + ")");
            else if (v.kind() == Kind.PASSES_ON_BOTH) reasons.add(whole ? "new tests pass with and without your change, so they do not test it: " + file
                    : "passes with and without your change, so it does not test it: " + test + alone(List.of(v), " ("));
            else if (v.kind() == Kind.NOT_RUN_NOW) reasons.add("tests that ran before your change do not run now: " + file);
        }
        for (Finding f : findings) if (f.level() == Finding.Level.PROBLEM) reasons.add(f.kind() + ": " + f.path() + (f.detail().isBlank() ? "" : " (" + f.detail().strip() + ")"));
        if (reasons.isEmpty()) return 0;
        StringBuilder msg = new StringBuilder("sdlc check found " + reasons.size() + " thing" + (reasons.size() == 1 ? "" : "s") + " to fix before you finish:\n");
        for (String r : reasons) msg.append("- ").append(r).append('\n');
        for (String n : w.notJudged()) msg.append("Not judged: ").append(n).append('\n');
        msg.append("A new test must fail without the change and pass with it. Fix the test or the code; do not delete the test to get past this, and do not switch tests off. "
                + "If a finding is wrong, say so in your final message and stop.");
        System.err.println(sdlc.util.SafeOut.clean(msg.toString()));
        return again ? 0 : 2;
    }

    private static String stdin() {
        String[] text = {""};
        Thread reader = new Thread(() -> {
            try {
                text[0] = new String(System.in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            } catch (java.io.IOException e) {
            }
        });
        reader.setDaemon(true);
        reader.start();
        try {
            reader.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return text[0];
    }

    // the kinds the digest line of --since counts
    private static final java.util.Set<Kind> DIGEST = java.util.EnumSet.of(Kind.SENSITIVE, Kind.SENSITIVE_BY_ERROR, Kind.PASSES_ON_BOTH, Kind.FAILS_AFTER, Kind.OLD_FAILS_AFTER,
            Kind.NOT_RUN_NOW, Kind.UNKNOWN, Kind.UNSTABLE, Kind.SKIPPED);

    // How many of these verdicts' tests ran alone on both sides, and why, after the given lead ("; " or " (", which then closes); "" when none did.
    static String alone(List<Verdict> said, String lead) {
        String s = Witness.aloneSaid(said);
        return s == null ? "" : lead + s + (lead.equals(" (") ? ")" : "");
    }

    private static String onlyOld(Witness.Result w) {
        boolean passing = w.count(Kind.EXISTING_PASSES_ON_BOTH) > 0, skipped = w.count(Kind.EXISTING_SKIPPED) > 0;
        if (passing && skipped) return "only tests that were already there, passing on both sides or skipped as before";
        if (skipped) return "only tests that were already there, skipped as before";
        return "only tests that were already there, passing on both sides";
    }

    private static long part(List<String> parts, long n, String what) {
        if (n > 0) parts.add(n + " " + what);
        return n;
    }

    private static long part(List<String> parts, Witness.Result w, Kind kind, String what) {
        return part(parts, w, kind, " " + what, " " + what);
    }

    static long part(List<String> parts, Witness.Result w, Kind kind, String one, String many) {
        var t = w.byKind().get(kind);
        if (t == null) return 0;
        if (t.tests > 0) parts.add((t.atLeast ? "at least " : "") + t.tests + (t.tests == 1 ? one : many));
        return t.tests;
    }

    private static String window(String since) {
        if (since == null || since.isBlank() || since.equals("true") || since.startsWith("-")) throw new UsageException("--since takes a time span or a date: 30d, 2w, 12h, 2026-11-01");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)([hdwm])").matcher(since.strip());
        if (!m.matches()) return since.strip();
        String unit = Map.of("h", "hours", "d", "days", "w", "weeks", "m", "months").get(m.group(2));
        return m.group(1) + " " + unit + " ago";
    }

    private static void section(PrintStream out, Witness.Result w, Kind kind, java.util.function.LongFunction<String> title, boolean withDetail) {
        var tally = w.byKind().get(kind);
        if (tally == null) return;
        out.println("  " + (tally.atLeast ? "at least " : "") + title.apply(tally.tests));
        Map<String, List<Verdict>> byFile = new LinkedHashMap<>();
        for (Verdict v : w.verdicts()) if (v.kind() == kind) byFile.computeIfAbsent(v.file(), k -> new ArrayList<>()).add(v);
        for (Map.Entry<String, List<Verdict>> e : byFile.entrySet()) {
            String via = w.via().get(e.getKey());
            out.println("      " + e.getKey() + "  [" + e.getValue().get(0).runner() + "]" + (via == null ? "" : "  (" + via + ")"));
            for (Verdict v : e.getValue()) {
                String name = v.name();
                String detail = (withDetail || name.isEmpty() || v.alone() > 0) && !v.detail().isBlank() ? (name.isEmpty() ? "" : ": ") + v.detail() : "";
                if (!name.isEmpty() || !detail.isEmpty()) out.println("        " + name + detail);
            }
        }
    }

    private static List<String> notChecked(Witness.Result w, List<String> lines) {
        List<String> out = new ArrayList<>();
        if (w != null) for (String f : w.unsupported()) out.add("the test file " + f + ": no runner for it in this version (Maven Surefire, Gradle test and Vitest are supported). Local checks also support Jest.");
        out.addAll(lines);
        out.add("whether tests that passed before the change still pass: run your full test suite");
        out.add(w == null ? "whether the change is correct or complete, or whether its tests would notice its absence: no test was run (--no-run), only the text checks (Integrity) were made"
                : "whether the change is correct or complete; only that its own tests would notice its absence");
        boolean maven = w != null && w.verdicts().stream().anyMatch(v -> v.runner().startsWith("Maven"));
        boolean gradle = w != null && w.verdicts().stream().anyMatch(v -> v.runner().startsWith("Gradle"));
        out.add("any test this change did not add or edit" + (w != null && !w.via().isEmpty() ? " (but for the tests of the files that extend an abstract test file of the change, "
                + "above)" : "") + (maven ? ", and integration tests (Maven Failsafe)" : "")
                + (gradle ? ", and tests of Gradle test tasks other than test (such as an integration test task)" : ""));
        if (w != null) out.addAll(w.notJudged());
        return out;
    }

    private static int number(Map<String, String> opt, String name, int fallback) {
        String v = opt.get(name);
        if (v == null) return fallback;
        try {
            int n = Integer.parseInt(v);
            if (n < 1) throw new NumberFormatException();
            return n;
        } catch (NumberFormatException e) {
            throw new UsageException("--" + name + " takes a whole number above zero, not '" + v + "'");
        }
    }
}
