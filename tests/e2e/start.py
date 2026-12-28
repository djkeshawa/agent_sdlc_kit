"""The small start as a person meets it: one command, an answer, and a project that is as it was. Needs a JDK, git and node.

  python3 -I packaging/start.py && python3 -I tests/e2e/start.py dist/sdlc.jar [folder with node_modules/mocha]
"""
import hashlib
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
UNIX = os.name != "nt"


class Bench:
    def __init__(self, jar, work, modules):
        self.jar, self.work, self.modules, self.passed = jar, work, modules, 0
        # As on a person's own computer: without what a CI server sets (GITHUB_BASE_REF, CHANGE_TARGET and the like)
        self.env = {k: v for k, v in os.environ.items() if not k.upper().startswith(("GIT", "SDLC_", "CHANGE_", "BITBUCKET_", "CI"))}
        self.env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull)

    def run(self, repo, *command, code=0, stdin="", **env):
        p = subprocess.run(command, cwd=repo, input=stdin, text=True, encoding="utf-8", env={**self.env, **env}, capture_output=True, timeout=180)
        if p.returncode != code:
            raise SystemExit(f"FAIL {repo.name}: {' '.join(map(str, command))}\nexpected exit {code}, got {p.returncode}\n{(p.stdout + p.stderr)[-3000:]}")
        return p.stdout + p.stderr

    def sdlc(self, repo, *args, **kw):
        return self.run(repo, "java", "-jar", str(self.jar), *args, **kw)

    def check(self, name, ok, shown=""):
        if not ok:
            raise SystemExit(f"FAIL {name}\n{shown}")
        self.passed += 1
        print("PASS", name, flush=True)

    def repo(self, name, files=None):
        root = self.work / name
        root.mkdir()
        self.run(root, "git", "init", "-q", "-b", "main", "--template=")
        self.commit(root, "first", files or {"package.json": '{"name":"x"}\n'})
        return root

    def commit(self, root, subject, files):
        for path, text in files.items():
            if text is None:
                (root / path).unlink()
                continue
            (root / path).parent.mkdir(parents=True, exist_ok=True)
            (root / path).write_bytes(text.encode())
        self.run(root, "git", "add", "-A", "-f")
        self.run(root, "git", "-c", "user.name=x", "-c", "user.email=x@example.invalid", "commit", "-qm", subject)
        return self.run(root, "git", "rev-parse", "--short=12", "HEAD").strip()


def tree(root):
    return {str(p.relative_to(root)): (p.read_bytes(), p.stat().st_mode) for p in root.rglob("*") if p.is_file() and ".git" not in p.relative_to(root).parts}


NODE = "const { test } = require('node:test');\nconst assert = require('node:assert');\nconst shop = require('../src/shop');\n"
SHOP = "// The shp\n\n\n\n\n\nexports.free = (total) => total {0} 50;\n\n\n\n\n\nexports.fee = (express) => express ? {1} : 5;\n"


