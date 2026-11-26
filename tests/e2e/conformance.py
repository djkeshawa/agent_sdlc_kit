#!/usr/bin/env python3
"""Replays the conformance cases of spec/conformance/ against the kit's own verifier.

    python3 tests/e2e/conformance.py [--cases DIR] [--template DIR] [--keep]

Each case is a folder: base/ (the files before the change), change/ (the files after it), and
case.json (the mandate, the approval, and the verdict a verifier must give). For each case this
builds a git repository in a scratch folder by the steps of spec/conformance/README.md, approves
the mandate through `sdlc mandate approve` at a pseudo terminal where the case says so, runs
`sdlc check --mandate`, and compares the scope, the five obligations and the exit code with
case.json. One line per case; the last line is `N/M conformance cases passed`. Exit code 0 only
when every case passed. Needs a JDK 17+, git and Python 3 on Linux or macOS (a pseudo terminal).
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
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SPEC = ROOT / "spec" / "mandate-v0.md"

SCOPES = ("INSIDE", "AMENDED", "OUTSIDE")
RESULTS = ("satisfied", "violated", "unknown", "not run")
APPROVALS = ("none", "as-it-is", "then-edited")
TOP_KEYS = {"title", "shows", "spec", "mandate", "approval", "runTests", "delete", "expect"}
TOP_REQUIRED = {"title", "shows", "spec", "mandate", "approval", "runTests", "expect"}
EXPECT_KEYS = {"scope", "outside", "obligations", "exit"}
OBLIGATIONS = ("1", "2", "3", "4", "5")
# the spec lets one obligation be no part of the verdict: 4, when the mandate has no mustStayTrue
ABSENT = "absent"
MANDATES = "docs/mandates"
FAILS_IF = "the change does something its mandate does not allow"

# what a git repository of the shell must not reach: with GIT_DIR, git would work in that repository; a base branch of a
# pull request build would make the tool compare with another branch
ENV = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_") and k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET")}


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


def read_case(folder, spec_text):
    """case.json, checked strictly against the format of spec/conformance/README.md."""
    for part in sorted(p.name for p in folder.iterdir()):
        if part not in ("base", "change", "case.json"):
            raise Broken("%s is not part of a case (only base/, change/ and case.json are)" % part)
    if not (folder / "case.json").is_file():
        raise Broken("case.json is missing")
    if not (folder / "base").is_dir():
        raise Broken("base/ is missing")
    try:
        case = json.loads((folder / "case.json").read_text(encoding="utf-8"), object_pairs_hook=no_duplicates)
    except ValueError as e:
        raise Broken("case.json is not JSON: %s" % e) from e
    if not isinstance(case, dict):
        raise Broken("case.json must hold one object")
    unknown = sorted(set(case) - TOP_KEYS)
    if unknown:
        raise Broken("case.json: unknown key %s" % ", ".join(repr(k) for k in unknown))
    missing = sorted(TOP_REQUIRED - set(case))
    if missing:
        raise Broken("case.json: missing key %s" % ", ".join(repr(k) for k in missing))
    for key in ("title", "shows"):
        if not isinstance(case[key], str) or not case[key].strip():
            raise Broken("case.json: %s must be a text" % key)
    quotes = case["spec"]
    if not isinstance(quotes, list) or not quotes or not all(isinstance(q, str) and q.strip() for q in quotes):
        raise Broken("case.json: spec must be a list of one or more sentences of spec/mandate-v0.md")
    for q in quotes:
        if words(q) not in spec_text:
            raise Broken("case.json: spec/mandate-v0.md has no sentence %r" % q)
    if not isinstance(case["mandate"], str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}", case["mandate"]):
        raise Broken("case.json: mandate must be a mandate id")
    if case["approval"] not in APPROVALS:
        raise Broken("case.json: approval must be one of %s, not %r" % (", ".join(APPROVALS), case["approval"]))
    if case["runTests"] is not False:
        raise Broken("case.json: runTests must be false: this replay runs no test yet")
    delete = case.get("delete", [])
    if not isinstance(delete, list) or not all(isinstance(p, str) for p in delete) or ("delete" in case and not delete):
        raise Broken("case.json: delete must be a list of one or more paths")
    for p in delete:
        if p.startswith("/") or "\\" in p or ".." in p.split("/") or not (folder / "base" / p).is_file():
            raise Broken("case.json: delete names %r, which is not a file of base/" % p)
        if (folder / "change" / p).exists():
            raise Broken("case.json: %r is both deleted and in change/" % p)
    if not files(folder / "change") and not delete:
        raise Broken("the case changes nothing: change/ is missing or empty, and nothing is deleted")
    own = "%s/%s.json" % (MANDATES, case["mandate"])
    in_base, in_change = (folder / "base" / own).is_file(), (folder / "change" / own).is_file()
    if not in_base and not in_change or own in delete:
        raise Broken("the mandate %s is neither in base/ nor in change/" % own)
    if case["approval"] == "then-edited" and not (in_base and in_change):
        raise Broken("approval then-edited needs the mandate in base/ (approved) and in change/ (the edit)")

    exp = case["expect"]
    if not isinstance(exp, dict):
        raise Broken("case.json: expect must be an object")
    unknown = sorted(set(exp) - EXPECT_KEYS)
    if unknown:
        raise Broken("case.json: unknown key %s in expect" % ", ".join(repr(k) for k in unknown))
    missing = sorted(EXPECT_KEYS - set(exp))
    if missing:
        raise Broken("case.json: missing key %s in expect" % ", ".join(repr(k) for k in missing))
    if exp["scope"] not in SCOPES:
        raise Broken("case.json: expect.scope must be one of %s, not %r" % (", ".join(SCOPES), exp["scope"]))
    if not isinstance(exp["outside"], list) or not all(isinstance(p, str) for p in exp["outside"]):
        raise Broken("case.json: expect.outside must be a list of paths")
    if bool(exp["outside"]) != (exp["scope"] == "OUTSIDE"):
        raise Broken("case.json: expect.outside lists files exactly when expect.scope is OUTSIDE")
    obl = exp["obligations"]
    if not isinstance(obl, dict) or sorted(obl) != list(OBLIGATIONS):
        raise Broken("case.json: expect.obligations must have exactly the keys 1 to 5, not %s" % (sorted(obl) if isinstance(obl, dict) else obl))
    for k in OBLIGATIONS:
        if obl[k] not in RESULTS and not (k == "4" and obl[k] == ABSENT):
            raise Broken("case.json: obligation %s must be one of %s%s, not %r" % (k, ", ".join(RESULTS), " or absent" if k == "4" else "", obl[k]))
    if exp["exit"] not in (0, 1) or isinstance(exp["exit"], bool):
        raise Broken("case.json: expect.exit must be 0 or 1")
    forced = exp["scope"] == "OUTSIDE" or "violated" in obl.values()
    if exp["exit"] != (1 if forced else 0):
        raise Broken("case.json: expect.exit %d is not what the spec's rule gives for this verdict (1 for OUTSIDE or a violated obligation, else 0)" % exp["exit"])
    return case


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
    r = subprocess.run(["git", "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", *args], cwd=repo, capture_output=True, text=True, env=ENV)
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


def build_repo(folder, case, repo, tool):
    """The steps of spec/conformance/README.md, "Replay a case by hand"."""
    repo.mkdir(parents=True)
    git(repo, "init", "-q", "-b", "main")
    git(repo, "config", "core.autocrlf", "false")
    git(repo, "config", "user.name", "Conformance")
    git(repo, "config", "user.email", "conformance@example.com")
    overlay(folder / "base", repo)
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "base")
    git(repo, "switch", "-q", "-c", "change")
    if case["approval"] == "then-edited":
        approve(tool, repo, case["mandate"])
    overlay(folder / "change", repo)
    for rel in case.get("delete", []):
        (repo / rel).unlink()
    if case["approval"] == "as-it-is":
        approve(tool, repo, case["mandate"])
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "--allow-empty", "-m", "change")


# The one place that reads the tool's wording: each line of the evidence starts with one of these texts. The verdict
# itself (scope, results, exit code) is data in case.json and does not depend on it.
LINE_OF = {
    "1": ("locked tests are the files the mandate names", "the mandate locks no tests"),
    "2": ("build files and test configuration are unchanged",),
    "3": ("scenarios found, ran and passed",),
    "4": ("what must stay true passes before and after",),
    "5": ("the change's own tests", "the change adds or edits no test"),
}


def obligations(out):
    """The result of each obligation the Evidence section of the tool's output has a line for. Fails loudly, never guesses."""
    lines = out.splitlines()
    if lines.count("Evidence") != 1:
        raise RuntimeError("cannot find the Evidence section in what the tool printed")
    got = {}
    for line in lines[lines.index("Evidence") + 1:]:
        if not line.strip():
            break
        if line.startswith("   ") or line.startswith("  unresolved "):
            continue
        m = re.fullmatch(r"  (satisfied|violated|unknown|not run) +(.+?)   \[(read from git|from the change's own test run)\]", line)
        if not m:
            raise RuntimeError("a line of the evidence that is no obligation: %r" % line)
        which = [k for k, starts in LINE_OF.items() if m.group(2).startswith(starts)]
        if len(which) != 1:
            raise RuntimeError("cannot tell which obligation this line is: %r" % line)
        if which[0] in got:
            raise RuntimeError("two lines for obligation %s" % which[0])
        got[which[0]] = m.group(1)
    return got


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
        listed.append(line.strip())
    return value, listed


