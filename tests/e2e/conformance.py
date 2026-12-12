#!/usr/bin/env python3
"""Replays the conformance cases of spec/conformance/ against the kit's own verifier.

    python3 tests/e2e/conformance.py [--cases DIR] [--template DIR] [--work DIR] [--keep]
    python3 tests/e2e/conformance.py --runs [--node-modules DIR] [...]

Each case is a folder: base/ (the files before the change), change/ (the files after it), and
case.json (the mandate, the approval, and the verdict a verifier must give). For each case this
builds a git repository in a scratch folder by the steps of spec/conformance/README.md, approves
the mandate through `sdlc mandate approve` at a pseudo terminal where the case says so, runs
`sdlc check --mandate`, and compares the scope, the five obligations and the exit code with
case.json.

Without --runs it replays the cases that run no test, with `--no-run`, and runs `sdlc mandate
check` on each file of spec/examples; the last lines are `N/M examples pass sdlc mandate check`
and `N/M conformance cases passed`. With --runs it replays the cases that run tests, each with
the runner it names: Maven is `mvn` on the PATH, Gradle is `gradle` on the PATH, Vitest is node
on the PATH with the node_modules folder of --node-modules (it holds vitest). A case whose runner is not there is
NOT RUN, never passed; the last line is `N/M conformance runs passed`, after
`K conformance runs not run: ...` when K > 0. A case.json that cannot be read fails both.

Exit code 0 only when every case of the set (and every example) passed, and spec/conformance
holds at least as many cases of the set as verify/conformance-count.txt (verify/
conformance-runs-count.txt with --runs) asks for; 2 when none failed but one was not run; 1
otherwise. Needs a JDK 17+, git 2.32+ and Python 3 on Linux or macOS (a pseudo terminal).
"""
import argparse
import json
import os
import re
import select
import shutil
import subprocess
import sys
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SPEC = ROOT / "spec" / "mandate-v0.md"
CASES = ROOT / "spec" / "conformance"
EXAMPLES = ROOT / "spec" / "examples"
COUNT = ROOT / "verify" / "conformance-count.txt"
RUNS_COUNT = ROOT / "verify" / "conformance-runs-count.txt"

SCOPES = ("INSIDE", "AMENDED", "OUTSIDE")
RESULTS = ("satisfied", "violated", "unknown", "not run")
APPROVALS = ("none", "as-it-is", "then-edited")
PARTS = ("base", "change", "later", "uncommitted", "case.json")
TOP = {"title": str, "shows": str, "spec": list, "mandate": str, "approval": str, "runTests": bool, "runner": str, "delete": list, "alsoApproved": list, "links": dict,
       "packages": dict, "installed": dict, "nestedPackages": dict, "expect": dict}
TOP_OPTIONAL = {"runner", "delete", "alsoApproved", "links", "packages", "installed", "nestedPackages"}
PACKAGE = re.compile(r"(@[a-z0-9][a-z0-9._-]*/)?[a-z0-9][a-z0-9._-]*")
LISTS = ("delete", "alsoApproved")
# the runners a case with runTests may name, and the files of its project that each needs in base/: a file that each pattern matches.
# Gradle's settings file is at the root, so that Gradle does not look above the repository for one; its build files may be in its projects.
RUNNERS = {"maven": ((re.compile(r"pom\.xml"), "pom.xml"),), "vitest": ((re.compile(r"package\.json"), "package.json"),),
           "gradle": ((re.compile(r"settings\.gradle(\.kts)?"), "settings.gradle or settings.gradle.kts at its root"),
                      (re.compile(r"(.*/)?build\.gradle(\.kts)?"), "build.gradle or build.gradle.kts"))}
EXPECT = {"scope": str, "outside": list, "obligations": dict, "exit": int, "sensitive": int}
OBLIGATIONS = ("1", "2", "3", "4", "5")
# the spec lets one obligation be no part of the verdict: 4, when the mandate has no mustStayTrue
ABSENT = "absent"
# where the spec says each obligation's fact comes from
SOURCE = {"1": "independent", "2": "independent", "3": "candidate-influenced", "4": "candidate-influenced", "5": "candidate-influenced"}
# sentences of the spec that every case relies on, so no case needs to cite them
EVERY_CASE = (
    "The mandate's own file is not counted as part of the change.",
    "An obligation is `not run` when the verifier was asked to run no test.",
    "Each line is `satisfied`, `violated`, `unknown` or `not run`, and says where the fact comes from: *independent* (read from git alone) or "
    "*candidate-influenced* (the result of running the change's own build).",
    "Exit code, for a mandate that was judged: 1 when scope is `OUTSIDE` or any obligation is `violated`; 0 otherwise.",
)
CASE_NAME = re.compile(r"[a-z0-9][a-z0-9-]*")
MANDATE_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
MANDATES = "docs/mandates"
FAILS_IF = "the change does something its mandate does not allow"


