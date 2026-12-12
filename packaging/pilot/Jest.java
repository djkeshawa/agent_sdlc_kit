package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import sdlc.check.JUnitXml.Case;
import sdlc.check.JUnitXml.Status;
import sdlc.util.Json;
import sdlc.util.Proc;

/** Local trial only. Use the project's Jest configuration and its own installed CLI. */
final class Jest implements Runner {
    private static final Pattern DIRECTORY = Pattern.compile("(?:.*/)?__tests__/.*\\.[cm]?[jt]sx?");

    @Override public String name() { return "Jest"; }

    @Override public boolean support(String path) { return Runners.Vitest.testSide(path); }

    private static String project(Path checkout, String path) {
        return Runners.nearest(checkout, path, dir -> {
            Path manifest = dir.resolve("package.json");
            if (!Files.isRegularFile(manifest)) return false;
            try {
                Object pkg = Json.parseStrict(Files.readString(manifest));
                for (String section : List.of("devDependencies", "dependencies", "peerDependencies", "optionalDependencies")) {
                    if (Json.map(Json.at(pkg, section)).containsKey("jest")) return true;
                }
            } catch (IOException | IllegalArgumentException ignored) {
                // An unreadable manifest cannot establish ownership.
            }
            return false;
        });
    }

    // A workspace may be migrating between runners. Respect a simple test script
    // in a dual-runner package, but never execute it or guess at a composite script.
    private static String preferred(Path checkout, String dir) {
        try {
            Object pkg = Json.parseStrict(Files.readString(checkout.resolve(dir).resolve("package.json")));
            String script = Json.str(pkg, "scripts.test").strip();
            if (script.matches("(?:jest|vitest)(?: +[a-zA-Z0-9_./=-]+)*")) return script.split(" ")[0];
        } catch (IOException | IllegalArgumentException ignored) {
            // Report the ambiguity below.
        }
        return "";
    }

    @Override
    public boolean runs(Path checkout, String path) {
        if (!Runners.Vitest.testFile(path) && !DIRECTORY.matcher(path).matches()) return false;
        String jest = project(checkout, path);
        if (jest == null) return false;
        String vitest = Runners.Vitest.project(checkout, path);
        return vitest == null || jest.length() > vitest.length()
                || jest.equals(vitest) && !preferred(checkout, jest).equals("vitest");
    }

    @Override
    public String sharedBySides(Change change, Path checkout, String file) {
        return NodePackages.shared(change, checkout, project(checkout, file));
    }

    @Override
    public Map<String, FileRun> run(Path checkout, List<String> files, int timeoutSeconds) {
        Map<String, FileRun> out = new LinkedHashMap<>();
        Map<String, List<String>> projects = new LinkedHashMap<>();
        for (String file : files) {
            String dir = project(checkout, file);
            if (dir == null) out.put(file, FileRun.failed("No package declares Jest on this version"));
            else if (dir.equals(Runners.Vitest.project(checkout, file)) && !preferred(checkout, dir).equals("jest")) {
                out.put(file, FileRun.failed("This package names both Jest and Vitest. Run the intended suite manually."));
            } else projects.computeIfAbsent(dir, k -> new ArrayList<>()).add(file);
        }
        projects.forEach((dir, group) -> {
            Path entry = NodePackages.dependencies(checkout, dir, "jest/bin/jest.js");
            if (entry == null) {
                group.forEach(f -> out.put(f, FileRun.failed("Cannot link local Jest. Check installed node_modules and symlink permissions.")));
                return;
            }
            Path tmp = null;
            try {
                tmp = Files.createTempDirectory("sdlc-jest");
                Path report = tmp.resolve("results.json");
                List<String> cmd = new ArrayList<>(List.of("node", entry.toString(), "--ci", "--runInBand", "--json",
                        "--outputFile=" + report, "--runTestsByPath"));
                for (String f : group) cmd.add(checkout.resolve(f).toString());
                Proc p = Proc.runBuild(checkout.resolve(dir), Map.of("CI", "1"), timeoutSeconds, null, null, cmd.toArray(String[]::new));
                if (p.code() == 124) group.forEach(f -> out.put(f, FileRun.timedOut(timeoutSeconds)));
                else out.putAll(read(report, checkout, group, p.code()));
            } catch (IOException | IllegalArgumentException e) {
                group.forEach(f -> out.put(f, FileRun.failed("Could not verify Jest results. " + e.getMessage())));
            } finally {
                if (tmp != null) Runners.deleteTree(tmp);
            }
        });
        return out;
    }

