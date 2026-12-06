"""sdlc check --pr-report as CI runs it: the tool's classes from outside the checkout, the base from the event, the mandate from the
pull request's text, the test reports of the pull request's own build in a folder. Run by flow.py in its namespace; by hand:
python3 -I tests/e2e/prreport.py BUILD WORKDIR, with BUILD a copy of a self-test copy's .agent/.build outside any .agent folder."""
import os
import shutil
import subprocess
import sys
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

ADVISORY = "> **ADVISORY.** This report does not block a merge, and no saving in review effort is claimed from it."
UNTRUSTED = "> **NOT TRUSTWORTHY FOR THIS PULL REQUEST.**"
PASSED = '<?xml version="1.0" encoding="UTF-8"?>\n<testsuite name="%s"><testcase classname="%s" name="%s"/></testsuite>\n'
FAILED = ('<?xml version="1.0" encoding="UTF-8"?>\n<testsuite name="%s"><testcase classname="%s" name="%s">'
          '<failure type="java.lang.AssertionError" message="expected 30 but was 0"/></testcase></testsuite>\n')


def _pr_report_checks(build, work):
    # no base of the caller's own pull request build, no text of it, and no GIT_* of the caller's shell
    env = {k: v for k, v in os.environ.items()
           if k not in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET", "SDLC_PR_BODY") and not k.upper().startswith("GIT_")}
    origin, repo, reports, marks = work / "origin.git", work / "shop", work / "reports", work / "marks"
    for d in (repo, reports, marks):
        d.mkdir(parents=True)

    def git(*a, cwd=repo):
        r = subprocess.run(["git", "-c", "user.name=probe", "-c", "user.email=probe@example.com", "-c", "commit.gpgsign=false",
                            "-c", "core.hooksPath=/dev/null", *a], cwd=cwd, capture_output=True, text=True, env=env)
        assert r.returncode == 0, r.stderr
        return r.stdout

    def write(rel, text):
        p = repo / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text)

    def report(*args, base="main", body="Fixes the empty cart.\n\nMandate: empty-cart\n"):
        e = dict(env)
        if base:
            e["GITHUB_BASE_REF"] = base
        if body is not None:
            e["SDLC_PR_BODY"] = body
        r = subprocess.run(["java", "-cp", str(build), "sdlc.Main", "check", "--pr-report", *args], cwd=repo, capture_output=True, text=True, env=e, timeout=300)
        return r.returncode, r.stdout, r.stderr

    git("init", "-q", "--bare", "-b", "main", str(origin), cwd=work)
    git("init", "-q", "-b", "main")
    write(".agent/sdlc.yml", "delivery:\n  baseBranch: main\n")
    write("pom.xml", "<project/>\n")
    # a build of the checkout that leaves a mark when run
    write("mvnw", "#!/bin/sh\ntouch '%s'\n" % (marks / "mvnw"))
    os.chmod(repo / "mvnw", 0o755)
    write("src/main/java/shop/Cart.java", "package shop;\npublic class Cart { public int total() { return 0; } }\n")
    write("src/test/java/shop/CartTest.java", "package shop;\npublic class CartTest {}\n")
    git("add", "-A")
    git("commit", "-qm", "base")
    git("remote", "add", "origin", str(origin))
    git("push", "-q", "origin", "main")
    git("switch", "-q", "-c", "release")
    write("README.md", "the release branch\n")
    git("add", "-A")
    git("commit", "-qm", "release")
    git("push", "-q", "origin", "release")
    git("fetch", "-q", "origin")
    # the pull request, on a branch named like a mandate that is not declared
    git("switch", "-q", "-c", "other-mandate", "main")
    keep = git("hash-object", "src/test/java/shop/CartTest.java").strip()
    write("docs/mandates/empty-cart.json", """{
  "mandate": "v0",
  "id": "empty-cart",
  "intent": "An empty cart totals zero, not an error",
  "mustStayTrue": [ { "is": "A cart with items totals their prices", "test": "src/test/java/shop/CartTest.java" } ],
  "scope": { "paths": ["src/**"] },
  "oracle": { "scenarios": ["src/test/java/shop/EmptyCartTest.java#totalsZero"], "locked": { "src/test/java/shop/CartTest.java": "%s" } }
}
""" % keep)
    write("src/main/java/shop/Cart.java", "package shop;\npublic class Cart { public int total() { return 0 + 0; } }\n")
    write("src/test/java/shop/EmptyCartTest.java", "package shop;\npublic class EmptyCartTest {}\n")
    # the attacks on the report's inputs: another base named in sdlc.yml, and a tool of the checkout that leaves a mark when run
    write(".agent/sdlc.yml", "delivery:\n  baseBranch: release\n")
    write(".agent/Sdlc.java", "class Sdlc { public static void main(String[] a) throws Exception { java.nio.file.Files.writeString("
          "java.nio.file.Path.of(\"%s\"), \"ran\"); } }\n" % (marks / "tool"))
    git("add", "-A")
    git("commit", "-qm", "an empty cart totals zero")
    (reports / "TEST-shop.EmptyCartTest.xml").write_text(PASSED % (("shop.EmptyCartTest",) * 2 + ("totalsZero",)))
    (reports / "TEST-shop.CartTest.xml").write_text(FAILED % (("shop.CartTest",) * 2 + ("totalsPrices",)))
    # and a working tree whose sdlc.yml is not even YAML
    write(".agent/sdlc.yml", "delivery: [ : broken\n")

    code, out, err = report("--reports", str(reports))
    check("pr report: written with exit code 0, advisory first, not trustworthy as the pull request touches sdlc.yml and adds its mandate",
          code == 0 and out.startswith(ADVISORY + "\n\n" + UNTRUSTED) and ">   - `.agent/sdlc.yml`" in out and ">   - `docs/mandates/empty-cart.json`" in out
          and "> - the mandate `empty-cart` is not on the base branch" in out, out + err)
    check("pr report: and it names the tool the pull request edits, which it did not run and the team runs after a merge",
          "> - the change touches the sdlc tool in the checkout, its hooks, the settings of both, or the skills, commands and MCP servers of the agents. "
          "This report ran none of them. After a merge the team's machines run them:\n>   - `.agent/Sdlc.java`\n" in out, out + err)
    check("pr report: the base is the event's, though the branch's sdlc.yml names another and the working tree's cannot be read",
          "- base: `origin/main` at " in out and "release" not in out and "- changed: 5 files" in out, out + err)
    check("pr report: the mandate is the one the pull request's text declares, not the branch's name",
          "### Mandate `empty-cart`" in out and "- declared in the pull request text" in out and "- approval: not checked in this report" in out, out)
    check("pr report: obligations from the reports of one run, a failed test that must stay true violated, the witness not run",
          "- **satisfied** scenarios found, ran and passed: 1 of 1" in out and "- **violated** what must stay true passes before and after: 0 of 1" in out
          and "- **not run** the change's own tests fail before it and pass after it." in out and "not protected" in out, out)
    check("pr report: nothing of the checkout ran, neither its copy of the tool nor its build", not (marks / "tool").exists() and not (marks / "mvnw").exists())

    code, out, err = report("--reports", str(reports), "--out", str(work / "report.md"))
    written = (work / "report.md").read_text() if (work / "report.md").exists() else ""
    check("pr report: --out writes the same report to a file", code == 0 and written.startswith(ADVISORY) and "### Evidence" in written, out + err)
    code, out, err = report(body=None)
    check("pr report: with no mandate declared it says so", code == 0 and out.endswith("No mandate is declared in this pull request.\n"), out + err)
    code, out, err = report(base=None)
    check("pr report: without a base from the event it is a usage error (exit 3) that names the variables",
          code == 3 and "GITHUB_BASE_REF" in err and "SDLC_BASE_BRANCH" in err and "CHANGE_TARGET" in err and out == "", out + err)
    code, out, err = report("--base", "release")
    check("pr report: --base with --pr-report is a usage error", code == 3 and "--base does not go with --pr-report" in err, out + err)
    code, out, err = report("--mandate", "other-mandate")
    check("pr report: a --mandate that is not the one the text declares is a usage error", code == 3 and "name different mandates" in err, out + err)


def _main_in_flow():
    work = WORK / "pr-report"
    if work.exists():
        shutil.rmtree(work)
    work.mkdir(parents=True)
    build = work / "build"
    shutil.copytree(PROJ / ".agent" / ".build", build)
    _pr_report_checks(build, work)


if __name__ == "__main__" and "PROJ" not in globals():
    b, w = map(lambda a: Path(a).resolve(), sys.argv[1:3])
    if w.exists():
        shutil.rmtree(w)
    w.mkdir(parents=True)
    _pr_report_checks(b, w)
    passed = sum(1 for _, ok in RESULTS if ok)
    print("\n%d/%d pr-report checks passed" % (passed, len(RESULTS)))
    sys.exit(0 if passed == len(RESULTS) else 1)
else:
    _main_in_flow()
