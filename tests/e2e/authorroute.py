"""/story: a small story from its ticket to a green pull request, with the commands author.agent.md tells the agent to run, taken from that file, in its order.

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
    """Runs a command as the agent does: the guard decides first."""
    for name, value in filled.items():
        command = command.replace("<%s>" % name, value)
    decision, why = solo_guard("run_in_terminal", {"command": command})
    if decision != "allow":
        return 99, "the guard: %s: %s" % (decision, why)
    return run(*shlex.split(command), cwd=SOLO)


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


def solo_commit(summary):
    run("git", "add", "-A", cwd=SOLO)
    return solo("git commit -m %s" % shlex.quote(COMMIT.replace("<summary>", summary)))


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
req = urllib.request.Request("http://127.0.0.1:%s/rest/api/2/issue" % PORT, method="POST", headers={"Content-Type": "application/json"},
                             data=json.dumps({"fields": {"summary": "Orders of 100 EUR or more ship free", "issuetype": {"name": "Story"},
                                                         "description": "Orders of 100 EUR or more ship free. Below that the fee stays 4.90 EUR."}}).encode())
filled.update(KEY=json.loads(urllib.request.urlopen(req).read())["key"], slug="free-shipping", base="develop", summary="Orders of 100 EUR or more ship free")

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
      and "This is the only approval for %s" % filled["KEY"] in out, out)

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
admin("/__admin/ci", {"round": 2})
code, out = step(TOOL + " ci wait")
check("author: CI is green", code == 0 and "RESULT: GREEN" in out, out)
check("author: the run used every command of the file", not told, str(told))
code, out = run("sh", ".agent/bin/sdlc", "approval", "check", "PAY-100", "test-design", cwd=SOLO)
check("author: a story on the full route gets another answer than NOT NEEDED, so the author stops", not out.startswith("NOT NEEDED") and "NOT NEEDED:" not in out, out)