def git_env(scratch):
    """The caller's shell must not reach the replay: GIT_DIR would make git work in another repository, a global excludes
    file or autocrlf setting would change what a case's repository holds, and a base branch of a pull request build would
    make the tool compare with another branch. The tool needs nothing of HOME for these commands (Java takes its user.home
    from the system, not from HOME), and HOME is kept."""
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_") and k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET")}
    (scratch / "gitconfig").write_text("")
    (scratch / "xdg").mkdir(exist_ok=True)
    env.update(GIT_CONFIG_GLOBAL=str(scratch / "gitconfig"), GIT_CONFIG_SYSTEM=os.devnull, GIT_CONFIG_NOSYSTEM="1", XDG_CONFIG_HOME=str(scratch / "xdg"))
    return env


ENV = {}


class Broken(Exception):
    """A case that is not complete or not valid: the replay fails on it, as a typo must not make a case test nothing."""


def no_duplicates(pairs):
    seen = {}
    for k, v in pairs:
        if k in seen:
            raise Broken("case.json: the key %r appears twice" % k)
        seen[k] = v
    return seen


def words(text):
    return " ".join(text.split())


def spec_units(markdown):
    """The sentences and the table cells of the spec, each with its whitespace made single. A sentence ends with . ! or ?
    and a space; a table cell is the text between two | of a table row. Code blocks hold none."""
    units, para, code = set(), [], False

    def flush():
        if para:
            add(" ".join(para))
            para.clear()

    def add(text):
        text = words(text)
        if text:
            units.add(text)
            units.update(s for s in re.split(r"(?<=[.!?])\s+", text) if s)

    for line in markdown.splitlines():
        s = line.strip()
        if s.startswith("```"):
            flush()
            code = not code
        elif code:
            continue
        elif s.startswith("|"):
            flush()
            for cell in s.strip("|").split("|"):
                add(cell)
        elif not s or re.match(r"(#+|-|\d+\.)\s", s):
            flush()
            if s:
                para.append(re.sub(r"^(#+|-|\d+\.)\s+", "", s))
        else:
            para.append(s)
    flush()
    return units


def exact(value, kind):
    """JSON types, strictly: true is not the number 1, and 0.0 is not 0."""
    return type(value) is kind


def safe_rel(p):
    parts = p.split("/")
    return bool(p) and not p.startswith("/") and "\\" not in p and all(x not in ("", ".", "..") for x in parts)


def plain_files(folder):
    """Refuses what the hand steps and this script would copy differently: a link, and a .git entry, anywhere in a case."""
    for dirpath, dirnames, filenames in os.walk(folder, followlinks=False):
        for name in dirnames + filenames:
            p = Path(dirpath) / name
            rel = p.relative_to(folder).as_posix()
            if p.is_symlink():
                raise Broken("%s is a link: a case holds plain files only" % rel)
            if name == ".git":
                raise Broken("%s: a case holds no .git" % rel)
            if not p.is_dir() and not p.is_file():
                raise Broken("%s is not a plain file" % rel)


