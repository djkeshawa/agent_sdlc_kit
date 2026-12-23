"""/story: a small story from its ticket to a green pull request, with the commands author.agent.md tells the agent to run, taken from that file, in its order.
Then what comes after: a new version of the page, a page that outgrows the route, and a bug from its ticket to green CI.

Each command passes the guard's hook first, as an agent's does. An edit of the file that adds, drops or moves a command fails here.
Run by flow.py in its namespace, after the small story, in a copy of its project so that the story's state stays as it was."""
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    # flow.py runs this file inside its own namespace (exec), so these names are flow.py's.
    from flow import PORT, PROJ, WORK, admin, check, json, re, run, shutil, state, urllib  # noqa: F401

import shlex

SOLO = WORK / "author"
shutil.rmtree(SOLO, ignore_errors=True)
shutil.copytree(PROJ, SOLO, symlinks=True)
(SOLO / ".sdlc/current.json").unlink(missing_ok=True)
FILE = re.sub(r"\s+", " ", (SOLO / ".github/agents/author.agent.md").read_text())
COMMANDS = re.findall(r"`((?:java \.agent/Sdlc\.java|git|gh) [^`]+)`", FILE)
COMMIT = re.findall(r"`(feat\(<TASK>\): <summary>)`", FILE)[0]
told, filled = list(COMMANDS), {}


def solo_guard(tool, args):
    out = run("sh", ".agent/bin/sdlc", "hook", "pre-tool-use", cwd=SOLO,
              inp=json.dumps({"hook_event_name": "PreToolUse", "tool_name": tool, "tool_input": args, "cwd": str(SOLO)}))[1]
    return ("deny" if '"permissionDecision":"deny"' in out else "ask" if '"permissionDecision":"ask"' in out else "allow"), out


def solo(command):
    """Runs a command as the agent does: the guard decides first, and hears of it afterwards (so it knows that the pull request is open)."""
    for name, value in filled.items():
        command = command.replace("<%s>" % name, value)
    decision, why = solo_guard("run_in_terminal", {"command": command})
    if decision != "allow":
        return 99, "the guard: %s: %s" % (decision, why)
    done = run(*shlex.split(command), cwd=SOLO)
    run("sh", ".agent/bin/sdlc", "hook", "post-tool-use", cwd=SOLO,
        inp=json.dumps({"hook_event_name": "PostToolUse", "tool_name": "run_in_terminal", "tool_input": {"command": command}, "cwd": str(SOLO)}))
    return done


def step(start):
    """The next command of the author's file, which starts so."""
    command = told.pop(0) if told else "(the file names no further command)"
    check("author: the file's next command is %s" % start, command.startswith(start), command)
    return solo(command)


def again(start):
    return solo(next(c for c in COMMANDS if c.startswith(start)))


def solo_write(rel, text):
    decision, why = solo_guard("create_file", {"filePath": str(SOLO / rel)})
    check("author: the guard lets the author write %s" % rel, decision == "allow", why)
    (SOLO / rel).parent.mkdir(parents=True, exist_ok=True)
    (SOLO / rel).write_text(text)


def solo_commit(summary, kind="feat", body=""):
    run("git", "add", "-A", cwd=SOLO)
    subject = COMMIT.replace("<summary>", summary).replace("feat(", kind + "(", 1)
    return solo("git commit -m " + shlex.quote(subject) + (" -m " + shlex.quote(body) if body else ""))


def new_ticket(summary, kind, text="", parent=None):
    fields = {"summary": summary, "issuetype": {"name": kind}, "description": text}
    if parent:
        fields["parent"] = {"key": parent}
    ask = urllib.request.Request("http://127.0.0.1:%s/rest/api/2/issue" % PORT, method="POST", headers={"Content-Type": "application/json"}, data=json.dumps({"fields": fields}).encode())
    return json.loads(urllib.request.urlopen(ask).read())["key"]


