package sdlc.check;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import sdlc.core.Git;
import sdlc.core.Trusted;
import sdlc.core.UsageException;

final class Sides implements AutoCloseable {
    private final Change change;
    private final List<Runner> runners;
    private Scratch head;
    private Scratch base;
    private Scratch old;
    private Scratch truths;
    private final Map<TestBatch, Scratch> oldTests = new IdentityHashMap<>();

    private final boolean parallel;
    private final boolean isolate;
    // Pass A sees the baseline results before the scratch trees are closed.
    // Retain only bounded diagnostics for the subsequent advisory report.
    final java.util.Set<String> baselineHints = new java.util.LinkedHashSet<>();

    void baselineHint(Runner.FileRun run) {
        if (isolate && run != null && run.isolationHint() != null && baselineHints.size() < 4) {
            baselineHints.add(run.isolationHint());
        }
    }

    Sides(Change change, List<Runner> runners) {
        this(change, runners, false);
    }

    Sides(Change change, List<Runner> runners, boolean parallel) {
        this(change, runners, parallel, false);
    }

    Sides(Change change, List<Runner> runners, boolean parallel, boolean isolate) {
        this.isolate = isolate;
        this.parallel = parallel;
        this.change = change;
        this.runners = runners;
    }

    // Standalone drivers have separate class directories. Overlap them only when the
    // caller opted into both isolation and parallel builds, never in an existing mode.
    boolean canOverlap(TestBatch runner) {
        return parallel && (runner instanceof Runners.Maven || runner instanceof Jest || isolate && runner instanceof Standalone);
    }

    Scratch head() {
        if (head == null) head = Scratch.of(change.head, "after");
        return head;
    }

    Scratch base() {
        if (base != null) return base;
        base = Scratch.of(change.base, "before");
        try {
            List<String> support = new ArrayList<>();
            for (String path : change.paths("AM")) if (runners.stream().anyMatch(r -> r.support(path))) support.add(path);
            for (String gone : change.paths("D")) if (runners.stream().anyMatch(r -> r.support(gone))) base.remove(gone);
            base.write(change.head, support);
        } catch (IOException e) {
            throw new UsageException("cannot prepare the checkout of the base: " + e.getMessage());
        }
        return base;
    }

    Scratch old() {
        if (old == null) old = Scratch.of(change.base, "old");
        return old;
    }

    // The side before the change of what must stay true: the base with only those test files over it, as they are after the change.
    Scratch truths(Collection<String> files) {
        if (truths != null) return truths;
        truths = Scratch.of(change.base, "truths");
        try {
            put(truths, change.head, files);
        } catch (IOException e) {
            throw new UsageException("cannot prepare the checkout of the base for what must stay true: " + e.getMessage());
        }
        return truths;
    }

    // Both trees are immutable in a check. Remember presence only, never a file's contents or a scratch path.
    private final Map<String, Boolean> present = new HashMap<>();

    private void put(Scratch s, String tree, Collection<String> files) throws IOException {
        List<String> unseen = files.stream().filter(change::batchable).map(f -> tree + ":" + f).filter(k -> !present.containsKey(k)).toList();
        Git.prefetch(unseen).keySet().forEach(k -> present.put(k, true));
        List<String> written = new ArrayList<>();
        for (String f : files) {
            if (present.computeIfAbsent(tree + ":" + f, k -> Trusted.read(tree, f) != null)) written.add(f);
            else s.remove(f);
        }
        s.write(tree, written);
    }

    // Restore the other files in one checkout, then discard compiled tests even for files just removed.
    void isolate(Scratch s, TestBatch batch, List<String> files, String file) throws IOException {
        List<String> others = files.stream().filter(f -> !f.equals(file)).toList();
        if (s == oldTests.get(batch)) s.write(change.head, others);
        else {
            put(s, change.base, others);
            if (s == truths) put(s, change.head, List.of(file));
            else s.write(change.head, List.of(file));
        }
        batch.owner().forgetBuilt(s.dir, files);
    }

    void restoreTruths(Runner runner, List<String> files) throws IOException {
        put(truths, change.head, files);
        runner.forgetBuilt(truths.dir, files);
    }

    Scratch oldTests(TestBatch batch) {
        return oldTests.computeIfAbsent(batch, r -> Scratch.of(change.head, "old-tests"));
    }

    boolean madeOldTests() {
        return !oldTests.isEmpty();
    }

    boolean madeOldTests(TestBatch batch) {
        return oldTests.containsKey(batch);
    }

    private List<Scratch> made() {
        List<Scratch> all = new ArrayList<>();
        for (Scratch s : new Scratch[] {head, base, old, truths}) if (s != null) all.add(s);
        all.addAll(oldTests.values());
        return all;
    }

    // A seam of the self tests: the time each copy is taken to have taken, from the time it took.
    static java.util.function.LongUnaryOperator took = n -> n;

    // The time the copies made so far took, and the largest of them, in nanoseconds.
    long madeNanos() {
        return made().stream().mapToLong(s -> took.applyAsLong(s.made)).sum();
    }

    long largestNanos() {
        return made().stream().mapToLong(s -> took.applyAsLong(s.made)).max().orElse(0);
    }

    private long removeBy = Long.MAX_VALUE;
    private java.util.function.LongSupplier clock = System::nanoTime;

    // The time by which the removal of the copies stops, on the clock (Long.MAX_VALUE: none); what is left then is left and said.
    void removeBy(long deadline, java.util.function.LongSupplier on) {
        removeBy = deadline;
        clock = on;
    }

    // For the self tests: run before each copy is closed; it may throw.
    static final java.util.concurrent.atomic.AtomicReference<java.util.function.Consumer<java.nio.file.Path>> closing = new java.util.concurrent.atomic.AtomicReference<>(dir -> {});

    // The copies are removed at once, each in a thread of its own: on a disk that is not busy that takes about as long as the largest. Every copy
    // gets its close, also when the close of another one failed; the first failure is thrown after them all.
    @Override
    public void close() {
        java.util.Queue<Throwable> failed = new java.util.concurrent.ConcurrentLinkedQueue<>();
        List<CompletableFuture<Void>> removing = new ArrayList<>();
        for (Scratch s : made()) {
            try {
                closing.get().accept(s.dir);
                removing.add(CompletableFuture.runAsync(() -> {
                    try {
                        s.close(removeBy, clock);
                    } catch (RuntimeException | Error e) {
                        failed.add(e);
                    }
                }, job -> new Thread(job).start()));
            } catch (RuntimeException | Error e) {
                failed.add(e);
            }
        }
        removing.forEach(CompletableFuture::join);
        Throwable first = failed.poll();
        for (Throwable e; (e = failed.poll()) != null; ) first.addSuppressed(e);
        if (first instanceof RuntimeException r) throw r;
        if (first instanceof Error e) throw e;
    }
}
