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
import java.util.function.Function;
import java.util.regex.Pattern;

import sdlc.core.Ctx;
import sdlc.mandate.Mandate;
import sdlc.util.Proc;

// The start of obligation 2: before anything of the change runs, Vitest is started once in each project the check would run a test in, on a copy of
// the base commit that holds nothing of the change, with a reporter that writes the files Vitest read as its configuration, the files its resolved
// configuration names and the modules its own loader holds, and then ends the process: no test file is looked for and no global setup runs. A hook
// in Node writes down every file Node loads and refuses a file of the working folder, so no file of the change runs. It only raises obligation 2.
public final class VitestStart {
    private VitestStart() {}

    static final String SOURCE = "read from git and from Vitest, started on the code before the change";

    // How the start reaches Vitest; the self tests put a stand-in here. null: Vitest is not installed.
    public interface Starter {
        Proc start(Path checkout, String project, Path hooks, List<String> args, Map<String, String> env, int timeoutSeconds);
    }

    public static volatile Starter starter = VitestStart::node;

    // The environment the started Node inherits; the self tests put a stand-in here.
    public static volatile Function<String, String> inherited = System::getenv;

    // The working folder that the copy of the code before the change must lie outside of; the self tests put a folder here that holds the copy.
    public static volatile java.util.function.Supplier<Path> workingFolder = () -> Ctx.root;

    private static final String REPORT_TO = "SDLC_VITEST_START", LOADED_TO = "SDLC_VITEST_LOADED", WORK = "SDLC_VITEST_WORK";

    static final String HEADER = "sdlc-vitest-start 1";

    // Node runs this before Vitest (--import). module.registerHooks sees import, require and createRequire alike; a Node without it starts nothing.
    static final String HOOKS = """
            // sdlc check: every file Node resolves or loads while Vitest starts is written down; a file of the working folder outside node_modules is
            // refused, so it never runs
            import * as nodeModule from 'node:module';
            import { appendFileSync, realpathSync } from 'node:fs';
            import { fileURLToPath } from 'node:url';
            import { sep } from 'node:path';
            const to = process.env.SDLC_VITEST_LOADED, work = process.env.SDLC_VITEST_WORK;
            const append = appendFileSync, real = realpathSync, toPath = fileURLToPath, quote = JSON.stringify;
            if (typeof nodeModule.registerHooks !== 'function') throw new Error('sdlc check: this Node has no module.registerHooks');
            const seen = (kind, url) => {
              if (typeof url !== 'string' || !url.startsWith('file:')) return;
              let p = toPath(url);
              try { p = real(p); } catch {}
              const refused = (p === work || p.startsWith(work + sep)) && !p.slice(work.length).split(sep).includes('node_modules');
              append(to, (refused ? 'X ' : kind + ' ') + quote(p) + '\\n');
              if (refused) throw new Error('sdlc check: the start may not load ' + p + ', a file of the working folder');
            };
            nodeModule.registerHooks({
              resolve(specifier, context, next) {
                let r;
                try { r = next(specifier, context); } catch (e) { append(to, 'M ' + quote(String(e && e.message)) + '\\n'); throw e; }
                seen('R', r.url);
                return r;
              },
              load(url, context, next) { seen('L', url); return next(url, context); },
            });
            append(to, 'sdlc-vitest-start 1\\n');
            """;

