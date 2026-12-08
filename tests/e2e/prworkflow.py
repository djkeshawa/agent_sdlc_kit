"""The report job of .github/workflows/sdlc-pr-report.yml, its own script run as GitHub Actions runs it: in a checkout made the way
actions/checkout makes one with fetch-depth 0 for a pull request (the heads of the base repository as origin/*, the merge commit checked out),
with the test reports in RUNNER_TEMP, and with a stand-in for docker that runs the tool's classes with only the mounts and the variables the
script gives the container. Its first step fetches the host's record of the pull request with the fake gh, which the mock answers. Run by
flow.py in its namespace, with flow.py's mock; by hand: python3 -I tests/e2e/prworkflow.py TEMPLATE BUILD WORKDIR, with BUILD a copy of a
self-test copy's .agent/.build outside any .agent folder, and a mock of its own."""
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import textwrap
import time
import urllib.request
from pathlib import Path
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    # flow.py runs this file inside its own namespace (exec), so these names are flow.py's. They are
    # named here, one by one, so that the lint knows them and still reports any other undefined name.
    from flow import PORT, PROJ, WORK  # noqa: F401

if "RESULTS" not in globals():
    RESULTS = []

    def check(name, ok, detail=""):
        RESULTS.append((name, bool(ok)))
        print(("PASS " if ok else "FAIL ") + name + ("" if ok or not detail else "\n      " + detail.strip().replace("\n", "\n      ")[:3000]))

WF_ADVISORY = "> **ADVISORY.** This report does not block a merge, and no saving in review effort is claimed from it."
WF_DIGEST = "ghcr.io/acme/sdlc@sha256:" + "ab" * 32
WF_PASSED = '<?xml version="1.0" encoding="UTF-8"?>\n<testsuite name="%s"><testcase classname="%s" name="%s"/></testsuite>\n'
WF_FETCH = "Fetch the reviews from the host"
WF_COUNTS = "- approval: **unknown**: a review counts by the rule, and this version of the report does not act on it yet: review 101 by `lead` on commit "

# docker run as the script calls it: the image must be SDLC_IMAGE; the tool runs in the folder mounted at /repo, with the mounted folders for the
# container's paths, and with no variable of the job but those named with -e.
WF_DOCKER = r'''
import json, os, subprocess, sys
args = sys.argv[1:]
log = os.environ["FAKE_DOCKER_LOG"]
with open(log, "a") as f:
    f.write(json.dumps(args) + "\n")
assert args[0] == "run", args
i, mounts, names = 1, [], []
while args[i].startswith("-"):
    flag = args[i]
    if flag in ("--rm",):
        i += 1
        continue
    value = args[i + 1]
    if flag == "-v":
        parts = value.split(":")
        mounts.append((parts[1], parts[0], parts[2:] == ["ro"]))
    elif flag == "-e":
        names.append(value)
    elif flag not in ("--network", "--user"):
        sys.exit("the stand-in for docker does not know " + flag)
    i += 2
image, rest = args[i], args[i + 1:]
assert image == os.environ["FAKE_DOCKER_IMAGE"], image
def host(p):
    for inside, outside, _ in sorted(mounts, key=lambda m: -len(m[0])):
        if p == inside or p.startswith(inside + "/"):
            return outside + p[len(inside):]
    return p
repo = [m for m in mounts if m[0] == "/repo"][0]
env = {"PATH": os.environ["PATH"], "HOME": os.environ["FAKE_DOCKER_HOME"]}
for n in names:
    if n in os.environ:
        env[n] = os.environ[n]
sys.exit(subprocess.run(["java", "-cp", os.environ["FAKE_DOCKER_BUILD"], "sdlc.Main"] + [host(a) for a in rest], cwd=repo[1], env=env).returncode)
'''


def _wf_step_run(text, name):
    """The run script of the step with this name, as the runner gets it."""
    lines = text.splitlines()
    start = next(i for i, line in enumerate(lines) if line.strip() == "- name: " + name)
    step_indent = len(lines[start]) - len(lines[start].lstrip())
    for i in range(start + 1, len(lines)):
        line = lines[i]
        indent = len(line) - len(line.lstrip())
        if line.strip() and indent <= step_indent:
            break
        m = re.match(r"\s*run:\s*(.*)$", line)
        if not m:
            continue
        if m.group(1) not in ("|", ">"):
            return m.group(1) + "\n"
        body = []
        for more in lines[i + 1:]:
            if more.strip() and len(more) - len(more.lstrip()) <= indent:
                break
            body.append(more)
        return textwrap.dedent("\n".join(body)).strip("\n") + "\n"
    raise AssertionError("no run in the step " + name)


