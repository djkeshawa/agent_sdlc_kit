package sdlc.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import sdlc.core.Ctx;
import sdlc.mandate.Mandate;
import sdlc.util.Proc;

// The start of obligation 2: before anything of the change runs, Vitest is started once in each project the check would run a test in, on a copy of
// the base commit that holds nothing of the change, with a reporter that writes the files Vitest read as its configuration and the files its
// resolved configuration names, and then ends the process: no test file is looked for and no global setup runs. It only raises obligation 2.
public final class VitestStart {
    private VitestStart() {}

    static final String SOURCE = "read from git and from Vitest, started on the code before the change";

    // How the start reaches Vitest; the self tests put a stand-in here. null: Vitest is not installed.
    public interface Starter {
        Proc start(Path checkout, String project, List<String> args, Map<String, String> env, int timeoutSeconds);
    }

    public static volatile Starter starter = VitestStart::node;

    private static final String REPORT_TO = "SDLC_VITEST_START";

    // Vitest 3.2.4 resolves each of these keys to a path from the project's root; pool and the coverage provider only where they are not
    // built in, and an environment is a path where it starts with . or /, read from the root (Vitest's worker reads it so).
    static final String REPORTER = """
            // sdlc check: the files vitest read as its configuration and the files its resolved configuration names, as vitest has them; then the
            // process ends, before any test file is looked for and before any global setup runs
            import { writeFileSync } from 'node:fs';
            import { createRequire } from 'node:module';
            const KEYS = ['setupFiles', 'globalSetup', 'snapshotSerializers', 'runner', 'snapshotEnvironment', 'diff', 'workspace', 'pool', 'environment'];
            const paths = (v) => (typeof v === 'string' ? v : Array.isArray(v) ? v.filter((x) => typeof x === 'string') : undefined);
            const of = (config, vite) => {
              const out = { named: {} };
              if (vite && 'configFile' in vite) out.configFile = typeof vite.configFile === 'string' ? vite.configFile : null;
              if (vite && Array.isArray(vite.configFileDependencies)) out.dependencies = paths(vite.configFileDependencies);
              if (config && typeof config.root === 'string') out.root = config.root;
              for (const k of KEYS) if (config && paths(config[k]) !== undefined) out.named[k] = paths(config[k]);
              const custom = config && config.coverage ? paths(config.coverage.customProviderModule) : undefined;
              if (custom !== undefined) out.named['coverage.customProviderModule'] = custom;
              return out;
            };
            export default class {
              onInit(ctx) {
                try {
                  const report = { version: ctx.version, top: of(ctx.config, ctx.vite && ctx.vite.config) };
                  if ('_workspaceConfigPath' in ctx) report.workspaceFile = typeof ctx._workspaceConfigPath === 'string' ? ctx._workspaceConfigPath : null;
                  if (Array.isArray(ctx.projects)) report.projects = ctx.projects.map((p) => of(p.config, p.vite && p.vite.config));
                  report.required = Object.keys(createRequire(import.meta.url).cache);
                  writeFileSync(process.env.SDLC_VITEST_START, JSON.stringify(report));
                } finally {
                  process.exit(0);
                }
              }
            }
            """;

    record Found(List<String> violated, List<String> unknown) {}

    // null where the check would run no test with Vitest, so nothing was started.
    static Found ask(Mandate m, Change change, List<Runner> runners, Sides sides, int timeout) {
        Set<String> tests = new LinkedHashSet<>();
        for (Mandate.Scenario s : m.scenarios()) tests.add(s.path());
        for (Mandate.Truth t : m.mustStayTrue()) tests.add(t.test());
        for (Change.File f : change.files) tests.add(f.path());
        tests.removeIf(p -> !Runners.Vitest.testFile(p));
        if (tests.isEmpty()) return null;
        Scratch pure = sides.old();
        Set<String> projects = new TreeSet<>();
        for (String path : tests) {
            Runner owner = runners.stream().filter(r -> r.runs(pure.dir, path)).findFirst().orElse(null);
            if (owner instanceof Runners.Vitest) projects.add(Runners.Vitest.project(pure.dir, path));
        }
        if (projects.isEmpty()) return null;
        Set<String> changed = new LinkedHashSet<>();
        for (Change.File f : change.files) changed.add(f.path());
        Reading r = new Reading(pure.dir, changed);
        for (String project : projects) start(pure.dir, project, timeout, r);
        return new Found(new ArrayList<>(r.violated), new ArrayList<>(r.unknown));
    }