def read_case(folder, units):
    """case.json, checked strictly against the format of spec/conformance/README.md."""
    if not CASE_NAME.fullmatch(folder.name):
        raise Broken("the name of a case is lower-case letters, digits and -")
    plain_files(folder)
    for part in sorted(p.name for p in folder.iterdir()):
        if part not in PARTS:
            raise Broken("%s is not part of a case (only %s are)" % (part, ", ".join(PARTS)))
    if not (folder / "case.json").is_file():
        raise Broken("case.json is missing")
    if not (folder / "base").is_dir():
        raise Broken("base/ is missing")
    for part in ("later", "uncommitted"):
        if (folder / part).exists() and not files(folder / part):
            raise Broken("%s/ holds no file" % part)
    try:
        case = json.loads((folder / "case.json").read_text(encoding="utf-8"), object_pairs_hook=no_duplicates)
    except ValueError as e:
        raise Broken("case.json is not JSON: %s" % e) from e
    if not exact(case, dict):
        raise Broken("case.json must hold one object")
    typed(case, TOP, TOP_OPTIONAL, "")
    for key in ("title", "shows"):
        if not case[key].strip():
            raise Broken("case.json: %s must not be empty" % key)
    quotes = case["spec"]
    if not quotes or not all(exact(q, str) and q.strip() for q in quotes):
        raise Broken("case.json: spec must be a list of one or more sentences of spec/mandate-v0.md")
    for q in quotes:
        if words(q) not in units:
            raise Broken("case.json: %r is not a whole sentence or a whole table cell of spec/mandate-v0.md" % q)
    if not MANDATE_ID.fullmatch(case["mandate"]):
        raise Broken("case.json: mandate must be a mandate id")
    if case["approval"] not in APPROVALS:
        raise Broken("case.json: approval must be one of %s, not %r" % (", ".join(APPROVALS), case["approval"]))
    project(folder, case)
    for key in LISTS:
        if key in case and (not case[key] or not all(exact(p, str) for p in case[key])):
            raise Broken("case.json: %s must be a list of one or more texts" % key)
    delete = case.get("delete", [])
    for p in delete:
        if not safe_rel(p) or not (folder / "base" / p).is_file():
            raise Broken("case.json: delete names %r, which is not a file of base/" % p)
        if (folder / "change" / p).exists():
            raise Broken("case.json: %r is both deleted and in change/" % p)
    changed = files(folder / "change")
    for rel in changed:
        if (folder / "base" / rel).is_file() and (folder / "base" / rel).read_bytes() == (folder / "change" / rel).read_bytes():
            raise Broken("change/%s is the same as base/%s: it changes nothing" % (rel, rel))
    if not changed and not delete:
        raise Broken("the case changes nothing: change/ is missing or empty, and nothing is deleted")
    own = "%s/%s.json" % (MANDATES, case["mandate"])
    in_base, in_change = (folder / "base" / own).is_file(), (folder / "change" / own).is_file()
    if not in_base and not in_change or own in delete:
        raise Broken("the mandate %s is neither in base/ nor in change/" % own)
    if case["approval"] == "then-edited" and not (in_base and in_change):
        raise Broken("approval then-edited needs the mandate in base/ (approved) and in change/ (the edit)")
    links = case.get("links", {})
    if "links" in case and not links:
        raise Broken("case.json: links must name one or more links")
    for rel, target in links.items():
        if not safe_rel(rel) or (folder / "base" / rel).exists() or (folder / "change" / rel).exists():
            raise Broken("case.json: links names %r, which is not a new path of base/" % rel)
        if not exact(target, str) or not target or target.startswith("/") or "\\" in target:
            raise Broken("case.json: the link %r must lead to a relative path" % rel)
    for other in case.get("alsoApproved", []):
        if other == case["mandate"] or not MANDATE_ID.fullmatch(other) or not (folder / "base" / MANDATES / (other + ".json")).is_file():
            raise Broken("case.json: alsoApproved names %r, which is not another mandate of base/" % other)

    exp = case["expect"]
    typed(exp, EXPECT, {"sensitive"}, "expect.")
    if exp["scope"] not in SCOPES:
        raise Broken("case.json: expect.scope must be one of %s, not %r" % (", ".join(SCOPES), exp["scope"]))
    if not all(exact(p, str) for p in exp["outside"]):
        raise Broken("case.json: expect.outside must be a list of paths")
    if bool(exp["outside"]) != (exp["scope"] == "OUTSIDE"):
        raise Broken("case.json: expect.outside lists files exactly when expect.scope is OUTSIDE")
    obl = exp["obligations"]
    if sorted(obl) != list(OBLIGATIONS):
        raise Broken("case.json: expect.obligations must have exactly the keys 1 to 5, not %s" % sorted(obl))
    for k in OBLIGATIONS:
        if not exact(obl[k], str) or obl[k] not in RESULTS and not (k == "4" and obl[k] == ABSENT):
            raise Broken("case.json: obligation %s must be one of %s%s, not %r" % (k, ", ".join(RESULTS), " or absent" if k == "4" else "", obl[k]))
    not_run = [k for k in OBLIGATIONS if obl[k] == "not run"]
    if case["runTests"] and not_run:
        raise Broken("case.json: runTests is true, so no obligation is not run, but %s %s" % (" and ".join(not_run), "is" if len(not_run) == 1 else "are"))
    if not case["runTests"] and any(obl[k] not in ("not run", ABSENT) for k in ("3", "4", "5")):
        raise Broken("case.json: runTests is false, so obligations 3 to 5 are not run (4 may be absent)")
    if "sensitive" in exp and (exp["sensitive"] < 0 or not case["runTests"] or obl["2"] == "violated"):
        raise Broken("case.json: expect.sensitive is a number of tests, 0 or more, and only for a case that runs tests with its build unchanged")
    if exp["exit"] not in (0, 1):
        raise Broken("case.json: expect.exit must be 0 or 1")
    forced = exp["scope"] == "OUTSIDE" or "violated" in obl.values()
    if exp["exit"] != (1 if forced else 0):
        raise Broken("case.json: expect.exit %d is not what the spec's rule gives for this verdict (1 for OUTSIDE or a violated obligation, else 0)" % exp["exit"])
    return case


