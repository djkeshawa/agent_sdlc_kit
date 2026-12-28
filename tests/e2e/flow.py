"""End-to-end run of the Agentic SDLC kit against mock Jira/Confluence/Jenkins/SonarQube and a fake gh.

Normally started by run.py, which also starts mock.py. By hand:
    python3 mock.py <port> &
    python3 flow.py <template-dir> <work-dir> <port>
<work-dir> is DELETED and recreated. Prints PASS/FAIL per check and a summary; exit code 1 when a check fails.
The build is a stand-in (tools/Build.java) so the test needs only a JDK, git and Python 3, no Maven."""
import json
import os
import re
import shutil
import subprocess
import sys
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

TEMPLATE, WORK, PORT = Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3]
HERE = Path(__file__).resolve().parent
PROJ, ORIGIN = WORK / "payments", WORK / "origin.git"
# Nothing of the caller's shell that names a repository, a site, a login or a proxy may reach git, the tool or
# the fake gh: git obeys GIT_DIR (the flow would commit into that repository), the tool lets JIRA_*,
# CONFLUENCE_*, JENKINS_* and SONAR_* win over .agent/local.env (it would talk to that site, not to the mock),
# and the tool and urllib send even 127.0.0.1 through a *_proxy. Nor the base branch of a pull request build. Nor CI,
# which tells the guard that nobody is there to answer: the flow plays a person who is.
# Taken out of os.environ itself, so that this process's own requests to the mock and the files it runs in its
# namespace (vitest.py, multi.py, prreport.py) get the same environment, also when this file is started by hand.
for _name in [k for k in os.environ if re.match(r"(?i)(GIT_|JIRA_|CONFLUENCE_|JENKINS_|SONAR_|\w*_PROXY$)", k)
              or k in ("SDLC_BASE_BRANCH", "GITHUB_BASE_REF", "CHANGE_TARGET", "CI")]:
    del os.environ[_name]
ENV = dict(os.environ, PATH=str(HERE / "bin") + os.pathsep + os.environ["PATH"], MOCK_PORT=PORT,
           GIT_AUTHOR_NAME="Dev", GIT_AUTHOR_EMAIL="dev@acme.test", GIT_COMMITTER_NAME="Dev", GIT_COMMITTER_EMAIL="dev@acme.test")
RESULTS = []


def check(name, ok, detail=""):
    RESULTS.append((name, bool(ok)))
    print(("PASS " if ok else "FAIL ") + name + ("" if ok or not detail else "\n      " + detail.strip().replace("\n", "\n      ")[:1500]))


def run(*cmd, inp=None, cwd=None, timeout=600):
    r = subprocess.run(list(cmd), cwd=cwd or PROJ, env=ENV, input=inp, capture_output=True, text=True, timeout=timeout)
    return r.returncode, r.stdout + r.stderr


def sdlc(*args, inp=None):
    return run("sh", ".agent/bin/sdlc", *args, inp=inp)


def git(*args):
    return run("git", *args)


def admin(path, data=None, method="POST"):
    req = urllib.request.Request("http://127.0.0.1:%s%s" % (PORT, path), method=method,
                                 data=json.dumps(data).encode() if data is not None else None, headers={"Content-Type": "application/json"})
    return json.loads(urllib.request.urlopen(req).read() or b"{}")


def state():
    return admin("/__admin/state", method="GET")


def hook(tool, args, event="pre-tool-use", fmt=None):
    payload = json.dumps({"hook_event_name": "PreToolUse", "tool_name": tool, "tool_input": args, "cwd": str(PROJ)})
    cmd = ["sh", ".agent/bin/sdlc", "hook", event] + (["--for", fmt] if fmt else [])
    code, out = run(*cmd, inp=payload)
    if event != "pre-tool-use":
        return out
    for line in out.splitlines():
        if line.startswith("{"):
            d = json.loads(line)
            return (d.get("hookSpecificOutput") or {}).get("permissionDecision", "allow"), d.get("hookSpecificOutput", {}).get("permissionDecisionReason", "")
    return "allow", out


def bash(cmd):
    return hook("run_in_terminal", {"command": cmd})


def write(rel, text):
    p = PROJ / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(text)


def agent_write(rel, text, expect="allow"):
    d, why = hook("create_file", {"filePath": str(PROJ / rel)})
    check("agent edit %s -> %s" % (rel, expect), d == expect, why)
    if d == "allow":
        write(rel, text)


def head():
    return git("rev-parse", "HEAD")[1].strip()


def commit(msg):
    git("add", "-A")
    return git("commit", "-m", msg)


shutil.rmtree(WORK, ignore_errors=True)
PROJ.mkdir(parents=True)
run("git", "init", "-q", "--bare", "-b", "develop", str(ORIGIN), cwd=WORK)
git("init", "-q", "-b", "develop")
git("remote", "add", "origin", str(ORIGIN))
write("README.md", "# payments-service\n")
write("pom.xml", "<project><!-- stand-in: this machine has no Maven, build.sh is the build --></project>\n")
write("build.sh", "set -e\njava tools/Build.java\n")
write(".gitignore", "target/\n")
write("tools/Build.java", """import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** Stand-in for Maven on a machine without javac on the PATH: compile src/, run every *Test main. */
public class Build {
    public static void main(String[] a) throws Exception {
        Path out = Path.of("target/classes");
        Files.createDirectories(out);
        List<String> src;
        try (Stream<Path> s = Files.walk(Path.of("src"))) { src = s.map(Path::toString).filter(x -> x.endsWith(".java")).toList(); }
        List<String> args = new ArrayList<>(List.of("-nowarn", "-d", out.toString()));
        args.addAll(src);
        if (javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(new String[0])) != 0) System.exit(1);
        for (String f : src) {
            if (!f.startsWith("src/test/java/") || !f.endsWith("Test.java")) continue;
            String cls = f.substring("src/test/java/".length(), f.length() - 5).replace('/', '.');
            Process p = new ProcessBuilder("java", "-cp", out.toString(), cls).inheritIO().start();
            if (p.waitFor() != 0) System.exit(1);
        }
        System.out.println("BUILD OK");
    }
}
""")
write("src/main/java/com/acme/payments/App.java", "package com.acme.payments;\n\npublic class App {\n    public static void main(String[] a) {}\n}\n")
write("src/test/java/com/acme/payments/AppTest.java", "package com.acme.payments;\n\npublic class AppTest {\n    public static void main(String[] a) { System.out.println(\"AppTest ok\"); }\n}\n")
git("add", "-A")
git("commit", "-q", "-m", "chore(PAY-1): initial service")
git("push", "-q", "origin", "develop")
for item in TEMPLATE.iterdir():
    if item.is_dir():
        shutil.copytree(item, PROJ / item.name, ignore=shutil.ignore_patterns(".build"))
    else:
        shutil.copy2(item, PROJ / item.name)
