package sdlc.selftest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import sdlc.check.Check;
import sdlc.check.VitestStart;
import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Trusted;
import sdlc.util.Json;
import sdlc.util.Proc;

// The start of obligation 2: Vitest, started on the code before the change, says which files it reads. A stand-in takes Vitest's place and writes
// the account that the reporter would; the reporter itself is proven against Vitest outside the self tests.
final class VitestStartTests {
    private VitestStartTests() {}

    static final String LINE = "build files and test configuration are unchanged   [";
    static final String FROM_BOTH = "read from git and from Vitest, started on the code before the change]";
    private static final String BY = "by Vitest's own account of the code before the change";

    // What the stand-in was given each time it took Vitest's place.
    private record Start(Path checkout, String project, List<String> args, Map<String, String> env, boolean pure, String script, String hooks, boolean freshTmp) {}

    static final String HEADER = "sdlc-vitest-start 1\n";

    private static final List<Start> starts = new ArrayList<>();
    private static int code;

    static void run() throws IOException {
        Path savedRoot = Ctx.root;
        Config savedCfg = Ctx.cfg;
        Path repo = Files.createTempDirectory("sdlc-vitest-start").toRealPath();
        try {
            windowsPaths();
            Trusted.env = name -> null;
            VitestStart.inherited = name -> null;
            base(repo);
            raises(repo);
            doubts(repo);
            hook(repo);
            view(repo);
            wholeAccount(repo);
            onlyRaises(repo);
            notStarted(repo);
            noProcess(repo);
        } finally {
            VitestStart.starter = defaultStarter;
            VitestStart.inherited = System::getenv;
            VitestStart.workingFolder = () -> Ctx.root;
            Trusted.env = System::getenv;
            Proc.watch(null);
            Ctx.root = savedRoot;
            Ctx.cfg = savedCfg;
            delete(repo);
        }
    }

    private static final VitestStart.Starter defaultStarter = VitestStart.starter;

    // The copy's paths as Windows writes them, in the lines of a run on Windows: natively (Node, tsconfck) and with / (Vite). Here, on any system.
    private static void windowsPaths() {
        String copy = "C:\\Users\\runneradmin\\AppData\\Local\\Temp\\sdlc-check-before-10944046365049155044", slashed = copy.replace('\\', '/');
        Map<String, String> lines = new java.util.LinkedHashMap<>();
        lines.put("Vite failed on a stand-in TypeScript file: failed to resolve \"extends\":\"@repo/ts\" in " + copy + "\\web\\tsconfig.json",
                "Vite failed on a stand-in TypeScript file: failed to resolve \"extends\":\"@repo/ts\" in web/tsconfig.json");
        lines.put(copy + "\\web", "web");
        lines.put(copy + "\\test\\fx", "test/fx");
        lines.put("Failed to resolve entry for package \"@repo/s\". The package may have incorrect main/module/exports specified in its package.json: " + slashed
                + "/packages/s/package.json", "Failed to resolve entry for package \"@repo/s\". The package may have incorrect main/module/exports specified in its "
                + "package.json: packages/s/package.json");
        lines.put("its package.json: " + copy + "\\packages\\s\\package.json", "its package.json: packages/s/package.json");
        lines.put(copy + "\\vitest.config.js", "vitest.config.js");
        lines.put(copy + "\\apps\\web", "apps/web");
        lines.put(copy + "\\apps\\web\\shared.js", "apps/web/shared.js");
        lines.put("Vitest ran in " + copy + " and in " + slashed + ".", "Vitest ran in the copy and in the copy.");
        lines.put("Cannot find module '" + copy + "\\x.js' from " + slashed + "/a b.js", "Cannot find module 'x.js' from a b.js");
        lines.put(copy + "2\\x and C:\\sdlc-nowhere\\fx", "the copy2\\x and C:\\sdlc-nowhere\\fx");
        for (Map.Entry<String, String> e : lines.entrySet()) {
            String got = VitestStart.asRepository(e.getKey(), copy, '\\');
            check("vitest start: on Windows, the copy's paths are the repository's, written with /: " + e.getValue(), got.equals(e.getValue()), got);
        }
        String posix = "/tmp/sdlc-check-before-1";
        for (String line : List.of(posix + "/web/tsconfig.json", "in " + posix, posix + "2/x", posix + "/a" + posix, posix + "//x", "a\\b " + posix + "/c\\d", "none")) {
            String got = VitestStart.asRepository(line, posix, '/');
            check("vitest start: on Linux and macOS, the copy's paths are the repository's as before: " + line, got.equals(line.replace(posix + "/", "")
                    .replace(posix, "the copy")), got);
        }
        String node = "Cannot find module '" + copy + "\\packages\\s\\dist\\index.js'. Please verify that the package.json has a valid \"main\" entry";
        Map<String, List<String>> windows = new java.util.LinkedHashMap<>();
        windows.put(node, List.of(copy + "\\packages\\s\\dist\\index.js"));
        windows.put("Cannot find module '" + slashed + "/node_modules/@repo/s/dist/index.js'", List.of(slashed + "/node_modules/@repo/s/dist/index.js"));
        windows.put("Cannot find module '\\\\server\\share\\x.js'", List.of("\\\\server\\share\\x.js"));
        windows.put("Cannot find module 'x' or '/x' or 'C:x' or '\\x'", List.of());
        for (Map.Entry<String, List<String>> e : windows.entrySet()) {
            List<String> got = VitestStart.quotedPaths(e.getKey(), true);
            check("vitest start: on Windows, the absolute paths Node quotes are found by their shape: " + e.getKey(), got.equals(e.getValue()), got.toString());
        }
        Map<String, List<String>> unix = new java.util.LinkedHashMap<>();
        unix.put("Cannot find module '/tmp/c/packages/s/dist/index.js'. Please verify", List.of("/tmp/c/packages/s/dist/index.js"));
        unix.put(node, List.of());
        unix.put("Cannot find module 'x' or 'C:/x' or '/'", List.of());
        for (Map.Entry<String, List<String>> e : unix.entrySet()) {
            List<String> got = VitestStart.quotedPaths(e.getKey(), false);
            check("vitest start: on Linux and macOS, the absolute paths Node quotes are found by their shape: " + e.getKey(), got.equals(e.getValue()), got.toString());
        }
    }

    private static void base(Path repo) throws IOException {
        write(repo, ".gitignore", "/local/\nnode_modules/\n");
        write(repo, "package.json", "{\"type\":\"module\",\"devDependencies\":{\"vitest\":\"3.2.4\"}}\n");
        write(repo, "vitest.config.js", "export default { test: {} };\n");
        write(repo, "docs/mandates/m.json", "{\"mandate\":\"v0\",\"id\":\"m\",\"intent\":\"Change one thing\",\"scope\":{\"paths\":[\"**\"]},"
                + "\"oracle\":{\"scenarios\":[\"src/half.test.js#halves\"]}}\n");
        write(repo, "src/calc.js", "export const half = (n) => Math.floor(n / 3);\n");
        write(repo, "src/setup.js", "// set up\n");
        write(repo, "src/old-setup.js", "// set up, as it was\n");
        write(repo, "src/boot/main.js", "// boot\n");
        write(repo, "src/boot/package.json", "{\"main\":\"main.js\"}\n");
        write(repo, "src/env.js", "export default {};\n");
        write(repo, "packages/s/index.js", "// a package of the repository\n");
        write(repo, "packages/t/index.js", "// a package that packages/s depends on\n");
        write(repo, "src/keep.test.js", "import { test } from 'vitest';\ntest('keeps', () => {});\n");
        write(repo, "local/setup.js", "// ignored by git\n");
        git(repo, "init", "-q", "-b", "main");
        // The working folder's files are written here with LF; Git for Windows, set as it comes, would check the trees out with CRLF, and every file
        // the probe hashes would differ from the working folder's. Each tree holds the bytes the commit holds, as on Linux.
        git(repo, "config", "core.autocrlf", "false");
        commit(repo, "base");
        Ctx.init(repo);
    }

    // The change: the code and its test, and whatever the step adds.
    private static String verdict(Path repo, Map<String, String> opt, Step step) throws IOException {
        write(repo, "src/calc.js", "export const half = (n) => Math.floor(n / 2);\n");
        write(repo, "src/half.test.js", "import { test } from 'vitest';\ntest('halves', () => {});\n");
        step.on(repo);
        PrintStream out = System.out;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        System.setOut(new PrintStream(sink, true, StandardCharsets.UTF_8));
        try {
            code = Check.run(opt);
        } finally {
            System.setOut(out);
            git(repo, "reset", "-q", "--hard");
            git(repo, "clean", "-fdq");
        }
        String all = sink.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        heard(all);
        return all;
    }

    // What the check printed since the checks before (its exit code, the first line of each obligation and the details of obligation 2), shown
    // under a check that fails, so that a run on another system shows it.
    private static final List<String> HEARD = new ArrayList<>();
    private static boolean checked;

    private static void heard(String all) {
        if (checked) HEARD.clear();
        checked = false;
        StringBuilder kept = new StringBuilder("exit " + code + "\n");
        String two = line(all);
        for (String l : all.split("\n")) if (l.matches("(satisfied|violated|unknown|not run)\\s.*") && !two.startsWith(l.strip())) kept.append(l.strip()).append('\n');
        HEARD.add(kept + (two.isEmpty() ? "(no line of build files and test configuration)" : two));
    }

    static void check(String name, boolean ok) {
        check(name, ok, null);
    }

    // And what else the check rests on, where it fails.
    static void check(String name, boolean ok, String more) {
        int failed = Asserts.failed;
        Asserts.check(name, ok);
        if (Asserts.failed > failed) {
            for (String s : HEARD) System.out.println("     said: " + s.strip().replace("\n", "\n           "));
            if (more != null) System.out.println("     also: " + more);
        }
        checked = true;
    }

    // A path outside the repository and outside any node_modules folder that is absolute here: Windows reads /sdlc-nowhere as a path on the drive of
    // the folder it is read from, which is no absolute path, so there it is one on the drive of the temporary folder.
    static String nowhere(String rel) {
        Path tmp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath();
        Path root = tmp.getRoot();
        return (root == null ? tmp : root).resolve("sdlc-nowhere").resolve(rel).toString();
    }

    static String ran(Path repo, Step step) throws IOException {
        return verdict(repo, Map.of("mandate", "m", "runs", "1"), step);
    }

    interface Step {
        void on(Path repo) throws IOException;
    }

    // The stand-in writes what the account says, given the copy Vitest was started in, and the hook's list of what Node loaded; null writes none.
    static void vitestSays(Function<Path, String> account) {
        vitestSays(account, c -> HEADER);
    }

    static void vitestSays(Function<Path, String> account, Function<Path, String> loaded) {
        vitestSays(account, loaded, c -> null);
    }