def old_bugs(b):
    """Three fixes: one with a test that notices, one with none, one called a fix that is a comment."""
    r = b.repo("shop", {"package.json": '{"scripts":{"test":"node --test"}}\n', "src/shop.js": SHOP.format(">", 0),
                        "test/shop.test.js": NODE + "test('fee', () => assert.equal(shop.fee(false), 5));\n"})
    b.commit(r, "Fix free shipping at the limit", {"src/shop.js": SHOP.format(">=", 0),
             "test/limit.test.js": NODE + "test('at the limit', () => assert.equal(shop.free(50), true));\n"})
    bare = b.commit(r, "Fix the fee of express orders", {"src/shop.js": SHOP.format(">=", 9)})
    b.commit(r, "Fix the words on top", {"src/shop.js": SHOP.format(">=", 9).replace("shp", "shop")})
    before = tree(r)
    out = b.sdlc(r, code=1)
    b.check("the first command puts old bugs back and says which one no test notices",
            "3 look like a small bug fix, and 1 of them came with a test" in out and "CAUGHT" in out and "by limit.test.js > at the limit" in out
            and f"UNNOTICED  {bare}" in out and "2 past fixes: 1 noticed, 1 not noticed. Look at the one" in out and "your project as it is now" in out and "a question, not a verdict" in out
            and "1 left out: it changed only comments or types" in out, out)
    b.check("it asks nothing, ends with where to get more, and leaves the project as it was",
            out.rstrip().endswith("agent_sdlc_kit#install-and-try-it") and "(yes/no)" not in out and tree(r) == before, out)
    b.check("it names the program by the path it was started with", f'java -jar "{b.jar}" bugs {bare}' in out or f"java -jar {b.jar} bugs {bare}" in out, out)
    b.check("--help behind a command shows the help", "One command, in the root" in b.sdlc(r, "bugs", "--help") and tree(r) == before)
    b.check("a word it does not know is refused, a command of the kit too", all("is not read here" in b.sdlc(r, w, code=3) for w in ("add", "setup", "--fix")))
    b.check("one commit asked by name: exit 1 while no test notices", f"UNNOTICED  {bare}" in b.sdlc(r, "bugs", bare, code=1))
    (r / "test/fee.test.js").write_text(NODE + "test('express', () => assert.equal(shop.fee(true), 9));\n")
    out = b.sdlc(r, "bugs", bare)
    b.check("a new test that is not committed yet closes the gap", "CAUGHT" in out and "fee.test.js > express" in out, out)

    # A fix whose own test does not pass today cannot be called unnoticed
    (r / "test/limit.test.js").write_text("require('./gone');\nrequire('node:test');\n")
    out = b.sdlc(r, "bugs", "HEAD~2", code=2)
    b.check("no answer where the test that came with the fix does not run", "UNCLEAR" in out and "does not pass here today" in out and "Cannot find module" in out, out)

    e = b.repo("empty")
    out = b.sdlc(e, "bugs", code=2)
    b.check("a project with no fix says so", "Read 1 commit. None looks like a small bug fix" in out and "such as Python, I cannot judge" in out, out)
    b.check("without an answer it offers nothing", "install" not in b.sdlc(e, code=2))
    py = b.repo("python", {"shop.py": "free = 50\n", "test_shop.py": "import shop\n"})
    b.commit(py, "Fix the limit", {"shop.py": "free = 49\n"})
    out = b.sdlc(py, code=2)
    b.check("a Python project is told that it cannot be judged, and is sent nowhere", "such as Python, I cannot judge" in out and "check" not in out, out)
    odd = b.repo("broken test", {"package.json": '{"scripts":{"test":"node --test"}}\n', "src/shop.js": SHOP.format(">", 0), "test/shop.test.js": "const { tes\n"})
    b.commit(odd, "Fix the limit", {"src/shop.js": SHOP.format(">=", 0)})
    out = b.sdlc(odd, code=2)
    b.check("a test file too broken to know is named as the possible reason", "too broken to tell" in out, out)
    new = b.work / "no commit"
    b.run(b.work, "git", "init", "-q", "--template=", str(new))
    b.check("a repository without a commit gets a sentence, not git's error", "has no commit yet" in b.sdlc(new, code=3))
    b.check("in the CI of a pull request it says where to run it", "in a checkout of your own" in b.sdlc(e, code=3, GITHUB_BASE_REF="main"))
    b.check("outside a repository it says what to do", "not a Git repository" in b.sdlc(b.work, code=3))


def stopped(b):
    """Stopped in the middle of a run: no copy is left, no process, and no answer from a test that was only stopped."""
    if not UNIX:
        return
    slow = NODE + "test('slow', async () => { await new Promise((r) => setTimeout(r, 60000)); assert.equal(shop.free(99), true); });\n"
    r = b.repo("stopped", {"package.json": '{"scripts":{"test":"node --test"}}\n', "src/shop.js": SHOP.format(">", 0), "test/shop.test.js": slow})
    b.commit(r, "Fix the limit", {"src/shop.js": SHOP.format(">=", 0)})
    before, temp = tree(r), b.work / "temp"
    temp.mkdir()
    p = subprocess.Popen(["java", f"-Djava.io.tmpdir={temp}", "-jar", str(b.jar)], cwd=r, env=b.env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, start_new_session=True)
    running = []
    for _ in range(600):
        running = list(temp.glob("sdlc-node*"))
        if running or p.poll() is not None:
            break
        time.sleep(0.1)
    time.sleep(1)
    os.kill(p.pid, signal.SIGTERM)  # and not its group, as Ctrl-C would: the program has to end what it started
    out = p.communicate(timeout=60)[0].decode()
    left = True
    for _ in range(50):
        try:
            os.killpg(p.pid, 0)
        except (ProcessLookupError, PermissionError):  # the second on a Mac, where only ended ones are left
            left = False
            break
        time.sleep(0.1)
    if left:
        os.killpg(p.pid, signal.SIGKILL)
    b.check("a stop ends the tests that it started", running and not left)
    b.check("a stop while the tests run leaves no copy and the project as it was", running and not list(temp.glob("sdlc-*")) and tree(r) == before, str(list(temp.iterdir())))
    b.check("and says nothing of a test that was only stopped", "CAUGHT" not in out and "UNNOTICED" not in out, out)


