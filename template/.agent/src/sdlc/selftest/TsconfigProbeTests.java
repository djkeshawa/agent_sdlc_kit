package sdlc.selftest;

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

    // What the stand-in of the measure of the lists was given each time, and how it ends.
    private record Measure(Path root, List<String> folders, String hooks, Map<String, String> env, boolean emptyCwd, Path scratch) {}

    private static final List<Measure> measures = new ArrayList<>();
    private static String listsLoaded = "";
    private static int listsExit;
    private static boolean listsShared;
    private static UnaryOperator<List<String>> listsTweak = UnaryOperator.identity();

    private static final String VITE = VitestStartTests.nowhere("node_modules/vite/dist/node/index.js");
    private static final String HOW = "Vite reads the tsconfig.json of this folder, and what it extends, only when it transforms TypeScript in the test runs";
    private static final String OTHER = "Vite resolves or reads other files there, or files that hold other things";
    private static final String AFTER = HOW + "; the tsconfig.json chain of this folder is not read the same in the code after the change as in the code before the change: ";
    private static final String WORK = HOW + "; the tsconfig.json chain of this folder is not read the same in the working folder, which a test run reaches where a link of "
            + "node_modules leads into it, as in the code before the change with the working folder's node_modules and its files that git does not track: ";
    private static final String CANNOT = HOW + ", and the check could not measure how the test runs read it: ";

    static void run(Path repo) throws IOException {
        TsconfigProbe.Prober real = TsconfigProbe.prober;
        write(repo, "node_modules/vitest/vitest.mjs", "// does nothing\n");
        String entry = String.join(java.io.File.separator, "", "node_modules", "vitest", "vitest.mjs");
        Proc.watch(cmd -> {
            if (cmd.size() > 1 && cmd.contains("--reporter=junit") && cmd.get(1).endsWith(entry)) {
                Path tree = Path.of(cmd.get(1).substring(0, cmd.get(1).length() - entry.length()));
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
            lists(repo);
            references(repo);
            TsconfigProbe.prober = real;
            node(repo, real);
        } finally {
            TsconfigProbe.prober = real;
            Proc.watch(null);
            reset();
            delete(repo.resolve("node_modules"));
        }
    }

    // Where a check fails: what the check said, and what the stand-ins were given and saw run.
    private static void check(String name, boolean ok) {
        String shown;
        synchronized (events) {
            shown = "probes " + calls.stream().map(c -> c.roots().size() + " roots " + c.folders()).toList() + ", measures " + measures.size() + ", events " + events;
        }
        VitestStartTests.check(name, ok, shown.length() > 2000 ? shown.substring(0, 2000) + "..." : shown);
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
        measures.clear();
        listsLoaded = "";
        listsExit = 0;
        listsShared = false;
        listsTweak = UnaryOperator.identity();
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
        measures.clear();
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
            git(repo, "rm", "-rqf", "apps", "lib");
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
            git(repo, "rm", "-rqf", "apps");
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
            git(repo, "rm", "-rqf", "tsconfig.json", "config");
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
            git(repo, "rm", "-rqf", "apps", "packages/cfg");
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
            git(repo, "rm", "-rqf", "apps", "packages/base");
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
            git(repo, "rm", "-rqf", "apps", "tsconfig.json");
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
            git(repo, "rm", "-rqf", "apps");
            commit(repo, "no chain");
        }
    }

    private static final String HEAD = " (tsconfck, which Vite bundles, turns round the list of files this file extends each time it reaches the file, so that it reads "
            + "the list in one order and then in the other";
    private static final String LIST = HEAD + ", and the code before the change reaches it ";
    private static final String ORDERS = ", so which options a folder gets depends on how often Vite reached the file before it, and the check cannot say which the tests "
            + "ran with)";
    private static final String UNCOUNTED = HEAD + ", and the check could not count how often the code before the change reaches it nor measure whether the two orders "
            + "give Vite other compile options: ";

    private static String orders(String file, int times, String names) {
        return unknown(file + LIST + times + " times: the two orders give Vite other compile options (" + names + ")" + ORDERS);
    }

    // A file whose extends is a list, reached more than once in the code before the change: tsconfck turns the list round each time, so the folders
    // that reach it get its members in either order. Measured by two roots of the check's own that extend it, one after the other, in a process of
    // its own: where the two give esbuild other options, obligation 2 is unknown, naming the file and the options; else silent. A list reached once,
    // or none, is not measured.
    private static void lists(Path repo) throws IOException {
        write(repo, "base.json", "{\"extends\":[\"./x.json\",\"./y.json\"]}\n");
        write(repo, "x.json", "{\"compilerOptions\":{\"target\":\"es2016\"}}\n");
        write(repo, "y.json", "{\"compilerOptions\":{\"target\":\"es2022\",\"strict\":true}}\n");
        write(repo, "apps/a/tsconfig.json", "{\"extends\":\"../../base.json\"}\n");
        write(repo, "apps/b/tsconfig.json", "{\"extends\":\"../../base.json\"}\n");
        commit(repo, "a list that two folders reach");
        try {
            reset();
            vitestSays(says(VITE, "apps/a", "apps/b"));
            String two = verdict(repo, r -> {});
            Measure m = measures.isEmpty() ? null : measures.get(0);
            check("tsconfig probe lists: a list reached by two folders whose members give other targets makes obligation 2 unknown, naming the file, how often it "
                    + "is reached and the option, and no test runs", two.equals(orders("base.json", 2, "target")) && events.stream().noneMatch(e -> e.startsWith("run ")));
            check("tsconfig probe lists: it is measured once, after the probe, in a process of its own: an empty folder, a temporary folder of its own that holds "
                    + "its roots, esbuild without worker threads, the probe's refusals and esbuild's transform seen as Vite finds it", measures.size() == 1 && m.emptyCwd()
                    && m.root().equals(calls.get(0).roots().get(3)) && m.folders().equals(List.of("apps/a", "apps/b"))
                    && m.env().get("ESBUILD_WORKER_THREADS").equals("0")
                    && m.scratch().startsWith(Path.of(m.env().get("TMPDIR"))) && m.hooks().contains("wrap = " + Json.quote(VITE) + ",")
                    && m.hooks().contains("registerHooks") && calls.get(0).hooks().contains("wrap = null,"));
            vitestSays(says(VITE, "apps/a"));
            check("tsconfig probe lists: the same list reached by one folder only is read in one order: the count finds one use, and obligation 2 stays satisfied",
                    verdict(repo, r -> {}).startsWith("satisfied") && measures.size() == 1);
            vitestSays(says(VITE, "apps/a", "apps/b"));
            write(repo, "x.json", "{\"compilerOptions\":{\"target\":\"es2022\"}}\n");
            commit(repo, "members that agree on what esbuild gets");
            check("tsconfig probe lists: members that differ only in an option Vite does not hand esbuild give the same options in either order: obligation 2 "
                    + "stays satisfied", verdict(repo, r -> {}).startsWith("satisfied") && measures.size() == 1);
            listsTweak = l -> l.stream().map(x -> x.startsWith("T 0 0 ") ? "T 0 0 ok " + "0".repeat(64) + " {}" : x.startsWith("T 0 1 ") ? "T 0 1 ok " + "1".repeat(64)
                    + " {\"sourceMap\":\"" + "2".repeat(64) + "\"}" : x).toList();
            check("tsconfig probe lists: where an option outside those the check knows differs, the line says another option", verdict(repo, r -> {})
                    .equals(orders("base.json", 2, "another option")));
            listsTweak = l -> l.stream().map(x -> x.startsWith("T 0 0 ") ? "T 0 0 ok " + "0".repeat(64) + " {}" : x.startsWith("T 0 1 ") ? "T 0 1 ok " + "1".repeat(64)
                    + " {}" : x).toList();
            check("tsconfig probe lists: and so it does where what esbuild gets differs outside the compiler options", verdict(repo, r -> {})
                    .equals(orders("base.json", 2, "another option")));
            Map<String, Runnable> faults = new java.util.LinkedHashMap<>();
            faults.put("the measure ended with exit 3", () -> listsExit = 3);
            faults.put("the measure did not end within ", () -> listsExit = 124);
            faults.put("the measure was to load /sdlc-nowhere/x.mjs, which the check does not let it load (only an installed package, before it reads the stand-ins)",
                    () -> listsLoaded = "X \"/sdlc-nowhere/x.mjs\"\n");
            faults.put("the measure wrote a result that does not start and end as it writes it", () -> listsTweak = l -> l.subList(0, l.size() - 1));
            faults.put("the measure gave no result for a file", () -> listsTweak = l -> l.stream().filter(x -> !x.startsWith("T 0 1 ")).toList());
            faults.put("the measure wrote a line in its result that cannot be read", () -> listsTweak = l -> plus(l, "T 7 0 unseen"));
            faults.put("the measure wrote a line in its result that cannot be read (twice)", () -> listsTweak = l -> plus(l, "T 0 0 unseen"));
            faults.put("the measure wrote a line in its result that cannot be read (a value)", () -> listsTweak = l -> l.stream().map(x -> x.startsWith("T 0 0 ")
                    ? "T 0 0 ok " + "0".repeat(64) + " {\"target\":\"es2022\"}" : x).toList());
            faults.put("the measure wrote a line in its result that cannot be read (a folder)", () -> listsTweak = l -> plus(l, "H 9 [\"/x\",\"?\"]"));
            faults.put("the measure gave no count for a folder", () -> listsTweak = l -> l.stream().filter(x -> !x.startsWith("C 1 ")).toList());
            faults.put("the measure measured other files than the lists its count gives", () -> listsTweak = l -> l.stream().filter(x -> !x.startsWith("L 0 ")
                    && !x.startsWith("T 0 ")).toList());
            faults.put("the first time, Vite did not hand esbuild's transform the stand-in", () -> listsTweak = l -> l.stream().map(x -> x.startsWith("T 0 0 ")
                    ? "T 0 0 unseen" : x).toList());
            faults.put("the second time, Vite failed on the stand-in that extends it (EXTENDS_RESOLVE)", () -> listsTweak = l -> l.stream().map(x -> x.startsWith("T 0 1 ")
                    ? "T 0 1 fail EXTENDS_RESOLVE" : x).toList());
            for (Map.Entry<String, Runnable> f : faults.entrySet()) {
                reset();
                vitestSays(says(VITE, "apps/a", "apps/b"));
                f.getValue().run();
                String why = f.getKey().replaceFirst(" \\((twice|a value|a folder)\\)$", "");
                check("tsconfig probe lists: " + f.getKey() + ": obligation 2 is unknown, and says so", verdict(repo, r -> {}).startsWith(unknown("base.json" + (why
                        .startsWith("the measure ") ? UNCOUNTED : LIST + "2 times, and the check could not measure whether the two orders give Vite other compile options: ")
                        + why).stripTrailing()));
            }
            reset();
            vitestSays(says(VITE, "apps/a", "apps/b"));
            write(repo, "x.json", "{\"compilerOptions\":{\"target\":\"es2016\"}}\n");
            write(repo, "base.json", "{\"extends\":[\"./x.json\",\"./y.json\"],\"compilerOptions\":{\"target\":\"es2022\"}}\n");
            commit(repo, "a list file that sets the option itself");
            check("tsconfig probe lists: a list file that sets the option itself wins over what it extends, in either order: obligation 2 stays satisfied",
                    verdict(repo, r -> {}).startsWith("satisfied") && measures.size() == 1);
            write(repo, "base.json", "{\"extends\":[\"./x.json\",\"./y.json\"]}\n");
            write(repo, "mid.json", "{\"extends\":\"./base.json\"}\n");
            write(repo, "apps/a/tsconfig.json", "{\"extends\":\"../../mid.json\"}\n");
            write(repo, "apps/b/tsconfig.json", "{\"extends\":\"../../mid.json\"}\n");
            commit(repo, "a file without a list that extends one with a list");
            check("tsconfig probe lists: where both folders reach the list through a file without one, obligation 2 is unknown, naming the file with the list",
                    verdict(repo, r -> {}).equals(orders("base.json", 2, "target")) && measures.size() == 1);
            git(repo, "rm", "-qf", "mid.json", "apps/b/tsconfig.json");
            write(repo, "tsconfig.json", "{\"extends\":[\"./x.json\",\"./y.json\"]}\n");
            write(repo, "apps/a/tsconfig.json", "{\"extends\":\"../../tsconfig.json\"}\n");
            commit(repo, "a top tsconfig.json with a list that a folder's own extends");
            vitestSays(says(VITE, "", "apps/a"));
            check("tsconfig probe lists: a top tsconfig.json with a list, which Vite takes for the top folder and reaches again through a folder's own that extends "
                    + "it, makes obligation 2 unknown, naming it", verdict(repo, r -> {}).equals(orders("tsconfig.json", 2, "target")));
            git(repo, "rm", "-qf", "tsconfig.json");
            commit(repo, "no top tsconfig.json");
            write(repo, "node_modules/@t/cfg/base.json", "{\"extends\":[\"./x.json\",\"./y.json\"]}\n");
            write(repo, "node_modules/@t/cfg/x.json", "{\"compilerOptions\":{\"jsx\":\"preserve\"}}\n");
            write(repo, "node_modules/@t/cfg/y.json", "{\"compilerOptions\":{\"jsx\":\"react\",\"target\":\"es2022\"}}\n");
            write(repo, "apps/a/tsconfig.json", "{\"extends\":\"@t/cfg/base.json\"}\n");
            write(repo, "apps/b/tsconfig.json", "{\"extends\":\"@t/cfg/base.json\"}\n");
            commit(repo, "a list in an installed package that two folders reach");
            vitestSays(says(VITE, "apps/a", "apps/b"));
            check("tsconfig probe lists: a list file of an installed package that two folders reach is measured as well, named in the working folder",
                    verdict(repo, r -> {}).equals(orders("node_modules/@t/cfg/base.json", 2, "jsx")));
        } finally {
            reset();
            if (Files.exists(repo.resolve("node_modules/@t"))) delete(repo.resolve("node_modules/@t"));
            git(repo, "rm", "-rqf", "--ignore-unmatch", "apps", "base.json", "x.json", "y.json", "mid.json", "tsconfig.json");
            commit(repo, "no list");
        }
    }

    // A list file reached without an extends: named in the references of a tsconfig.json, which tsconfck reads as it is, with no resolution. The
    // count reads each folder with a cache of its own, and counts a file a folder read without resolving it.
    private static void references(Path repo) throws IOException {
        write(repo, "base.json", "{\"extends\":[\"./x.json\",\"./y.json\"]}\n");
        write(repo, "x.json", "{\"compilerOptions\":{\"target\":\"es2016\"}}\n");
        write(repo, "y.json", "{\"compilerOptions\":{\"target\":\"es2022\"}}\n");
        write(repo, "tsconfig.json", "{\"files\":[],\"references\":[{\"path\":\"./base.json\"}]}\n");
        write(repo, "apps/b/tsconfig.json", "{\"extends\":\"../../base.json\"}\n");
        commit(repo, "a list file named in references and extended by a folder's own");
        try {
            reset();
            vitestSays(says(VITE, "", "apps/b"));
            check("tsconfig probe lists: a list file named in the references of the top tsconfig.json and extended by a folder's own is reached twice: obligation "
                    + "2 is unknown, naming it", verdict(repo, r -> {}).equals(orders("base.json", 2, "target")));
            vitestSays(says(VITE, ""));
            check("tsconfig probe lists: named in the references of one tsconfig.json alone, it is reached once: obligation 2 stays satisfied, though it is measured",
                    verdict(repo, r -> {}).startsWith("satisfied") && measures.size() == 1);
            vitestSays(says(VITE, "", "apps/b"));
            listsShared = true;
            check("tsconfig probe lists: where the count does not read a folder's own tsconfig.json with its own cache, it cannot count: obligation 2 is unknown, "
                    + "naming each list file and why", verdict(repo, r -> {}).equals(unknown("base.json" + UNCOUNTED + "with a cache of its own, Vite did not read the "
                    + "tsconfig.json of the top folder, so the check cannot tell that the cache of each folder is its own (this Vite keeps one cache for every config, "
                    + "or the check does not see what it reads))")));
            reset();
            write(repo, "apps/b/tsconfig.json", "{\"files\":[],\"references\":[{\"path\":\"../../base.json\"}]}\n");
            commit(repo, "a list file named in two references and extended by none");
            vitestSays(says(VITE, "", "apps/b"));
            check("tsconfig probe lists: a list file read twice through references and reached by no extends keeps its order: obligation 2 stays satisfied, "
                    + "though it is measured", verdict(repo, r -> {}).startsWith("satisfied") && measures.size() == 1);
            git(repo, "rm", "-rqf", "base.json", "apps/b/tsconfig.json");
            write(repo, "tsconfig.json", "{\"files\":[],\"references\":[{\"path\":\"./apps/a\"}]}\n");
            write(repo, "apps/a/tsconfig.json", "{\"extends\":[\"../../x.json\",\"../../y.json\"]}\n");
            commit(repo, "a list in a folder's own tsconfig.json, named in references");
            vitestSays(says(VITE, "", "apps/a"));
            check("tsconfig probe lists: a list in a folder's own tsconfig.json that another names in its references is read twice and reached by no extends: "
                    + "obligation 2 stays satisfied", verdict(repo, r -> {}).startsWith("satisfied") && measures.size() == 1);
            write(repo, "apps/b/tsconfig.json", "{\"extends\":\"../a/tsconfig.json\"}\n");
            commit(repo, "and extended once by another folder's own");
            vitestSays(says(VITE, "apps/a", "apps/b"));
            check("tsconfig probe lists: a list in a folder's own tsconfig.json that another extends once is reached twice: obligation 2 is unknown, naming it",
                    verdict(repo, r -> {}).equals(orders("apps/a/tsconfig.json", 2, "target")));
            reset();
            git(repo, "rm", "-rqf", "apps", "tsconfig.json");
            write(repo, "tsconfig.json", "{\"files\":[],\"references\":[{\"path\":\"./base.json\"}]}\n");
            write(repo, "apps/b/tsconfig.json", "{\"extends\":\"../../base.json\"}\n");
            write(repo, "base.json", "{\"extends\":\"./x.json\"}\n");
            commit(repo, "no list");
            vitestSays(says(VITE, "", "apps/b"));
            check("tsconfig probe lists: where no file of the record extends a list, nothing more runs", verdict(repo, r -> {}).startsWith("satisfied")
                    && measures.isEmpty() && calls.size() == 1);
        } finally {
            reset();
            git(repo, "rm", "-rqf", "--ignore-unmatch", "apps", "base.json", "x.json", "y.json", "tsconfig.json");
            commit(repo, "no list");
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
            write(dir, "inst/node_modules/esbuild/package.json", "{\"name\":\"esbuild\",\"main\":\"lib/main.js\"}\n");
            write(dir, "inst/node_modules/esbuild/lib/main.js", FAKE_ESBUILD);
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
            git(repo, "rm", "-rqf", "apps");
            commit(repo, "no chain");
            nodeLists(repo, vite, results);
        } finally {
            TsconfigProbe.prober = real;
            delete(dir);
            if (Files.exists(repo.resolve("apps"))) {
                git(repo, "rm", "-rqf", "apps");
                commit(repo, "no chain");
            }
        }
    }

    // The measure of the lists in Node: Vite hands esbuild's transform other options the second time a chain reaches the list; only hashes leave it.
    private static void nodeLists(Path repo, Path vite, List<String> results) throws IOException {
        write(repo, "base.json", "{\"extends\":[\"./x.json\",\"./y.json\"]}\n");
        write(repo, "x.json", "{\"compilerOptions\":{\"target\":\"es2016\"}}\n");
        write(repo, "y.json", "{\"compilerOptions\":{\"target\":\"es2022\"}}\n");
        write(repo, "apps/a/tsconfig.json", "{\"extends\":\"../../base.json\"}\n");
        write(repo, "apps/b/tsconfig.json", "{\"extends\":\"../../base.json\"}\n");
        commit(repo, "a list that two folders reach");
        try {
            vitestSays(says(vite.toString(), "apps/a", "apps/b"));
            results.clear();
            String v = verdict(repo, r -> {});
            String measured = results.size() == 2 ? results.get(1) : "";
            check("tsconfig probe lists: in Node, a list that two folders reach, whose members give other targets, makes obligation 2 unknown, naming the file and "
                    + "the option", v.equals(orders("base.json", 2, "target")));
            check("tsconfig probe lists: in Node, the count reads each folder with a cache of its own, and only hashes of the options leave the measure, never a "
                    + "value", measured.startsWith("sdlc-tsconfig-lists 1\nC 0 ok\n") && measured.contains("\nC 1 ok\n") && measured.contains("\nT 0 0 ok ")
                    && measured.contains("\nT 0 1 ok ") && measured.endsWith("\nE\n") && !measured.contains("es20") && measured.split("\nH 1 ", -1).length > 3);
            write(repo, "x.json", "{\"compilerOptions\":{\"target\":\"es2022\"}}\n");
            commit(repo, "members that agree");
            results.clear();
            check("tsconfig probe lists: in Node, members that agree give the same options in either order: obligation 2 stays satisfied", verdict(repo, r -> {})
                    .startsWith("satisfied") && results.size() == 2);
            write(repo, "x.json", "{\"compilerOptions\":{\"target\":\"es2016\"}}\n");
            write(repo, "tsconfig.json", "{\"files\":[],\"references\":[{\"path\":\"./base.json\"}]}\n");
            git(repo, "rm", "-qf", "apps/a/tsconfig.json");
            commit(repo, "a list file named in references and extended by a folder's own");
            vitestSays(says(vite.toString(), "", "apps/b"));
            check("tsconfig probe lists: in Node, a list file named in references and extended by a folder's own is reached twice: obligation 2 is unknown, "
                    + "naming it", verdict(repo, r -> {}).equals(orders("base.json", 2, "target")));
            write(repo, "apps/b/tsconfig.json", "{\"files\":[],\"references\":[{\"path\":\"../../base.json\"}]}\n");
            commit(repo, "a list file named in two references and extended by none");
            results.clear();
            check("tsconfig probe lists: in Node, a list file read twice through references and reached by no extends keeps its order: obligation 2 stays "
                    + "satisfied, though it is measured", verdict(repo, r -> {}).startsWith("satisfied") && results.size() == 2);
        } finally {
            git(repo, "rm", "-rqf", "--ignore-unmatch", "apps", "base.json", "x.json", "y.json", "tsconfig.json");
            commit(repo, "no list");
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

    // A Vite of the probe's own: transformWithEsbuild reads the tsconfig.json of the file's folder and what it extends, as tsconfck does: each file
    // once for a cache (the process's, or one of a config of its own), each extends resolved every time a chain reaches it, a list turned round in
    // what the cache keeps each time an extends reaches it; tsconfck's errors, whose message echoes what a file holds; and some of the options it
    // takes handed to esbuild's transform.
    private static final String FAKE_VITE = """
            import { promises } from 'node:fs';
            import { createRequire } from 'node:module';
            import { dirname, join } from 'node:path';
            import { transform } from 'esbuild';
            const fail = (code, message, file) => Object.assign(new Error(message), { code, tsconfigFile: file });
            const TAKEN = ['jsx', 'target', 'useDefineForClassFields'];
            const caches = new WeakMap(), shared = { files: new Map(), roots: new Map() };
            const cacheOf = (config) => {
              if (config === undefined) return shared;
              if (!caches.has(config)) caches.set(config, { files: new Map(), roots: new Map() });
              return caches.get(config);
            };
            const parseFile = (file, cache) => {
              if (!cache.files.has(file)) cache.files.set(file, (async () => {
                let text, json;
                try { text = await promises.readFile(file, 'utf8'); } catch { throw fail('PARSE_FILE', 'cannot read ' + file, file); }
                try { json = JSON.parse(text); } catch { throw fail('PARSE_FILE', 'parsing ' + file + ' failed: ' + text, file); }
                if (typeof json.load === 'string') await import(json.load);
                return { tsconfig: json };
              })());
              return cache.files.get(file);
            };
            const chain = async (file, cache, seen, root) => {
              const kept = (await parseFile(file, cache)).tsconfig, t = root ? JSON.parse(JSON.stringify(kept)) : kept;
              const list = t.extends === undefined ? [] : Array.isArray(t.extends) ? t.extends.reverse() : [t.extends], out = {};
              for (const ext of [...list].reverse()) {
                if (typeof ext !== 'string') continue;
                let to;
                try { to = createRequire(file).resolve(ext); } catch { throw fail('EXTENDS_RESOLVE', 'failed to resolve "extends":"' + ext + '" in ' + file, file); }
                if (seen.includes(to)) throw fail('EXTENDS_CIRCULAR', 'circular', file);
                Object.assign(out, await chain(to, cache, [...seen, to], false));
              }
              if (root && Array.isArray(t.references)) {
                for (const ref of t.references) {
                  if (!ref || typeof ref.path !== 'string') continue;
                  const named = join(dirname(file), ref.path);
                  await chain(named.endsWith('.json') ? named : join(named, 'tsconfig.json'), cache, [], false);
                }
              }
              return Object.assign(out, t.compilerOptions);
            };
            export const version = '7.3.8';
            export async function transformWithEsbuild(code, file, options, inMap, config) {
              if (file.endsWith('.js')) return { code };
              const cache = cacheOf(config), at = join(dirname(file), 'tsconfig.json');
              if (!cache.roots.has(at)) cache.roots.set(at, chain(at, cache, [], true));
              const all = await cache.roots.get(at), compilerOptions = {};
              for (const k of TAKEN) if (k in all) compilerOptions[k] = all[k];
              return transform(code, { sourcemap: true, sourcefile: file, loader: 'ts', tsconfigRaw: { compilerOptions } });
            }
            """;

    private static final String FAKE_ESBUILD = """
            exports.version = '0.0.0';
            exports.transform = async function (code, options) { return { code, map: '' }; };
            """;

    // The stand-in of the probe: each chain read from the disk as tsconfck reads it, the nearest tsconfig.json at or above the folder in the root,
    // with extends resolved as Node resolves it, and each file once for the process; for each root and folder, the result and what it resolved and
    // read; the list of what it loaded, and its result, as the probe writes them.
    private static Proc standIn(Path cwd, Path hooks, Path script, Map<String, String> env, int timeout) {
        String s = read(script), h = read(hooks);
        if (s.contains("'sdlc-tsconfig-lists 1'")) return listsStandIn(cwd, hooks, script, env);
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
        Map<Path, String> cache = new HashMap<>(), texts = new HashMap<>();
        for (int i = 0; i < roots.size(); i++) {
            for (int j = 0; j < folders.size(); j++) {
                List<String> record = new ArrayList<>();
                Path file = nearest(roots.get(i), roots.get(i).resolve(folders.get(j)));
                out.add("O " + i + " " + j + " " + (file == null ? "ok" : parse(file, record, cache, texts)));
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

    // What tsconfck makes of the chain from this file: ok, or its code. A file it took as a folder's own is taken once for the process; each file is
    // read once for the process, and each extends resolved every time a chain reaches it, as tsconfck does.
    private static String parse(Path file, List<String> record, Map<Path, String> cache, Map<Path, String> texts) {
        String known = cache.get(file);
        if (known != null) return known;
        String said = chain(file, record, texts, new ArrayList<>());
        for (Path ref : referenced(file, texts)) chain(ref, record, texts, new ArrayList<>());
        cache.put(file, said);
        return said;
    }

    // The files a tsconfig.json names in references, as tsconfck finds them: the path joined to its folder, a folder's tsconfig.json.
    private static List<Path> referenced(Path file, Map<Path, String> texts) {
        List<Path> out = new ArrayList<>();
        Object json;
        try {
            json = texts.get(file) == null ? null : Json.parseStrict(texts.get(file));
        } catch (RuntimeException e) {
            return out;
        }
        if (!(json instanceof Map<?, ?> m) || !(m.get("references") instanceof List<?> refs)) return out;
        for (Object r : refs) {
            if (!(r instanceof Map<?, ?> ref) || !(ref.get("path") instanceof String named)) continue;
            Path to = file.resolveSibling(named).normalize();
            out.add(to.toString().endsWith(".json") ? to : to.resolve("tsconfig.json"));
        }
        return out;
    }

    private static String chain(Path at, List<String> record, Map<Path, String> texts, List<Path> seen) {
        if (!texts.containsKey(at)) {
            try {
                String text = Files.readString(at);
                record.add("H " + Json.write(Arrays.asList(at.toString(), sha(text))));
                texts.put(at, text);
            } catch (IOException e) {
                record.add("H " + Json.write(Arrays.asList(at.toString(), "!ENOENT")));
                texts.put(at, null);
            }
        }
        String text = texts.get(at);
        if (text == null) return "fail PARSE_FILE";
        Object json;
        try {
            json = Json.parseStrict(text);
        } catch (RuntimeException e) {
            return "fail PARSE_FILE";
        }
        if (!(json instanceof Map<?, ?> m)) return "ok";
        for (String ext : extended(m)) {
            Path to = resolve(ext, at.getParent());
            record.add("V " + Json.write(Arrays.asList(at.toString(), sha(ext), to == null ? null : to.toString())));
            if (to == null) return "fail EXTENDS_RESOLVE";
            if (seen.contains(to)) return "fail EXTENDS_CIRCULAR";
            List<Path> further = new ArrayList<>(seen);
            further.add(to);
            String said = chain(to, record, texts, further);
            if (!said.equals("ok")) return said;
        }
        return "ok";
    }

    private static List<String> extended(Map<?, ?> m) {
        if (m.get("extends") instanceof String ext) return List.of(ext);
        if (m.get("extends") instanceof List<?> l) return l.stream().filter(String.class::isInstance).map(String.class::cast).toList();
        return List.of();
    }

    // The stand-in of the measure of the lists: for each folder of the root, what it resolves and reads with a cache of its own (its nearest
    // tsconfig.json, what that extends, and what its references name); for each file from which those resolutions gave two files, the options Vite
    // hands esbuild the first and the second time a chain reaches it, as tsconfck reads them (a list turned round each time it is reached, its first
    // member winning the second time), of the options Vite takes.
    private static Proc listsStandIn(Path cwd, Path hooks, Path script, Map<String, String> env) {
        String s = read(script), h = read(hooks);
        Path root = Path.of(quoted(s, "root"));
        List<String> folders = Json.list(Json.parseStrict(after(s, "folders"))).stream().map(o -> (String) o).toList();
        String[] list = cwd.toFile().list();
        measures.add(new Measure(root, folders, h, env, list != null && list.length == 0, Path.of(quoted(s, "scratch"))));
        List<String> out = new ArrayList<>(List.of("sdlc-tsconfig-lists 1"));
        Map<String, java.util.Set<String>> gave = new java.util.TreeMap<>();
        for (int j = 0; j < folders.size(); j++) {
            List<String> record = new ArrayList<>();
            Path near = nearest(root, root.resolve(folders.get(j)));
            if (near != null && !listsShared) {
                Map<Path, String> own = new HashMap<>();
                chain(near, record, own, new ArrayList<>());
                for (Path ref : referenced(near, own)) chain(ref, record, own, new ArrayList<>());
            }
            out.add("C " + j + " ok");
            for (String r : record) {
                if (!r.startsWith("V ")) continue;
                out.add("V " + j + " " + r.substring(2));
                List<Object> v = Json.list(Json.parseStrict(r.substring(2)));
                if (v.get(2) instanceof String to) gave.computeIfAbsent((String) v.get(0), k -> new java.util.TreeSet<>()).add(to);
            }
            for (String r : record) if (r.startsWith("H ")) out.add("H " + j + " " + r.substring(2));
        }
        List<String> files = gave.entrySet().stream().filter(e -> e.getValue().size() >= 2).map(Map.Entry::getKey).toList();
        for (int i = 0; i < files.size(); i++) {
            out.add("L " + i + " " + Json.quote(files.get(i)));
            Map<Path, Integer> reaches = new HashMap<>();
            for (int k = 0; k < 2; k++) {
                Map<String, Object> options = new java.util.TreeMap<>(options(Path.of(files.get(i)), reaches));
                options.keySet().retainAll(TAKEN);
                Map<String, Object> names = new java.util.TreeMap<>();
                for (Map.Entry<String, Object> o : options.entrySet()) names.put(o.getKey(), sha(Json.write(o.getValue())));
                out.add("T " + i + " " + k + " ok " + sha(Json.write(options)) + " " + Json.write(names));
            }
        }
        out.add("E");
        try {
            Files.writeString(Path.of(quoted(s, "resultTo")), String.join("\n", listsTweak.apply(out)) + "\n");
            Files.writeString(Path.of(quoted(h, "to")), "sdlc-tsconfig-probe 1\nS \"probe\"\n" + listsLoaded);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return new Proc(listsExit, "", "");
    }

    // Some of the options Vite takes from a tsconfig.json for esbuild.
    private static final List<String> TAKEN = List.of("experimentalDecorators", "jsx", "target", "useDefineForClassFields");

    private static Map<String, Object> options(Path at, Map<Path, Integer> reaches) {
        Map<String, Object> out = new HashMap<>();
        if (!(Json.parseStrict(read(at)) instanceof Map<?, ?> m)) return out;
        List<String> members = new ArrayList<>(extended(m));
        if (m.get("extends") instanceof List<?> && reaches.merge(at, 1, Integer::sum) % 2 == 0) java.util.Collections.reverse(members);
        for (String ext : members) {
            Path to = resolve(ext, at.getParent());
            if (to != null) out.putAll(options(to, reaches));
        }
        if (m.get("compilerOptions") instanceof Map<?, ?> own) for (Map.Entry<?, ?> e : own.entrySet()) out.put((String) e.getKey(), e.getValue());
        return out;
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
