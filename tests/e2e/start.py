"""The small start as a person meets it: the report on old bugs, and files that go in and come out again. Needs a JDK, git and node.

  python3 -I packaging/start.py && python3 -I tests/e2e/start.py dist/sdlc.jar [folder with node_modules/mocha]
"""
import hashlib
import json
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MARKERS = ("SDLC_AGENT", "CLAUDECODE", "CLAUDE_CODE_ENTRYPOINT", "CODEX_THREAD_ID", "CODEX_SANDBOX", "CODEX_CLI", "AI_AGENT", "COPILOT_AGENT", "COPILOT_CLI",
           "GITHUB_COPILOT_CLI_MODE", "GEMINI_CLI", "CURSOR_AGENT", "AGENT_CLI")
UNIX = os.name != "nt"


class Bench:
    def __init__(self, jar, work, modules):
        self.jar, self.work, self.modules, self.passed = jar, work, modules, 0
        self.env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_") and k not in (*MARKERS, "CI", "GITHUB_ACTIONS")}
        self.env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull, SDLC_HOME=str(work / "home"))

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
    out = b.sdlc(r)
    b.check("the first command puts old bugs back and says which one no test notices",
            "3 look like a small bug fix, and 1 of them came with a test" in out and "CAUGHT" in out and "by limit.test.js > at the limit" in out
            and f"UNNOTICED  {bare}" in out and "Your tests notice 1 of 2 past fixes. Look at the other one." in out and "a question, not a verdict" in out
            and "1 left out: it changed only comments or types" in out, out)
    b.check("it names the files it would add, adds none without a yes, and leaves the project as it was",
            "5 small files" in out and "Nothing was added" in out and tree(r) == before, out)
    b.check("it names the program by the path it was started with", f'java -jar "{b.jar}" bugs {bare}' in out or f"java -jar {b.jar} bugs {bare}" in out, out)
    b.check("--help behind a command shows the help", "One command, in the root" in b.sdlc(r, "bugs", "--help"))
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
    b.check("a project with no fix says so", "Read 1 commit. None looks like a small bug fix" in out and "no past bug fix to ask about" in out, out)
    b.check("without an answer it offers no files", "small files" not in b.sdlc(e, code=2))
    new = b.work / "no commit"
    b.run(b.work, "git", "init", "-q", "--template=", str(new))
    b.check("a repository without a commit gets a sentence, not git's error", "has no commit yet" in b.sdlc(new, code=3))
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
    os.killpg(p.pid, signal.SIGTERM)  # as Ctrl-C does, but a shell may have switched that signal off for what it runs in the background
    out = p.communicate(timeout=60)[0].decode()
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

    r = b.repo("left behind", {"package.json": script, "src/shop.js": old})
    b.commit(r, "Fix the limit", {"src/shop.js": new})
    b.commit(r, "Add tests", {"test/limit.test.js": NODE + far + "test('writes a folder', () => require('fs').mkdirSync('out'));\n"})
    out = b.sdlc(r, "bugs")
    b.check("a test that fails on its second run whatever the code is does not catch", "UNNOTICED" in out, out)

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


def packages(b):
    r = b.repo("packages", {".gitignore": "node_modules\n", "package.json": '{"scripts":{"test":"node --test"}}\n', "src/shop.js": SHOP.format(">", 0)})
    b.commit(r, "Fix the limit", {"src/shop.js": SHOP.format(">=", 0), "test/limit.test.js": NODE + "test('at', () => { assert.equal(shop.free(50), true); require('fs').rmSync('node_modules', { recursive: true, force: true }); });\n"})
    mine = r / "node_modules/mine/index.js"
    mine.parent.mkdir(parents=True)
    mine.write_text("1\n")
    out = b.sdlc(r, "bugs")
    return "CAUGHT" in out and mine.is_file()