yml = (PROJ / ".agent/sdlc.yml").read_text()
base = "http://127.0.0.1:%s" % PORT
for old, new in [("url: https://yourcompany.atlassian.net\n", "url: %s\n" % base), ("projectKeys: [PAY]", "projectKeys: [PAY]"),
                 ("url: https://yourcompany.atlassian.net/wiki", "url: %s/wiki" % base),
                 ("  jenkins:\n    url: \"\"", "  jenkins:\n    url: %s" % base), ("  sonar:\n    url: \"\"", "  sonar:\n    url: %s" % base),
                 ("projectKey: com.yourcompany:payments-service", "projectKey: acme:payments"),
                 ("    testDesign: []\n    lld: []\n    solution: []\n  botAccounts: []", "    testDesign: [qe-lead-1]\n    lld: [tech-lead-1]\n    solution: [architect-1]\n  botAccounts: [bot-1]"),
                 ("tools: [copilot] ", "tools: [copilot, claude, codex]"), ("pollSeconds: 30", "pollSeconds: 10"),
                 ("time: {maxMinutes: 0}", "time: {maxMinutes: 600}")]:
    assert old in yml, old
    yml = yml.replace(old, new, 1)
yml += "\nbuild:\n  verify: sh build.sh\n"
(PROJ / ".agent/sdlc.yml").write_text(yml)

# A team may reword its own AGENTS.md, templates and agents: the self tests of its repository do not check their wording (only the
# kit's own run does, with --kit-texts). Both runs and setup (which runs the quick ones), in a copy of the template, side by side with
# the flow; the result is checked at the end.
OWN = WORK / "own-texts"
shutil.copytree(TEMPLATE, OWN, ignore=shutil.ignore_patterns(".build"))
for rel, old, new in [("AGENTS.md", "takes this flow. A bug takes it small", "follows this flow. A bug follows it in small"),
                      (".agent/templates/lld.md", "## Overview for the approver", "## Summary for the approver"),
                      (".github/agents/designer.agent.md", "If the draft file exists, go on from it.", "If the draft file exists, continue it.")]:
    text = (OWN / rel).read_text()
    assert old in text, (rel, old)
    (OWN / rel).write_text(text.replace(old, new))


def own_texts():
    subprocess.run(["git", "init", "-q", "-b", "develop"], cwd=OWN, check=True)
    return [subprocess.run(["java", ".agent/Sdlc.java"] + args, cwd=OWN, capture_output=True, text=True, timeout=3600)
            for args in (["selftest", "--quick"], ["selftest"], ["setup"])]


OWN_RUNS = ThreadPoolExecutor(max_workers=1).submit(own_texts)

# a word setup does not take changes nothing (the self tests cannot try it: setup runs them)
code, out = run("java", ".agent/Sdlc.java", "setup", "help", timeout=1800)
check("setup help runs no setup: one line of usage, exit 3", code == 3 and out.strip().splitlines()[-1:] == ["usage: java .agent/Sdlc.java setup"]
      and git("config", "core.hooksPath")[1].strip() != ".githooks", out)
# an option selftest does not read runs no self test: before the check it ran all of them, for minutes
code, out = sdlc("selftest", "--bogus")
check("selftest --bogus runs no self test: one line that names its options, exit 3", code == 3 and "SELFTEST" not in out
      and out.strip().splitlines()[-1:] == ["--bogus is not an option of `selftest`, so nothing ran. Its options: --quick, --kit-texts."], out)
# setup runs the self tests, which take more than ten minutes on a slow runner
own_hook = PROJ / ".git/hooks/post-checkout"
own_hook.parent.mkdir(exist_ok=True)
own_hook.write_text("#!/bin/sh\n")
own_hook.chmod(0o755)
code, out = run("java", ".agent/Sdlc.java", "setup", timeout=1800)
check("setup names the project's own git hooks that stop", "Git no longer runs the hooks in .git/hooks: post-checkout." in out and own_hook.exists(), out[:1500])
SELFTEST_OUT = out  # setup runs the quick suite, including the Vitest reporter
check("setup (hooks path, ignores, local.env, self test)", code == 0 and "SELFTEST PASSED" in out, "\n".join(ln for ln in out.splitlines() if "FAIL" in ln) or out)
check("setup describes the kit merge, separate profile and first story in order",
      0 <= out.find("merge the kit") < out.find("separate branch and run /analyse") < out.find("merge the profile before starting /feature"), out)
check("setup set core.hooksPath", git("config", "core.hooksPath")[1].strip() == ".githooks")
check("setup says what the record of an agent's commit holds and how to switch it off",
      "- audit record: " in out and "Off: audit.commitRecord: off in .agent/sdlc.yml" in out, out[-1500:])
write(".agent/local.env", "JIRA_USER=bot@acme.test\nJIRA_TOKEN=jira-test-token\nJENKINS_USER=dev\nJENKINS_TOKEN=jenkins-test-token\nSONAR_TOKEN=sonar-test-token\n")
code, out = sdlc("config", "check")
check("config check", code == 0, out)
code, out = sdlc("config", "apply")
check("config apply generates Claude Code and Codex setups", code == 0 and (PROJ / ".claude/settings.json").exists() and (PROJ / ".codex/hooks.json").exists(), out)
code, out = sdlc("doctor")
check("doctor reaches mock Jira and Confluence", "Jira" in out and code in (0, 1), out)
print("      doctor:", " | ".join(ln.strip() for ln in out.splitlines() if ln.strip())[:600])

code, out = git("switch", "-c", "chore/PAY-1-agent-kit")
git("add", "-A")
code, out = git("commit", "-m", "chore(PAY-1): add agent kit")
check("kit commit passes the git hooks", code == 0, out)
git("switch", "-q", "develop")
git("merge", "-q", "--ff-only", "chore/PAY-1-agent-kit")
code, out = git("push", "origin", "develop")
check("pre-push refuses a direct push to develop", code != 0 and "protected" in out.lower(), out)
git("push", "-q", "--no-verify", "origin", "develop")

code, out = sdlc("analyse")
check("analyse collects repository facts", code == 0 and (PROJ / ".sdlc/analysis/facts.md").exists(), out)

admin("/__admin/page", {"space": "PROD", "title": "PAY-100 Refunds - One Pager",
                         "storage": "<h2>Goal</h2><p>Customers can refund a paid order within 30 days.</p>"})
admin("/__admin/page", {"space": "ARCH", "title": "PAY-10 Refunds - HLD",
                         "storage": "<h2>4.3 Refund API</h2><p>POST /orders/{id}/refunds; orders-service owns orders.</p>"})
