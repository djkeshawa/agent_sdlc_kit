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