def answers(b):
    """Tests that notice in another way than by one red assertion, and tests that seem to."""
    script = '{"scripts":{"test":"node --test"}}\n'
    far = "test('far', () => assert.equal(shop.free(99), true));\n"
    old, new = "exports.free = (total) => total > 50;\n", "exports.free = (total) => total >= 50;\n"
    cases = {
        "a file that no longer loads": ("throw new Error('no shop');\n", old, NODE + far, "limit.test.js, which no longer runs"),
        "a hook that throws": ("exports.open = () => { throw new Error('boom'); };\n", "exports.open = () => 1;\n",
                               "const { before, it, describe } = require('node:test');\ndescribe('big', () => { let d; before(() => { d = require('../src/shop').open(); }); it('opens', () => require('assert').equal(d, 1)); });\n",
                               "limit.test.js > big > opens"),
        "a run that ends halfway": ("exports.free = () => process.exit(1);\n", new, NODE + "test('first', () => {});\n" + far, "limit.test.js, which no longer runs"),
        "a test defined by a helper": (old, new, NODE + far + "require('./helpers/cases')('at the limit', () => shop.free(50));\n", "limit.test.js > at the limit"),
    }
    helper = "module.exports = (name, f) => require('node:test')(name, () => require('assert').equal(f(), true));\n"
    for name, (bad, good, test, by) in cases.items():
        r = b.repo(name, {"package.json": script, "src/shop.js": bad, "test/helpers/cases.js": helper})
        b.commit(r, "Fix the shop", {"src/shop.js": good, "test/limit.test.js": test})
        out = b.sdlc(r, "bugs")
        b.check(f"caught by {name}", "CAUGHT" in out and by in out, out)

    r = b.repo("left behind", {"package.json": script, "src/shop.js": old, ".gitignore": "node_modules\n", "node_modules/plain/index.js": "\n"})
    b.commit(r, "Fix the limit", {"src/shop.js": new})
    b.commit(r, "Add tests", {"test/limit.test.js": NODE + far + "test('writes a folder', () => require('fs').mkdirSync('node_modules/ran'));\n"})
    out = b.sdlc(r, "bugs", code=2)
    b.check("a test that fails on its second run whatever the code is, as it changed a package, does not catch", "UNCLEAR" in out and "fails now and then" in out, out)

    r = b.repo("settings", {"package.json": script, "src/limits.json": '{"limit":51}\n', "src/shop.js": "const l = require('./limits.json').limit;\nexports.free = (total) => total >= l;\n"})
    b.commit(r, "Fix the limit", {"src/limits.json": '{"limit":50}\n', "src/shop.js": "const { limit } = require('./limits.json');\nexports.free = (total) => total >= limit;\n",
                                  "test/limit.test.js": NODE + "test('at the limit', () => assert.equal(shop.free(50), true));\n"})
    out = b.sdlc(r, "bugs")
    b.check("the settings that a fix changed come out with it", "CAUGHT" in out, out)
    b.commit(r, "Fix the shop", {"package.json": script.replace("}}", '},"version":"2.0.0"}'), "src/shop.js": "const { limit } = require('./limits.json');\nexports.free = (total) => Number(total) >= limit;\n"})
    out = b.sdlc(r, "bugs", "HEAD", code=2)
    b.check("where only a part can come out, nobody is said to miss it", "UNCLEAR" in out and "package.json stays as it is today" in out, out)
    b.check("--build takes no install", "Leave the install out" in b.sdlc(r, "bugs", "--build", "npm ci && npm run build", code=3))
    b.check("the project's packages survive a build that empties the copy's", packages(b))
    folders(b)


