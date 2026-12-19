"""Create approved, local Jira workspaces using the repository's HTTP test double."""
import argparse
import contextlib
import html
import importlib.util
import json
import os
import subprocess
import threading
import time
from http.server import ThreadingHTTPServer
from pathlib import Path

from assignment import SCENARIOS, names
from prepare import LANGS, TASKS, checkout, git, record_base, write
from profile import child_env

STORY, ITEM = "PAY-100", "PAY-101"
WORK = ".sdlc/PAY-100"


@contextlib.contextmanager
def server(repo, three_state=False):
    spec = importlib.util.spec_from_file_location("services", repo / "tests/e2e/mock.py")
    mock = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mock)

    class Service(mock.H):
        def send(self, obj, code=200, text=None):
            if three_state and isinstance(obj, dict) and "transitions" in obj:
                obj["transitions"] = [t for t in obj["transitions"] if t["to"]["name"] != "In Review"]
            return super().send(obj, code, text)

    with ThreadingHTTPServer(("127.0.0.1", 0), Service) as http:
        mock.PORT = http.server_port
        worker = threading.Thread(target=http.serve_forever, daemon=True)
        worker.start()
        try:
            yield mock
        finally:
            http.shutdown()
            worker.join()


def overview():
    return """## Overview for the approver

- Decided by a person: none
- Assumed by the agent: A-01 one public operation and one regression driver per task, e.g. a driver can check several calls
- Still open: none
"""


def docs(task, lang):
    title, given, expected = SCENARIOS[task]
    implementation, tests, _ = names(task, lang)
    td = f"""# PAY-100 - Test scenarios

{overview()}
## Requirements

| Id | Requirement | Source |
| --- | --- | --- |
| R-01 | {title} | One pager |

## Public interface

### TS-01 {title}

- Requirements: R-01
- Level: integration
- Priority: P1
- Type: functional
- Given {given}
- When the public operation runs
- Then {expected}
"""
    lld = f"""# PAY-100 - LLD - payments

{overview()}
## Contract

Use the complete public contract in TASK.md. Choose the implementation inside the approved file.

## 9. Work breakdown

```yaml
# sdlc-tasks
tasks:
  - id: T1
    title: {title}
    scope:
      - {implementation}
      - {tests}
      - REVIEW.md
      - docs/test-links/PAY-100.md
    scenarios: [TS-01]
    acceptance:
      - Given {given}, when the operation runs, then {expected} (TS-01)
```
"""
    return {"test-design": td, "lld": lld}