def new_session():
    """/story once more: step 1, and step 3 on the ticket's own branch. Returns what tasks create, task start and status say."""
    again(TOOL + " docs pull")
    check("author, a new session: the page is there and the route is the same", again(TOOL + " approval check")[1].startswith("NOT NEEDED:"))
    return again(TOOL + " tasks create"), again(TOOL + " task start"), again(TOOL + " status")[1]


def solo_approve():
    line = run("sh", ".agent/bin/sdlc", "approval", "line", filled["KEY"], "lld", cwd=SOLO)[1].strip().splitlines()[-1]
    admin("/__admin/comment", {"key": filled["KEY"], "body": line, "accountId": "tech-lead-1", "name": "Tech Lead"})


def solo_review(verdict, finding=""):
    """The reviewer's part: it got only the story key, and records its report."""
    sha = run("git", "rev-parse", "--short", "HEAD", cwd=SOLO)[1].strip()
    rel = ".sdlc/%s/inbox/review-%s.md" % (filled["KEY"], filled["KEY"])
    solo_write(rel, "Review of %s at %s\n\nVERDICT: %s\nREVIEWED_COMMIT: %s\nFINDINGS:\n%s\n" % (filled["KEY"], sha, verdict, sha, finding))
    return solo("%s review record <KEY> --file %s" % (TOOL, rel))


TOOL = "java .agent/Sdlc.java"
filled.update(KEY=new_ticket("Orders of 100 EUR or more ship free", "Story", "Orders of 100 EUR or more ship free. Below that the fee stays 4.90 EUR."), slug="free-shipping", base="develop", summary="Orders of 100 EUR or more ship free")

# 1 and 2: the ticket and the tool's answer, then the page. Its value for 99.99 EUR is wrong: the ticket says 4.90 EUR.
code, out = step(TOOL + " docs pull")
check("author: the ticket is pulled", code == 0 and "Jira " + filled["KEY"] in out, out)
code, out = step(TOOL + " approval check")
check("author: the tool says that one page is enough, and /story goes on after its approval", code == 0
      and out.startswith("NOT NEEDED: %s is a Story" % filled["KEY"]) and "/story %s takes the ticket from here to its pull request" % filled["KEY"] in out, out)
template, draft = re.search(r"Write one page from (\S+) to (\S+),", out).groups()
publish = re.search(r"Publish it with: (.+)", out).group(1)
page = (SOLO / template).read_text().replace("{KEY} {Story title}", filled["KEY"] + " Free shipping").replace("- LLD - {team}", "- LLD - payments")
page = page.replace("com/acme/shipping/", "com/acme/payments/shipping/").replace("    acceptance:\n", "      - README.md\n    acceptance:\n")
page = re.sub(r"\s*<!--.*?-->", "", page)
solo_write(draft, page.replace("4.90 EUR", "3.90 EUR"))
code, out = solo(publish)
check("author: the page is published with the command of that answer, as the ticket's only approval", code == 0
      and "This is the only approval for %s" % filled["KEY"] in out and out.rstrip().endswith("Next for %s: a person approves the page, then /story %s." % (filled["KEY"], filled["KEY"])), out)

# 3: /story again. Before the approval tasks create refuses, and names the approver's line.
code, out = step("git fetch origin")
check("author: fetch", code == 0, out)
code, out = step("git switch -c")
check("author: the ticket's branch", code == 0, out)
code, out = step(TOOL + " tasks create")
check("author: no task before the approval, with the line the approver posts", code != 0 and "is NOT approved" in out and "SDLC-APPROVED %s lld" % filled["KEY"] in out, out)
solo_approve()
again(TOOL + " docs pull")
code, out = again(TOOL + " tasks create")
filled["TASK"] = next((k for k, v in state()["issues"].items() if v.get("parent") == filled["KEY"]), "none")
check("author: the approved page makes the one task", code == 0 and "1 task(s) for %s from LLD v1." % filled["KEY"] in out, out)
code, out = step(TOOL + " task start")
check("author: the task starts", code == 0 and "ShippingFee.java" in out, out)

