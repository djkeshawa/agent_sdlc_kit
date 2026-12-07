package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.VitestStartTests.FROM_BOTH;
import static sdlc.selftest.VitestStartTests.LINE;
import static sdlc.selftest.VitestStartTests.account;
import static sdlc.selftest.VitestStartTests.commit;
import static sdlc.selftest.VitestStartTests.delete;
import static sdlc.selftest.VitestStartTests.git;
import static sdlc.selftest.VitestStartTests.line;
import static sdlc.selftest.VitestStartTests.ran;
import static sdlc.selftest.VitestStartTests.setup;
import static sdlc.selftest.VitestStartTests.vitestSays;
import static sdlc.selftest.VitestStartTests.write;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sdlc.check.TsconfigProbe;
import sdlc.core.Ctx;
import sdlc.util.Json;
import sdlc.util.Proc;

// A tsconfig.json chain that the start found broken in the code before the change is measured before any test runs: in each tree the tests run in
// and in the working folder, with Vite's transformWithEsbuild in a process of its own; where only the working folder reads it, once more on the code
// before the change with the working folder's node_modules, and the two compared. A stand-in takes the probe's place and reads the chains as tsconfck
// and Node do (the files on the disk, extends resolved as require.resolve resolves them); the probe itself runs in Node on a Vite of its own.
final class TsconfigProbeTests {
    private TsconfigProbeTests() {}

    // What the stand-in of the probe was given each time.
    private record Call(List<Path> roots, List<String> folders, int recorded, String hooks, Map<String, String> env, boolean emptyCwd, List<String> held) {}

    private static final List<Call> calls = new ArrayList<>();
    // The probes and the test runs, in the order they happened: "probe" or "run <tree>", and what the tree held then.
    private static final List<String> events = new ArrayList<>();
    private static String loadedToo = "";
    private static int exit;
    private static UnaryOperator<List<String>> tweak = UnaryOperator.identity();
    private static Consumer<Call> seen = c -> {};

    private static final String VITE = "/sdlc-nowhere/node_modules/vite/dist/node/index.js";
    private static final String BROKEN = "Vite cannot read the tsconfig.json chain of this folder in the code before the change";
    private static final String DIFFERS = "apps/web (" + BROKEN + "; in the working folder, which a test run reaches where a link of node_modules leads into it, Vite reads it, with what only "
            + "the working folder has (node_modules of its own, or files that git does not track), and the chain is not the same before and after the change there: on the "
            + "code before the change with the working folder's node_modules, Vite resolves or reads other files, or files that hold other things, or gives another result)";

    static void run(Path repo) throws IOException {
        TsconfigProbe.Prober real = TsconfigProbe.prober;
        write(repo, "node_modules/vitest/vitest.mjs", "// does nothing\n");
        Proc.watch(cmd -> {
            if (cmd.size() > 1 && cmd.contains("--reporter=junit") && cmd.get(1).endsWith("/node_modules/vitest/vitest.mjs")) {
                Path tree = Path.of(cmd.get(1).substring(0, cmd.get(1).length() - "/node_modules/vitest/vitest.mjs".length()));
                Path pure = calls.size() == 2 ? calls.get(1).roots().get(0) : null;
                synchronized (events) {
                    events.add("run " + tree + " " + held(tree) + (pure == null ? "" : " | the code before the change: " + held(pure)));
                }
            }
        });
        try {
            TsconfigProbe.prober = TsconfigProbeTests::standIn;
            order(repo);
            mends(repo);
            workingFolder(repo);
            configuration(repo);
            failures(repo);
            TsconfigProbe.prober = real;
            node(repo, real);
        } finally {
            TsconfigProbe.prober = real;
            Proc.watch(null);
            reset();
            delete(repo.resolve("node_modules"));
        }
    }

    private static void reset() {
        calls.clear();
        synchronized (events) {
            events.clear();
        }
        loadedToo = "";
        exit = 0;
        tweak = UnaryOperator.identity();
        seen = c -> {};
    }

    // The start's account: the chain of this folder of the copy is broken, with tsconfck's code, and Vite's own file.
    private static Function<Path, String> broken(String folder, String vite) {
        return c -> setup(c).replace("\"tsconfig\":{}", "\"tsconfig\":{" + Json.quote(c.resolve(folder).toString()) + ":{\"code\":\"EXTENDS_RESOLVE\",\"file\":"
                + Json.quote(c.resolve(folder).resolve("tsconfig.json").toString()) + "}},\"vite\":" + Json.quote(vite));
    }