    private static void start(Path pure, String project, int timeout, Reading r) {
        String where = project.isEmpty() ? "the top folder" : project;
        Path tmp = null;
        try {
            tmp = Files.createTempDirectory("sdlc-vitest-start");
            Path reporter = tmp.resolve("start.mjs"), report = tmp.resolve("start.json");
            Files.writeString(reporter, REPORTER);
            // A filter that names no file: should the reporter not end the process, no test file is found, so none runs and no global setup.
            List<String> args = List.of("run", "--reporter=" + reporter, "sdlc-start-names-no-file-" + java.util.UUID.randomUUID());
            Proc p = starter.start(pure, project, args, Map.of("CI", "1", REPORT_TO, report.toString()), timeout);
            String no = p == null ? "vitest is not installed in the repository" : p.code() == 124 ? "it did not end within " + timeout + " seconds" : r.read(report, where);
            if (no != null) r.unknown.add(where + " (Vitest, started there on the code before the change, gave no account of the files it reads: " + no + ")");
        } catch (IOException e) {
            r.unknown.add(where + " (Vitest could not be started there on the code before the change: " + e.getMessage() + ")");
        } finally {
            if (tmp != null) Runners.deleteTree(tmp);
        }
    }

    private static Proc node(Path checkout, String project, List<String> args, Map<String, String> env, int timeoutSeconds) {
        Path entry = Runners.Vitest.dependencies(checkout, project);
        if (entry == null) return null;
        List<String> cmd = new ArrayList<>(List.of("node", entry.toString()));
        cmd.addAll(args);
        return Proc.runWithEnv(checkout.resolve(project), env, null, timeoutSeconds, cmd.toArray(new String[0]));
    }

    private static final String BY = "by Vitest's own account of the code before the change";

    private static final long MAX_BYTES = 10L * 1024 * 1024;

    // The keys of a configuration whose values must be paths Vitest resolved; the others may be a name that is no path (a pool or an environment
    // that is built in, a coverage provider that is not custom).
    private static final List<String> RESOLVED = List.of("setupFiles", "globalSetup", "snapshotSerializers", "runner", "snapshotEnvironment", "diff", "workspace");

    private static final class Reading {
        final Path pure;
        final Set<String> changed;
        final Set<String> violated = new LinkedHashSet<>(), unknown = new LinkedHashSet<>();

        Reading(Path pure, Set<String> changed) {
            this.pure = pure;
            this.changed = changed;
        }