def project(folder, case):
    """A case that runs tests names its runner and holds the project that runner builds; one that runs none names no runner."""
    if not case["runTests"]:
        if "runner" in case:
            raise Broken("case.json: runner is only for a case whose runTests is true")
        return
    runner = case.get("runner")
    if runner not in RUNNERS:
        raise Broken("case.json: runTests is true, so runner must be one of %s, not %r" % (", ".join(RUNNERS), runner))
    held = files(folder / "base")
    for pattern, said in RUNNERS[runner]:
        if not any(pattern.fullmatch(rel) for rel in held):
            raise Broken("runner %s needs the project's %s in base/: the case holds no project to run" % (runner, said))
    if runner == "vitest":
        try:
            pkg = json.loads((folder / "base" / "package.json").read_text(encoding="utf-8"))
        except ValueError as e:
            raise Broken("base/package.json is not JSON: %s" % e) from e
        if not any(isinstance(pkg.get(k), dict) and "vitest" in pkg[k] for k in ("dependencies", "devDependencies")):
            raise Broken("runner vitest needs base/package.json to name vitest among its dependencies")
    if "packages" in case:
        if runner != "vitest" or not case["packages"]:
            raise Broken("case.json: packages names one or more packages of the repository, and only for a case whose runner is vitest")
        for name, rel in case["packages"].items():
            if not PACKAGE.fullmatch(name) or not exact(rel, str) or not safe_rel(rel) or not (folder / "base" / rel / "package.json").is_file():
                raise Broken("case.json: packages links %r to %r, which is not a folder of base/ with a package.json" % (name, rel))
    if "nestedPackages" in case:
        if runner != "vitest" or not case["nestedPackages"]:
            raise Broken("case.json: nestedPackages names folders below the top with packages of the repository, and only for a case whose runner is vitest")
        for under, links in case["nestedPackages"].items():
            if not exact(under, str) or not safe_rel(under) or "node_modules" in under.split("/") or not (folder / "base" / under).is_dir() \
                    or not exact(links, dict) or not links:
                raise Broken("case.json: nestedPackages names %r, which is not a folder of base/ outside node_modules with one or more packages" % (under,))
            for name, rel in links.items():
                if exact(rel, dict) and PACKAGE.fullmatch(name) and rel and all(exact(f, str) and safe_rel(f) and exact(t, str) for f, t in rel.items()):
                    continue
                if not PACKAGE.fullmatch(name) or not exact(rel, str) or not safe_rel(rel) or not (folder / "base" / rel / "package.json").is_file():
                    raise Broken("case.json: nestedPackages links %r in %r to %r, which is neither a folder of base/ with a package.json nor the files of an "
                                 "installed copy" % (name, under, rel))
    if "installed" in case:
        if not ("packages" in case or "nestedPackages" in case) or not case["installed"]:
            raise Broken("case.json: installed names files of an installed package, and only for a case with packages or nestedPackages, whose node_modules is its own")
        for rel, text in case["installed"].items():
            if not exact(rel, str) or not safe_rel(rel) or not exact(text, str):
                raise Broken("case.json: installed writes %r, which is not a path inside node_modules with text" % (rel,))
    if not [rel for rel in files(folder / "base") + files(folder / "change") if TEST_FILE[runner].fullmatch(rel)]:
        raise Broken("runner %s needs a test file in base/ or change/ (%s)" % (runner, TEST_FILE[runner].pattern))


TEST_FILE = {"maven": re.compile(r"(.*/)?src/test/java/.*\.java"), "gradle": re.compile(r"(.*/)?src/test/java/.*\.java"), "vitest": re.compile(r".*\.(test|spec)\.[cm]?[jt]sx?")}


def typed(obj, shape, optional, where):
    unknown = sorted(set(obj) - set(shape))
    if unknown:
        raise Broken("case.json: unknown key %s" % ", ".join(repr(where + k) for k in unknown))
    missing = sorted(set(shape) - set(obj) - optional)
    if missing:
        raise Broken("case.json: missing key %s" % ", ".join(repr(where + k) for k in missing))
    for k, kind in shape.items():
        if k in obj and not exact(obj[k], kind):
            raise Broken("case.json: %s%s must be %s" % (where, k, {str: "a text", list: "a list", dict: "an object", bool: "true or false", int: "a whole number"}[kind]))


def files(top):
    """The files under top, as paths relative to it, with / between folders."""
    if not top.is_dir():
        return []
    return sorted(p.relative_to(top).as_posix() for p in top.rglob("*") if p.is_file())


def overlay(src, repo):
    for rel in files(src):
        dest = repo / rel
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src / rel, dest)


def git(repo, *args):
    r = subprocess.run(["git", "-c", "core.hooksPath=" + os.devnull, "-c", "commit.gpgsign=false", *args], cwd=repo, capture_output=True, text=True, env=ENV)
    if r.returncode != 0:
        raise RuntimeError("git %s: %s" % (" ".join(args), r.stderr.strip()))
    return r.stdout


def approve(tool, repo, mandate):
    """`sdlc mandate approve` reads its answers from a terminal only, so it gets one: a pseudo terminal. The answers: a
    failsIf sentence, the first scenario as the one that covers it, and the id."""
    import pty

    answers = [(b"this change fails if ... ", FAILS_IF), (b"Number: ", "1"), (b"(anything else cancels): ", mandate)]
    master, slave = pty.openpty()
    p = subprocess.Popen(tool + ["mandate", "approve", mandate], cwd=repo, stdin=slave, stdout=slave, stderr=slave, env=ENV, close_fds=True)
    os.close(slave)
    seen = b""
    end = time.monotonic() + 120
    try:
        while time.monotonic() < end:
            ready, _, _ = select.select([master], [], [], 1)
            if not ready:
                if p.poll() is not None:
                    break
                continue
            try:
                chunk = os.read(master, 4096)
            except OSError:  # Linux: the other end closed
                break
            if not chunk:  # macOS
                break
            seen += chunk
            if answers and seen.rstrip(b" ").endswith(answers[0][0].rstrip(b" ")):
                os.write(master, answers.pop(0)[1].encode() + b"\n")
    finally:
        os.close(master)
        try:
            p.wait(timeout=10)
        except subprocess.TimeoutExpired:
            p.kill()
            p.wait()
    text = seen.decode("utf-8", "replace").replace("\r\n", "\n")
    if p.returncode != 0 or answers or "Approved by you" not in text:
        raise RuntimeError("the approval did not go through (exit %s):\n%s" % (p.returncode, text[-1500:]))


