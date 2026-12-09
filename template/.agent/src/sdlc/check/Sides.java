package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import sdlc.core.UsageException;

final class Sides implements AutoCloseable {
    private final Change change;
    private final List<Runner> runners;
    private Scratch head;
    private Scratch base;
    private Scratch old;
    private Scratch truths;
    private final Map<Runner, Scratch> oldTests = new IdentityHashMap<>();

    Sides(Change change, List<Runner> runners) {
        this.change = change;
        this.runners = runners;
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
            for (String gone : change.paths("D")) if (runners.stream().anyMatch(r -> r.support(gone))) Files.deleteIfExists(base.dir.resolve(gone));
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
    Scratch truths(List<String> files) {
        if (truths != null) return truths;
        truths = Scratch.of(change.base, "truths");
        try {
            put(truths, files);
        } catch (IOException e) {
            throw new UsageException("cannot prepare the checkout of the base for what must stay true: " + e.getMessage());
        }
        return truths;
    }

    // Writes these test files over the scratch as they are after the change; one the change deleted is taken away.
    void put(Scratch s, List<String> files) throws IOException {
        List<String> now = new ArrayList<>();
        for (String f : files) {
            if (change.after(f) != null) now.add(f);
            else Files.deleteIfExists(s.dir.resolve(f));
        }
        s.write(change.head, now);
    }

    Scratch oldTests(Runner runner) {
        return oldTests.computeIfAbsent(runner, r -> Scratch.of(change.head, "old-tests"));
    }

    boolean madeOldTests() {
        return !oldTests.isEmpty();
    }

    boolean madeOldTests(Runner runner) {
        return oldTests.containsKey(runner);
    }

    // For the self tests: run before each copy is closed; it may throw.
    static final java.util.concurrent.atomic.AtomicReference<java.util.function.Consumer<java.nio.file.Path>> closing = new java.util.concurrent.atomic.AtomicReference<>(dir -> {});

    // Every copy gets its close, also when the close of another one failed; the first failure is thrown after them all.
    @Override
    public void close() {
        List<Scratch> all = new ArrayList<>();
        for (Scratch s : new Scratch[] {head, base, old, truths}) if (s != null) all.add(s);
        all.addAll(oldTests.values());
        Throwable first = null;
        for (Scratch s : all) {
            try {
                closing.get().accept(s.dir);
                s.close();
            } catch (RuntimeException | Error e) {
                if (first == null) first = e;
                else first.addSuppressed(e);
            }
        }
        if (first instanceof RuntimeException r) throw r;
        if (first instanceof Error e) throw e;
    }
}