    // And the error that ended it, as the start script writes it.
    private static void vitestSays(Function<Path, String> account, Function<Path, String> loaded, Function<Path, String> failed) {
        starts.clear();
        VitestStart.starter = (checkout, project, hooks, args, env, timeout) -> {
            String script = args.size() == 1 ? read(Path.of(args.get(0))) : "";
            boolean pure = !Files.exists(checkout.resolve("src/half.test.js")) && read(checkout.resolve("src/calc.js")).contains("n / 3");
            String tmp = env.get("TMPDIR");
            String[] inTmp = tmp != null && Path.of(tmp).isAbsolute() ? Path.of(tmp).toFile().list() : null;
            boolean fresh = inTmp != null && inTmp.length == 0;
            starts.add(new Start(checkout, project, args, env, pure, script, read(hooks), fresh));
            String said = account.apply(checkout), list = loaded.apply(checkout), why = failed.apply(checkout);
            try {
                if (said != null) Files.writeString(Path.of(quoted(script, "reportTo")), said);
                if (list != null) Files.writeString(Path.of(quoted(script, "to")), list);
                if (why != null) Files.writeString(Path.of(quoted(script, "failTo")), why);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            return new Proc(0, "", "");
        };
    }

    // The path the start's file holds as name = "...", or null.
    private static String quoted(String text, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[ ,]" + name + " = (\"(?:[^\"\\\\]|\\\\.)*\")").matcher(text);
        return m.find() && Json.parseStrict(m.group(1)) instanceof String s ? s : null;
    }

    // The names Vitest resolves only when it runs a test, as the start reports them, and the comments of a test file that name its environment.
    private static void late(Path repo) throws IOException {
        java.util.function.BiFunction<Path, String, String> late = (c, entries) -> setup(c).replace("\"late\":[]", "\"late\":[" + entries + "]");
        Function<Path, String> env = c -> Json.quote(c.resolve("src/env.js").toString()), pre = c -> Json.quote(c.resolve("src/setup.js").toString());
        Step touch = r -> {
            write(r, "src/env.js", "export default {};\n// changed\n");
            write(r, "src/setup.js", "// changed\n");
        };
        vitestSays(c -> late.apply(c, "{\"key\":\"environmentMatchGlobs\",\"name\":\"./src/env.js\",\"file\":" + env.apply(c) + "},{\"key\":\"poolOptions.forks.execArgv\","
                + "\"name\":\"./src/setup.js\",\"file\":" + pre.apply(c) + "}"));
        String got = line(ran(repo, touch));
        check("vitest start: an environment that Vitest resolves when it runs a test, and a file its workers load first, are violated where the change touches them",
                got.startsWith("violated") && got.contains("src/env.js (Vitest loads it with environmentMatchGlobs, " + BY + ")")
                && got.contains("src/setup.js (Vitest's workers load it first, by poolOptions.forks.execArgv, " + BY + ")"));
        vitestSays(c -> late.apply(c, "{\"key\":\"env.NODE_OPTIONS\",\"name\":\"./src/setup.js\",\"file\":" + pre.apply(c) + "},{\"key\":\"poolMatchGlobs\",\"name\":"
                + "\"./src/env.js\",\"file\":" + env.apply(c) + "},{\"key\":\"@vitest-environment in src/half.test.js\",\"name\":\"./src/env.js\",\"file\":" + env.apply(c) + "}"));
        got = line(ran(repo, touch));
        check("vitest start: so are a file that NODE_OPTIONS of the configuration preloads, a pool of poolMatchGlobs and the environment a test file names",
                got.contains("src/setup.js (Vitest's workers load it first, by env.NODE_OPTIONS, " + BY + ")") && got.contains("src/env.js (Vitest loads it with poolMatchGlobs, ")
                && got.contains("src/env.js (Vitest loads it with @vitest-environment in src/half.test.js, "));
        vitestSays(c -> late.apply(c, "{\"key\":\"process.env.NODE_OPTIONS\",\"name\":\"./src/setup.js\",\"file\":" + pre.apply(c) + "}"));
        check("vitest start: so is a file that NODE_OPTIONS preloads, which the configuration's own code set",
                line(ran(repo, touch)).contains("src/setup.js (Vitest's workers load it first, by process.env.NODE_OPTIONS, " + BY + ")"));
        vitestSays(c -> late.apply(c, "{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"@repo/s\",\"folder\":" + Json.quote(c.resolve("packages/s").toString()) + "}"));
        got = line(ran(repo, r -> write(r, "packages/s/index.js", "// changed\n")));
        check("vitest start: a package that Vitest's workers load first by its name counts whole: a changed file in its folder is violated",
                got.startsWith("violated") && got.contains("packages/s/index.js (in the folder of the package @repo/s, which Vitest's workers load first, by "
                        + "poolOptions.forks.execArgv: which of its files Node takes depends on the conditions it resolves with, so each counts, " + BY + ")"));
        check("vitest start: and one with no changed file in its folder leaves obligation 2 as it was", line(ran(repo, r -> {})).startsWith("satisfied"));
        vitestSays(c -> late.apply(c, "{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"@repo/top\",\"folder\":" + Json.quote(c.toString()) + "}"));
        check("vitest start: a package whose folder is the repository's top folder, linked from node_modules, counts every changed file",
                line(ran(repo, r -> write(r, "packages/t/index.js", "// changed\n"))).contains("packages/t/index.js (in the folder of the package @repo/top, "));
        vitestSays(c -> late.apply(c, "{\"key\":\"environment\",\"name\":\"./src/env.js\",\"file\":" + env.apply(c) + "}"));
        check("vitest start: and one the change leaves alone keeps obligation 2 satisfied", line(ran(repo, r -> {})).startsWith("satisfied"));
        vitestSays(c -> late.apply(c, "{\"key\":\"environment\",\"name\":\"repo\",\"file\":null}"));
        check("vitest start: a name Vitest resolves when it runs a test, which the start could not resolve, is unknown",
                line(ran(repo, r -> {})).equals("unknown   " + LINE + FROM_BOTH + "\nrepo (Vitest loads it with environment when it runs a test, and the check could not "
                        + "resolve it to a path: this check cannot place it)\n"));
        vitestSays(c -> late.apply(c, "{\"key\":\"poolOptions.threads.execArgv\",\"option\":\"--inspect\"},{\"key\":\"env.NODE_OPTIONS\",\"option\":\"--max_old_space_size=4096\"}"));
        check("vitest start: an option Vitest starts its workers with that is not harmless is unknown; a harmless one is let through",
                line(ran(repo, r -> {})).equals("unknown   " + LINE + FROM_BOTH + "\nthe top folder (Vitest starts its workers with --inspect, from poolOptions.threads.execArgv, "
                        + "and this check lets through only options that cannot name code: it cannot place what they load)\n"));
        for (String bad : List.of("", "{\"key\":\"environment\",\"name\":\"repo\"}", "{\"key\":\"environment\",\"name\":\"repo\",\"file\":\"src/env.js\"}",
                "{\"key\":\"environment\",\"option\":\"--inspect\",\"name\":\"x\"}", "{\"name\":\"repo\",\"file\":null}", "\"x\"",
                "{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"@repo/s\",\"folder\":\"packages/s\"}", "{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"@repo/s\",\"folder\":null}")) {
            vitestSays(c -> bad.isEmpty() ? setup(c).replace(",\"late\":[]", "") : late.apply(c, bad));
            String no = line(ran(repo, r -> {}));
            check("vitest start: an account whose list of late names is missing or malformed is no account (" + bad + ")", no.startsWith("unknown")
                    && no.contains("gave no account of the files it reads: its account does not say what Vitest resolves only when it runs a test)"));
        }
        vitestSays(c -> setup(c));
        ran(repo, r -> write(r, "src/half.test.js", "/**\n * @vitest-environment repo\n * @jest-environment other-env\n * @vitest-environment-options {}\n */\n"
                + "import { test } from 'vitest';\ntest('halves', () => {});\n// @vitest-environment repo\n"));
        Start s = starts.isEmpty() ? null : starts.get(0);
        check("vitest start: the script gets every environment that a test file it runs names in a comment, read from git, each once",
                s != null && s.script().contains("const DOCBLOCKS = {\"src/half.test.js\":[\"repo\",\"other-env\"]};"));
        check("vitest start: names in comments are found as Vitest finds them, also the jest form, and each name once",
                VitestStart.docblocks("/* @vitest-environment a-b */ // @jest-environment c\n@vitest-environment-options {}\n@vitest-environment\ta-b @vitest-environment  e_f!")
                        .equals(List.of("a-b", "c", "e_f")) && VitestStart.docblocks(null).isEmpty());
        lateRuns();
    }

    // The start's plugin and its reading of the configuration, run in Node on stand-ins in place of Vitest's: the script up to where it starts Vitest.
    private static void startRuns() throws IOException {
        Path dir = Files.createTempDirectory("sdlc-plugin").toRealPath();
        try {
            if (Proc.WINDOWS || Proc.run(dir, "node", "--version").code() == 127) {
                System.out.println("(the start's plugin was not run in Node: node is not on the PATH, or this is Windows)");
                return;
            }
            Path work = dir.resolve("work"), copy = dir.resolve("copy"), own = dir.resolve("own"), list = own.resolve("loaded.txt");
            Files.createDirectories(own);
            for (String f : List.of("same.js", "added.js", "lib/my_node_modules/x.js", "node_modules/dep/x.js", "was-folder.js")) write(work, f, "// " + f + "\n");
            write(copy, "same.js", "// same.js\n");
            Files.createDirectories(copy.resolve("was-folder.js"));
            String script = VitestStart.script(list, work, copy, own.resolve("failed.txt"), own.resolve("start.json"), Map.of(), List.of());
            Files.writeString(own.resolve("plugin.mjs"), script.substring(0, script.indexOf("let ctx, report")) + """
                    const out = [];
                    const vite = { resolve: async (source) => ({ id: source }) };
                    const r = await plugin.resolveId.call(vite, '/@fs' + work + '/same.js?raw=1#top', undefined, {});
                    out.push('resolve=' + (r && r.id === copy + '/same.js?raw=1#top' ? 'copy' : JSON.stringify(r)));
                    const tryIt = (name, f) => { try { f(); out.push(name + '=ran'); } catch { out.push(name + '=refused'); } };
                    tryIt('fs', () => plugin.load('/@fs' + work + '/added.js'));
                    tryIt('query', () => plugin.load(work + '/added.js?import'));
                    tryIt('hash', () => plugin.transform('', work + '/added.js#x'));
                    tryIt('named', () => plugin.load(work + '/lib/my_node_modules/x.js'));
                    tryIt('dep', () => plugin.load(work + '/node_modules/dep/x.js'));
                    out.push('folder=' + await plugin.resolveId.call(vite, work + '/was-folder.js', undefined, {}).then(() => 'ran', () => 'refused'));
                    console.log(out.join(' '));
                    const config = { root: copy, setupFiles: ['/s'], globalSetup: ['/g'], snapshotSerializers: ['/ss'], runner: '/r', snapshotEnvironment: '/se', diff: '/d',
                      workspace: '/w', pool: '/p', environment: 'e', coverage: { customProviderModule: '/c' } };
                    console.log(JSON.stringify(of(config, undefined, undefined).named));
                    """);
            Proc p = Proc.runWithEnv(own, Map.of("NODE_OPTIONS", ""), null, 60, "node", own.resolve("plugin.mjs").toString());
            String[] lines = p.out().strip().split("\n");
            String said = lines[0], named = lines.length > 1 ? lines[1] : "", seen = Files.isRegularFile(list) ? Files.readString(list) : "";
            check("vitest start: the plugin reads a file Vite names /@fs/<path>?query#hash as its path: the copy's file where the copy holds it",
                    said.startsWith("resolve=copy ") && seen.contains("D " + Json.quote(copy.resolve("same.js").toString()) + "\n"));
            check("vitest start: and refuses one the copy lacks, named with /@fs/, with a query or with a hash", said.contains(" fs=refused query=refused hash=refused ")
                    && seen.split(java.util.regex.Pattern.quote("X " + Json.quote(work.resolve("added.js").toString()) + "\n"), -1).length == 4);
            check("vitest start: the plugin refuses a file of the working folder in a folder whose name only holds node_modules, and lets an installed one through",
                    said.contains(" named=refused dep=ran "));
            check("vitest start: the plugin answers a file of the working folder with the copy's only where the copy has a file there, not a folder",
                    said.endsWith(" folder=refused") && seen.contains("X " + Json.quote(work.resolve("was-folder.js").toString()) + "\n")
                    && !seen.contains("D " + Json.quote(copy.resolve("was-folder.js").toString())));
            for (String key : List.of("setupFiles", "globalSetup", "snapshotSerializers", "runner", "snapshotEnvironment", "diff", "workspace", "pool", "coverage.customProviderModule")) {
                check("vitest start: the account holds the configuration's " + key, named.contains(Json.quote(key) + ":"));
            }
            check("vitest start: the account leaves the environment to what Vitest resolves late", named.startsWith("{") && !named.contains("\"environment\""));
        } finally {
            delete(dir);
        }
    }

    // The start's own resolving of the late names, run in Node on stand-in projects in place of Vitest's: the script up to where it starts Vitest.
    private static void lateRuns() throws IOException {
        Path dir = Files.createTempDirectory("sdlc-late").toRealPath();
        try {
            if (Proc.WINDOWS || Proc.run(dir, "node", "--version").code() == 127) {
                System.out.println("(the start's late names were not resolved in Node: node is not on the PATH, or this is Windows)");
                return;
            }
            Path copy = dir.resolve("copy"), own = dir.resolve("own"), sub = copy.resolve("sub");
            for (Path p : List.of(own, copy.resolve("two"), copy.resolve("node_modules/pre-pkg"))) Files.createDirectories(p);
            for (String f : List.of("sub/env.js", "sub/env2.js", "sub/pool.js", "sub/pre.mjs", "sub/pre.cjs", "node_modules/pre-pkg/index.js")) write(copy, f, "// " + f + "\n");
            write(copy, "node_modules/pre-pkg/package.json", "{\"main\":\"index.js\"}\n");
            // A package of the repository whose exports differ by condition, linked from node_modules; the project's own package, named and by #.
            write(copy, "pkgs/dual/package.json", "{\"name\":\"@scope/dual\",\"exports\":{\"./sub\":{\"import\":\"./a.mjs\",\"require\":\"./a.cjs\",\"development\":\"./d.mjs\"}}}\n");
            for (String f : List.of("a.mjs", "a.cjs", "d.mjs")) write(copy, "pkgs/dual/" + f, "// " + f + "\n");
            Files.createDirectories(copy.resolve("node_modules/@scope"));
            Files.createSymbolicLink(copy.resolve("node_modules/@scope/dual"), Path.of("../../pkgs/dual"));
            write(copy, "sub/package.json", "{\"name\":\"self-pkg\",\"exports\":{\".\":\"./pre.mjs\",\"./c\":{\"import\":\"./pre.mjs\",\"require\":\"./pre.cjs\",\"types\":"
                    + "\"./none.d.ts\"}},\"imports\":{\"#pre\":\"./pre.mjs\",\"#t/*\":{\"node\":\"./t/*.mjs\",\"default\":null},\"#dep\":\"pre-pkg\",\"#none\":\"./none.mjs\"}}\n");
            write(copy, "sub/t/x.mjs", "// x\n");
            // A package of the repository, linked from node_modules, whose main lies outside its folder.
            write(copy, "pkgs/out/package.json", "{\"name\":\"out-pkg\",\"main\":\"../../sub/pre.cjs\"}\n");
            Files.createSymbolicLink(copy.resolve("node_modules/out-pkg"), Path.of("../pkgs/out"));
            String script = VitestStart.script(own.resolve("loaded.txt"), dir.resolve("work"), copy, own.resolve("failed.txt"), own.resolve("start.json"),
                    Map.of("src/a.test.js", List.of("far"), "sub/c.test.js", List.of("repo", "node")), List.of());
            Files.writeString(own.resolve("late.mjs"), script.substring(0, script.indexOf("let ctx, report")) + """
                    const { existsSync } = await import('node:fs');
                    const resolveId = async (id) => id === 'vitest-environment-repo' ? { id: join(copy, 'sub/env.js') } : isAbsolute(id) && existsSync(id) ? { id } : null;
                    const project = (root, config) => ({ config: { root, ...config }, vitenode: { resolveId } });
                    const one = project(join(copy, 'sub'), { environment: 'repo', environmentMatchGlobs: [['x', './env2.js'], ['y', 'jsdom']],
                      poolMatchGlobs: [['**', join(copy, 'sub/pool.js')], ['**', 'forks'], ['**', 'rel.js']],
                      poolOptions: { forks: { execArgv: ['--import', './pre.mjs', '--require=pre-pkg', '--import', '@scope/dual/sub', '--import=self-pkg', '-r', '#pre',
                        '--import=self-pkg/c', '-r', '#t/x', '--import', '#dep', '--import', '#none', '--import', '#missing', '--import', 'out-pkg',
                        '--require', 'missing-pkg', '--max-old-space-size=100', '--inspect', '-r'] } },
                      env: { NODE_OPTIONS: ' -r ./pre.cjs  --no-warnings' } });
                    const two = project(join(copy, 'two'), { env: { NODE_OPTIONS: '--no-warnings\t-r ./x.cjs' },
                      poolOptions: { threads: { execArgv: ['--experimental-loader=./pre.mjs'] }, vmForks: { execArgv: ['--require', './pre.cjs'] } } });
                    const ctx = { config: { root: copy, poolOptions: { vmThreads: { execArgv: ['--loader=./pre.mjs'] } }, env: { NODE_OPTIONS: '--no-warnings "-r ./pre.cjs"' } }, projects: [one, two] };
                    for (const p of ctx.projects) console.log(JSON.stringify(await late(p)).replaceAll(copy + '/', ''));
                    // NODE_OPTIONS that the configuration's own code set: the workers get {...process.env, ...ctx.config.env}.
                    const three = project(join(copy, 'three'), {});
                    delete ctx.config.env;
                    process.env.NODE_OPTIONS = '--import ./pre.mjs --no-warnings';
                    console.log(JSON.stringify(await late(three)).replaceAll(copy + '/', ''));
                    ctx.config.env = { NODE_OPTIONS: '--no-warnings' };
                    console.log(JSON.stringify(await late(three)).replaceAll(copy + '/', ''));
                    """);
            Proc p = Proc.runWithEnv(sub, Map.of("NODE_OPTIONS", ""), null, 60, "node", own.resolve("late.mjs").toString());
            String one = "[{\"key\":\"environment\",\"name\":\"repo\",\"file\":\"sub/env.js\"},{\"key\":\"environmentMatchGlobs\",\"name\":\"./env2.js\",\"file\":\"sub/env2.js\"},"
                    + "{\"key\":\"@vitest-environment in src/a.test.js\",\"name\":\"far\",\"file\":null},{\"key\":\"@vitest-environment in sub/c.test.js\",\"name\":\"repo\",\"file\":"
                    + "\"sub/env.js\"},{\"key\":\"poolMatchGlobs\",\"name\":\"sub/pool.js\",\"file\":\"sub/pool.js\"},{\"key\":\"poolMatchGlobs\",\"name\":\"rel.js\",\"file\":null},"
                    + "{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"./pre.mjs\",\"file\":\"sub/pre.mjs\"},{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"pre-pkg\","
                    + "\"folder\":\"node_modules/pre-pkg\"},{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"@scope/dual/sub\",\"folder\":\"pkgs/dual\"},"
                    + "{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"self-pkg\",\"file\":\"sub/pre.mjs\"},{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"#pre\",\"file\":"
                    + "\"sub/pre.mjs\"},{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"self-pkg/c\",\"file\":\"sub/pre.mjs\"},{\"key\":\"poolOptions.forks.execArgv\",\"name\":"
                    + "\"self-pkg/c\",\"file\":\"sub/pre.cjs\"},{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"#t/x\",\"file\":\"sub/t/x.mjs\"},{\"key\":"
                    + "\"poolOptions.forks.execArgv\",\"name\":\"#dep\",\"folder\":\"node_modules/pre-pkg\"},{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"#none\",\"file\":null},"
                    + "{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"#missing\",\"file\":null},{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"out-pkg\",\"folder\":"
                    + "\"pkgs/out\"},{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"out-pkg\",\"file\":\"sub/pre.cjs\"},"
                    + "{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"missing-pkg\",\"file\":null},{\"key\":\"poolOptions.forks.execArgv\",\"option\":\"--max-old-space-size=100\"},{\"key\":"
                    + "\"poolOptions.forks.execArgv\",\"option\":\"--inspect\"},{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"undefined\",\"file\":null},"
                    + "{\"key\":\"env.NODE_OPTIONS\",\"name\":\"./pre.cjs\",\"file\":\"sub/pre.cjs\"},{\"key\":\"env.NODE_OPTIONS\",\"option\":\"--no-warnings\"},"
                    + "{\"key\":\"poolOptions.vmThreads.execArgv\",\"name\":\"./pre.mjs\",\"file\":\"sub/pre.mjs\"},{\"key\":\"env.NODE_OPTIONS\",\"option\":\"--no-warnings \\\"-r ./pre.cjs\\\"\"}]";
            String two = "[{\"key\":\"@vitest-environment in src/a.test.js\",\"name\":\"far\",\"file\":null},{\"key\":\"poolOptions.threads.execArgv\",\"name\":\"./pre.mjs\","
                    + "\"file\":\"sub/pre.mjs\"},{\"key\":\"poolOptions.vmForks.execArgv\",\"name\":\"./pre.cjs\",\"file\":\"sub/pre.cjs\"},"
                    + "{\"key\":\"env.NODE_OPTIONS\",\"option\":\"--no-warnings\\t-r ./x.cjs\"},"
                    + "{\"key\":\"poolOptions.vmThreads.execArgv\",\"name\":\"./pre.mjs\",\"file\":\"sub/pre.mjs\"},{\"key\":\"env.NODE_OPTIONS\",\"option\":\"--no-warnings \\\"-r ./pre.cjs\\\"\"}]";
            String three = "[{\"key\":\"@vitest-environment in src/a.test.js\",\"name\":\"far\",\"file\":null},{\"key\":\"poolOptions.vmThreads.execArgv\",\"name\":"
                    + "\"./pre.mjs\",\"file\":\"sub/pre.mjs\"},{\"key\":\"process.env.NODE_OPTIONS\",\"name\":\"./pre.mjs\",\"file\":\"sub/pre.mjs\"},"
                    + "{\"key\":\"process.env.NODE_OPTIONS\",\"option\":\"--no-warnings\"}]";
            String threeTop = "[{\"key\":\"@vitest-environment in src/a.test.js\",\"name\":\"far\",\"file\":null},{\"key\":\"poolOptions.vmThreads.execArgv\",\"name\":"
                    + "\"./pre.mjs\",\"file\":\"sub/pre.mjs\"},{\"key\":\"env.NODE_OPTIONS\",\"option\":\"--no-warnings\"}]";
            String[] outs = p.out().strip().split("\n");
            check("vitest start: in Node the start resolves an environment as Vitest's worker does, skips the built-in ones, takes the environment a test file "
                    + "names where a project holds it (or in each project where none does), a pool path, both forms of a preload option, and the options of the "
                    + "top configuration; an option with a quote or a tab is one option", outs.length == 4 && (outs[0] + "\n" + outs[1]).equals(one + "\n" + two));
            check("vitest start: NODE_OPTIONS that the configuration's own code sets in process.env is read as the workers get it",
                    outs.length == 4 && outs[2].equals(three));
            check("vitest start: where the top configuration's env sets NODE_OPTIONS too, the workers get that one, and the start reads that one",
                    outs.length == 4 && outs[3].equals(threeTop));
            // Each name on its own, so that one taken out shows by its name.
            for (String key : List.of("environment", "environmentMatchGlobs", "@vitest-environment in sub/c.test.js", "poolMatchGlobs", "poolOptions.threads.execArgv",
                    "poolOptions.forks.execArgv", "poolOptions.vmThreads.execArgv", "poolOptions.vmForks.execArgv", "env.NODE_OPTIONS", "process.env.NODE_OPTIONS")) {
                check("vitest start: the start reports what Vitest resolves late by " + key, p.out().contains("{\"key\":" + Json.quote(key) + ",\"name\":"));
            }
            check("vitest start: a worker's preload named by a package of the repository counts its whole folder, whatever conditions Node resolves it with",
                    p.out().contains("{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"@scope/dual/sub\",\"folder\":\"pkgs/dual\"}"));
            check("vitest start: the project's own package is not counted whole: a preload by its name or by an entry of its imports is each file that the "
                    + "entry names under any condition, a * filled in", p.out().contains("\"name\":\"self-pkg\",\"file\":\"sub/pre.mjs\"}")
                    && p.out().contains("\"name\":\"#pre\",\"file\":\"sub/pre.mjs\"}") && p.out().contains("\"name\":\"self-pkg/c\",\"file\":\"sub/pre.mjs\"},{\"key\":"
                    + "\"poolOptions.forks.execArgv\",\"name\":\"self-pkg/c\",\"file\":\"sub/pre.cjs\"}") && p.out().contains("\"name\":\"#t/x\",\"file\":\"sub/t/x.mjs\"}")
                    && !p.out().contains("\"folder\":\"sub\""));
            check("vitest start: an entry of the project's imports that names a package is that package's folder; one that names no file, and a name that no "
                    + "entry holds, are unknown", p.out().contains("\"name\":\"#dep\",\"folder\":\"node_modules/pre-pkg\"}")
                    && p.out().contains("\"name\":\"#none\",\"file\":null}") && p.out().contains("\"name\":\"#missing\",\"file\":null}"));
            check("vitest start: a package that node_modules links counts its folder and each file that its main or exports name outside it",
                    p.out().contains("\"name\":\"out-pkg\",\"folder\":\"pkgs/out\"},{\"key\":\"poolOptions.forks.execArgv\",\"name\":\"out-pkg\",\"file\":\"sub/pre.cjs\"}"));
            check("vitest start: a package name that no folder of node_modules holds is unknown", p.out().contains("\"name\":\"missing-pkg\",\"file\":null}"));
            for (String flag : List.of("--import", "--require", "-r", "--loader", "--experimental-loader")) {
                check("vitest start: the start reads " + flag + " in a worker's options as a file it loads first", script.contains("'" + flag + "'")
                        && !p.out().contains("\"option\":\"" + flag));
            }
        } finally {
            delete(dir);
        }
    }

    // An account as the reporter writes it: one project, its root the copy; setupFiles and the other values as given.
    static String account(Path checkout, String configFile, List<String> setupFiles, List<String> deps, List<String> required, String more) {
        String config = "{\"configFile\":" + (configFile == null ? "null" : Json.quote(configFile)) + ",\"dependencies\":" + list(deps) + ",\"root\":" + Json.quote(checkout.toString())
                + ",\"named\":{\"setupFiles\":" + list(setupFiles) + ",\"globalSetup\":[]" + more + "},\"css\":null,\"late\":[],\"graph\":[],\"cache\":[],\"own\":false}";
        return "{\"version\":\"3.2.4\",\"top\":" + config + ",\"workspaceFile\":null,\"projects\":[" + config + "],\"required\":" + list(required) + ",\"tsconfig\":{}}";
    }

    static String setup(Path checkout, String... files) {
        List<String> abs = new ArrayList<>();
        for (String f : files) abs.add(f.startsWith("/") ? f : checkout.resolve(f).toString());
        return account(checkout, checkout.resolve("vitest.config.js").toString(), abs, List.of(checkout.resolve("vitest.config.js").toString()), List.of(), "");
    }

    static String list(List<String> items) {
        List<String> quoted = new ArrayList<>();
        for (String i : items) quoted.add(Json.quote(i));
        return "[" + String.join(",", quoted) + "]";
    }

    static String line(String verdict) {
        StringBuilder out = new StringBuilder();
        boolean in = false;
        for (String l : verdict.split("\n")) {
            if (l.contains(LINE)) {
                in = true;
                out.append(l.strip()).append('\n');
            } else if (in && l.startsWith("              ")) out.append(l.strip()).append('\n');
            else if (in) break;
        }
        return out.toString();
    }

    private static void raises(Path repo) throws IOException {
        vitestSays(c -> setup(c, "src/setup.js"));
        String v = ran(repo, r -> write(r, "src/setup.js", "vi.mock('./calc.js');\n"));
        check("vitest start: a changed file that Vitest says it loads with setupFiles makes obligation 2 violated, with what it read it as, and no test runs",
                line(v).equals("violated  " + LINE + FROM_BOTH + "\nsrc/setup.js (Vitest loads it with setupFiles, " + BY + ")\n")
                && v.contains("unknown   scenarios found, ran and passed   [from the change's own test run]\n              the build changed") && code == 1);
        Start s = starts.isEmpty() ? null : starts.get(0);
        check("vitest start: Vitest is started once, in the project, on a copy of the base that holds nothing of the change",
                starts.size() == 1 && s.pure() && s.project().isEmpty() && !s.checkout().startsWith(repo));
        check("vitest start: by a script of its own that reads the configuration as Vitest's CLI does and never starts a run, so no test and no global setup runs",
                s != null && s.args().size() == 1 && s.script().contains("api.createVitest('test', { watch: false, run: true, reporters: ['junit'] }, { plugins: [plugin] })")
                && !s.script().contains(".start(") && s.script().contains("env.VITEST = 'true'") && s.script().contains("env.NODE_ENV ??= 'test'")
                && s.script().contains("await ctx.initCoverageProvider()") && s.script().contains("exit(0)") && s.script().contains("configFileDependencies")
                && "1".equals(s.env().get("CI")));
        check("vitest start: the script calls nothing of Vitest that looks for test files or runs them, and a vitest/node without createVitest gives no account",
                s != null && s.script().contains("if (typeof api.createVitest !== 'function') failed('vitest/node has no createVitest');")
                && !java.util.regex.Pattern.compile("startVitest|\\.(start|init|standalone|collect|listFiles|globTestSpecifications|runFiles|rerunFiles|runTestSpecifications"
                        + "|rerunTestSpecifications|mergeReports|clean|cleanCoverage)\\(").matcher(s.script()).find());
        check("vitest start: its plugin goes first on the root server and refuses a file of the working folder in resolveId, load and transform",
                s != null && s.script().contains("enforce: 'pre'") && s.script().contains("this.resolve(source, importer, { ...options, skipSelf: true })")
                && s.script().contains("load(id) { gate(id); return null; }") && s.script().contains("transform(code, id) { gate(id); return null; }")
                && s.script().contains("append(to, 'X ' + quote(p) + '\\n');\n  throw new Error(") && s.script().contains("includes('node_modules')"));
        check("vitest start: where Vitest fails, the script writes the first line of its error where the check reads it, and what esbuild could not resolve",
                s != null && s.script().contains("write(failTo, String(why).split('\\n')[0]") && s.script().contains("e.errors[0]")
                && quoted(s.script(), "failTo") != null && s.script().contains("failed(firstLine(e))"));

        check("vitest start: a file the change deletes, which Vitest read before it, is violated",
                line(ran(repo, r -> {
                    vitestSays(c -> setup(c, "src/old-setup.js"));
                    Files.delete(r.resolve("src/old-setup.js"));
                })).contains("src/old-setup.js (Vitest loads it with setupFiles, " + BY + ")"));
        vitestSays(c -> account(c, c.resolve("vitest.config.js").toString(), List.of(), List.of(c.resolve("src/env.js").toString(), c.resolve("vitest.config.js").toString()),
                List.of(), ""));
        check("vitest start: a changed file that the configuration imports is violated",
                line(ran(repo, r -> write(r, "src/env.js", "export default { test: { setupFiles: ['./src/setup.js'] } };\n")))
                        .contains("src/env.js (Vitest's configuration imports it, " + BY + ")"));
        vitestSays(c -> account(c, c.resolve("vitest.config.js").toString(), List.of(), List.of(), List.of("/usr/lib/node_modules/x/index.js", c.resolve("src/env.js").toString()), ""));
        check("vitest start: a changed file that the configuration loads with require is violated, a module of an installed package is not counted",
                line(ran(repo, r -> write(r, "src/env.js", "module.exports = {};\n"))).equals("violated  " + LINE + FROM_BOTH + "\nsrc/env.js (Vitest's configuration loads it with require, "
                        + BY + ")\n"));
        vitestSays(c -> account(c, null, List.of(), List.of(), List.of(), ",\"pool\":\"forks\",\"runner\":" + Json.quote(c.resolve("src/setup.js").toString()))
                .replace("\"late\":[]", "\"late\":[{\"key\":\"environment\",\"name\":\"./src/env.js\",\"file\":" + Json.quote(c.resolve("src/env.js").toString()) + "}]"));
        String keys = line(ran(repo, r -> {
            write(r, "src/env.js", "export default {};\n// changed\n");
            write(r, "src/setup.js", "// changed\n");
        }));
        check("vitest start: an environment the start resolved is placed, a pool that is built in is no path, and runner is a path Vitest resolved",
                keys.contains("src/env.js (Vitest loads it with environment, " + BY + ")") && keys.contains("src/setup.js (Vitest loads it with runner, " + BY + ")")
                && !keys.contains("forks"));
        late(repo);
        vitestSays(c -> setup(c, repo.resolve("packages/s/index.js").toString()));
        check("vitest start: a path that leads into the working folder at a file git tracks (a package of the repository) is that file",
                line(ran(repo, r -> write(r, "packages/s/index.js", "vi.mock('../../src/calc.js');\n"))).contains("packages/s/index.js (Vitest loads it with setupFiles, " + BY + ")"));
        vitestSays(c -> setup(c, "src/setup.js"));
        String kept = ran(repo, r -> {});
        check("vitest start: where Vitest's account names no changed file, obligation 2 stays satisfied, the tests run, and the line says where its fact comes from",
                line(kept).equals("satisfied " + LINE + FROM_BOTH + "\n") && kept.contains("scenarios found, ran and passed: 0 of 1") && starts.size() == 1);
    }

    private static void doubts(Path repo) throws IOException {
        Map<String, Function<Path, String>> none = new java.util.LinkedHashMap<>();
        none.put("it writes no account", c -> null);
        none.put("its account cannot be read", c -> "{\"version\":");
        none.put("its account lacks a field the check reads (globalSetup)", c -> setup(c, "src/setup.js").replace(",\"globalSetup\":[]", ""));
        none.put("its account lacks the files Vitest loaded with require", c -> setup(c, "src/setup.js").replace(",\"required\":[]", ""));
        none.put("its account names no project", c -> setup(c, "src/setup.js").replaceFirst("\"projects\":\\[.*\\],\"required\"", "\"projects\":[],\"required\""));
        for (Map.Entry<String, Function<Path, String>> e : none.entrySet()) {
            vitestSays(e.getValue());
            String v = ran(repo, r -> {});
            check("vitest start: obligation 2 is unknown, and no test runs, where " + e.getKey(), line(v).startsWith("unknown   " + LINE + FROM_BOTH + "\nthe top folder (Vitest, started there "
                    + "on the code before the change, gave no account of the files it reads: ") && v.contains("the build may have changed, so no test result of this run can be relied on"));
        }
        VitestStart.starter = (checkout, project, hooks, args, env, timeout) -> null;
        check("vitest start: where Vitest is not installed, obligation 2 is unknown", line(ran(repo, r -> {})).contains("gave no account of the files it reads: vitest is not installed"));

        vitestSays(c -> account(c, c.resolveSibling("vitest.config.js").toString(), List.of(), List.of(), List.of(), ""));
        check("vitest start: a configuration that Vitest took outside the copy (in the temporary folder above it) is not believed: unknown",
                line(ran(repo, r -> {})).contains("took the configuration " + starts.get(0).checkout().resolveSibling("vitest.config.js")
                        + ", which is outside the copy of the repository it was started in: this check does not believe that account)"));
        vitestSays(c -> setup(c, "src/boot"));
        check("vitest start: a folder that Vitest names, where the change touches a file in it, is unknown",
                line(ran(repo, r -> write(r, "src/boot/main.js", "vi.mock('../calc.js');\n"))).startsWith("unknown")
                && line(ran(repo, r -> write(r, "src/boot/main.js", "x\n"))).contains("src/boot (Vitest loads it with setupFiles, " + BY + ", and it is a folder in which the change "
                        + "touches files: this check does not know which of them Vitest loads)"));
        check("vitest start: a folder with no changed file in it leaves obligation 2 as it was", line(ran(repo, r -> {})).startsWith("satisfied"));
        vitestSays(c -> setup(c, repo.resolve("local/setup.js").toString()));
        check("vitest start: a path into the working folder at a file git ignores is unknown",
                line(ran(repo, r -> {})).contains("local/setup.js (Vitest loads it with setupFiles, " + BY + ", from the working folder, where git does not track it)"));
        vitestSays(c -> setup(c, nowhere("setup.js")));
        check("vitest start: a path outside the repository and outside any node_modules folder is unknown",
                line(ran(repo, r -> {})).contains(nowhere("setup.js") + " (Vitest loads it with setupFiles, " + BY + ", and it is outside the repository and outside any node_modules"));
        vitestSays(c -> setup(c, nowhere("node_modules/pkg/setup.js")));
        check("vitest start: a path in an installed package is not counted", line(ran(repo, r -> {})).startsWith("satisfied"));
        vitestSays(c -> setup(c).replace("\"setupFiles\":[]", "\"setupFiles\":[\"./src/setup.js\"]"));
        check("vitest start: a value of setupFiles that Vitest did not resolve to a path is unknown",
                line(ran(repo, r -> {})).contains("./src/setup.js (Vitest names it with setupFiles and did not resolve it to a path: this check cannot place it)"));
    }

    // The hook in Node: what it refused and what it saw loaded, Vitest's own loader, and where the start is not safe to make.
    // The hook as Node runs it: a file of the working folder that the copy holds is answered with the copy's file, one the copy lacks is refused.
    private static void hookRuns() throws IOException {
        Path dir = Files.createTempDirectory("sdlc-hook").toRealPath();
        try {
            if (Proc.run(dir, "node", "--version").code() == 127) {
                System.out.println("(the check's hook was not run: node is not on the PATH)");
                return;
            }
            // Names that hold a quote, a newline, ${...} and (for the list, which is no module) a backslash: the hook holds its paths as JSON strings.
            // Node takes no module whose file URL holds an encoded backslash, so the folders of modules have none.
            String odd = Proc.WINDOWS ? " '${x}" : " \"q'${x}\n*";
            Path work = dir.resolve("work" + odd), copy = dir.resolve("copy" + odd), own = dir.resolve("own"), list = own.resolve("loaded" + odd + (Proc.WINDOWS ? "" : "\\b") + ".txt");
            Files.createDirectories(work.resolve("node_modules/dep"));
            Files.createDirectories(copy);
            Files.createDirectories(own);
            Files.writeString(work.resolve("same.mjs"), "export default 'work';\n");
            Files.writeString(copy.resolve("same.mjs"), "export default 'work';\n");
            Files.writeString(work.resolve("changed.mjs"), "export default 'change';\n");
            Files.writeString(copy.resolve("changed.mjs"), "export default 'base';\n");
            Files.writeString(work.resolve("added.mjs"), "export default 'added';\n");
            Files.writeString(work.resolve("node_modules/dep/index.mjs"), "export default 'dep';\n");
            // A folder of the repository whose name only holds node_modules, and a file of the working folder where the copy has a folder.
            Files.createDirectories(work.resolve("lib/my_node_modules"));
            Files.writeString(work.resolve("lib/my_node_modules/x.mjs"), "export default 'named';\n");
            Files.writeString(work.resolve("was-folder.mjs"), "export default 'file';\n");
            Files.createDirectories(copy.resolve("was-folder.mjs"));
            Files.writeString(own.resolve("hooks.mjs"), VitestStart.hooks(list, work, copy));
            Files.writeString(own.resolve("main.mjs"), "import { join } from 'node:path';\nimport { pathToFileURL } from 'node:url';\n"
                    + "const at = (f) => pathToFileURL(join(process.env.HOOK_WORK, f)).href;\n"
                    + "const got = [];\n"
                    + "for (const f of ['same.mjs', 'changed.mjs', 'added.mjs', 'node_modules/dep/index.mjs', 'lib/my_node_modules/x.mjs', 'was-folder.mjs']) {\n"
                    + "  try { got.push((await import(at(f))).default); } catch { got.push('refused'); }\n"
                    + "}\n"
                    + "console.log(got.join(' '));\n");
            Map<String, String> env = Map.of("HOOK_WORK", work.toString(), "NODE_OPTIONS", "");
            Proc p = Proc.runWithEnv(own, env, null, 60, "node", "--import", own.resolve("hooks.mjs").toUri().toString(), own.resolve("main.mjs").toString());
            String lines = Files.isRegularFile(list) ? Files.readString(list) : "";
            String[] got = p.out().strip().split(" ", -1);
            check("vitest start: Node's hook refuses a file of the working folder in a folder whose name only holds node_modules",
                    got.length == 6 && got[4].equals("refused") && lines.contains("X " + Json.quote(work.resolve("lib/my_node_modules/x.mjs").toString()) + "\n"));
            check("vitest start: Node's hook answers a file of the working folder with the copy's only where the copy has a file there, not a folder",
                    got.length == 6 && got[5].equals("refused") && lines.contains("X " + Json.quote(work.resolve("was-folder.mjs").toString()) + "\n")
                    && !lines.contains("D " + Json.quote(copy.resolve("was-folder.mjs").toString())));
            check("vitest start: Node's hook gives the copy's file for one of the working folder that the copy holds, also one of equal bytes, refuses one the "
                    + "copy lacks, and lets an installed package through", p.out().strip().startsWith("work base refused dep ")
                    && lines.contains("D " + Json.quote(copy.resolve("same.mjs").toString()) + "\n") && lines.contains("D " + Json.quote(copy.resolve("changed.mjs").toString()) + "\n")
                    && lines.contains("X " + Json.quote(work.resolve("added.mjs").toString()) + "\n") && !lines.contains("L " + Json.quote(work.resolve("same.mjs").toString()))
                    && !lines.contains("L " + Json.quote(work.resolve("changed.mjs").toString())));
        } finally {
            delete(dir);
        }
    }

    // The hook as Node runs it: nothing leaves the thread it stands in, but esbuild's service and tinypool's count of the CPUs.
    private static void hookRefuses() throws IOException {
        Path dir = Files.createTempDirectory("sdlc-hook").toRealPath();
        try {
            if (Proc.WINDOWS || Proc.run(dir, "node", "--version").code() == 127) {
                System.out.println("(the check's hook was not run on what it refuses: node is not on the PATH, or this is Windows)");
                return;
            }
            Path work = dir.resolve("work"), copy = dir.resolve("copy"), own = dir.resolve("own"), list = own.resolve("loaded.txt");
            Path service = dir.resolve("app/node_modules/@esbuild/linux-x64/bin/esbuild"), loose = dir.resolve("app/bin/esbuild");
            Path older = dir.resolve("app/node_modules/esbuild/bin/esbuild");
            for (Path p : List.of(work, copy, own, service.getParent(), loose.getParent(), older.getParent())) Files.createDirectories(p);
            for (Path p : List.of(service, loose, older)) {
                Files.writeString(p, "#!/bin/sh\necho ran\n");
                p.toFile().setExecutable(true);
            }
            Files.writeString(own.resolve("hooks.mjs"), VitestStart.hooks(list, work, copy));
            Files.writeString(own.resolve("main.mjs"), """
                    import cp, { spawn, spawnSync, execSync, execFileSync, exec, execFile, fork } from 'node:child_process';
                    import { Worker } from 'node:worker_threads';
                    import { register } from 'node:module';
                    import { promisify } from 'node:util';
                    import { open as namedOpen } from 'node:inspector';
                    const [service, loose, older] = process.argv.slice(2);
                    const out = [];
                    const tryIt = async (name, f) => {
                      try { const r = await f(); out.push(name + '=' + (r === undefined ? 'ran' : String(r).trim())); } catch (e) { out.push(name + '=' + (String(e && e.message).startsWith('sdlc check:') ? 'refused' : 'failed')); }
                    };
                    const ended = (c) => new Promise((ok, no) => { c.on('error', no); c.on('exit', () => ok()); });
                    await tryIt('spawn', () => ended(spawn(process.execPath, ['-e', '0'])));
                    await tryIt('exec', () => ended(exec('true')));
                    await tryIt('execFile', () => ended(execFile(process.execPath, ['-e', '0'])));
                    await tryIt('fork', () => ended(fork('-e')));
                    await tryIt('spawnSync', () => spawnSync(process.execPath, ['-e', '0']).status);
                    await tryIt('execFileSync', () => execFileSync(process.execPath, ['-e', '0']));
                    await tryIt('execSync', () => execSync('true'));
                    await tryIt('cpEcho', () => cp.execSync('echo x'));
                    await tryIt('binding', () => process.binding('spawn_sync'));
                    await tryIt('bindingFs', () => process.binding('fs').readFileUtf8);
                    await tryIt('execve', () => typeof process.execve === 'function' ? process.execve(process.execPath, [process.execPath, '-e', 'console.log("execve ran")']) : (() => { throw new Error('sdlc check: none'); })());
                    await tryIt('worker', () => ended(new Worker('0', { eval: true })));
                    await tryIt('register', () => register('data:text/javascript,export{}'));
                    await tryIt('inspectorOpen', async () => (await import('node:inspector')).open(0));
                    await tryIt('namedOpen', () => namedOpen(0));
                    await tryIt('session', async () => new (await import('node:inspector')).Session().connect());
                    await tryIt('mainThread', async () => new (await import('node:inspector')).Session().connectToMainThread());
                    await tryIt('promisesOpen', async () => (await import('node:inspector/promises')).open(0));
                    await tryIt('promisesSession', async () => new (await import('node:inspector/promises')).Session().connect());
                    await tryIt('cpus', () => execSync('cat /proc/cpuinfo | grep "core id" | sort | uniq | wc -l').length > 0);
                    await tryIt('service', () => execFileSync(service, ['--service=1']));
                    await tryIt('serviceSpawn', () => ended(spawn(service, ['--service=1', '--ping'])));
                    await tryIt('older', () => execFileSync(older, ['--service=1']));
                    await tryIt('noService', () => execFileSync(service, ['--version']));
                    await tryIt('loose', () => execFileSync(loose, ['--service=1']));
                    await tryIt('kept', () => [execSync.name, spawnSync.name, execFileSync.name, typeof exec[promisify.custom], typeof execFile[promisify.custom]].join(','));
                    console.log(out.join(' '));
                    """);
            // node:inspector/promises keeps its own open, taken when it loads: loaded before the hook, it must still be refused.
            Files.writeString(own.resolve("early.cjs"), "require('node:inspector/promises');\n");
            Map<String, String> env = Map.of("NODE_OPTIONS", "");
            Proc p = Proc.runWithEnv(own, env, null, 60, "node", "--require", own.resolve("early.cjs").toString(), "--import", own.resolve("hooks.mjs").toUri().toString(),
                    own.resolve("main.mjs").toString(), service.toString(), loose.toString(), older.toString());
            String lines = Files.isRegularFile(list) ? Files.readString(list) : "";
            String said = p.out().strip();
            check("vitest start: Node's hook refuses every way to start a process, a thread or a loader of its own, and writes each down first",
                    said.startsWith("spawn=refused exec=refused execFile=refused fork=refused spawnSync=refused execFileSync=refused execSync=refused cpEcho=refused "
                            + "binding=refused bindingFs=refused execve=refused worker=refused register=refused ")
                    && !said.contains("execve ran") && lines.contains("P " + Json.quote("a process (true)")) && lines.contains("P " + Json.quote("a process (echo x)"))
                    && lines.contains("P \"a thread (0)\"") && lines.contains("P \"a module loader of its own (data:text/javascript,export{})\"")
                    && lines.contains("B \"spawn_sync\"\n"));
            check("vitest start: Node's hook refuses process.binding for every name, so no binding of fs reads round its gate, and writes it down first",
                    said.contains(" bindingFs=refused ") && lines.contains("B \"fs\"\n"));
            check("vitest start: Node's hook refuses an inspector session and the inspector, which reach Node's internals round its gates, also by "
                    + "node:inspector/promises (loaded before the hook) and a named import, and writes each down first", said.contains(" inspectorOpen=refused namedOpen=refused session=refused "
                    + "mainThread=refused promisesOpen=refused promisesSession=refused ") && lines.contains("P \"an inspector session (Session.connect)\"\n")
                    && lines.contains("P \"an inspector session (Session.connectToMainThread)\"\n") && lines.contains("P \"the inspector (inspector.open)\"\n"));
            check("vitest start: it lets through tinypool's count of the CPUs and esbuild's service, installed and asked as a service, and nothing else of esbuild",
                    said.endsWith(" cpus=true service=ran serviceSpawn=ran older=ran noService=refused loose=refused kept=execSync,spawnSync,execFileSync,function,function"));
        } finally {
            delete(dir);
        }
    }

    // The hook as Node runs it on reads through fs: a file of the working folder that the copy holds is read from the copy, one it lacks is refused,
    // in every form; a file of node_modules, of the copy and a write are left alone.
    private static void hookReads() throws IOException {
        Path dir = Files.createTempDirectory("sdlc-hook").toRealPath();
        try {
            if (Proc.run(dir, "node", "--version").code() == 127) {
                System.out.println("(the check's hook was not run on reads: node is not on the PATH)");
                return;
            }
            Path work = dir.resolve("work"), copy = dir.resolve("copy"), own = dir.resolve("own"), list = own.resolve("loaded.txt");
            Files.createDirectories(work.resolve("node_modules/dep"));
            Files.createDirectories(copy);
            Files.createDirectories(own);
            Files.writeString(work.resolve("same.txt"), "work");
            Files.writeString(copy.resolve("same.txt"), "copy");
            Files.writeString(work.resolve("added.txt"), "added");
            Files.writeString(work.resolve("node_modules/dep/x.txt"), "dep");
            Files.createDirectories(copy.resolve("node_modules/dep"));
            Files.writeString(copy.resolve("data.json"), "data");
            Files.writeString(copy.resolve("data-buffer.json"), "buffer");
            Files.writeString(copy.resolve("data-url.json"), "url");
            Files.writeString(copy.resolve("node_modules/dep/y.txt"), "dep2");
            // Files that process.loadEnvFile reads in Node's own code.
            Files.writeString(work.resolve("same.env"), "SDLC_ENV_SAME=work\n");
            Files.writeString(copy.resolve("same.env"), "SDLC_ENV_SAME=copy\n");
            Files.writeString(work.resolve("added.env"), "SDLC_ENV_ADDED=added\n");
            Files.writeString(copy.resolve("data.env"), "SDLC_ENV_DATA=data\n");
            // Links in node_modules that lead into the working folder: the gate must read a path at its real path.
            if (!Proc.WINDOWS) for (String f : List.of("same.txt", "added.txt")) Files.createSymbolicLink(work.resolve("node_modules/link-" + f), Path.of("..", f));
            Files.writeString(own.resolve("hooks.mjs"), VitestStart.hooks(list, work, copy));
            Files.writeString(own.resolve("main.mjs"), """
                    import fs, { readFileSync } from 'node:fs';
                    import fsp from 'node:fs/promises';
                    import { join } from 'node:path';
                    import { pathToFileURL } from 'node:url';
                    const work = process.argv[2], copy = process.argv[3], out = [];
                    const at = (f) => join(work, f);
                    const tryIt = async (name, f) => {
                      try { out.push(name + '=' + String(await f())); } catch (e) { out.push(name + '=' + (String(e && e.message).startsWith('sdlc check:') ? 'refused' : 'failed ' + e.code)); }
                    };
                    const cb = (f) => new Promise((ok, no) => f((e, v) => (e ? no(e) : ok(v))));
                    const stream = (p) => new Promise((ok, no) => { let s = ''; fs.createReadStream(p).on('data', (d) => (s += d)).on('end', () => ok(s)).on('error', no); });
                    for (const f of ['same.txt', 'added.txt']) {
                      await tryIt('readFileSync', () => readFileSync(at(f), 'utf8'));
                      await tryIt('buffer', () => fs.readFileSync(Buffer.from(at(f)), 'utf8'));
                      await tryIt('url', () => fs.readFileSync(pathToFileURL(at(f)), 'utf8'));
                      await tryIt('readFile', () => cb((d) => fs.readFile(at(f), 'utf8', d)));
                      await tryIt('promises', () => fsp.readFile(at(f), 'utf8'));
                      await tryIt('openSync', () => { const fd = fs.openSync(at(f)); const b = Buffer.alloc(8); const n = fs.readSync(fd, b); fs.closeSync(fd); return b.toString('utf8', 0, n); });
                      await tryIt('open', () => cb((d) => fs.open(at(f), 'r', d)).then((fd) => { const b = Buffer.alloc(8); const n = fs.readSync(fd, b); fs.closeSync(fd); return b.toString('utf8', 0, n); }));
                      await tryIt('handle', async () => { const h = await fsp.open(at(f)); try { return await h.readFile('utf8'); } finally { await h.close(); } });
                      await tryIt('stream', () => stream(at(f)));
                      await tryIt('copyFileSync', () => { fs.copyFileSync(at(f), join(work, '..', 'own', 'c1')); return readFileSync(join(work, '..', 'own', 'c1'), 'utf8'); });
                      await tryIt('copyFile', () => fsp.copyFile(at(f), join(work, '..', 'own', 'c2')).then(() => readFileSync(join(work, '..', 'own', 'c2'), 'utf8')));
                      await tryIt('cpSync', () => { fs.cpSync(at(f), join(work, '..', 'own', 'c3')); return readFileSync(join(work, '..', 'own', 'c3'), 'utf8'); });
                      await tryIt('linkSync', () => { fs.rmSync(join(work, '..', 'own', 'l1'), { force: true }); fs.linkSync(at(f), join(work, '..', 'own', 'l1')); return readFileSync(join(work, '..', 'own', 'l1'), 'utf8'); });
                      await tryIt('blob', () => (fs.openAsBlob ? fs.openAsBlob(at(f)).then((b) => b.text()) : 'none'));
                      await tryIt('aplus', () => { const fd = fs.openSync(at(f), 'a+'); const b = Buffer.alloc(8); const n = fs.readSync(fd, b, 0, 8, 0); fs.closeSync(fd); return b.toString('utf8', 0, n); });
                      if (process.platform !== 'win32') await tryIt('nmLink', () => readFileSync(at('node_modules/link-' + f), 'utf8'));
                    }
                    await tryIt('installed', () => readFileSync(at('node_modules/dep/x.txt'), 'utf8'));
                    await tryIt('write', () => { fs.writeFileSync(at('written.txt'), 'w'); const fd = fs.openSync(at('written.txt'), 'a'); fs.closeSync(fd); return 'ok'; });
                    await tryIt('stat', () => fs.statSync(at('added.txt')).size);
                    await tryIt('renameSync', () => { fs.renameSync(at('added.txt'), join(work, '..', 'own', 'm1')); return 'moved'; });
                    await tryIt('rename', () => fsp.rename(at('added.txt'), join(work, '..', 'own', 'm2')).then(() => 'moved'));
                    await tryIt('copyRead', () => fsp.readFile(join(copy, 'data.json'), 'utf8'));
                    await tryIt('copyInstalled', () => readFileSync(join(copy, 'node_modules/dep/y.txt'), 'utf8'));
                    await tryIt('copyBuffer', () => readFileSync(Buffer.from(join(copy, 'data-buffer.json')), 'utf8'));
                    await tryIt('copyUrl', () => fsp.readFile(pathToFileURL(join(copy, 'data-url.json')), 'utf8'));
                    await tryIt('loadEnv', () => { process.loadEnvFile(at('same.env')); return process.env.SDLC_ENV_SAME; });
                    await tryIt('loadEnvAdded', () => { process.loadEnvFile(at('added.env')); return process.env.SDLC_ENV_ADDED; });
                    await tryIt('loadEnvCopy', () => { process.loadEnvFile(join(copy, 'data.env')); return process.env.SDLC_ENV_DATA; });
                    console.log(out.join(' '));
                    """);
            Map<String, String> env = Map.of("NODE_OPTIONS", "");
            Proc p = Proc.runWithEnv(own, env, null, 60, "node", "--import", own.resolve("hooks.mjs").toUri().toString(), own.resolve("main.mjs").toString(), work.toString(),
                    copy.toString());
            String lines = Files.isRegularFile(list) ? Files.readString(list) : "";
            String forms = "readFileSync buffer url readFile promises openSync open handle stream copyFileSync copyFile cpSync linkSync blob aplus" + (Proc.WINDOWS ? "" : " nmLink");
            StringBuilder want = new StringBuilder();
            for (String f : forms.split(" ")) want.append(f).append("=copy ");
            for (String f : forms.split(" ")) want.append(f).append("=refused ");
            want.append("installed=dep write=ok stat=5 renameSync=refused rename=refused copyRead=data copyInstalled=dep2 copyBuffer=buffer copyUrl=url loadEnv=copy loadEnvAdded=refused loadEnvCopy=data");
            check("vitest start: Node's hook answers a read through fs of a file of the working folder with the copy's file in every form, and refuses one the copy lacks",
                    p.out().strip().equals(want.toString()) && lines.contains("D " + Json.quote(copy.resolve("same.txt").toString()) + "\n")
                    && lines.contains("X " + Json.quote(work.resolve("added.txt").toString()) + "\n") && Files.readString(work.resolve("same.txt")).equals("work") && Files.isRegularFile(work.resolve("added.txt")));
            check("vitest start: Node's hook takes an open with a+ as a read: the copy's file, or refused", p.out().contains(" aplus=copy ") && p.out().contains(" aplus=refused "));
            if (!Proc.WINDOWS) check("vitest start: Node's hook reads a path at its real path: one through node_modules that leads into the working folder is the copy's "
                    + "file, or refused", p.out().contains(" nmLink=copy ") && p.out().contains(" nmLink=refused "));
            check("vitest start: Node's hook writes down each file of the copy that is read through fs, and none of node_modules",
                    lines.contains("F " + Json.quote(copy.resolve("data.json").toString()) + "\n") && !lines.contains("y.txt"));
            check("vitest start: so is one read by a path given as a Buffer or as a URL, also through fs.promises",
                    lines.contains("F " + Json.quote(copy.resolve("data-buffer.json").toString()) + "\n") && lines.contains("F " + Json.quote(copy.resolve("data-url.json").toString()) + "\n"));
            check("vitest start: Node's hook answers process.loadEnvFile, which reads in Node's own code, as a read through fs: the copy's file, refused, and a "
                    + "file of the copy written down", p.out().contains(" loadEnv=copy loadEnvAdded=refused loadEnvCopy=data")
                    && lines.contains("D " + Json.quote(copy.resolve("same.env").toString()) + "\n") && lines.contains("X " + Json.quote(work.resolve("added.env").toString()) + "\n")
                    && lines.contains("F " + Json.quote(copy.resolve("data.env").toString()) + "\n"));
        } finally {
            delete(dir);
        }
    }

    private static void hook(Path repo) throws IOException {
        vitestSays(c -> setup(c));
        ran(repo, r -> {});
        Start s = starts.isEmpty() ? null : starts.get(0);
        hookRuns();
        hookRefuses();
        hookReads();
        startRuns();
        check("vitest start: Node gets the check's hook, which uses module.registerHooks, writes its list where the check reads it and refuses the working folder",
                s != null && s.hooks().contains("nodeModule.registerHooks(") && !s.hooks().contains("nodeModule.register(") && s.hooks().contains("includes('node_modules')")
                && quoted(s.hooks(), "to") != null && repo.toString().equals(quoted(s.hooks(), "work")) && s.script().contains("fileToModulesMap")
                && s.script().contains("moduleCache"));
        String list = s == null ? null : quoted(s.hooks(), "to"), report = s == null ? null : quoted(s.script(), "reportTo");
        check("vitest start: esbuild's sync API runs its service with no thread of its own in the start (ESBUILD_WORKER_THREADS=0), as a process the hook lets "
                + "through by the binary's real path", s != null && "0".equals(s.env().get("ESBUILD_WORKER_THREADS")));
        String tmp = s == null ? null : s.env().get("TMPDIR");
        check("vitest start: Node runs with a temporary folder of its own (TMPDIR, TMP and TEMP), empty when it starts, apart from the start's own files, and "
                + "removed when it ends, so no cache an earlier run left in the temporary folder runs in the start", s != null && s.freshTmp() && tmp.equals(s.env().get("TMP"))
                && tmp.equals(s.env().get("TEMP")) && !Files.exists(Path.of(tmp)) && !Path.of(tmp).equals(Path.of(s.args().get(0)).getParent())
                && !Path.of(s.args().get(0)).startsWith(Path.of(tmp)));
        check("vitest start: no other variable of the start's environment holds a path, only the flags SDLC_VITEST_START=1 and ESBUILD_WORKER_THREADS=0; the hook and "
                + "the script hold their paths as JSON strings", s != null && tmp != null && s.env().equals(Map.of("CI", "1", "SDLC_VITEST_START", "1", "ESBUILD_WORKER_THREADS", "0",
                        "TMPDIR", tmp, "TMP", tmp, "TEMP", tmp))
                && !s.hooks().contains("SDLC_VITEST")
                && !s.script().contains("SDLC_VITEST") && list != null && list.endsWith("loaded.txt") && list.equals(quoted(s.script(), "to"))
                && report != null && report.endsWith("start.json") && Path.of(report).resolveSibling("loaded.txt").equals(Path.of(list))
                && s.hooks().contains("const to = " + Json.quote(list) + ", work = " + Json.quote(repo.toString()) + ", copy = " + Json.quote(s.checkout().toString()) + ";"));
        String pkg = repo.resolve("packages/s/index.js").toString();
        vitestSays(c -> null, c -> HEADER + "X " + Json.quote(pkg) + "\n");
        check("vitest start: a file of the working folder that the change touches, refused by the hook, makes obligation 2 violated",
                line(ran(repo, r -> write(r, "packages/s/index.js", "x\n"))).startsWith("violated  " + LINE + FROM_BOTH + "\npackages/s/index.js (Vitest, started on the code "
                        + "before the change, asked for this file, which the change touches: the check refused it, so it did not run)"));
        check("vitest start: one the change leaves alone is unknown",
                line(ran(repo, r -> {})).contains("packages/s/index.js (Vitest, started on the code before the change, asked for this file of the working folder: the check refused it"));
        vitestSays(c -> null, c -> HEADER + "X " + Json.quote(repo.resolve("local/setup.js").toString()) + "\n");
        check("vitest start: and one git does not track is unknown", line(ran(repo, r -> {})).contains("local/setup.js (Vitest, started on the code before the change, asked for this file "
                + "of the working folder, where git does not track it"));
        Map<String, Function<Path, String>> lists = new java.util.LinkedHashMap<>();
        lists.put("Node wrote no list", c -> null);
        lists.put("its list of the files Node loaded does not start", c -> "R " + Json.quote(c.resolve("vitest.config.js").toString()) + "\n");
        lists.put("a line of its list of the files Node loaded cannot be read", c -> HEADER + "L " + c.resolve("vitest.config.js") + "\n");
        for (Map.Entry<String, Function<Path, String>> e : lists.entrySet()) {
            vitestSays(c -> setup(c), e.getValue());
            check("vitest start: obligation 2 is unknown where " + e.getKey(), line(ran(repo, r -> {})).startsWith("unknown   " + LINE + FROM_BOTH + "\nthe top folder (Vitest, started "
                    + "there on the code before the change, gave no account of the files it reads: " + e.getKey()));
        }
        vitestSays(c -> setup(c), c -> HEADER + "L " + Json.quote(c.resolve("src/env.js").toString()) + "\nM \"Cannot find module 'x'\"\n");
        check("vitest start: a file of the copy that Node loaded, which the change touches, is violated; a module Node did not find on the way is no doubt where Vitest gave its account",
                line(ran(repo, r -> write(r, "src/env.js", "x\n"))).equals("violated  " + LINE + FROM_BOTH + "\nsrc/env.js (Node loaded it while Vitest started, " + BY + ")\n"));
        vitestSays(c -> null, c -> HEADER + "M " + Json.quote("Cannot find module '" + c.resolve("packages/s/dist/index.js") + "'. Please verify that the package.json has a valid "
                + "\"main\" entry") + "\n");
        check("vitest start: where Vitest gave no account, the line names the file of the copy that Node did not find",
                line(ran(repo, r -> {})).contains("it wrote no account (it ended before it wrote one); Node could not find packages/s/dist/index.js in the copy of the "
                        + "code before the change)"));
        vitestSays(c -> setup(c).replace("\"graph\":[]", "\"graph\":[" + Json.quote(pkg) + "]").replace("\"cache\":[]", "\"cache\":[\"node:fs\"," + Json.quote(c.resolve("src/env.js")
                .toString()) + "]"));
        String loader = line(ran(repo, r -> write(r, "packages/s/index.js", "x\n")));
        check("vitest start: a changed file that Vitest's own loader holds (its module graph, its runner's cache) is violated",
                loader.contains("packages/s/index.js (Vitest's own loader holds it, " + BY + ")") && !loader.contains("node:fs") && !loader.contains("src/env.js"));
        check("vitest start: a file of the working folder there, which the change leaves alone, is unknown", line(ran(repo, r -> {})).contains("packages/s/index.js (Vitest's own loader "
                + "holds it, " + BY + ", from the working folder and not from the copy of the code before the change"));
        vitestSays(c -> setup(c).replace(",\"graph\":[]", ""));
        check("vitest start: an account without the modules of Vitest's own loader is no account",
                line(ran(repo, r -> {})).contains("gave no account of the files it reads: its account lacks the modules Vitest's own loader holds)"));
        loaders(repo);

        nodeOptions(repo);
        vitestSays(c -> setup(c));
        VitestStart.workingFolder = () -> Path.of(System.getProperty("java.io.tmpdir"));
        String inside;
        try {
            inside = line(ran(repo, r -> {}));
        } finally {
            VitestStart.workingFolder = () -> Ctx.root;
        }
        check("vitest start: where the copy of the code before the change lies in the working folder, Vitest is not started and obligation 2 is unknown",
                inside.startsWith("unknown") && inside.contains(" (the copy of the code before the change lies in the repository's working folder") && starts.isEmpty());
        starts.clear();
        String linked = line(ran(repo, r -> Files.createSymbolicLink(r.resolve("src/link.js"), Path.of("calc.js"))));
        check("vitest start: where git already doubts obligation 2 for another reason than a Vitest value it cannot read, the tests do not run and Vitest is not started",
                linked.startsWith("unknown   " + LINE + "read from git]") && starts.isEmpty());
    }

    // Vitest's own loader: what the plugin of the root server saw, a project with a loader of its own, and the error that ended the start.
    private static void loaders(Path repo) throws IOException {
        String started = "the top folder (its configuration starts a process (node tools/gen.mjs) while Vitest starts, where the check cannot keep the change's files out: "
                + "the check refused it)\n";
        vitestSays(c -> null, c -> HEADER + "R " + Json.quote(c.resolve("vitest.config.js").toString()) + "\nP " + Json.quote("a process (node tools/gen.mjs)") + "\n",
                c -> "sdlc check: the start may not start a process (node tools/gen.mjs)");
        check("vitest start: a process that the configuration starts, refused by the hook, makes obligation 2 unknown, and says so before why Vitest gave no account",
                line(ran(repo, r -> {})).startsWith("unknown   " + LINE + FROM_BOTH + "\n" + started + "the top folder (Vitest, started there on the code before the change, gave no "
                        + "account of the files it reads: it failed: sdlc check: the start may not start a process"));
        vitestSays(c -> setup(c), c -> HEADER + "P " + Json.quote("a thread (file:///w/gen.mjs)") + "\nP " + Json.quote("a module loader of its own (\u001b[1mloader)") + "\n");
        check("vitest start: so does a thread or a loader of its own that the configuration catches the refusal of and goes on, with each named and no control character",
                line(ran(repo, r -> {})).equals("unknown   " + LINE + FROM_BOTH + "\nthe top folder (its configuration starts a thread (file:///w/gen.mjs) while Vitest starts, "
                        + "where the check cannot keep the change's files out: the check refused it)\nthe top folder (its configuration starts a module loader of its own "
                        + "(?[1mloader) while Vitest starts, where the check cannot keep the change's files out: the check refused it)\n"));
        vitestSays(c -> setup(c), c -> HEADER + "B " + Json.quote("fs") + "\n");
        check("vitest start: a binding of Node's own that the configuration asks for, refused by the hook, makes obligation 2 unknown",
                line(ran(repo, r -> {})).equals("unknown   " + LINE + FROM_BOTH + "\nthe top folder (its configuration asks for Node's internal binding fs (process.binding) "
                        + "while Vitest starts, which goes round the check's gates: the check refused it)\n"));
        vitestSays(c -> setup(c, "src/setup.js"), c -> HEADER + "P " + Json.quote("a process (node tools/gen.mjs)") + "\n");
        check("vitest start: a changed file that Vitest names stays violated beside a refused process", line(ran(repo, r -> write(r, "src/setup.js", "x\n")))
                .equals("violated  " + LINE + FROM_BOTH + "\nsrc/setup.js (Vitest loads it with setupFiles, " + BY + ")\n"));
        vitestSays(c -> setup(c), c -> HEADER + "V " + Json.quote(c.resolve("src/env.js").toString()) + "\nV " + Json.quote("/sdlc-nowhere/node_modules/p/index.ts") + "\n");
        check("vitest start: a changed file of the copy that Vitest's own loader read is violated; one of an installed package is not counted",
                line(ran(repo, r -> write(r, "src/env.js", "x\n"))).equals("violated  " + LINE + FROM_BOTH + "\nsrc/env.js (Vitest's own loader read it while Vitest started, " + BY
                        + ")\n"));
        vitestSays(c -> setup(c), c -> HEADER + "D " + Json.quote(c.resolve("packages/s/index.js").toString()) + "\n");
        check("vitest start: a file of the working folder that Vitest asked for, answered with the copy's file, is violated where the change touches it",
                line(ran(repo, r -> write(r, "packages/s/index.js", "x\n"))).equals("violated  " + LINE + FROM_BOTH + "\npackages/s/index.js (Vitest asked for it in the working "
                        + "folder while it started, and the check gave it the copy's file, " + BY + ")\n"));
        check("vitest start: and leaves obligation 2 as it was where the change leaves it alone", line(ran(repo, r -> {})).startsWith("satisfied"));
        vitestSays(c -> setup(c), c -> HEADER + "F " + Json.quote(c.resolve("src/env.js").toString()) + "\n");
        check("vitest start: a changed file of the copy that the configuration read through fs while Vitest started is violated",
                line(ran(repo, r -> write(r, "src/env.js", "x\n"))).equals("violated  " + LINE + FROM_BOTH + "\nsrc/env.js (the configuration read it while Vitest started, "
                        + BY + ")\n"));
        check("vitest start: and one the change leaves alone leaves obligation 2 as it was", line(ran(repo, r -> {})).startsWith("satisfied"));
        // A name Java cannot make a path of: under LANG=C one with é; here, in any locale, one with a NUL sign.
        vitestSays(c -> setup(c), c -> HEADER + "S \"ts\"\nF " + Json.quote(c.resolve("packages/caf\u0000/tsconfig.json").toString()) + "\nE \"ts\"\n");
        String unnamed = line(ran(repo, r -> {})), named = "unknown   " + LINE + FROM_BOTH + "\npackages/caf?/tsconfig.json (Vitest, started in the top folder on the code "
                + "before the change, reports this file, and the check cannot name it as a file in Java (";
        if (Proc.WINDOWS) System.out.println("(the self test of a name Java cannot make a path of did not check Java's own words for why: on Windows they are not "
                + "\"Nul character not allowed\")");
        check("vitest start: a file the start reports whose name Java cannot make a path of leaves obligation 2 unknown, naming it, and the check ends",
                Proc.WINDOWS ? unnamed.startsWith(named) && unnamed.endsWith(")\n") && unnamed.indexOf('\n', named.length()) == unnamed.length() - 1
                        : unnamed.equals(named + "Nul character not allowed))\n"));
        Start s = starts.isEmpty() ? null : starts.get(0);
        check("vitest start: the plugin and the hook answer a file of the working folder that the copy holds at the same place with the copy's file, and refuse "
                + "one the copy does not hold", s != null && quoted(s.script(), "copy") != null && s.checkout().equals(Path.of(quoted(s.script(), "copy")))
                && s.checkout().toString().equals(quoted(s.hooks(), "copy"))
                && s.script().contains("const there = copy + p.slice(work.length);") && s.script().contains("return { ...r, id: there + (rest ? rest[0] : '') };")
                && s.script().contains("if (there === undefined) {\n      gate(r.id);") && s.hooks().contains("const there = copy + p.slice(work.length);")
                && s.hooks().contains("return { ...r, url: toURL(there).href };") && s.hooks().contains("load(url, context, next) { seen('L', url);"));
        css(repo);
        String pkg = repo.resolve("packages/s/index.js").toString();
        vitestSays(c -> setup(c), c -> HEADER + "V " + Json.quote(pkg) + "\n");
        check("vitest start: a file of the working folder that Vitest's own loader read is unknown",
                line(ran(repo, r -> {})).contains("packages/s/index.js (Vitest's own loader read it while Vitest started, " + BY + ", from the working folder"));
        vitestSays(c -> setup(c).replace("\"own\":false}]", "\"own\":true}]"));
        check("vitest start: a project with a loader of its own that holds nothing leaves obligation 2 as it was", line(ran(repo, r -> {})).startsWith("satisfied"));
        vitestSays(c -> setup(c).replace("\"cache\":[],\"own\":false}]", "\"cache\":[" + Json.quote(c.resolve("src/env.js").toString()) + "],\"own\":true}]"));
        check("vitest start: a project with a loader of its own that holds a module, which the check's plugin does not see, is unknown",
                line(ran(repo, r -> {})).contains("gave no account of the files it reads: the project of " + starts.get(0).checkout() + " has a loader of its own that holds "
                        + "modules, which the check's plugin does not see)"));
        vitestSays(c -> setup(c).replace("\"graph\":[],\"cache\":[],\"own\":false}]", "\"graph\":[\"x\"],\"cache\":[],\"own\":true}]"));
        check("vitest start: so is one whose module graph holds a module",
                line(ran(repo, r -> {})).contains("has a loader of its own that holds modules, which the check's plugin does not see)"));
        vitestSays(c -> setup(c).replace(",\"own\":false}]", "}]"));
        check("vitest start: an account that does not say whether a project has a loader of its own is no account",
                line(ran(repo, r -> {})).contains("gave no account of the files it reads: its account does not say whether a project has a loader of its own)"));
        vitestSays(c -> null, c -> HEADER, c -> "Failed to resolve entry for package \"@repo/s\". The package may have incorrect main/module/exports specified in its "
                + "package.json: " + c.resolve("packages/s/package.json") + "\n    at the stack\u0007");
        check("vitest start: where Vitest failed, the line gives the first line of its error, with the copy's paths as the repository's",
                line(ran(repo, r -> {})).contains("gave no account of the files it reads: it failed: Failed to resolve entry for package \"@repo/s\". The package may have "
                        + "incorrect main/module/exports specified in its package.json: packages/s/package.json)"));
        vitestSays(c -> null, c -> HEADER, c -> "x".repeat(400) + "\u0007");
        check("vitest start: a long error is cut, and a control character in it is not printed",
                line(ran(repo, r -> {})).contains("it failed: " + "x".repeat(300) + "...)"));
        vitestSays(c -> null, c -> HEADER, c -> "\u0007 bell");
        check("vitest start: a control character in the error is shown as ?", line(ran(repo, r -> {})).contains("it failed: ? bell)"));
    }

    // What Vite loads only when it transforms CSS: the start has Vite load its PostCSS configuration for a stand-in, between S and E in the list.
    private static void css(Path repo) throws IOException {
        Step touch = r -> write(r, "src/env.js", "x\n");
        Function<Path, String> env = c -> Json.quote(c.resolve("src/env.js").toString());
        vitestSays(c -> setup(c), c -> HEADER + "S \"css\"\nL " + env.apply(c) + "\nE \"css\"\n");
        check("vitest start: a changed file that Node loaded while Vite loaded its PostCSS configuration for the stand-in is violated",
                line(ran(repo, touch)).equals("violated  " + LINE + FROM_BOTH + "\nsrc/env.js (Vite loads it with the PostCSS configuration, when it transforms CSS in "
                        + "the test runs, " + BY + ")\n"));
        vitestSays(c -> setup(c), c -> HEADER + "S \"css\"\nF " + env.apply(c) + "\nE \"css\"\n");
        check("vitest start: a changed file that a PostCSS plugin read through fs for the stand-in (a scan of the sources) leaves obligation 2 as it was",
                line(ran(repo, touch)).startsWith("satisfied"));
        vitestSays(c -> setup(c), c -> HEADER + "S \"css\"\nE \"css\"\nF " + env.apply(c) + "\n");
        check("vitest start: after the stand-in, a changed file read through fs counts again",
                line(ran(repo, touch)).contains("src/env.js (the configuration read it while Vitest started, " + BY + ")"));
        String tail = "\"late\":[],\"graph\":[],\"cache\":[],\"own\":false}]";
        vitestSays(c -> setup(c).replace("\"css\":null," + tail, "\"css\":" + Json.quote("Vite failed on a stand-in CSS file: Failed to load PostCSS config (searchPath: "
                + c + "): [Error] no \u0007") + "," + tail));
        check("vitest start: where Vite could not load its PostCSS configuration for the stand-in, obligation 2 is unknown, with the first line of why",
                line(ran(repo, r -> {})).equals("unknown   " + LINE + FROM_BOTH + "\nthe top folder (Vite loads its PostCSS configuration, and what that loads, only "
                        + "when it transforms CSS in the test runs, and the check could not have it load them while Vitest started: Vite failed on a stand-in CSS file: "
                        + "Failed to load PostCSS config (searchPath: the copy): [Error] no ?)\n"));
        for (String bad : List.of("", "1", "[]")) {
            vitestSays(c -> setup(c).replace("\"css\":null," + tail, (bad.isEmpty() ? "" : "\"css\":" + bad + ",") + tail));
            check("vitest start: an account that does not say whether Vite loaded its PostCSS configuration is no account (" + bad + ")",
                    line(ran(repo, r -> {})).contains("gave no account of the files it reads: its account does not say whether Vite loaded its PostCSS configuration)"));
        }
        Start s = starts.isEmpty() ? null : starts.get(0);
        check("vitest start: the script has Vite, as Vitest imports it, load the PostCSS configuration of each project",
                s != null && s.script().contains("viteAt = real(createRequire(vitestNode).resolve('vite'));") && s.script().contains("vite = await import(pathToFileURL(viteAt).href);")
                && s.script().contains("out.css = await cssOf(vite, p);"));
        cssRuns();
        tsconfig(repo);
    }

    // What Vite reads only when it transforms TypeScript: the start has Vite read the tsconfig.json of each folder that holds one, and what it extends.
    private static void tsconfig(Path repo) throws IOException {
        Step touch = r -> write(r, "src/env.js", "x\n");
        Function<Path, String> env = c -> Json.quote(c.resolve("src/env.js").toString());
        String late = "Vite reads it as the tsconfig.json of a folder or what that extends, when it transforms TypeScript in the test runs, " + BY;
        vitestSays(c -> setup(c), c -> HEADER + "S \"ts\"\nF " + env.apply(c) + "\nE \"ts\"\n");
        check("vitest start: a changed file that Vite read through fs for the stand-in TypeScript file (a tsconfig.json it extends) is violated",
                line(ran(repo, touch)).equals("violated  " + LINE + FROM_BOTH + "\nsrc/env.js (" + late + ")\n"));
        vitestSays(c -> setup(c), c -> HEADER + "S \"ts\"\nR " + env.apply(c) + "\nE \"ts\"\n");
        check("vitest start: and so is one that Node resolved for it (a package a tsconfig.json extends)", line(ran(repo, touch)).equals("violated  " + LINE + FROM_BOTH
                + "\nsrc/env.js (" + late + ")\n"));
        vitestSays(c -> setup(c), c -> HEADER + "S \"other\"\nE \"other\"\n");
        check("vitest start: a stand-in of a kind the check does not know makes the list no list",
                line(ran(repo, r -> {})).contains("gave no account of the files it reads: a line of its list of the files Node loaded cannot be read)"));
        vitestSays(c -> setup(c).replace("\"tsconfig\":{}", "\"tsconfig\":{" + Json.quote(c.toString()) + ":" + Json.quote("Vite 4.5.0 has no transformWithEsbuild") + ","
                + Json.quote(c.resolve("web").toString()) + ":" + Json.quote("Vite failed on a stand-in TypeScript file: failed to resolve \"extends\":\"@repo/ts\" in "
                + c.resolve("web/tsconfig.json")) + "," + Json.quote(c.resolve("src").toString()) + ":null}"));
        check("vitest start: where Vite could not read the tsconfig.json of a folder for the stand-in, obligation 2 is unknown, with the folder and why",
                line(ran(repo, r -> {})).equals("unknown   " + LINE + FROM_BOTH + "\nthe top folder (Vite reads the tsconfig.json of this folder, and what it extends, only "
                        + "when it transforms TypeScript in the test runs, and the check could not have it read them while Vitest started: Vite 4.5.0 has no "
                        + "transformWithEsbuild)\nweb (Vite reads the tsconfig.json of this folder, and what it extends, only when it transforms TypeScript in the test runs, "
                        + "and the check could not have it read them while Vitest started: Vite failed on a stand-in TypeScript file: failed to resolve \"extends\":"
                        + "\"@repo/ts\" in web/tsconfig.json)\n"));
        for (String bad : List.of("", "[]", "{\"x\":1}")) {
            vitestSays(c -> setup(c).replace(",\"tsconfig\":{}", bad.isEmpty() ? "" : ",\"tsconfig\":" + bad));
            check("vitest start: an account that does not say whether Vite read the tsconfig.json of each folder is no account (" + bad + ")",
                    line(ran(repo, r -> {})).contains("gave no account of the files it reads: its account does not say whether Vite read the tsconfig.json of each folder)"));
        }
        write(repo, "tsconfig.json", "{}\n");
        write(repo, "packages/s/tsconfig.json", "{}\n");
        write(repo, "packages/s/tsconfig.app.json", "{}\n");
        write(repo, "packages/t/node_modules/x/tsconfig.json", "{}\n");
        git(repo, "add", "-f", "packages/t/node_modules/x/tsconfig.json");
        commit(repo, "tsconfig files");
        try {
            vitestSays(c -> setup(c));
            ran(repo, r -> {});
            Start s = starts.isEmpty() ? null : starts.get(0);
            check("vitest start: the script gets each folder of the code before the change that holds a tsconfig.json that git tracks, outside node_modules",
                    s != null && s.script().contains("const TSCONFIGS = [\"\",\"packages/s\"];") && s.script().contains("report.tsconfig = await tsconfigOf(vite, ")
                    && s.script().contains("vite.transformWithEsbuild('', join(folder, 'sdlc-check-stand-in.ts'))"));
        } finally {
            git(repo, "rm", "-rqf", "tsconfig.json", "packages/s/tsconfig.json", "packages/s/tsconfig.app.json", "packages/t/node_modules");
            commit(repo, "no tsconfig files");
        }
        brokenChains(repo);
        tsRuns();
        brokenRuns();
        TsconfigProbeTests.run(repo);
    }

    // A tsconfig chain that is broken in the code before the change: the start gives only tsconfck's code and the file, and the folder is measured
    // before the tests run (TsconfigProbeTests); an account of it that the check cannot read is no account.
    private static void brokenChains(Path repo) throws IOException {
        Function<String, Function<Path, String>> says = b -> c -> setup(c).replace("\"tsconfig\":{}", "\"tsconfig\":{" + Json.quote(c.resolve("test/fx").toString()) + ":"
                + b.replace("@C@", Json.quote(c.toString()).substring(1, Json.quote(c.toString()).length() - 1)) + "}");
        String why = Json.quote("Vite failed on a stand-in TypeScript file: x");
        vitestSays(says.apply(why));
        check("vitest start: a failure of the chain that is not tsconfck's makes obligation 2 unknown, as before", line(ran(repo, r -> {})).equals("unknown   " + LINE + FROM_BOTH
                + "\ntest/fx (Vite reads the tsconfig.json of this folder, and what it extends, only when it transforms TypeScript in the test runs, and the check could not "
                + "have it read them while Vitest started: Vite failed on a stand-in TypeScript file: x)\n"));
        for (String odd : List.of("{\"code\":\"PARSE_FILE\"}", "{\"code\":\"PARSE_FILE\",\"file\":\"@C@/test/fx/tsconfig.json\",\"why\":\"{ secret\"}",
                "{\"code\":\"parse_file\",\"file\":\"@C@/test/fx/tsconfig.json\"}", "{\"code\":\"PARSE_FILE\",\"file\":\"test/fx/tsconfig.json\"}",
                "{\"code\":\"PARSE_FILE\",\"file\":1}", "[]")) {
            vitestSays(says.apply(odd));
            check("vitest start: an account whose failure of a chain is more or less than tsconfck's code and an absolute file is no account (" + odd + ")",
                    line(ran(repo, r -> {})).contains("gave no account of the files it reads: its account does not say whether Vite read the tsconfig.json of each folder)"));
        }
        vitestSays(c -> setup(c).replace("\"tsconfig\":{}", "\"tsconfig\":{},\"vite\":1"));
        check("vitest start: an account whose Vite is no path is no account",
                line(ran(repo, r -> {})).contains("gave no account of the files it reads: its account does not say whether Vite read the tsconfig.json of each folder)"));
        vitestSays(c -> setup(c).replace("\"tsconfig\":{}", "\"tsconfig\":{" + Json.quote(nowhere("fx")) + ":{\"code\":\"PARSE_FILE\",\"file\":"
                + Json.quote(nowhere("fx/tsconfig.json")) + "}}"));
        check("vitest start: a broken chain of a folder outside the copy makes obligation 2 unknown: the check cannot place it", line(ran(repo, r -> {})).equals("unknown   "
                + LINE + FROM_BOTH + "\n" + nowhere("fx") + " (Vite reads the tsconfig.json of this folder, and what it extends, only when it transforms TypeScript in the test runs, "
                + "and it lies outside the copy of the code before the change: this check cannot place it)\n"));
    }

    // The start's account of a broken chain, in Node, from errors shaped as tsconfck's: its code and the file, never its message, which can echo
    // what the file holds.
    private static void brokenRuns() throws IOException {
        Path dir = Files.createTempDirectory("sdlc-broken").toRealPath();
        try {
            if (Proc.WINDOWS || Proc.run(dir, "node", "--version").code() == 127) {
                System.out.println("(the start's account of a broken tsconfig chain was not made in Node: node is not on the PATH, or this is Windows)");
                return;
            }
            Path own = dir.resolve("own"), list = own.resolve("loaded.txt"), copy = dir.resolve("c");
            Files.createDirectories(own);
            Files.writeString(list, "");
            String script = VitestStart.script(list, dir.resolve("work"), copy, own.resolve("failed.txt"), own.resolve("start.json"), Map.of(),
                    List.of("json", "rel", "circ", "lower", "relative", "plain"));
            Files.writeString(own.resolve("broken.mjs"), script.substring(0, script.indexOf("let ctx, report")) + """
                    const fail = (code, message, tsconfigFile) => Object.assign(new Error(message), { code, tsconfigFile });
                    const C = @C@;
                    const errors = {
                      json: fail('PARSE_FILE', 'parsing ' + C + '/json/tsconfig.json failed: { "secret": 1', C + '/json/tsconfig.json'),
                      rel: fail('EXTENDS_RESOLVE', 'failed to resolve "extends":"./none.json" in ' + C + '/rel/tsconfig.json', C + '/rel/tsconfig.json'),
                      circ: fail('EXTENDS_CIRCULAR', 'Circular dependency in "extends"', C + '/circ/tsconfig.json'),
                      lower: fail('parse_file', 'x', C + '/lower/tsconfig.json'),
                      relative: fail('PARSE_FILE', 'y', 'relative/tsconfig.json'),
                      plain: new Error('not tsconfck\\'s'),
                    };
                    const vite = { version: '7.3.8', transformWithEsbuild: async (code, file) => {
                      const e = errors[file.slice(C.length + 1, file.lastIndexOf('/'))];
                      if (e) throw e;
                      return { code: '' };
                    } };
                    console.log(JSON.stringify(await tsconfigOf(vite, [])));
                    """.replace("@C@", Json.quote(copy.toString())));
            Proc p = Proc.runWithEnv(own, Map.of("NODE_OPTIONS", ""), null, 60, "node", own.resolve("broken.mjs").toString());
            Map<String, Object> said = Json.map(Json.parseStrict(p.out().strip()));
            String c = copy.toString(), why = "Vite failed on a stand-in TypeScript file: ";
            check("vitest start: in Node the start gives tsconfck's code and file for a chain that is broken, and nothing of its message",
                    said.get(c + "/json").equals(Map.of("code", "PARSE_FILE", "file", c + "/json/tsconfig.json")) && said.get(c + "/rel").equals(Map.of("code", "EXTENDS_RESOLVE",
                            "file", c + "/rel/tsconfig.json")) && said.get(c + "/circ").equals(Map.of("code", "EXTENDS_CIRCULAR", "file", c + "/circ/tsconfig.json"))
                    && !p.out().contains("secret"));
            check("vitest start: an error that is not tsconfck's, or whose code or file is not as tsconfck gives them, is its first line, as before",
                    said.get(c + "/lower").equals(why + "x") && said.get(c + "/relative").equals(why + "y") && said.get(c + "/plain").equals(why + "not tsconfck's"));
        } finally {
            delete(dir);
        }
    }

    // The start's stand-in TypeScript files, run in Node on stand-ins in place of Vite's: the script up to where it starts Vitest.
    private static void tsRuns() throws IOException {
        Path dir = Files.createTempDirectory("sdlc-ts").toRealPath();
        try {
            if (Proc.WINDOWS || Proc.run(dir, "node", "--version").code() == 127) {
                System.out.println("(the start's stand-in TypeScript files were not run in Node: node is not on the PATH, or this is Windows)");
                return;
            }
            Path own = dir.resolve("own"), list = own.resolve("loaded.txt"), copy = dir.resolve("c");
            UnaryOperator<String> at = s -> s.replace("/c/", copy + "/").replace("\"/c\"", "\"" + copy + "\"");
            Files.createDirectories(own);
            Files.writeString(list, "");
            String script = VitestStart.script(list, dir.resolve("work"), copy, own.resolve("failed.txt"), own.resolve("start.json"), Map.of(),
                    List.of("", "web", "bad"));
            Files.writeString(own.resolve("ts.mjs"), script.substring(0, script.indexOf("let ctx, report")) + at.apply("""
                    const calls = [];
                    const vite = { version: '7.3.8', transformWithEsbuild: async (code, file, ...rest) => {
                      append(to, 'F "' + file + '"\\n');
                      calls.push(JSON.stringify([code, file, rest.length]));
                      if (file.startsWith('/c/bad/')) throw new Error('failed to resolve "extends"\\n  at x');
                      return { code: '' };
                    } };
                    const configs = [{ configFile: '/c/tools/vitest.config.ts' }, { configFile: '/c/web/vite.config.ts' }, { configFile: undefined }, undefined];
                    console.log(calls.join('|') + ' ' + JSON.stringify(await tsconfigOf(vite, configs)) + ' ' + calls.join('|'));
                    console.log(JSON.stringify(await tsconfigOf({ version: '4.5.0' }, [])) + ' ' + JSON.stringify(await tsconfigOf('Vite cannot be loaded', [])));
                    """));
            Proc p = Proc.runWithEnv(own, Map.of("NODE_OPTIONS", ""), null, 60, "node", own.resolve("ts.mjs").toString());
            String lines = Files.readString(list), said = p.out().strip();
            check("vitest start: in Node the start calls Vite's transformWithEsbuild with nothing, on a stand-in in each folder that holds a tsconfig.json and in "
                    + "the folder of each configuration file, each folder once, between S and E in the list",
                    said.startsWith(at.apply("{\"/c\":null,\"/c/web\":null,\"/c/bad\":\"Vite failed on a stand-in TypeScript file: failed to resolve \\\"extends\\\"\",\"/c/tools\":null} "
                            + "[\"\",\"/c/sdlc-check-stand-in.ts\",0]|[\"\",\"/c/web/sdlc-check-stand-in.ts\",0]|[\"\",\"/c/bad/sdlc-check-stand-in.ts\",0]|"
                            + "[\"\",\"/c/tools/sdlc-check-stand-in.ts\",0]\n"))
                    && lines.equals(at.apply("S \"ts\"\nF \"/c/sdlc-check-stand-in.ts\"\nF \"/c/web/sdlc-check-stand-in.ts\"\nF \"/c/bad/sdlc-check-stand-in.ts\"\n"
                            + "F \"/c/tools/sdlc-check-stand-in.ts\"\nE \"ts\"\n")));
            check("vitest start: a Vite without transformWithEsbuild is named by its version for each folder, and one that could not be loaded says so",
                    said.endsWith(at.apply("\n{\"/c\":\"Vite 4.5.0 has no transformWithEsbuild\",\"/c/web\":\"Vite 4.5.0 has no transformWithEsbuild\",\"/c/bad\":\"Vite 4.5.0 has no "
                            + "transformWithEsbuild\"} {\"/c\":\"Vite cannot be loaded\",\"/c/web\":\"Vite cannot be loaded\",\"/c/bad\":\"Vite cannot be loaded\"}")));
        } finally {
            delete(dir);
        }
    }

    // The start's stand-in CSS file, run in Node on stand-ins in place of Vite's: the script up to where it starts Vitest.
    private static void cssRuns() throws IOException {
        Path dir = Files.createTempDirectory("sdlc-css").toRealPath();
        try {
            if (Proc.WINDOWS || Proc.run(dir, "node", "--version").code() == 127) {
                System.out.println("(the start's stand-in CSS file was not run in Node: node is not on the PATH, or this is Windows)");
                return;
            }
            Path own = dir.resolve("own"), list = own.resolve("loaded.txt");
            Files.createDirectories(own);
            Files.writeString(list, "");
            String script = VitestStart.script(list, dir.resolve("work"), dir.resolve("copy"), own.resolve("failed.txt"), own.resolve("start.json"), Map.of(), List.of());
            Files.writeString(own.resolve("css.mjs"), script.substring(0, script.indexOf("let ctx, report")) + """
                    const out = [], one = { root: '/r1' }, two = { root: '/r2' };
                    const vite = { version: '7.3.8', preprocessCSS: async (code, file, config) => {
                      append(to, 'L "' + file + '"\\n');
                      out.push(JSON.stringify([code, file, config.root]));
                      if (config === two) throw new Error('Failed to load PostCSS config: [Error] no\\n  at x');
                      return { code: '' };
                    } };
                    const project = (root, config) => ({ config: { root }, vite: { config } });
                    out.push(await cssOf(vite, project('/p1', one)), await cssOf(vite, project('/p2', one)), await cssOf(vite, project('/p3', two)));
                    out.push(await cssOf({ version: '4.5.0' }, project('/p4', one)), await cssOf('Vite cannot be loaded', project('/p5', one)));
                    out.push(await cssOf(vite, { config: { root: '/p6' }, get vite() { throw new Error('none'); } }));
                    console.log(out.join('|'));
                    """);
            Proc p = Proc.runWithEnv(own, Map.of("NODE_OPTIONS", ""), null, 60, "node", own.resolve("css.mjs").toString());
            String lines = Files.readString(list), said = p.out().strip();
            check("vitest start: in Node the start calls Vite's preprocessCSS with nothing, on a stand-in under the project's root that no file holds, with the "
                    + "project's configuration of Vite, once for each configuration, between S and E in the list",
                    said.startsWith("[\"\",\"/p1/sdlc-check-stand-in.css\",\"/r1\"]|[\"\",\"/p3/sdlc-check-stand-in.css\",\"/r2\"]|||Vite failed on a stand-in CSS file: ")
                    && lines.equals("S \"css\"\nL \"/p1/sdlc-check-stand-in.css\"\nE \"css\"\nS \"css\"\nL \"/p3/sdlc-check-stand-in.css\"\nE \"css\"\n"));
            check("vitest start: where Vite fails on the stand-in, the start says why in a line, and ends the stand-in in the list",
                    said.contains("|Vite failed on a stand-in CSS file: Failed to load PostCSS config: [Error] no|"));
            check("vitest start: a Vite without preprocessCSS is named by its version, and one that could not be loaded says so",
                    said.endsWith("|Vite 4.5.0 has no preprocessCSS|Vite cannot be loaded|the project has no configuration of Vite"));
        } finally {
            delete(dir);
        }
    }

    // NODE_OPTIONS: only options that cannot name code let Vitest start; a quote, a backslash or any other option keeps it from starting.
    private static void nodeOptions(Path repo) throws IOException {
        String quoted = "NODE_OPTIONS (it holds a quote or a backslash, and this check does not read quoted options" + NOT;
        String control = "NODE_OPTIONS (it holds a tab or another control character, which this check does not read" + NOT;
        Map<String, String> refused = new java.util.LinkedHashMap<>();
        refused.put("\"--require\" /r/tools/preload.cjs", quoted);
        refused.put("\"--require=/r/tools/preload.cjs\"", quoted);
        refused.put("'--require' /r/tools/preload.cjs", quoted);
        refused.put("--require /r/tools\\ x/preload.cjs", quoted);
        refused.put("--experimental_loader=/r/tools/preload.mjs", token("--experimental_loader=/r/tools/preload.mjs"));
        refused.put("--require /r/tools/preload.cjs", token("--require"));
        refused.put("--max-old-space-size=512 -r=/r/x.js", token("-r=/r/x.js"));
        refused.put("--conditions=development", token("--conditions=development"));
        refused.put("--max-old-space-size 2048", token("--max-old-space-size"));
        refused.put("--stack-trace-limit=1e3", token("--stack-trace-limit=1e3"));
        refused.put("--dns-result-order=other", token("--dns-result-order=other"));
        refused.put("--import=" + "x".repeat(200), token("--import=" + "x".repeat(51) + "..."));
        refused.put("--import=/r/a\u0007.mjs", control);
        refused.put("--enable-source-maps\t--require=/r/x.js", control);
        refused.put("--enable-source-maps\n--require=/r/x.js", control);
        refused.put("--enable-source-maps --require=/r/x.js", token("--enable-source-maps --require=/r/x.js"));
        for (Map.Entry<String, String> e : refused.entrySet()) {
            String shown = e.getKey().replaceAll("\\p{Cntrl}", "?");
            check("vitest start: NODE_OPTIONS " + shown.substring(0, Math.min(60, shown.length())) + " keeps Vitest from starting",
                    e.getValue().equals(VitestStart.nodeOptions(e.getKey())));
        }
        List<String> allowed = List.of("--max-old-space-size=4096", "--max-semi-space-size=64", "--stack-trace-limit=50", "--enable-source-maps", "--no-warnings",
                "--no-deprecation", "--trace-warnings", "--trace-deprecation", "--openssl-legacy-provider", "--experimental-vm-modules", "--dns-result-order=ipv4first",
                "--dns-result-order=ipv6first", "--dns-result-order=verbatim");
        for (String o : allowed) check("vitest start: NODE_OPTIONS " + o + " lets Vitest start", VitestStart.nodeOptions(o) == null);
        check("vitest start: NODE_OPTIONS with every option it lets through, and blank or unset, lets Vitest start",
                VitestStart.nodeOptions("  " + String.join("  ", allowed) + " ") == null && VitestStart.nodeOptions(" ") == null && VitestStart.nodeOptions(null) == null);
        check("vitest start: an option it lets through may be spelled with _ as Node reads it",
                VitestStart.nodeOptions("--max_old_space_size=2048 --enable_source_maps --dns_result_order=verbatim") == null);

        vitestSays(c -> setup(c));
        VitestStart.inherited = Map.of("NODE_OPTIONS", "\"--require\" " + repo.resolve("src/calc.js"))::get;
        String preload = line(ran(repo, r -> {}));
        VitestStart.inherited = Map.of("NODE_OPTIONS", "--max-old-space-size=2048 --enable-source-maps")::get;
        String plain = line(ran(repo, r -> {}));
        VitestStart.inherited = name -> null;
        check("vitest start: where NODE_OPTIONS holds what the check does not let through, Vitest is not started and obligation 2 is unknown; harmless options start it",
                preload.startsWith("unknown") && preload.contains(quoted) && plain.startsWith("satisfied") && starts.size() == 1);
    }

    private static String token(String shown) {
        return "NODE_OPTIONS (it holds " + shown + ", and this check lets through only options that cannot name code" + NOT;
    }

    private static final String NOT = ": Vitest was not started on the code before the change; to have it started, run the check with NODE_OPTIONS unset or holding only "
            + "options that cannot name code, such as --max-old-space-size=4096)";

    // Every part of the account is read: each project's start, the workspace file, the configuration file, the projects of the account, a path
    // through a link, and its size.
    private static void wholeAccount(Path repo) throws IOException {
        Files.createDirectories(repo.resolve("node_modules"));
        Files.createSymbolicLink(repo.resolve("node_modules/s"), repo.resolve("packages/s"));
        try {
            vitestSays(c -> setup(c, repo.resolve("node_modules/s/index.js").toString()));
            check("vitest start: a path through a link of node_modules is read at its real path, a changed file of the repository",
                    line(ran(repo, r -> write(r, "packages/s/index.js", "x\n"))).contains("packages/s/index.js (Vitest loads it with setupFiles, " + BY + ")"));
        } finally {
            delete(repo.resolve("node_modules"));
        }
        vitestSays(c -> setup(c).replace("\"workspaceFile\":null", "\"workspaceFile\":" + Json.quote(c.resolve("src/env.js").toString())));
        check("vitest start: a changed workspace file is violated", line(ran(repo, r -> write(r, "src/env.js", "x\n"))).contains("src/env.js (Vitest takes it as its workspace file"));
        vitestSays(c -> account(c, c.resolve("src/env.js").toString(), List.of(), List.of(), List.of(), ""));
        check("vitest start: a changed file that Vitest took as its configuration file is violated",
                line(ran(repo, r -> write(r, "src/env.js", "x\n"))).contains("src/env.js (Vitest takes it as its configuration file"));
        vitestSays(c -> {
            String top = account(c, null, List.of(), List.of(), List.of(), ""), project = setup(c, "src/setup.js");
            return top.substring(0, top.indexOf(",\"projects\":")) + project.substring(project.indexOf(",\"projects\":"));
        });
        check("vitest start: a changed setup file that only a project of the account names is violated",
                line(ran(repo, r -> write(r, "src/setup.js", "x\n"))).contains("src/setup.js (Vitest loads it with setupFiles"));
        vitestSays(c -> setup(c).replace("{\"version\":\"3.2.4\"", "{\"pad\":\"" + "x".repeat(11 << 20) + "\",\"version\":\"3.2.4\""));
        check("vitest start: an account larger than 10 MB is not read: unknown", line(ran(repo, r -> {})).contains("its account is larger than 10 MB"));

        write(repo, "web/package.json", "{\"type\":\"module\",\"devDependencies\":{\"vitest\":\"3.2.4\"}}\n");
        write(repo, "web/src/setup.js", "// set up\n");
        commit(repo, "a second project");
        try {
            vitestSays(c -> setup(c, starts.get(starts.size() - 1).project().equals("web") ? "web/src/setup.js" : "src/setup.js"));
            String two = line(ran(repo, r -> {
                write(r, "web/src/a.test.js", "import { test } from 'vitest';\ntest('a', () => {});\n");
                write(r, "web/src/setup.js", "x\n");
            }));
            check("vitest start: Vitest is started in each project the check runs tests in, and what the second names counts",
                    starts.size() == 2 && starts.get(0).project().isEmpty() && starts.get(1).project().equals("web") && two.contains("web/src/setup.js (Vitest loads it with setupFiles"));
        } finally {
            git(repo, "rm", "-rqf", "web");
            commit(repo, "one project again");
        }
    }

    // The start's own node_modules: a package of the repository is taken from the copy, an installed one from the working folder, and the folders
    // are gone again before the tests run in the copy.
    private static void view(Path repo) throws IOException {
        Path nm = repo.resolve("node_modules");
        write(repo, "node_modules/vitest/vitest.mjs", "// does nothing\n");
        write(repo, "node_modules/.bin/vitest", "");
        write(repo, "node_modules/.cache/x", "");
        Files.createDirectories(nm.resolve("@repo"));
        Files.createSymbolicLink(nm.resolve("@repo/s"), repo.resolve("packages/s"));
        Files.createDirectories(repo.resolve("packages/s/node_modules/@repo"));
        Files.createSymbolicLink(repo.resolve("packages/s/node_modules/@repo/t"), repo.resolve("packages/t"));
        List<String> layouts = new ArrayList<>(), later = new ArrayList<>();
        Path[] copy = new Path[1];
        try {
            vitestSays(c -> {
                copy[0] = c;
                layouts.add(layout(c, repo));
                try {
                    write(c, "node_modules/.vite-temp/vitest.config.js.mjs", "// Vite's bundle of the configuration\n");
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                return setup(c);
            });
            Proc.watch(cmd -> {
                if (copy[0] != null && cmd.size() > 1 && cmd.get(1).startsWith(copy[0].toString()) && cmd.contains("--reporter=junit")) {
                    later.add(Files.isSymbolicLink(copy[0].resolve("node_modules")) + " " + Files.exists(copy[0].resolve("packages/s/node_modules"),
                            java.nio.file.LinkOption.NOFOLLOW_LINKS));
                }
            });
            String v = ran(repo, r -> write(r, "src/keep.test.js", "import { test } from 'vitest';\ntest('keeps', () => {});\n// changed\n"));
            Proc.watch(null);
            check("vitest start: Vitest starts with node_modules of its own in the copy: a package of the repository from the copy (in a package's own node_modules "
                    + "too), an installed package from the working folder, no folder of the working folder's whose name starts with a dot but .bin",
                    layouts.equals(List.of("own folder; @repo/s from the copy; vitest from the working folder; .bin; nested own folder; @repo/t from the copy")) && line(v).startsWith("satisfied"));
            check("vitest start: what Vite writes into node_modules in the start stays in the copy", !Files.exists(nm.resolve(".vite-temp")));
            check("vitest start: before the tests run in the copy, its own node_modules are gone, so the tests link the working folder's as before",
                    !later.isEmpty() && later.stream().allMatch("true false"::equals));
            vitestSays(c -> null, c -> HEADER + "M " + Json.quote("Cannot find module '" + c.resolve("node_modules/@repo/s/dist/index.js") + "'") + "\n");
            check("vitest start: a package of the repository whose entry the commit does not hold is unknown, and the line names the file",
                    line(ran(repo, r -> {})).contains("Node could not find packages/s/dist/index.js in the copy of the code before the change"));
            vitestSays(c -> setup(c));
            VitestStart.maxViews = 1;
            String many = line(ran(repo, r -> {}));
            VitestStart.maxViews = 1000;
            check("vitest start: where the copy would need more folders of node_modules than the check builds, Vitest is not started and obligation 2 is unknown",
                    many.contains("the top folder (Vitest was not started there on the code before the change: it needs more than 1 folders of node_modules)") && starts.isEmpty());
            sameNodeModules(repo, nm);
        } finally {
            Proc.watch(null);
            VitestStart.maxViews = 1000;
            delete(nm);
            delete(repo.resolve("packages/s/node_modules"));
        }
    }

    // The measure of the start's node_modules is what the check's own test runs are given: the folders that get node_modules in the start are the
    // folders whose node_modules the test runs link, no more, even where a folder below holds a tsconfig.json and node_modules of its own (an app of a
    // workspace with an install of its own). A package of the repository's own node_modules (packages/s) is reached through the link to it, in the
    // start as in the test runs.
    private static void sameNodeModules(Path repo, Path nm) throws IOException {
        write(repo, "apps/web/tsconfig.json", "{ \"extends\": \"@repo/cfg/base.json\" }\n");
        write(repo, "packages/cfg/base.json", "{}\n");
        write(repo, "site/readme.md", "# site\n");
        commit(repo, "an app whose tsconfig.json extends a package of its own node_modules");
        Path web = repo.resolve("apps/web/node_modules"), site = repo.resolve("site/node_modules");
        Files.createDirectories(web.resolve("@repo"));
        Files.createSymbolicLink(web.resolve("@repo/cfg"), repo.resolve("packages/cfg"));
        Files.createDirectories(site);
        Files.createSymbolicLink(site.resolve("x"), nm.resolve("vitest"));
        List<List<String>> start = new ArrayList<>(), runs = new ArrayList<>();
        Path[] copy = new Path[1];
        try {
            vitestSays(c -> {
                copy[0] = c;
                start.add(nodeModulesIn(c).stream().filter(d -> !d.equals("packages/s")).toList());
                return setup(c);
            });
            Proc.watch(cmd -> {
                if (copy[0] != null && cmd.size() > 1 && cmd.get(1).startsWith(copy[0].toString()) && cmd.contains("--reporter=junit")) runs.add(nodeModulesIn(copy[0]));
            });
            String v = line(ran(repo, r -> write(r, "src/keep.test.js", "import { test } from 'vitest';\ntest('keeps', () => {});\n// changed\n")));
            Proc.watch(null);
            check("vitest start: the folders that get node_modules in the start are the folders whose node_modules the check's test runs link, no more",
                    start.equals(List.of(List.of(""))) && !runs.isEmpty() && runs.stream().allMatch(start.get(0)::equals) && v.startsWith("satisfied"),
                    "the start " + start + ", the test runs " + runs);
        } finally {
            Proc.watch(null);
            delete(web);
            delete(site);
            git(repo, "rm", "-rqf", "apps", "packages/cfg", "site");
            commit(repo, "no app");
        }
    }

    // The folders of a copy that hold node_modules (a folder of its own or a link), not looking inside node_modules or .git.
    private static List<String> nodeModulesIn(Path c) {
        List<String> out = new ArrayList<>();
        try {
            Files.walkFileTree(c, new java.nio.file.SimpleFileVisitor<>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(Path d, java.nio.file.attribute.BasicFileAttributes a) {
                    String name = String.valueOf(d.getFileName());
                    if (name.equals(".git")) return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                    if (!name.equals("node_modules")) return java.nio.file.FileVisitResult.CONTINUE;
                    out.add(c.relativize(d.getParent()).toString().replace('\\', '/'));
                    return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes a) {
                    if (String.valueOf(f.getFileName()).equals("node_modules")) out.add(c.relativize(f.getParent()).toString().replace('\\', '/'));
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            out.add(e.toString());
        }
        out.sort(null);
        return out;
    }

    private static String layout(Path c, Path repo) {
        List<String> out = new ArrayList<>();
        try {
            Path nm = c.resolve("node_modules"), inner = c.resolve("packages/s/node_modules");
            if (Files.isDirectory(nm, java.nio.file.LinkOption.NOFOLLOW_LINKS)) out.add("own folder");
            if (Files.readSymbolicLink(nm.resolve("@repo/s")).equals(c.resolve("packages/s"))) out.add("@repo/s from the copy");
            if (Files.readSymbolicLink(nm.resolve("vitest")).equals(repo.resolve("node_modules/vitest"))) out.add("vitest from the working folder");
            if (Files.exists(nm.resolve(".bin")) && !Files.exists(nm.resolve(".cache"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) out.add(".bin");
            if (Files.isDirectory(inner, java.nio.file.LinkOption.NOFOLLOW_LINKS)) out.add("nested own folder");
            if (Files.readSymbolicLink(inner.resolve("@repo/t")).equals(c.resolve("packages/t"))) out.add("@repo/t from the copy");
        } catch (IOException e) {
            out.add(e.toString());
        }
        return String.join("; ", out);
    }

    // The start never lowers obligation 2, and a value the text reading cannot read still lets the tests run where Vitest names no changed file.
    private static void onlyRaises(Path repo) throws IOException {
        vitestSays(c -> setup(c));
        String unread = ran(repo, r -> write(r, "vitest.config.js", "const s = ['./src/setup.js'];\nexport default { test: { setupFiles: s } };\n"));
        check("vitest start: a changed build file is violated by git, and Vitest is not started", line(unread).startsWith("violated  " + LINE + "read from git]") && starts.isEmpty());
        write(repo, "vitest.config.js", "const s = ['./src/setup.js'];\nexport default { test: { setupFiles: s } };\n");
        commit(repo, "a value the text reading cannot read");
        String gate = ran(repo, r -> {});
        check("vitest start: an unknown of the text reading stays unknown where Vitest names no changed file, and the tests still run on it (the gate)",
                line(gate).startsWith("unknown   " + LINE + FROM_BOTH + "\nvitest.config.js (this check cannot read its setupFiles") && starts.size() == 1
                && gate.contains("this result rests on a Vitest configuration that this check cannot read") && gate.contains("scenarios found, ran and passed: 0 of 1"));
        vitestSays(c -> setup(c, "src/boot"));
        String both = ran(repo, r -> write(r, "src/boot/main.js", "x\n"));
        check("vitest start: a doubt of the start beside one of the text reading keeps both, and stops the tests",
                line(both).contains("vitest.config.js (this check cannot read its setupFiles") && line(both).contains("src/boot (Vitest loads it with setupFiles")
                && both.contains("the build may have changed") && !both.contains("this result rests on"));
        vitestSays(c -> setup(c, "src/setup.js"));
        check("vitest start: and a changed file Vitest names makes it violated", line(ran(repo, r -> write(r, "src/setup.js", "x\n"))).startsWith("violated  " + LINE + FROM_BOTH
                + "\nsrc/setup.js (Vitest loads it with setupFiles"));
        write(repo, "vitest.config.js", "export default { test: {} };\n");
        commit(repo, "a configuration the text reading reads");
    }

    // Where the check runs no test with Vitest, it starts no Vitest.
    private static void notStarted(Path repo) throws IOException {
        vitestSays(c -> setup(c, "src/setup.js"));
        String quiet = verdict(repo, Map.of("mandate", "m", "no-run", "true"), r -> write(r, "src/setup.js", "x\n"));
        check("vitest start: asked to run no test, the check starts no Vitest, and the line is read from git", starts.isEmpty() && line(quiet).startsWith("satisfied " + LINE + "read from git]"));
        write(repo, "docs/mandates/j.json", "{\"mandate\":\"v0\",\"id\":\"j\",\"intent\":\"Change one thing\",\"scope\":{\"paths\":[\"**\"]},\"oracle\":{\"scenarios\":[\"src/notes.txt\"]}}\n");
        commit(repo, "a mandate with no Vitest test");
        starts.clear();
        String plain = verdict(repo, Map.of("mandate", "j", "runs", "1"), r -> {
            Files.delete(r.resolve("src/half.test.js"));
            write(r, "src/setup.js", "x\n");
        });
        check("vitest start: where no test of the change or of the mandate is a Vitest test, no Vitest is started", starts.isEmpty() && line(plain).startsWith("satisfied " + LINE + "read from git]"));
    }

    // With the starter that starts node: a run starts Vitest, and neither --no-run nor the pull-request report does.
    private static void noProcess(Path repo) throws IOException {
        VitestStart.starter = defaultStarter;
        write(repo, "node_modules/vitest/vitest.mjs", "// a stand-in that writes no account\n");
        List<List<String>> started = new ArrayList<>();
        Proc.watch(cmd -> {
            synchronized (started) {
                started.add(cmd);
            }
        });
        try {
            String v = ran(repo, r -> {});
            boolean vitest = started.stream().anyMatch(c -> c.size() == 4 && c.get(0).equals("node") && c.get(1).equals("--import") && c.get(3).endsWith("start.mjs"));
            check("vitest start: in a run, the check starts Vitest (the control of the two below)", vitest && line(v).startsWith("unknown"));
            started.clear();
            verdict(repo, Map.of("mandate", "m", "no-run", "true"), r -> write(r, "src/setup.js", "x\n"));
            check("vitest start: with --no-run, no process of Vitest is started", !started.isEmpty() && started.stream().noneMatch(VitestStartTests::vitest));
            started.clear();
            git(repo, "switch", "-q", "-c", "m");
            write(repo, "src/calc.js", "export const half = (n) => Math.floor(n / 2);\n");
            write(repo, "src/half.test.js", "import { test } from 'vitest';\ntest('halves', () => {});\n");
            commit(repo, "the change");
            git(repo, "update-ref", "refs/remotes/origin/main", "main");
            Trusted.env = Map.of("GITHUB_BASE_REF", "main", "SDLC_PR_BODY", "Mandate: m")::get;
            String r = verdict(repo, Map.of("pr-report", "true"), x -> {});
            check("vitest start: the pull-request report starts no process of Vitest", !started.isEmpty() && started.stream().noneMatch(VitestStartTests::vitest)
                    && r.contains("build files and test configuration are unchanged"));
        } finally {
            Proc.watch(null);
            Trusted.env = name -> null;
        }
    }

    // git reads files named vitest.config.js; Vitest is node, or its entry vitest.mjs.
    private static boolean vitest(List<String> cmd) {
        return cmd.get(0).equals("node") || cmd.stream().anyMatch(a -> a.endsWith("vitest.mjs"));
    }

    private static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            return "";
        }
    }

    static void commit(Path repo, String subject) {
        git(repo, "add", "-A");
        git(repo, "-c", "user.name=selftest", "-c", "user.email=selftest@example.com", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", subject);
    }

    static void write(Path repo, String rel, String text) throws IOException {
        Path f = repo.resolve(rel);
        sdlc.util.Fs.makeParent(f);
        Files.writeString(f, text);
    }

    static void git(Path repo, String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Proc p = Proc.run(repo, cmd);
        if (!p.ok()) throw new IllegalStateException("git " + String.join(" ", args) + ": " + p.err());
    }

    static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }
}