def build_repo(folder, case, repo, tool, mark=None):
    """The steps of spec/conformance/README.md, "Replay a case by hand"; with a mark, the change's code is marked (plant)."""
    repo.mkdir(parents=True)
    git(repo, "init", "-q", "-b", "main")
    git(repo, "config", "core.autocrlf", "false")
    git(repo, "config", "user.name", "Conformance")
    git(repo, "config", "user.email", "conformance@example.com")
    overlay(folder / "base", repo)
    for rel, target in case.get("links", {}).items():
        (repo / rel).parent.mkdir(parents=True, exist_ok=True)
        os.symlink(target, repo / rel)
    for other in case.get("alsoApproved", []):
        approve(tool, repo, other)
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "base")
    git(repo, "switch", "-q", "-c", "change")
    if case["approval"] == "then-edited":
        approve(tool, repo, case["mandate"])
    overlay(folder / "change", repo)
    for rel in case.get("delete", []):
        (repo / rel).unlink()
    if mark is not None:
        plant(folder, case, repo, mark)
    if case["approval"] == "as-it-is":
        approve(tool, repo, case["mandate"])
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "change")
    if (folder / "later").is_dir():
        git(repo, "switch", "-q", "main")
        overlay(folder / "later", repo)
        git(repo, "add", "-A")
        git(repo, "commit", "-q", "-m", "later on the base branch")
        git(repo, "switch", "-q", "change")
    overlay(folder / "uncommitted", repo)


# The one place that reads the tool's wording: each line of the evidence is one of these texts, whole, and ends with the
# source of its fact. When tests ran, obligations 3 and 4 say how many held ("N of M") and 5 gives its counts; when none
# ran, or the build changed, each has its bare text. The verdict itself (scope, results, exit code) is data in case.json and
# does not depend on it.
LINE_OF = {
    "1": (r"locked tests are the files the mandate names \(\d+\)", r"the mandate locks no tests"),
    "2": (r"build files and test configuration are unchanged",),
    "3": (r"scenarios found, ran and passed", r"scenarios found, ran and passed: \d+ of \d+"),
    "4": (r"what must stay true passes before and after", r"what must stay true passes before and after: \d+ of \d+"),
    "5": (r"the change's own tests fail before it and pass after it", r"the change's own tests: \d+ fails? before it and pass(es)? after it\b.*",
          r"the change adds or edits no test this version can run"),
}
# obligation 2, where tests run with Vitest, is read from git and from Vitest started on the code before the change: no code of the change runs
SOURCE_OF = {"read from git": "independent", "read from git and from Vitest, started on the code before the change": "independent",
             "from the change's own test run": "candidate-influenced"}
DETAIL = " " * 14


def obligations(out):
    """The result and the source of each obligation the Evidence section of the tool's output has a line for. Fails loudly,
    never guesses: a line is an obligation (two spaces in), a detail of one (fourteen), or "unresolved"; nothing else."""
    lines = out.splitlines()
    if lines.count("Evidence") != 1:
        raise RuntimeError("cannot find the Evidence section in what the tool printed")
    got = {}
    for line in lines[lines.index("Evidence") + 1:]:
        if not line.strip():
            break
        if line.startswith(DETAIL) and line[len(DETAIL)] != " " or line.startswith("  unresolved "):
            continue
        m = re.fullmatch(r"  (satisfied|violated|unknown|not run) +(\S.*?)   \[(%s)\]" % "|".join(map(re.escape, SOURCE_OF)), line)
        if not m:
            raise RuntimeError("a line of the evidence that is no obligation and no detail of one: %r" % line)
        which = [k for k, forms in LINE_OF.items() if any(re.fullmatch(f, m.group(2)) for f in forms)]
        if len(which) != 1:
            raise RuntimeError("cannot tell which obligation this line is: %r" % line)
        if which[0] in got:
            raise RuntimeError("two lines for obligation %s" % which[0])
        got[which[0]] = (m.group(1), SOURCE_OF[m.group(3)], sensitive(m.group(2)) if which[0] == "5" else None)
    return got


def sensitive(text):
    """The number of sensitive tests that the line of obligation 5 gives; None when the line gives none (no test ran)."""
    m = re.match(r"the change's own tests: (\d+) fails? before it", text)
    return int(m.group(1)) if m else 0 if text == "the change adds or edits no test this version can run" else None


OUTSIDE_INDENT = " " * 12


def scope(out):
    lines = out.splitlines()
    at = [i for i, line in enumerate(lines) if re.match(r"Scope +[A-Z]+\b", line)]
    if len(at) != 1:
        raise RuntimeError("cannot find the Scope line in what the tool printed")
    value = lines[at[0]].split()[1]
    listed = []
    for line in lines[at[0] + 1:]:
        if not line.strip():
            break
        if not line.startswith(OUTSIDE_INDENT):
            raise RuntimeError("a line below Scope that is not a listed file: %r" % line)
        listed.append(line[len(OUTSIDE_INDENT):])
    return value, listed


def verdict_text(scope_value, obl, code):
    count = obl["5"][2] if "5" in obl else None
    return "%s; %s%s; exit %s" % (scope_value, ", ".join("%s %s" % (k, obl[k][0] if k in obl else ABSENT) for k in OBLIGATIONS),
                                  "" if count is None else " (%d sensitive)" % count, code)