    // Bail, unrelated projects, suite startup errors and missing reports must never look like a clean run.
    private static Map<String, FileRun> read(Path report, Path checkout, List<String> files, int exit) throws IOException {
        if (!Files.isRegularFile(report) || Files.size(report) > 50L * 1024 * 1024) {
            throw new IOException("Missing or oversized report (exit " + exit + "). Check Node, Jest and project configuration.");
        }
        Object root = Json.parseStrict(Files.readString(report));
        Map<Path, String> requested = new LinkedHashMap<>();
        for (String file : files) requested.put(checkout.resolve(file).toAbsolutePath().normalize(), file);
        Map<String, FileRun> results = new LinkedHashMap<>();
        int failures = 0;
        int total = 0;
        for (Object suite : Json.list(Json.at(root, "testResults"))) {
            String file = requested.remove(Path.of(Json.str(suite, "name")).normalize());
            if (file == null) throw new IOException("Unexpected or duplicate Jest suite.");
            List<Case> cases = new ArrayList<>();
            int failed = 0;
            for (Object test : Json.list(Json.at(suite, "assertionResults"))) {
                Case c = result(file, test);
                cases.add(c);
                if (c.status() == Status.FAILED || c.status() == Status.ERRORED) failed++;
            }
            if (cases.isEmpty() || !(failed > 0 ? "failed" : "passed").equals(Json.str(suite, "status"))) {
                throw new IOException("Check loading and suite hooks for " + file);
            }
            total += cases.size();
            failures += failed;
            results.put(file, new FileRun(cases, null));
        }
        if (!requested.isEmpty() || !String.valueOf(total).equals(Json.str(root, "numTotalTests"))
                || !String.valueOf(failures).equals(Json.str(root, "numFailedTests"))
                || !"0".equals(Json.str(root, "numRuntimeErrorTestSuites")) || !Boolean.FALSE.equals(Json.at(root, "wasInterrupted"))
                || !Boolean.valueOf(failures == 0).equals(Json.at(root, "success")) || exit != (failures == 0 ? 0 : 1)) {
            throw new IOException("Incomplete or inconsistent Jest report (exit " + exit + ").");
        }
        return results;
    }

    private static Case result(String file, Object test) throws IOException {
        String name = Json.str(test, "fullName");
        if (name.isBlank()) throw new IOException("Unnamed Jest test.");
        String status = Json.str(test, "status");
        if (List.of("pending", "todo", "skipped", "disabled").contains(status)) return new Case(file, name, Status.SKIPPED, "", "");
        if (!"1".equals(Json.str(test, "invocations")) || !Json.list(Json.at(test, "retryReasons")).isEmpty()) {
            throw new IOException("Jest retried a test or did not report its invocation count for " + name);
        }
        if ("passed".equals(status)) return new Case(file, name, Status.PASSED, "", "");
        if (!"failed".equals(status)) throw new IOException("Unknown Jest result for " + name);
        // Jest serializes thrown exceptions as {}. Only a structured matcher failure is evidence.
        List<Object> details = Json.list(Json.at(test, "failureDetails"));
        if (details.size() == 1 && Json.at(details.get(0), "matcherResult.pass") instanceof Boolean) {
            return new Case(file, name, Status.FAILED, "AssertionError", "Jest assertion failed");
        }
        return new Case(file, name, Status.ERRORED, "Error", "Jest reported an exception or unclassified failure");
    }
}
