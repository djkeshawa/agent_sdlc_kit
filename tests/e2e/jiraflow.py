"""What a team lead sees in Jira while a story with one task goes from start to merge, and what the kit leaves alone there.

Run by flow.py in its namespace, after the small story's route, in a copy of its project so that the story's state stays as it was."""
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    # flow.py runs this file inside its own namespace (exec), so these names are flow.py's.
    from flow import PORT, PROJ, WORK, admin, check, json, run, shutil, state, urllib  # noqa: F401

LEAD = WORK / "teamlead"
shutil.rmtree(LEAD, ignore_errors=True)
shutil.copytree(PROJ, LEAD, symlinks=True)
(LEAD / ".sdlc/current.json").unlink(missing_ok=True)


def lead_sdlc(*args, inp=None):
    return run("sh", ".agent/bin/sdlc", *args, cwd=LEAD, inp=inp)


def lead_issue(summary, kind, parent=None):
    fields = {"summary": summary, "issuetype": {"name": kind}}
    if parent:
        fields["parent"] = {"key": parent}
    r = urllib.request.Request("http://127.0.0.1:%s/rest/api/2/issue" % PORT, method="POST", headers={"Content-Type": "application/json"}, data=json.dumps({"fields": fields}).encode())
    return json.loads(urllib.request.urlopen(r).read())["key"]


def lead_stop():
    """The hook at the end of an agent's turn, as Claude Code starts it."""
    (LEAD / ".sdlc/sync-stamp.json").unlink(missing_ok=True)
    return lead_sdlc("hook", "stop", "--for", "claude", inp="{}")[1]


def lead_status(key):
    return state()["issues"][key]["status"]


def lead_said(key, words=""):
    return [c["body"] for c in state()["comments"].get(key, []) if words in c["body"]]


STORY = lead_issue("Refunds by voucher", "Story")
PART = lead_issue("[T1] Voucher", "Sub-task", STORY)
run("git", "switch", "-q", "-c", "feature/%s-voucher" % STORY, "origin/develop", cwd=LEAD)
LEAD_STATE = LEAD / ".sdlc" / STORY / "state.json"
LEAD_STATE.parent.mkdir(parents=True, exist_ok=True)
LEAD_STATE.write_text(json.dumps({"story": STORY, "tasks": {PART: {"id": "T1", "title": "Voucher", "status": "new", "scope": ["src/main/java/com/acme/payments/voucher/**"],
                                                                "acceptance": ["Given x, then y"], "reviews": []}}, "qa": [], "ci": []}))

admin("/__admin/offered", {"statuses": ["To Do", "Doing", "Done"]})
code, out = lead_sdlc("task", "start", PART)
NO_WAY = " was not moved: Jira offers no move from 'To Do' to 'In Progress'. It offers: To Do, Doing, Done."
check("jira: task start says that In Progress cannot be reached, with the issue and the possible statuses", code == 0 and PART + NO_WAY in out and STORY + NO_WAY in out, out)
code, out = lead_sdlc("sync", STORY)
check("jira: sync does not say up to date while a status cannot be reached", "up to date" not in out and PART in out and "wanted: In Progress, possible: To Do, Doing, Done" in out, out)
admin("/__admin/offered", {"statuses": ["To Do", "In Progress", "In Review", "Done"]})
code, out = lead_sdlc("sync", STORY)
check("jira: the ordinary way moves the task and the story", "Jira: %s -> In Progress, %s -> In Progress." % (PART, STORY) in out, out)

admin("/__admin/status", {"key": STORY, "status": "Blocked"})
admin("/__admin/status", {"key": PART, "status": "Cancelled"})
out, again = lead_stop(), lead_stop()
check("jira: the end of a turn leaves Blocked and Cancelled as a person set them, and tells it once", (lead_status(STORY), lead_status(PART)) == ("Blocked", "Cancelled")
      and "systemMessage" in out and "%s is 'Blocked' in Jira, set by Ann Lee." % STORY in out and "%s is 'Cancelled' in Jira" % PART in out and "Blocked" not in again, out + again)
second = WORK / "teamlead-second"
shutil.rmtree(second, ignore_errors=True)
shutil.copytree(LEAD, second, symlinks=True)
SAVED = json.loads(LEAD_STATE.read_text())
SAVED.pop("left", None)
(second / ".sdlc" / STORY / "state.json").write_text(json.dumps(SAVED))
code, out = run("sh", ".agent/bin/sdlc", "sync", STORY, cwd=second)
check("jira: a second copy of the repository leaves them too, though it never saw them before", (lead_status(STORY), lead_status(PART)) == ("Blocked", "Cancelled")
      and "set by Ann Lee" in out and "up to date" not in out, out)
code, out = lead_sdlc("jira", "transition", STORY, "In Progress")
check("jira: jira transition leaves it as well", code == 3 and lead_status(STORY) == "Blocked" and "To let the work go on, move %s to In Progress in Jira." % STORY in out, out)
for k in (STORY, PART):
    admin("/__admin/status", {"key": k, "status": "In Progress"})
code, out = lead_sdlc("sync", STORY)
check("jira: once the person let it go on, sync is up to date", "Jira is up to date for %s." % STORY in out, out)