# 4: the page is wrong. It is corrected, published again and approved again before any test.
solo_write(draft, page)
code, out = solo(publish)
check("author: the corrected page is a new version", code == 0 and "Published LLD v2" in out, out)
code, out = again(TOOL + " tasks create")
code2, out2 = again(TOOL + " task start")
check("author: the approval of the wrong page does not count for the corrected one", code != 0 and "approves another version of the page (now v2)" in out
      and code2 != 0 and "The LLD changed since the tasks were created (now v2)" in out2, out + out2)
solo_approve()
code, out = again(TOOL + " docs pull")
check("author: the reviewer's sources hold the approved page", code == 0 and re.search(r"LLD \(ours\): .* v2 - APPROVED by Tech Lead", out), out)
code, out = again(TOOL + " tasks create")
code2, out2 = again(TOOL + " task start")
check("author: after the new approval the same task goes on", code == 0 and "Exists  " + filled["TASK"] in out and "from LLD v2." in out and code2 == 0
      and "4.90 EUR, as before" in out2, out + out2)

SRC, TEST = "src/main/java/com/acme/payments/shipping/ShippingFee.java", "src/test/java/com/acme/payments/shipping/ShippingFeeTest.java"
CODE = """package com.acme.payments.shipping;

public final class ShippingFee {
    private ShippingFee() {}

    public static int cents(int orderCents) {
        return 490;
    }
}
"""
CHECKS = """package com.acme.payments.shipping;

public class ShippingFeeTest {
    public static void main(String[] a) {
        if (ShippingFee.cents(9999) != 490) throw new AssertionError("99.99 EUR pays 4.90 EUR");
        if (ShippingFee.cents(10000) != 0) throw new AssertionError("100.00 EUR ships free");
        System.out.println("ShippingFeeTest ok");
    }
}
"""
solo_write(TEST, CHECKS)
solo_write(SRC, CODE)
code, out = run("sh", "build.sh", cwd=SOLO)
check("author: the test fails first, for the missing behaviour", code != 0 and "100.00 EUR ships free" in out, out)
solo_write(SRC, CODE.replace("return 490", "return orderCents >= 10000 ? 0 : 490"))
solo_write("README.md", (SOLO / "README.md").read_text() + "\nOrders of 100 EUR or more ship free.\n")
code, out = solo_commit("ship orders of 100 EUR or more free")
check("author: the commit passes the git hooks", code == 0, out)
code, out = step(TOOL + " verify")
check("author: verify passes, and runs the change's tests before and after it", code == 0 and "VERIFY PASSED" in out
      and "running the change's tests before and after it" in out, out[-1500:])

# 5: the review. The pull request waits for it; a proven finding is fixed test first, and reviewed again.
decision, why = solo_guard("run_in_terminal", {"command": "gh pr create --fill"})
check("author: no pull request before the review", decision == "deny" and "0 review round(s), at least 1 needed" in why, why)
code, out = solo_review("CHANGES_REQUESTED", "- [BLOCKING] F1 %s:7 - an order of -1.00 EUR is not refused - cites %s - repro: ShippingFee.cents(-100) -> 490" % (SRC, filled["KEY"]))
check("author: the reviewer records a proven finding", code == 0 and "CHANGES_REQUESTED (1 blocking finding(s))" in out, out)
(code, out), (code2, out2), told_by_status = new_session()
report = re.search(r"the last review did not approve: its findings are in (\S+)", told_by_status)
check("author, a new session after a review with findings: status names the report that holds them", code == 0 and code2 == 0 and "The page changed" not in out
      and bool(report) and "an order of -1.00 EUR is not refused" in (SOLO / report.group(1)).read_text(), told_by_status)
solo_write(TEST, CHECKS.replace("        System.out", """        try {
            ShippingFee.cents(-100);
            throw new AssertionError("-1.00 EUR is refused");
        } catch (IllegalArgumentException e) {
            if (!e.getMessage().equals("order total must not be negative")) throw e;
        }
        System.out"""))
