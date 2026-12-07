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
import java.util.HashMap;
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

// Each tsconfig.json chain the start read is measured before any test runs: in the working folder and in each tree the tests run in, with Vite's
// transformWithEsbuild in a process of its own, and what each root read of its own compared with what the code before the change read; where only
// the working folder reads one otherwise, once more on the code before the change with what the working folder has, and the two compared. A
// stand-in takes the probe's place and reads the chains as tsconfck and Node do (the nearest tsconfig.json, extends resolved as require.resolve
// resolves them, each file read once for the process); the probe itself runs in Node on a Vite of its own.
final class TsconfigProbeTests {
    private TsconfigProbeTests() {}

    // What the stand-in of the probe was given each time.
    private record Call(List<Path> roots, List<String> folders, String hooks, Map<String, String> env, boolean emptyCwd, List<String> held) {}

    private static final List<Call> calls = new ArrayList<>();
    // The probes and the test runs, in the order they happened: "probe" or "run <tree>", and what the tree held then.
    private static final List<String> events = new ArrayList<>();
    private static String loadedToo = "";
    private static int exit;
    private static UnaryOperator<List<String>> tweak = UnaryOperator.identity();
    private static Consumer<Call> seen = c -> {};

    private static final String VITE = "/sdlc-nowhere/node_modules/vite/dist/node/index.js";
    private static final String HOW = "Vite reads the tsconfig.json of this folder, and what it extends, only when it transforms TypeScript in the test runs";
    private static final String OTHER = "Vite resolves or reads other files there, or files that hold other things";
    private static final String AFTER = HOW + "; the tsconfig.json chain of this folder is not read the same in the code after the change as in the code before the change: ";
    private static final String WORK = HOW + "; the tsconfig.json chain of this folder is not read the same in the working folder, which a test run reaches where a link of "
            + "node_modules leads into it, as in the code before the change with the working folder's node_modules and its files that git does not track: ";
    private static final String CANNOT = HOW + ", and the check could not measure how the test runs read it: ";