# A stop: two CI rounds have failed, and the third is the last that the agent may try.
LEAD_BRANCH = "feature/%s-voucher" % STORY
admin("/__gh/pr", {"branch": LEAD_BRANCH, "title": "feat(%s): voucher" % STORY, "head": ""})
admin("/__gh/pr", {"branch": LEAD_BRANCH, "fields": {"number": 7, "url": "https://github.test/acme/payments/pull/7"}}, method="PUT")
code, out = lead_sdlc("sync", STORY)
check("jira: an open pull request moves the issues to In Review and is told once", (lead_status(STORY), lead_status(PART)) == ("In Review", "In Review")
      and lead_said(STORY) == ["[sdlc-bot] Pull request opened: https://github.test/acme/payments/pull/7\nA person reviews and merges it."], out + str(lead_said(STORY)))
SAVED = json.loads(LEAD_STATE.read_text())
SAVED["ci"] = [{"round": n, "commit": "c%d" % n, "result": "failed", "pr": "7", "at": "2026-01-0%dT09:00:00Z" % n} for n in (1, 2)]
LEAD_STATE.write_text(json.dumps(SAVED))
admin("/__admin/ci", {"round": 1})
code, out = lead_sdlc("ci", "wait")
stop = lead_said(STORY, "Waiting for a person since")
check("jira: after the last failed CI round one comment says what is waited for, and none says that the agent is fixing it", code == 1 and "STOP: the CI fix loop" in out and len(stop) == 1
      and "CI failed 3 time(s) for pull request #7, and the agent may not try again." in stop[0] and "Needed: a developer looks at the failed checks" in stop[0] and not lead_said(STORY, "fixing it"), out + str(lead_said(STORY)))
before = len(lead_said(STORY))
lead_sdlc("sync", STORY)
lead_stop()
check("jira: a later sync and the end of a turn do not repeat it", len(lead_said(STORY)) == before, str(lead_said(STORY)))
admin("/__admin/ci", {"round": 2})
code, out = lead_sdlc("ci", "wait")
check("jira: a green CI after it says that the work goes on, and that the pull request waits for a person", code == 0 and len(lead_said(STORY, "Work goes on. The wait for a person since")) == 1
      and len(lead_said(STORY, "CI is green for pull request #7. Waiting for a person: review and merge it.")) == 1, out + str(lead_said(STORY)))
before = len(lead_said(STORY))
code, out = lead_sdlc("sync", STORY)
check("jira: a sync with nothing new writes nothing", "Jira is up to date for %s." % STORY in out and len(lead_said(STORY)) == before, out)

# A Jira that is busy, and one whose answers get lost on the way.
admin("/__admin/faults", {"faults": [{"call": "GET /rest/api/2/issue/%s$" % STORY, "status": 429, "times": 1, "headers": {"Retry-After": "1"}}]})
code, out = lead_sdlc("sync", STORY)
check("jira: sync waits for a busy Jira as long as it asks, says so and goes on", code == 0 and "[sdlc] Jira is busy (429). Waiting 1 s, then trying again." in out and "Jira is up to date" in out, out)
admin("/__admin/faults", {"faults": [{"call": "GET /rest/api/2/issue/%s$" % STORY, "status": 429, "times": 9, "headers": {"Retry-After": "3600"}}]})
code, out = lead_sdlc("sync", STORY)
check("jira: sync does not wait an hour, and says what to do", code == 4 and "Jira is busy (429) and asks to wait 3600 s" in out and "Run the same command again later." in out, out)
note = LEAD / ".sdlc" / STORY / "inbox/note.md"
note.parent.mkdir(parents=True, exist_ok=True)
note.write_text("The voucher text is agreed: see [the page|https://wiki.test/x].\n")
admin("/__admin/faults", {"faults": [{"call": "POST .*/comment$", "status": 504, "times": 1, "done": True}]})
code, out = lead_sdlc("jira", "comment", STORY, "--file", ".sdlc/%s/inbox/note.md" % STORY)
check("jira: a comment that Jira has but whose answer was lost is there once", code == 0 and len(lead_said(STORY, "voucher text is agreed")) == 1, out)
note.write_text("The voucher tax is agreed.\n")
admin("/__admin/faults", {"faults": [{"call": "POST .*/comment$", "status": 504, "times": 1}]})
code, out = lead_sdlc("jira", "comment", STORY, "--file", ".sdlc/%s/inbox/note.md" % STORY)
check("jira: a comment that never got there is sent once more", code == 0 and len(lead_said(STORY, "voucher tax is agreed")) == 1 and "it is not there. Sending it once more." in out, out)
admin("/__admin/faults", {"faults": []})

# The merge, seen from develop, where nobody has the story's branch checked out.
run("git", "switch", "-q", "develop", cwd=LEAD)
admin("/__gh/pr", {"branch": LEAD_BRANCH, "fields": {"state": "MERGED"}}, method="PUT")
admin("/__admin/status", {"key": PART, "status": "Done"})
code, out = lead_sdlc("sync", STORY)
MERGED = "[sdlc-bot] Pull request merged: https://github.test/acme/payments/pull/7. Please move the tickets to Done."
check("jira: the merge is found from develop by the pull request's number, told once, and a manual Done stays", code == 0 and lead_said(STORY, "merged") == [MERGED] and "is merged" in out
      and (lead_status(STORY), lead_status(PART)) == ("In Review", "Done"), out)
before = json.dumps([state()["comments"][STORY], state()["issues"][STORY], state()["history"], state()["links"]])
code, out = lead_sdlc("sync", STORY)
check("jira: a second sync after the merge changes nothing", before == json.dumps([state()["comments"][STORY], state()["issues"][STORY], state()["history"], state()["links"]])
      and "Jira is up to date for %s." % STORY in out, out)