def folders(b):
    """Started by `npm run`, the environment names the project in many ways. What is written there lands in the copy."""
    r = b.repo("folders", {".gitignore": "node_modules\n", "package.json": '{"scripts":{"test":"node --test"}}\n', "src/shop.js": SHOP.format(">", 0)})
    names = "'PWD', 'OLDPWD', 'INIT_CWD', 'npm_config_local_prefix', 'GIT_DIR', 'GIT_WORK_TREE', 'GIT_INDEX_FILE', 'GIT_PREFIX'"
    b.commit(r, "Fix the limit", {"src/shop.js": SHOP.format(">=", 0), "test/limit.test.js": f"for (const k of [{names}]) if (process.env[k]) require('fs').writeFileSync(process.env[k] + (k === 'GIT_INDEX_FILE' ? '.' : '/') + k, 'x');\n"
             + NODE.replace("'../src/shop'", "process.env.PWD + '/src/shop'") + "test('at the limit', () => assert.equal(shop.free(50), true));\n"})
    env = dict(PWD=str(r), OLDPWD=str(r), INIT_CWD=str(r), npm_config_local_prefix=str(r), npm_package_json=str(r / "package.json"),
               GIT_DIR=str(r / ".git"), GIT_WORK_TREE=str(r), GIT_INDEX_FILE=str(r / ".git/index"))  # Git's own, as in a hook
    build = ()
    if UNIX:
        tool = r / "node_modules/.bin/generate"
        tool.parent.mkdir(parents=True)
        tool.write_text('#!/bin/sh\necho x > "$(dirname "$0")/../client.js"\n')
        tool.chmod(0o755)
        env["PATH"], build = f"{tool.parent}{os.pathsep}{b.env['PATH']}", ("--build", "generate")
    before, named = tree(r), [r / ".git/GIT_DIR", r / ".git/index.GIT_INDEX_FILE"]
    out = b.sdlc(r, "bugs", *build, **env)
    b.check("a test that finds the project by the names of the environment, Git's too, sees the old bug", "by limit.test.js > at the limit" in out, out)
    b.check("and neither it nor a tool on the PATH of npm run writes into the project", tree(r) == before and not any(p.exists() for p in named), str(set(tree(r)) ^ set(before)))
    b.run(r, "git", "switch", "-qc", "work")
    out = b.run(r, "java", "-cp", str(b.jar), "sdlc.Main", "check", "--base", "HEAD~1", **env)
    b.check("nor does that hold for check alone", "1 fails before the change and passes after it" in out and {k: v for k, v in tree(r).items() if not k.startswith(".sdlc")} == before
            and not any(p.exists() for p in named), out)

    if sys.platform == "linux":
        b.commit(r, "Fix the words", {"docs/\u65e5\u672c.md": "x\n"})
        (r / "node_modules/\u65e5\u672c.js").write_text("x\n")
        b.check("names that the encoding of the computer cannot say stop nothing", "CAUGHT" in b.sdlc(r, "bugs", LC_ALL="C"))
    shallow = b.work / "shallow"
    b.run(b.work, "git", "clone", "-q", "--depth", "1", r.as_uri(), str(shallow))
    b.check("a shallow clone says how to get the rest", "git fetch --unshallow" in b.sdlc(shallow, "bugs", "HEAD", code=2) and "git fetch --unshallow" in b.sdlc(shallow, code=2))
    if UNIX:
        b.check("a folder of another user is not called no repository", "belongs to another user" in b.sdlc(r, code=3, GIT_TEST_ASSUME_DIFFERENT_OWNER="1"))


def rebased(b):
    """`git rebase -x` names the real repository to what it runs. A test that commits in a repository of its own must not reach it."""
    commits = ("const { execFileSync } = require('child_process'), fs = require('fs'), dir = fs.mkdtempSync(require('os').tmpdir() + '/own-');\n"
               "const git = (...a) => execFileSync('git', ['-c', 'user.name=x', '-c', 'user.email=x@example.invalid', ...a], { cwd: dir, stdio: 'ignore' });\n"
               "test('commits', () => { git('init', '-q'); git('commit', '-q', '--allow-empty', '-m', 'BY A TEST'); fs.rmSync(dir, { recursive: true }); });\n")
    r = b.repo("rebased", {"package.json": '{"scripts":{"test":"node --test"}}\n', "src/shop.js": SHOP.format(">", 0)})
    b.commit(r, "Fix the limit", {"src/shop.js": SHOP.format(">=", 0), "test/limit.test.js": NODE + commits + "test('at the limit', () => assert.equal(shop.free(50), true));\n"})
    out = b.run(r, "git", "-c", "user.name=x", "-c", "user.email=x@example.invalid", "rebase", "-q", "-x", f'java -jar "{b.jar}"', "HEAD~1")
    log = b.run(r, "git", "log", "--all", "--format=%s")
    b.check("run by git rebase, a test that commits does so in its own repository", "CAUGHT" in out and log.split("\n")[:2] == ["Fix the limit", "first"], out + log)