    // Vitest 3.2.4 resolves each of these keys to a path from the project's root; pool and the coverage provider only where they are not
    // built in, and an environment is a path where it starts with . or /, read from the root (Vitest's worker reads it so).
    static final String REPORTER = """
            // sdlc check: the files vitest read as its configuration, the files its resolved configuration names and the modules its own loader
            // holds, as vitest has them; then the process ends, before any test file is looked for and before any global setup runs
            import { writeFileSync } from 'node:fs';
            import { createRequire } from 'node:module';
            const KEYS = ['setupFiles', 'globalSetup', 'snapshotSerializers', 'runner', 'snapshotEnvironment', 'diff', 'workspace', 'pool', 'environment'];
            const paths = (v) => (typeof v === 'string' ? v : Array.isArray(v) ? v.filter((x) => typeof x === 'string') : undefined);
            const keys = (m) => (m && typeof m.keys === 'function' ? [...m.keys()].filter((k) => typeof k === 'string') : undefined);
            const of = (config, server, runner) => {
              const out = { named: {} };
              const vite = server && server.config;
              if (vite && 'configFile' in vite) out.configFile = typeof vite.configFile === 'string' ? vite.configFile : null;
              if (vite && Array.isArray(vite.configFileDependencies)) out.dependencies = paths(vite.configFileDependencies);
              if (config && typeof config.root === 'string') out.root = config.root;
              for (const k of KEYS) if (config && paths(config[k]) !== undefined) out.named[k] = paths(config[k]);
              const custom = config && config.coverage ? paths(config.coverage.customProviderModule) : undefined;
              if (custom !== undefined) out.named['coverage.customProviderModule'] = custom;
              const graph = keys(server && server.moduleGraph && server.moduleGraph.fileToModulesMap);
              if (graph !== undefined) out.graph = graph;
              const cache = keys(runner && runner.moduleCache);
              if (cache !== undefined) out.cache = cache;
              return out;
            };
            const server = (p) => { try { return p.vite; } catch { return undefined; } };
            export default class {
              onInit(ctx) {
                try {
                  const report = { version: ctx.version, top: of(ctx.config, ctx.vite, ctx.runner) };
                  if ('_workspaceConfigPath' in ctx) report.workspaceFile = typeof ctx._workspaceConfigPath === 'string' ? ctx._workspaceConfigPath : null;
                  if (Array.isArray(ctx.projects)) report.projects = ctx.projects.map((p) => of(p.config, server(p), p.runner));
                  report.required = Object.keys(createRequire(import.meta.url).cache);
                  writeFileSync(process.env.SDLC_VITEST_START, JSON.stringify(report));
                } finally {
                  process.exit(0);
                }
              }
            }
            """;

    record Found(List<String> violated, List<String> unknown) {}