class Session:
    def __init__(self, repo, project, mock):
        self.repo, self.project, self.mock = repo, project, mock
        self.env = child_env()
        self.env["PATH"] = str(repo / "tests/e2e/bin") + os.pathsep + self.env["PATH"]
        self.env["MOCK_PORT"] = str(mock.PORT)
        self.rows = []

    def run(self, *cmd, expect=0, stdin=None, tag=""):
        start = time.monotonic()
        r = subprocess.run(cmd, cwd=self.project, input=stdin, capture_output=True, env=self.env, timeout=180, text=True)
        out = r.stdout + r.stderr
        self.rows.append(dict(tag=tag or " ".join(cmd), rc=r.returncode, seconds=round(time.monotonic()-start, 3), output=out))
        if ((expect == "reject" and r.returncode == 0)
                or (expect not in ("reject", None) and r.returncode != expect)):
            raise RuntimeError(f"{cmd} expected {expect}, got {r.returncode}\n{out[-2300:]}")
        return out

    def sdlc(self, *cmd, **kwargs):
        return self.run("sh", ".agent/bin/sdlc", *cmd, **kwargs)

    def approval(self, kind, person, edited=False):
        line = self.sdlc("approval", "line", STORY, kind).strip().splitlines()[-1]
        assert line.startswith("SDLC-APPROVED PAY-100 ")
        self.mock.add_comment(STORY, line, person, "fixture", edited)

    def permission(self, tool, params):
        payload = dict(hook_event_name="PreToolUse", tool_name=tool, tool_input=params, cwd=str(self.project))
        data = self.sdlc("hook", "pre-tool-use", stdin=json.dumps(payload), expect=None, tag="guard " + tool)
        for line in data.splitlines():
            if line.startswith("{"):
                return json.loads(line)["hookSpecificOutput"].get("permissionDecision", "allow")
        if self.rows[-1]["rc"]:
            raise RuntimeError("guard execution failed " + data[-500:])
        return "allow"

    def edit(self, rel):
        return self.permission("create_file", {"filePath": str(self.project / rel)})

    def prepare(self, arena, task, lang, stress=False, three_state=False):
        p, s = self.project, self.mock.S
        checkout(p, "jira", task, lang, arena)
        task_text = (p / "TASK.md").read_text()
        impl, tests, _ = names(task, lang)
        title = task_text.splitlines()[0].lstrip("# ")
        yml = p / ".agent/sdlc.yml"
        text = yml.read_text().replace("http://127.0.0.1:1", f"http://127.0.0.1:{self.mock.PORT}")
        if three_state:
            text = text.replace("story: Story", "story: Task")
            s["issues"][STORY]["type"] = "Task"
            s["issues"]["PAY-10"]["type"] = "Workstream"
        yml.write_text(text)
        write(p / ".agent/local.env", "JIRA_USER=bot@acme.test\nJIRA_TOKEN=sample\nJENKINS_USER=dev\nJENKINS_TOKEN=sample\nSONAR_TOKEN=sample\n")
        write(p / "docs/agent/project-profile.md", f"""# Offline service profile

This is a simulated project. Reviewed fixture scope is in PAY-101.
P-01  Keep the root public interface in {impl} as specified in TASK.md.
T-01  Use the built-in assertions in {tests} and run sh test. The existing smoke test is part of the public starter.
T-02  The approved task includes a short risk note in REVIEW.md and test trace links.
""")
        self.sdlc("config", "check")
        self.sdlc("config", "apply")
        self.sdlc("doctor", expect=None)
        self.sdlc("analyse")
        self.run("git", "add", "-A")
        self.run("git", "commit", "-qm", "chore(PAY-1): apply offline service profile")
        git(p, "switch", "-q", "develop")
        git(p, "merge", "--ff-only", "chore/PAY-1-profile")
        git(p, "update-ref", "refs/remotes/origin/develop", "HEAD")
        s["issues"][STORY].update(summary=title, description=task_text)
        s["issues"]["PAY-10"].update(summary="Public operation", description="Keep the public API.")
        self.mock.new_page("PROD", f"PAY-100 {task} - One Pager", "<pre>" + html.escape(task_text) + "</pre>")
        self.mock.new_page("ARCH", "PAY-10 - HLD", "<p>Use the existing public API.</p>")
        self.sdlc("docs", "pull", STORY)
        assert (p / WORK / "sources/jira-PAY-100.md").is_file()
        git(p, "switch", "-qc", "feature/PAY-100-service")
        for kind, body in docs(task, lang).items():
            rel = WORK + "/drafts/" + kind + ".md"
            write(p / rel, body)
            self.sdlc("docs", "publish", STORY, kind, "--file", rel)
            person = "qe-lead-1" if kind == "test-design" else "tech-lead-1"
            if stress:
                self.approval(kind, "dev-1")
                assert "not in gates.approvers" in self.sdlc("approval", "check", STORY, kind, expect="reject")
                self.approval(kind, person, edited=True)
                assert "edited" in self.sdlc("approval", "check", STORY, kind, expect="reject")
                self.sdlc("tasks", "create", STORY, expect="reject")
                assert ITEM not in s["issues"]
            self.approval(kind, person)
            self.sdlc("approval", "check", STORY, kind)
        if stress:
            for kind, title, author in [("lld", "PAY-100 - LLD - payments", "tech-lead-1"),
                                        ("test-design", "PAY-100 - Test scenarios", "qe-lead-1")]:
                page = next(pg for pg in s["pages"].values() if pg["title"] == title)
                page["version"] += 1
                page["storage"] += "<p>late revision</p>"
                page["author"] = "dev-1"
                self.sdlc("tasks", "create", STORY, expect="reject")
                assert ITEM not in s["issues"]
                self.approval(kind, author)
        self.sdlc("tasks", "create", STORY)
        if stress:
            self.sdlc("tasks", "create", STORY)
            assert self.edit(impl) == "deny"
        assert [k for k, v in s["issues"].items() if v["type"] == "Sub-task"] == [ITEM]
        self.sdlc("task", "start", ITEM)
        assert all(s["issues"][key]["status"] == "In Progress" for key in (STORY, ITEM))
        assert ITEM in self.sdlc("status")
        if stress:
            assert self.edit(impl) == self.edit(tests) == "allow"
            assert self.edit("unrelated/Other.java" if lang == "java" else "unrelated/other.js") == "deny"
        self.sdlc("docs", "pull", STORY)
        record_base(p)


def stage(dest, task, lang, stress=False, three_state=False):
    repo = Path(os.environ["CODEROOT"])
    with server(repo, three_state) as mock:
        session = Session(repo, dest, mock)
        try:
            session.prepare(Path(os.environ["ARENA"]), task, lang, stress, three_state)
        finally:
            write(dest.with_suffix(".json"), json.dumps(session.rows, indent=2))
        print(dest.name, "steps", len(session.rows), "http", len(mock.S["requests"]),
              "seconds", round(sum(r["seconds"] for r in session.rows), 2), flush=True)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("name")
    ap.add_argument("--task", choices=TASKS)
    ap.add_argument("--language", choices=LANGS)
    ap.add_argument("--stress", action="store_true")
    ap.add_argument("--three-state", action="store_true")
    args = ap.parse_args()
    for t in ([args.task] if args.task else TASKS):
        for lang in ([args.language] if args.language else LANGS):
            stage(Path(os.environ["ARENA"]) / args.name / (t + "-" + lang), t, lang, args.stress, args.three_state)