def own_text(b):
    """What a team had before is back afterwards, byte for byte, also where it is not in this program's form."""
    names = [p.name for p in (ROOT / "packaging/start/features").iterdir()]
    r = b.repo("own", {"AGENTS.md": "", ".gitignore": "x", ".claude/settings.json": '{ "hooks": {},\n    "permissions": {"allow": ["Bash(ls)"]}, "x": 1.0 }'})
    before = tree(r)
    b.sdlc(r, "add", *names)
    b.commit(r, "add the kit", {})
    b.sdlc(r, "remove")
    b.check("an empty file and settings in a team's own form come back as they were", tree(r) == before, b.run(r, "git", "status", "--short"))

    r = b.repo("moved", {"README.md": "x\n"})
    b.sdlc(r, "add", "check")
    text = (r / "AGENTS.md").read_text()
    (r / "AGENTS.md").write_text("Line A\n" + text + "Line B\n")
    b.sdlc(r, "remove")
    b.check("a part moved between two lines leaves both", (r / "AGENTS.md").read_text() == "Line A\nLine B\n")

    r = b.repo("edited", {"README.md": "x\n"})
    b.sdlc(r, "add", "guard")
    with (r / ".agent/sdlc.yml").open("a") as f:
        f.write("# ours\n")
    b.check("the launcher stays while the guard's hooks need it", "guard needs check" in b.sdlc(r, "remove", "check", code=3) and (r / ".agent/bin/sdlc").is_file())
    b.check("changed settings stay, and adding again is no conflict", "here already" in b.sdlc(r, "add", "guard"))

    if UNIX:
        r = b.repo("two names", {"AGENTS.md": "Ours\n"})
        (r / "CLAUDE.md").symlink_to("AGENTS.md")
        b.sdlc(r, "add")
        b.check("CLAUDE.md that is AGENTS.md by another name gets no second part", "@AGENTS.md" not in (r / "AGENTS.md").read_text())
        b.sdlc(r, "remove")
        b.check("and both are as they were", (r / "AGENTS.md").read_text() == "Ours\n" and (r / "CLAUDE.md").is_symlink())

        r = b.repo("windows", {"README.md": "x\n"})
        b.sdlc(r, "add", "guard")
        b.commit(r, "add the kit", {})
        clone = b.work / "windows clone"
        b.run(b.work, "git", "clone", "-q", "-c", "core.autocrlf=true", str(r), str(clone))
        b.check("a clone with Windows line ends runs the launcher", "features" in b.run(clone, "sh", ".agent/bin/sdlc", "help") and "here already" in b.sdlc(clone, "add", "guard"))
        b.sdlc(clone, "remove")
        b.check("and gives the project back", b.run(clone, "git", "ls-files", "--deleted").count("\n") == 9 and [p.name for p in clone.iterdir() if p.name != ".git"] == ["README.md"])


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
    b.check("a test of a workspace sees the old bug in the package beside it", "Your tests notice this past fix" in out, out)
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
    out = b.sdlc(r, "check", "--base", "HEAD~1")
    b.check("check reads Mocha's results too", "1 fails before the change and passes after it" in out and "[Mocha]" in out, out)
    b.commit(r, "More tests", {"test/broken.js": "require('../dist/none');\ndescribe('none', () => { it('x', () => {}); });\n", "test/limit.js": None,
             "test/api.js": "const assert = require('assert');\nconst api = require('../src/sh' + 'op');\ndescribe('api', () => { it('is free', () => assert.equal(api.free(LIMIT), true)); });\n"})
    out = b.sdlc(r, "bugs")
    b.check("a Mocha file that does not load hides no other", "by api.js > api is free" in out, out)


def files(b):
    names = [p.name for p in (ROOT / "packaging/start/features").iterdir()]
    r = b.repo("plain")
    before = tree(r)
    out = b.sdlc(r, "add")
    b.check("add brings 5 files of the small start", sorted(tree(r).keys() - before.keys()) == [".agent/.gitattributes", ".agent/bin/sdlc", ".agent/bin/sdlc.cmd", "AGENTS.md", "CLAUDE.md"]
            and sum(len(v[0]) for k, v in tree(r).items() if k not in before) < 8192, out)
    small = tree(r)
    b.check("add again changes nothing", "All of it is here already" in b.sdlc(r, "add") and tree(r) == small)
    b.sdlc(r, "add", *names)
    b.check("remove gives the project back as it was", b.sdlc(r, "remove") and tree(r) == before)
    b.check("remove again finds nothing", "Nothing of it" in b.sdlc(r, "remove"))

    own = '{\n  "permissions": {\n    "allow": [\n      "Bash(npm test)"\n    ]\n  },\n  "hooks": {\n    "Stop": [\n      {\n        "hooks": [\n          {\n            "type": "command",\n            "command": "true"\n          }\n        ]\n      }\n    ]\n  }\n}\n'
    for label, agents, claude in (("lines that end", "# Ours\n", "Read this.\n"), ("a last line without an end", "# Ours", "Read this."),
                                  ("Windows line ends", "# Ours\r\n\r\nText\r\n", "a\r\nb"), ("an empty line at the end", "# Ours\n\n", "@AGENTS.md\n")):
        r = b.repo("own " + label, {"AGENTS.md": agents, "CLAUDE.md": claude, ".gitignore": "dist", ".claude/settings.json": own, "package.json": "{}"})
        before = tree(r)
        b.sdlc(r, "add", *names)
        there = tree(r)
        kept = there["AGENTS.md"][0].startswith(agents.encode()) and json.loads(there[".claude/settings.json"][0])["hooks"]["Stop"][0] == json.loads(own)["hooks"]["Stop"][0]
        b.sdlc(r, "remove", "lessons")
        b.check(f"a team's own files, {label}: kept, and the same bytes after remove", kept and "lessons.md" not in (r / "AGENTS.md").read_text() and b.sdlc(r, "remove")
                and tree(r) == before)

    r = b.repo("changed")
    b.sdlc(r, "add")
    (r / "AGENTS.md").write_text((r / "AGENTS.md").read_text().replace("Never delete", "Do not delete"))
    out = b.sdlc(r, "remove", code=1)
    b.check("what somebody changed stays, and is named", "kept" in out and "sdlc:check" in out and "Do not delete" in (r / "AGENTS.md").read_text(), out)

    r = b.repo("in the way", {".agent/bin/sdlc": "#!/bin/sh\n", "package.json": "{}"})
    before = tree(r)
    out = b.sdlc(r, "add", code=3)
    b.check("a file in the way: nothing is written", ".agent/bin/sdlc" in out and "Nothing was added" in out and tree(r) == before, out)
    out = b.sdlc(b.repo("ignored", {".gitignore": "bin/\n"}), "add")
    b.check("a launcher that .gitignore hides is named, with the command that stages it", "git add -f .agent/bin/sdlc" in out, out)
    b.check("a wrong name lists the right ones", "check, lessons" in b.sdlc(r, "add", "nothing", code=3))
    for command in (["remove"], ["add", "guard"], ["add", "workflow"]):
        b.check(f"an agent is refused: {' '.join(command)}", "for a person" in b.sdlc(r, *command, code=3, SDLC_AGENT="1"))

    r = b.repo("workflow", {"package.json": "{}"})
    b.sdlc(r, "add", *names)
    before = tree(r)
    b.check("the full workflow asks for a branch of its own first", "installation branch" in b.sdlc(r, "add", "workflow", stdin="2\n", code=3) and tree(r) == before)
    b.run(r, "git", "switch", "-q", "-c", "chore/PAY-1-kit")
    out = b.sdlc(r, "add", "workflow", stdin="2\n:quit\n", code=2)
    b.check("the full workflow starts from the same file, and a cancel puts the small start back", "Cancelled" in out and tree(r) == before, out)