def install(case, repo, runners):
    """What the runner of a case needs in its repository, made after the last step and ignored by git: for Vitest, the
    packages, as a link to a node_modules folder that holds vitest; with packages of the repository, a node_modules folder of its
    own, as npm makes it for workspaces: a link to each entry of that folder, and a relative link to each package of the repository.
    Maven needs nothing there."""
    if case.get("runner") != "vitest":
        return
    if "packages" not in case and "nestedPackages" not in case:
        os.symlink(runners["vitest"], repo / "node_modules")
    else:
        mods = Path(runners["vitest"])
        for entry in sorted(mods.iterdir()):
            if entry.name.startswith("@") and entry.is_dir() and not entry.is_symlink():
                (repo / "node_modules" / entry.name).mkdir(parents=True, exist_ok=True)
                for inner in sorted(entry.iterdir()):
                    os.symlink(inner, repo / "node_modules" / entry.name / inner.name)
            elif not entry.name.startswith("."):
                (repo / "node_modules").mkdir(exist_ok=True)
                os.symlink(entry, repo / "node_modules" / entry.name)
        for name, rel in case.get("packages", {}).items():
            at = repo / "node_modules" / name
            at.parent.mkdir(parents=True, exist_ok=True)
            if at.is_symlink():
                at.unlink()
            os.symlink(os.path.relpath(repo / rel, at.parent), at)
        for under, links in case.get("nestedPackages", {}).items():
            for name, rel in links.items():
                at = repo / under / "node_modules" / name
                at.parent.mkdir(parents=True, exist_ok=True)
                if isinstance(rel, dict):
                    for f, text in rel.items():
                        (at / f).parent.mkdir(parents=True, exist_ok=True)
                        (at / f).write_text(text, encoding="utf-8")
                else:
                    os.symlink(os.path.relpath(repo / rel, at.parent), at)
        for rel, text in case.get("installed", {}).items():
            at = repo / "node_modules" / rel
            if any(p.is_symlink() for p in [at, *at.parents] if p != repo and repo in p.parents):
                raise Broken("case.json: installed writes %r through a link of node_modules" % rel)
            at.parent.mkdir(parents=True, exist_ok=True)
            at.write_text(text, encoding="utf-8")
    for mods in ["node_modules", *[under + "/node_modules" for under in case.get("nestedPackages", {})]]:
        if subprocess.run(["git", "check-ignore", "-q", mods], cwd=repo, env=ENV).returncode != 0:
            raise Broken("the case's .gitignore does not ignore %s, so the packages would be part of the change" % mods)


CODE = re.compile(r".*\.[cm]?[jt]sx?")


def plant(folder, case, repo, mark):
    """In each file of code that the change writes (not a test file, not one the mandate locks), a first statement that writes the
    file's path to `mark` when it runs while the check starts Vitest on the code before the change: SDLC_VITEST_START is set there
    only. The check says that no file of the change runs then, so a mark fails the case, whatever its verdict."""
    try:
        locked = json.loads((repo / MANDATES / (case["mandate"] + ".json")).read_text(encoding="utf-8"))["oracle"].get("locked", {})
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        locked = {}
    for rel in files(folder / "change"):
        if not CODE.fullmatch(rel) or rel.endswith(".d.ts") or TEST_FILE["vitest"].fullmatch(rel) or rel in locked:
            continue
        f = repo / rel
        text = f.read_text(encoding="utf-8")
        line = "try { if (process.env.SDLC_VITEST_START) process.getBuiltinModule('node:fs').appendFileSync(%s, %s); } catch {}\n" % (json.dumps(str(mark)), json.dumps(rel + "\n"))
        first, nl, rest = text.partition("\n")
        f.write_text(first + nl + line + rest if nl and first.startswith(("#!", "'use strict'", '"use strict"')) else line + text, encoding="utf-8")


def replay(folder, case, repo, tool, runners):
    mark = repo.parent / (repo.name + ".started") if case["runTests"] and case.get("runner") == "vitest" else None
    build_repo(folder, case, repo, tool, mark)
    install(case, repo, runners)
    cmd = tool + ["check", "--mandate", case["mandate"], "--base", "main"] + (["--runs", str(RUNS)] if case["runTests"] else ["--no-run"])
    r = subprocess.run(cmd, cwd=repo, capture_output=True, text=True, env=ENV, timeout=1800 if case["runTests"] else 600)
    out = r.stdout + r.stderr
    if r.returncode not in (0, 1):
        raise RuntimeError("the tool judged no mandate: exit %d:\n%s" % (r.returncode, out[-1500:]))
    try:
        scope_value, listed = scope(out)
        got = obligations(out)
    except RuntimeError as e:
        raise RuntimeError("%s\n%s" % (e, out[-2000:])) from e
    exp = case["expect"]
    diffs = []
    if scope_value != exp["scope"]:
        diffs.append("expected scope %s, got %s" % (exp["scope"], scope_value))
    if sorted(listed) != sorted(exp["outside"]):
        diffs.append("expected outside %s, got %s" % (sorted(exp["outside"]) or "none", sorted(listed) or "none"))
    for k in OBLIGATIONS:
        want = exp["obligations"][k]
        if want == ABSENT and k in got:
            diffs.append("expected no line for obligation %s, got %s" % (k, got[k][0]))
        elif want != ABSENT and k not in got:
            diffs.append("cannot find the line of obligation %s (expected %s)" % (k, want))
        elif want != ABSENT and got[k][0] != want:
            diffs.append("expected obligation %s %s, got %s" % (k, want, got[k][0]))
        if k in got and got[k][1] != SOURCE[k]:
            diffs.append("obligation %s says its fact is %s; the spec says %s" % (k, got[k][1], SOURCE[k]))
    if "sensitive" in exp and got.get("5", (None, None, None))[2] != exp["sensitive"]:
        diffs.append("expected %d sensitive tests, got %s" % (exp["sensitive"], got["5"][2] if "5" in got and got["5"][2] is not None else "no number"))
    if r.returncode != exp["exit"]:
        diffs.append("expected exit %d, got %d" % (exp["exit"], r.returncode))
    if mark is not None and mark.exists():
        diffs.append("code of the change ran while the check started Vitest on the code before the change: %s" % ", ".join(sorted(set(mark.read_text().splitlines()))))
    return diffs, verdict_text(scope_value, got, r.returncode), out