    // The options of NODE_OPTIONS that the start lets through, one reason a line: none of them can name a file or code that Node would load.
    private static final List<Pattern> HARMLESS = List.of(
            // a size of memory or a count, in digits
            Pattern.compile("--(max-old-space-size|max-semi-space-size|stack-trace-limit)=[0-9]+"),
            // what Node prints about warnings, deprecations and stack traces
            Pattern.compile("--(enable-source-maps|no-warnings|no-deprecation|trace-warnings|trace-deprecation)"),
            // which algorithms OpenSSL offers
            Pattern.compile("--openssl-legacy-provider"),
            // whether the vm module may build ES modules, as Vitest's vmThreads pool asks
            Pattern.compile("--experimental-vm-modules"),
            // the order of the addresses that a host name resolves to
            Pattern.compile("--dns-result-order=(ipv4first|ipv6first|verbatim)"));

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
        String unsafe = unsafe(pure.dir);
        if (unsafe != null) r.unknown.add(unsafe);
        else for (String project : projects) start(pure.dir, project, timeout, r);
        return new Found(new ArrayList<>(r.violated), new ArrayList<>(r.unknown));
    }

    // Why the start cannot keep the change's code out, or null: an option of Node that it does not let through, or a copy that lies in the working folder.
    private static String unsafe(Path pure) {
        String options = nodeOptions(inherited.apply("NODE_OPTIONS"));
        if (options != null) return options;
        if (Reading.real(pure.toString()).startsWith(Reading.real(workingFolder.get().toString()))) return pure + " (the copy of the code before the change lies in the repository's "
                + "working folder, where the check's hook cannot keep it apart from the change: Vitest was not started on it)";
        return null;
    }

    // Why Node, given these NODE_OPTIONS, may run code before the check's hook, or null. Node splits them on spaces and reads quotes and backslashes;
    // this check reads no quote, no backslash and no control character, and passes the options it lets through to Node as they are.
    public static String nodeOptions(String options) {
        if (options == null || options.isBlank()) return null;
        String not = ": Vitest was not started on the code before the change; to have it started, run the check with NODE_OPTIONS unset or holding only "
                + "options that cannot name code, such as --max-old-space-size=4096)";
        if (options.contains("\"") || options.contains("'") || options.contains("\\")) return "NODE_OPTIONS (it holds a quote or a backslash, and this check does not read quoted options" + not;
        if (options.codePoints().anyMatch(c -> c != ' ' && (Character.isISOControl(c) || sdlc.util.SafeOut.unprintable(c)))) {
            return "NODE_OPTIONS (it holds a tab or another control character, which this check does not read" + not;
        }
        for (String o : options.split(" ")) {
            if (o.isEmpty()) continue;
            int eq = o.indexOf('=');
            String spelled = (eq < 0 ? o : o.substring(0, eq)).replace('_', '-') + (eq < 0 ? "" : o.substring(eq));
            if (HARMLESS.stream().noneMatch(h -> h.matcher(spelled).matches())) {
                String shown = o.codePointCount(0, o.length()) > 60 ? o.substring(0, o.offsetByCodePoints(0, 60)) + "..." : o;
                return "NODE_OPTIONS (it holds " + sdlc.util.SafeOut.clean(shown) + ", and this check lets through only options that cannot name code" + not;
            }
        }
        return null;
    }

    private static void start(Path pure, String project, int timeout, Reading r) {
        String where = project.isEmpty() ? "the top folder" : project;
        Path tmp = null;
        try (View view = new View(pure)) {
            String cannot = view.build(project);
            if (cannot != null) {
                r.unknown.add(where + " (Vitest was not started there on the code before the change: " + cannot + ")");
                return;
            }
            tmp = Files.createTempDirectory("sdlc-vitest-start").toRealPath();
            Path reporter = tmp.resolve("start.mjs"), report = tmp.resolve("start.json"), hooks = tmp.resolve("hooks.mjs"), loaded = tmp.resolve("loaded.txt");
            Files.writeString(reporter, REPORTER);
            Files.writeString(hooks, HOOKS);
            r.own = tmp;
            // A filter that names no file: should the reporter not end the process, no test file is found, so none runs and no global setup.
            List<String> args = List.of("run", "--reporter=" + reporter, "sdlc-start-names-no-file-" + java.util.UUID.randomUUID());
            Map<String, String> env = Map.of("CI", "1", REPORT_TO, report.toString(), LOADED_TO, loaded.toString(), WORK, Reading.real(Ctx.root.toString()).toString());
            Proc p = starter.start(pure, project, hooks, args, env, timeout);
            String no = p == null ? "vitest is not installed in the repository" : r.loaded(loaded);
            if (no == null) no = p.code() == 124 ? "it did not end within " + timeout + " seconds" : r.read(report, where);
            if (no != null) r.unknown.add(where + " (Vitest, started there on the code before the change, gave no account of the files it reads: " + no + ")");
        } catch (IOException e) {
            r.unknown.add(where + " (Vitest could not be started there on the code before the change: " + e.getMessage() + ")");
        } finally {
            if (tmp != null) Runners.deleteTree(tmp);
        }
    }

    private static Proc node(Path checkout, String project, Path hooks, List<String> args, Map<String, String> env, int timeoutSeconds) {
        Path entry = Runners.Vitest.dependencies(checkout, project);
        if (entry == null) return null;
        List<String> cmd = new ArrayList<>(List.of("node", "--import", hooks.toUri().toString(), entry.toString()));
        cmd.addAll(args);
        return Proc.runWithEnv(checkout.resolve(project), env, null, timeoutSeconds, cmd.toArray(new String[0]));
    }

    // The most node_modules folders the start builds for one project; the self tests set it lower.
    public static volatile int maxViews = 1000;

    // The start's own node_modules: where the working folder has node_modules (in the project and the folders above it), the copy gets a real folder
    // whose entries link to the working folder's entries, except a package of the repository (an entry whose real path lies in the working folder
    // outside node_modules), which links to the same folder in the copy, and gets a folder of its own in turn. Taken away again after the start:
    // the copy is used again for test runs, which link the working folder's node_modules whole.
    private static final class View implements AutoCloseable {
        private final Path copy, root;
        private final List<Path> made = new ArrayList<>();
        private final Set<Path> visited = new java.util.HashSet<>();

        View(Path copy) {
            this.copy = copy;
            this.root = Reading.real(Ctx.root.toString());
        }

        // null once the folders stand, or why they cannot.
        String build(String project) {
            try {
                String dir = project;
                while (true) {
                    Path work = Ctx.root.resolve(dir).resolve("node_modules");
                    String no = Files.isDirectory(work) ? folder(work, copy.resolve(dir).resolve("node_modules")) : null;
                    if (no != null) return no;
                    if (dir.isEmpty()) return null;
                    dir = dir.contains("/") ? dir.substring(0, dir.lastIndexOf('/')) : "";
                }
            } catch (IOException | RuntimeException e) {
                return "its node_modules cannot be built in the copy (" + e.getMessage() + ")";
            }
        }

        private String folder(Path work, Path at) throws IOException {
            if (Files.isSymbolicLink(at)) Files.delete(at);
            else if (Files.exists(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
            if (made.size() >= maxViews) return "it needs more than " + maxViews + " folders of node_modules";
            Files.createDirectory(at);
            made.add(at);
            List<Path> entries;
            try (java.util.stream.Stream<Path> s = Files.list(work)) {
                entries = s.toList();
            }
            for (Path e : entries) {
                String name = String.valueOf(e.getFileName());
                if (name.startsWith(".") && !name.equals(".pnpm") && !name.equals(".bin")) continue;
                String no = null;
                if (name.startsWith("@") && Files.isDirectory(e, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectory(at.resolve(name));
                    try (java.util.stream.Stream<Path> s = Files.list(e)) {
                        for (Path p : s.toList()) if (no == null) no = entry(p, at.resolve(name).resolve(String.valueOf(p.getFileName())));
                    }
                } else no = entry(e, at.resolve(name));
                if (no != null) return no;
            }
            return null;
        }

        private String entry(Path e, Path to) throws IOException {
            Path real = Reading.real(e.toString());
            if (!real.startsWith(root) || Reading.installed(root.relativize(real))) {
                Files.createSymbolicLink(to, e);
                return null;
            }
            Path inCopy = copy.resolve(root.relativize(real));
            Files.createSymbolicLink(to, inCopy);
            Path nested = real.resolve("node_modules");
            if (Files.isDirectory(nested) && Files.isDirectory(inCopy, java.nio.file.LinkOption.NOFOLLOW_LINKS) && visited.add(real)) return folder(nested, inCopy.resolve("node_modules"));
            return null;
        }

        @Override
        public void close() {
            for (int i = made.size() - 1; i >= 0; i--) Runners.deleteTree(made.get(i));
        }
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
        final List<String> missing = new ArrayList<>();
        // The start's own folder (its reporter and its hook), whose files are not the repository's.
        Path own;

        Reading(Path pure, Set<String> changed) {
            this.pure = pure;
            this.changed = changed;
        }

        // The list the hook wrote: every file Node loaded, and those it refused. The reason it is no list, or null once its paths are placed.
        String loaded(Path list) {
            List<String> lines;
            try {
                if (!Files.isRegularFile(list, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return "Node wrote no list of the files it loaded (the check's hook did not load: "
                        + "a Node without module.registerHooks, or one that did not start)";
                if (Files.size(list) > MAX_BYTES) return "its list of the files Node loaded is larger than " + (MAX_BYTES >> 20) + " MB";
                lines = Files.readAllLines(list);
            } catch (IOException e) {
                return "its list of the files Node loaded cannot be read (" + e.getMessage() + ")";
            }
            if (lines.isEmpty() || !lines.get(0).equals(HEADER)) return "its list of the files Node loaded does not start as the check's hook starts it";
            for (String line : lines.subList(1, lines.size())) {
                Object path;
                try {
                    path = line.length() > 2 && line.charAt(1) == ' ' ? sdlc.util.Json.parseStrict(line.substring(2)) : null;
                } catch (RuntimeException e) {
                    path = null;
                }
                if (!(path instanceof String p)) return "a line of its list of the files Node loaded cannot be read";
                switch (line.charAt(0)) {
                    case 'R', 'L' -> {
                        if (!mine(p)) place(p, "Node loaded it while Vitest started");
                    }
                    case 'X' -> refused(p);
                    case 'M' -> missing.add(p);
                    default -> {
                        return "a line of its list of the files Node loaded cannot be read";
                    }
                }
            }
            return null;
        }

        // A file of the working folder that Node was asked for and the hook refused: it did not run, and Vitest gave no account after it.
        private void refused(String file) {
            Path root = real(Ctx.root.toString()), p = Path.of(file).normalize();
            String rel = p.startsWith(root) ? root.relativize(p).toString().replace('\\', '/') : file;
            if (changed.contains(rel)) violated.add(rel + " (Vitest, started on the code before the change, asked for this file, which the change touches: the check "
                    + "refused it, so it did not run)");
            else unknown.add(rel + " (Vitest, started on the code before the change, asked for this file of the working folder" + (p.startsWith(root) && tracked(rel) ? ""
                    : ", where git does not track it") + ": the check refused it, so Vitest gave no account of what it reads after it)");
        }

        // The reason the report is no report, or null once its paths are placed.
        String read(Path json, String where) {
            Map<String, Object> top;
            List<Map<String, Object>> configs = new ArrayList<>();
            List<String> required;
            try {
                if (!Files.isRegularFile(json, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return "it wrote no account (its reporter did not load or did not run)" + missed();
                if (Files.size(json) > MAX_BYTES) return "its account is larger than " + (MAX_BYTES >> 20) + " MB";
                top = sdlc.util.Json.map(sdlc.util.Json.parseStrict(Files.readString(json)));
                if (!(top.get("version") instanceof String) || !(top.get("projects") instanceof List<?> projects) || projects.isEmpty()) return "its account has no version or no projects";
                Map<String, Object> first = config(top.get("top"));
                if (!(first.get("graph") instanceof List<?>) || !(first.get("cache") instanceof List<?>)) return "its account lacks the modules Vitest's own loader holds";
                configs.add(first);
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
                for (String key : List.of("graph", "cache")) {
                    if (!c.containsKey(key)) continue;
                    for (String id : strings(c.get(key))) if (Path.of(id).isAbsolute() && !mine(id)) place(id, "Vitest's own loader holds it");
                }
            }
            for (String file : required) place(file, "Vitest's configuration loads it with require");
            return null;
        }

        // The files Node could not find on the way, as the copy has them: a package of the repository whose entry the commit does not hold.
        private String missed() {
            Set<String> files = new TreeSet<>();
            for (String message : missing) {
                java.util.regex.Matcher m = Pattern.compile("'(/[^']+)'").matcher(message);
                while (m.find()) {
                    Path p = existing(Path.of(m.group(1)).normalize());
                    if (p.startsWith(pure) && !installed(pure.relativize(p))) files.add(pure.relativize(p).toString().replace('\\', '/'));
                }
            }
            return files.isEmpty() ? "" : "; Node could not find " + String.join(", ", files) + " in the copy of the code before the change";
        }

        // The path with its longest part that exists read to its real path.
        private static Path existing(Path p) {
            Path at = p, rest = Path.of("");
            while (at != null && !Files.exists(at)) {
                Path name = at.getFileName();
                if (name == null) return p;
                rest = name.resolve(rest);
                at = at.getParent();
            }
            return at == null ? p : real(at.toString()).resolve(rest).normalize();
        }

        private boolean mine(String path) {
            return own != null && real(path).startsWith(own);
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
        // node_modules links to), its path there, which the start should not have reached. A path in an installed package is not counted.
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
                if (Files.isDirectory(p)) {
                    if (changed.stream().anyMatch(c -> rel.isEmpty() || c.startsWith(rel + "/"))) unknown.add((rel.isEmpty() ? "the top folder" : rel) + " (" + what + ", " + BY
                            + ", and it is a folder in which the change touches files: this check does not know which of them Vitest loads)");
                    else if (!copy) unknown.add(rel + " (" + what + ", " + BY + ", and it is a folder of the working folder, outside the copy of the code before the change)");
                    continue;
                }
                if (changed.contains(rel)) violated.add(rel + " (" + what + ", " + BY + ")");
                else if (!copy && !tracked(rel)) unknown.add(rel + " (" + what + ", " + BY + ", from the working folder, where git does not track it)");
                else if (!copy) unknown.add(rel + " (" + what + ", " + BY + ", from the working folder and not from the copy of the code before the change: this check "
                        + "does not know what else Vitest read there)");
            }
        }

        static Path real(String path) {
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