admin("/__admin/page", {"space": "ORDERSDEV", "title": "PAY-100 - LLD - orders",
                         "storage": "<h2>Contract</h2><p>GET /orders/{id} returns paidAt.</p>"})
code, out = sdlc("docs", "pull", "PAY-100")
src = PROJ / ".sdlc/PAY-100/sources"
names = sorted(p.name for p in src.iterdir()) if src.exists() else []
check("docs pull: story, epic (parent chain), one pager, HLD, other team's LLD", code == 0 and "jira-PAY-100.md" in names and "jira-PAY-10.md" in names
      and any(n.startswith("onePager-") for n in names) and any(n.startswith("hld-") for n in names) and any(n.startswith("lld-other-") for n in names), out + str(names))

td = """# PAY-100 Refunds - Test scenarios

## Overview for the approver

- Decided by a person: D-01 the window counts calendar days - "calendar days" (QE lead, 2026-12-01)
- Assumed by the agent: A-01 day 30 is inside the window, e.g. paid 30 days ago is refunded; not chosen: day 30 refused
- Still open: none

## Requirements

| Id | Requirement | Source |
| --- | --- | --- |
| R-01 | "Customers can refund a paid order within 30 days" | One pager |

## Refund window

### TS-01 Paid order inside the window is refunded

- Requirements: R-01
- Level: integration
- Priority: P1
- Type: functional
- Given an order paid 3 days ago
- When a refund is requested
- Then the refund is accepted

### TS-02 Refund on day 31 is refused

- Requirements: R-01
- Level: unit
- Priority: P1
- Type: boundary
- Given an order paid 31 days ago
- When a refund is requested
- Then REFUND_WINDOW_CLOSED

## Security

### TS-03 Another customer's order cannot be refunded

- Requirements: R-01
- Level: integration
- Priority: P1
- Type: security
- Given order O1 of customer A
- When customer B requests a refund
- Then not found

![sneaky](../../../.agent/local.env)
"""
agent_write(".sdlc/PAY-100/drafts/test-design.md", td)
code, out = sdlc("docs", "publish", "PAY-100", "test-design", "--file", ".sdlc/PAY-100/drafts/test-design.md")
st = state()
td_page = next((pid for pid, p in st["pages"].items() if p["title"] == "PAY-100 - Test scenarios"), None)
check("test design published to Confluence (QE space)", code == 0 and td_page and st["pages"][td_page]["space"] == "QE", out)
check("mind map image attached", any(a["file"] == "mindmap.png" for a in st["attachments"]), json.dumps(st["attachments"]))
mind = re.search(r"mindmap\n(.*?)\]\]>", st["pages"][td_page]["storage"], re.S) if td_page else None
check("the approver's overview is on the page and no area of the mind map", mind is not None and "Refund window" in mind.group(1) and "Overview" not in mind.group(1)
      and "Overview for the approver" in st["pages"][td_page]["storage"], st["pages"][td_page]["storage"] if td_page else out)
check("draft image pointing at local.env NOT uploaded", not any("local.env" in a["file"] for a in st["attachments"]) and "not uploading" in out, out)
check("bot comment with the approval line on PAY-100", any("SDLC-APPROVED PAY-100 test-design" in c["body"] for c in st["comments"].get("PAY-100", [])))

code, out = sdlc("approval", "check", "PAY-100", "test-design")
check("not approved before a human approves", code != 0, out)
line = sdlc("approval", "line", "PAY-100", "test-design")[1].strip().splitlines()[-1]
d, _ = bash("java .agent/Sdlc.java jira comment PAY-100 --text '%s'" % line)
check("agent cannot post the approval line", d == "deny")
admin("/__admin/comment", {"key": "PAY-100", "body": line, "accountId": "dev-1", "name": "Dev"})
code, out = sdlc("approval", "check", "PAY-100", "test-design")
check("approval by a non-approver does not count", code != 0 and "not in gates.approvers" in out, out)
admin("/__admin/comment", {"key": "PAY-100", "body": line, "accountId": "qe-lead-1", "name": "QE Lead", "edited": True})
code, out = sdlc("approval", "check", "PAY-100", "test-design")
check("an edited approval comment does not count", code != 0 and "edited" in out, out)
admin("/__admin/comment", {"key": "PAY-100", "body": "{noformat}%s{noformat}" % line, "accountId": "qe-lead-1", "name": "QE Lead"})
code, out = sdlc("approval", "check", "PAY-100", "test-design")
check("QE lead approval counts", code == 0 and "APPROVED" in out, out)

lld = """# PAY-100 - LLD - payments

## Overview for the approver

- Decided by a person: none
- Assumed by the agent: A-01 the policy is its own class, e.g. RefundWindowPolicy; not chosen: a check inside the controller
- Still open: none

## 9. Work breakdown

```yaml
# sdlc-tasks
tasks:
  - id: T1
    title: Refund window policy
    scope:
      - src/main/java/com/acme/payments/refund/policy/**
      - src/test/java/com/acme/payments/refund/policy/**
    scenarios: [TS-02]
    acceptance:
      - Given an order paid 31 days ago, when checked, then REFUND_WINDOW_CLOSED (TS-02)
  - id: T2
    title: Refund API
    dependsOn: [T1]
    scope:
      - src/main/java/com/acme/payments/refund/api/**
      - src/test/java/com/acme/payments/refund/api/**
    scenarios: [TS-01, TS-03]
    acceptance:
      - Given a paid order within 30 days, when refunded, then accepted (TS-01)
      - Given another customer's order, when refunded, then not found (TS-03)
```
"""
agent_write(".sdlc/PAY-100/drafts/lld.md", lld)
code, out = sdlc("docs", "publish", "PAY-100", "lld", "--file", ".sdlc/PAY-100/drafts/lld.md")
check("LLD published (PAYDEV space)", code == 0, out)
asked = [c["body"] for c in state()["comments"]["PAY-100"] if "LLD v" in c["body"]]
check("Jira says since when the LLD waits for approval, and by whom", len(asked) == 1 and re.search(r"\nWaiting for approval since \d{4}-\d\d-\d\d \d\d:\d\d UTC by \[~accountid:tech-lead-1\]\.\n", asked[0]), str(asked))
git("switch", "-q", "-c", "feature/PAY-100-refunds")
code, out = sdlc("tasks", "create", "PAY-100")
check("tasks create refused while the LLD is not approved", code != 0, out)
lline = sdlc("approval", "line", "PAY-100", "lld")[1].strip().splitlines()[-1]
admin("/__admin/comment", {"key": "PAY-100", "body": lline, "accountId": "tech-lead-1", "name": "Tech Lead"})
check("tech lead approval counts", sdlc("approval", "check", "PAY-100", "lld")[0] == 0)
lld_page = next(pid for pid, p in state()["pages"].items() if p["title"] == "PAY-100 - LLD - payments")
admin("/__admin/edit", {"id": lld_page, "append": "<p>late edit in Confluence</p>"})
code, out = sdlc("approval", "check", "PAY-100", "lld")
check("editing the LLD after approval voids the approval", code != 0, out)
lline = sdlc("approval", "line", "PAY-100", "lld")[1].strip().splitlines()[-1]
admin("/__admin/comment", {"key": "PAY-100", "body": lline, "accountId": "tech-lead-1", "name": "Tech Lead"})
check("re-approved after the edit", sdlc("approval", "check", "PAY-100", "lld")[0] == 0)
admin("/__admin/edit", {"id": lld_page, "append": "<p>edit by the tech lead</p>", "author": "tech-lead-1"})
lline = sdlc("approval", "line", "PAY-100", "lld")[1].strip().splitlines()[-1]
admin("/__admin/comment", {"key": "PAY-100", "body": lline, "accountId": "tech-lead-1", "name": "Tech Lead"})
code, out = sdlc("approval", "check", "PAY-100", "lld")
check("four eyes: the author of the page version cannot approve it", code != 0 and "cannot approve" in out, out)
admin("/__admin/edit", {"id": lld_page, "append": "<p>edit by a developer</p>", "author": "dev-1"})
lline = sdlc("approval", "line", "PAY-100", "lld")[1].strip().splitlines()[-1]
admin("/__admin/comment", {"key": "PAY-100", "body": lline, "accountId": "tech-lead-1", "name": "Tech Lead"})
code, out = sdlc("approval", "check", "PAY-100", "lld")
check("four eyes: approval of someone else's version counts", code == 0, out)
admin("/__admin/edit", {"id": td_page, "append": "<p>late edit of the test design</p>", "author": "dev-1"})
code, out = sdlc("tasks", "create", "PAY-100")
check("tasks create refused while the test design is not approved, with the line its approver posts", code != 0 and "Test design of PAY-100 is NOT approved" in out
      and "SDLC-APPROVED PAY-100 test-design " in out and not any(v["type"] == "Sub-task" for v in state()["issues"].values()), out)
