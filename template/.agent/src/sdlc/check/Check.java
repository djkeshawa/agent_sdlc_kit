package sdlc.check;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sdlc.check.Witness.Kind;
import sdlc.check.Witness.Verdict;
import sdlc.core.UsageException;

public final class Check {
    private Check() {}

    public static final String LINES_NOT_CHECKED = Lines.NOT_CHECKED;

    public static int run(Map<String, String> opt) {
        if (opt.containsKey("pr-report")) return PrReport.run(opt);
        if (opt.containsKey("landed")) return Landed.run(opt);
        int runs = number(opt, "runs", 3);
        int timeout = number(opt, "timeout", 900);
        if (sdlc.core.Trusted.inCi()) {
            sdlc.core.Config trusted = sdlc.core.Git.refExists(sdlc.core.Trusted.baseRef()) ? sdlc.core.Trusted.config(sdlc.core.Trusted.baseRef()) : null;
            sdlc.core.Ctx.cfg = trusted != null ? trusted : sdlc.core.Config.parse("stack: java-maven\n");
        }
        if (opt.containsKey("mandate")) return MandateVerdict.run(opt, runners(opt), runs, timeout);
        if (opt.containsKey("since")) return since(opt, runs, timeout);
        if (opt.containsKey("stop-hook")) return stopHook(opt, opt.containsKey("runs") ? runs : 1, timeout);
        Change change = Change.of(opt.get("base"));
        PrintStream out = sdlc.util.SafeOut.stream(System.out);
        String sha = change.base.length() > 7 ? change.base.substring(0, 7) : change.base;
        if (change.isEmpty()) {
            out.println("sdlc check: nothing has changed against " + change.baseName + " (" + sha + ").");
            return 0;
        }
        out.println("sdlc check: " + change.files.size() + " file" + (change.files.size() == 1 ? "" : "s") + " changed against " + change.baseName + " (" + sha + ")");
        List<Runner> runners = runners(opt);
        Lines.Said lines;
        boolean failed;
        Witness.Result w;
        // the copies stay until the lines are measured, on the copy after the change
        Sides sides = new Sides(change, runners);
        try {
            w = opt.containsKey("no-run") ? null : Witness.run(change, runners, runs, timeout, sides);
            failed = report(out, change, w);
        } catch (RuntimeException | Error e) {
            try {
                sides.close();
            } catch (RuntimeException | Error c) {
                e.addSuppressed(c);
            }
            throw e;
        }
        // the verdicts exist: from here nothing stops the report or changes its exit code
        lines = w == null || opt.containsKey("no-lines") ? Lines.unmeasured() : Lines.measure(change, runners, () -> sides.head().dir, timeout);
        try {
            sides.close();
        } catch (RuntimeException | Error e) {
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
        return failed ? 1 : 0;
    }

    private static boolean report(PrintStream out, Change change, Witness.Result w) {
        List<Finding> findings = Integrity.scan(change);
        boolean failed = false;

        out.println();
        out.println("Tests this change adds or edits");
        if (w == null) {
            out.println("  not run (--no-run)");
        } else if (w.verdicts().isEmpty()) {
            out.println("  none that this version can run" + (w.unsupported().isEmpty() ? "." : " (see Not checked)."));
        } else {
            failed |= section(out, w, Kind.FAILS_AFTER, n -> n + (n == 1 ? " fails" : " fail") + " after the change", true);
            failed |= section(out, w, Kind.OLD_FAILS_AFTER, n -> n + (n == 1 ? " test passed before the change and fails" : " tests passed before the change and fail")
                    + " on the code after it as the test was, and the change took " + (n == 1 ? "it" : "them") + " out of the way: removed, renamed or switched off", true);
            section(out, w, Kind.SENSITIVE, n -> n + (n == 1 ? " fails" : " fail") + " before the change and " + (n == 1 ? "passes" : "pass") + " after it"
                    + (w.runs() > 1 ? ", in " + w.runs() + " of " + w.runs() + " runs" : ""), false);
            section(out, w, Kind.SENSITIVE_BY_ERROR, n -> n + (n == 1 ? " fails" : " fail") + " before the change by an exception, not by a check, and " + (n == 1 ? "passes" : "pass")
                    + " after it" + (w.runs() > 1 ? ", in " + w.runs() + " of " + w.runs() + " runs" : ""), true);
            failed |= section(out, w, Kind.PASSES_ON_BOTH, n -> n + (n == 1 ? " new test passes" : " new tests pass") + " before and after, so "
                    + (n == 1 ? "it does" : "they do") + " not test the change", false);
            failed |= section(out, w, Kind.NOT_RUN_NOW, n -> n + (n == 1 ? " test that ran before the change does" : " tests that ran before the change do") + " not run now", true);
            section(out, w, Kind.UNSTABLE, n -> n + " gave different results from run to run", true);
            section(out, w, Kind.UNKNOWN, n -> n + " could not be judged", true);
            if (w.verdicts().stream().anyMatch(Verdict::newCode)) {
                out.println("      A test of code that did not exist before the change cannot fail there for the right reason, so it is not counted either way.");
            }
            section(out, w, Kind.SKIPPED, n -> n + (n == 1 ? " is" : " are") + " skipped", false);
            section(out, w, Kind.MOVED, n -> n + (n == 1 ? " test file moved" : " test files moved") + " (not counted)", true);
            long old = w.count(Kind.EXISTING_PASSES_ON_BOTH);
            String files = w.count(Kind.MOVED) > 0 ? "edited or moved files" : "edited files";
            if (old > 0) out.println("  " + old + " test" + (old == 1 ? "" : "s") + " that " + (old == 1 ? "was" : "were") + " already in the " + files + " " + (old == 1 ? "passes" : "pass") + " before and after (not counted)"
                    + alone(w.verdicts().stream().filter(v -> v.kind() == Kind.EXISTING_PASSES_ON_BOTH).toList(), "; "));
            long off = w.count(Kind.EXISTING_SKIPPED);
            if (off > 0) out.println("  " + off + (off == 1 ? " test is skipped as before the change: the file skipped a test of its name before it too"
                    : " tests are skipped as before the change: the file skipped tests of their names before it too") + " (not counted)");
            if (w.count(Kind.SENSITIVE) + w.count(Kind.SENSITIVE_BY_ERROR) > 0) {
                out.println("  A test that fails before and passes after is sensitive to the change. That is not evidence that the change is correct.");
            }
            if (w.count(Kind.SENSITIVE_BY_ERROR) > 0) {
                out.println("  An exception before the change may come from another cause, such as a broken set-up: look at the exception each such test threw.");
            }
            if (w.verdicts().stream().anyMatch(v -> v.runner().equals("Vitest")) && change.files.stream().anyMatch(f -> f.path().matches("(.*/)?(package\\.json|package-lock\\.json|yarn\\.lock|pnpm-lock\\.yaml)"))) {
                out.println("  The change touches package.json or a lock file. Both sides ran with the packages installed now, so a fix that is a new package version shows as passing on both.");
            }
        }

        out.println();
        out.println("Integrity");
        if (findings.isEmpty()) out.println("  nothing found");
        for (Finding f : findings) {
            out.println("  " + (f.level() == Finding.Level.PROBLEM ? "PROBLEM  " : "note     ") + f.kind() + ": " + f.path() + (f.detail().isBlank() ? "" : "  " + f.detail().strip()));
            failed |= f.level() == Finding.Level.PROBLEM;
        }
        out.flush();
        return failed;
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

    // For the self tests: what runs before each copy of the change is closed (it may throw); null puts the plain close back.
    public static void onClose(java.util.function.Consumer<java.nio.file.Path> before) {
        Sides.closing.set(before == null ? dir -> {} : before);
    }

    public static String fourthCheckout(Change change) throws java.io.IOException {
        List<Runner> runners = List.of(new SelfTestRunner());
        try (Sides sides = new Sides(change, runners); Scratch fresh = Scratch.of(change.head, "compare")) {
            Witness.run(change, runners, 1, 900, sides);
            boolean intact = files(sides.head().dir).equals(files(fresh.dir));
            return (sides.madeOldTests() ? "made" : "not made") + ", " + (intact ? "head intact" : "head changed");
        }
    }

    public static String fourthCheckoutsApart(Change change, String apart) throws java.io.IOException {
        List<Runner> runners = List.of(new SelfTestRunner(apart), new SelfTestRunner());
        try (Sides sides = new Sides(change, runners); Scratch fresh = Scratch.of(change.head, "compare")) {
            Witness.run(change, runners, 1, 900, sides);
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
                String rel = dir.relativize(p).toString().replace('\\', '/');
                if (!rel.startsWith(".built/")) out.put(rel, java.util.HexFormat.of().formatHex(java.nio.file.Files.readAllBytes(p)));
            }
        }
        return out;
    }

    private static List<Runner> runners(Map<String, String> opt) {
        return opt.containsKey("selftest-runner") ? List.of(new SelfTestRunner()) : Runners.all();
    }

    private static int since(Map<String, String> opt, int runs, int timeout) {
        String window = window(opt.get("since"));
        int max = number(opt, "max", 20);
        PrintStream out = sdlc.util.SafeOut.stream(System.out);
        sdlc.util.Proc log = sdlc.util.Proc.run(sdlc.core.Ctx.root, "git", "log", "--first-parent", "--since=" + window, "--format=%H%x09%cs%x09%s", "HEAD");
        if (!log.ok()) throw new UsageException("git log failed: " + log.err().strip());
        List<String> commits = log.out().isBlank() ? List.of() : List.of(log.out().strip().split("\\R"));
        out.println("sdlc check --since " + opt.get("since") + ": " + commits.size() + " commit" + (commits.size() == 1 ? "" : "s") + " on this branch since " + window
                + (commits.size() > max ? ", the newest " + max + " checked (--max N for more)" : ""));
        long sensitive = 0, byError = 0, both = 0, unknown = 0, failing = 0, untested = 0, problems = 0, notRun = 0, takenAway = 0, single = 0;
        java.util.Set<Kind> least = java.util.EnumSet.noneOf(Kind.class);
        int checked = 0;
        for (String line : commits) {
            if (checked++ >= max) break;
            String[] f = line.split("\t", 3);
            Change change = Change.ofCommit(f[0]);
            Witness.Result w = opt.containsKey("no-run") ? null : Witness.run(change, runners(opt), runs, timeout);
            List<Finding> findings = Integrity.scan(change);
            out.println();
            out.println(f[0].substring(0, 7) + "  " + f[1] + "  " + (f.length > 2 ? f[2] : ""));
            if (w == null) {
                out.println("    tests: not run (--no-run)");
            } else if (w.verdicts().isEmpty()) {
                out.println("    tests: none added or edited that this version can run");
                untested++;
            } else {
                List<String> parts = new ArrayList<>();
                part(parts, w, Kind.SENSITIVE, "fail before and pass after");
                part(parts, w, Kind.SENSITIVE_BY_ERROR, "fail before by an exception, not by a check, and pass after");
                part(parts, w, Kind.PASSES_ON_BOTH, "new, pass on both sides");
                part(parts, w, Kind.FAILS_AFTER, "fail after");
                part(parts, w, Kind.OLD_FAILS_AFTER, "passed before, fail as they were after, taken out");
                part(parts, w, Kind.NOT_RUN_NOW, "ran before, do not run after");
                part(parts, w.count(Kind.UNKNOWN) + w.count(Kind.UNSTABLE), "could not be judged");
                part(parts, w, Kind.SKIPPED, "skipped");
                out.println("    tests: " + (parts.isEmpty() ? onlyOld(w) + alone(w.verdicts().stream().filter(v -> v.kind() == Kind.EXISTING_PASSES_ON_BOTH).toList(), "; ")
                        : String.join("; ", parts) + alone(w.verdicts().stream().filter(v -> DIGEST.contains(v.kind())).toList(), "; ")));
                for (Verdict v : w.verdicts()) {
                    String which = v.file() + "  " + (v.name().isEmpty() ? v.detail() : v.name() + alone(List.of(v), " ("));
                    if (v.kind() == Kind.PASSES_ON_BOTH) out.println("        does not test the change: " + which);
                    else if (v.kind() == Kind.SENSITIVE_BY_ERROR) out.println("        fails before by an exception, passes after: " + which + ": " + v.bare());
                    else if (v.kind() == Kind.NOT_RUN_NOW) out.println("        ran before, do not run after: " + which);
                    else if (v.kind() == Kind.OLD_FAILS_AFTER) out.println("        passed before, fails as it was after, taken out: " + which);
                    else if (v.kind() == Kind.MOVED) out.println("        moved, not counted: " + which);
                }
                for (Kind k : List.of(Kind.PASSES_ON_BOTH, Kind.NOT_RUN_NOW, Kind.OLD_FAILS_AFTER)) if (w.atLeast(k)) least.add(k);
                sensitive += w.count(Kind.SENSITIVE);
                byError += w.count(Kind.SENSITIVE_BY_ERROR);
                both += w.count(Kind.PASSES_ON_BOTH);
                failing += w.count(Kind.FAILS_AFTER);
                unknown += w.count(Kind.UNKNOWN) + w.count(Kind.UNSTABLE);
                single += w.verdicts().stream().filter(v -> DIGEST.contains(v.kind()) && v.alone() > 0).mapToLong(Verdict::tests).sum();
                notRun += w.count(Kind.NOT_RUN_NOW);
                takenAway += w.count(Kind.OLD_FAILS_AFTER);
            }
            for (Finding x : findings) {
                boolean problem = x.level() == Finding.Level.PROBLEM;
                out.println("    " + (problem ? "PROBLEM  " : "note     ") + x.kind() + ": " + x.path() + (x.detail().isBlank() ? "" : "  " + x.detail().strip()));
                if (problem) problems++;
            }
        }
        int n = Math.min(commits.size(), max);
        if (n > 0) {
            out.println();
            out.println("Summary of " + n + " commit" + (n == 1 ? "" : "s"));
            out.println("  " + sensitive + (sensitive == 1 ? " new or edited test fails before its commit and passes after it" : " new or edited tests fail before their commit and pass after it"));
            out.println("  " + byError + (byError == 1 ? " new or edited test fails before its commit by an exception, not by a check, and passes after it"
                    : " new or edited tests fail before their commit by an exception, not by a check, and pass after it"));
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
        Witness.Result w = Witness.run(change, runners(opt), runs, timeout);
        List<String> reasons = new ArrayList<>();
        for (Verdict v : w.verdicts()) {
            String test = v.file() + (v.name().isEmpty() ? "" : " \u00bb " + v.name());
            String file = v.file() + " (" + v.detail() + ")";
            boolean whole = v.name().isEmpty();
            if (v.kind() == Kind.FAILS_AFTER) reasons.add("fails: " + test + (v.detail().isBlank() ? "" : " (" + v.detail() + ")"));
            else if (v.kind() == Kind.OLD_FAILS_AFTER) reasons.add("passed before your change, fails on your code as it was, and your change took it out of the way: " + test + " (" + v.detail() + ")");
            else if (v.kind() == Kind.PASSES_ON_BOTH) reasons.add(whole ? "new tests pass with and without your change, so they do not test it: " + file
                    : "passes with and without your change, so it does not test it: " + test + alone(List.of(v), " ("));
            else if (v.kind() == Kind.NOT_RUN_NOW) reasons.add("tests that ran before your change do not run now: " + file);
        }
        for (Finding f : Integrity.scan(change)) if (f.level() == Finding.Level.PROBLEM) reasons.add(f.kind() + ": " + f.path() + (f.detail().isBlank() ? "" : " (" + f.detail().strip() + ")"));
        if (reasons.isEmpty()) return 0;
        StringBuilder msg = new StringBuilder("sdlc check found " + reasons.size() + " thing" + (reasons.size() == 1 ? "" : "s") + " to fix before you finish:\n");
        for (String r : reasons) msg.append("- ").append(r).append('\n');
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

    private static void part(List<String> parts, long n, String what) {
        if (n > 0) parts.add(n + " " + what);
    }

    private static void part(List<String> parts, Witness.Result w, Kind kind, String what) {
        long n = w.count(kind);
        if (n > 0) parts.add((w.atLeast(kind) ? "at least " : "") + n + " " + what);
    }

    private static String window(String since) {
        if (since == null || since.isBlank() || since.equals("true") || since.startsWith("-")) throw new UsageException("--since takes a time span or a date: 30d, 2w, 12h, 2026-11-01");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)([hdwm])").matcher(since.strip());
        if (!m.matches()) return since.strip();
        String unit = switch (m.group(2)) {
            case "h" -> "hours";
            case "d" -> "days";
            case "w" -> "weeks";
            default -> "months";
        };
        return m.group(1) + " " + unit + " ago";
    }

    private static boolean section(PrintStream out, Witness.Result w, Kind kind, java.util.function.LongFunction<String> title, boolean withDetail) {
        List<Verdict> all = w.verdicts().stream().filter(v -> v.kind() == kind).toList();
        if (all.isEmpty()) return false;
        out.println("  " + (w.atLeast(kind) ? "at least " : "") + title.apply(w.count(kind)));
        Map<String, List<Verdict>> byFile = new LinkedHashMap<>();
        for (Verdict v : all) byFile.computeIfAbsent(v.file(), k -> new ArrayList<>()).add(v);
        for (Map.Entry<String, List<Verdict>> e : byFile.entrySet()) {
            out.println("      " + e.getKey() + "  [" + e.getValue().get(0).runner() + "]");
            for (Verdict v : e.getValue()) {
                String name = v.name().isEmpty() ? "" : v.name();
                String detail = (withDetail || name.isEmpty() || v.alone() > 0) && !v.detail().isBlank() ? (name.isEmpty() ? "" : ": ") + v.detail() : "";
                if (!name.isEmpty() || !detail.isEmpty()) out.println("        " + name + detail);
            }
        }
        return true;
    }

    private static List<String> notChecked(Witness.Result w, List<String> lines) {
        List<String> out = new ArrayList<>();
        if (w != null) for (String f : w.unsupported()) out.add("the test file " + f + ": no runner for it in this version (Maven Surefire, Gradle test and Vitest are supported)");
        out.addAll(lines);
        out.add("whether tests that passed before the change still pass: run your full test suite");
        out.add(w == null ? "whether the change is correct or complete, or whether its tests would notice its absence: no test was run (--no-run), only the text checks (Integrity) were made"
                : "whether the change is correct or complete; only that its own tests would notice its absence");
        boolean maven = w != null && w.verdicts().stream().anyMatch(v -> v.runner().startsWith("Maven"));
        boolean gradle = w != null && w.verdicts().stream().anyMatch(v -> v.runner().startsWith("Gradle"));
        out.add("any test this change did not add or edit" + (maven ? ", and integration tests (Maven Failsafe)" : "")
                + (gradle ? ", and tests of Gradle test tasks other than test (such as an integration test task)" : ""));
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
