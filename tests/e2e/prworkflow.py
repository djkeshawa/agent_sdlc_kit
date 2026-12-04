"""The report job of .github/workflows/sdlc-pr-report.yml, its own script run as GitHub Actions runs it: in a checkout made the way
actions/checkout makes one with fetch-depth 0 for a pull request (the heads of the base repository as origin/*, the merge commit checked out),
with the test reports in RUNNER_TEMP, and with a stand-in for docker that runs the tool's classes with only the mounts and the variables the
script gives the container. Run by flow.py in its namespace; by hand: python3 -I tests/e2e/prworkflow.py TEMPLATE BUILD WORKDIR, with BUILD a
copy of a self-test copy's .agent/.build outside any .agent folder."""
import os
import re
import shutil
import subprocess
import sys
import textwrap
from pathlib import Path
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    # flow.py runs this file inside its own namespace (exec), so these names are flow.py's. They are
    # named here, one by one, so that the lint knows them and still reports any other undefined name.
    from flow import PROJ, WORK  # noqa: F401

if "RESULTS" not in globals():
    RESULTS = []

    def check(name, ok, detail=""):
        RESULTS.append((name, bool(ok)))
        print(("PASS " if ok else "FAIL ") + name + ("" if ok or not detail else "\n      " + detail.strip().replace("\n", "\n      ")[:3000]))

WF_ADVISORY = "> **ADVISORY.** This report does not block a merge, and no saving in review effort is claimed from it."
WF_DIGEST = "ghcr.io/acme/sdlc@sha256:" + "ab" * 32
WF_PASSED = '<?xml version="1.0" encoding="UTF-8"?>\n<testsuite name="%s"><testcase classname="%s" name="%s"/></testsuite>\n'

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


def _pr_workflow_checks(workflow, build, work):
    env = {k: v for k, v in os.environ.items()
           if k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET", "SDLC_PR_BODY") and not k.upper().startswith("GIT_")}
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
    log = work / "docker.log"
    summary = work / "summary.md"
    body = ("Fixes the empty cart.\n\nMandate: empty-cart\n\n$(touch %s) `touch %s` \"; touch %s; \"\n"
            % (marks / "dollar", marks / "tick", marks / "quote"))
    image = re.search(r"^\s*SDLC_IMAGE:\s*(\S+)", text, re.M).group(1)

    def job(image, base="main", workspace=ws):
        for f in (summary, log):
            if f.exists():
                f.unlink()
        shutil.rmtree(temp)
        temp.mkdir()
        e = dict(env, PATH=str(bin_) + os.pathsep + env["PATH"], GITHUB_WORKSPACE=str(workspace), RUNNER_TEMP=str(temp),
                 GITHUB_STEP_SUMMARY=str(summary), GITHUB_BASE_REF=base, SDLC_PR_BODY=body, SDLC_IMAGE=image,
                 FAKE_DOCKER_LOG=str(log), FAKE_DOCKER_IMAGE=image, FAKE_DOCKER_BUILD=str(build), FAKE_DOCKER_HOME=str(work))
        codes = []
        for step in ("Make the folders outside the checkout", "Write the report"):
            if step == "Write the report":
                # what download-artifact leaves: the reports with their folders below the common one
                d = temp / "sdlc-reports" / "target" / "surefire-reports"
                d.mkdir(parents=True, exist_ok=True)
                (d / "TEST-shop.EmptyCartTest.xml").write_text(WF_PASSED % ("shop.EmptyCartTest", "shop.EmptyCartTest", "totalsZero"))
            script = work / "step.sh"
            script.write_text(_wf_step_run(text, step))
            # the runner's default shell for a run step on Linux
            r = subprocess.run(["bash", "--noprofile", "--norc", "-eo", "pipefail", str(script)], cwd=workspace, env=e, capture_output=True, text=True, timeout=300)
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