line = sdlc("approval", "line", "PAY-100", "test-design")[1].strip().splitlines()[-1]
admin("/__admin/comment", {"key": "PAY-100", "body": line, "accountId": "qe-lead-1", "name": "QE Lead"})

code, out = sdlc("tasks", "create", "PAY-100")
st = state()
subs = sorted(k for k, v in st["issues"].items() if v["type"] == "Sub-task")
check("tasks create: Jira sub-tasks from the LLD", code == 0 and subs == ["PAY-101", "PAY-102"], out + str(subs))
goes_on = [c["body"] for c in st["comments"]["PAY-100"] if "Work goes on" in c["body"]]
check("Jira says once that the work goes on after the approvals", len(goes_on) == 1
      and re.fullmatch(r"\[sdlc-bot\] Work goes on: Test design v\d+ and LLD v\d+ are approved\. 2 tasks are ready to start\.", goes_on[0]), str(goes_on))
T1, T2 = "PAY-101", "PAY-102"
# --create-anyway from the command line: a create of T2 that got no answer, while the search does not list it
state_file = PROJ / ".sdlc/PAY-100/state.json"
saved_state = state_file.read_text()
lost = json.loads(saved_state)
lost["tasks"].pop(T2)
lost["creating"] = {"T2": ""}
state_file.write_text(json.dumps(lost))
admin("/__admin/hide", {"keys": [T2]})
code, out = sdlc("tasks", "create", "PAY-100")
extra = [k for k, v in state()["issues"].items() if v.get("parent") == "PAY-100" and k not in (T1, T2)]
check("tasks create after a create that got no answer refuses, and names --create-anyway", code == 1 and "got no answer from Jira" in out
      and "--create-anyway" in out and not extra, out)
code, out = sdlc("tasks", "create", "PAY-100", "--create-anyway")
extra = [k for k, v in state()["issues"].items() if v.get("parent") == "PAY-100" and k not in (T1, T2)]
check("tasks create --create-anyway creates T2 again, and no second T1", code == 0 and len(extra) == 1 and state()["issues"][extra[0]]["summary"].startswith("[T2]")
      and ("Exists  %s [T1]" % T1) in out, out)
admin("/__admin/hide", {"keys": []})
for k in extra:
    admin("/__admin/drop", {"key": k})
state_file.write_text(saved_state)

code, out = sdlc("task", "start", T2)
check("task start refused while its dependency is not approved", code != 0, out)
d, _ = hook("create_file", {"filePath": str(PROJ / "src/main/java/com/acme/payments/refund/policy/RefundPolicy.java")})
check("code edit before task start is refused", d == "deny")
code, out = sdlc("task", "start", T1)
st = state()
check("task start: Jira task and story In Progress", code == 0 and st["issues"][T1]["status"] == "In Progress" and st["issues"]["PAY-100"]["status"] == "In Progress", out)
TIME = re.compile(r"Time budget: time used: (\d+) min, left: (\d+) min of 600 \(since ")
m = TIME.search(out)
check("time budget: task start starts the clock and shows the time used and left", m and int(m.group(1)) + int(m.group(2)) == 600
      and "startedAt" in json.loads((PROJ / ".sdlc/PAY-100/state.json").read_text()).get("timeBudget", {}), out)
code, out = sdlc("status")
check("time budget: status shows the time used and left", code == 0 and TIME.search(out), out)
code, out = run("sh", ".agent/bin/sdlc", "hook", "session-start", "--for", "claude", inp="{}")
check("time budget: the session-start hook gives the agent the time used and left",
      code == 0 and any(TIME.search(json.loads(ln)["hookSpecificOutput"]["additionalContext"]) for ln in out.splitlines() if ln.startswith("{")), out)
git("switch", "-q", "-c", "bugfix/PAY-200-other")
d, why = hook("create_file", {"filePath": str(PROJ / "src/main/java/com/acme/payments/refund/policy/RefundPolicy.java")})
check("on another ticket's branch the task is not active: an edit in its scope is refused", d == "deny" and "no active task on branch `bugfix/PAY-200-other`" in why and "tasks list <KEY>" in why, why)
code, out = sdlc("status")
check("status on another ticket's branch: no active task, the story stays", code == 0 and "Story: PAY-100" in out
      and "Story PAY-100: its task PAY-101 belongs to branch feature/PAY-100-refunds; this branch has no active task (code edits blocked)."
      " To go on with it: git switch feature/PAY-100-refunds." in out, out)