# What the runner puts for the expressions of the fetch step's env, with the number of the pull request the mock holds. Any other expression there fails the run.
WF_EVENT = {"github.token": "fake-token-of-the-run", "github.repository": "acme/shop"}


def _wf_step_env(text, name, event):
    """The env of the step with this name, each ${{ }} replaced as the runner replaces it from the event."""
    lines = text.splitlines()
    start = next(i for i, line in enumerate(lines) if line.strip() == "- name: " + name)
    step_indent = len(lines[start]) - len(lines[start].lstrip())
    out = {}
    for i in range(start + 1, len(lines)):
        line = lines[i]
        indent = len(line) - len(line.lstrip())
        if line.strip() and indent <= step_indent:
            break
        if line.strip() != "env:":
            continue
        for more in lines[i + 1:]:
            if more.strip() and len(more) - len(more.lstrip()) <= indent:
                break
            m = re.match(r"\s*([A-Za-z_][A-Za-z0-9_]*):\s*(.*)$", more)
            if m:
                out[m.group(1)] = re.sub(r"\$\{\{\s*(.*?)\s*}}", lambda e: event[e.group(1)], m.group(2))
        break
    return out


def _wf_mock(work):
    """The port of the mock that stands in for the host: flow.py's, or one of this file's own when it runs by hand."""
    if "PORT" in globals():
        return str(PORT), None
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    log = open(work / "mock.log", "w")
    proc = subprocess.Popen([sys.executable, "-I", str(Path(__file__).resolve().parent / "mock.py"), str(port)], stdout=log, stderr=log)
    for _ in range(100):
        try:
            urllib.request.urlopen("http://127.0.0.1:%d/__admin/state" % port).read()
            return str(port), proc
        except OSError:
            time.sleep(0.1)
    proc.kill()
    raise AssertionError("the mock did not start")


def _pr_workflow_checks(workflow, build, work):
    port, mock = _wf_mock(work)
    try:
        _pr_workflow_run(workflow, build, work, port)
    finally:
        if mock:
            mock.kill()


