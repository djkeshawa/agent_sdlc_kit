package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.link;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import sdlc.check.OldBugs;
import sdlc.check.PackageCopy;
import sdlc.core.Ctx;
import sdlc.util.Fs;
import sdlc.util.Proc;

// sdlc bugs: which commits it takes for a fix, how it takes one out of today's code, and who runs a Node test. tests/e2e/start.py runs the report itself.
final class OldBugsTests {
    private OldBugsTests() {}

    static void run(boolean quick) throws IOException {
        for (String s : List.of("Fix NPE in the parser", "fix(http): close the socket", "[CSV-12] Prevent a crash on empty input", "Resolved wrong total for refunds")) {
            check("old bugs: a fix: " + s, OldBugs.readsAsFix(s));
        }
        for (String s : List.of("Fix typo in README", "docs: fix the example", "chore: apply automated fixes", "Fix flaky test", "fix(types): narrow the return type", "Fix slow test in the calendar",
                "Add a parser", "refactor: avoid a copy", "Bump fixtures to 2.0", "Fix build on Windows", "fix: enhance req.acceptsCharsets", "Fix: tidy up the names")) {
            check("old bugs: no fix of the program: " + s, !OldBugs.readsAsFix(s));
        }
        check("old bugs: a comment and a blank line change no program", OldBugs.sameProgram("a = 1;\n// one\n", "a = 1;\n\n/* two */\n"));
        check("old bugs: nor does a comment behind the code", OldBugs.sameProgram("export { a }; // Deprecated\n", "export { a };\n"));
        check("old bugs: what stands within quotes is no comment", !OldBugs.sameProgram("a = 'see //one';\n", "a = 'see //two';\n") && !OldBugs.sameProgram("a = 'x //one', b = 1; // n\n", "a = 'x //two', b = 1;\n"));
        check("old bugs: a value changes the program", !OldBugs.sameProgram("a = 1;\n", "a = 2;\n"));
        TestRepo.run(repos -> history(repos.temp("sdlc-oldbugs")));
        TestRepo.run(repos -> scripts(repos.temp("sdlc-nodescripts")));
        if (quick) return;
        if (Proc.run(Path.of("").toAbsolutePath(), "node", "--version").code() == 127) {
            System.out.println("  (old bugs: node is not on the PATH, so no old bug is put back)");
            return;
        }
        TestRepo.run(repos -> judged(repos.temp("sdlc-oldbugs-node"), "node --test", "const { test, describe, it, before } = require('node:test');\n"));
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-oldbugs-mocha");
            write(repo, "node_modules/mocha/bin/_mocha", MOCHA);
            judged(repo, "mocha", "const test = it, before = beforeEach;\n");
            mochaLoads(repo);
        });
        TestRepo.run(repos -> parts(repos.temp("sdlc-oldbugs-parts")));
        TestRepo.run(repos -> packages(repos.temp("sdlc-oldbugs-packages")));
        TestRepo.run(repos -> ownTests(repos.temp("sdlc-oldbugs-own")));
        TestRepo.run(repos -> nowAndThen(repos.temp("sdlc-oldbugs-flaky")));
        TestRepo.run(repos -> several(repos.temp("sdlc-oldbugs-several")));
        TestRepo.run(repos -> hidden(repos.temp("sdlc-oldbugs-hidden")));
        TestRepo.run(repos -> skipped(repos.temp("sdlc-oldbugs-skipped")));
        TestRepo.run(repos -> cleanRuns(repos.temp("sdlc-oldbugs-clean")));
        TestRepo.run(repos -> closed(repos.temp("sdlc-oldbugs-closed")));
        TestRepo.run(repos -> slowBuild(repos.temp("sdlc-oldbugs-slow")));
    }

    // A small stand-in for Mocha: all files in one process, hooks, and the reporter's events
    private static final String MOCHA = """
            const { EventEmitter } = require('events'), path = require('path');
            const args = process.argv.slice(2), files = args.filter((a) => a.startsWith('./')), Reporter = require(args[args.indexOf('--reporter') + 1]);
            const all = [];
            let suite = { hooks: [], title: '' }, file;
            global.describe = (title, f) => { const up = suite; suite = { hooks: [...up.hooks], title: (up.title + ' ' + title).trim() }; f(); suite = up; };
            global.beforeEach = (f) => suite.hooks.push(f);
            global.it = (title, f) => all.push({ title, f, suite, file });
            for (const f of files) { file = path.resolve(f); require(file); }
            const runner = new EventEmitter();
            new Reporter(runner);
            for (const t of all) {
              const name = (kind) => ({ file: t.file, type: kind, fullTitle: () => (t.suite.title + ' ' + (kind === 'hook' ? 'before each' : t.title)).trim() });
              try { t.suite.hooks.forEach((h) => h()); } catch (e) { runner.emit('fail', name('hook'), e); continue; }
              try { t.f(); runner.emit('pass', name('test')); } catch (e) { runner.emit('fail', name('test'), e); }
            }
            """;

    private static final String SHOP = "// shop\n\n\n\n\nexports.free = (a) => a %s 50;\n\n\n\n\n\nexports.fee = (a) => a ? %s : 5;\n\n\n\n\n\nexports.open = () => %s;\n\n\n\n\n\nexports.name = '%s';\n";

    private static String shop(String op, String fee, String open, String name) {
        return String.format(java.util.Locale.ROOT, SHOP, op, fee, open, name);
    }

    private static void judged(Path repo, String script, String head) throws IOException {
        String test = head + "const assert = require('assert'), shop = require('../src/shop');\n";
        git(repo, "init", "-q", "-b", "main");
        write(repo, ".gitignore", "node_modules\n");
        write(repo, "package.json", "{\"scripts\":{\"test\":\"" + script + "\"},\"devDependencies\":{\"mocha\":\"1\"}}\n");
        write(repo, "src/shop.js", shop(">", "0", "{ throw new Error('boom'); }", ""));
        write(repo, "test/far.test.js", test + "test('far', () => assert.equal(shop.free(99), true));\n");
        commit(repo, "first");
        write(repo, "src/shop.js", shop(">=", "0", "{ throw new Error('boom'); }", ""));
        write(repo, "test/limit.test.js", test + "test('at the limit', () => assert.equal(shop.free(50), true));\n");
        commit(repo, "Fix the limit");
        write(repo, "src/shop.js", shop(">=", "9", "{ throw new Error('boom'); }", ""));
        commit(repo, "Fix the fee");
        write(repo, "src/shop.js", shop(">=", "9", "1", ""));
        write(repo, "test/open.test.js", test + "describe('open', () => { before(() => shop.open()); it('opens', () => {}); });\n");
        commit(repo, "Fix a crash at the start");
        write(repo, "src/shop.js", shop(">=", "9", "1", "").replace("// shop", "// the shop"));
        commit(repo, "Fix the words on top");
        Ctx.init(repo);
        String said = OldBugs.report(List.of(), null), by = "old bugs, " + script + ": ";
        check(by + "a test that fails with the bug back catches it, and it is named", said.contains("by limit.test.js > at the limit"));
        check(by + "a hook that throws with the bug back catches it", said.contains("by open.test.js > open"));
        check(by + "a bug that no test sees is unnoticed", said.contains("UNNOTICED") && said.contains("tests still pass without it. It is in src/shop.js, near `exports.fee"));
        check(by + "the last lines count them, with the agent's task, and the exit code of a report", said.contains("RESULT  3 past fixes: 2 noticed, 1 not noticed. Look at the one that is not noticed.") && said.contains("a question, not a verdict") && said.contains("say so and change nothing")
                && said.contains("1 left out: it changed only comments or types") && said.contains("it must say CAUGHT") && said.contains("your project as it is now") && said.endsWith("exit 1" + System.lineSeparator()));
        check(by + "a commit asked by name: exit 1 where nobody notices", OldBugs.report(List.of("HEAD~2"), null).endsWith("exit 1" + System.lineSeparator()));
        check(by + "a commit whose change is no program: no answer", OldBugs.report(List.of("HEAD"), null).contains("cannot be taken out: it changed only comments"));
        write(repo, "test/limit.test.js", test + "require('./gone');\ntest('at the limit', () => {});\n");
        commit(repo, "Break a test");
        said = OldBugs.report(List.of("HEAD~4"), null);
        check(by + "where the fix's own test does not load today there is no answer, with the reason", said.contains("UNCLEAR") && said.contains("does not pass here today") && said.contains("Cannot find module"));
        write(repo, "test/limit.test.js", test + "test('at the limit', () => assert.equal(shop.free(50), false));\ntest('far', () => {});\n");
        commit(repo, "Turn a test around");
        said = OldBugs.report(List.of("HEAD~5"), null);
        check(by + "nor where a test in that file fails today already", said.contains("UNCLEAR") && said.contains("fails here today already"));
    }

    private static void mochaLoads(Path repo) throws IOException {
        write(repo, "test/limit.test.js", "it('at the limit', () => require('assert').equal(require('../src/shop').free(50), true));\n");
        write(repo, "test/built.test.js", "require('../dist/none');\nit('x', () => {});\n");
        commit(repo, "A test of built files");
        check("old bugs: a Mocha file that does not load hides no other", OldBugs.report(List.of("HEAD~6"), null).contains("by limit.test.js > at the limit"));
        String said = OldBugs.report(List.of("HEAD~5"), null);
        check("old bugs: many files that do not run make no answer, and built files are named", said.contains("UNCLEAR") && said.contains("test/built.test.js does not run here today") && said.contains("--build"));
        git(repo, "rm", "-qf", "test/far.test.js", "test/open.test.js");
        write(repo, "test/limit.test.js", "it('leaves', () => require('fs').writeFileSync('left', String(process.pid)));\n");
        String clean = "it('clean', () => { const fs = require('fs'); if (fs.existsSync('left')) require('assert').equal(fs.readFileSync('left', 'utf8'), String(process.pid)); });\n";
        write(repo, "test/built.test.js", "");
        write(repo, "test/a.test.js", "require('../dist/none');\nit('x', () => {});\n");
        write(repo, "test/m.test.js", clean);
        write(repo, "test/n.test.js", clean);
        commit(repo, "Leave something behind");
        said = OldBugs.report(List.of("HEAD~5"), null);
        check("old bugs: Mocha's files asked apart find nothing of each other", said.contains("All 3 tests still pass without it"));
        Path builds = repo.resolve("node_modules/builds");
        OldBugs.report(List.of("HEAD~5"), "node -e \"require('fs').appendFileSync('" + builds.toString().replace('\\', '/') + "', 'x'); process.exit(1)\"");
        check("old bugs: a build that fails is not tried again for each of them", Files.readString(builds).equals("x"));
    }

    private static void parts(Path repo) throws IOException {
        String rest = "\n\n\n\n\n\nexports.fee = () => 5;\n";
        String test = "const { test } = require('node:test'), assert = require('assert');\n";
        git(repo, "init", "-q", "-b", "main");
        write(repo, ".gitignore", "node_modules\ndist\n");
        write(repo, "package.json", "{\"scripts\":{\"test\":\"node --test\"}}\n");
        write(repo, "src/limits.json", "51\n");
        write(repo, "src/tools/shop.js", "exports.free = (a) => a >= require('../limits.json');\n" + rest);
        commit(repo, "first");
        write(repo, "src/limits.json", "50\n");
        write(repo, "src/tools/shop.js", "exports.free = (a) => Number(a) >= require('../limits.json');\n" + rest);
        write(repo, "test/limit.test.js", test + "test('at the limit', () => assert.equal(require('../src/tools/shop').free(50), true));\n");
        commit(repo, "Fix the limit");
        Ctx.init(repo);
        check("old bugs: the settings a fix changed come out with it", OldBugs.report(List.of(), null).contains("1 past fix: 1 noticed. Your tests pass today and fail when it is taken out."));
        write(repo, "package.json", "{\"version\":\"2\",\"scripts\":{\"test\":\"node --test\"}}\n");
        write(repo, "src/tools/shop.js", "exports.free = (a) => Number(a) >= require('../limits.json');\n" + rest.replace("5", "6"));
        commit(repo, "Fix the shop");
        check("old bugs: nobody is said to miss a fix of which only a part comes out", OldBugs.report(List.of("HEAD"), null).contains("only a part of it could be taken out: package.json"));

        write(repo, "node_modules/mine/index.js", "1\n");
        write(repo, "node_modules/@team/own/index.js", "1\n");
        write(repo, "build.js", "const fs = require('fs'); fs.rmSync('node_modules', { recursive: true, force: true }); fs.cpSync('src', 'dist', { recursive: true });\n");
        write(repo, "test/limit.test.js", test + "test('at the limit', () => assert.equal(require('../dist/tools/shop').free(50), true));\n");
        commit(repo, "Test the built files");
        check("old bugs: --build makes the files the tests ask for", OldBugs.report(List.of("HEAD~2"), "node build.js").contains("CAUGHT"));
        check("old bugs: a build that empties the copy's node_modules leaves the project's alone",
                Files.exists(repo.resolve("node_modules/mine/index.js")) && Files.exists(repo.resolve("node_modules/@team/own/index.js")));
        check("old bugs: --build takes no install", List.of("npm ci && npm run build", "yarn", "pnpm -r install").stream()
                .allMatch(b -> Asserts.throwsUsage(() -> OldBugs.run(List.of(), Map.of("build", b), "sdlc"))));
        write(repo, "test/limit.test.js", test + "test('far', () => {});\nrequire('./helpers/all')('at the limit', () => require('../src/tools/shop').free(50));\n");
        write(repo, "test/other.test.js", test + "test('other', () => {});\n");
        write(repo, "test/helpers/all.js", "module.exports = (name, f) => require('node:test')(name, () => require('assert').equal(f(), true));\n");
        commit(repo, "Test by a helper");
        check("old bugs: a test that a helper defines belongs to the file that asked for it", OldBugs.report(List.of("HEAD~3"), null).contains("by limit.test.js > at the limit"));
        write(repo, "test/limit.test.js", test + "if (!require('../src/tools/shop').free(50)) process.exit(3);\ntest('far', () => {});\n");
        commit(repo, "Test by an exit");
        check("old bugs: a file that ends early with the bug back catches it", OldBugs.report(List.of("HEAD~4"), null).contains("by limit.test.js, which no longer runs"));
        write(repo, "src/tools/shop.js", "exports.free = (a) => +a >= require('../limits.json');\n" + rest.replace("5", "6"));
        write(repo, "test/limit.test.js", test + "test('close to the limit', () => {});\n");
        commit(repo, "Read a number with a plus");
        check("old bugs: what no test notices and no message calls a fix is not made one", OldBugs.report(List.of("HEAD"), null).contains("Its message does not call it a fix."));
        String value = "q8Zk2" + "LmP0wXr9";
        write(repo, "src/account.js", "exports.name = 'a';\n");
        commit(repo, "Add the account");
        write(repo, "src/account.js", "const own = { password: \"" + value + "\" };\nexports.name = 'a';\n");
        commit(repo, "Fix the account");
        String said = OldBugs.report(List.of("HEAD"), null);
        check("old bugs: the line that is named shows no password", said.contains("1 past fix: 1 not noticed. Look at the one that is not noticed.") && said.contains("src/account.js, near `") && !said.contains("does not call it a fix") && said.contains("(masked)") && !said.contains(value.substring(0, 5)));
    }

    private static final String TEST = "const { test } = require('node:test'), assert = require('assert'), fs = require('fs');\n";

    private static void project(Path repo, String... files) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        write(repo, ".gitignore", "node_modules\nstore\n");
        write(repo, "package.json", "{\"scripts\":{\"test\":\"node --test\"}}\n");
        for (int i = 0; i < files.length; i += 2) write(repo, files[i], files[i + 1]);
        commit(repo, "first");
        Ctx.init(repo);
    }

    private static String free(String op) {
        return "exports.free = (a) => a " + op + " 50;\n";
    }

    private static Map<String, String> sums(Path repo) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (var all = Files.walk(repo)) {
            for (Path p : all.filter(x -> !x.startsWith(repo.resolve(".git"))).toList()) {
                out.put(repo.relativize(p).toString(), Files.isSymbolicLink(p) ? "-> " + Files.readSymbolicLink(p) : Files.isRegularFile(p) ? Files.getLastModifiedTime(p) + Files.readString(p) : "");
            }
        }
        return out;
    }

    private static void packages(Path repo) throws IOException {
        project(repo, "src/shop.js", free(">"), "build.js", "const fs = require('fs');\n"
                + "fs.mkdirSync('node_modules/.client', { recursive: true });\nfs.copyFileSync('src/shop.js', 'node_modules/.client/index.js');\n"
                + "for (const f of ['node_modules/dep/index.js', 'node_modules/plain/index.js']) if (fs.existsSync(f)) fs.appendFileSync(f, '// built');\nfs.writeFileSync(process.env.PWD + '/built.txt', 'x');\n");
        write(repo, "src/shop.js", free(">="));
        write(repo, "test/limit.test.js", TEST + "const shop = require('.client');\ntest('at the limit', () => { fs.writeFileSync('node_modules/plain/state.js', 'x'); fs.writeFileSync(process.env.PWD + '/state.txt', 'x');\n"
                + "  assert.equal(shop.free(50), true); assert.equal(require(process.env.PWD + '/src/shop').free(50), true); });\n");
        commit(repo, "Fix the limit");
        write(repo, "store/index.js", "1\n");
        write(repo, "node_modules/plain/package.json", "{}\n");
        Files.createLink(repo.resolve("node_modules/plain/index.js"), repo.resolve("store/index.js"));
        boolean links = TestRepo.linksMade(repo, null);
        if (links) {
            write(repo, "node_modules/.pnpm/dep@1/node_modules/dep/index.js", "1\n");
            link(repo, "node_modules/dep", ".pnpm/dep@1/node_modules/dep");
            link(repo, "node_modules/gone", "../nothing");
        }
        Map<String, String> before = sums(repo);
        check("old bugs: what a build writes into the packages is used", OldBugs.report(List.of(), "node build.js").contains("CAUGHT"));
        check("old bugs: and no file of the project changes, not one of the packages, of the store or beside them", sums(repo).equals(before));
        try {
            PackageCopy.maxFiles = 1;
            check("old bugs: more packages than it copies: nothing runs", Asserts.throwsUsage(() -> OldBugs.report(List.of(), "node build.js")) && sums(repo).equals(before));
            PackageCopy.maxFiles = 300_000;
            PackageCopy.maxBytes = 5;
            check("old bugs: the same for their size", Asserts.throwsUsage(() -> OldBugs.report(List.of(), "node build.js")) && sums(repo).equals(before));
            PackageCopy.maxBytes = 2L << 30;
            PackageCopy.spare = Long.MAX_VALUE / 2;
            check("old bugs: nor where the disk has no room for them", Asserts.throwsUsage(() -> OldBugs.report(List.of(), "node build.js")) && sums(repo).equals(before));
        } finally {
            PackageCopy.maxFiles = 300_000;
            PackageCopy.maxBytes = 2L << 30;
            PackageCopy.spare = 1L << 30;
        }
        write(repo, "empty.js", "const fs = require('fs');\nfs.rmSync('node_modules', { recursive: true, force: true });\n");
        write(repo, "test/limit.test.js", TEST + "test('at the limit', () => { fs.mkdirSync('node_modules/late', { recursive: true }); assert.equal(require('../src/shop').free(50), true); });\n");
        commit(repo, "Write where the packages were");
        Map<String, String> then = sums(repo);
        check("old bugs: after a build that took the copy's packages away the project's are not put in their place", OldBugs.report(List.of("HEAD~1"), "node empty.js").contains("CAUGHT") && sums(repo).equals(then));
        if (!links) return;
        write(repo, "test/limit.test.js", TEST + "test('at the limit', () => { fs.writeFileSync('node_modules/plain/state.js', 'x'); assert.equal(require('../src/shop').free(require('plain')), true); });\n");
        commit(repo, "Read a package");
        write(repo, "store/index.js", "module.exports = 50;\n");
        Files.move(repo.resolve("node_modules"), repo.resolve("store/modules"));
        link(repo, "node_modules", "store/modules");
        then = sums(repo);
        check("old bugs: packages that lie elsewhere in the project, where Git does not look, are copied too", OldBugs.report(List.of("HEAD~2"), null).contains("CAUGHT") && sums(repo).equals(then));
        Files.delete(repo.resolve("node_modules"));
        Files.move(repo.resolve("store/modules"), repo.resolve("node_modules"));
        link(repo, "node_modules/out", Files.createDirectories(repo.resolveSibling(repo.getFileName() + "-out")).toString());
        check("old bugs: nor where a package is a link to a folder outside the project", Asserts.throwsUsage(() -> OldBugs.report(List.of(), null)));
        Files.delete(repo.resolveSibling(repo.getFileName() + "-out"));
    }

    private static void ownTests(Path repo) throws IOException {
        List<String> own = List.of("src/utils/limit.test.js", "test/helpers/limit.js", "src/limit-test.js", "spec/limit.js");
        project(repo, "src/s0.js", free(">"), "src/s1.js", free(">"), "src/s2.js", free(">"), "src/s3.js", free(">"), "src/s4.js", free(">"), "src/s5.js", free(">"),
                "test/all.test.js", TEST + "for (let i = 0; i < 6; i++) test('far ' + i, () => assert.equal(require('../src/s' + i).free(99), true));\n");
        for (int i = 0; i < own.size(); i++) {
            write(repo, "src/s" + i + ".js", free(">="));
            write(repo, own.get(i), TEST + "test('at the limit', () => assert.equal(require(process.cwd() + '/src/s" + i + "').free(50), true));\n");
            commit(repo, "Fix the limit " + i);
        }
        check("old bugs: the test that came with a fix is asked wherever it lies", OldBugs.report(List.of(), null).contains("4 past fixes: 4 noticed."));
        write(repo, "src/s4.js", free(">="));
        write(repo, "src/test/kotlin/LimitTest.kt", "class LimitTest { @Test fun limit() {} }\n");
        commit(repo, "Fix the limit 4");
        String said = OldBugs.report(List.of("HEAD"), null);
        check("old bugs: where nobody can run the test that came with it, no bug is called unnoticed", said.contains("UNCLEAR") && said.contains("src/test/kotlin/LimitTest.kt, which came with it, is no test that I can run"));
        write(repo, "src/s5.js", free(">="));
        write(repo, "test/five.test.js", TEST + "test('at the limit', () => {});\n");
        commit(repo, "Fix the limit 5");
        Files.delete(repo.resolve("test/five.test.js"));
        commit(repo, "Remove a test");
        check("old bugs: nor where that test is gone", OldBugs.report(List.of("HEAD~1"), null).contains("test/five.test.js, which came with it, is gone or was moved"));
        write(repo, "src/s5.js", free(">= 0 +"));
        write(repo, "test/fixtures/six.test.js", TEST + "test('at the limit', () => {});\n");
        commit(repo, "Fix the limit 6");
        check("old bugs: nor where it lies among the data of the tests", OldBugs.report(List.of("HEAD"), null).contains("test/fixtures/six.test.js, which came with it, is no test that I can run"));
    }

    private static void nowAndThen(Path repo) throws IOException {
        String again = "const once = (at) => { assert(!fs.existsSync(at)); fs.mkdirSync(at, { recursive: true }); };\n";
        project(repo, "src/a.js", free(">"), "src/b.js", free(">"), "src/c.js", free(">"), ".gitignore", "node_modules\n", "node_modules/plain/index.js", "\n");
        write(repo, "src/a.js", free(">="));
        write(repo, "test/a.test.js", TEST + again + "test('one', () => { once('ran'); require('../src/a'); });\ntest('other', () => {});\n");
        commit(repo, "Fix a");
        write(repo, "src/b.js", free(">="));
        write(repo, "test/b.test.js", TEST + again + "test('two', () => { once('node_modules/ran'); require('../src/b'); });\n");
        commit(repo, "Fix b");
        write(repo, "src/c.js", free(">="));
        write(repo, "test/c.test.js", TEST + again + "test('three', () => { once('out'); assert.equal(require('../src/c').free(50), true); });\n");
        commit(repo, "Fix c");
        String said = OldBugs.report(List.of("HEAD~2"), null);
        check("old bugs: a test that came with the fix and minds only what it left itself catches nothing, as it runs in a clean copy", said.contains("All 3 tests still pass without it") && !said.contains("a.test.js"));
        said = OldBugs.report(List.of("HEAD~1"), null);
        check("old bugs: but where it changes a package it fails now and then", said.contains("UNCLEAR") && said.contains("b.test.js > two fails now and then"));
        check("old bugs: one that sees the bug in a clean copy does", OldBugs.report(List.of("HEAD"), null).contains("by c.test.js > three"));
    }

    private static void several(Path repo) throws IOException {
        project(repo, "src/a.js", free(">"), "src/b.js", free(">"), "src/hang.js", "exports.go = () => { for (;;); };\n", "src/far.js", free(">"),
                "web/package.json", "{\"scripts\":{\"test\":\"node --test\"}}\n", "web/test/pages.test.js", TEST + "const at = '../../src/fa';\ntest('pages', () => assert.equal(require(at + 'r').free(50), true));\n");
        write(repo, "src/far.js", free(">="));
        commit(repo, "Fix the shipping");
        write(repo, "src/b.js", free(">="));
        commit(repo, "Fix b");
        write(repo, "src/a.js", free(">="));
        write(repo, "test/a.test.js", TEST + "test('at the limit', () => assert.equal(require('../src/a').free(50), true));\n");
        commit(repo, "Fix a");
        String said = OldBugs.report(List.of(), null);
        check("old bugs: a test in another project of the repository is asked too", said.contains("by pages.test.js > pages"));
        check("old bugs: the bug of one fix is gone before the next is asked", said.contains("UNNOTICED") && said.contains("3 past fixes: 2 noticed, 1 not noticed."));
        write(repo, "docs/a.md", "1\n");
        commit(repo, "Words");
        said = OldBugs.report(List.of("HEAD~1", "HEAD"), null);
        check("old bugs: each commit asked by name has its line, and exit 0 is for all of them", said.contains("It cannot be taken out: it changes no program file") && said.contains("2 past fixes: 1 noticed, 1 without an answer.")
                && said.endsWith("exit 2" + System.lineSeparator()) && OldBugs.report(List.of("HEAD~1"), null).endsWith("exit 0" + System.lineSeparator()));
        write(repo, "src/hang.js", "exports.go = () => 1;\n");
        write(repo, "test/hang.test.js", TEST + "test('goes on', () => assert.equal(require('../src/hang').go(), 1));\n");
        commit(repo, "Fix the loop");
        check("old bugs: a test that hangs with the bug back catches it, and is named", OldBugs.report(List.of("HEAD"), null, 300, 8).contains("by hang.test.js, which does not end within 8 s with it back"));
        said = OldBugs.report(List.of("HEAD"), null, 13, 100);
        check("old bugs: one that only met the end of the time does not", said.contains("UNCLEAR") && said.contains("test/hang.test.js needs more time than there is"));
        said = OldBugs.report(List.of("HEAD"), null, 14, 8);
        check("old bugs: nor one whose second look had less time than the first", said.contains("UNCLEAR") && said.contains("test/hang.test.js needs more time than there is"));
    }

    // A test that is skipped here can say nothing, whatever stands beside it in its file.
    private static void skipped(Path repo) throws IOException {
        project(repo, "src/shop.js", free(">"));
        write(repo, "src/shop.js", free(">="));
        String limit = " () => assert.equal(require('../src/shop').free(50), true));\n", far = TEST + "test('far', () => assert.equal(require('../src/shop').free(99), true));\n";
        write(repo, "test/limit.test.js", far + "test('at the limit', { skip: !process.env.SDLC_NO_SUCH_URL }," + limit);
        commit(repo, "Fix the limit");
        int back = 0;
        for (String test : List.of("", "test('at the limit', { todo: true }," + limit, "require('node:test').describe.skip('limits', () => { test('at the limit'," + limit + "});\n",
                "test('at the limit', (t) => { t.skip(); });\n", "test('limits', async (t) => { await t.test('at the limit', { skip: 'no server' }," + limit.replace("true));", "true)); });"))) {
            if (!test.isEmpty()) {
                write(repo, "test/limit.test.js", far + test);
                commit(repo, "Other words " + ++back);
            }
            String said = OldBugs.report(List.of("HEAD~" + back), null);
            check("old bugs: a test that came with the fix and is skipped here leaves no bug unnoticed: " + back, said.contains("UNCLEAR") && !said.contains("UNNOTICED")
                    && said.contains("a test in test/limit.test.js, which came with it, was skipped here"));
        }
        write(repo, "test/limit.test.js", TEST + "test('at the limit', { skip: true }, () => {});\n");
        commit(repo, "Skip all");
        check("old bugs: also where the whole file is", OldBugs.report(List.of("HEAD~" + ++back), null).contains("The test that came with it, test/limit.test.js, was skipped here today."));
        write(repo, "test/limit.test.js", far + "test('later', { skip: true }, () => {});\ntest('at the limit'," + limit);
        commit(repo, "Skip one");
        check("old bugs: a skipped test beside it hides no test that notices", OldBugs.report(List.of("HEAD~" + ++back), null).contains("by limit.test.js > at the limit"));
        write(repo, "test/limit.test.js", far);
        write(repo, "src/shop.js", free(">= 0 +"));
        write(repo, "test/limit.feature", "Scenario: at the limit\n");
        commit(repo, "Fix the limit for good");
        check("old bugs: a test in words alone is named as not run", OldBugs.report(List.of("HEAD"), null).contains("test/limit.feature, which came with it, is no test that I can run"));
        write(repo, "src/shop.js", free(">"));
        write(repo, "test/password=Zk2LmP0wXr9Tb.test.js", far.replace("free(99), true", "free(50), false"));
        commit(repo, "Fix the limit once more");
        String said = OldBugs.report(List.of("HEAD"), null);
        check("old bugs: a password in the name of a file is masked", said.contains("CAUGHT") && said.contains("(masked)") && !said.contains("Zk2LmP0"));
        write(repo, "test/password=Zk2LmP0wXr9Tb.test.js", TEST + "test('at the limit', { skip: true }, () => {});\n");
        commit(repo, "Skip that too");
        said = OldBugs.report(List.of("HEAD~1"), null);
        check("old bugs: also with its folder", said.contains("UNCLEAR") && said.contains("(masked)") && !said.contains("Zk2LmP0"));
    }

    // Every answer comes from a run that finds nothing of the run before it.
    private static void cleanRuns(Path repo) throws IOException {
        String made = "if (!fs.existsSync('dist')) { fs.mkdirSync('dist'); fs.copyFileSync('src/shop.js', 'dist/shop.js'); }\n";
        project(repo, "src/shop.js", free(">"), "web/package.json", "{}\n");
        write(repo, "src/shop.js", free(">="));
        write(repo, "test/limit.test.js", TEST + made + "test('at the limit', () => assert.equal(require('../dist/shop').free(50), true));\n");
        commit(repo, "Fix the limit");
        check("old bugs: the first run with the bug finds nothing built from today's code", OldBugs.report(List.of(), null).contains("by limit.test.js > at the limit"));
        write(repo, "test/limit.test.js", TEST + "test('far', () => fs.writeFileSync('left', 'x'));\n");
        write(repo, "test/shop.test.js", TEST + "test('clean', () => { assert.equal(require('../src/shop').free(99), true); assert.equal(fs.existsSync('left'), false); });\n");
        commit(repo, "Leave something behind");
        String said = OldBugs.report(List.of("HEAD~1"), null);
        check("old bugs: nor does a test see what another one left, today or with the bug", said.contains("UNNOTICED") && said.contains("All 2 tests still pass without it."));
        write(repo, "test/limit.test.js", TEST + "test('far', () => fs.mkdirSync('node_modules/own', { recursive: true }));\n");
        write(repo, "test/shop.test.js", TEST + "test('clean', () => assert.equal(fs.existsSync('node_modules'), false));\n");
        commit(repo, "Leave packages behind");
        check("old bugs: nor packages that another one made", OldBugs.report(List.of("HEAD~2"), null).contains("All 2 tests still pass without it."));
        write(repo, ".gitignore", "node_modules\n");
        write(repo, "node_modules/plain/index.js", "module.exports = 50;\n");
        write(repo, "test/limit.test.js", TEST + "const at = 'node_modules/plain/time', now = String(fs.statSync('package.json').mtimeMs);\n"
                + "test('far', () => { if (!fs.existsSync(at)) fs.writeFileSync(at, now); assert.equal(fs.readFileSync(at, 'utf8'), now); });\n");
        write(repo, "test/shop.test.js", "");
        commit(repo, "Remember a time as Babel does");
        check("old bugs: a file that stays the same keeps its time, for the caches that go by it", OldBugs.report(List.of("HEAD~3"), null).contains("The 1 test still passes without it."));
        if (!TestRepo.linksMade(repo, null)) return;
        write(repo, "api/package.json", "{}\n");
        write(repo, "api/node_modules/limits/index.js", "module.exports = 50;\n");
        link(repo, "web/node_modules", "../api/node_modules");
        write(repo, "test/limit.test.js", TEST + "test('far', () => {});\n");
        write(repo, "web/web.test.js", TEST + "test('at the limit', () => assert.equal(require('../src/shop').free(require('limits')), true));\n");
        commit(repo, "Test the limit in a package");
        check("old bugs: a link between two folders of packages stands in every clean copy", OldBugs.report(List.of("HEAD~4"), null).contains("by web.test.js > at the limit"));
    }

    // A test may take away the right to write in a folder of the copy, or put a link in its place.
    private static void closed(Path repo) throws IOException {
        project(repo, "src/shop.js", free(">"), "src/deep/x.js", "\n");
        write(repo, "src/shop.js", free(">="));
        write(repo, "test/limit.test.js", TEST + "test('at the limit', () => { fs.chmodSync('src/deep', 0o555); fs.chmodSync('src', 0o555); assert.equal(require('../src/shop').free(50), true); });\n");
        commit(repo, "Fix the limit");
        String said = OldBugs.report(List.of(), null);
        check("old bugs: a test that closes a folder of the copy stops nothing", said.contains("by limit.test.js > at the limit"));
        if (Proc.WINDOWS || !TestRepo.linksMade(repo, null)) return;
        Files.createDirectories(repo.resolve(".git/other"));
        write(repo, "test/limit.test.js", TEST + "test('at the limit', () => { const free = require('../src/shop').free; fs.rmSync('src', { recursive: true }); fs.symlinkSync("
                + sdlc.util.Json.quote(repo.resolve(".git/other").toString()) + ", 'src', 'junction'); fs.chmodSync('.', 0o555); assert.equal(free(50), true); });\n");
        commit(repo, "Put a link there");
        Files.setPosixFilePermissions(repo.resolve(".git/other"), java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x"));
        said = OldBugs.report(List.of("HEAD~1"), null);
        check("old bugs: nor one that puts a link in its place, and nothing goes through the link", said.contains("by limit.test.js > at the limit")
                && Files.getPosixFilePermissions(repo.resolve(".git/other")).size() == 6 && Fs.children(repo.resolve(".git/other")).isEmpty());
        // The copy's own folder renamed, and a link to a folder outside put where it was
        Path outside = repo.resolve(".git/other");
        Files.setPosixFilePermissions(outside, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        write(outside, "keep.txt", "kept\n");
        write(outside, "src/keep.txt", "kept\n");
        Files.setPosixFilePermissions(outside.resolve("src"), java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x"));
        write(repo, "test/limit.test.js", TEST + "test('at the limit', () => { const free = require('../src/shop').free, here = process.cwd(); fs.renameSync(here, "
                + sdlc.util.Json.quote(repo.resolve(".git/moved").toString()) + "); fs.symlinkSync(" + sdlc.util.Json.quote(outside.toString())
                + ", here, 'junction'); assert.equal(free(50), true); });\n");
        commit(repo, "Put a link where the copy is");
        String thrown = "";
        try {
            OldBugs.report(List.of("HEAD~2"), null);
        } catch (RuntimeException e) {
            thrown = String.valueOf(e.getMessage());
        }
        check("old bugs: a link where the copy's own folder was stops the check, and nothing is listed, deleted or opened through it",
                thrown.contains("no longer a folder") && Files.exists(outside.resolve("keep.txt")) && Files.exists(outside.resolve("src/keep.txt"))
                        && Files.getPosixFilePermissions(outside.resolve("src")).size() == 6);
        Files.setPosixFilePermissions(outside.resolve("src"), java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    private static void slowBuild(Path repo) throws IOException {
        String built = "const wait = (ms) => Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms), fs = require('fs');\n";
        project(repo, "src/shop.js", free(">"), "build.js", built + "if (!fs.readFileSync('src/shop.js', 'utf8').includes('>=')) wait(60000);\n", "slow.js", built + "wait(60000);\n");
        write(repo, "src/shop.js", free(">="));
        write(repo, "test/limit.test.js", TEST + "test('at the limit', () => assert.equal(require('../src/shop').free(50), true));\n");
        commit(repo, "Fix the limit");
        String said = OldBugs.report(List.of(), "node build.js", 300, 6);
        check("old bugs: a build that the time cut off is no answer, and says what to do", said.contains("UNCLEAR") && !said.contains("NO BUILD") && said.contains("The time was up while the build command ran. Use --minutes for more."));
        said = OldBugs.report(List.of(), "node slow.js", 300, 3);
        check("old bugs: the same where it is too slow from the start", said.contains("The time was up while the build command ran. Use --minutes for more.") && !said.contains("do not run here yet") && said.endsWith("exit 2" + System.lineSeparator()));
    }

    // Each text is long enough that a cut falls into the token: half a token is no longer known as one
    private static void hidden(Path repo) throws IOException {
        String token = "ghp_" + "q8Zk2LmP0wXr9TbV4nYc7JdF1sHg6KaE3uRe";
        project(repo, "src/shop.js", free(">"));
        write(repo, "src/shop.js", free(">="));
        write(repo, "test/" + token + ".test.js", TEST + "test('" + "at the limit ".repeat(7) + token + "', () => assert.equal(require('../src/shop').free(50), true));\n");
        commit(repo, "Fix the limit, which was wrong for " + "every ".repeat(6) + token);
        String said = OldBugs.report(List.of(), null);
        check("old bugs: a token in a subject, a name of a test or of a file is masked", said.contains("CAUGHT") && said.contains("(masked)") && !said.contains(token.substring(0, 8)));
        said = OldBugs.report(List.of(), "node -e \"console.error('" + "no login ".repeat(14) + token + "'); process.exit(1)\"");
        check("old bugs: one in the words of a build too", said.contains(BUILD) && said.contains("(masked)") && !said.contains(token.substring(0, 8)));
        write(repo, "test/" + token + ".test.js", TEST + "throw new Error('" + "x ".repeat(80) + token + "');\n");
        commit(repo, "Break a test");
        said = OldBugs.report(List.of("HEAD~1"), null);
        check("old bugs: one in what a test says too", said.contains("does not pass here today") && said.contains("(masked)") && !said.contains(token.substring(0, 8)));
    }

    private static final String BUILD = "the build command failed with exit 1";

    private static void history(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        write(repo, "src/total.js", "exports.total = (a) => a > 50;\n\n\n\n\n\nexports.name = 'x';\n");
        commit(repo, "first");
        write(repo, "src/total.js", "exports.total = (a) => a >= 50;\n\n\n\n\n\nexports.name = 'x';\n");
        write(repo, "test/total.test.js", "test\n");
        commit(repo, "Fix the limit");
        write(repo, "src/total.js", "exports.total = (a) => a >= 50;\n\n\n\n\n\nexports.name = 'shop';\n");
        commit(repo, "Rename the shop");
        write(repo, "src/total.js", "exports.total = (a) => a >= 60;\n\n\n\n\n\nexports.name = 'shop';\n");
        commit(repo, "Fix the limit for good");
        write(repo, "docs/a.js", "1\n");
        commit(repo, "Fix the sample");
        // a small change that takes lines out of a test: nothing says that it was a bug
        write(repo, "src/total.js", "exports.total = (a) => a >= 60;\n\n\n\n\n\nexports.name = null;\n");
        write(repo, "test/total.test.js", "");
        commit(repo, "Delete the name of the shop");
        Ctx.init(repo);
        check("old bugs: the fixes of the program, newest first", OldBugs.found().equals(List.of("Fix the limit for good", "Fix the limit")));
        check("old bugs: a fix comes out of today's code and what came later stays",
                OldBugs.without("HEAD~2", "HEAD~2", "src/total.js").equals("exports.total = (a) => a >= 50;\n\n\n\n\n\nexports.name = 'shop';\n"));
        check("old bugs: a later edit of another place does not hold a fix", OldBugs.without("HEAD~3", "HEAD~4", "src/total.js").contains("a > 50") && OldBugs.without("HEAD~3", "HEAD~4", "src/total.js").contains("shop"));
        check("old bugs: a fix that was written over stays in, with the reason", OldBugs.without("HEAD", "HEAD~4", "src/total.js").equals("the code around it has changed since"));
        check("old bugs: a commit without a program file", OldBugs.without("HEAD", "HEAD~1", "docs/a.js").equals("it changes no program file in Java, JavaScript or TypeScript"));
        check("old bugs: nor does the first commit come out, and it says so", OldBugs.without("HEAD", "HEAD~5", "src/total.js").equals("it is the first commit"));
        git(repo, "checkout", "-q", "-b", "side", "HEAD~1");
        write(repo, "src/side.js", "1\n");
        commit(repo, "Fix the side \u0001 of the \u0002 shop"); // no parent of the merge that changes the file asked
        git(repo, "-c", "user.name=x", "-c", "user.email=x@example.invalid", "merge", "-q", "--no-ff", "-m", "Merge", "main");
        check("old bugs: nor a merge", OldBugs.without("HEAD", "HEAD", "src/total.js").startsWith("it is a merge"));
        check("old bugs: control signs in a subject hide no fix", OldBugs.found().size() == 3 && OldBugs.found().contains("Fix the side \u0001 of the \u0002 shop"));
        String lines = "exports.a = 1;\n".repeat(60), other = "exports.b = 1;\n".repeat(60);
        write(repo, "src/side.js", lines);
        commit(repo, "Fix the list");
        write(repo, "src/side.js", other);
        commit(repo, "Fix a hundred and twenty lines");
        write(repo, "src/side.js", other + lines + lines + "exports.c = 1;\n");
        commit(repo, "Fix a hundred and twenty one");
        write(repo, "src/side.js", other + lines + lines + "exports.c = 1;\n" + "exports.d = 1;\n".repeat(41));
        write(repo, "test/side.test.js", "test\n");
        commit(repo, "Leave no place empty");
        check("old bugs: a large change is not taken for a fix, and without the word a smaller one", OldBugs.found().size() == 5 && OldBugs.found().get(0).equals("Fix a hundred and twenty lines"));
    }

    private static void scripts(Path repo) throws IOException {
        Ctx.init(repo);
        write(repo, "package.json", "{\"scripts\":{\"test\":\"npm run lint && npm run unit\",\"lint\":\"eslint .\",\"unit\":\"NODE_ENV=test nyc mocha -r ./env --retries 3 --reporter dot --check-leaks 'test/**/*.js'\"},"
                + "\"devDependencies\":{\"mocha\":\"^11\"}}");
        write(repo, "test/a.js", "describe('a', () => { it('b', () => {}); });\n");
        write(repo, "test/support/env.js", "module.exports = () => describe('no test', () => {});\n");
        for (String f : List.of("test/utils/a.js", "src/utils/b.test.js", "src/c-spec.js", "spec/support/d_test.js")) write(repo, f, "describe('a', () => { it('b', () => {}); });\n");
        write(repo, "test/own.js", "const { test } = require('node:test');\ntest('x', () => {});\n");
        write(repo, "src/describe.js", "describe('a');\n");
        check("node scripts: Mocha with the set-up of the project's own script, and no retries", OldBugs.runner(repo, "test/a.js").equals("Mocha {NODE_ENV=test} [-r, ./env, --check-leaks]"));
        check("node scripts: a helper is no test", OldBugs.runner(repo, "test/support/env.js").equals("none") && OldBugs.runner(repo, "src/describe.js").equals("none"));
        check("node scripts: a test is one wherever it lies", java.util.stream.Stream.of("test/utils/a.js", "src/utils/b.test.js", "src/c-spec.js", "spec/support/d_test.js").allMatch(f -> OldBugs.runner(repo, f).startsWith("Mocha")));
        check("node scripts: a file that imports node:test belongs to node", OldBugs.runner(repo, "test/own.js").equals("node:test {} []"));
        write(repo, "package.json", "{\"scripts\":{\"test\":\"node --import ./setup.mjs --test --test-reporter=spec 'test/*.js'\"}}");
        check("node scripts: node's runner keeps what is loaded first", OldBugs.runner(repo, "test/own.js").equals("node:test {} [--import, ./setup.mjs]"));
        write(repo, "package.json", "{\"scripts\":{\"test\":\"tsx --test $FILES; tsx --test\"}}");
        check("node scripts: a command with a shell variable is not read", OldBugs.runner(repo, "test/own.js").equals("node:test {} [--import, tsx]"));
    }
}
