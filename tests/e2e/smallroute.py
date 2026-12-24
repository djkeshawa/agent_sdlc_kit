"""A small Story on the one-page route (gates.onePageSmall: [Story], as the template ships it), from its page to the refusal of a change that outgrew it.

Run by flow.py in its namespace, after the bug's route, in a copy of its project so that the story's state stays as it was."""
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    # flow.py runs this file inside its own namespace (exec), so these names are flow.py's.
    from flow import PORT, PROJ, WORK, admin, check, json, re, run, shutil, state, urllib  # noqa: F401

SMALL = WORK / "smallstory"
shutil.rmtree(SMALL, ignore_errors=True)
shutil.copytree(PROJ, SMALL, symlinks=True)
(SMALL / ".sdlc/current.json").unlink(missing_ok=True)


def small_sdlc(*args):
    return run("sh", ".agent/bin/sdlc", *args, cwd=SMALL)


def small_write(rel, text):
    p = SMALL / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(text)


def small_commit(subject):
    run("git", "add", "-A", cwd=SMALL)
    return run("git", "commit", "-q", "--no-verify", "-m", "feat(%s): %s" % (STORY, subject), cwd=SMALL)


def small_approve(doc, who, name):
    line = small_sdlc("approval", "line", STORY, doc)[1].strip().splitlines()[-1]
    admin("/__admin/comment", {"key": STORY, "body": line, "accountId": who, "name": name})


req = urllib.request.Request("http://127.0.0.1:%s/rest/api/2/issue" % PORT, method="POST", headers={"Content-Type": "application/json"},
                             data=json.dumps({"fields": {"summary": "Orders of 100 EUR or more ship free", "issuetype": {"name": "Story"}}}).encode())
STORY = json.loads(urllib.request.urlopen(req).read())["key"]
run("git", "switch", "-q", "-c", "feature/%s-free-shipping" % STORY, "origin/develop", cwd=SMALL)

code, out = small_sdlc("approval", "check", STORY, "test-design")
check("small story: approval check test-design answers NOT NEEDED, with the conditions, the template and the way out", code == 0
      and out.startswith("NOT NEEDED: %s is a Story, which takes the one-page route" % STORY) and ".agent/templates/small-story.md" in out
      and "no API contract, security, build or database file" in out and "/test-design %s" % STORY in out, out)

page = (SMALL / ".agent/templates/small-story.md").read_text().replace("{KEY} {Story title}", STORY + " Free shipping").replace("- LLD - {team}", "- LLD - payments")
page = re.sub(r"\s*<!--.*?-->", "", page.replace("com/acme/shipping/", "com/acme/payments/shipping/"))
DRAFT = ".sdlc/%s/drafts/lld.md" % STORY
small_write(DRAFT, page.replace("    scope:\n", "    scope:\n      - pom.xml\n"))
code, out = small_sdlc("docs", "publish", STORY, "lld", "--file", DRAFT)
WHY = "%s is a Story, but task T1 may change pom.xml (paths.ask)." % STORY
check("small story: a page whose task may change a build file needs a test design, and the approver reads why", code == 0 and WHY in out
      and "only approval" not in out and any(WHY in c["body"] for c in state()["comments"].get(STORY, [])), out)
small_write(DRAFT, page)
code, out = small_sdlc("docs", "publish", STORY, "lld", "--file", DRAFT)
check("small story: with the build file taken out, the page is the only approval", code == 0
      and "This is the only approval for %s: a small Story takes the one-page route, so no test design and no QE approval follow." % STORY in out, out)
code, out = small_sdlc("tasks", "create", STORY)
check("small story: tasks create refuses the page before its approval, and asks for no test design", code != 0 and "LLD of %s is NOT approved" % STORY in out
      and "Test design" not in out, out)
small_approve("lld", "tech-lead-1", "Tech Lead")
code, out = small_sdlc("tasks", "create", STORY)
subs = [k for k, v in state()["issues"].items() if v.get("parent") == STORY and v["type"] == "Sub-task"]
kept = json.loads((SMALL / (".sdlc/%s/state.json" % STORY)).read_text())
check("small story: one approval makes its one task, and the state keeps that it was small", code == 0 and len(subs) == 1 and kept["route"] == "one-page"
      and kept["smallStory"] is True, out)
