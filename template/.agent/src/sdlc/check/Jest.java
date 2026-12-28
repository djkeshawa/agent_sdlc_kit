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

/** Use the project's Jest configuration and its own installed CLI. */
final class Jest extends NodePackages {
    private static final Pattern DIRECTORY = Pattern.compile("(?:.*/)?__tests__/.*\\.[cm]?[jt]sx?");

    private static final Pattern MATCHER = Pattern.compile("Error: (?:\u001b\\[\\d+m)*expect\\(");

    @Override public String name() { return "Jest"; }

    private static Object manifest(Path dir) {
        try {
            Path file = dir.resolve("package.json");
            return Files.isRegularFile(file) ? Json.parseStrict(Files.readString(file)) : null;
        } catch (IOException | IllegalArgumentException e) {
            return null; // An unreadable manifest cannot establish ownership or a preference.
        }
    }

    @Override
    boolean declares(Path dir) {
        Object pkg = manifest(dir);
        return pkg != null && DEPENDENCIES.stream().anyMatch(section -> Json.map(Json.at(pkg, section)).containsKey("jest"));
    }

    // Use a simple script as a preference, without executing it or guessing at a composite script.
    private static String preferred(Path checkout, String dir) {
        String script = Json.str(manifest(checkout.resolve(dir)), "scripts.test").strip();
        return script.matches("(?:jest|vitest)(?: +[a-zA-Z0-9_./=-]+)*") ? script.split(" ")[0] : "";
    }

    @Override public java.util.function.Predicate<String> tests(Path checkout) {
        var owned = Runners.byFolder(checkout, file -> {
            String jest = project(checkout, file);
            if (jest == null) return false;
            String vitest = Runners.VITEST.project(checkout, file);
            return vitest == null || jest.length() > vitest.length()
                    || jest.equals(vitest) && !preferred(checkout, jest).equals("vitest");
        });
        return file -> (testFile(file) || DIRECTORY.matcher(file).matches()) && owned.apply(file);
    }

    @Override
    public Map<String, FileRun> run(Path checkout, List<String> files, int timeoutSeconds) {
        Map<String, FileRun> out = new LinkedHashMap<>();
        Map<String, List<String>> projects = new LinkedHashMap<>();
        var jest = projects(checkout);
        var vitest = Runners.VITEST.projects(checkout);
        Map<String, String> preferences = new LinkedHashMap<>();
        for (String file : files) {
            String dir = jest.apply(file);
            if (dir == null) out.put(file, FileRun.failed("No package declares Jest on this version"));
            else if (dir.equals(vitest.apply(file)) && !preferences.computeIfAbsent(dir, d -> preferred(checkout, d)).equals("jest")) {
                out.put(file, FileRun.failed("This package names both Jest and Vitest. Run the intended suite manually."));
            } else projects.computeIfAbsent(dir, k -> new ArrayList<>()).add(file);
        }
        projects.forEach((dir, group) -> {
            Path entry = Scratch.own(checkout) ? NodePackages.dependencies(checkout, dir, "jest/bin/jest.js") : null;
            if (entry == null) {
                group.forEach(f -> out.put(f, FileRun.failed(Scratch.own(checkout) ? "Cannot link local Jest. Check installed node_modules and symlink permissions." : Scratch.GONE)));
                return;
            }
            try (var temps = new Scratch.Temps()) {
                Path tmp = temps.dir("jest");
                Path report = tmp.resolve("results.json");
                List<String> cmd = new ArrayList<>(List.of("node", entry.toString(), "--ci", "--runInBand", "--json",
                        "--outputFile=" + report, "--runTestsByPath"));
                for (String f : group) cmd.add(checkout.resolve(f).toString());
                Proc p = Proc.runBuild(checkout.resolve(dir), Map.of("CI", "1"), timeoutSeconds, null, null, cmd.toArray(String[]::new));
                if (p.code() == 124) group.forEach(f -> out.put(f, FileRun.timedOut(timeoutSeconds)));
                else out.putAll(read(report, checkout, group, p.code()));
            } catch (IOException | IllegalArgumentException e) {
                group.forEach(f -> out.put(f, FileRun.failed("Could not verify Jest results. " + e.getMessage())));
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
                if (c.failed()) failed++;
            }
            if (cases.isEmpty() || !(failed > 0 ? "failed" : "passed").equals(Json.str(suite, "status"))) {
                throw new IOException("Check loading and suite hooks for " + file);
            }
            total += cases.size();
            failures += failed;
            results.put(file, FileRun.reported(cases, null));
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
        // Jest before 27 ran tests with Jasmine, which cannot retry and reports neither field.
        Map<String, Object> fields = Json.map(test);
        boolean jasmine = !fields.containsKey("invocations") && !fields.containsKey("retryReasons");
        if (!jasmine && !"1".equals(Json.str(test, "invocations")) || !Json.list(Json.at(test, "retryReasons")).isEmpty()) {
            throw new IOException("Jest retried a test or did not report its invocation count for " + name);
        }
        if ("passed".equals(status)) return new Case(file, name, Status.PASSED, "", "");
        if (!"failed".equals(status)) throw new IOException("Unknown Jest result for " + name);
        // Jest serializes thrown exceptions as {}. Only a structured matcher failure is evidence.
        List<Object> details = Json.list(Json.at(test, "failureDetails"));
        if (details.size() == 1 && Json.at(details.get(0), "matcherResult.pass") instanceof Boolean) {
            return new Case(file, name, Status.FAILED, "AssertionError", "Jest assertion failed");
        }
        if (jasmine && !fields.containsKey("failureDetails") && Json.list(fields.get("failureMessages")).stream().allMatch(m -> MATCHER.matcher(String.valueOf(m)).lookingAt())) {
            return new Case(file, name, Status.FAILED, "AssertionError", "Jest assertion failed");
        }
        return new Case(file, name, Status.ERRORED, "Error", "Jest reported an exception or unclassified failure");
    }
}