git("switch", "-q", "feature/PAY-100-refunds")
check("back on the story's branch the task is active again",
      hook("create_file", {"filePath": str(PROJ / "src/main/java/com/acme/payments/refund/policy/RefundPolicy.java")})[0] == "allow")
check("edit outside the task scope refused", hook("create_file", {"filePath": str(PROJ / "src/main/java/com/acme/payments/refund/api/X.java")})[0] == "deny")
check("edit of a guardrail file refused", hook("replace_string_in_file", {"filePath": str(PROJ / ".agent/sdlc.yml")})[0] == "deny")
check("shell write outside scope refused", bash("echo x > src/main/java/com/acme/payments/App.java")[0] == "deny")
check("secret read by glob refused", bash("cat .agent/*")[0] == "deny")
check("skip tests refused", bash("./mvnw -B -DskipTests verify")[0] == "deny")
check("escaped secret path refused", bash("cat .agent/local.e\\nv")[0] == "deny")
check("decoded path needs approval", bash("cat $(echo LmFnZW50L2xvY2FsLmVudg== | base64 -d)")[0] == "ask")
check("skip tests through a wrapper shell refused", bash("sh mvnw -B -DskipTests verify")[0] == "deny")
check("skip tests through MAVEN_OPTS refused", bash("MAVEN_OPTS=-DskipTests java .agent/Sdlc.java verify")[0] == "deny")
r = subprocess.run(["sh", ".agent/bin/sdlc", "verify"], cwd=PROJ, env=dict(ENV, MAVEN_OPTS="-Xmx1g -DskipTests"), capture_output=True, text=True)
check("verify itself refuses to run with MAVEN_OPTS=-DskipTests", r.returncode != 0 and "VERIFY REFUSED" in r.stdout + r.stderr, r.stdout + r.stderr)
check("weakened quality flag refused", bash("./mvnw verify -Djacoco.haltOnFailure=false")[0] == "deny")
check("profile switched off needs approval", bash("./mvnw verify -P!quality")[0] == "ask")
check("git config that runs a program refused", bash("git config core.fsmonitor ./x.sh")[0] == "deny" and bash("git -c core.pager=./x.sh log")[0] == "deny")
check("harmless pager still allowed", bash("GIT_PAGER=cat git log -1")[0] == "allow" and bash("git -c core.pager=cat log -1")[0] == "allow")
check("gh pr new is gated like gh pr create", bash("gh pr new --fill")[0] == "deny")
check("gh pr review -a refused", bash("gh pr review 1 -a")[0] == "deny")
check("cd into a guardrail folder refused", bash("cd .agent && echo x > sdlc.yml")[0] == "deny")
check("cd then relative write outside the scope refused", bash("cd src/main/java/com/acme/payments && echo x > App.java")[0] == "deny")
check("cd then relative write inside the scope allowed", bash("cd src/main/java/com/acme/payments/refund && echo x > policy/Tmp.java")[0] == "allow")
check("climbing path to a guardrail file refused", bash("cd src && echo x >> ../AGENTS.md")[0] == "deny")
check("hook cwd in a subfolder: relative guardrail write refused",
      hook("Bash", {"command": "echo x > sdlc.yml"}, fmt="claude")[0] == "allow" and
      json.loads(run("sh", ".agent/bin/sdlc", "hook", "pre-tool-use", "--for", "claude", inp=json.dumps({"tool_name": "Bash", "tool_input": {"command": "echo x > sdlc.yml"}, "cwd": str(PROJ / ".agent")}))[1].splitlines()[0])["hookSpecificOutput"]["permissionDecision"] == "deny")
agent_write(".sdlc/PAY-100/drafts/x.sh", "echo hi\n")
check("running an agent draft script needs approval", bash("sh .sdlc/PAY-100/drafts/x.sh")[0] == "ask")
check("running an uncommitted script needs approval", bash("python3 notes.py")[0] == "ask")
r = subprocess.run(["sh", ".agent/bin/sdlc", "hook", "pre-tool-use", "--for", "claude"], cwd=PROJ, env=dict(ENV, CI="true"), capture_output=True, text=True,
                   input=json.dumps({"tool_name": "Bash", "tool_input": {"command": "python3 notes.py"}, "cwd": str(PROJ)}))
check("the same question with CI=true, where nobody can answer, is refused with its reason",
      r.returncode == 2 and '"permissionDecision":"deny"' in r.stdout and "nobody is there to give it (CI=true)" in r.stderr and "notes.py" in r.stderr, r.stdout + r.stderr)
few = PROJ.parent / "few"  # a computer without the program locale
few.mkdir(exist_ok=True)
for tool in ("sh", "dirname", "java", "git"):
    os.symlink(shutil.which(tool, path=ENV["PATH"]), few / tool)
plain_env = {k: v for k, v in ENV.items() if k != "LANG" and not k.startswith("LC_")}
# this computer lacks xx_XX, as a container or a server lacks the locale of the person who logs in
for what, lang in (("LC_ALL=C", {"LC_ALL": "C"}), ("no setting", {}), ("a locale it lacks", {"LC_ALL": "xx_XX.UTF-8"}), ("a date format it lacks", {"LANG": "C.UTF-8", "LC_TIME": "xx_XX.UTF-8"}),
                   ("no program locale", {"PATH": str(few)})):
    said = []
    for to in (".agent/\u00fc.txt", "target/\u00fc.txt"):
        r = subprocess.run(["sh", ".agent/bin/sdlc", "hook", "pre-tool-use", "--for", "claude"], cwd=PROJ, env={**plain_env, **lang}, capture_output=True, text=True, encoding="utf-8",
                           input=json.dumps({"tool_name": "Bash", "tool_input": {"command": f"echo x > {PROJ}/{to}"}, "cwd": str(PROJ)}))
        said.append((r.returncode, "is a guardrail or state file" in r.stdout, r.stderr if r.returncode == 0 else ""))
    check(f"language setting, {what}: a name with an umlaut is refused in a guardrail folder and allowed in the build output", said == [(2, True, ""), (0, False, "")], str(said))