def _pr_workflow_run(workflow, build, work, port):
    # nothing of the caller's shell that names a token for gh, a base or a text of a pull request, or a repository for git
    env = {k: v for k, v in os.environ.items()
           if k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET", "SDLC_PR_BODY") and not k.upper().startswith(("GIT_", "GH_"))
           and k.upper() not in ("GITHUB_TOKEN", "GITHUB_REPOSITORY")}
    env["MOCK_PORT"] = port
    text = workflow.read_text()
    origin, seed, ws, temp, bin_, marks = (work / n for n in ("origin.git", "seed", "workspace", "runner-temp", "bin", "marks"))
    for d in (seed, ws, temp, bin_, marks):
        d.mkdir(parents=True)

    def git(*a, cwd):
        r = subprocess.run(["git", "-c", "user.name=probe", "-c", "user.email=probe@example.com", "-c", "commit.gpgsign=false",
                            "-c", "core.hooksPath=/dev/null", *a], cwd=cwd, capture_output=True, text=True, env=env)
        assert r.returncode == 0, r.stderr
        return r.stdout

    def write(rel, content):
        p = seed / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(content)

    # the base repository: main with its rules and an approved mandate; the pull request's branch; the merge commit GitHub makes for the event
    git("init", "-q", "--bare", "-b", "main", str(origin), cwd=work)
    git("init", "-q", "-b", "main", cwd=seed)
    write(".agent/sdlc.yml", "delivery:\n  baseBranch: main\n")
    write("pom.xml", "<project/>\n")
    write("src/main/java/shop/Cart.java", "package shop;\npublic class Cart { public int total() { return 0; } }\n")
    write("docs/mandates/empty-cart.json", """{
  "mandate": "v0",
  "id": "empty-cart",
  "intent": "An empty cart totals zero, not an error",
  "scope": { "paths": ["src/**"] },
  "oracle": { "scenarios": ["src/test/java/shop/EmptyCartTest.java#totalsZero"] }
}
""")
    git("add", "-A", cwd=seed)
    git("commit", "-qm", "base", cwd=seed)
    git("remote", "add", "origin", str(origin), cwd=seed)
    git("push", "-q", "origin", "main", cwd=seed)
    git("switch", "-q", "-c", "empty-cart", cwd=seed)
    write("src/main/java/shop/Cart.java", "package shop;\npublic class Cart { public int total() { return 0 + 0; } }\n")
    write("src/test/java/shop/EmptyCartTest.java", "package shop;\npublic class EmptyCartTest {}\n")
    git("add", "-A", cwd=seed)
    git("commit", "-qm", "an empty cart totals zero", cwd=seed)
    git("push", "-q", "origin", "empty-cart:refs/pull/7/head", cwd=seed)
    git("switch", "-q", "--detach", "main", cwd=seed)
    git("merge", "-q", "--no-ff", "-m", "Merge the pull request into main", "empty-cart", cwd=seed)
    merge = git("rev-parse", "HEAD", cwd=seed).strip()
    git("push", "-q", "origin", "HEAD:refs/pull/7/merge", cwd=seed)
    # main moves on after the event, before the job checks out
    git("switch", "-q", "main", cwd=seed)
    write("README.md", "later on main\n")
    git("add", "-A", cwd=seed)
    git("commit", "-qm", "later on main", cwd=seed)
    git("push", "-q", "origin", "main", cwd=seed)

    # what actions/checkout does with fetch-depth 0 for a pull_request event
    git("init", "-q", cwd=ws)
    git("remote", "add", "origin", str(origin), cwd=ws)
    git("fetch", "-q", "--prune", "--no-recurse-submodules", "origin", "+refs/heads/*:refs/remotes/origin/*", "+refs/tags/*:refs/tags/*",
        "+%s:refs/remotes/pull/7/merge" % merge, cwd=ws)
    git("checkout", "-q", "--force", "refs/remotes/pull/7/merge", cwd=ws)

    # a second pull request whose report is longer than a step summary holds: many files outside the mandate, named in 3-byte characters
    git("switch", "-q", "-c", "big", "main", cwd=seed)
    for i in range(6000):
        write("out/" + "\u20ac" * 80 + "%05d.txt" % i, "x\n")
    git("add", "-A", cwd=seed)
    git("commit", "-qm", "many files", cwd=seed)
    git("switch", "-q", "--detach", "main", cwd=seed)
    git("merge", "-q", "--no-ff", "-m", "Merge the second pull request into main", "big", cwd=seed)
    big = git("rev-parse", "HEAD", cwd=seed).strip()
    git("push", "-q", "origin", "HEAD:refs/pull/8/merge", cwd=seed)
    ws8 = work / "workspace-8"
    ws8.mkdir()
    git("init", "-q", cwd=ws8)
    git("remote", "add", "origin", str(origin), cwd=ws8)
    git("fetch", "-q", "--prune", "--no-recurse-submodules", "origin", "+refs/heads/*:refs/remotes/origin/*", "+%s:refs/remotes/pull/8/merge" % big, cwd=ws8)
    git("checkout", "-q", "--force", "refs/remotes/pull/8/merge", cwd=ws8)

    docker = bin_ / "docker"
    docker.write_text("#!" + sys.executable + "\n" + WF_DOCKER)
    os.chmod(docker, 0o755)
    # the fake gh, first on the PATH, so that no call reaches a real gh
    shutil.copy(Path(__file__).resolve().parent / "bin" / "gh", bin_ / "gh")
    os.chmod(bin_ / "gh", 0o755)
    log = work / "docker.log"
    summary = work / "summary.md"
    body = ("Fixes the empty cart.\n\nMandate: empty-cart\n\n$(touch %s) `touch %s` \"; touch %s; \"\n"
            % (marks / "dollar", marks / "tick", marks / "quote"))
    image = re.search(r"^\s*SDLC_IMAGE:\s*(\S+)", text, re.M).group(1)

    def job(image, base="main", workspace=ws, text_of_pr=body, host=None, event=None, leftover=None, fetch_only=False, lang=None):
        """The report job's run steps in order. With host, the mock holds that record of the pull request and the fetch step runs first, with
        the values of event in place of the event's; leftover holds files already in the host's folder when the job starts; lang is the
        locale the steps run in."""
        for f in (summary, log):
            if f.exists():
                f.unlink()
        shutil.rmtree(temp)
        temp.mkdir()
        for name, content in (leftover or {}).items():
            (temp / "sdlc-host").mkdir(exist_ok=True)
            (temp / "sdlc-host" / name).write_text(content)
        e = dict(env, PATH=str(bin_) + os.pathsep + env["PATH"], GITHUB_WORKSPACE=str(workspace), RUNNER_TEMP=str(temp),
                 GITHUB_STEP_SUMMARY=str(summary), GITHUB_BASE_REF=base, SDLC_PR_BODY=text_of_pr, SDLC_IMAGE=image,
                 FAKE_DOCKER_LOG=str(log), FAKE_DOCKER_IMAGE=image, FAKE_DOCKER_BUILD=str(build), FAKE_DOCKER_HOME=str(work))
        if lang:
            e["LC_ALL"] = lang
        codes = []
        steps = ["Make the folders outside the checkout", "Write the report"] if not fetch_only else []
        if host is not None:
            req = urllib.request.Request("http://127.0.0.1:%s/__gh/host" % port, method="POST", data=json.dumps(host).encode(),
                                         headers={"Content-Type": "application/json"})
            urllib.request.urlopen(req).read()
            steps.insert(0, WF_FETCH)
        for step in steps:
            # the env of a step is its own: only the fetch step gets the token, the repository and the number, as the workflow names them
            values = dict(WF_EVENT, **{"github.event.pull_request.number": str(host["number"]), **(event or {})}) if host is not None else {}
            step_env = dict(e, **_wf_step_env(text, step, values)) if step == WF_FETCH else e
            if step == "Write the report":
                # what download-artifact leaves: the reports with their folders below the common one
                d = temp / "sdlc-reports" / "target" / "surefire-reports"
                d.mkdir(parents=True, exist_ok=True)
                (d / "TEST-shop.EmptyCartTest.xml").write_text(WF_PASSED % ("shop.EmptyCartTest", "shop.EmptyCartTest", "totalsZero"))
            script = work / "step.sh"
            script.write_text(_wf_step_run(text, step))
            # the runner's default shell for a run step on Linux
            r = subprocess.run(["bash", "--noprofile", "--norc", "-eo", "pipefail", str(script)], cwd=workspace, env=step_env, capture_output=True, text=True, timeout=300)
            codes.append((r.returncode, r.stdout + r.stderr))
        calls = log.read_text().splitlines() if log.exists() else []
        return codes, summary.read_bytes().decode("utf-8", "replace") if summary.exists() else "", calls

    check("pr workflow: the kit ships SDLC_IMAGE with the placeholder digest", image.endswith("@sha256:" + "0" * 64), image)
    codes, out, calls = job(image)
    check("pr workflow: with the placeholder left in, the report job says so in the summary, ends well and runs no container",
          all(c == 0 for c, _ in codes) and out.startswith("**sdlc pr report: no report.** The image is not set") and "SDLC_IMAGE" in out and not calls, out + str(codes))
    codes, out, calls = job("ghcr.io/acme/sdlc:1.4")
    check("pr workflow: an image named by a tag is refused in the summary, and no container runs",
          all(c == 0 for c, _ in codes) and "SDLC_IMAGE is not pinned by a digest" in out and not calls, out + str(codes))
    codes, out, calls = job("-ex@sha256:" + "ab" * 32)
    check("pr workflow: an image whose name starts with - (docker would read an option) is refused in the summary, and no container runs",
          all(c == 0 for c, _ in codes) and "SDLC_IMAGE is not pinned by a digest" in out and not calls, out + str(codes))

    two = ["-ex\n" + WF_DIGEST, WF_DIGEST + "\n-ex", WF_DIGEST + " -ex", WF_DIGEST + "\t"]
    let_through = [v for v in two if not (lambda r: all(c == 0 for c, _ in r[0]) and "SDLC_IMAGE is not pinned by a digest" in r[1] and not r[2])(job(v))]
    check("pr workflow: an image of two lines of which one is pinned, or a pinned name with a blank or a tab after it, is refused in the summary, and no "
          "container runs", not let_through, repr(let_through))

    before = git("status", "--porcelain", "--ignored", cwd=ws) + git("rev-parse", "HEAD", cwd=ws)
    codes, out, calls = job(WF_DIGEST)
    check("pr workflow: the report job runs the image once, with no network, the checkout read-only, and only the base and the pull request's text",
          len(calls) == 1 and "--network" in calls[0] and '"none"' in calls[0] and (str(ws) + ':/repo:ro') in calls[0]
          and '"-e", "GITHUB_BASE_REF", "-e", "SDLC_PR_BODY"' in calls[0], "\n".join(calls) + str(codes))
    check("pr workflow: in a checkout made as actions/checkout makes it, the report is written and added to the step summary",
          all(c == 0 for c, _ in codes) and out.startswith(WF_ADVISORY) and "- base: `origin/main` at " in out and "named by GITHUB_BASE_REF" in out, out + str(codes))
    check("pr workflow: the report reads the mandate the pull request's text declares, and the reports from RUNNER_TEMP",
          "### Mandate `empty-cart`" in out and "- declared in the pull request text" in out
          and "1 report file read, 1 test in them" in out and "- **satisfied** scenarios found, ran and passed: 1 of 1" in out, out)
    check("pr workflow: the change is the pull request's own, though main moved on after the merge commit was made",
          "- changed: 2 files" in out and "NOT TRUSTWORTHY" not in out and "README.md" not in out, out)
    check("pr workflow: the pull request's text runs nothing in the script", not any((marks / m).exists() for m in ("dollar", "tick", "quote")))
    check("pr workflow: the report job leaves the checkout as it found it",
          git("status", "--porcelain", "--ignored", cwd=ws) + git("rev-parse", "HEAD", cwd=ws) == before)

    codes, out, calls = job(WF_DIGEST, workspace=ws8)
    raw = summary.read_bytes() if summary.exists() else b""
    full = (temp / "sdlc-out" / "report.md").stat().st_size if (temp / "sdlc-out" / "report.md").exists() else 0
    try:
        raw.decode("utf-8")
        utf8 = True
    except UnicodeDecodeError:
        utf8 = False
    cut = "\n**The report is cut here: it is longer than a step summary holds.**\n"
    check("pr workflow: a report longer than a step summary holds is cut at a line end: valid UTF-8, under 1 MiB, advisory first, the notice last",
          all(c == 0 for c, _ in codes) and full > 1000000 and utf8 and len(raw) < 1 << 20 and out.startswith(WF_ADVISORY) and out.endswith("`\n" + cut),
          "report %d bytes, summary %d bytes, UTF-8 %s, ends %r" % (full, len(raw), utf8, out[-200:]))

    codes, out, calls = job(WF_DIGEST, base="release")
    check("pr workflow: when the tool fails, the summary says so with its exit code, and the job still ends well",
          all(c == 0 for c, _ in codes) and len(calls) == 1 and "The tool ended with exit code 3" in out and WF_ADVISORY not in out, out + str(codes))

    # --- the host's files. A repository of its own: on main the code and a test; pull request 9 brings its mandate, which locks that test, in a
    # first commit of its own, which the lead approves on the host, then the work by its author; pull request 10 the same with 101 commits of work.
    horigin, hseed = work / "host-origin.git", work / "host-seed"
    hseed.mkdir()
    git("init", "-q", "--bare", "-b", "main", str(horigin), cwd=work)
    git("init", "-q", "-b", "main", cwd=hseed)

    def hwrite(rel, content):
        p = hseed / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(content)

    hwrite(".agent/sdlc.yml", "delivery:\n  baseBranch: main\n")
    hwrite("pom.xml", "<project/>\n")
    hwrite("src/main/java/shop/Cart.java", "package shop;\npublic class Cart { public int total() { return 0; } }\n")
    hwrite("src/test/java/shop/CartTest.java", "package shop;\npublic class CartTest {}\n")
    git("add", "-A", cwd=hseed)
    git("commit", "-qm", "base", cwd=hseed)
    git("remote", "add", "origin", str(horigin), cwd=hseed)
    git("push", "-q", "origin", "main", cwd=hseed)
    keep = git("hash-object", "src/test/java/shop/CartTest.java", cwd=hseed).strip()

    def pull_request(number, works):
        """The mandate's own commit, then works commits of work, pushed as refs/pull/N/head, merged as refs/pull/N/merge, checked out as
        actions/checkout checks it out. The commits of the pull request, the head and the workspace."""
        git("switch", "-q", "-f", "-c", "cart-%d" % number, "main", cwd=hseed)
        hwrite("docs/mandates/empty-cart.json", """{
  "mandate": "v0",
  "id": "empty-cart",
  "intent": "An empty cart totals zero, not an error",
  "scope": { "paths": ["src/**"] },
  "oracle": { "scenarios": ["src/test/java/shop/CartTest.java"], "locked": { "src/test/java/shop/CartTest.java": "%s" } }
}
""" % keep)
        git("add", "-A", cwd=hseed)
        git("commit", "-qm", "the mandate", cwd=hseed)
        commits = [git("rev-parse", "HEAD", cwd=hseed).strip()]
        for i in range(works):
            hwrite("src/main/java/shop/Cart.java", "package shop;\npublic class Cart { public int total() { return %s0; } }\n" % ("0 + " * (i + 1)))
            git("commit", "-qam", "the work, part %d" % (i + 1), cwd=hseed)
            commits.append(git("rev-parse", "HEAD", cwd=hseed).strip())
        git("push", "-q", "origin", "HEAD:refs/pull/%d/head" % number, cwd=hseed)
        git("switch", "-q", "--detach", "main", cwd=hseed)
        git("merge", "-q", "--no-ff", "-m", "Merge pull request %d into main" % number, "cart-%d" % number, cwd=hseed)
        merge = git("rev-parse", "HEAD", cwd=hseed).strip()
        git("push", "-q", "origin", "HEAD:refs/pull/%d/merge" % number, cwd=hseed)
        hws = work / ("host-workspace-%d" % number)
        hws.mkdir()
        git("init", "-q", cwd=hws)
        git("remote", "add", "origin", str(horigin), cwd=hws)
        git("fetch", "-q", "--prune", "--no-recurse-submodules", "origin", "+refs/heads/*:refs/remotes/origin/*",
            "+%s:refs/remotes/pull/%d/merge" % (merge, number), cwd=hws)
        git("checkout", "-q", "--force", "refs/remotes/pull/%d/merge" % number, cwd=hws)
        return commits, commits[-1], hws

    author, lead = {"id": 1, "login": "author", "type": "User"}, {"id": 2, "login": "lead", "type": "User"}

    def actor(account):
        return {"email": account["login"] + "@example.com", "user": {"login": account["login"], "databaseId": account["id"]}}

    def record(number, commits, head, comments=0, labels=1, fail=None):
        """The host's record of the pull request as the mock serves it: the lead's approval of the mandate's own commit, comments by others."""
        url = "https://api.github.com/repos/acme/shop/pulls/%d" % number
        approval = {"id": 101, "node_id": "PRR_101", "user": lead, "body": "", "state": "APPROVED", "commit_id": commits[0], "pull_request_url": url,
                    "submitted_at": "2026-12-08T10:00:00Z"}
        others = [dict(approval, id=200 + i, node_id="PRR_%d" % (200 + i), state="COMMENTED", commit_id=head,
                       user={"id": 1000 + i, "login": "reader-%d" % i, "type": "User"}) for i in range(comments)]
        return {"repo": "acme/shop", "number": number, "fail": fail or {},
                "pull": {"url": url, "number": number, "head": {"sha": head, "ref": "cart-%d" % number}, "base": {"ref": "main"}, "user": author},
                "reviews": [approval] + others,
                "events": [{"id": 5000 + i, "event": "labeled", "actor": author} for i in range(labels)],
                "commits": [{"oid": c, "authors": {"totalCount": 1, "nodes": [actor(author)]}, "committer": actor(author)} for c in commits]}

    def host_state():
        return json.loads(urllib.request.urlopen("http://127.0.0.1:%s/__admin/state" % port).read())

    def fetched():
        return sorted(p.name for p in (temp / "sdlc-host").iterdir()) if (temp / "sdlc-host").is_dir() else []

    honest = "Fixes the empty cart.\n\nMandate: empty-cart\n"
    commits9, head9, ws9 = pull_request(9, 1)
    before = git("status", "--porcelain", "--ignored", cwd=ws9) + git("rev-parse", "HEAD", cwd=ws9)
    codes, out, calls = job(WF_DIGEST, workspace=ws9, text_of_pr=honest, host=record(9, commits9, head9))
    host = str(temp / "sdlc-host")
    check("pr workflow: the fetch step asks the host for the pull request, its reviews and its events in pages of 100, and its commits, with the "
          "repository and the number of the event, and ends well",
          codes[0][0] == 0 and "::warning::" not in codes[0][1]
          and host_state()["host_calls"] == [["pull", 1, 30], ["reviews", 1, 100], ["events", 1, 100], ["commits", 1, 100]], str(codes) + str(host_state()["host_calls"]))
    check("pr workflow: it writes the four files whole, in RUNNER_TEMP, and leaves nothing else there",
          fetched() == ["commits.json", "events.json", "pull.json", "reviews.json"]
          and json.loads((temp / "sdlc-host" / "reviews.json").read_text()) == [record(9, commits9, head9)["reviews"]]
          and [c["oid"] for c in json.loads((temp / "sdlc-host" / "commits.json").read_text())] == commits9, str(fetched()))
    check("pr workflow: the report step mounts them read-only and passes the four, and gives the container no token",
          len(calls) == 1 and ('"-v", "%s:/host:ro"' % host) in calls[0] and "GH_TOKEN" not in calls[0] and "fake-token" not in calls[0]
          and calls[0].endswith('"--pull", "/host/pull.json", "--reviews", "/host/reviews.json", "--events", "/host/events.json", '
                                '"--commits", "/host/commits.json"]'), "\n".join(calls))
    check("pr workflow: an honest pull request with the host's files: the lead's approval of the mandate's own commit counts by the rule, and the "
          "report does not act on it yet", all(c == 0 for c, _ in codes) and out.startswith(WF_ADVISORY) and WF_COUNTS + commits9[0][:12] in out, out + str(codes))
    check("pr workflow: the fetch step leaves the checkout as it found it", git("status", "--porcelain", "--ignored", cwd=ws9) + git("rev-parse", "HEAD", cwd=ws9) == before)

    codes, out, calls = job(WF_DIGEST, workspace=ws9, text_of_pr=honest, host=record(9, commits9, head9, fail={"reviews": 1}))
    check("pr workflow: a failing call for the reviews leaves no reviews file, says so as a warning, and the step ends well",
          codes[0][0] == 0 and "::warning::sdlc pr report: reviews.json could not be fetched from the host" in codes[0][1]
          and fetched() == ["commits.json", "events.json", "pull.json"], str(codes[0]) + str(fetched()))
    check("pr workflow: the report is still written, with none of the host's files, as the pull request and its reviews go together: approval not checked",
          len(calls) == 1 and ":/host:ro" not in calls[0] and "/host/" not in calls[0] and all(c == 0 for c, _ in codes) and out.startswith(WF_ADVISORY)
          and "- approval: not checked in this report" in out, "\n".join(calls) + out)

    forged = {"pull.json": json.dumps(record(9, commits9, head9)["pull"]),
              "reviews.json": json.dumps([[dict(record(9, commits9, head9)["reviews"][0], id=999, commit_id=head9)]])}
    codes, out, calls = job(WF_DIGEST, workspace=ws9, text_of_pr=honest, host=record(9, commits9, head9, fail={"reviews": 1}), leftover=forged)
    check("pr workflow: a reviews file left in the host's folder before the job is not read: the fetch step starts that folder empty",
          codes[0][0] == 0 and fetched() == ["commits.json", "events.json", "pull.json"] and len(calls) == 1 and "/host/" not in calls[0]
          and "- approval: not checked in this report" in out, str(codes[0]) + str(fetched()) + "\n".join(calls) + out)

    empty = dict(record(9, commits9, head9), empty=["pull"])
    codes, out, calls = job(WF_DIGEST, workspace=ws9, text_of_pr=honest, host=empty, fetch_only=True)
    check("pr workflow: a call that ends well with an empty answer leaves no file, and says so as a warning",
          codes[0][0] == 0 and "::warning::sdlc pr report: pull.json could not be fetched from the host" in codes[0][1]
          and fetched() == ["commits.json", "events.json", "reviews.json"], str(codes[0]) + str(fetched()))

    def refused(lang=None, **values):
        """Whether the fetch step, given these values of the event, asks the host for nothing, writes nothing and says why."""
        codes, _, _ = job(WF_DIGEST, workspace=ws9, text_of_pr=honest, host=record(9, commits9, head9), event=values, fetch_only=True, lang=lang)
        return (codes[0][0] == 0 and "::warning::sdlc pr report: the event names no repository or pull request number" in codes[0][1]
                and host_state()["host_calls"] == [] and fetched() == [])

    numbers = ["0", "09", "x9", "12345678901", "9\n9", "9\nx", ""]
    check("pr workflow: a number from the event that is not 1 to 10 digits, read whole, also one with a line break, fetches nothing",
          all(refused(**{"github.event.pull_request.number": n}) for n in numbers) and not refused(), str([n for n in numbers if not refused(**{"github.event.pull_request.number": n})]))
    repos = ["../..", "acme/..", "./shop", "acme/.", "acme", "acme/shop/x", "/shop", "acme/", "acme/shop\nx", "x\nacme/shop", "ac me/shop"]
    check("pr workflow: a repository from the event that is not owner/name, read whole, also ../.. and one with a line break, fetches nothing",
          all(refused(**{"github.repository": r}) for r in repos), str([r for r in repos if not refused(**{"github.repository": r})]))

    def accepted(repo, number):
        """Whether the fetch step, given this repository and number of the event, fetches the host's four files whole and warns of nothing."""
        codes, _, _ = job(WF_DIGEST, workspace=ws9, text_of_pr=honest, host=dict(record(9, commits9, head9), repo=repo, number=number),
                          event={"github.repository": repo}, fetch_only=True)
        return codes[0][0] == 0 and "::warning::" not in codes[0][1] and fetched() == ["commits.json", "events.json", "pull.json", "reviews.json"]

    good = [("acme_co/shop_2", 9), ("acme-co/shop-2", 9), ("acme.co/shop.js", 9), ("Acme9/Shop", 1234567890),
            ("abcdefghijklm-nopqrstuvwxyz/NOPQRSTUVWXYZ.ABCDEFGHIJKLM_0123456789", 9)]
    check("pr workflow: a repository with _, - or . in its owner and its name, one with every letter and digit, and a number of 10 digits, fetch the host's four files",
          all(accepted(r, n) for r, n in good), str([g for g in good if not accepted(*g)]))

    def widening():
        """A locale of this machine in which bash's case takes a fullwidth a for [a-z], as ranges are read in many locales; or None."""
        for lang in ("en_US.UTF-8", "de_DE.UTF-8", "C.UTF-8"):
            r = subprocess.run(["bash", "--noprofile", "--norc", "-c", "case \uff41 in [a-z]) echo wide ;; esac"], env=dict(env, LC_ALL=lang),
                               capture_output=True, text=True)
            if r.stdout.strip() == "wide":
                return lang
        return None

    lang = widening()
    wide = ["\uff41cme/shop", "acme/\u017fhop", "acme/\u0283op", "acme/shop\u0661"]
    check("pr workflow: in a locale whose ranges take in other letters and digits, a repository or a number with one of them fetches nothing",
          lang is None or all(refused(lang, **{"github.repository": r}) for r in wide) and refused(lang, **{"github.event.pull_request.number": "\u0661"}),
          "locale %s: %s" % (lang, [r for r in wide if lang and not refused(lang, **{"github.repository": r})]))
    if lang is None:
        print("note: no locale of this machine widens ranges, so the check of the fetch step's characters in such a locale shows nothing here")

    commits10, head10, ws10 = pull_request(10, 101)
    big = record(10, commits10, head10, comments=149, labels=120)
    codes, out, calls = job(WF_DIGEST, workspace=ws10, text_of_pr=honest, host=big)
    reviews = json.loads((temp / "sdlc-host" / "reviews.json").read_text()) if "reviews.json" in fetched() else []
    events = json.loads((temp / "sdlc-host" / "events.json").read_text()) if "events.json" in fetched() else []
    commits = json.loads((temp / "sdlc-host" / "commits.json").read_text()) if "commits.json" in fetched() else []
    check("pr workflow: lists of more than one page: 150 reviews in pages of 100 and 50, 120 events in 100 and 20, 102 commits from two pages of GraphQL",
          [len(p) for p in reviews] == [100, 50] and [len(p) for p in events] == [100, 20] and [c["oid"] for c in commits] == commits10
          and [c for c in host_state()["host_calls"] if c[0] != "pull"] == [["reviews", 1, 100], ["reviews", 2, 100], ["events", 1, 100], ["events", 2, 100],
                                                                             ["commits", 1, 100], ["commits", 2, 100]], str(host_state()["host_calls"]))
    check("pr workflow: and the report reads every page: the approval counts by the rule, the 149 comments are counted",
          all(c == 0 for c, _ in codes) and WF_COUNTS + commits10[0][:12] in out
          and "\n  - reviews that only comment or are pending, counted and not judged: 149\n" in out, out + str(codes))

    big["fail"] = {"events": 2}
    codes, out, calls = job(WF_DIGEST, workspace=ws10, text_of_pr=honest, host=big)
    check("pr workflow: a call that fails on its second page, after writing the first, leaves no events file, and the report is made without it",
          codes[0][0] == 0 and "::warning::sdlc pr report: events.json could not be fetched from the host" in codes[0][1]
          and fetched() == ["commits.json", "pull.json", "reviews.json"] and len(calls) == 1 and "--events" not in calls[0] and '"--commits"' in calls[0]
          and WF_COUNTS + commits10[0][:12] in out, str(codes[0]) + str(fetched()) + "\n".join(calls) + out)
    big["fail"] = {"commits": 2}
    codes, out, calls = job(WF_DIGEST, workspace=ws10, text_of_pr=honest, host=big)
    check("pr workflow: a GraphQL call for the commits that fails on its second page leaves no commits file, and the approval is unknown by the rule",
          codes[0][0] == 0 and "::warning::sdlc pr report: commits.json could not be fetched from the host" in codes[0][1]
          and fetched() == ["events.json", "pull.json", "reviews.json"] and len(calls) == 1 and "--commits" not in calls[0]
          and "- approval: **unknown**: " in out and "no commits file was given" in out and WF_COUNTS not in out, str(codes[0]) + str(fetched()) + out)


def _main_in_flow():
    work = WORK / "pr-workflow"
    if work.exists():
        shutil.rmtree(work)
    work.mkdir(parents=True)
    build = work / "build"
    shutil.copytree(PROJ / ".agent" / ".build", build)
    _pr_workflow_checks(PROJ / ".github" / "workflows" / "sdlc-pr-report.yml", build, work)


if __name__ == "__main__" and "PROJ" not in globals():
    t, b, w = map(lambda a: Path(a).resolve(), sys.argv[1:4])
    if w.exists():
        shutil.rmtree(w)
    w.mkdir(parents=True)
    _pr_workflow_checks(t / ".github" / "workflows" / "sdlc-pr-report.yml", b, w)
    passed = sum(1 for _, ok in RESULTS if ok)
    print("\n%d/%d pr-workflow checks passed" % (passed, len(RESULTS)))
    sys.exit(0 if passed == len(RESULTS) else 1)
else:
    _main_in_flow()
