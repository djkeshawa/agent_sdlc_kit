"""A ticket of type Bug on the one-page route (gates.onePage: [Bug], as the template ships it): one page, one approval, no test design.

Run by flow.py in its namespace, after the story's flow, in a copy of its project so that the story's state stays as it was."""
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    # flow.py runs this file inside its own namespace (exec), so these names are flow.py's.
    from flow import PORT, PROJ, WORK, admin, check, json, re, run, shutil, state, urllib  # noqa: F401

BUG = WORK / "bugfix"
shutil.rmtree(BUG, ignore_errors=True)
shutil.copytree(PROJ, BUG, symlinks=True)
(BUG / ".sdlc/current.json").unlink(missing_ok=True)


def bug_sdlc(*args):
    return run("sh", ".agent/bin/sdlc", *args, cwd=BUG)


def bug_write(rel, text):
    p = BUG / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(text)


req = urllib.request.Request("http://127.0.0.1:%s/rest/api/2/issue" % PORT, method="POST", headers={"Content-Type": "application/json"},
                             data=json.dumps({"fields": {"summary": "A meter that rolls over bills wrong units", "issuetype": {"name": "Bug"}}}).encode())
KEY = json.loads(urllib.request.urlopen(req).read())["key"]
run("git", "switch", "-q", "-c", "bugfix/%s-rollover" % KEY, "origin/develop", cwd=BUG)

code, out = bug_sdlc("approval", "check", KEY, "test-design")
check("bug: approval check test-design answers NOT NEEDED, names the one page and its template", code == 0
      and out.startswith("NOT NEEDED: %s is a Bug, which takes the one-page route" % KEY) and ".agent/templates/bugfix.md" in out
      and "docs publish %s lld --file .sdlc/%s/drafts/lld.md" % (KEY, KEY) in out, out)
code, out = bug_sdlc("approval", "check", KEY, "lld")
check("bug: the next step is /design with the template, and no test design", code != 0
      and "Next for %s: /design %s (%s is a Bug, which takes the one-page route: one page from .agent/templates/bugfix.md" % (KEY, KEY, KEY) in out
      and "/test-design" not in out, out)

page = (BUG / ".agent/templates/bugfix.md").read_text().replace("{KEY} {Bug title}", KEY + " Meter rollover").replace("- LLD - {team}", "- LLD - payments")
page = page.replace("src/main/java/com/acme/billing/Meter.java", "src/main/java/com/acme/payments/billing/Meter.java")
page = page.replace("src/test/java/com/acme/billing/MeterTest.java", "src/test/java/com/acme/payments/billing/MeterTest.java")
page = re.sub(r"\s*<!--.*?-->", "", page)
bug_write(".sdlc/%s/drafts/lld.md" % KEY, page)
code, out = bug_sdlc("docs", "publish", KEY, "lld", "--file", ".sdlc/%s/drafts/lld.md" % KEY)
ONLY = "This is the only approval for %s: a Bug takes the one-page route, so no test design and no QE approval follow." % KEY
check("bug: the one page is published as the LLD, and the approver is told it is the only approval", code == 0 and ONLY in out
      and any(ONLY in c["body"] for c in state()["comments"].get(KEY, [])), out)
code, out = bug_sdlc("tasks", "create", KEY)
check("bug: tasks create refuses the page before its approval, and asks for no test design", code != 0 and "LLD of %s is NOT approved" % KEY in out
      and "Test design" not in out, out)
line = bug_sdlc("approval", "line", KEY, "lld")[1].strip().splitlines()[-1]
admin("/__admin/comment", {"key": KEY, "body": line, "accountId": "tech-lead-1", "name": "Tech Lead"})
code, out = bug_sdlc("tasks", "create", KEY)
subs = [k for k, v in state()["issues"].items() if v.get("parent") == KEY and v["type"] == "Sub-task"]
check("bug: one approval makes its one task", code == 0 and len(subs) == 1 and "%s is a Bug: it takes the one-page route (gates.onePage), so no test design is needed." % KEY in out, out)
code, out = bug_sdlc("task", "start", subs[0] if subs else "none")
check("bug: the task starts, its scope is the page's", code == 0 and "src/main/java/com/acme/payments/billing/Meter.java" in out, out)
code, out = bug_sdlc("status")
check("bug: no QA round is asked for, as there are no test design scenarios", "QA: not required" in out, out)

# The proof: verify runs the change's tests before and after it. Here no Maven runs them, so status and check-pr warn and the gate does not refuse.
bug_write("src/test/java/com/acme/payments/billing/MeterTest.java", """package com.acme.payments.billing;

public class MeterTest {
    public static void main(String[] a) {
        if (Meter.units(9998, 1) != 3) throw new AssertionError("a meter that rolls over bills the units used");
        System.out.println("MeterTest ok");
    }
}
""")
bug_write("src/main/java/com/acme/payments/billing/Meter.java", """package com.acme.payments.billing;

public final class Meter {
    private Meter() {}

    public static int units(int before, int after) {
        return after >= before ? after - before : 10000 - before + after;
    }
}
""")
code, out = bug_sdlc("verify")
check("bug: verify runs the change's tests before and after it, as the ticket takes the one-page route", code == 0 and "VERIFY PASSED" in out
      and "%s takes the one-page route: running the change's tests before and after it" % KEY in out, out[-1500:])
code, out = bug_sdlc("status")
warn = [ln for ln in out.splitlines() if ln.startswith("WARN  ") and KEY in ln]
check("bug: with no runner that judged the test, status warns that a person checks it, and the gate does not refuse for it",
      warn and warn[0].endswith("A person checks that a test fails without the fix.") and "none of its new tests fails before" not in out, out)
code, out = bug_sdlc("check-pr")
check("bug: check-pr prints the same warning", bool(warn) and warn[0] in out, out)