check("committed build script still runs freely", bash("sh build.sh")[0] == "allow" and bash("java tools/Build.java")[0] == "allow")
check("npx of a package that is not installed needs approval", bash("npx some-random-pkg")[0] == "ask")
os.symlink(PROJ / "src/main/java/com/acme/payments/App.java", PROJ / ".sdlc/PAY-100/drafts/app.java")
check("edit through a link in the drafts to out-of-scope code refused", hook("create_file", {"filePath": str(PROJ / ".sdlc/PAY-100/drafts/app.java")})[0] == "deny")
check("shell write through that link refused", bash("echo x > .sdlc/PAY-100/drafts/app.java")[0] == "deny")
(PROJ / ".sdlc/PAY-100/drafts/app.java").unlink()
agent_write(".sdlc/PAY-100/drafts/out.patch", "--- a/src/main/java/com/acme/payments/App.java\n+++ b/src/main/java/com/acme/payments/App.java\n@@ -1 +1 @@\n-x\n+y\n")
agent_write(".sdlc/PAY-100/drafts/in.patch", "--- /dev/null\n+++ b/src/main/java/com/acme/payments/refund/policy/New.java\n@@ -0,0 +1 @@\n+class New {}\n")
check("patch that touches out-of-scope code refused", bash("git apply .sdlc/PAY-100/drafts/out.patch")[0] == "deny")
check("patch inside the scope allowed", bash("git apply .sdlc/PAY-100/drafts/in.patch")[0] == "allow")
check("archive unpacked into the code needs approval", bash("tar -xf x.tar -C src/main")[0] == "ask")
for f in ("x.sh", "out.patch", "in.patch"):
    (PROJ / ".sdlc/PAY-100/drafts" / f).unlink()

P = "src/main/java/com/acme/payments/refund/policy/"
TP = "src/test/java/com/acme/payments/refund/policy/"
agent_write(TP + "RefundPolicyTest.java", """package com.acme.payments.refund.policy;

public class RefundPolicyTest {
    static void refusesRefundOnDay31() {
        if (RefundPolicy.allowed(31)) throw new AssertionError("day 31 must be refused");
    }

    public static void main(String[] a) {
        refusesRefundOnDay31();
        System.out.println("RefundPolicyTest ok");
    }
}
""")
code, out = sdlc("verify")
check("test first: verify fails before the code exists", code != 0, out[-300:])
agent_write(P + "RefundPolicy.java", """package com.acme.payments.refund.policy;

public final class RefundPolicy {
    private RefundPolicy() {}

    public static boolean allowed(int daysSincePayment) {
        return daysSincePayment <= 30;
    }
}
""")
code, out = sdlc("verify")
check("verify passes with the code", code == 0 and "VERIFY PASSED" in out, out[-500:])
agent_write("docs/test-links/PAY-100.md", "| Scenario | Test |\n| --- | --- |\n| TS-02 | " + TP + "RefundPolicyTest.java#refusesRefundOnDay31 |\n")
code, out = commit("bad message")
check("commit-msg hook refuses a bad subject", code != 0, out)
write(TP + "Skipped.java", "package com.acme.payments.refund.policy;\nclass Skipped {\n    @org.junit.jupiter.api.Disabled void x() {}\n}\n")
code, out = commit("test(PAY-101): skipped")
check("pre-commit refuses a disabled test", code != 0 and "isabled" in out, out)
(PROJ / TP / "Skipped.java").unlink()
fake_key = "AKIA" + "IOSFODNN7EXAMPLQ"  # split so secret scanners do not flag this test file
write(P + "Keys.java", 'package com.acme.payments.refund.policy;\nclass Keys {\n    String k = "%s";\n    String p = "password=Sup3rS3cretValue9";\n}\n' % fake_key)
code, out = commit("feat(PAY-101): keys")
check("pre-commit refuses a secret", code != 0 and "ecret" in out, out)
(PROJ / P / "Keys.java").unlink()
code, out = commit("feat(PAY-101): add refund window policy")
check("good commit passes the hooks", code == 0, out)
code, out = sdlc("check-pr", "--title", "Refund window")
check("check-pr says what is wrong with a title without a key and with scenarios not linked yet", code != 0
      and "FAIL  PR title 'Refund window' names no Jira issue of [PAY]: put the issue key in the title" in out
      and "FAIL  Test scenarios of PAY-100's tasks do not link to an existing test: [TS-01: no row, TS-03: no row]. Fix the links in docs/test-links/PAY-100.md" in out, out)


def review(task, verdict, extra="", commit_sha=None):
    rel = ".sdlc/PAY-100/inbox/review-%s-%s.md" % (task, len(list((PROJ / ".sdlc/PAY-100/inbox").glob("review-*"))) if (PROJ / ".sdlc/PAY-100/inbox").exists() else 0)
    agent_write(rel, "Review of %s\n%s\nVERDICT: %s\nREVIEWED_COMMIT: %s\n" % (task, extra, verdict, (commit_sha or head())[:12]))
    return sdlc("review", "record", task, "--file", rel)


code, out = review(T1, "APPROVE", commit_sha="0000000aaaa")
check("review for another commit refused", code != 0 and "not the current HEAD" in out, out)
code, out = review(T1, "APPROVE", extra="- [BLOCKING] contradiction src/A.java:1")
check("APPROVE with a BLOCKING finding refused", code != 0, out)
code, out = review(T1, "CHANGES_REQUESTED", extra="- [BLOCKING] No boundary test for day 30 at " + TP + "RefundPolicyTest.java:4 - cites TS-02")
check("a BLOCKING finding without repro: is not recorded", code != 0 and "a finding blocks only when it was reproduced" in out, out)
code, out = review(T1, "CHANGES_REQUESTED", extra="- [BLOCKING] No boundary test for day 30 at " + TP + "RefundPolicyTest.java:4 - cites TS-02"
                   + " - repro: java RefundPolicyTest -> passes, day 30 is never tried")
check("review round 1: changes requested, mistake logged", code == 0, out)
agent_write(TP + "RefundPolicyTest.java", (PROJ / TP / "RefundPolicyTest.java").read_text().replace(
    "    public static void main", "    static void allowsRefundOnDay30() {\n        if (!RefundPolicy.allowed(30)) throw new AssertionError(\"day 30 is allowed\");\n    }\n\n    public static void main").replace(
    "        refusesRefundOnDay31();", "        refusesRefundOnDay31();\n        allowsRefundOnDay30();"))
check("verify after the fix", sdlc("verify")[0] == 0)
check("fix commit", commit("test(PAY-101): add day-30 boundary test")[0] == 0)
code, out = review(T1, "APPROVE", extra="Boundary covered.")
check("review round 2: approve", code == 0, out)