code, out = run("sh", "build.sh", cwd=SOLO)
check("author: the finding's test fails first", code != 0 and "-1.00 EUR is refused" in out, out)
solo_write(SRC, CODE.replace("        return 490", """        if (orderCents < 0) throw new IllegalArgumentException("order total must not be negative");
        return orderCents >= 10000 ? 0 : 490"""))
code, out = solo_commit("refuse a negative order total")
code2, out2 = again(TOOL + " verify")
check("author: the fix is committed and verified", code == 0 and code2 == 0, out + out2[-1500:])
code, out = solo_review("APPROVE")
check("author: the second review approves", code == 0 and "(round 2): APPROVE" in out, out)

# 6 and 7: status, the pull request, CI.
code, out = step(TOOL + " status")
warns = [ln for ln in out.splitlines() if ln.startswith("WARN  ")]
check("author: status asks for no QA, and the pull request gate is ready", code == 0 and "QA: not required" in out and "PR gate: READY" in out, out)
code, out = step(TOOL + " check-pr")
check("author: check-pr passes, with status's warning about a test nobody could judge", code == 0 and warns and warns[-1] in out, out)
solo_write(".sdlc/%s/inbox/pr-body.md" % filled["KEY"], "Orders of 100 EUR or more ship free.\n\n%s\n" % "\n".join(warns))
code, out = step("git push -u origin HEAD")
check("author: the branch is pushed", code == 0, out)
code, out = step("gh pr create")
check("author: the guard lets the pull request open", code == 0 and "/pull/" in out, out)
admin("/__admin/ci", {"round": 1})
code, out = step(TOOL + " ci wait")
check("author: CI is red, and the digest is kept", code != 0 and "RESULT: GREEN" not in out and "failed rounds used: 1 of 3" in out, out)
solo_write(TEST, (SOLO / TEST).read_text().replace("        System.out", """        if (ShippingFee.cents(0) != 490) throw new AssertionError("0.00 EUR pays 4.90 EUR");
        System.out"""))
code, out = solo_commit("check the fee of an empty order, as CI asks")
code2, out2 = again(TOOL + " verify")
check("author: the fix of the red CI is committed and verified", code == 0 and code2 == 0, out + out2[-1500:])
code, out = again("git push")
check("author: the fix is not pushed before its review", code == 99 and "every fix is reviewed before it is pushed" in out, out)
solo_review("APPROVE", "- [ADVISORY] F2 the fix of the red CI")
code, out = again("git push")
check("author: the reviewed fix is pushed", code == 0, out)
admin("/__admin/ci", {"round": 2})
code, out = again(TOOL + " ci wait")
check("author: CI is green", code == 0 and "RESULT: GREEN" in out, out)
check("author: the run used every command of the file", not told, str(told))
code, out = run("sh", ".agent/bin/sdlc", "approval", "check", "PAY-100", "test-design", cwd=SOLO)
check("author: a story on the full route gets another answer than NOT NEEDED, so the author stops", not out.startswith("NOT NEEDED") and "NOT NEEDED:" not in out, out)

# A person asks for a change on the green pull request: a new version of the page, in a new session. The old code does not meet it.
later = page.replace("100.00 EUR", "50.00 EUR").replace("99.99 EUR", "49.99 EUR").replace("100 EUR", "50 EUR")
solo_write(draft, later)
code, out = solo(publish)
check("author: the page is published again after the pull request", code == 0 and "Published LLD v3" in out, out)
code, out = again("git push")
check("author: nothing is pushed to the open pull request before the new approval", code == 99 and "is at v3, but its tasks were made from v2" in out, out)
solo_approve()
(code, out), (code2, out2), told_by_status = new_session()
check("author, a new session after a new page: tasks create and status say that the page changed, though everything was done", code == 0 and code2 == 0
      and "The page changed since the tasks were made: v2 -> v3." in out and "the page changed to v3 after the last review" in told_by_status and "PR gate: not ready" in told_by_status, out + told_by_status)