    static void run(Path repo) throws IOException {
        TsconfigProbe.Prober real = TsconfigProbe.prober;
        write(repo, "node_modules/vitest/vitest.mjs", "// does nothing\n");
        Proc.watch(cmd -> {
            if (cmd.size() > 1 && cmd.contains("--reporter=junit") && cmd.get(1).endsWith("/node_modules/vitest/vitest.mjs")) {
                Path tree = Path.of(cmd.get(1).substring(0, cmd.get(1).length() - "/node_modules/vitest/vitest.mjs".length()));
                Path pure = calls.isEmpty() || calls.get(0).roots().size() < 4 ? null : calls.get(0).roots().get(3);
                synchronized (events) {
                    events.add("run " + tree + " " + held(tree) + (pure == null ? "" : " | the code before the change: " + held(pure)));
                }
            }
        });
        try {
            TsconfigProbe.prober = TsconfigProbeTests::standIn;
            order(repo);
            mends(repo);
            shadow(repo);
            workspace(repo);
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

    // The start's account: the chain of each folder of the copy, read ("web") or broken with tsconfck's code ("!web"), and Vite's own file.
    private static Function<Path, String> says(String vite, String... folders) {
        return c -> {
            List<String> entries = new ArrayList<>();
            for (String f : folders) {
                String folder = f.startsWith("!") ? f.substring(1) : f;
                entries.add(Json.quote(c.resolve(folder).toString()) + ":" + (f.startsWith("!") ? "{\"code\":\"EXTENDS_RESOLVE\",\"file\":" + Json.quote(c.resolve(folder)
                        .resolve("tsconfig.json").toString()) + "}" : "null"));
            }
            return setup(c).replace("\"tsconfig\":{}", "\"tsconfig\":{" + String.join(",", entries) + "},\"vite\":" + Json.quote(vite));
        };
    }

    private static String verdict(Path repo, VitestStartTests.Step step) throws IOException {
        calls.clear();
        synchronized (events) {
            events.clear();
        }
        return line(ran(repo, step));
    }

    private static String unknown(String... lines) {
        return "unknown   " + LINE + FROM_BOTH + "\n" + String.join("\n", lines) + "\n";
    }

    // The probe runs once, after the start and before any test, in the working folder and each tree the check runs a test in, for each folder the
    // start read a chain for, broken or not; every test runs in a tree it measured. Where every root reads each chain alike, it is silent.
    private static void order(Path repo) throws IOException {
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./gone.json\"}\n");
        write(repo, "lib/tsconfig.json", "{}\n");
        commit(repo, "a chain that is broken and one that is not");
        try {
            reset();
            vitestSays(says(VITE, "!apps/web", "lib"));
            String v = verdict(repo, r -> {});
            Call first = calls.isEmpty() ? null : calls.get(0);
            List<String> runs = events.stream().filter(e -> e.startsWith("run ")).toList();
            if (first == null || first.roots().size() != 5) {
                check("tsconfig probe: it runs on the working folder and the four trees the tests run in", false);
                return;
            }
            check("tsconfig probe: where every tree and the working folder read each chain alike, obligation 2 stays satisfied", v.startsWith("satisfied"));
            check("tsconfig probe: it runs once, on the working folder first and then on each tree the tests run in (after, before with support files, before, "
                    + "after with the old tests), each made by then, for each folder the start read a chain for, broken or not", calls.size() == 1
                    && first.roots().get(0).equals(Ctx.root) && first.held().stream().noneMatch("none"::equals) && first.folders().equals(List.of("apps/web", "lib")));
            check("tsconfig probe: no test runs before it, and every test runs in a tree it measured", !events.isEmpty() && events.get(0).equals("probe") && !runs.isEmpty()
                    && runs.stream().allMatch(r -> first.roots().subList(1, 5).stream().anyMatch(t -> r.startsWith("run " + t + " "))));
            check("tsconfig probe: each tree has the node_modules of the test runs when it is measured, and the probe's hook keeps the trees, not the working folder",
                    first.held().subList(1, 5).stream().allMatch("linked node_modules"::equals) && first.hooks().contains("trees = "
                    + Json.write(new ArrayList<Object>(first.roots().subList(1, 5).stream().map(Path::toString).toList())) + ";"));
            check("tsconfig probe: it runs in an empty folder of its own, with a temporary folder of its own and esbuild without worker threads", first.emptyCwd()
                    && first.env().get("ESBUILD_WORKER_THREADS").equals("0") && first.env().get("TMPDIR") != null && first.env().get("TMPDIR").equals(first.env().get("TMP")));
            vitestSays(c -> setup(c));
            verdict(repo, r -> {});
            check("tsconfig probe: where the start read no chain, there is no probe", calls.isEmpty());
        } finally {
            git(repo, "rm", "-rq", "apps", "lib");
            commit(repo, "no chain");
        }
    }

    // A tree the tests run in reads a broken chain: the change mends it there, and obligation 2 is unknown, naming the folder and the tree.
    private static void mends(Path repo) throws IOException {
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./gone.json\"}\n");
        commit(repo, "a chain that is broken");
        try {
            reset();
            vitestSays(says(VITE, "!apps/web"));
            check("tsconfig probe: where the change adds what a broken chain lacks, a tree reads it, and obligation 2 is unknown, naming the folder and the tree",
                    verdict(repo, r -> write(r, "apps/web/gone.json", "{}\n")).equals(unknown("apps/web (" + AFTER + "there Vite reads it without failing, before the change "
                            + "Vite fails on it (EXTENDS_RESOLVE))")));
            check("tsconfig probe: and no test runs", events.stream().noneMatch(e -> e.startsWith("run ")));
        } finally {
            git(repo, "rm", "-rq", "apps");
            commit(repo, "no chain");
        }
    }

    // A sound chain whose extends names a file without its extension: Node takes base.js before base.json, so a file the change adds shadows the one
    // the code before the change has, and the tests after the change read it. The start's names cannot say which file wins; the measure can.
    private static void shadow(Path repo) throws IOException {
        write(repo, "tsconfig.json", "{\"extends\":\"./config/tsbase\"}\n");
        write(repo, "config/tsbase.json", "{}\n");
        commit(repo, "a chain whose extends has no extension");
        try {
            reset();
            vitestSays(says(VITE, ""));
            String added = verdict(repo, r -> write(r, "config/tsbase.js", "{\"compilerOptions\":{\"useDefineForClassFields\":true}}\n"));
            check("tsconfig probe: where the change adds config/tsbase.js beside the config/tsbase.json that extends \"./config/tsbase\" took, the code after the change "
                    + "reads another file, and obligation 2 is unknown, naming the top folder and the tree", added.equals(unknown("the top folder (" + AFTER + OTHER + ")"))
                    && calls.size() == 1);
            check("tsconfig probe: and so it is where the change adds a file of that very name", verdict(repo, r -> write(r, "config/tsbase", "{}\n"))
                    .equals(unknown("the top folder (" + AFTER + OTHER + ")")));
            check("tsconfig probe: a change of the code alone leaves the chain as it was: obligation 2 stays satisfied, with one probe and no second pass",
                    verdict(repo, r -> {}).startsWith("satisfied") && calls.size() == 1);
        } finally {
            git(repo, "rm", "-rq", "tsconfig.json", "config");
            commit(repo, "no chain");
        }
    }