def packages(b):
    r = b.repo("packages", {".gitignore": "node_modules\n", "package.json": '{"scripts":{"test":"node --test"}}\n', "src/shop.js": SHOP.format(">", 0)})
    b.commit(r, "Fix the limit", {"src/shop.js": SHOP.format(">=", 0), "test/limit.test.js": NODE + "test('at', () => { assert.equal(shop.free(50), true); require('fs').rmSync('node_modules', { recursive: true, force: true }); });\n"})
    mine = r / "node_modules/mine/index.js"
    mine.parent.mkdir(parents=True)
    mine.write_text("1\n")
    out = b.sdlc(r, "bugs")
    return "CAUGHT" in out and mine.is_file()


def workspace(b):
    """A package of the repository itself, reached through node_modules, is the copy's and not the checkout's."""
    text = "exports.free = (total) => total {} 50;\n"
    r = b.repo("space", {".gitignore": "node_modules\n", "package.json": '{"workspaces":["lib","app"]}\n', "lib/package.json": '{"name":"lib","main":"index.js"}\n',
                         "app/package.json": '{"name":"app","scripts":{"test":"node --test"}}\n', "lib/index.js": text.format(">"),
                         "app/test/app.test.js": "require('node:test')('at', () => require('node:assert').equal(require('lib').free(50), true));\n"})
    b.commit(r, "Fix the limit", {"lib/index.js": text.format(">=")})
    (r / "node_modules").mkdir()
    try:
        (r / "node_modules/lib").symlink_to(Path("../lib"), target_is_directory=True)
    except OSError:
        return
    out = b.sdlc(r, "bugs")
    b.check("a test of a workspace sees the old bug in the package beside it", "1 past fix: 1 noticed" in out, out)
    b.commit(r, "Add a test to lib", {"lib/test/index.test.js": "require('node:test')('far', () => require('node:assert').equal(require('../index').free(99), true));\n"})
    out = b.sdlc(r, "bugs")
    b.check("the tests of the other packages are asked too", "app.test.js > at" in out, out)


def mocha(b):
    if not b.modules:
        return
    r = b.repo("mocha", {".gitignore": "node_modules\n", "package.json": '{"scripts":{"test":"mocha -r ./test/support/env test"},"devDependencies":{"mocha":"*"}}\n',
                         "src/shop.js": SHOP.format(">", 0), "test/support/env.js": "global.LIMIT = 50;\n",
                         "test/shop.js": "const assert = require('assert');\ndescribe('shop', () => { it('is free', () => assert.equal(require('../src/shop').free(LIMIT + 1), true)); });\n"})
    b.commit(r, "Fix free shipping at the limit", {"src/shop.js": SHOP.format(">=", 0),
             "test/limit.js": "const assert = require('assert');\ndescribe('limit', () => { it('is free', () => assert.equal(require('../src/shop').free(LIMIT), true)); });\n"})
    b.check("without its packages it says what is missing", "Mocha is not installed. Install the project's packages first" in b.sdlc(r, "bugs", code=2))
    (r / "node_modules").symlink_to(b.modules, target_is_directory=True)
    out = b.sdlc(r, "bugs")
    b.check("Mocha, with the file its own script loads first", "by limit.js > limit is free" in out, out)
    b.run(r, "git", "switch", "-qc", "work")
    out = b.run(r, "java", "-cp", str(b.jar), "sdlc.Main", "check", "--base", "HEAD~1")
    b.check("check reads Mocha's results too", "1 fails before the change and passes after it" in out and "[Mocha]" in out, out)
    b.commit(r, "More tests", {"test/broken.js": "require('../dist/none');\ndescribe('none', () => { it('x', () => {}); });\n", "test/limit.js": None,
             "test/api.js": "const assert = require('assert');\nconst api = require('../src/sh' + 'op');\ndescribe('api', () => { it('is free', () => assert.equal(api.free(LIMIT), true)); });\n"})
    out = b.sdlc(r, "bugs")
    b.check("a Mocha file that does not load hides no other", "by api.js > api is free" in out, out)


def main():
    jar = Path(sys.argv[1]).resolve()
    if jar.with_name(jar.name + ".sha256").read_text().split()[0] != hashlib.sha256(jar.read_bytes()).hexdigest():
        raise SystemExit("FAIL checksum")
    modules = Path(sys.argv[2]).resolve() / "node_modules" if len(sys.argv) > 2 else None
    work = Path(tempfile.mkdtemp(prefix="sdlc start ")).resolve()
    try:
        b = Bench(jar, work, modules)
        for part in (old_bugs, stopped, answers, rebased, workspace, mocha):
            part(b)
        print(f"{b.passed} passed" + ("" if modules else ". Mocha was not run: name a folder with node_modules/mocha"))
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main()
