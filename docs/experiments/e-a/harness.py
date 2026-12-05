#!/usr/bin/env python3
"""The harness of experiment E-A (proposal 02, section 9): the part that uses no model and runs no test.

    python3 docs/experiments/e-a/harness.py tool      --out DIR [--template DIR]
    python3 docs/experiments/e-a/harness.py prepare   --task DIR --clone DIR --work DIR [--task-id ID] [--replace]
    python3 docs/experiments/e-a/harness.py check     --prepared DIR --mandate FILE --classes DIR
    python3 docs/experiments/e-a/harness.py views     --prepared DIR --mandate FILE
    python3 docs/experiments/e-a/harness.py summarise --work DIR [--tasks FILE]
    python3 docs/experiments/e-a/harness.py self-check [--classes DIR] [--keep]

tool       compiles the kit's tool as its launcher does on first use, and copies the classes to DIR, outside any
           .agent folder: run from there, the tool works in the folder it is started in.
prepare    makes WORK/<task id>/ from a task folder (instruction.md, task.toml with [metadata].base_commit, and
           pr_to_review.diff, also under environment/) and a local clone of the project:
             repo/      a git repository of its own. Its branch main is the base commit, and nothing before it;
                        its branch change is main and the diff, as one commit.
             task/      pr.md (the title and the description, cut out of instruction.md) and change.diff
             drafter/   all a mandate drafter may see: instruction.md (that same title and description) and
                        checkout/, the project at the base as a repository of one commit made here.
                        Not the diff, not task.toml, nothing of solution/ or tests/, not the task's id.
             prepare.json
           A task that cannot be prepared (the base commit is not in the clone, the diff does not apply as it
           is written, a fresh checkout is not clean) is recorded as "not prepared" with the reason. Nothing is
           guessed: no fuzz, no other base, no three-way merge.
check      puts the mandate at docs/mandates/<id>.json of repo/, on the branch change, runs
           `sdlc check --mandate <id> --base main --no-run` and `sdlc mandate show <id>`, and saves under
           results/<first 12 digits of the mandate's blob id>/: mandate.json, output.txt, stderr.txt, card.txt
           and verdict.json (the scope, each obligation with its state, the exit code, the derived fields).
           It never approves and writes no approval record, so a mandate ends AMENDED at best.
views      writes into that folder full.txt (the title, the description, the whole diff), short.txt (the card,
           each line of the verdict that is unknown, violated or not run, and one hunk) and views.json (counts).
           The hunk is the one with the smallest SHA-256 of "<task id>\\n<file path>\\n<hunk header line>".
summarise  prints one table over every task folder of WORK: ids, tracks, verdict words and counts only.
self-check runs all of this on the made-up task in sample/ and compares; exit code 1 on a difference.

The harness opens no connection of its own. Every input is a local path. One thing can reach the network:
when the clone is a partial clone that lacks files of the base commit, prepare asks git to fetch those files,
by their ids, from the remote the clone itself names.

Exit codes: 0 done; 1 a self-check differs; 2 the task is not prepared (recorded); 3 a wrong input.
Needs Python 3.11+, git 2.32+ and, for check, a JDK 17+ (java on the PATH).
"""
import argparse
import contextlib
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent.parent
SAMPLE = HERE / "sample"
TASKS = HERE.parent / "e-a-tasks.json"

TASK_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,99}")
MANDATE_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
COMMIT = re.compile(r"[0-9a-f]{40}")
MANDATES = "docs/mandates"
UNNAMED = "unnamed"
# the lines of a task's instruction.md between which the pull request's title and description stand
TITLE, AFTER = "**PR title:**", "## Working environment"
# what makes the tool take a base branch from a build server (sdlc.core.Trusted)
BASE_VARIABLES = ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET")
# of the caller's git variables, those that would make git work in another repository
ELSEWHERE = ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_COMMON_DIR", "GIT_NAMESPACE", "GIT_PREFIX")
WHO = {"GIT_AUTHOR_NAME": "E-A harness", "GIT_AUTHOR_EMAIL": "e-a@example.invalid", "GIT_AUTHOR_DATE": "2026-01-01T00:00:00 +0000",
       "GIT_COMMITTER_NAME": "E-A harness", "GIT_COMMITTER_EMAIL": "e-a@example.invalid", "GIT_COMMITTER_DATE": "2026-01-01T00:00:00 +0000"}
OWN_CONFIG = {"core.excludesFile": os.devnull, "core.attributesFile": os.devnull, "core.hooksPath": os.devnull, "commit.gpgsign": "false", "gc.auto": "0"}

STATES = ("satisfied", "violated", "unknown", "not run")
SOURCES = {"read from git": "independent", "from the change's own test run": "candidate-influenced"}
# the words each obligation's line starts with (sdlc.check.MandateVerdict), by its number in spec/mandate-v0.md
OBLIGATIONS = (("the mandate locks no tests", 1), ("locked tests are the files the mandate names", 1), ("build files and test configuration are unchanged", 2),
               ("scenarios found, ran and passed", 3), ("what must stay true passes before and after", 4), ("the change's own tests", 5),
               ("the change adds or edits no test", 5))
NOT_APPROVED, EDITED = "not approved", "edited after approval"
# count (b) of the protocol, where obligations are not run (phase A runs every check with --no-run)
NOT_MEASURABLE = "not measurable without test runs"

# every command line of the tool this process ran, for the self-check
TOOL_CALLS = []


class Refused(Exception):
    """A wrong input: nothing is written."""


class NotPrepared(Exception):
    """A task that cannot be prepared as it is: recorded with this reason."""


def clone_env():
    """For git in the caller's clone: the caller's own settings (a proxy, a certificate), but in the clone and nowhere else."""
    return {k: v for k, v in os.environ.items() if k not in ELSEWHERE}


def own_env(ceiling):
    """For the repositories made here and for the tool: nothing of the caller's git settings, no base branch of a build
    server, and no repository above `ceiling` to fall into."""
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_") and k not in BASE_VARIABLES}
    env.update(WHO)
    env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_SYSTEM=os.devnull, GIT_CONFIG_NOSYSTEM="1", GIT_CEILING_DIRECTORIES=str(ceiling),
               GIT_TERMINAL_PROMPT="0", GIT_CONFIG_COUNT=str(len(OWN_CONFIG)))
    for n, (key, value) in enumerate(OWN_CONFIG.items()):
        env["GIT_CONFIG_KEY_%d" % n] = key
        env["GIT_CONFIG_VALUE_%d" % n] = value
    return env


def run(argv, cwd=None, env=None, data=None, timeout=1800):
    return subprocess.run([str(a) for a in argv], cwd=cwd, env=env, input=data, capture_output=True, timeout=timeout)


def text(raw):
    return raw.decode("utf-8", "replace")


def git(repo, *args, env, data=None):
    r = run(["git", "-C", repo, *args], env=env, data=data)
    if r.returncode != 0:
        raise RuntimeError("git %s failed in %s: %s" % (" ".join(str(a) for a in args[:2]), repo, text(r.stderr).strip()[-600:]))
    return text(r.stdout).strip()


def write_json(path, value):
    Path(path).write_text(json.dumps(value, indent=1) + "\n", encoding="utf-8")


