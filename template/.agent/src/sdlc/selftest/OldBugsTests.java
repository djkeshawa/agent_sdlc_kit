package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import sdlc.check.OldBugs;
import sdlc.core.Ctx;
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
            if (!TestRepo.linksMade(repo, "old bugs with Mocha")) return; // the copy gets its packages by links
            write(repo, "node_modules/mocha/bin/_mocha", MOCHA);
            judged(repo, "mocha", "const test = it, before = beforeEach;\n");
            mochaLoads(repo);
        });
        TestRepo.run(repos -> parts(repos.temp("sdlc-oldbugs-parts")));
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
        check(by + "the last lines count them, with the agent's task, and the exit code of a report", said.contains("RESULT  Your tests notice 2 of 3 past fixes. Look at the other one.") && said.contains("a question, not a verdict") && said.contains("say so and change nothing")
                && said.contains("1 left out: it changed only comments or types") && said.contains("it must say CAUGHT") && said.endsWith("exit 0" + System.lineSeparator()));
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
        check("old bugs: the settings a fix changed come out with it", OldBugs.report(List.of(), null).contains("Your tests notice this past fix"));
        write(repo, "package.json", "{\"version\":\"2\",\"scripts\":{\"test\":\"node --test\"}}\n");
        write(repo, "src/tools/shop.js", "exports.free = (a) => Number(a) >= require('../limits.json');\n" + rest.replace("5", "6"));
        commit(repo, "Fix the shop");
        check("old bugs: nobody is said to miss a fix of which only a part comes out", OldBugs.report(List.of("HEAD"), null).contains("only a part of it could be taken out: package.json"));

        write(repo, "node_modules/mine/index.js", "1\n");
        write(repo, "node_modules/@team/own/index.js", "1\n");
        write(repo, "build.js", "const fs = require('fs'); fs.rmSync('node_modules', { recursive: true }); fs.cpSync('src', 'dist', { recursive: true });\n");
        write(repo, "test/limit.test.js", test + "test('at the limit', () => assert.equal(require('../dist/tools/shop').free(50), true));\n");
        commit(repo, "Test the built files");
        check("old bugs: --build makes the files the tests ask for", OldBugs.report(List.of("HEAD~2"), "node build.js").contains("CAUGHT"));
        check("old bugs: a build that empties the copy's node_modules leaves the project's alone",
                java.nio.file.Files.exists(repo.resolve("node_modules/mine/index.js")) && java.nio.file.Files.exists(repo.resolve("node_modules/@team/own/index.js")));
        check("old bugs: --build takes no install", List.of("npm ci && npm run build", "yarn", "pnpm -r install").stream()
                .allMatch(b -> Asserts.throwsUsage(() -> OldBugs.run(List.of(), java.util.Map.of("build", b), "sdlc"))));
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
        check("old bugs: the line that is named shows no password", said.contains("Your tests do not notice this past fix. Look at it.") && said.contains("src/account.js, near `") && !said.contains("does not call it a fix") && said.contains("(masked)") && !said.contains(value.substring(0, 5)));
    }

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
        check("old bugs: a commit without a program file", OldBugs.without("HEAD", "HEAD~1", "docs/a.js").equals("no program file in it"));
    }

    private static void scripts(Path repo) throws IOException {
        Ctx.init(repo);
        write(repo, "package.json", "{\"scripts\":{\"test\":\"npm run lint && npm run unit\",\"lint\":\"eslint .\",\"unit\":\"NODE_ENV=test nyc mocha -r ./env --retries 3 --reporter dot --check-leaks 'test/**/*.js'\"},"
                + "\"devDependencies\":{\"mocha\":\"^11\"}}");
        write(repo, "test/a.js", "describe('a', () => { it('b', () => {}); });\n");
        write(repo, "test/support/env.js", "describe('no test', () => {});\n");
        write(repo, "test/own.js", "const { test } = require('node:test');\ntest('x', () => {});\n");
        write(repo, "src/describe.js", "describe('a');\n");
        check("node scripts: Mocha with the set-up of the project's own script, and no retries", OldBugs.runner(repo, "test/a.js").equals("Mocha {NODE_ENV=test} [-r, ./env, --check-leaks]"));
        check("node scripts: a helper is no test", OldBugs.runner(repo, "test/support/env.js").equals("none") && OldBugs.runner(repo, "src/describe.js").equals("none"));
        check("node scripts: a file that imports node:test belongs to node", OldBugs.runner(repo, "test/own.js").equals("node:test {} []"));
        write(repo, "package.json", "{\"scripts\":{\"test\":\"node --import ./setup.mjs --test --test-reporter=spec 'test/*.js'\"}}");
        check("node scripts: node's runner keeps what is loaded first", OldBugs.runner(repo, "test/own.js").equals("node:test {} [--import, ./setup.mjs]"));
        write(repo, "package.json", "{\"scripts\":{\"test\":\"tsx --test $FILES; tsx --test\"}}");
        check("node scripts: a command with a shell variable is not read", OldBugs.runner(repo, "test/own.js").equals("node:test {} [--import, tsx]"));
    }
}
