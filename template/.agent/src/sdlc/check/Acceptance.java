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

    private Acceptance() {}

    static Acceptance load(String folder) {
        if (folder == null) return null;
        if (folder.isBlank() || folder.equals("true")) throw new UsageException("--acceptance needs an external test directory.");
        Acceptance suite = new Acceptance();
        try {
            Path path = Path.of(folder);
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new UsageException("Expected an acceptance directory without a link: " + folder);
            Path root = path.toRealPath(), project = Ctx.root.toRealPath();
            if (root.startsWith(project) || project.startsWith(root)) throw new UsageException("Keep the acceptance directory separate from the repository.");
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
                    bytes += Files.size(p);
                    if (bytes > 10_000_000) throw new UsageException("Acceptance tests exceed 10 MB.");
                    suite.tests.put(file, Files.readAllBytes(p));
                }
            }
            if (suite.tests.isEmpty()) throw new UsageException("The acceptance directory contains no tests.");
            return suite;
        } catch (IOException | java.io.UncheckedIOException e) {
            throw new UsageException("Cannot read acceptance tests: " + e.getMessage());
        }
    }

    private static UsageException invalid(String file) {
        return new UsageException("Expected only new, regular acceptance test files: " + file);
    }

    boolean check(Change change, List<Runner> runners, int timeout, PrintStream out) {
        try (Scratch copy = Scratch.of(change.head, "acceptance")) {
            Map<Runner, List<String>> groups = new LinkedHashMap<>();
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
                Runner owner = runners.stream().filter(r -> r.runs(copy.dir, file)).findFirst()
                        .orElseThrow(() -> new UsageException("No supported runner for acceptance test: " + file));
                groups.computeIfAbsent(owner, key -> new ArrayList<>()).add(file);
                Files.createDirectories(parent);
                Files.write(target, tests.get(file), StandardOpenOption.CREATE_NEW);
            }
            boolean passed = true;
            for (var group : groups.entrySet()) {
                var results = group.getKey().run(copy.dir, group.getValue(), timeout);
                for (String file : group.getValue()) {
                    Runner.FileRun run = results.get(file);
                    var state = MandateVerdict.outcome(run, file, "");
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
            return passed;
        } catch (IOException e) {
            throw new UsageException("Cannot prepare acceptance tests: " + e.getMessage());
        }
    }
}