def launcher(b):
    if not UNIX:
        return
    r = b.repo("team")
    b.sdlc(r, "add", "guard")
    sh = ["sh", ".agent/bin/sdlc"]
    call = json.dumps({"tool_name": "Bash", "tool_input": {"command": "git push --force origin HEAD"}})
    b.check("the launcher runs the tool, and the guard refuses a force push", "features" in b.run(r, *sh, "help")
            and "force push" in b.run(r, *sh, "hook", "pre-tool-use", "--for", "claude", stdin=call, code=2))
    calm = json.dumps({"tool_name": "Bash", "tool_input": {"command": "sh .agent/bin/sdlc check"}})
    b.run(r, *sh, "hook", "pre-tool-use", "--for", "claude", stdin=calm)
    empty = str(b.work / "another computer")
    b.check("on a computer without the program it says where to get it, and the guard refuses",
            "Get sdlc.jar from the person" in b.run(r, *sh, "check", code=3, SDLC_HOME=empty)
            and b.run(r, *sh, "hook", "pre-tool-use", stdin=calm, code=2, SDLC_HOME=empty) and b.run(r, *sh, "hook", "stop", SDLC_HOME=empty) is not None)
    file = r / ".agent/bin/sdlc"
    text = file.read_text()
    file.write_text(text.replace("\nurl=\n", f"\nurl={b.jar.as_uri()}\n"))
    b.check("with an address it downloads the program once", "features" in b.run(r, *sh, "help", SDLC_HOME=empty) and len(list(Path(empty).iterdir())) == 1)
    other = b.work / "other.jar"
    other.write_bytes(b"not it")
    file.write_text(text.replace("\nurl=\n", f"\nurl={other.as_uri()}\n"))
    third = str(b.work / "third computer")
    b.check("a download with another checksum is not used", "is not the file this repository expects" in b.run(r, *sh, "check", code=3, SDLC_HOME=third)
            and not list(Path(third).iterdir()))


def folders(b):
    for f in sorted((ROOT / "packaging/start/features").iterdir()):
        about = (f / "about.txt").read_text().splitlines()
        inside = {p.relative_to(f).parts[0] for p in f.rglob("*") if p.is_file()}
        b.check(f"feature {f.name}: about.txt and known folders only", 1 <= len(about) <= 3 and inside <= {"about.txt", "files", "blocks", "merge"}, str(inside))


def main():
    jar = Path(sys.argv[1]).resolve()
    if jar.with_name(jar.name + ".sha256").read_text().split()[0] != hashlib.sha256(jar.read_bytes()).hexdigest():
        raise SystemExit("FAIL checksum")
    modules = Path(sys.argv[2]).resolve() / "node_modules" if len(sys.argv) > 2 else None
    work = Path(tempfile.mkdtemp(prefix="sdlc start ")).resolve()
    try:
        b = Bench(jar, work, modules)
        for part in (folders, files, own_text, launcher, old_bugs, stopped, answers, workspace, mocha):
            part(b)
        print(f"{b.passed} passed" + ("" if modules else ". Mocha was not run: name a folder with node_modules/mocha"))
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main()
