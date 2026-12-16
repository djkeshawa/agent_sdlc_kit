package sdlc.check;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import sdlc.check.Runner.FileRun;
import sdlc.core.Ctx;
import sdlc.core.UsageException;
import sdlc.util.Proc;
import sdlc.util.SafeOut;

/** Advisory local experiment. Keep the candidate tests and undo one contiguous source edit per copy. */
record Isolation(Map<Runner, List<String>> tests, List<Edit> sample, int total, int readable, int sources,
        List<String> skipped, boolean parallel, boolean linked, List<LinkedEdits.Pair> pairs, Set<String> baselineHints) {
    private static final int MAX_FILES = 8, MAX_EDITS = 4, MAX_BYTES = 256 * 1024;

    record Edit(String path, String candidate, int from, int to, String original, String location) {
        void restore(Path root) throws IOException {
            Path file = ReviewPlan.inside(root, path, "source");
            if (!candidate.equals(ReviewPlan.read(file, MAX_BYTES))) throw new IOException("checkout differs");
            Files.writeString(file, candidate.substring(0, from) + original + candidate.substring(to),
                    StandardCharsets.UTF_8, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        }
    }

    // Git counts LF lines. Slice the actual checkouts so CRLF and a missing last newline survive.
    private static List<Integer> offsets(String text) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') starts.add(i + 1);
        if (!text.endsWith("\n") && !text.isEmpty()) starts.add(text.length());
        return starts;
    }

    // Split only where each line keeps a distinct assignment target or function
    // header. Equal counts alone can pair a deleted declaration with a comment
    // and leave its use undefined when the next line is restored on its own.
    private static final Pattern DEFINITION = Pattern.compile(
            "(\\p{javaJavaIdentifierStart}[\\p{javaJavaIdentifierPart}.\\h]*+)(?:=(?![=>])|\\([^(){};]*+\\)\\h*+\\{)");

    private static boolean aligned(ChangeHunk.Hunk h, String old, List<Integer> a, String now, List<Integer> b) {
        if (h.oldCount() != h.newCount() || h.newCount() < 2 || h.newCount() > MAX_EDITS || old == null || now == null) return false;
        Set<String> seen = new LinkedHashSet<>();
        for (int k = 0; k < h.newCount(); k++) {
            int i = h.oldStart() - 1 + k, j = h.newStart() - 1 + k;
            String left = old.substring(a.get(i), a.get(i + 1)).strip(), right = now.substring(b.get(j), b.get(j + 1)).strip();
            var before = DEFINITION.matcher(left);
            var after = DEFINITION.matcher(right);
            if (left.equals(right) || !before.lookingAt() || !after.lookingAt()
                    || !before.group().equals(after.group()) || !seen.add(before.group(1).stripTrailing())) return false;
        }
        return true;
    }

    private record FileEdits(List<Edit> first, int count, List<LinkedEdits.Pair> links) {}

    private static FileEdits edits(String path, Path base, Path head, boolean linked) throws IOException {
        int window = linked ? LinkedEdits.WINDOW : MAX_EDITS;
        Path before = ReviewPlan.inside(base, path, "base source"), after = ReviewPlan.inside(head, path, "candidate source");
        String old = ReviewPlan.read(before, MAX_BYTES), now = ReviewPlan.read(after, MAX_BYTES);
        if (old.indexOf(0) >= 0 || now.indexOf(0) >= 0) throw new IOException("binary source");
        Proc diff = Proc.run(Ctx.root, "git", "-c", "diff.algorithm=myers", "diff", "--no-index", "--unified=0",
                "--inter-hunk-context=0", "--no-color", "--no-ext-diff", "--no-textconv", "--", before.toString(), after.toString());
        if (diff.code() != 1) throw new IOException("diff unavailable");
        var patch = ChangeHunk.parse(diff.out());
        if (patch.problem() != null || patch.hunks().isEmpty()) throw new IOException("no readable text edits");
        List<Integer> a = offsets(old), b = offsets(now);
        boolean java = path.endsWith(".java");
        String oldCode = ReviewSource.codeOnly(old, java), newCode = ReviewSource.codeOnly(now, java);
        List<Edit> edits = new ArrayList<>();
        int lastOld = 0, lastNew = 0, count = 0;
        for (var h : patch.hunks()) {
            int i = h.oldStart() - (h.oldCount() == 0 ? 0 : 1), j = h.newStart() - (h.newCount() == 0 ? 0 : 1);
            if (i < 0 || j < 0 || i + h.oldCount() >= a.size() || j + h.newCount() >= b.size()
                    || a.get(i) < lastOld || b.get(j) < lastNew
                    || !old.substring(lastOld, a.get(i)).equals(now.substring(lastNew, b.get(j)))) throw new IOException("diff mismatch");
            lastOld = a.get(i + h.oldCount());
            lastNew = b.get(j + h.newCount());
            if (aligned(h, oldCode, a, newCode, b)) {
                count += h.newCount();
                for (int k = 0; k < h.newCount() && edits.size() < window; k++) {
                    edits.add(new Edit(path, now, b.get(j + k), b.get(j + k + 1),
                            old.substring(a.get(i + k), a.get(i + k + 1)), path + ":" + (j + k + 1)));
                }
            } else {
                count++;
                if (edits.size() == window) continue;
                String lines = h.newCount() == 0 ? "after-" + j : (j + 1) + (h.newCount() == 1 ? "" : "-" + (j + h.newCount()));
                edits.add(new Edit(path, now, b.get(j), lastNew, old.substring(a.get(i), lastOld), path + ":" + lines));
            }
        }
        if (!old.substring(lastOld).equals(now.substring(lastNew))) throw new IOException("diff mismatch");
        if (linked && !java && newCode == null) newCode = ReviewSource.linkHints(now);
        return new FileEdits(edits, count, linked ? LinkedEdits.find(edits, newCode, java) : List.of());
    }

    // Read both existing scratch trees before any build can change them. The baseline has the
    // candidate test overlay, so exclude all runner support paths as well as configured tests.
    static Isolation prepare(Change change, List<Runner> runners, Sides sides, boolean linked) {
        Path head = sides.head().dir;
        var tests = Witness.owned(change, runners, head, new ArrayList<>());
        List<FileEdits> files = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        int sources = 0;
        if (!tests.isEmpty()) {
            Path base = sides.base().dir;
            for (String path : change.paths("M")) {
                if (change.modeOnly.contains(path) || path.length() > 512 || ReviewPlan.notSource(path) != null
                        || change.submodules.contains(path)
                        || Integrity.testFile(path, Ctx.cfg.list("paths.test"))
                        || runners.stream().anyMatch(r -> r.support(path) || r.runs(head, path) || r.runs(base, path))) continue;
                if (++sources > MAX_FILES) continue;
                try {
                    files.add(edits(path, base, head, linked));
                } catch (IOException | UsageException e) {
                    skipped.add(path);
                }
            }
        }
        int total = files.stream().mapToInt(FileEdits::count).sum();
        List<Edit> sample = new ArrayList<>();
        // Spread a small budget over files before taking a second edit from any file.
        for (int i = 0; sample.size() < Math.min(total, MAX_EDITS); i++) {
            for (FileEdits file : files) {
                if (i < file.first().size() && sample.size() < MAX_EDITS) sample.add(file.first().get(i));
            }
        }
        boolean parallel = tests.keySet().stream().allMatch(sides::canOverlap);
        return new Isolation(tests, sample, total, files.size(), sources, skipped, parallel, linked,
                files.stream().flatMap(f -> f.links().stream()).toList(), sides.baselineHints);
    }

    void report(Change change, Witness.Result result, Acceptance.Result review, int timeout, PrintStream out) {
        out.println();
        out.println("Isolation (advisory) | Undo one edit at a time with the supported changed tests of the same language.");
        if (result.after().isEmpty() || result.runs() < 1) {
            out.println("Isolation unavailable | No changed test results.");
            return;
        }
        for (String hint : baselineHints) {
            out.println("Baseline hint | " + SafeOut.oneLine(IsolationFeedback.describe(hint)));
        }
        for (String path : skipped) {
            out.println("Isolation skipped | " + path + " | Need two regular UTF-8 sources up to 256 KiB and a readable diff.");
        }
        if (sources > MAX_FILES) out.println("Isolation skipped | " + (sources - MAX_FILES) + " more source files beyond the limit.");
        out.println("Isolation sample | " + sample.size() + " of " + total + " edits across " + readable
                + " readable modified source " + (readable == 1 ? "file" : "files") + ". New, deleted and mode-only files excluded.");
        var patch = new Suite(tests, result.after(), null);
        Suite reviewer = null;
        if (review != null && !review.passed()) {
            out.println("Reviewer replay skipped | Acceptance and any review plan must pass first.");
        } else if (review != null) {
            Map<String, List<FileRun>> observed = new LinkedHashMap<>();
            review.observed().forEach((file, run) -> observed.put(file, List.of(run)));
            reviewer = new Suite(review.groups(), observed, review.suite());
            out.println("Reviewer tests run separately on surviving edits only.");
        }
        int bound = Math.min(120, timeout), repeats = Math.min(2, result.runs());
        List<Edit> pending = new ArrayList<>();
        int detected = 0, survived = 0, caughtByReviewer = 0;
        boolean overlap = parallel && review == null;
        List<Outcome> singleResults = overlap ? patch.overlap(change, sample, bound, repeats) : List.of();
        for (int i = 0; i < sample.size(); i++) {
            Edit edit = sample.get(i);
            Outcome outcome = overlap ? singleResults.get(i) : patch.probe(change, edit, bound, repeats);
            outcome.print(out, "ISOLATE", edit);
            if (outcome.status() == Status.DETECTED) detected++;
            if (outcome.status() == Status.INCONCLUSIVE) pending.add(edit);
            if (outcome.status() != Status.SURVIVED) continue;
            survived++;
            if (reviewer != null) {
                Outcome extra = reviewer.probe(change, edit, bound, repeats);
                extra.print(out, "REVIEWER", edit);
                if (extra.status() == Status.DETECTED) caughtByReviewer++;
            }
        }
        if (sample.isEmpty()) return;
        out.println("Changed tests | " + detected + " detected, " + survived + " survived, "
                + (sample.size() - detected - survived) + " inconclusive."
                + (caughtByReviewer == 0 ? "" : " Reviewer tests caught " + caughtByReviewer + " of the survivors."));
        if (survived > 0) out.println("A surviving edit may preserve behavior. If it matters, add a test that fails without it.");
        if (linked) {
            List<Edit> trials = LinkedEdits.select(pairs, sample, pending, repeats, out);
            List<Outcome> results = overlap ? patch.overlap(change, trials, bound, repeats) : List.of();
            for (int i = 0; i < trials.size(); i++) {
                Edit edit = trials.get(i);
                Outcome outcome = overlap ? results.get(i) : patch.probe(change, edit, bound, repeats);
                outcome.print(out, "LINKED", edit);
            }
        }
    }

    private enum Status { DETECTED, SURVIVED, INCONCLUSIVE }

    private record Outcome(Status status, String detail) {
        void print(PrintStream out, String label, Edit edit) {
            out.println(label + " | " + status + " | " + edit.location() + " | " + SafeOut.oneLine(detail));
        }
    }

    private static Outcome unknown(String why) {
        return new Outcome(Status.INCONCLUSIVE, why);
    }

    private record Hit(String file, String suite, String name) {}

    private record Suite(Map<Runner, List<String>> tests, Map<String, List<FileRun>> after, Acceptance reviewer) {
        // Keep two independent builds busy even when one edit fails to compile
        // before its neighbour can finish both runs. Emit results in sample order.
        List<Outcome> overlap(Change change, List<Edit> edits, int timeout, int repeats) {
            if (edits.size() < 2) return edits.stream().map(e -> probe(change, e, timeout, repeats)).toList();
            AtomicInteger next = new AtomicInteger();
            Outcome[] results = new Outcome[edits.size()];
            Runnable worker = () -> {
                for (int i = next.getAndIncrement(); i < results.length; i = next.getAndIncrement()) {
                    results[i] = probe(change, edits.get(i), timeout, repeats);
                }
            };
            var other = CompletableFuture.runAsync(worker);
            try {
                worker.run();
                other.join();
                return List.of(results);
            } finally {
                // Wait for both scratch trees to be closed even when a runner throws.
                other.handle((value, failure) -> null).join();
            }
        }

        Outcome probe(Change change, Edit edit, int timeout, int repeats) {
            boolean java = edit.path().endsWith(".java");
            Map<Runner, List<String>> groups = new LinkedHashMap<>();
            for (var entry : tests.entrySet()) {
                if (java && !edit.path().contains("/") && !(entry.getKey() instanceof Standalone)) continue;
                List<String> files = entry.getValue().stream().filter(f -> f.endsWith(".java") == java).toList();
                if (files.isEmpty()) continue;
                for (String file : files) {
                    List<FileRun> clean = after.getOrDefault(file, List.of());
                    if (clean.isEmpty() || !ReviewPlan.strictClean(clean.get(0))
                            || clean.stream().anyMatch(run -> !ReviewPlan.cleanMatch(clean.get(0), run))) {
                        return unknown("Need clean, consistent candidate results for " + file);
                    }
                }
                groups.put(entry.getKey(), files);
            }
            if (groups.isEmpty()) return unknown("No matching test files in this suite.");
            Set<Hit> previous = Set.of();
            for (int n = 0; n < repeats; n++) {
                Set<Hit> hits = new LinkedHashSet<>();
                IsolationFeedback feedback = new IsolationFeedback();
                try (Scratch copy = Scratch.of(change.head, "isolate")) {
                    edit.restore(copy.dir);
                    if (reviewer != null) reviewer.overlay(copy);
                    for (var entry : groups.entrySet()) {
                        var runs = entry.getKey().run(copy.dir, entry.getValue(), timeout);
                        for (String file : entry.getValue()) {
                            FileRun run = runs.get(file);
                            String problem = feedback.problem(file, after.get(file).get(0), run);
                            if (problem != null) return unknown(file + " | " + problem);
                            for (var c : run.cases()) {
                                if (ReviewPlan.assertion(c)) hits.add(new Hit(file, c.suite(), c.name()));
                            }
                        }
                    }
                } catch (IOException | UsageException e) {
                    return unknown("Could not prepare or run a fresh copy.");
                }
                String mixed = feedback.mixed();
                if (mixed != null) return unknown(mixed);
                if (n > 0 && !previous.equals(hits)) return unknown("Different results between copies.");
                previous = hits;
            }
            String runs = repeats == 1 ? "1 run" : repeats + " runs";
            if (previous.isEmpty()) return new Outcome(Status.SURVIVED, "Tests still passed in " + runs);
            Hit first = previous.iterator().next();
            return new Outcome(Status.DETECTED, first.file() + " # " + first.name()
                    + (previous.size() > 1 ? " and " + (previous.size() - 1) + " more" : "") + " | " + runs);
        }

    }
}