        // The reason the report is no report, or null once its paths are placed.
        String read(Path json, String where) {
            Map<String, Object> top;
            List<Map<String, Object>> configs = new ArrayList<>();
            List<String> required;
            try {
                if (!Files.isRegularFile(json, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return "it wrote no account (its reporter did not load or did not run)";
                if (Files.size(json) > MAX_BYTES) return "its account is larger than " + (MAX_BYTES >> 20) + " MB";
                top = sdlc.util.Json.map(sdlc.util.Json.parseStrict(Files.readString(json)));
                if (!(top.get("version") instanceof String) || !(top.get("projects") instanceof List<?> projects) || projects.isEmpty()) return "its account has no version or no projects";
                configs.add(config(top.get("top")));
                for (Object p : projects) configs.add(config(p));
                required = strings(top.get("required"));
            } catch (IOException | RuntimeException e) {
                return "its account cannot be read (" + e.getMessage() + ")";
            }
            for (Map<String, Object> c : configs) {
                if (c.get("configFile") instanceof String file && !real(file).startsWith(pure)) {
                    unknown.add(where + " (Vitest, started there on the code before the change, took the configuration " + file
                            + ", which is outside the copy of the repository it was started in: this check does not believe that account)");
                    return null;
                }
            }
            if (top.get("workspaceFile") instanceof String file) place(file, "Vitest takes it as its workspace file");
            for (Map<String, Object> c : configs) {
                if (c.get("configFile") instanceof String file) place(file, "Vitest takes it as its configuration file");
                for (String dep : strings(c.get("dependencies"))) if (!dep.equals(c.get("configFile"))) place(dep, "Vitest's configuration imports it");
                Map<String, Object> named = sdlc.util.Json.map(c.get("named"));
                for (Map.Entry<String, Object> e : named.entrySet()) {
                    List<String> values = e.getValue() instanceof String one ? List.of(one) : strings(e.getValue());
                    for (String v : values) {
                        boolean env = e.getKey().equals("environment") && (v.startsWith(".") || v.startsWith("/"));
                        String path = env ? Path.of((String) c.get("root")).resolve(v).toString() : v;
                        if (Path.of(path).isAbsolute()) place(path, "Vitest loads it with " + e.getKey());
                        else if (RESOLVED.contains(e.getKey())) unknown.add(v + " (Vitest names it with " + e.getKey() + " and did not resolve it to a path: this check cannot place it)");
                    }
                }
            }
            for (String file : required) place(file, "Vitest's configuration loads it with require");
            return null;
        }

        private static Map<String, Object> config(Object o) {
            Map<String, Object> c = sdlc.util.Json.map(o);
            if (!(c.get("root") instanceof String root) || !Path.of(root).isAbsolute() || !c.containsKey("configFile") || !(c.get("dependencies") instanceof List<?>)
                    || !(c.get("named") instanceof Map<?, ?> named) || !(named.get("setupFiles") instanceof List<?>) || !(named.get("globalSetup") instanceof List<?>)) {
                throw new IllegalArgumentException("a configuration without its root, its file, what it imports or its setup files");
            }
            return c;
        }

        private static List<String> strings(Object o) {
            if (!(o instanceof List<?> list)) throw new IllegalArgumentException("a list that is not one");
            List<String> out = new ArrayList<>();
            for (Object x : list) {
                if (!(x instanceof String s)) throw new IllegalArgumentException("a path that is not text");
                out.add(s);
            }
            return out;
        }

        // A reported path as the repository has it: in the copy, its relative path; in the working folder (a package of the repository that
        // node_modules links to), its path there if git tracks it. A path in an installed package is not counted.
        private void place(String reported, String what) {
            Path given = Path.of(reported).normalize();
            Set<Path> ways = new LinkedHashSet<>(List.of(given, real(reported)));
            Path root = real(Ctx.root.toString());
            for (Path p : ways) {
                boolean copy = p.startsWith(pure);
                if (!copy && !p.startsWith(root)) {
                    if (!installed(p)) unknown.add(reported + " (" + what + ", " + BY + ", and it is outside the repository and outside any node_modules "
                            + "folder: this check cannot place it)");
                    continue;
                }
                Path relative = (copy ? pure : root).relativize(p);
                if (installed(relative)) continue;
                String rel = relative.toString().replace('\\', '/');
                if (!copy && !tracked(rel)) {
                    unknown.add(rel + " (" + what + ", " + BY + ", from the working folder, where git does not track it)");
                    continue;
                }
                if (Files.isDirectory(p)) {
                    if (changed.stream().anyMatch(c -> rel.isEmpty() || c.startsWith(rel + "/"))) unknown.add((rel.isEmpty() ? "the top folder" : rel) + " (" + what + ", " + BY
                            + ", and it is a folder in which the change touches files: this check does not know which of them Vitest loads)");
                    continue;
                }
                if (changed.contains(rel)) violated.add(rel + " (" + what + ", " + BY + ")");
            }
        }

        private static Path real(String path) {
            Path p = Path.of(path).normalize();
            try {
                return p.toRealPath();
            } catch (IOException | RuntimeException e) {
                return p;
            }
        }

        private static boolean installed(Path p) {
            for (Path part : p) if (part.toString().equals("node_modules")) return true;
            return false;
        }

        private static boolean tracked(String rel) {
            Proc p = Proc.run(Ctx.root, "git", "ls-files", "-z", "--", ":(literal)" + rel);
            return p.ok() && !p.out().isEmpty();
        }
    }
}