code, out = again("git push")
check("author: the old code is not pushed as if it met the new page", code == 99 and "the page changed to v3 after the last review" in out, out)
solo_write(TEST, (SOLO / TEST).read_text().replace("cents(9999)", "cents(4999)").replace("99.99 EUR", "49.99 EUR").replace("cents(10000)", "cents(5000)").replace("100.00 EUR", "50.00 EUR"))
code, out = run("sh", "build.sh", cwd=SOLO)
check("author: the new value's test fails first", code != 0 and "50.00 EUR ships free" in out, out)
solo_write(SRC, (SOLO / SRC).read_text().replace("10000", "5000"))
solo_write("README.md", (SOLO / "README.md").read_text().replace("Orders of 100 EUR", "Orders of 50 EUR"))
code, out = solo_commit("ship orders of 50 EUR or more free")
code2, out2 = again(TOOL + " verify")
code3, out3 = solo_review("APPROVE", "- [ADVISORY] F3 reviewed against v3 of the page")
check("author: the change for the new page is committed, verified and reviewed", code == 0 and code2 == 0 and code3 == 0, out + out2[-1500:] + out3)
code, out = again(TOOL + " check-pr")
check("author: check-pr reads the live page, and it is the one the tasks have", code == 0 and "is still the one its tasks were made from (v3)" in out, out)
code, out = again("git push")
code2, out2 = again(TOOL + " ci wait")
check("author: the new change is pushed, and CI is green", code == 0 and code2 == 0 and "RESULT: GREEN" in out2, out + out2)

# The story outgrows the route: the work needs a security file, which its page does not name. The corrected page is too big for the route.
RULES_FILE = "src/main/java/com/acme/payments/security/FeeRules.java"
decision, why = solo_guard("create_file", {"filePath": str(SOLO / RULES_FILE)})
check("author: a file outside the page's scope is refused, with the way for either route", decision == "deny" and "a new version of the LLD must name it" in why
      and "the author of a one-page ticket corrects the page itself" in why, why)
solo_write(draft, later.replace("    acceptance:\n", "      - %s\n    acceptance:\n" % RULES_FILE))
code, out = solo(publish)
check("author: publishing says that the page is too big, and ends with the full route's next command", code == 0 and "task T1 may change %s (paths.fullRoute)" % RULES_FILE in out
      and "only approval" not in out and out.rstrip().endswith("Next for {0}: /test-design {0}, then a person approves the LLD, then /feature {0}.".format(filled["KEY"])), out)
solo_approve()
code, out = again(TOOL + " approval check")
code2, out2 = again(TOOL + " tasks create")
code3, out3 = again("git push")
check("author: approved or not, the one-page route is over: no task and no push without a test design", code != 0 and "NOT NEEDED:" not in out and code2 != 0
      and "Test design of %s is NOT approved" % filled["KEY"] in out2 and code3 == 99 and "is at v4, but its tasks were made from v3" in out3, out + out2 + out3)