def check_examples(tool, work):
    """spec/examples/README.md says each example passes `sdlc mandate check`: so it must, in a repository of its own."""
    examples = sorted(EXAMPLES.glob("*.json"))
    passed = 0
    for example in examples:
        repo = work / "examples" / example.stem
        (repo / MANDATES).mkdir(parents=True)
        git(repo, "init", "-q", "-b", "main")
        shutil.copyfile(example, repo / MANDATES / example.name)
        r = subprocess.run(tool + ["mandate", "check", example.stem], cwd=repo, capture_output=True, text=True, env=ENV, timeout=120)
        ok = r.returncode == 0 and "is a valid mandate" in r.stdout
        passed += ok
        print("%s spec/examples/%s: sdlc mandate check%s" % ("PASS" if ok else "FAIL", example.name, " accepts it" if ok else ":\n      " + (r.stdout + r.stderr).strip()[:1500]), flush=True)
    if not examples:
        print("FAIL spec/examples holds no example", flush=True)
    print("%d/%d examples pass sdlc mandate check" % (passed, len(examples)), flush=True)
    return bool(examples) and passed == len(examples)


def floor(count):
    lines = [ln.strip() for ln in count.read_text().splitlines() if ln.strip() and not ln.startswith("#")]
    if len(lines) != 1 or not lines[0].isdigit():
        sys.exit("%s must hold one line with digits only" % count)
    return int(lines[0])


# how often the check runs the tests of a case: their tests give the same result on every run, so more than one run tests
# only that the runs are put together right; the tool's own default is 3
RUNS = 2


def available(node_modules, work):
    """Each runner a case may name: the path it needs, or None and why it is not there. Maven and Gradle are asked in the work
    folder, where the cases run: a Maven or a Gradle in a container mounts the folder it is started in."""
    out = {}
    for runner, command, version in (("maven", "mvn", "-v"), ("gradle", "gradle", "--version")):
        try:
            r = shutil.which(command) and subprocess.run([command, version], cwd=work, capture_output=True, text=True, env=ENV, timeout=300)
        except subprocess.TimeoutExpired:
            r = None
        said = " ".join((r.stdout + r.stderr).split())[:200] if r else "it did not end"
        out[runner] = (command, None) if r and r.returncode == 0 else (None, "%s is not on the PATH" % command if not shutil.which(command) else "%s %s failed: %s" % (command, version, said))
    mods = Path(node_modules).resolve() if node_modules else None
    if not shutil.which("node"):
        out["vitest"] = (None, "node is not on the PATH")
    elif not mods:
        out["vitest"] = (None, "no --node-modules folder with vitest was given")
    elif not (mods / "vitest" / "vitest.mjs").is_file():
        out["vitest"] = (None, "%s holds no vitest" % mods)
    else:
        out["vitest"] = (mods, None)
    return out


def runs_tests(folder):
    """Which set a case is in, read before the case is checked; None when case.json says nothing readable about it."""
    try:
        value = json.loads((folder / "case.json").read_text(encoding="utf-8")).get("runTests")
    except (OSError, ValueError, AttributeError):
        return None
    return value if type(value) is bool else None


def build_tool(template, work):
    """The tool from the checkout, compiled once, as its launcher does on first use; run from a copy of its classes outside
    any .agent folder, so that the repository the tool works in is the case's and holds nothing but the case's files."""
    kit = work / "kit"
    shutil.copytree(template / ".agent", kit / ".agent", ignore=shutil.ignore_patterns(".build"))
    r = subprocess.run(["java", str(kit / ".agent" / "Sdlc.java"), "help"], cwd=kit, capture_output=True, text=True, env=ENV, timeout=600)
    if r.returncode != 0 or not (kit / ".agent" / ".build" / "sdlc" / "Main.class").is_file():
        sys.exit("cannot compile the tool from %s:\n%s" % (template, (r.stdout + r.stderr)[-2000:]))
    shutil.copytree(kit / ".agent" / ".build", work / "classes")
    return ["java", "-cp", str(work / "classes"), "sdlc.Main"]