code, out = sdlc("task", "start", T2)
check("task T2 starts once T1 is approved", code == 0, out)
A, TA = "src/main/java/com/acme/payments/refund/api/", "src/test/java/com/acme/payments/refund/api/"
agent_write(TA + "RefundControllerTest.java", """package com.acme.payments.refund.api;

public class RefundControllerTest {
    static void refundsPaidOrderInWindow() {
        if (!new RefundController().refund("O1", "A", 3).equals("ACCEPTED")) throw new AssertionError("TS-01");
    }

    static void otherCustomersOrderIsNotFound() {
        if (!new RefundController().refund("O1", "B", 3).equals("NOT_FOUND")) throw new AssertionError("TS-03");
    }

    public static void main(String[] a) {
        refundsPaidOrderInWindow();
        otherCustomersOrderIsNotFound();
        System.out.println("RefundControllerTest ok");
    }
}
""")
agent_write(A + "RefundController.java", """package com.acme.payments.refund.api;

import com.acme.payments.refund.policy.RefundPolicy;

public class RefundController {
    public String refund(String orderId, String customer, int daysSincePayment) {
        if (!"A".equals(customer)) return "NOT_FOUND";
        return RefundPolicy.allowed(daysSincePayment) ? "ACCEPTED" : "REFUND_WINDOW_CLOSED";
    }
}
""")
agent_write("docs/test-links/PAY-100.md", (PROJ / "docs/test-links/PAY-100.md").read_text()
            + "| TS-01 | " + TA + "RefundControllerTest.java#refundsPaidOrderInWindow |\n| TS-03 | " + TA + "RefundControllerTest.java#otherCustomersOrderIsNotFound |\n")
check("verify T2", sdlc("verify")[0] == 0)
check("T2 commit", commit("feat(PAY-102): add refund API")[0] == 0)
code, out = review("PAY-100", "APPROVE", extra="Looks right.")
check("one review of the story is a round of each started or approved task", code == 0 and T1 + " (round 3)" in out and T2 + " (round 1)" in out, out)

d, why = bash('gh pr create --base develop --title "PAY-100: Refunds for paid orders" --body x')
check("PR gate refuses before QA passed", d == "deny" and "QA" in why, why)
agent_write(".sdlc/PAY-100/inbox/qa.md", "QA of PAY-100\nVERDICT: PASS\n- TS-01 PASS - accepted\n- TS-03 PASS - not found\n")
code, out = sdlc("qa", "record", "PAY-100", "--file", ".sdlc/PAY-100/inbox/qa.md")
check("QA recorded", code == 0, out)
code, out = sdlc("trace", "PAY-100")
check("trace: every scenario linked to a real test", code == 0, out)
code, out = sdlc("status")
print("      status:", " | ".join(ln.strip() for ln in out.splitlines() if ln.strip())[:700])
d, why = bash('gh pr create --base develop --title "PAY-100: Refunds for paid orders" --body x')
check("PR gate open after every loop passed", d == "allow", why)

code, out = git("push", "-u", "origin", "feature/PAY-100-refunds")
check("push of the feature branch passes pre-push", code == 0, out)
code, out = run("gh", "pr", "create", "--base", "develop", "--title", "PAY-100: Refunds for paid orders", "--body", "x")
out = hook("run_in_terminal", {"command": 'gh pr create --base develop --title "PAY-100: Refunds for paid orders"'}, event="post-tool-use")
st = state()
check("after gh pr create: story and tasks In Review, PR linked in Jira", all(st["issues"][k]["status"] == "In Review" for k in ("PAY-100", T1, T2))
      and any(link["key"] == "PAY-100" for link in st["links"]), out + json.dumps({k: st["issues"][k]["status"] for k in ("PAY-100", T1, T2)}))
check("after gh pr create: the hook names the open PR and each ticket it moved", "Pull request #1 is open. Jira: " in out
      and all(k + " -> In Review" in out for k in ("PAY-100", T1, T2)) and "linked PR #1" in out, out)
out = hook("run_in_terminal", {"command": 'gh pr create --base develop --title "PAY-100: Refunds for paid orders"'}, event="post-tool-use")
check("gh pr create again: the hook says Jira was already up to date", "Pull request #1 is open. Jira was already up to date." in out and "->" not in out, out)

# ci failures says GREEN only of checks that were reported, have all ended and did not fail, with SonarQube's gate read
for what, ci, code_wanted, said in (("no check at all", {"round": 0}, 2, "RESULT: NOT KNOWN - no check is reported on PR #1"),
                                    ("two checks open", {"round": 2, "open": 2}, 2, "RESULT: NOT KNOWN - 2 of 4 check(s) have not ended"),
                                    ("a failed check and one open", {"round": 1, "open": 1}, 1, "then push. 1 check(s) have not ended yet"),
                                    ("no analysis in SonarQube", {"round": 2, "gate": ""}, 2, "RESULT: NOT KNOWN - no check failed, but"),
                                    ("a login page in front of SonarQube", {"round": 2, "gate": "html"}, 2, "RESULT: NOT KNOWN - no check failed, but"),
                                    ("a failed check, with a login page in front of SonarQube,", {"round": 1, "gate": "html"}, 1, "RESULT: FAILED"),
                                    ("a failed check, with a login page in front of Jenkins' test report,", {"round": 1, "report": "html"}, 1, "(Jenkins test report: ci.jenkins.url"),
                                    ("a SonarQube gate with no result", {"round": 2, "gate": "NONE"}, 2, "RESULT: NOT KNOWN - no check failed, but")):
    admin("/__admin/ci", ci)
    code, out = sdlc("ci", "failures")
    check("ci failures: %s is not green" % what, code == code_wanted and "GREEN" not in out and said in out, out)
code, out = sdlc("ci", "wait")
check("ci wait: a SonarQube gate with no result is not green, and no round", code == 2 and "GREEN" not in out and not (PROJ / ".sdlc/PAY-100/inbox/ci-round-1.md").exists(), out)
admin("/__admin/ci", {"round": 2})
code, out = sdlc("ci", "failures")
check("ci failures: green once every check has passed", code == 0 and "RESULT: GREEN" in out, out)
ENV["FAKE_GH_HEAD"] = "0123456789" * 4
code, out = sdlc("ci", "failures")
code2, out2 = sdlc("ci", "wait")
check("ci failures and ci wait: green checks of another commit than the local HEAD are not green, and no round", code == code2 == 2 and "GREEN" not in out + out2
      and all("the checks are of commit 0123456, not of your local HEAD" in o for o in (out, out2)) and not (PROJ / ".sdlc/PAY-100/inbox/ci-round-1.md").exists(), out + out2)
for sub in ("failures", "wait"):
    code, out = sdlc("ci", sub, "--pr", "1")
    check("ci %s --pr: green checks of another commit than the local HEAD are not green, and that commit is named" % sub, code == 2 and "GREEN" not in out
          and "# CI result for PR #1 at 0123456" in out and "the checks are of commit 0123456, not of your local HEAD" in out, out)
ENV["FAKE_GH_HEAD"] = git("rev-parse", "HEAD")[1].strip() + "," + "0123456789" * 4
admin("/__admin/ci", {"round": 2})
code, out = sdlc("ci", "wait")
check("ci wait: a push during the wait is not green for the commit before it, and no round", code == 2 and "GREEN" not in out and "PR #1 has moved to commit 0123456 during the wait" in out
      and "the checks are of commit 0123456, not of your local HEAD" in out and not (PROJ / ".sdlc/PAY-100/inbox/ci-round-1.md").exists(), out)