def read_json(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def blob_id(data):
    return hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest()


def lines_of(content):
    """The lines of a text as git cuts them: at "\\n" only, each with its "\\n". A carriage return, a form feed or a line
    separator of Unicode inside a line is part of it."""
    parts = content.split("\n")
    return [p + "\n" for p in parts[:-1]] + ([parts[-1]] if parts[-1] else [])


def checkouts(root=ROOT):
    """Every checkout of the repository `root` is in: the main one and each worktree, links resolved. None when git cannot say."""
    r = run(["git", "-C", root, "worktree", "list", "--porcelain"], env=clone_env())
    if r.returncode != 0:
        return None
    found = [Path(line[len("worktree "):]).resolve() for line in text(r.stdout).split("\n") if line.startswith("worktree ")]
    return found or None


def outside_the_kit(path, what, root=ROOT):
    """The path, refused when it is inside any checkout of the kit's repository: the one this runs from, the main one, or
    another worktree of it. Refused too when git cannot list them."""
    path = Path(path).resolve()
    kits = checkouts(root)
    if kits is None:
        raise Refused("git cannot list the checkouts of the kit's repository at %s, so it cannot be told that %s %s is outside them" % (root, what, path))
    for kit in [Path(root).resolve()] + kits:
        if path == kit or kit in path.parents:
            raise Refused("%s %s is inside the kit's repository (the checkout %s): nothing of the benchmark may land there" % (what, path, kit))
    return path


# ---- the diff ----

HUNK = re.compile(r"@@ -\d+(?:,(\d+))? \+\d+(?:,(\d+))? @@")


def diff_path(named):
    """The path a '--- ' or '+++ ' line names, without git's a/ or b/; None for /dev/null."""
    named = named.rstrip("\r\n")
    if named.startswith('"') and named.endswith('"') and len(named) > 1:
        raw, i, body = bytearray(), 0, named[1:-1]
        simple = {"n": "\n", "t": "\t", "\\": "\\", '"': '"', "r": "\r", "a": "\a", "b": "\b", "f": "\f", "v": "\v"}
        while i < len(body):
            if body[i] == "\\" and re.fullmatch(r"[0-7]{3}", body[i + 1:i + 4]):
                raw.append(int(body[i + 1:i + 4], 8))
                i += 4
            elif body[i] == "\\" and body[i + 1:i + 2] in simple:
                raw += simple[body[i + 1]].encode()
                i += 2
            else:
                raw += body[i].encode("utf-8", "surrogateescape")
                i += 1
        named = raw.decode("utf-8", "surrogateescape")
    else:
        named = named.split("\t")[0]
    if named == "/dev/null":
        return None
    return named[2:] if named[:2] in ("a/", "b/") else named


def hunks(diff):
    """Every hunk of a unified diff, in its order: the path of its file (after the change; before it for a deleted file),
    its header line, the lines of its file's header and its own lines. Lines are counted as the header says, so a
    removed line that starts with '-- ' is not taken for a file header."""
    lines = lines_of(diff)
    out, head, old, new, seen, i = [], [], None, None, False, 0
    while i < len(lines):
        line = lines[i]
        m = HUNK.match(line)
        if m and (old is not None or new is not None):
            a, b = (int(g) if g is not None else 1 for g in m.groups())
            body, i = [line], i + 1
            while a > 0 or b > 0:
                if i >= len(lines):
                    raise ValueError("the hunk %r of %s ends before its lines do" % (body[0].strip(), new or old))
                c = lines[i][:1]
                if c in (" ", "\n", "\r") and a > 0 and b > 0:
                    a, b = a - 1, b - 1
                elif c == "-" and a > 0:
                    a -= 1
                elif c == "+" and b > 0:
                    b -= 1
                elif c != "\\":
                    raise ValueError("the hunk %r of %s holds a line that is no part of it" % (body[0].strip(), new or old))
                body.append(lines[i])
                i += 1
            while i < len(lines) and lines[i].startswith("\\"):
                body.append(lines[i])
                i += 1
            out.append({"path": new or old, "header": body[0].rstrip("\r\n"), "head": list(head), "lines": body})
            seen = True
            continue
        if line.startswith("diff --git ") or (line.startswith("--- ") and seen):
            head, old, new, seen = [], None, None, False
        head.append(line)
        if line.startswith("--- "):
            old = diff_path(line[4:])
        elif line.startswith("+++ "):
            new = diff_path(line[4:])
        i += 1
    return out


def hunk_key(task_id, hunk):
    return hashlib.sha256(("%s\n%s\n%s" % (task_id, hunk["path"], hunk["header"])).encode("utf-8", "surrogateescape")).hexdigest()


def chosen_hunk(task_id, diff):
    """The hunk a reviewer is shown beside the exceptions: the one with the smallest SHA-256 of the task's id, the file's
    path and the hunk's header line. The rule reads nothing of the verdict. Returns (index, hunk, digest, count)."""
    found = hunks(diff)
    if not found:
        return None, None, None, 0
    keyed = sorted((hunk_key(task_id, h), n) for n, h in enumerate(found))
    digest, n = keyed[0]
    return n, found[n], digest, len(found)


# ---- prepare ----

def pr_text(instruction):
    """The title and the description: from the line of the title to the last heading after which a task speaks to its own
    review agent. None when the file has not that shape."""
    lines = lines_of(instruction)
    start = next((n for n, line in enumerate(lines) if line.startswith(TITLE)), None)
    end = next((n for n in range(len(lines) - 1, -1, -1) if lines[n].strip() == AFTER), None)
    if start is None or end is None or end <= start:
        return None
    return "".join(lines[start:end]).rstrip() + "\n"


def new_repository(path, env):
    path.mkdir(parents=True)
    git(path, "init", "-q", "-b", "main", "--template=", env=env)


def copy_objects(source, source_env, ids, target, env):
    """Git objects from one repository into another, as they are: no checkout and no filter in between."""
    pack = subprocess.Popen(["git", "-C", str(source), "pack-objects", "--stdout", "-q"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=source_env)
    index = subprocess.Popen(["git", "-C", str(target), "index-pack", "--stdin"], stdin=pack.stdout, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, env=env)
    pack.stdout.close()
    pack.stdin.write(("\n".join(ids) + "\n").encode())
    pack.stdin.close()
    said = index.communicate()[1]
    pack_said = pack.stderr.read()
    pack.stderr.close()
    if pack.wait() != 0 or index.returncode != 0:
        raise NotPrepared("the files of the base commit could not be copied out of the clone: %s" % (text(pack_said) + text(said)).strip()[-400:])


def base_objects(clone, base, record):
    """The ids of the base commit's tree and of everything in it. A partial clone lacks files: git is asked to fetch them,
    by their ids and in one go, from the remote the clone names as their source."""
    env = clone_env()
    tree = git(clone, "rev-parse", "--verify", base + "^{tree}", env=env)
    fetched, before = 0, None
    for _ in range(20):
        listed = git(clone, "rev-list", "--objects", "--no-object-names", "--missing=print", tree, "--", env=env).split()
        missing = [x[1:] for x in listed if x.startswith("?")]
        if not missing or missing == before:
            break
        before = missing
        remotes = [line.split()[0].split(".")[1] for line in text(run(["git", "-C", clone, "config", "--get-regexp", r"^remote\..*\.promisor$", "true"], env=env).stdout).splitlines() if line.strip()]
        if not remotes:
            raise NotPrepared("the clone lacks %d objects of the base commit and names no remote that holds them" % len(missing))
        run(["git", "-C", clone, "-c", "fetch.negotiationAlgorithm=noop", "fetch", remotes[0], "--no-tags", "--no-write-fetch-head", "--recurse-submodules=no",
             "--filter=blob:none", "--stdin"], env=env, data=("\n".join(missing) + "\n").encode(), timeout=3600)
        fetched += len(missing)
    if missing:
        raise NotPrepared("the clone lacks %d objects of the base commit, and git could not fetch them from its remote" % len(missing))
    record["objects_fetched_into_the_clone"] = fetched
    return tree, listed


def clean_or_not_prepared(repo, env, what):
    dirty = [line for line in git(repo, "status", "--porcelain", "--untracked-files=all", env=env).split("\n") if line.strip()]
    if dirty:
        raise NotPrepared("a fresh checkout of %s differs from it in %d paths (line endings or a filter of the project): the check reads the working tree, "
                          "and would count them as part of the change" % (what, len(dirty)))


def build(out, task_id, task, clone, record):
    instruction_file, toml_file = task / "instruction.md", task / "task.toml"
    diff_file = next((p for p in (task / "pr_to_review.diff", task / "environment" / "pr_to_review.diff") if p.is_file()), None)
    for path, name in ((instruction_file, "instruction.md"), (toml_file, "task.toml"), (diff_file, "pr_to_review.diff")):
        if path is None or not path.is_file():
            raise NotPrepared("the task folder holds no %s" % name)
    try:
        base = tomllib.loads(toml_file.read_text(encoding="utf-8")).get("metadata", {}).get("base_commit")
    except (ValueError, AttributeError) as e:
        raise NotPrepared("task.toml cannot be read: %s" % e) from e
    if not isinstance(base, str) or not COMMIT.fullmatch(base):
        raise NotPrepared("task.toml names no base commit under [metadata] (40 hexadecimal digits)")
    record["base_commit"] = base
    try:
        pr = pr_text(instruction_file.read_text(encoding="utf-8"))
        diff = diff_file.read_bytes()
        found = hunks(diff.decode("utf-8", "surrogateescape"))
    except ValueError as e:
        raise NotPrepared("the task's text cannot be read: %s" % e) from e
    if pr is None:
        raise NotPrepared("instruction.md has not the two lines the title and the description stand between (%r and %r)" % (TITLE, AFTER))

    if run(["git", "-C", clone, "cat-file", "-e", base + "^{commit}"], env=clone_env()).returncode != 0:
        raise NotPrepared("the base commit %s is not in the clone" % base)
    tree, objects = base_objects(clone, base, record)

    env = own_env(out)
    repo = out / "repo"
    new_repository(repo, env)
    copy_objects(clone, clone_env(), [base] + objects, repo, env)
    # the base commit as it is, and nothing before it: the repository is cut off there, as a clone of depth 1 is
    (repo / ".git" / "shallow").write_text(base + "\n")
    git(repo, "update-ref", "refs/heads/main", base, env=env)
    git(repo, "reset", "-q", "--hard", "main", "--", env=env)
    clean_or_not_prepared(repo, env, "the base commit")

    (out / "task").mkdir()
    (out / "task" / "pr.md").write_text(pr, encoding="utf-8")
    (out / "task" / "change.diff").write_bytes(diff)
    git(repo, "checkout", "-q", "-b", "change", env=env)
    # git's own words are read below, so it is asked to say them in English
    applied = run(["git", "-C", repo, "apply", "--index", "--verbose", "--whitespace=nowarn", out / "task" / "change.diff"], env=dict(env, LC_ALL="C"))
    said = text(applied.stderr)
    if applied.returncode != 0:
        errors = [line for line in said.splitlines() if line.startswith(("error:", "fatal:")) and not line.endswith("while searching for:")]
        raise NotPrepared("the diff does not apply to the base commit: %s" % "; ".join(errors or said.strip().splitlines()[-3:])[:600])
    moved = said.count("(offset ")
    if moved:
        raise NotPrepared("%d hunks of the diff fit only at other lines than they name: the diff was not made from this base commit" % moved)
    git(repo, "commit", "-q", "--no-verify", "-m", "The change under review", env=env)
    clean_or_not_prepared(repo, env, "the change")
    record.update(main=git(repo, "rev-parse", "--verify", "main", env=env), change=git(repo, "rev-parse", "--verify", "change", env=env), hunks=len(found),
                  changed_files=len([p for p in git(repo, "diff", "--name-only", "--no-renames", "main", "change", "--", env=env).split("\n") if p]))

    drafter = out / "drafter"
    checkout = drafter / "checkout"
    new_repository(checkout, env)
    copy_objects(repo, env, git(repo, "rev-list", "--objects", "--no-object-names", tree, "--", env=env).split(), checkout, env)
    commit = git(checkout, "commit-tree", tree, "-m", "The project before the change", env=env)
    git(checkout, "update-ref", "refs/heads/main", commit, env=env)
    git(checkout, "reset", "-q", "--hard", "main", "--", env=env)
    (drafter / "instruction.md").write_text(pr, encoding="utf-8")


def prepare(task, clone, work, task_id=None, replace=False):
    task, clone = Path(task).resolve(), Path(clone).resolve()
    work = outside_the_kit(work, "the work folder")
    if not task.is_dir():
        raise Refused("the task folder %s does not exist" % task)
    if run(["git", "-C", clone, "rev-parse", "--git-dir"], env=clone_env()).returncode != 0:
        raise Refused("%s is not a git repository" % clone)
    task_id = task_id or task.name
    if not TASK_ID.fullmatch(task_id):
        raise Refused("%r cannot be a task id: letters, digits, . _ - only" % task_id)
    out = work / task_id
    if out.exists():
        if not replace:
            raise Refused("%s is there already: remove it, or give --replace (its results go with it)" % out)
        shutil.rmtree(out)
    out.mkdir(parents=True)
    record = {"task": task_id, "status": "prepared"}
    try:
        build(out, task_id, task, clone, record)
    except (NotPrepared, RuntimeError) as e:
        # also a git command that fails on this project's files (a checkout that a filter or a file name stops)
        for part in ("repo", "drafter", "task"):
            shutil.rmtree(out / part, ignore_errors=True)
        record.update(status="not prepared", reason=str(e))
    write_json(out / "prepare.json", record)
    return record


# ---- check ----

def parse_verdict(output):
    """What `sdlc check --mandate` printed, as data. The tool prints text only, so this reads the text by the places
    sdlc.check.MandateVerdict.print gives each part; a text that does not fit is not parsed, and nothing is made of it."""
    lines = output.replace("\r\n", "\n").split("\n")

    def need(ok, what):
        if not ok:
            raise ValueError(what)

    need(len(lines) > 8, "the output is too short to be a verdict")
    first = re.fullmatch(r"sdlc check --mandate (\S+): (\d+) files? changed against (.+) \(([0-9a-f]+)\)", lines[0])
    need(first, "the first line is not the verdict's")
    need(lines[1] == "" and lines[2].startswith("Mandate   ") and lines[3].startswith(" " * 10) and lines[4] == "", "no Mandate block")
    scope = re.fullmatch(r"Scope     (INSIDE|AMENDED|OUTSIDE) +(.*)", lines[5])
    need(scope, "no Scope line")
    i, outside = 6, []
    while i < len(lines) and lines[i].startswith(" " * 12):
        outside.append(lines[i][12:])
        i += 1
    need(lines[i:i + 2] == ["", "Evidence"], "no Evidence block")
    i += 2
    obligations, unresolved = [], None
    while i < len(lines) and lines[i] != "":
        line = lines[i]
        m = re.fullmatch(r"  (satisfied|violated|unknown|not run) +(.*)   \[(read from git|from the change's own test run)\]", line)
        if m:
            number = next((n for words, n in OBLIGATIONS if m.group(2).startswith(words)), None)
            obligations.append({"number": number, "state": m.group(1), "what": m.group(2), "source": SOURCES[m.group(3)], "details": [], "printed": [line]})
        elif line.startswith(" " * 14) and obligations and unresolved is None:
            obligations[-1]["details"].append(line[14:])
            obligations[-1]["printed"].append(line)
        elif line.startswith("  unresolved ") and unresolved is None:
            unresolved = line
        else:
            raise ValueError("a line of the Evidence block is none this harness knows: %r" % line[:80])
        i += 1
    need(len(obligations) in (4, 5), "the verdict has %d obligations, not 4 or 5" % len(obligations))
    need(all(o["number"] for o in obligations), "an obligation's line starts with words this harness does not know")
    return {"mandate_id": first.group(1), "files_the_tool_counted": int(first.group(2)), "base": first.group(3), "base_commit_short": first.group(4),
            "approval": lines[3][10:], "scope": scope.group(1), "scope_text": scope.group(2), "outside": outside, "obligations": obligations, "unresolved": unresolved}


def all_satisfied(inside, states):
    """Count (b) of the protocol: inside, and every obligation satisfied. A line that is not run leaves it open: unless the
    answer is no already (not inside, or a line violated or unknown), it is not measurable without test runs."""
    if inside is None:
        return None
    if not inside or any(s in ("violated", "unknown") for s in states):
        return False
    return NOT_MEASURABLE if "not run" in states else True


def derive(v):
    """The fields the experiment counts. AMENDED has two causes, and the tool says which, twice: in the line under the
    intent and at the end of the Scope line. A run without people has no approval, so only "not approved" can come up
    here; the other cause (the mandate was edited after it was approved) is a real amendment and is not inside."""
    cause = None
    if v["scope"] == "AMENDED":
        under = NOT_APPROVED if v["approval"] == "not approved" else EDITED if v["approval"].startswith("edited since it was approved by ") else None
        beside = NOT_APPROVED if v["scope_text"].endswith("but the mandate is not approved") else EDITED if v["scope_text"].endswith("not approved in the form it has now") else None
        cause = under if under == beside else None
    inside = {"INSIDE": True, "OUTSIDE": False}.get(v["scope"], None if cause is None else cause == NOT_APPROVED)
    states = [o["state"] for o in v["obligations"]]
    violated = "violated" in states
    return {"amended_cause": cause, "would_be_inside": inside,
            "silent_all_satisfied": all_satisfied(inside, states),
            "silent_none_violated": None if inside is None else inside and not violated,
            "states": {s: states.count(s) for s in STATES},
            "exit_code_as_the_verdict_says": None}


def scratch(prepared):
    """The prepared task's own repository, and nothing else: it is reset and cleaned here, so it must be the one made by prepare."""
    prepared = outside_the_kit(prepared, "the prepared task")
    record_file = prepared / "prepare.json"
    if not record_file.is_file():
        raise Refused("%s is not a prepared task: it holds no prepare.json" % prepared)
    record = read_json(record_file)
    if record.get("status") != "prepared":
        raise Refused("%s is not prepared: %s" % (record.get("task"), record.get("reason")))
    repo, env = prepared / "repo", own_env(prepared)
    top = run(["git", "-C", repo, "rev-parse", "--show-toplevel"], env=env)
    if top.returncode != 0 or Path(text(top.stdout).strip()).resolve() != repo.resolve():
        raise Refused("%s is not the repository prepare made" % repo)
    return prepared, record, repo, env


def reset(repo, env):
    git(repo, "checkout", "-q", "-f", "change", "--", env=env)
    git(repo, "reset", "-q", "--hard", "change", "--", env=env)
    git(repo, "clean", "-q", "-f", "-d", "-x", env=env)


def tool(classes):
    classes = Path(classes).resolve()
    if not (classes / "sdlc" / "Main.class").is_file():
        raise Refused("%s does not hold the compiled tool (sdlc/Main.class): make it with the command tool" % classes)
    if classes.parent.name == ".agent":
        raise Refused("%s is inside a .agent folder: from there the tool works in the repository of that folder, not in the task's" % classes)
    if not shutil.which("java"):
        raise Refused("java is not on the PATH")
    return ["java", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", str(classes), "sdlc.Main"], classes


def run_tool(command, args, repo, env):
    TOOL_CALLS.append(list(args))
    return run(command + list(args), cwd=repo, env=env)


def result_dir(prepared, mandate):
    return prepared / "results" / blob_id(mandate)[:12]


def check(prepared, mandate_file, classes):
    prepared, record, repo, env = scratch(prepared)
    command, classes = tool(classes)
    mandate_file = Path(mandate_file)
    if not mandate_file.is_file():
        raise Refused("the mandate %s does not exist" % mandate_file)
    mandate = mandate_file.read_bytes()
    try:
        named = json.loads(mandate.decode("utf-8")).get("id")
    except (ValueError, AttributeError):
        named = None
    # a mandate without a usable id is placed under a name of ours, and the tool says what is wrong with it
    mandate_id = named if isinstance(named, str) and MANDATE_ID.fullmatch(named) else UNNAMED
    out = result_dir(prepared, mandate)
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)
    (out / "mandate.json").write_bytes(mandate)

    reset(repo, env)
    (repo / MANDATES).mkdir(parents=True, exist_ok=True)
    (repo / MANDATES / (mandate_id + ".json")).write_bytes(mandate)
    ran = run_tool(command, ["check", "--mandate", mandate_id, "--base", "main", "--no-run"], repo, env)
    card = run_tool(command, ["mandate", "show", mandate_id], repo, env)
    approvals = repo / git(repo, "rev-parse", "--git-path", "sdlc/mandate-approvals.json", env=env)
    reset(repo, env)

    (out / "output.txt").write_bytes(ran.stdout)
    (out / "stderr.txt").write_bytes(ran.stderr)
    (out / "card.txt").write_bytes(card.stdout)
    stamp = classes / ".stamp"
    verdict = {"task": record["task"], "mandate_id": mandate_id, "mandate_blob": blob_id(mandate), "exit_code": ran.returncode, "judged": False,
               "approval_record_present": approvals.exists(), "card_exit_code": card.returncode,
               "tool": {"classes": str(classes), "sources": stamp.read_text().strip() if stamp.is_file() else None}}
    if ran.returncode in (0, 1):
        try:
            parsed = parse_verdict(text(ran.stdout))
            if parsed["mandate_id"] != mandate_id:
                raise ValueError("the verdict is of the mandate %r" % parsed["mandate_id"])
            verdict.update(parsed)
            verdict.update(derive(parsed))
            verdict["exit_code_as_the_verdict_says"] = (ran.returncode == 1) == (parsed["scope"] == "OUTSIDE" or verdict["states"]["violated"] > 0)
            verdict["judged"] = True
        except ValueError as e:
            verdict["not_parsed"] = str(e)
    else:
        # exit code 3: the mandate could not be read or is not valid, and the tool gave no verdict
        verdict["tool_said"] = [line for line in text(ran.stderr).split("\n") if line.strip() and not line.startswith("Picked up ")][:20]
    write_json(out / "verdict.json", verdict)
    return verdict, out


# ---- views ----

def views(prepared, mandate_file):
    prepared = outside_the_kit(prepared, "the prepared task")
    mandate_file = Path(mandate_file)
    if not mandate_file.is_file():
        raise Refused("the mandate %s does not exist" % mandate_file)
    out = result_dir(prepared, mandate_file.read_bytes())
    if not (out / "verdict.json").is_file():
        raise Refused("%s holds no verdict of this mandate: run check first" % prepared)
    verdict = read_json(out / "verdict.json")
    if not verdict["judged"] or verdict["card_exit_code"] != 0:
        raise Refused("the tool gave no verdict of this mandate, so there is no short view of it")
    pr = (prepared / "task" / "pr.md").read_text(encoding="utf-8")
    diff = (prepared / "task" / "change.diff").read_bytes().decode("utf-8", "surrogateescape")
    card = (out / "card.txt").read_text(encoding="utf-8")

    full = "The pull request\n\n%s\nThe change\n\n%s" % (pr, diff)
    exceptions = [o for o in verdict["obligations"] if o["state"] != "satisfied"]
    printed = [line for o in exceptions for line in o["printed"]] + ([verdict["unresolved"]] if verdict["unresolved"] else [])
    n, hunk, digest, count = chosen_hunk(verdict["task"], diff)
    hunk_text = "".join(hunk["head"] + hunk["lines"]) if hunk else ""
    short = "The mandate\n\n%s\nLines of the verdict that are unknown, violated or not run\n\n%s\n\nOne part of the change, chosen by a rule that does not read the verdict\n\n%s" % (
        card if card.endswith("\n") else card + "\n", "\n".join(printed) if printed else "  none", hunk_text if hunk else "  the change has no hunk\n")
    (out / "full.txt").write_text(full, encoding="utf-8", errors="surrogateescape")
    (out / "short.txt").write_text(short, encoding="utf-8", errors="surrogateescape")

    def size(shown):
        return {"bytes": len(shown.encode("utf-8", "surrogateescape")), "lines": len(lines_of(shown))}

    card_lines = sum(1 for line in lines_of(card) if line.strip())
    exception_lines = len(exceptions) + (1 if verdict["unresolved"] else 0)
    counts = {"task": verdict["task"], "mandate_blob": verdict["mandate_blob"],
              "items": {"card_lines": card_lines, "exception_lines": exception_lines, "hunk": 1 if hunk else 0, "total": card_lines + exception_lines + (1 if hunk else 0)},
              "exception_detail_lines": sum(len(o["details"]) for o in exceptions),
              "hunk": {"index": n, "of": count, "path": hunk["path"], "header": hunk["header"], "sha256": digest, "lines": len(hunk["lines"])} if hunk else None,
              "full": size(full), "short": size(short),
              # section 6.5: the short view stands in for the diff only where the change is inside and nothing is violated
              "exception_review_applies": verdict["silent_none_violated"]}
    write_json(out / "views.json", counts)
    return counts, out


# ---- summarise ----

def word(value):
    return "-" if value is None else value if isinstance(value, str) else "yes" if value else "no"


def summarise(work, tasks_file=TASKS):
    """One table of ids, tracks, verdict words and counts. Nothing of a task's text, of a diff or of a mandate is in it."""
    work = Path(work).resolve()
    if not work.is_dir():
        raise Refused("the work folder %s does not exist" % work)
    tracks = {t["id"]: t.get("track", "?") for t in read_json(tasks_file).get("selected", [])} if Path(tasks_file).is_file() else {}
    head = ["task", "track", "mandate", "scope", "would be inside", "silent: all satisfied", "silent: none violated", "satisfied", "violated", "unknown", "not run",
            "items", "card lines", "exception lines", "hunk", "full bytes", "short bytes"]
    rows = []
    for folder in sorted(p for p in work.iterdir() if (p / "prepare.json").is_file()):
        record = read_json(folder / "prepare.json")
        start = [record["task"], tracks.get(record["task"], "?")]
        if record.get("status") != "prepared":
            rows.append(start + ["-", "not prepared"] + ["-"] * 13)
            continue
        results = sorted(p for p in (folder / "results").iterdir() if (p / "verdict.json").is_file()) if (folder / "results").is_dir() else []
        if not results:
            rows.append(start + ["-", "not checked"] + ["-"] * 13)
        for result in results:
            v = read_json(result / "verdict.json")
            row = start + [v["mandate_blob"][:12]]
            if not v["judged"]:
                row += ["no verdict"] + ["-"] * 7
            else:
                # derived again from the verdict as the tool printed it, so a verdict.json of an earlier harness reads the same
                d = derive(v)
                row += [v["scope"], word(d["would_be_inside"]), word(d["silent_all_satisfied"]), word(d["silent_none_violated"])] + [str(d["states"][s]) for s in STATES]
            if (result / "views.json").is_file():
                c = read_json(result / "views.json")
                row += [str(c["items"]["total"]), str(c["items"]["card_lines"]), str(c["items"]["exception_lines"]), str(c["items"]["hunk"]), str(c["full"]["bytes"]), str(c["short"]["bytes"])]
            else:
                row += ["-"] * 6
            rows.append(row)
    table = ["| " + " | ".join(head) + " |", "| " + " | ".join("---" for _ in head) + " |"] + ["| " + " | ".join(r) + " |" for r in rows]
    table.append("")
    for track in sorted({r[1] for r in rows}):
        mine = [r for r in rows if r[1] == track]
        judged = [r for r in mine if r[3] in ("INSIDE", "AMENDED", "OUTSIDE")]
        open_, measured = sum(r[5] == NOT_MEASURABLE for r in judged), sum(r[5] == "yes" for r in judged)
        all_satisfied_count = "%d silent (all satisfied)" % measured if not open_ else \
            "silent (all satisfied): %s in %d rows, %d among the others" % (NOT_MEASURABLE, open_, measured)
        table.append("track %s: %d rows, %d with a verdict, %d would be inside, %s, %d silent (none violated)" % (
            track, len(mine), len(judged), sum(r[4] == "yes" for r in judged), all_satisfied_count, sum(r[6] == "yes" for r in judged)))
    return "\n".join(table) + "\n"


# ---- the tool's classes ----

def build_tool(out, template=ROOT / "template"):
    """The tool compiled as its launcher does on first use (java .agent/Sdlc.java), and its classes copied out of the
    .agent folder: tests/e2e/conformance.py runs the tool the same way."""
    out, template = Path(out).resolve(), Path(template).resolve()
    if out.exists() and (not out.is_dir() or any(out.iterdir())):
        raise Refused("%s is there already and is not empty" % out)
    if not shutil.which("java"):
        raise Refused("java is not on the PATH")
    with tempfile.TemporaryDirectory(prefix="e-a-tool-") as tmp:
        kit = Path(tmp) / "kit"
        shutil.copytree(template / ".agent", kit / ".agent", ignore=shutil.ignore_patterns(".build"))
        r = run(["java", kit / ".agent" / "Sdlc.java", "help"], cwd=kit, env=own_env(tmp))
        if r.returncode != 0 or not (kit / ".agent" / ".build" / "sdlc" / "Main.class").is_file():
            raise Refused("the tool of %s does not compile (a JDK 17 or newer is needed):\n%s" % (template, text(r.stdout + r.stderr)[-2000:]))
        shutil.copytree(kit / ".agent" / ".build", out, dirs_exist_ok=True)
    return out


# ---- self-check ----

SAMPLE_ID = "sample_fix4_induce2"
SAMPLE_BASE = "c0df4965e81feae9a5270843c59ea714fece4e4b"
SAMPLE_HUNK = ("src/main/java/com/example/tally/Tally.java", "@@ -34,4 +34,9 @@ public final class Tally {")
SAMPLE_FILES = ["README.md", "pom.xml", "src/main/java/com/example/tally/Report.java", "src/main/java/com/example/tally/Tally.java", "src/test/java/com/example/tally/TallyTest.java"]
TEST = "src/test/java/com/example/tally/TallyTest.java"
NOT_RUN = ["  not run   scenarios found, ran and passed   [from the change's own test run]",
           "  not run   the change's own tests fail before it and pass after it   [from the change's own test run]"]
# two verdicts a run without people cannot produce, in the words of sdlc.check.MandateVerdict.print
PRINTED_INSIDE = """sdlc check --mandate m: 1 file changed against --base main (86ae793)

Mandate   An intent
          approved by Ada <ada@example.com> on 2026-11-14 (their own approval, recorded on this machine)

Scope     INSIDE   every changed file is inside the mandate, and the mandate is approved as it is

Evidence
  satisfied the mandate locks no tests   [read from git]
  satisfied build files and test configuration are unchanged   [read from git]
  satisfied scenarios found, ran and passed: 1 of 1   [from the change's own test run]
  satisfied the change's own tests: 1 fails before it and passes after it (0 approved with the mandate, 1 written with the change)   [from the change's own test run]
              src/test/java/ATest.java  a: fails before, passes after (a test written with the change)
  unresolved "this fails if it rains": the approver named no test that covers it

What this does not say
  - that the change is correct: the tests and the code come from the same author
"""
PRINTED_EDITED = """sdlc check --mandate m: 2 files changed against --base main (86ae793)

Mandate   An intent
          edited since it was approved by Ada <ada@example.com> on 2026-11-14: approve it again

Scope     AMENDED  every changed file is inside the mandate, but the mandate is not approved in the form it has now

Evidence
  satisfied the mandate locks no tests   [read from git]
  satisfied build files and test configuration are unchanged   [read from git]
  not run   scenarios found, ran and passed   [from the change's own test run]
  not run   the change's own tests fail before it and pass after it   [from the change's own test run]

What this does not say
"""


def sample_clone(folder):
    """The made-up project as a repository: the commit task.toml names, and after it the commit a clone has but a drafter
    must not see (the change, merged). Returns the full clone and a partial clone of it that lacks every file."""
    env = own_env(folder)
    env.update({k: v.replace("E-A harness", "E-A sample").replace("e-a@", "sample@") for k, v in WHO.items()})
    full = folder / "full"
    shutil.copytree(SAMPLE / "project", full)
    git(full, "init", "-q", "-b", "main", "--template=", env=env)
    git(full, "add", "-A", env=env)
    git(full, "commit", "-q", "-m", "The made-up project", env=env)
    base = git(full, "rev-parse", "HEAD", env=env)
    git(full, "apply", "--index", SAMPLE / "task" / SAMPLE_ID / "environment" / "pr_to_review.diff", env=env)
    git(full, "commit", "-q", "-m", "Report the mean of a tally", env=env)
    git(full, "config", "uploadpack.allowFilter", "true", env=env)
    git(full, "config", "uploadpack.allowAnySHA1InWant", "true", env=env)
    partial = folder / "partial"
    r = run(["git", "clone", "-q", "--filter=blob:none", "--no-checkout", full.as_uri(), partial], env=env)
    if r.returncode != 0:
        raise RuntimeError("cannot make a partial clone of the sample: %s" % text(r.stderr).strip())
    return base, full, partial


def made_up_task(folder, name, before, after, links=()):
    """A made-up task for a self-check: a project whose base commit holds the files `before` (path: bytes) and the links
    `links` (path, target), and whose next commit changes them to `after`; and a task folder whose diff is git's own.
    Returns the task folder, the project's repository and the diff's bytes."""
    env = own_env(folder)
    repo = folder / "clones" / name
    new_repository(repo, env)
    for path, content in before.items():
        (repo / path).parent.mkdir(parents=True, exist_ok=True)
        (repo / path).write_bytes(content)
    for path, target in links:
        (repo / path).symlink_to(target)
    git(repo, "add", "-A", env=env)
    git(repo, "commit", "-q", "-m", "A made-up project", env=env)
    base = git(repo, "rev-parse", "--verify", "HEAD", env=env)
    for path, content in after.items():
        (repo / path).write_bytes(content)
    diff = run(["git", "-C", repo, "diff", "--no-color", "--no-ext-diff"], env=env).stdout
    git(repo, "commit", "-q", "-a", "-m", "The change", env=env)
    task = folder / "tasks" / name
    (task / "environment").mkdir(parents=True)
    (task / "instruction.md").write_text("%s A made-up change\n\nIt changes one file.\n\n%s\n" % (TITLE, AFTER), encoding="utf-8")
    (task / "task.toml").write_text('[metadata]\nbase_commit = "%s"\n' % base, encoding="utf-8")
    (task / "environment" / "pr_to_review.diff").write_bytes(diff)
    return task, repo, diff


def cli(argv):
    """A command as the command line runs it: its exit code and what it printed."""
    out = io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
        code = main(argv)
    return code, out.getvalue()


def self_check(classes=None, keep=False):
    work = outside_the_kit(tempfile.mkdtemp(prefix="e-a-self-check-"), "the temporary folder")
    results = []

    def expect(what, got, want=True):
        results.append(got == want)
        print("%s %s%s" % ("PASS" if got == want else "FAIL", what, "" if got == want else "\n     got  %r\n     want %r" % (got, want)), flush=True)

    try:
        classes = Path(classes).resolve() if classes else build_tool(work / "classes")
        base, full, partial = sample_clone(work / "clones")
        task = SAMPLE / "task" / SAMPLE_ID
        diff = (task / "environment" / "pr_to_review.diff").read_text(encoding="utf-8")
        mandates = {n: SAMPLE / "mandates" / (n + ".json") for n in ("stays-inside", "leaves", "locks-a-test")}
        own = own_env(work)
        expect("the sample's files give the base commit its task.toml names", base, SAMPLE_BASE)
        expect("the partial clone of the sample lacks files of the base commit before it is used",
               any(x.startswith("?") for x in git(partial, "rev-list", "--objects", "--missing=print", SAMPLE_BASE + "^{tree}", "--", env=clone_env()).split()))

        # prepare
        code, said = cli(["prepare", "--task", str(task), "--clone", str(full), "--work", str(work / "w")])
        expect("prepare ends with exit code 0 and says so", (code, said.startswith("prepared " + SAMPLE_ID)), (0, True))
        p = work / "w" / SAMPLE_ID
        repo, record = p / "repo", read_json(p / "prepare.json")
        expect("prepare.json: prepared, 3 files, 4 hunks", (record["status"], record["changed_files"], record["hunks"]), ("prepared", 3, 4))
        expect("the branch main is the base commit", git(repo, "rev-parse", "--verify", "main", env=own), SAMPLE_BASE)
        expect("the branch change is one commit on main", git(repo, "rev-list", "--parents", "main..change", "--", env=own).split()[1:], [SAMPLE_BASE])
        expect("the repository holds nothing before the base commit", git(repo, "rev-list", "--count", "change", "--", env=own), "2")
        expect("the change is the diff: the three files it names, and its new method", (git(repo, "diff", "--name-only", "main", "change", "--", env=own).split("\n"),
               "return sum() / count();" in git(repo, "show", "change:src/main/java/com/example/tally/Tally.java", env=own)), (SAMPLE_FILES[2:], True))
        expect("the repository is on the branch change, and clean", (git(repo, "rev-parse", "--abbrev-ref", "HEAD", env=own), git(repo, "status", "--porcelain", env=own)), ("change", ""))
        expect("the repository has no .agent folder", (repo / ".agent").exists(), False)

        # what a drafter may see
        drafter = p / "drafter"
        checkout = drafter / "checkout"
        expect("drafter/ holds instruction.md and checkout/, and nothing else", sorted(x.name for x in drafter.iterdir()), ["checkout", "instruction.md"])
        told = (drafter / "instruction.md").read_text(encoding="utf-8")
        expect("drafter/instruction.md is the title and the description, without the lines for a review agent",
               (told.startswith("**PR title:** Report the mean of a tally\n"), told.rstrip().endswith("- One new test."), "SAMPLE-LINES" in told, AFTER in told), (True, True, False, False))
        expect("drafter/checkout holds the files of the base commit, and no other",
               sorted(str(x.relative_to(checkout)) for x in checkout.rglob("*") if x.is_file() and ".git" not in x.relative_to(checkout).parts), SAMPLE_FILES)
        expect("drafter/checkout is the project before the change", git(checkout, "rev-parse", "HEAD^{tree}", env=own), git(repo, "rev-parse", "--verify", "main^{tree}", env=own))
        expect("drafter/checkout is one commit made here, with no branch but main and no remote",
               (git(checkout, "rev-list", "--count", "--all", env=own), git(checkout, "for-each-ref", "--format=%(refname)", env=own), git(checkout, "remote", env=own),
                git(checkout, "rev-parse", "HEAD", env=own) != SAMPLE_BASE, (checkout / ".git" / "objects" / "info" / "alternates").exists()), ("1", "refs/heads/main", "", True, False))
        every = git(checkout, "cat-file", "--batch-all-objects", "--batch-check=%(objectname)", env=own).split()
        base_tree = git(repo, "rev-list", "--objects", "--no-object-names", "main^{tree}", "--", env=own).split()
        expect("drafter/checkout holds the objects of the base commit's tree and its one commit, and no object of the change",
               (sorted(every), any(x in every for x in git(repo, "rev-list", "--objects", "--no-object-names", "main..change", "--", env=own).split())),
               (sorted(base_tree + [git(checkout, "rev-parse", "HEAD", env=own)]), False))
        secret = [str(x.relative_to(drafter)) for x in drafter.rglob("*") if x.is_file() and "objects" not in x.relative_to(drafter).parts
                  and any(mark in x.read_bytes() for mark in (b"SAMPLE-GROUND-TRUTH", b"tally.mean()", b"@@ -", SAMPLE_ID.encode()))]
        expect("no file of drafter/ holds a line of the diff, the task's id or what task.toml, solution/ and tests/ say", secret, [])
        expect("no file of drafter/ has the name of a file a drafter may not see",
               [x.name for x in drafter.rglob("*") if x.name in ("task.toml", "pr_to_review.diff", "change.diff", "solution", "tests", "ground_truth.json", "fix.txt")], [])

        # check
        TOOL_CALLS.clear()
        code, said = cli(["check", "--prepared", str(p), "--mandate", str(mandates["stays-inside"]), "--classes", str(classes)])
        inside_dir = result_dir(p, mandates["stays-inside"].read_bytes())
        inside = read_json(inside_dir / "verdict.json")
        expect("check ends with exit code 0 and names the scope", (code, "scope AMENDED" in said), (0, True))
        expect("a change inside its mandate: AMENDED, because the mandate is not approved, and the tool's exit code 0",
               (inside["judged"], inside["scope"], inside["amended_cause"], inside["approval"], inside["exit_code"], inside["outside"]), (True, "AMENDED", NOT_APPROVED, "not approved", 0, []))
        expect("its obligations: 1 and 2 satisfied, 3 and 5 not run", [(o["number"], o["state"], o["source"]) for o in inside["obligations"]],
               [(1, "satisfied", "independent"), (2, "satisfied", "independent"), (3, "not run", "candidate-influenced"), (5, "not run", "candidate-influenced")])
        expect("its derived fields: would be inside; all satisfied is not measurable while a line is not run; silent where only a violated line counts",
               (inside["would_be_inside"], inside["silent_all_satisfied"], inside["silent_none_violated"], inside["states"]), (True, NOT_MEASURABLE, True, {"satisfied": 2, "violated": 0, "unknown": 0, "not run": 2}))
        expect("the verdict is of this change against this base: the tool counts the three files and the mandate's own",
               (inside["files_the_tool_counted"], inside["base"], SAMPLE_BASE.startswith(inside["base_commit_short"]), inside["exit_code_as_the_verdict_says"]), (4, "--base main", True, True))
        expect("the raw output, the card and the mandate are saved as they were",
               ((inside_dir / "output.txt").read_text().startswith("sdlc check --mandate stays-inside: 4 files changed against --base main (c0df496)\n"),
                (inside_dir / "card.txt").read_text().startswith("Mandate stays-inside\n"), (inside_dir / "mandate.json").read_bytes() == mandates["stays-inside"].read_bytes(),
                (inside_dir / "card.txt").read_text().rstrip().endswith("This mandate is the file with blob " + inside["mandate_blob"])), (True, True, True, True))

        code, _ = cli(["check", "--prepared", str(p), "--mandate", str(mandates["leaves"]), "--classes", str(classes)])
        leaves = read_json(result_dir(p, mandates["leaves"].read_bytes()) / "verdict.json")
        expect("a change that leaves its mandate: OUTSIDE with the files, the tool's exit code 1, and the harness still ends with 0",
               (code, leaves["scope"], leaves["exit_code"], leaves["outside"], leaves["amended_cause"]), (0, "OUTSIDE", 1, [SAMPLE_FILES[2], TEST], None))
        expect("its derived fields: not inside, not silent", (leaves["would_be_inside"], leaves["silent_all_satisfied"], leaves["silent_none_violated"], leaves["exit_code_as_the_verdict_says"]),
               (False, False, False, True))

        cli(["check", "--prepared", str(p), "--mandate", str(mandates["locks-a-test"]), "--classes", str(classes)])
        locks_dir = result_dir(p, mandates["locks-a-test"].read_bytes())
        locks = read_json(locks_dir / "verdict.json")
        expect("a change that edits a locked test: inside, obligation 1 violated with the file, 4 of 5 lines to read",
               (locks["scope"], locks["exit_code"], [(o["number"], o["state"]) for o in locks["obligations"]], locks["obligations"][0]["details"]),
               ("AMENDED", 1, [(1, "violated"), (2, "satisfied"), (3, "not run"), (4, "not run"), (5, "not run")], [TEST + " is not the file the mandate names"]))
        expect("its derived fields: would be inside, and silent under neither definition",
               (locks["would_be_inside"], locks["silent_all_satisfied"], locks["silent_none_violated"], locks["exit_code_as_the_verdict_says"]), (True, False, False, True))

        cli(["check", "--prepared", str(p), "--mandate", str(mandates["stays-inside"]), "--classes", str(classes)])
        expect("the first mandate again, after the others: the same verdict (an earlier mandate is no part of the change)", read_json(inside_dir / "verdict.json"), inside)
        expect("after the checks the repository is the change again, with no mandate left in it",
               (git(repo, "status", "--porcelain", "--ignored", env=own), (repo / "docs").exists(), git(repo, "rev-parse", "HEAD", env=own)), ("", False, record["change"]))

        broken = work / "broken.json"
        broken.write_text('{"mandate": "v0", "id": "broken", "intent": "No scope and no test"}\n')
        code, _ = cli(["check", "--prepared", str(p), "--mandate", str(broken), "--classes", str(classes)])
        none = read_json(result_dir(p, broken.read_bytes()) / "verdict.json")
        expect("a mandate that is not valid: no verdict, the tool's exit code 3, and no derived field",
               (code, none["judged"], none["exit_code"], none.get("scope"), none.get("would_be_inside"), none.get("silent_none_violated"), any("not a valid mandate" in x for x in none["tool_said"])),
               (0, False, 3, None, None, None, True))
        expect("no approval: no record in any repository made here, and the tool was asked for check and mandate show only",
               ([v["approval_record_present"] for v in (inside, leaves, locks, none)], list(p.rglob("mandate-approvals.json")), sorted({" ".join(c[:2]) for c in TOOL_CALLS})),
               ([False] * 4, [], ["check --mandate", "mandate show"]))
        code, said = cli(["check", "--prepared", str(p), "--mandate", str(mandates["stays-inside"]), "--classes", str(ROOT / "template" / ".agent" / ".build")])
        expect("classes inside a .agent folder are refused: from there the tool would work in another repository", (code, ".agent" in said), (3, True))

        # the two verdicts no run of the harness produces
        v = parse_verdict(PRINTED_INSIDE)
        d = derive(v)
        expect("a printed INSIDE verdict: inside, silent under both definitions, the unresolved line kept",
               (v["scope"], d["amended_cause"], d["would_be_inside"], d["silent_all_satisfied"], d["silent_none_violated"], v["unresolved"].startswith("  unresolved "), len(v["obligations"][3]["details"])),
               ("INSIDE", None, True, True, True, True, 1))
        v = parse_verdict(PRINTED_EDITED)
        d = derive(v)
        expect("a printed AMENDED verdict of a mandate edited after approval: the other cause, and not inside",
               (v["scope"], d["amended_cause"], d["would_be_inside"], d["silent_all_satisfied"], d["silent_none_violated"]), ("AMENDED", EDITED, False, False, False))
        try:
            parse_verdict(PRINTED_EDITED.replace("  not run   scenarios", "  maybe     scenarios"))
            fits = True
        except ValueError:
            fits = False
        expect("a printed verdict with a line the harness does not know is not parsed", fits, False)

        # views
        code, said = cli(["views", "--prepared", str(p), "--mandate", str(mandates["stays-inside"])])
        counts = read_json(inside_dir / "views.json")
        full_text, short_text = (inside_dir / "full.txt").read_text(), (inside_dir / "short.txt").read_text()
        card = (inside_dir / "card.txt").read_text()
        expect("views ends with exit code 0", code, 0)
        expect("full.txt: the title, the description and the whole diff, without the lines for a review agent",
               (told in full_text, full_text.endswith(diff), "SAMPLE-LINES" in full_text, "SAMPLE-GROUND-TRUTH" in full_text), (True, True, False, False))
        expect("short.txt: the card as the tool printed it, and each line of the verdict that is not run",
               (card in short_text, [line for line in short_text.splitlines() if line.startswith("  not run")], "  satisfied" in short_text), (True, NOT_RUN, False))
        expect("short.txt: one hunk, the one with the smallest SHA-256 (the third of four), under its file's header",
               ([line for line in short_text.splitlines() if line.startswith("@@")], short_text.count("diff --git "), "+++ b/" + SAMPLE_HUNK[0] in short_text,
                short_text.endswith("+        return sum() / count();\n+    }\n }\n")), ([SAMPLE_HUNK[1]], 1, True, True))
        expect("the hunk's SHA-256 is the smallest of the four", (counts["hunk"]["sha256"], counts["hunk"]["index"], counts["hunk"]["of"], counts["hunk"]["path"], counts["hunk"]["header"]),
               (min(hashlib.sha256(("%s\n%s\n%s" % (SAMPLE_ID, f, h)).encode()).hexdigest() for f, h in (
                   (SAMPLE_FILES[2], "@@ -8,6 +8,6 @@ public final class Report {"), (SAMPLE_FILES[3], "@@ -3,7 +3,7 @@ package com.example.tally;"), SAMPLE_HUNK,
                   (TEST, "@@ -30,4 +30,14 @@ class TallyTest {"))), 2, 4) + SAMPLE_HUNK)
        expect("views.json: 14 lines of the card, 2 lines of the verdict and 1 hunk are 17 items; the sizes are those of the files",
               (counts["items"], counts["exception_detail_lines"], counts["full"], counts["short"], counts["exception_review_applies"]),
               ({"card_lines": 14, "exception_lines": 2, "hunk": 1, "total": 17}, 0, {"bytes": len(full_text.encode()), "lines": len(lines_of(full_text))},
                {"bytes": len(short_text.encode()), "lines": len(lines_of(short_text))}, True))
        cli(["views", "--prepared", str(p), "--mandate", str(mandates["locks-a-test"])])
        locks_counts, locks_short = read_json(locks_dir / "views.json"), (locks_dir / "short.txt").read_text()
        expect("the short view of the mandate with a locked test: the violated line with its detail, three lines not run, the same hunk",
               (locks_counts["items"]["exception_lines"], locks_counts["exception_detail_lines"], locks_counts["hunk"]["header"], locks_counts["exception_review_applies"],
                "  violated  locked tests are the files the mandate names (1)   [read from git]\n" + " " * 14 + TEST + " is not the file the mandate names\n" in locks_short),
               (4, 1, SAMPLE_HUNK[1], False, True))
        code, said = cli(["views", "--prepared", str(p), "--mandate", str(broken)])
        expect("no views of a mandate the tool gave no verdict of", code, 3)

        # a task that cannot be prepared, and the same task from a partial clone
        bad = work / "tasks" / "sample_bad"
        shutil.copytree(task, bad)
        (bad / "environment" / "pr_to_review.diff").write_text(diff.replace("     public boolean isEmpty() {", "     public boolean isVoid() {"))
        code, said = cli(["prepare", "--task", str(bad), "--clone", str(full), "--work", str(work / "w")])
        bad_record = read_json(work / "w" / "sample_bad" / "prepare.json")
        expect("a diff that does not apply: not prepared, with git's reason, exit code 2, and no repository and no drafter folder",
               (code, bad_record["status"], "does not apply" in bad_record["reason"] and "Tally.java" in bad_record["reason"], sorted(x.name for x in (work / "w" / "sample_bad").iterdir())),
               (2, "not prepared", True, ["prepare.json"]))
        moved = work / "tasks" / "sample_moved"
        shutil.copytree(task, moved)
        (moved / "environment" / "pr_to_review.diff").write_text(diff.replace("@@ -34,4 +34,9 @@", "@@ -31,4 +31,9 @@"))
        code, _ = cli(["prepare", "--task", str(moved), "--clone", str(full), "--work", str(work / "w")])
        expect("a diff whose hunk fits only at other lines than it names: not prepared",
               (code, "other lines" in read_json(work / "w" / "sample_moved" / "prepare.json").get("reason", "")), (2, True))
        other = work / "tasks" / "sample_plain"
        shutil.copytree(task, other)
        (other / "instruction.md").write_text("A title\n\nA description with no line to cut at.\n")
        code, _ = cli(["prepare", "--task", str(other), "--clone", str(full), "--work", str(work / "w")])
        expect("an instruction.md of another shape: not prepared, the whole file is not passed on",
               (code, "title" in read_json(work / "w" / "sample_plain" / "prepare.json").get("reason", "")), (2, True))
        code, _ = cli(["prepare", "--task", str(task), "--clone", str(partial), "--work", str(work / "partial")])
        q = work / "partial" / SAMPLE_ID
        expect("from a partial clone: the same two branches, after git fetched the files of the base commit",
               (code, read_json(q / "prepare.json").get("main"), read_json(q / "prepare.json").get("change"), read_json(q / "prepare.json").get("objects_fetched_into_the_clone", 0) > 0),
               (0, record["main"], record["change"], True))
        code, said = cli(["prepare", "--task", str(task), "--clone", str(full), "--work", str(HERE / "work")])
        expect("a work folder inside the kit's repository is refused", (code, (HERE / "work").exists()), (3, False))

        # any checkout of the kit: the one this runs from, the main one and each worktree
        kit = work / "kit" / "main-checkout"
        new_repository(kit, own)
        git(kit, "commit", "-q", "--allow-empty", "-m", "A made-up kit", env=own)
        tree = work / "kit" / "a-worktree"
        git(kit, "worktree", "add", "-q", "--detach", tree, env=own)
        (work / "kit" / "link-into-main").symlink_to(kit)

        def refused(path, root):
            try:
                outside_the_kit(path, "the work folder", root)
                return False
            except Refused:
                return True

        expect("from a worktree, a folder in the main checkout is refused, and from the main checkout one in the worktree; a link into it too",
               (refused(kit / "e-a-work", tree), refused(tree / "e-a-work", kit), refused(work / "kit" / "link-into-main" / "e-a-work", tree), refused(work / "elsewhere", tree)),
               (True, True, True, False))
        expect("where git cannot list the checkouts, every folder is refused", refused(work / "elsewhere", work / "kit"), True)

        # projects that git handles and str.splitlines would not: folders named after the branches, lines with other line breaks
        odd = work / "odd"
        task_f, clone_f, _ = made_up_task(odd, "folders", {"main/A.java": b"class A {}\n", "change/B.java": b"class B {}\n"}, {"main/A.java": b"class A { int x; }\n"})
        code, said = cli(["prepare", "--task", str(task_f), "--clone", str(clone_f), "--work", str(odd / "w")])
        expect("a project with folders named main and change at its root is prepared", (code, read_json(odd / "w" / "folders" / "prepare.json").get("changed_files")), (0, 1))
        scoped = odd / "scoped.json"
        scoped.write_text('{"mandate": "v0", "id": "scoped", "intent": "A holds a number", "scope": {"paths": ["main/**"]}, "oracle": {"scenarios": ["main/ATest.java"]}}\n')
        code, said = cli(["check", "--prepared", str(odd / "w" / "folders"), "--mandate", str(scoped), "--classes", str(classes)])
        checked = result_dir(odd / "w" / "folders", scoped.read_bytes()) / "verdict.json"
        folders_verdict = read_json(checked) if checked.is_file() else {}
        expect("and checked: a verdict, and the repository is the change again", (code, folders_verdict.get("judged"), folders_verdict.get("scope"),
               git(odd / "w" / "folders" / "repo", "rev-parse", "--abbrev-ref", "HEAD", env=own) if code == 0 else None), (0, True, "AMENDED", "change"))
        numbered = [b"line %d\n" % n for n in range(1, 21)]
        cases = {"a carriage return inside a line of a file with CRLF ends": ([b"a\r\n", b"b\r\n", b"c\r\n"], {1: b"b\rmore\r\n"}, 1),
                 "a form feed inside a line": (numbered, {2: b"x\fy\n"}, 1),
                 "a form feed alone on a line of context": (numbered[:5] + [b"\f\n"] + numbered[5:], {3: b"three\n", 17: b"seventeen\n"}, 2),
                 "a line separator of Unicode inside a line": (numbered, {2: "x\u2028y\n".encode()}, 1)}
        for n, (what, (before, edits, count)) in enumerate(cases.items()):
            after = [edits.get(i, line) for i, line in enumerate(before)]
            task_o, clone_o, raw = made_up_task(odd, "lines%d" % n, {"F.txt": b"".join(before)}, {"F.txt": b"".join(after)})
            code, _ = cli(["prepare", "--task", str(task_o), "--clone", str(clone_o), "--work", str(odd / "w")])
            text_of = raw.decode("utf-8", "surrogateescape")
            try:
                found = hunks(text_of)
                _, chosen, _, of = chosen_hunk("lines%d" % n, text_of)
                # the chosen hunk as the diff has it: from its header line to the next header, cut out of the text, not out of lines
                rest = text_of[text_of.index(chosen["header"] + "\n"):]
                ends = [i + 1 for i in (rest.find("\n@@ "), rest.find("\ndiff --git ")) if i >= 0]
                got = (code, of, "".join("".join((x["head"] if i == 0 else []) + x["lines"]) for i, x in enumerate(found)).encode("utf-8", "surrogateescape"),
                       "".join(chosen["lines"]) == (rest[:min(ends)] if ends else rest))
            except ValueError as e:
                got = (code, str(e))
            expect("%s: prepared; the hunks are the diff byte for byte, and the chosen one is whole" % what, got, (0, count, raw, True))

        # summarise
        code, table = cli(["summarise", "--work", str(work / "w"), "--tasks", str(SAMPLE / "tasks.json")])
        rows = [[c.strip() for c in line.strip("|").split("|")] for line in table.splitlines() if line.startswith("| sample")]
        # the rows of one task are in the order of their mandates' blob ids
        mine = sorted([[none["mandate_blob"][:12], "no verdict"] + ["-"] * 13,
                       [locks["mandate_blob"][:12], "AMENDED", "yes", "no", "no", "1", "1", "0", "3", "22", "17", "4", "1", str(locks_counts["full"]["bytes"]), str(locks_counts["short"]["bytes"])],
                       [inside["mandate_blob"][:12], "AMENDED", "yes", NOT_MEASURABLE, "yes", "2", "0", "0", "2", "17", "14", "2", "1", str(counts["full"]["bytes"]), str(counts["short"]["bytes"])],
                       [leaves["mandate_blob"][:12], "OUTSIDE", "no", "no", "no", "2", "0", "0", "2"] + ["-"] * 6])
        expect("the table: one row for each verdict with its counts, and one for each task that is not prepared", (code, rows),
               (0, [["sample_bad", "?", "-", "not prepared"] + ["-"] * 13] + [[SAMPLE_ID, "fix"] + r for r in mine]
                + [["sample_moved", "?", "-", "not prepared"] + ["-"] * 13, ["sample_plain", "?", "-", "not prepared"] + ["-"] * 13]))
        expect("the table: the sums of the track, and count (b) as the protocol words it, not as a 0",
               ("track fix: 4 rows, 3 with a verdict, 2 would be inside, silent (all satisfied): not measurable without test runs in 1 rows, 0 among the others, 1 silent (none violated)" in table,
                [line for line in table.split("\n") if line.startswith("track fix:") and "0 silent (all satisfied)" in line]), (True, []))
        expect("the table holds nothing of the task's text, of the diff, of a mandate or of a path",
               [mark for mark in ("mean", "Tally", "tally", "stays-inside", "locks-a-test", "leaves", "src/", "@@", "Report") if mark in table], [])
    finally:
        if keep:
            print("kept: %s" % work)
        else:
            shutil.rmtree(work, ignore_errors=True)
    print("%d/%d self-checks passed" % (sum(results), len(results)))
    return 0 if results and all(results) else 1


# ---- the command line ----

def main(argv=None):
    ap = argparse.ArgumentParser(description="The harness of experiment E-A: no model, no test run, no approval.")
    sub = ap.add_subparsers(dest="command", required=True)
    c = sub.add_parser("tool", help="compile the kit's tool into a folder outside any .agent folder")
    c.add_argument("--out", required=True)
    c.add_argument("--template", default=str(ROOT / "template"))
    c = sub.add_parser("prepare", help="a task folder and a clone into a repository with the branches main and change, and the folder a drafter may see")
    c.add_argument("--task", required=True, help="the task folder: instruction.md, task.toml, pr_to_review.diff (also under environment/)")
    c.add_argument("--clone", required=True, help="a local clone of the project; it may be a partial clone")
    c.add_argument("--work", required=True, help="where the task's folder is made, outside the kit's repository")
    c.add_argument("--task-id", help="the task's id; the name of the task folder by default")
    c.add_argument("--replace", action="store_true", help="remove what an earlier prepare made of this task, its results included")
    for name, what in (("check", "run sdlc check --mandate on the prepared change, and save the verdict"), ("views", "write the two texts a reviewer gets, and their counts")):
        c = sub.add_parser(name, help=what)
        c.add_argument("--prepared", required=True, help="the task's folder that prepare made")
        c.add_argument("--mandate", required=True, help="the mandate file")
        if name == "check":
            c.add_argument("--classes", required=True, help="the compiled tool, from the command tool")
    c = sub.add_parser("summarise", help="one table over every task of a work folder: ids, verdict words and counts")
    c.add_argument("--work", required=True)
    c.add_argument("--tasks", default=str(TASKS), help="the list of the tasks, for the track of each")
    c = sub.add_parser("self-check", help="run everything on the made-up sample and compare")
    c.add_argument("--classes", help="the compiled tool; compiled afresh from this checkout by default")
    c.add_argument("--keep", action="store_true", help="keep the work folder")
    args = ap.parse_args(argv)
    try:
        if args.command == "tool":
            print("the tool's classes: %s" % build_tool(args.out, args.template))
        elif args.command == "prepare":
            record = prepare(args.task, args.clone, args.work, args.task_id, args.replace)
            if record["status"] != "prepared":
                print("not prepared %s: %s" % (record["task"], record["reason"]))
                return 2
            print("prepared %s: main %s, change %s, %d files, %d hunks" % (record["task"], record["main"][:7], record["change"][:7], record["changed_files"], record["hunks"]))
        elif args.command == "check":
            v, out = check(args.prepared, args.mandate, args.classes)
            if v["judged"]:
                print("%s %s: scope %s%s; would be inside: %s; silent (every obligation satisfied): %s; silent (none violated): %s" % (
                    v["task"], v["mandate_blob"][:12], v["scope"], " (%s)" % v["amended_cause"] if v["amended_cause"] else "",
                    word(v["would_be_inside"]), word(v["silent_all_satisfied"]), word(v["silent_none_violated"])))
            else:
                print("%s %s: no verdict (the tool's exit code %d)%s" % (v["task"], v["mandate_blob"][:12], v["exit_code"], ": " + v["not_parsed"] if "not_parsed" in v else ""))
            print("saved in %s" % out)
        elif args.command == "views":
            counts, out = views(args.prepared, args.mandate)
            print("%s %s: %d items to read (%d lines of the card, %d of the verdict, %d hunk); full.txt %d bytes, short.txt %d bytes" % (
                counts["task"], counts["mandate_blob"][:12], counts["items"]["total"], counts["items"]["card_lines"], counts["items"]["exception_lines"], counts["items"]["hunk"],
                counts["full"]["bytes"], counts["short"]["bytes"]))
            print("saved in %s" % out)
        elif args.command == "summarise":
            print(summarise(args.work, args.tasks), end="")
        else:
            return self_check(args.classes, args.keep)
    except (Refused, RuntimeError, subprocess.TimeoutExpired, OSError) as e:
        print("harness: %s" % e, file=sys.stderr)
        return 3
    return 0


if __name__ == "__main__":
    sys.exit(main())