    // A package of the repository that the working folder's node_modules link (a workspace): every tree, the code before the change too, reads the
    // working folder's package through that link, so the trees read alike, whatever the change adds there. The working folder reads its own package
    // otherwise than the code before the change, so the chain is read once more on the code before the change with the working folder's node_modules,
    // which lead to the package of that code.
    private static void workspace(Path repo) throws IOException {
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"@repo/cfg/base\"}\n");
        write(repo, "packages/cfg/base.json", "{}\n");
        commit(repo, "a chain through a package of the repository");
        Path scope = repo.resolve("node_modules/@repo"), link = scope.resolve("cfg");
        Files.createDirectories(scope);
        Files.createSymbolicLink(link, Path.of("../../packages/cfg"));
        try {
            reset();
            vitestSays(says(VITE, "apps/web"));
            String honest = verdict(repo, r -> {});
            List<String> runs = events.stream().filter(e -> e.startsWith("run ")).toList();
            check("tsconfig probe: where the change leaves a package of the repository as it was, the working folder reads it as the code before the change with its "
                    + "node_modules does: obligation 2 stays satisfied", honest.startsWith("satisfied") && calls.size() == 2 && calls.get(1).roots().equals(List.of(
                    calls.get(0).roots().get(3))));
            check("tsconfig probe: and the code before the change is as it was before any test runs", !runs.isEmpty() && runs.stream().allMatch(e -> e.endsWith(
                    " | the code before the change: linked node_modules")));
            check("tsconfig probe: where the change adds packages/cfg/base.js, which wins over base.json, every tree reads it alike through the link, and the working "
                    + "folder reads it otherwise than the code before the change with its node_modules: obligation 2 is unknown, naming the working folder",
                    verdict(repo, r -> write(r, "packages/cfg/base.js", "{}\n")).equals(unknown("apps/web (" + WORK + OTHER + ")")) && calls.size() == 2);
        } finally {
            reset();
            delete(repo.resolve("node_modules/@repo"));
            git(repo, "rm", "-rq", "apps", "packages/cfg");
            commit(repo, "no chain");
        }
    }

    // Only the working folder reads the chain (through node_modules of its own, or a file git does not track): the same stand-ins are read on the
    // code before the change with what the working folder has, and the two compared.
    private static void workingFolder(Path repo) throws IOException {
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./base.json\"}\n");
        write(repo, "apps/web/base.json", "{\"extends\":\"@t/base/base.json\"}\n");
        write(repo, "apps/web/.gitignore", ".gen/\n");
        write(repo, "packages/base/base.json", "{}\n");
        commit(repo, "a chain that only the working folder's own node_modules mend");
        Path installed = repo.resolve("apps/web/node_modules");
        write(repo, "apps/web/node_modules/@t/base/base.json", "{}\n");
        List<String> inView = new ArrayList<>();
        try {
            reset();
            vitestSays(says(VITE, "!apps/web"));
            seen = c -> {
                if (c.roots().size() == 1) inView.add(held(c.roots().get(0)));
            };
            String same = verdict(repo, r -> {});
            Path pure = calls.size() == 2 ? calls.get(1).roots().get(0) : null;
            List<String> inPure = events.stream().filter(e -> e.startsWith("run ")).toList();
            check("tsconfig probe: where only the working folder reads the chain, and it reads alike on the code before the change with the working folder's "
                    + "node_modules, obligation 2 stays satisfied", same.startsWith("satisfied") && calls.size() == 2 && pure.equals(calls.get(0).roots().get(3)));
            check("tsconfig probe: the second pass has the working folder's node_modules in each folder at or above the file a resolution came from",
                    inView.equals(List.of("own node_modules; apps/web/node_modules")));
            check("tsconfig probe: and the code before the change is as it was before any test runs: its link named node_modules back, no folder of the "
                    + "second pass left", !inPure.isEmpty() && inPure.stream().allMatch(e -> e.endsWith(" | the code before the change: linked node_modules")));
            check("tsconfig probe: where the change edits a file of the chain that every tree reads, the code after the change reads what it holds otherwise, and "
                    + "obligation 2 is unknown", verdict(repo, r -> write(r, "apps/web/base.json", "{\"extends\":\"@t/base/base.json\",\"compilerOptions\":{}}\n"))
                    .equals(unknown("apps/web (" + AFTER + OTHER + ")")));
            tweak = lines -> calls.get(calls.size() - 1).roots().size() == 1 ? lines.stream().map(l -> l.startsWith("V ") ? l.replaceFirst(",\"[^\"]*\"\\]$", ",null]")
                    : l).toList() : lines;
            check("tsconfig probe: where only a resolution of the second pass differs, obligation 2 is unknown, naming the working folder", verdict(repo, r -> {})
                    .equals(unknown("apps/web (" + WORK + OTHER + ")")));
            tweak = UnaryOperator.identity();
            delete(installed);
            Files.createDirectories(repo.resolve("apps/web/node_modules/@t"));
            Files.createSymbolicLink(repo.resolve("apps/web/node_modules/@t/base"), Path.of("../../../../packages/base"));
            check("tsconfig probe: where the working folder's own node_modules link a package of the repository, and the change leaves it as it was, obligation 2 "
                    + "stays satisfied", verdict(repo, r -> {}).startsWith("satisfied") && calls.size() == 2);
            String edited = verdict(repo, r -> write(r, "packages/base/base.json", "{\"compilerOptions\":{}}\n"));
            check("tsconfig probe: where the change edits that package, which only the working folder's chain reaches, the second pass reads what it held before "
                    + "the change, and obligation 2 is unknown, naming the working folder", edited.equals(unknown("apps/web (" + WORK + OTHER + ")")));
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
            vitestSays(says(VITE, "!apps/web"));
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
                    verdict(repo, r -> write(r, "apps/web/app.js", "{}\n")).equals(unknown("apps/web (" + WORK + OTHER + ")"))
                    && inView.equals(List.of("own node_modules; apps/web/.gen")));
        } finally {
            reset();
            delete(repo.resolve("apps/web/.gen"));
            git(repo, "rm", "-rq", "apps", "packages/base");
            commit(repo, "no chain");
        }
    }

    // A broken chain under a configuration file, or a file it imports: Vite bundles them with esbuild, which reads that chain by itself and only warns.
    // The check cannot measure it, and does not probe it. A sound chain there is measured as any other.
    private static void configuration(Path repo) throws IOException {
        write(repo, "tsconfig.json", "{\"extends\":\"./gone.json\"}\n");
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./gone.json\"}\n");
        commit(repo, "chains under the configuration and a file it imports");
        try {
            reset();
            vitestSays(says(VITE, "!"));
            String top = verdict(repo, r -> {});
            check("tsconfig probe: the folder of the configuration file is unknown where its chain is broken, whatever it reads, and is not probed", top.equals(unknown(
                    "the top folder (" + HOW + "; Vite cannot read the chain in the code before the change (EXTENDS_RESOLVE), and vitest.config.js, which Vite bundles as "
                    + "Vitest's configuration, lies under it, where esbuild reads the chain by itself and only warns: this check cannot measure what it reads there)"))
                    && calls.isEmpty());
            vitestSays(c -> account(c, c.resolve("vitest.config.js").toString(), List.of(), List.of(c.resolve("vitest.config.js").toString(), c.resolve("apps/web/shared.js")
                    .toString()), List.of(), "").replace("\"tsconfig\":{}", "\"tsconfig\":{" + Json.quote(c.resolve("apps/web").toString()) + ":{\"code\":\"PARSE_FILE\","
                    + "\"file\":" + Json.quote(c.resolve("apps/web/tsconfig.json").toString()) + "}},\"vite\":" + Json.quote(VITE)));
            check("tsconfig probe: and so is the folder of a file the configuration imports", verdict(repo, r -> {}).contains("\napps/web (" + HOW + "; Vite cannot read "
                    + "the chain in the code before the change (PARSE_FILE), and apps/web/shared.js, which Vite bundles as Vitest's configuration") && calls.isEmpty());
            write(repo, "tsconfig.json", "{}\n");
            commit(repo, "a sound chain under the configuration");
            vitestSays(says(VITE, ""));
            check("tsconfig probe: a sound chain under the configuration file is measured as any other", verdict(repo, r -> {}).startsWith("satisfied")
                    && calls.size() == 1 && calls.get(0).folders().equals(List.of("")));
        } finally {
            git(repo, "rm", "-rq", "apps", "tsconfig.json");
            commit(repo, "no chain");
        }
    }

    // A probe that loaded what it may not, ended otherwise, or wrote what the check cannot read, measured nothing: obligation 2 is unknown.
    private static void failures(Path repo) throws IOException {
        write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./gone.json\"}\n");
        commit(repo, "a chain that is broken");
        String why = "apps/web (" + CANNOT;
        try {
            reset();
            vitestSays(says(VITE, "!apps/web"));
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
            faults.put("the probe wrote a line in its result that cannot be read", () -> tweak = l -> plus(l, "H 0 0 [\"relative\",\"0\"]"));
            faults.put("the probe wrote a line in its result that cannot be read (a root it was not given)", () -> tweak = l -> plus(l, "H 9 0 [\"/x\",\"?\"]"));
            faults.put("in the code before the change Vite failed on it in another way (?)", () -> tweak = l -> l.stream().map(x -> x.startsWith("O 3 0 ") ? "O 3 0 fail ?"
                    : x).toList());
            faults.put("in the working folder Vite failed on it in another way (?)", () -> tweak = l -> l.stream().map(x -> x.startsWith("O 0 0 ") ? "O 0 0 fail ?" : x).toList());
            for (Map.Entry<String, Runnable> f : faults.entrySet()) {
                reset();
                f.getValue().run();
                String v = verdict(repo, r -> {});
                check("tsconfig probe: " + f.getKey() + ": obligation 2 is unknown, and says so", v.startsWith(unknown(why + f.getKey().replace(" (a root it was not given)",
                        "")).stripTrailing()));
            }
            reset();
            vitestSays(says("/sdlc-nowhere/vite/index.js", "!apps/web"));
            check("tsconfig probe: a Vite that is no installed package is not run: obligation 2 is unknown", verdict(repo, r -> {}).equals(unknown(why + "Vite's own file "
                    + "is not one of an installed package)")) && calls.isEmpty());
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

    // The probe itself, in Node, on a Vite of its own that reads a chain as tsconfck does (fs.promises.readFile, createRequire(...).resolve, each
    // file once for the process): only tsconfck's code leaves it, and the paths and hashes of what it resolved and read; it loads nothing while it reads.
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
            shared(dir, vite);
            String secret = "{ \"sdlc-secret-content\": ";
            write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./x.json\"}\n");
            write(repo, "apps/web/x.json", secret + "\n");
            commit(repo, "a chain whose file is no JSON");
            vitestSays(says(vite.toString(), "!apps/web"));
            results.clear();
            String v = verdict(repo, r -> {});
            Path work = Ctx.root;
            String first = results.isEmpty() ? "" : results.get(0);
            check("tsconfig probe: in Node, where every tree and the working folder fail on the chain alike, obligation 2 stays satisfied, and only tsconfck's code "
                    + "leaves the probe, never its message", v.startsWith("satisfied") && first.startsWith("sdlc-tsconfig-probe 1\nO 0 0 fail PARSE_FILE\n")
                    && first.contains("\nO 4 0 fail PARSE_FILE\n") && first.endsWith("\nE\n") && results.stream().noneMatch(r -> r.contains("sdlc-secret")));
            check("tsconfig probe: and for each root and folder, each resolution (the file, a hash of what it asked, the file it gave) and each file read with a hash "
                    + "of what it held", first.contains("\nV 0 0 " + Json.write(Arrays.asList(work.resolve("apps/web/tsconfig.json").toString(), sha("./x.json"), work.resolve(
                    "apps/web/x.json").toString())) + "\n") && first.contains("\nH 0 0 " + Json.write(Arrays.asList(work.resolve("apps/web/x.json").toString(), sha(secret
                    + "\n"))) + "\n") && first.contains("\nH 3 0 ") && !first.contains("\nV 0 0 [\"" + dir));
            check("tsconfig probe: in Node, where the change mends the chain in a tree, obligation 2 is unknown", verdict(repo, r -> write(r, "apps/web/x.json", "{}\n"))
                    .startsWith(unknown("apps/web (" + AFTER + "there Vite reads it without failing").stripTrailing()));
            write(repo, "apps/web/x.json", "{\"load\":" + Json.quote(other.toUri().toString()) + "}\n");
            commit(repo, "a chain whose reading loads a module");
            check("tsconfig probe: in Node, a module that Vite loads while it reads the stand-ins, even one of an installed package, makes obligation 2 unknown",
                    verdict(repo, r -> {}).startsWith(unknown("apps/web (" + CANNOT + "the probe was to load " + other + ", which the check does not let it load")
                            .stripTrailing()));
            write(repo, "apps/web/x.json", secret + "\n");
            commit(repo, "a chain whose file is no JSON");
            vitestSays(says(plain.toString(), "!apps/web"));
            check("tsconfig probe: in Node, a Vite that loads a file outside node_modules before it reads the stand-ins makes obligation 2 unknown",
                    verdict(repo, r -> {}).startsWith(unknown("apps/web (" + CANNOT + "the probe was to load " + dir.resolve("plain/helper.mjs") + ", which the check does "
                            + "not let it load").stripTrailing()));
            write(repo, "apps/web/tsconfig.json", "{\"extends\":\"./base\"}\n");
            write(repo, "apps/web/base.json", "{}\n");
            delete(repo.resolve("apps/web/x.json"));
            git(repo, "add", "-A", "apps");
            commit(repo, "a chain whose extends has no extension");
            vitestSays(says(vite.toString(), "apps/web"));
            check("tsconfig probe: in Node, where the change adds apps/web/base.js beside the base.json that extends \"./base\" took, Node takes it in the code after "
                    + "the change, and obligation 2 is unknown", verdict(repo, r -> write(r, "apps/web/base.js", "{}\n")).equals(unknown("apps/web (" + AFTER + OTHER + ")")));
            check("tsconfig probe: in Node, and so it is where the change adds a file of that very name", verdict(repo, r -> write(r, "apps/web/base", "{}\n"))
                    .equals(unknown("apps/web (" + AFTER + OTHER + ")")));
            check("tsconfig probe: in Node, a change of the code alone leaves such a chain as it was: obligation 2 stays satisfied", verdict(repo, r -> {}).startsWith("satisfied"));
        } finally {
            TsconfigProbe.prober = real;
            delete(dir);
            if (Files.exists(repo.resolve("apps"))) {
                git(repo, "rm", "-rq", "apps");
                commit(repo, "no chain");
            }
        }
    }

    // Two roots whose chains extend one installed file (the second root's node_modules link the first's, as a tree's link the working folder's):
    // tsconfck reads it once, for the first root; what each root reads of its own is the same, and a difference in a root's own file still shows.
    private static void shared(Path dir, Path vite) throws IOException {
        Path a = dir.resolve("a"), b = dir.resolve("b");
        write(a, "node_modules/@t/shared/tsconfig.json", "{\"compilerOptions\":{\"strict\":true}}\n");
        Files.createDirectories(b);
        Files.createSymbolicLink(b.resolve("node_modules"), a.resolve("node_modules"));
        for (Path root : List.of(a, b)) write(root, "web/tsconfig.json", "{\"extends\":\"@t/shared/tsconfig.json\"}\n");
        List<List<String>> same = TsconfigProbe.records(List.of(a, b), List.of("web"), vite.toString(), a, 30);
        check("tsconfig probe: in Node, two roots whose chains share one installed file read alike, though tsconfck reads that file for the first only",
                same.size() == 2 && same.get(0).equals(same.get(1)) && same.get(0).contains("O ok"));
        write(b, "web/tsconfig.json", "{\"extends\":\"@t/shared/tsconfig.json\",\"compilerOptions\":{}}\n");
        List<List<String>> differ = TsconfigProbe.records(List.of(a, b), List.of("web"), vite.toString(), a, 30);
        check("tsconfig probe: in Node, and a root whose own file holds other things reads otherwise", differ.size() == 2 && !differ.get(0).equals(differ.get(1)));
    }

    // A Vite of the probe's own: transformWithEsbuild reads the tsconfig.json of the file's folder and what it extends, as tsconfck does, each file
    // once for the process, and throws tsconfck's errors, whose message echoes what a file holds.
    private static final String FAKE_VITE = """
            import { promises } from 'node:fs';
            import { createRequire } from 'node:module';
            import { dirname, join } from 'node:path';
            const fail = (code, message, file) => Object.assign(new Error(message), { code, tsconfigFile: file });
            const cache = new Map();
            const parse = (file, seen) => {
              if (!cache.has(file)) cache.set(file, chain(file, seen));
              return cache.get(file);
            };
            const chain = async (file, seen) => {
              let text, json;
              try { text = await promises.readFile(file, 'utf8'); } catch { throw fail('PARSE_FILE', 'cannot read ' + file, file); }
              try { json = JSON.parse(text); } catch { throw fail('PARSE_FILE', 'parsing ' + file + ' failed: ' + text, file); }
              if (typeof json.load === 'string') await import(json.load);
              if (typeof json.extends !== 'string') return;
              let to;
              try { to = createRequire(file).resolve(json.extends); } catch { throw fail('EXTENDS_RESOLVE', 'failed to resolve "extends":"' + json.extends + '" in ' + file, file); }
              if (seen.includes(to)) throw fail('EXTENDS_CIRCULAR', 'circular', file);
              await parse(to, [...seen, to]);
            };
            export const version = '7.3.8';
            export async function transformWithEsbuild(code, file) {
              if (!file.endsWith('.js')) await parse(join(dirname(file), 'tsconfig.json'), []);
              return { code };
            }
            """;

    // The stand-in of the probe: each chain read from the disk as tsconfck reads it, the nearest tsconfig.json at or above the folder in the root,
    // with extends resolved as Node resolves it, and each file once for the process; for each root and folder, the result and what it resolved and
    // read; the list of what it loaded, and its result, as the probe writes them.
    private static Proc standIn(Path cwd, Path hooks, Path script, Map<String, String> env, int timeout) {
        String s = read(script), h = read(hooks);
        List<Path> roots = Json.list(Json.parseStrict(after(s, "roots"))).stream().map(o -> Path.of((String) o)).toList();
        List<String> folders = Json.list(Json.parseStrict(after(s, "folders"))).stream().map(o -> (String) o).toList();
        String[] list = cwd.toFile().list();
        Call call = new Call(roots, folders, h, env, list != null && list.length == 0, roots.stream().map(r -> Files.isDirectory(r) ? held(r) : "none").toList());
        calls.add(call);
        synchronized (events) {
            events.add("probe");
        }
        seen.accept(call);
        List<String> out = new ArrayList<>(List.of("sdlc-tsconfig-probe 1"));
        Map<Path, String> cache = new HashMap<>();
        for (int i = 0; i < roots.size(); i++) {
            for (int j = 0; j < folders.size(); j++) {
                List<String> record = new ArrayList<>();
                Path file = nearest(roots.get(i), roots.get(i).resolve(folders.get(j)));
                out.add("O " + i + " " + j + " " + (file == null ? "ok" : parse(file, record, cache, new ArrayList<>())));
                String at = i + " " + j + " ";
                for (String r : record) if (r.startsWith("V ")) out.add("V " + at + r.substring(2));
                for (String r : record) if (r.startsWith("H ")) out.add("H " + at + r.substring(2));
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

    private static Path nearest(Path root, Path folder) {
        for (Path at = folder; at != null && at.startsWith(root); at = at.getParent()) if (Files.isRegularFile(at.resolve("tsconfig.json"))) return at.resolve("tsconfig.json");
        return null;
    }

    // What tsconfck makes of the chain from this file: ok, or its code; each read and resolution written into the record, unless the file was read
    // before in this process.
    private static String parse(Path file, List<String> record, Map<Path, String> cache, List<Path> seen) {
        String known = cache.get(file);
        if (known != null) return known;
        String said = chain(file, record, cache, seen);
        cache.put(file, said);
        return said;
    }

    private static String chain(Path at, List<String> record, Map<Path, String> cache, List<Path> seen) {
        String text;
        try {
            text = Files.readString(at);
            record.add("H " + Json.write(Arrays.asList(at.toString(), sha(text))));
        } catch (IOException e) {
            record.add("H " + Json.write(Arrays.asList(at.toString(), "!ENOENT")));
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
        record.add("V " + Json.write(Arrays.asList(at.toString(), sha(ext), to == null ? null : to.toString())));
        if (to == null) return "fail EXTENDS_RESOLVE";
        if (seen.contains(to)) return "fail EXTENDS_CIRCULAR";
        List<Path> further = new ArrayList<>(seen);
        further.add(to);
        return parse(to, record, cache, further);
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
        if (Files.exists(tree.resolve("apps/web/node_modules/@t/base/base.json"))) out.add("apps/web/node_modules");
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