del ENV["FAKE_GH_HEAD"]
code, out = sdlc("ci", "failures", "--pr", "9")
check("ci failures --pr: a number without a pull request is told in the words of gh", code == 3 and "Could not resolve to a PullRequest with the number of 9" in out and "RESULT" not in out, out)
ENV["FAKE_GH_LOGGED_OUT"] = "1"
for sub in ("failures", "wait"):
    code, out = sdlc("ci", sub)
    check("ci %s: a gh that is not logged in is named, not a missing pull request" % sub, code == 3 and "gh auth login" in out and "no pull request" not in out and "GREEN" not in out, out)
del ENV["FAKE_GH_LOGGED_OUT"]
git("switch", "-q", "-c", "feature/PAY-100-none")
code, out = sdlc("ci", "failures")
check("ci failures: a branch without a pull request is told so", code == 3 and "no pull request for branch feature/PAY-100-none" in out, out)
git("switch", "-q", "feature/PAY-100-refunds")
git("branch", "-q", "-D", "feature/PAY-100-none")

admin("/__admin/ci", {"round": 1})
code, out = sdlc("ci", "wait", "--pr", "1")
inbox = PROJ / ".sdlc/PAY-100/inbox/ci-round-1.md"
check("CI round 1 red: digest with failing stage and Sonar gate", code == 1 and "First failing stage: **SonarQube**" in out and "new_coverage" in out and inbox.exists(), out)
check("Jenkins token not sent to a look-alike link", "Not reading this log" in out and "evil.example" in out, out)
st = state()
check("Jenkins log read with credentials from the configured host only", any(a[0] == "jenkins" and a[2].startswith("Basic") for a in st["auth_seen"]), json.dumps(st["auth_seen"]))
check("a red CI round that the agent may fix is no comment on Jira", not any("CI " in c["body"] for c in st["comments"]["PAY-100"]))

agent_write(TA + "RefundControllerTest.java", (PROJ / TA / "RefundControllerTest.java").read_text().replace(
    "    public static void main", "    static void refusesAfterWindow() {\n        if (!new RefundController().refund(\"O1\", \"A\", 31).equals(\"REFUND_WINDOW_CLOSED\")) throw new AssertionError(\"TS-02\");\n    }\n\n    public static void main").replace(
    "        otherCustomersOrderIsNotFound();", "        otherCustomersOrderIsNotFound();\n        refusesAfterWindow();"))
check("ci-fixer: verify", sdlc("verify")[0] == 0)
check("ci-fixer: commit", commit("test(PAY-102): cover the closed window in the API")[0] == 0)
d, why = bash("git push")
check("push of an unreviewed fix refused while the PR is open", d == "deny" and "review" in why.lower(), why)
check("fix reviewed", review(T2, "APPROVE", extra="CI fix reviewed: new test covers the closed window.")[0] == 0)
d, why = bash("git push")
check("push allowed after review", d == "allow", why)
code, out = git("push")
check("fix pushed", code == 0, out)
admin("/__admin/ci", {"round": 2})
code, out = sdlc("ci", "wait", "--pr", "1")
check("CI round 2 green", code == 0 and "RESULT: GREEN" in out, out)
check("Jira says that CI is green and what it waits for", sum(c["body"] == "[sdlc-bot] CI is green for pull request #1. Waiting for a person: review and merge it." for c in state()["comments"]["PAY-100"]) == 1)

code, out = sdlc("retro", "PAY-100", "--comment")
st = state()
check("retro lists mistakes found and fixed and comments on Jira", code == 0 and "Mistakes found" in out and any("Retro" in c["body"] for c in st["comments"]["PAY-100"]), out)
admin("/__gh/pr", {"branch": "feature/PAY-100-refunds", "fields": {"state": "MERGED"}}, method="PUT")
code, out = sdlc("sync", "PAY-100")
st = state()
check("after merge: Jira told, tickets left for a human to close", code == 0 and any("merged" in c["body"] for c in st["comments"]["PAY-100"])
      and st["issues"]["PAY-100"]["status"] == "In Review", out)

d, _ = hook("Bash", {"command": "git push --force"}, fmt="claude")
check("Claude Code hook format: force push refused", d == "deny")
d, _ = hook("shell", {"command": ["bash", "-lc", "cat .agent/local.env"]}, fmt="codex")
check("Codex argv command: secret read refused", d == "deny")
gen = json.loads((PROJ / ".claude/settings.json").read_text())
check("Claude settings wire PreToolUse to the guard", "PreToolUse" in json.dumps(gen) and "hook pre-tool-use" in json.dumps(gen))

RULES = (PROJ / ".agent/sdlc.yml").read_text()
write(".agent/sdlc.yml", "this: [is\n  not: valid\n:::\n")
SAID = ".agent/sdlc.yml is not valid: YAML line 1: expected , or ] in a list: this: [is"
for cmd in (("check",), ("status",), ("mandate", "draft", "X-1"), ("config", "check")):
    code, out = sdlc(*cmd)
    check("an sdlc.yml that is not valid: %s names the file and the line, and exits 3" % " ".join(cmd),
          code == 3 and "error: " + SAID + "\n" in out and "java.lang" not in out and "Exception" not in out, out)
code, out = run("sh", ".agent/bin/sdlc", "hook", "pre-tool-use", inp=json.dumps({"tool_name": "run_in_terminal", "tool_input": {"command": "ls"}}))
check("an sdlc.yml that is not valid: the guard refuses with exit 2, and names the file and the line",
      code == 2 and '"permissionDecision":"deny"' in out and "the guard failed (" + SAID + ")" in out and "java.lang" not in out, out)
write(".agent/sdlc.yml", RULES)
check("the valid sdlc.yml put back: status runs again", sdlc("status")[0] == 0)

exec((HERE / "bugroute.py").read_text())

exec((HERE / "smallroute.py").read_text())

exec((HERE / "jiraflow.py").read_text())

exec((HERE / "authorroute.py").read_text())

exec((HERE / "vitest.py").read_text())

exec((HERE / "multi.py").read_text())

exec((HERE / "prreport.py").read_text())

exec((HERE / "prworkflow.py").read_text())

for name, r in zip(("selftest --quick", "selftest", "setup"), OWN_RUNS.result(), strict=True):
    out = r.stdout + r.stderr
    check("a team's own wording of AGENTS.md, the LLD template and the designer passes %s in its repository" % name,
          r.returncode == 0 and "\nSELFTEST PASSED" in "\n" + out, out[-1500:])

passed = sum(1 for _, ok in RESULTS if ok)
print("\n%d/%d checks passed" % (passed, len(RESULTS)))
sys.exit(0 if passed == len(RESULTS) else 1)