code, out = small_sdlc("task", "start", subs[0] if subs else "none")
check("small story: the task starts, its scope is the page's", code == 0 and "src/main/java/com/acme/payments/shipping/ShippingFee.java" in out, out)

# A new class: its test does not compile on the old code, and here no Maven runs it, so a person is asked to look. It never counts as a proof.
small_write("src/test/java/com/acme/payments/shipping/ShippingFeeTest.java", """package com.acme.payments.shipping;

public class ShippingFeeTest {
    public static void main(String[] a) {
        if (ShippingFee.cents(10000) != 0 || ShippingFee.cents(9999) != 490) throw new AssertionError("orders of 100 EUR or more ship free");
        System.out.println("ShippingFeeTest ok");
    }
}
""")
small_write("src/main/java/com/acme/payments/shipping/ShippingFee.java", """package com.acme.payments.shipping;

public final class ShippingFee {
    private ShippingFee() {}

    public static int cents(int orderCents) {
        if (orderCents < 0) throw new IllegalArgumentException("order total must not be negative");
        return orderCents >= 10000 ? 0 : 490;
    }
}
""")
small_commit("ship orders of 100 EUR or more free")
code, out = small_sdlc("verify")
check("small story: verify runs the change's tests before and after it", code == 0 and "VERIFY PASSED" in out
      and "%s takes the one-page route: running the change's tests before and after it" % STORY in out, out[-1500:])
code, out = small_sdlc("status")
check("small story: a new test that could not be judged is a warning for a person, never a silent proof", "WARN  " in out
      and out.strip().endswith("A person checks that a test fails without the fix."), out)
code, out = small_sdlc("check-pr")
check("small story: check-pr says the change is still small", "PASS  The change of %s is still a small story's" % STORY in out, out)

small_write("openapi/shipping.yaml", "openapi: 3.0.0\n")
small_commit("describe the fee in the contract")
OUTGROWN = "%s took the one-page route as a small story, but its change touches openapi/shipping.yaml (paths.fullRoute)." % STORY
WAY_OUT = "the story needs an approved test design (/test-design %s), then java .agent/Sdlc.java tasks create %s." % (STORY, STORY)
code, out = small_sdlc("check-pr")
check("small story: check-pr refuses a contract file touched late, and names it and the way out", code != 0 and "FAIL  " + OUTGROWN in out and WAY_OUT in out, out)
code, out = small_sdlc("status")
check("small story: status says the same", OUTGROWN in out and WAY_OUT in out, out)
pr_call = json.dumps({"tool_name": "run_in_terminal", "tool_input": {"command": "gh pr create --fill"}})
code, out = run("sh", ".agent/bin/sdlc", "hook", "pre-tool-use", inp=pr_call, cwd=SMALL)
check("small story: the guard refuses the pull request for it", '"permissionDecision":"deny"' in out and OUTGROWN in out, out)

small_write(".sdlc/%s/drafts/test-design.md" % STORY, "# %s Free shipping - Test scenarios\n\n## Fee\n\n### TS-01 An order at the limit ships free\n\n- Level: unit\n"
            "- Given an order of 100.00 EUR\n- When the fee is asked\n- Then it is 0.00 EUR\n" % STORY)
code, out = small_sdlc("docs", "publish", STORY, "test-design", "--file", ".sdlc/%s/drafts/test-design.md" % STORY)
code2, out2 = small_sdlc("tasks", "create", STORY)
check("small story: a test design nobody approved does not lift the refusal", code == 0 and code2 != 0 and "Test design of %s is NOT approved" % STORY in out2
      and OUTGROWN in small_sdlc("status")[1], out + out2)
small_approve("test-design", "qe-lead-1", "QE Lead")
code, out = small_sdlc("tasks", "create", STORY)
kept = json.loads((SMALL / (".sdlc/%s/state.json" % STORY)).read_text())
check("small story: with the test design approved, tasks create puts it on the full route", code == 0 and kept["route"] == "full" and "smallStory" not in kept, out)
check("small story: and the refusal is gone", "small story" not in small_sdlc("status")[1] + small_sdlc("check-pr")[1])