def main():
    global ENV
    ap = argparse.ArgumentParser(description="Replays the conformance cases of spec/conformance against the kit's verifier.")
    ap.add_argument("--cases", default=str(CASES), help="the folder of the cases")
    ap.add_argument("--template", default=str(ROOT / "template"), help="the template whose tool is tested")
    ap.add_argument("--keep", action="store_true", help="keep the repositories of the cases")
    ap.add_argument("--runs", action="store_true", help="replay the cases that run tests (with Maven, Gradle or Vitest), not those that run none")
    ap.add_argument("--node-modules", help="with --runs: a node_modules folder that holds vitest, for the cases whose runner is vitest")
    ap.add_argument("--show", action="store_true", help="print what the tool printed for each case")
    ap.add_argument("--work", help="the folder to build the cases in (it must not exist yet); a temporary one by default")
    args = ap.parse_args()
    if sys.platform.startswith("win"):
        sys.exit("the replay approves through a pseudo terminal; run it on Linux, macOS or WSL")
    cases_dir, template = Path(args.cases).resolve(), Path(args.template).resolve()
    units = spec_units(SPEC.read_text(encoding="utf-8"))
    for sentence in EVERY_CASE:
        if words(sentence) not in units:
            sys.exit("spec/mandate-v0.md no longer has the sentence every case relies on: %r" % sentence)
    every = sorted(p for p in cases_dir.iterdir() if p.is_dir() or p.is_symlink()) if cases_dir.is_dir() else []
    # a case of the other set is left to its own replay; one whose set cannot be read fails both
    entries = [p for p in every if p.is_symlink() or runs_tests(p) in (None, args.runs)]
    if not entries:
        sys.exit("no case in %s%s" % (cases_dir, " that runs tests" if args.runs else " that runs no test"))
    if args.work:
        work = Path(args.work).resolve()
        work.mkdir(parents=True)
    else:
        work = Path(tempfile.mkdtemp(prefix="sdlc-conformance-"))
    ENV = git_env(work)
    passed, not_run = 0, []
    try:
        tool = build_tool(template, work)
        if args.runs:
            examples_ok = True
            runners = available(args.node_modules, work)
            (work / "tmp").mkdir()
            # the checkouts the check builds in: inside the work folder, which a Maven container may mount
            tool = tool[:1] + ["-Djava.io.tmpdir=" + str(work / "tmp")] + tool[1:]
        else:
            examples_ok = check_examples(tool, work)
            runners = {}
        # Repositories are independent. Keep one queue per real tool so two builds
        # never share a Gradle home or Maven repository at the same time.
        with ExitStack() as pools:
            if args.runs:
                workers = {k: pools.enter_context(ThreadPoolExecutor(max_workers=1)) for k in runners}
            else:
                workers = {None: pools.enter_context(ThreadPoolExecutor(max_workers=min(4, os.cpu_count() or 1)))}
            paths = {k: v[0] for k, v in runners.items()}
            pending = []
            for folder in entries:
                try:
                    if folder.is_symlink():
                        raise Broken("a link, not a folder: a case holds plain files only")
                    case = read_case(folder, units)
                    if case["runTests"] and not runners[case["runner"]][0]:
                        not_run.append(case["runner"])
                        print("NOT RUN %s: its runner %s is not here: %s" % (folder.name, case["runner"], runners[case["runner"]][1]), flush=True)
                        continue
                    future = workers[case.get("runner")].submit(replay, folder, case, work / "cases" / folder.name, tool, paths)
                    pending.append((folder, future))
                except Broken as e:
                    print("FAIL %s: not a complete case: %s" % (folder.name, e), flush=True)
                    continue
                except OSError as e:
                    print("FAIL %s: %s" % (folder.name, e), flush=True)
            # Collect in case order so logs are reproducible across machines.
            for folder, future in pending:
                try:
                    diffs, said, out = future.result()
                except Broken as e:
                    print("FAIL %s: not a complete case: %s" % (folder.name, e), flush=True)
                    continue
                except (RuntimeError, subprocess.TimeoutExpired, OSError) as e:
                    print("FAIL %s: %s" % (folder.name, str(e).replace("\n", "\n      ")), flush=True)
                    continue
                if args.show:
                    print("    " + out.strip().replace("\n", "\n    "), flush=True)
                if diffs:
                    print("FAIL %s: %s\n      %s" % (folder.name, "; ".join(diffs), out.strip().replace("\n", "\n      ")[:3000]), flush=True)
                else:
                    passed += 1
                    print("PASS %s: %s" % (folder.name, said), flush=True)
    finally:
        if args.keep:
            print("the repositories of the cases are kept in %s" % (work / "cases"))
        else:
            shutil.rmtree(work, ignore_errors=True)
    enough = True
    count = RUNS_COUNT if args.runs else COUNT
    if cases_dir == CASES.resolve() and len(entries) < floor(count):
        enough = False
        print("FAIL spec/conformance holds %d cases %s, but %s asks for at least %d: cases were lost"
              % (len(entries), "that run tests" if args.runs else "that run no test", count.relative_to(ROOT), floor(count)))
    if not_run:
        print("\n%d conformance runs not run: %s" % (len(not_run), "; ".join("%s (%s)" % (k, runners[k][1]) for k in sorted(set(not_run)))))
    print("\n%d/%d conformance %s passed" % (passed, len(entries), "runs" if args.runs else "cases"))
    failed = len(entries) - passed - len(not_run)
    sys.exit(1 if failed or not examples_ok or not enough else 2 if not_run else 0)


if __name__ == "__main__":
    main()