# A bug from its ticket to green CI, with every command of the file in its order again. Its parent has an LLD, which is not the bug's page.
told[:] = COMMANDS
run("git", "switch", "-q", "develop", cwd=SOLO)
filled.update(KEY=new_ticket("A meter that rolls over bills wrong units", "Bug", "9998 then 0001 bills -9997 units. It must bill 3.", "PAY-100"), slug="rollover", summary="Bill the units of a meter that rolls over")
code, out = step(TOOL + " docs pull")
check("author, a bug: only its parent's LLD is there, with another key in its title", code == 0 and re.search(r"LLD \(ours\): PAY-100 ", out) and "LLD (ours): %s " % filled["KEY"] not in out, out)
code, out = step(TOOL + " approval check")
check("author, a bug: one page is enough", code == 0 and out.startswith("NOT NEEDED: %s is a Bug" % filled["KEY"]) and "/story %s" % filled["KEY"] in out, out)
template, draft = re.search(r"Write one page from (\S+) to (\S+),", out).groups()
publish = re.search(r"Publish it with: (.+)", out).group(1)
page = (SOLO / template).read_text().replace("{KEY} {Bug title}", filled["KEY"] + " Meter rollover").replace("- LLD - {team}", "- LLD - payments")
solo_write(draft, re.sub(r"\s*<!--.*?-->", "", page.replace("com/acme/billing/", "com/acme/payments/billing/")))
code, out = solo(publish)
check("author, a bug: the page is published, and the next step is /story", code == 0 and out.rstrip().endswith("Next for {0}: a person approves the page, then /story {0}.".format(filled["KEY"])), out)
step("git fetch origin")
code, out = step("git switch -c")
check("author, a bug: the ticket's branch", code == 0, out)
code, out = step(TOOL + " tasks create")
check("author, a bug: no task before the approval", code != 0 and "is NOT approved" in out, out)
solo_approve()
code, out = again(TOOL + " tasks create")
filled["TASK"] = next((k for k, v in state()["issues"].items() if v.get("parent") == filled["KEY"]), "none")
code2, out2 = step(TOOL + " task start")
check("author, a bug: the approved page makes its one task, and it starts", code == 0 and code2 == 0 and "Meter.java" in out2, out + out2)
SRC, TEST = "src/main/java/com/acme/payments/billing/Meter.java", "src/test/java/com/acme/payments/billing/MeterTest.java"
CODE = """package com.acme.payments.billing;

public final class Meter {
    private Meter() {}

    public static int units(int before, int after) {
        return after - before;
    }
}
"""
solo_write(SRC, CODE)
solo_write(TEST, """package com.acme.payments.billing;

public class MeterTest {
    public static void main(String[] a) {
        if (Meter.units(10, 15) != 5) throw new AssertionError("10 then 15 bills 5 units");
        if (Meter.units(9998, 1) != 3) throw new AssertionError("9998 then 0001 bills 3 units");
        System.out.println("MeterTest ok");
    }
}
""")
code, out = run("sh", "build.sh", cwd=SOLO)
check("author, a bug: the test fails first, for the bug", code != 0 and "9998 then 0001 bills 3 units" in out, out)
solo_write(SRC, CODE.replace("return after - before", "return after >= before ? after - before : 10000 - before + after"))
LESSONS = "docs/agent/lessons.md"
solo_write(LESSONS, ((SOLO / LESSONS).read_text() if (SOLO / LESSONS).exists() else "") + "\n- src/main/java/com/acme/payments/billing: a meter restarts at 0 after 9999. Test each difference of two reads across it.\n")
code, out = solo_commit("bill a meter that rolls over", "fix", "Cause: units() took the second read to be the larger one.")
check("author, a bug: the fix is committed with its cause and its lesson", code == 0 and "Cause: units()" in run("git", "log", "-1", "--format=%B", cwd=SOLO)[1]
      and LESSONS in run("git", "show", "--name-only", "--format=", "HEAD", cwd=SOLO)[1], out)
code, out = step(TOOL + " verify")
check("author, a bug: verify runs the change's tests before and after it", code == 0 and "running the change's tests before and after it" in out, out[-1500:])
code, out = solo_review("APPROVE")
check("author, a bug: the review approves", code == 0, out)
code, out = step(TOOL + " status")
warns = [ln for ln in out.splitlines() if ln.startswith("WARN  ")]
check("author, a bug: the pull request gate is ready, and no QA is asked for", code == 0 and "PR gate: READY" in out and "QA: not required" in out, out)
code, out = step(TOOL + " check-pr")
check("author, a bug: check-pr passes, with the lesson outside the task's scope", code == 0 and "RESULT: PASSED" in out, out)
solo_write(".sdlc/%s/inbox/pr-body.md" % filled["KEY"], "A meter that rolls over bills the units used.\n\n%s\n" % "\n".join(warns))
code, out = step("git push -u origin HEAD")
code2, out2 = step("gh pr create")
check("author, a bug: pushed, and the pull request is open", code == 0 and code2 == 0 and "/pull/" in out2, out + out2)
code, out = step(TOOL + " ci wait")
check("author, a bug: CI is green, and the run used every command of the file", code == 0 and "RESULT: GREEN" in out and not told, out + str(told))