def verdict_text(scope_value, obl, code):
    return "%s; %s; exit %s" % (scope_value, ", ".join("%s %s" % (k, obl.get(k, ABSENT)) for k in OBLIGATIONS), code)


def replay(folder, case, repo, tool):
    build_repo(folder, case, repo, tool)
    cmd = tool + ["check", "--mandate", case["mandate"], "--base", "main"] + ([] if case["runTests"] else ["--no-run"])
    r = subprocess.run(cmd, cwd=repo, capture_output=True, text=True, env=ENV, timeout=600)
    out = r.stdout + r.stderr
    if r.returncode not in (0, 1):
        raise RuntimeError("the tool stopped with exit %d:\n%s" % (r.returncode, out[-1500:]))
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
            diffs.append("expected no line for obligation %s, got %s" % (k, got[k]))
        elif want != ABSENT and k not in got:
            diffs.append("cannot find the line of obligation %s (expected %s)" % (k, want))
        elif want != ABSENT and got[k] != want:
            diffs.append("expected obligation %s %s, got %s" % (k, want, got[k]))
    if r.returncode != exp["exit"]:
        diffs.append("expected exit %d, got %d" % (exp["exit"], r.returncode))
    return diffs, verdict_text(scope_value, got, r.returncode), out


def check_examples(tool, work):
    """spec/examples/README.md says each example passes `sdlc mandate check`: so it must, in a repository of its own."""
    bad = 0
    for example in sorted((ROOT / "spec" / "examples").glob("*.json")):
        repo = work / "examples" / example.stem
        (repo / MANDATES).mkdir(parents=True)
        git(repo, "init", "-q", "-b", "main")
        shutil.copyfile(example, repo / MANDATES / example.name)
        r = subprocess.run(tool + ["mandate", "check", example.stem], cwd=repo, capture_output=True, text=True, env=ENV, timeout=120)
        ok = r.returncode == 0 and "is a valid mandate" in r.stdout
        bad += not ok
        print("%s spec/examples/%s: sdlc mandate check%s" % ("PASS" if ok else "FAIL", example.name, " accepts it" if ok else ":\n      " + (r.stdout + r.stderr).strip()[:1500]), flush=True)
    return bad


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
    ap = argparse.ArgumentParser(description="Replays the conformance cases of spec/conformance against the kit's verifier.")
    ap.add_argument("--cases", default=str(ROOT / "spec" / "conformance"), help="the folder of the cases")
    ap.add_argument("--template", default=str(ROOT / "template"), help="the template whose tool is tested")
    ap.add_argument("--keep", action="store_true", help="keep the repositories of the cases")
    args = ap.parse_args()
    if sys.platform.startswith("win"):
        sys.exit("the replay approves through a pseudo terminal; run it on Linux, macOS or WSL")
    cases_dir, template = Path(args.cases).resolve(), Path(args.template).resolve()
    spec_text = words(SPEC.read_text(encoding="utf-8"))
    folders = sorted(p for p in cases_dir.iterdir() if p.is_dir()) if cases_dir.is_dir() else []
    if not folders:
        sys.exit("no case in %s" % cases_dir)
    work = Path(tempfile.mkdtemp(prefix="sdlc-conformance-"))
    passed = examples_bad = 0
    try:
        tool = build_tool(template, work)
        examples_bad = check_examples(tool, work)
        for folder in folders:
            try:
                case = read_case(folder, spec_text)
                diffs, said, out = replay(folder, case, work / "cases" / folder.name, tool)
            except Broken as e:
                print("FAIL %s: not a complete case: %s" % (folder.name, e), flush=True)
                continue
            except (RuntimeError, subprocess.TimeoutExpired, OSError) as e:
                print("FAIL %s: %s" % (folder.name, str(e).replace("\n", "\n      ")), flush=True)
                continue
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
    print("\n%d/%d conformance cases passed" % (passed, len(folders)))
    sys.exit(0 if passed == len(folders) and not examples_bad else 1)


if __name__ == "__main__":
    main()