    private static String verdict(Path repo, VitestStartTests.Step step) throws IOException {
        calls.clear();
        synchronized (events) {
            events.clear();
        }
        return line(ran(repo, step));
    }

    // The probe runs once, after the start and before any test, in each tree the check runs a test in and in the working folder; every test runs
    // in a tree it measured. Where every one of them fails on the chain alike, the tests fail on it before and after the change alike: silent.
    private static void order(Path repo) throws IOException {
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./gone.json\"}\n");
        commit(repo, "a chain that is broken");
        try {
            reset();
            vitestSays(broken("apps/web", VITE));
            String v = verdict(repo, r -> {});
            Call first = calls.isEmpty() ? null : calls.get(0);
            List<String> runs = events.stream().filter(e -> e.startsWith("run ")).toList();
            if (first == null || first.roots().size() != 5) {
                check("tsconfig probe: it runs on the working folder and the four trees where the start found a chain broken", false);
                return;
            }
            check("tsconfig probe: where the chain fails in every tree and in the working folder, obligation 2 stays satisfied", v.startsWith("satisfied"));
            check("tsconfig probe: it runs once, on the working folder first and then on each tree the tests run in (after, before with support files, before, "
                    + "after with the old tests), each made by then, for the folder the start found broken", calls.size() == 1 && first.roots().size() == 5
                    && first.roots().get(0).equals(Ctx.root) && first.held().stream().noneMatch("none"::equals) && first.folders().equals(List.of("apps/web"))
                    && first.recorded() == 0);
            check("tsconfig probe: no test runs before it, and every test runs in a tree it measured", !events.isEmpty() && events.get(0).equals("probe") && !runs.isEmpty()
                    && runs.stream().allMatch(r -> first.roots().subList(1, 5).stream().anyMatch(t -> r.startsWith("run " + t + " "))));
            check("tsconfig probe: each tree has the node_modules of the test runs when it is measured, and the probe's hook keeps the trees, not the working folder",
                    first.held().subList(1, 5).stream().allMatch("linked node_modules"::equals) && first.hooks().contains("trees = "
                    + Json.write(new ArrayList<Object>(first.roots().subList(1, 5).stream().map(Path::toString).toList())) + ";"));
            check("tsconfig probe: it runs in an empty folder of its own, with a temporary folder of its own and esbuild without worker threads", first.emptyCwd()
                    && first.env().get("ESBUILD_WORKER_THREADS").equals("0") && first.env().get("TMPDIR") != null && first.env().get("TMPDIR").equals(first.env().get("TMP")));
            vitestSays(c -> setup(c));
            verdict(repo, r -> {});
            check("tsconfig probe: where no chain is broken, there is no probe", calls.isEmpty());
        } finally {
            git(repo, "rm", "-rq", "apps");
            commit(repo, "no chain");
        }
    }

    // A tree the tests run in reads the chain: the change mends it there, and obligation 2 is unknown, naming the folder and the tree.
    private static void mends(Path repo) throws IOException {
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./gone.json\"}\n");
        commit(repo, "a chain that is broken");
        try {
            reset();
            vitestSays(broken("apps/web", VITE));
            check("tsconfig probe: where the change adds what the chain lacks, a tree reads it, and obligation 2 is unknown, naming the folder and the tree",
                    verdict(repo, r -> write(r, "apps/web/gone.json", "{}\n")).equals("unknown   " + LINE + FROM_BOTH + "\napps/web (" + BROKEN + ", and in the code after the "
                            + "change Vite reads it without failing, so the change mends it there for the test runs)\n"));
            check("tsconfig probe: and no test runs", events.stream().noneMatch(e -> e.startsWith("run ")));
        } finally {
            git(repo, "rm", "-rq", "apps");
            commit(repo, "no chain");
        }
    }

    // Only the working folder reads the chain (through node_modules of its own, or a file git does not track): the same stand-ins are read on the
    // code before the change with what the working folder has, and the two compared.
    private static void workingFolder(Path repo) throws IOException {
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./base.json\"}\n");
        write(repo, "apps/web/base.json", "{\"extends\":\"@t/base/tsconfig.json\"}\n");
        write(repo, "apps/web/.gitignore", ".gen/\n");
        commit(repo, "a chain that only the working folder's own node_modules mend");
        Path installed = repo.resolve("apps/web/node_modules");
        write(repo, "apps/web/node_modules/@t/base/tsconfig.json", "{}\n");
        List<String> inView = new ArrayList<>();
        try {
            reset();
            vitestSays(broken("apps/web", VITE));
            seen = c -> {
                if (c.roots().size() == 1) inView.add(held(c.roots().get(0)));
            };
            String same = verdict(repo, r -> {});
            Path pure = calls.size() == 2 ? calls.get(1).roots().get(0) : null;
            List<String> inPure = events.stream().filter(e -> e.startsWith("run ")).toList();
            check("tsconfig probe: where only the working folder reads the chain, and it reads alike on the code before the change with the working folder's "
                    + "node_modules, obligation 2 stays satisfied", same.startsWith("satisfied") && calls.size() == 2 && pure.equals(calls.get(0).roots().get(3))
                    && calls.get(1).recorded() == 0);
            check("tsconfig probe: the second pass has the working folder's node_modules in each folder at or above the file a resolution came from",
                    inView.equals(List.of("own node_modules; apps/web/node_modules")));
            check("tsconfig probe: and the code before the change is as it was before any test runs: its link named node_modules back, no folder of the "
                    + "second pass left", !inPure.isEmpty() && inPure.stream().allMatch(e -> e.endsWith(" | the code before the change: linked node_modules")));
            inView.clear();
            check("tsconfig probe: where the change edits a file of the chain that only the working folder reaches, what it holds differs, and obligation 2 is unknown",
                    verdict(repo, r -> write(r, "apps/web/base.json", "{\"extends\":\"@t/base/tsconfig.json\",\"compilerOptions\":{}}\n")).equals("unknown   " + LINE
                            + FROM_BOTH + "\n" + DIFFERS + "\n"));
            tweak = lines -> calls.get(calls.size() - 1).roots().size() == 1 ? lines.stream().map(l -> l.startsWith("V ") ? l.replaceFirst(",\"[^\"]*\"\\]$", ",null]")
                    : l).toList() : lines;
            check("tsconfig probe: and so it is where only a resolution differs", verdict(repo, r -> {}).equals("unknown   " + LINE + FROM_BOTH + "\n" + DIFFERS + "\n"));
            tweak = UnaryOperator.identity();
        } finally {
            reset();
            delete(installed);
        }
        write(repo, "apps/web/base.json", "{\"extends\":\"./.gen/tsconfig.json\"}\n");
        commit(repo, "a chain through a file that git does not track");
        write(repo, "apps/web/.gen/tsconfig.json", "{\"extends\":\"../app\"}\n");
        write(repo, "apps/web/app.json", "{}\n");
        commit(repo, "what the generated file extends");
        write(repo, "apps/web/.gen/tsconfig.json", "{\"extends\":\"../app\"}\n");
        try {
            vitestSays(broken("apps/web", VITE));
            seen = c -> {
                if (c.roots().size() == 1) inView.add(held(c.roots().get(0)));
            };
            inView.clear();
            String generated = verdict(repo, r -> {});
            List<String> inPure = events.stream().filter(e -> e.startsWith("run ")).toList();
            check("tsconfig probe: a file of the chain that git tracks neither before nor after the change (a generated one) is copied into the second pass, and "
                    + "where the chain reads alike there, obligation 2 stays satisfied", generated.startsWith("satisfied") && inView.equals(List.of("own node_modules; apps/web/.gen")));
            check("tsconfig probe: and it is gone again before any test runs", !inPure.isEmpty() && inPure.stream().allMatch(e -> e.endsWith(" | the code before the change: "
                    + "linked node_modules")));
            inView.clear();
            check("tsconfig probe: a file the change adds is not copied: where it wins over the file of the code before the change, obligation 2 is unknown",
                    verdict(repo, r -> write(r, "apps/web/app.js", "{}\n")).equals("unknown   " + LINE + FROM_BOTH + "\n" + DIFFERS + "\n")
                    && inView.equals(List.of("own node_modules; apps/web/.gen")));
        } finally {
            reset();
            delete(repo.resolve("apps/web/.gen"));
            git(repo, "rm", "-rq", "apps");
            commit(repo, "no chain");
        }
    }

    // A chain under a configuration file, or a file it imports: Vite bundles them with esbuild, which reads that chain by itself and only warns. The
    // check cannot measure it, and does not probe it.
    private static void configuration(Path repo) throws IOException {
        write(repo, "tsconfig.json", "{\"extends\":\"./gone.json\"}\n");
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./gone.json\"}\n");
        commit(repo, "chains under the configuration and a file it imports");
        try {
            reset();
            vitestSays(broken("", VITE));
            String top = verdict(repo, r -> {});
            check("tsconfig probe: the folder of the configuration file is unknown, whatever it reads, and is not probed", top.equals("unknown   " + LINE + FROM_BOTH
                    + "\nthe top folder (Vite reads the tsconfig.json of this folder, and what it extends, only when it transforms TypeScript in the test runs; Vite cannot read "
                    + "the chain in the code before the change (EXTENDS_RESOLVE), and vitest.config.js, which Vite bundles as Vitest's configuration, lies under it, where "
                    + "esbuild reads the chain by itself and only warns: this check cannot measure what it reads there)\n") && calls.isEmpty());
            vitestSays(c -> account(c, c.resolve("vitest.config.js").toString(), List.of(), List.of(c.resolve("vitest.config.js").toString(), c.resolve("apps/web/shared.js")
                    .toString()), List.of(), "").replace("\"tsconfig\":{}", "\"tsconfig\":{" + Json.quote(c.resolve("apps/web").toString()) + ":{\"code\":\"PARSE_FILE\","
                    + "\"file\":" + Json.quote(c.resolve("apps/web/tsconfig.json").toString()) + "}},\"vite\":" + Json.quote(VITE)));
            check("tsconfig probe: and so is the folder of a file the configuration imports", verdict(repo, r -> {}).contains("\napps/web (Vite reads the tsconfig.json of "
                    + "this folder, and what it extends, only when it transforms TypeScript in the test runs; Vite cannot read the chain in the code before the change (PARSE_FILE), "
                    + "and apps/web/shared.js, which Vite bundles as Vitest's configuration") && calls.isEmpty());
        } finally {
            git(repo, "rm", "-rq", "apps", "tsconfig.json");
            commit(repo, "no chain");
        }
    }

    // A probe that loaded what it may not, ended otherwise, or wrote what the check cannot read, measured nothing: obligation 2 is unknown.
    private static void failures(Path repo) throws IOException {
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./gone.json\"}\n");
        commit(repo, "a chain that is broken");
        String why = "apps/web (" + BROKEN + ", and the check could not measure whether the test runs read it so: ";
        try {
            reset();
            vitestSays(broken("apps/web", VITE));
            Map<String, Runnable> faults = new java.util.LinkedHashMap<>();
            faults.put("the probe was to load /sdlc-nowhere/x.mjs, which the check does not let it load (only an installed package, before it reads the stand-ins)",
                    () -> loadedToo = "X \"/sdlc-nowhere/x.mjs\"\n");
            faults.put("the probe was to start /bin/sh, which the check refused", () -> loadedToo = "P \"/bin/sh\"\n");
            faults.put("the probe wrote a line in its list of what it loaded that cannot be read", () -> loadedToo = "F \"/x\"\n");
            faults.put("the probe ended with exit 3", () -> exit = 3);
            faults.put("the probe did not end within ", () -> exit = 124);
            faults.put("the probe gave no result for a stand-in", () -> tweak = l -> l.stream().filter(x -> !x.startsWith("O 2 0 ")).toList());
            faults.put("the probe gave a result for a stand-in it was not given", () -> tweak = l -> plus(l, "O 9 0 ok"));
            faults.put("the probe wrote a result that does not start and end as the probe writes it", () -> tweak = l -> l.subList(0, l.size() - 1));
            faults.put("the probe wrote a line in its result that cannot be read", () -> tweak = l -> plus(l, "H [\"relative\",\"0\"]"));
            faults.put("in the code before the change Vite failed on it in another way (?)", () -> tweak = l -> l.stream().map(x -> x.startsWith("O 3 0 ") ? "O 3 0 fail ?"
                    : x).toList());
            faults.put("in the working folder Vite failed on it in another way (?)", () -> tweak = l -> l.stream().map(x -> x.startsWith("O 0 0 ") ? "O 0 0 fail ?" : x).toList());
            for (Map.Entry<String, Runnable> f : faults.entrySet()) {
                reset();
                f.getValue().run();
                String v = verdict(repo, r -> {});
                check("tsconfig probe: " + f.getKey() + ": obligation 2 is unknown, and says so", v.startsWith("unknown   " + LINE + FROM_BOTH + "\n" + why + f.getKey()));
            }
            reset();
            vitestSays(broken("apps/web", "/sdlc-nowhere/vite/index.js"));
            check("tsconfig probe: a Vite that is no installed package is not run: obligation 2 is unknown", verdict(repo, r -> {}).equals("unknown   " + LINE + FROM_BOTH + "\n"
                    + why + "Vite's own file is not one of an installed package)\n") && calls.isEmpty());
        } finally {
            reset();
            git(repo, "rm", "-rq", "apps");
            commit(repo, "no chain");
        }
    }

    private static List<String> plus(List<String> lines, String more) {
        List<String> out = new ArrayList<>(lines.subList(0, lines.size() - 1));
        out.add(more);
        out.add(lines.get(lines.size() - 1));
        return out;
    }

    // The probe itself, in Node, on a Vite of its own that reads a chain as tsconfig does (fs.promises.readFile, createRequire(...).resolve):
    // only tsconfck's code leaves it, and for the working folder the paths and hashes of what it resolved and read; it loads nothing while it reads.
    private static void node(Path repo, TsconfigProbe.Prober real) throws IOException {
        Path dir = Files.createTempDirectory("sdlc-probe").toRealPath();
        List<String> results = new ArrayList<>();
        try {
            if (Proc.WINDOWS || Proc.run(dir, "node", "--version").code() == 127) {
                System.out.println("(the tsconfig probe was not run in Node: node is not on the PATH, or this is Windows)");
                return;
            }
            Path vite = dir.resolve("inst/node_modules/vite/index.mjs"), other = dir.resolve("inst/node_modules/other/index.mjs");
            Path plain = dir.resolve("inst/node_modules/vite-plain/index.mjs");
            write(dir, "inst/node_modules/vite/index.mjs", FAKE_VITE);
            write(dir, "inst/node_modules/other/index.mjs", "export const x = 1;\n");
            write(dir, "plain/helper.mjs", "export const y = 1;\n");
            write(dir, "inst/node_modules/vite-plain/index.mjs", "import " + Json.quote(dir.resolve("plain/helper.mjs").toUri().toString()) + ";\n" + FAKE_VITE);
            TsconfigProbe.prober = (cwd, hooks, script, env, timeout) -> {
                Proc p = real.probe(cwd, hooks, script, env, timeout);
                Matcher m = Pattern.compile("[ ,]resultTo = (\"(?:[^\"\\\\]|\\\\.)*\")").matcher(read(script));
                results.add(m.find() && Json.parseStrict(m.group(1)) instanceof String s ? read(Path.of(s)) : "");
                return p;
            };
            String secret = "{ \"sdlc-secret-content\": ";
            write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./x.json\"}\n");
            write(repo, "apps/web/x.json", secret + "\n");
            commit(repo, "a chain whose file is no JSON");
            vitestSays(broken("apps/web", vite.toString()));
            String v = verdict(repo, r -> {});
            Path work = Ctx.root;
            String first = results.isEmpty() ? "" : results.get(0);
            check("tsconfig probe: in Node, where every tree and the working folder fail on the chain alike, obligation 2 stays satisfied, and only tsconfck's code "
                    + "leaves the probe, never its message", v.startsWith("satisfied") && first.startsWith("sdlc-tsconfig-probe 1\nO 0 0 fail PARSE_FILE\n")
                    && first.contains("\nO 4 0 fail PARSE_FILE\n") && first.endsWith("\nE\n") && results.stream().noneMatch(r -> r.contains("sdlc-secret")));
            check("tsconfig probe: and for the working folder, each resolution (the file, a hash of what it asked, the file it gave) and each file read with a hash of "
                    + "what it held", first.contains("\nV " + Json.write(Arrays.asList(work.resolve("apps/web/tsconfig.json").toString(), sha("./x.json"), work.resolve(
                    "apps/web/x.json").toString())) + "\n") && first.contains("\nH " + Json.write(Arrays.asList(work.resolve("apps/web/x.json").toString(), sha(secret + "\n")))
                    + "\n") && !first.contains("\nV [\"" + dir));
            results.clear();
            check("tsconfig probe: in Node, where the change mends the chain in a tree, obligation 2 is unknown", verdict(repo, r -> write(r, "apps/web/x.json", "{}\n"))
                    .startsWith("unknown   " + LINE + FROM_BOTH + "\napps/web (" + BROKEN + ", and in the code after the change Vite reads it without failing"));
            write(repo, "apps/web/x.json", "{\"load\":" + Json.quote(other.toUri().toString()) + "}\n");
            commit(repo, "a chain whose reading loads a module");
            check("tsconfig probe: in Node, a module that Vite loads while it reads the stand-ins, even one of an installed package, makes obligation 2 unknown",
                    verdict(repo, r -> {}).startsWith("unknown   " + LINE + FROM_BOTH + "\napps/web (" + BROKEN + ", and the check could not measure whether the test runs "
                            + "read it so: the probe was to load " + other + ", which the check does not let it load"));
            write(repo, "apps/web/x.json", secret + "\n");
            commit(repo, "a chain whose file is no JSON");
            vitestSays(broken("apps/web", plain.toString()));
            check("tsconfig probe: in Node, a Vite that loads a file outside node_modules before it reads the stand-ins makes obligation 2 unknown",
                    verdict(repo, r -> {}).startsWith("unknown   " + LINE + FROM_BOTH + "\napps/web (" + BROKEN + ", and the check could not measure whether the test runs "
                            + "read it so: the probe was to load " + dir.resolve("plain/helper.mjs") + ", which the check does not let it load"));
        } finally {
            TsconfigProbe.prober = real;
            delete(dir);
            if (Files.exists(repo.resolve("apps"))) {
                git(repo, "rm", "-rq", "apps");
                commit(repo, "no chain");
            }
        }
    }

    // A Vite of the probe's own: transformWithEsbuild reads the tsconfig.json of the file's folder and what it extends, as tsconfck does, and throws
    // tsconfck's errors, whose message echoes what a file holds.
    private static final String FAKE_VITE = """
            import { promises } from 'node:fs';
            import { createRequire } from 'node:module';
            import { dirname, join } from 'node:path';
            const fail = (code, message, file) => Object.assign(new Error(message), { code, tsconfigFile: file });
            const chain = async (file, seen) => {
              let text, json;
              try { text = await promises.readFile(file, 'utf8'); } catch { throw fail('PARSE_FILE', 'cannot read ' + file, file); }
              try { json = JSON.parse(text); } catch { throw fail('PARSE_FILE', 'parsing ' + file + ' failed: ' + text, file); }
              if (typeof json.load === 'string') await import(json.load);
              if (typeof json.extends !== 'string') return;
              let to;
              try { to = createRequire(file).resolve(json.extends); } catch { throw fail('EXTENDS_RESOLVE', 'failed to resolve "extends":"' + json.extends + '" in ' + file, file); }
              if (seen.includes(to)) throw fail('EXTENDS_CIRCULAR', 'circular', file);
              await chain(to, [...seen, to]);
            };
            export const version = '7.3.8';
            export async function transformWithEsbuild(code, file) {
              if (!file.endsWith('.js')) await chain(join(dirname(file), 'tsconfig.json'), []);
              return { code };
            }
            """;

    // The stand-in of the probe: each chain read from the disk as tsconfck reads it, with extends resolved as Node resolves it; the record of the root
    // it is to record; the list of what it loaded, and its result, as the probe writes them.
    private static Proc standIn(Path cwd, Path hooks, Path script, Map<String, String> env, int timeout) {
        String s = read(script), h = read(hooks);
        List<Path> roots = Json.list(Json.parseStrict(after(s, "roots"))).stream().map(o -> Path.of((String) o)).toList();
        List<String> folders = Json.list(Json.parseStrict(after(s, "folders"))).stream().map(o -> (String) o).toList();
        int recorded = Integer.parseInt(after(s, "recorded"));
        String[] list = cwd.toFile().list();
        Call call = new Call(roots, folders, recorded, h, env, list != null && list.length == 0, roots.stream().map(r -> Files.isDirectory(r) ? held(r) : "none").toList());
        calls.add(call);
        synchronized (events) {
            events.add("probe");
        }
        seen.accept(call);
        List<String> out = new ArrayList<>(List.of("sdlc-tsconfig-probe 1"));
        for (int i = 0; i < roots.size(); i++) {
            List<String> record = i == recorded ? new ArrayList<>() : null;
            for (int j = 0; j < folders.size(); j++) out.add("O " + i + " " + j + " " + chain(roots.get(i).resolve(folders.get(j)).resolve("tsconfig.json"), record));
            if (record != null) {
                record.sort(java.util.Comparator.comparing(l -> l.charAt(0) == 'V' ? 0 : 1));
                out.addAll(record);
            }
        }
        out.add("E");
        try {
            Files.writeString(Path.of(quoted(s, "resultTo")), String.join("\n", tweak.apply(out)) + "\n");
            Files.writeString(Path.of(quoted(h, "to")), "sdlc-tsconfig-probe 1\nS \"probe\"\n" + loadedToo);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return new Proc(exit, "", "");
    }

    // What tsconfck makes of the chain from this file: ok, or its code; each read and resolution written into the record, where there is one.
    private static String chain(Path file, List<String> record) {
        List<Path> seen = new ArrayList<>();
        for (Path at = file; ; ) {
            String text;
            try {
                text = Files.readString(at);
                if (record != null) record.add("H " + Json.write(Arrays.asList(at.toString(), sha(text))));
            } catch (IOException e) {
                if (record != null) record.add("H " + Json.write(Arrays.asList(at.toString(), "!ENOENT")));
                return "fail PARSE_FILE";
            }
            Object json;
            try {
                json = Json.parseStrict(text);
            } catch (RuntimeException e) {
                return "fail PARSE_FILE";
            }
            if (!(json instanceof Map<?, ?> m) || !(m.get("extends") instanceof String ext)) return "ok";
            Path to = resolve(ext, at.getParent());
            if (record != null) record.add("V " + Json.write(Arrays.asList(at.toString(), sha(ext), to == null ? null : to.toString())));
            if (to == null) return "fail EXTENDS_RESOLVE";
            if (seen.contains(to)) return "fail EXTENDS_CIRCULAR";
            seen.add(to);
            at = to;
        }
    }

    // As require.resolve: a relative path from the folder, a name from each node_modules from the folder up; the file, or it with .js or .json; its real path.
    private static Path resolve(String request, Path folder) {
        if (request.startsWith("./") || request.startsWith("../")) return file(folder.resolve(request).normalize());
        for (Path d = folder; d != null; d = d.getParent()) {
            if (String.valueOf(d.getFileName()).equals("node_modules")) continue;
            Path f = file(d.resolve("node_modules").resolve(request).normalize());
            if (f != null) return f;
        }
        return null;
    }

    private static Path file(Path p) {
        for (String ext : List.of("", ".js", ".json")) {
            Path f = Path.of(p + ext);
            if (Files.isRegularFile(f)) {
                try {
                    return f.toRealPath();
                } catch (IOException e) {
                    return null;
                }
            }
        }
        return null;
    }

    // What a tree holds that the probe's second pass puts in place and takes away again.
    private static String held(Path tree) {
        List<String> out = new ArrayList<>();
        Path nm = tree.resolve("node_modules");
        out.add(Files.isSymbolicLink(nm) ? "linked node_modules" : Files.isDirectory(nm, LinkOption.NOFOLLOW_LINKS) ? "own node_modules" : "no node_modules");
        if (Files.exists(tree.resolve("apps/web/node_modules/@t/base/tsconfig.json"))) out.add("apps/web/node_modules");
        if (Files.exists(tree.resolve("apps/web/.gen/tsconfig.json"))) out.add("apps/web/.gen");
        return String.join("; ", out);
    }

    private static String after(String text, String name) {
        Matcher m = Pattern.compile("[ ,]" + name + " = (\\[[^\\]]*\\]|-?[0-9]+)[,;]").matcher(text);
        if (!m.find()) throw new IllegalStateException("no " + name + " in the probe");
        return m.group(1);
    }

    private static String quoted(String text, String name) {
        Matcher m = Pattern.compile("[ ,]" + name + " = (\"(?:[^\"\\\\]|\\\\.)*\")").matcher(text);
        if (!m.find() || !(Json.parseStrict(m.group(1)) instanceof String s)) throw new IllegalStateException("no " + name + " in the probe");
        return s;
    }

    private static String sha(String text) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            return "";
        }
    }
}
