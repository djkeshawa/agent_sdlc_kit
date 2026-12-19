"""Inject controlled Jira responses into the kit's loopback test fixture, never the site.

Jira enhanced search may lag a recent update. This measures consequences of *one* omitted
search result. It says nothing about prevalence or timing on the real service.
"""
import argparse
import copy
import json
import os
import shutil
import tempfile
from pathlib import Path
from unittest.mock import patch

from prepare import LANGS, TASKS, write
from ticket import STORY, WORK, Session, server


class Snapshot(Session):
    def sdlc(self, *cmd, **kwargs):
        if cmd == ("tasks", "create", STORY):
            self.clean = self.project.parent / "approved"
            shutil.copytree(self.project, self.clean)
            self.saved = copy.deepcopy(self.mock.S)
        return super().sdlc(*cmd, **kwargs)


def inject(mock, scenario, state):
    original_route = mock.H.route
    original_send = mock.H.send

    def route(self, method, path, query, raw):
        if method == "POST" and path == "/rest/api/2/issue":
            fields = json.loads(raw)["fields"]
            state["fields"] = sorted(fields)
            state["requests"] += 1
            if scenario == "reject" and state["round"] == 1 and "reporter" not in fields:
                return self.send({"errors": {"reporter": "Reporter is required."}}, 400)
        if (method == "POST" and path == "/rest/api/3/search/jql" and state["round"] == 2 and
                scenario in ("delayed", "both") and json.loads(raw)["jql"] == "parent = " + STORY and not state["omitted"]):
            state["omitted"] = True
            return self.send({"issues": []})
        return original_route(self, method, path, query, raw)

    def send(self, body, code=200, text=None):
        if (code == 201 and self.path == "/rest/api/2/issue" and state["round"] == 1
                and scenario in ("lost", "both") and not state["failed"]):
            state["failed"] = True
            # The simulator has committed the create, but the caller sees a failed gateway response.
            return original_send(self, {"errorMessages": ["Gateway response unavailable"]}, 503)
        return original_send(self, body, code, text)

    return patch.object(mock.H, "route", route), patch.object(mock.H, "send", send)


def trial(parent, uid, scenario):
    mock = parent.mock
    mock.S = copy.deepcopy(parent.saved)
    dest = parent.clean.parent / scenario
    shutil.copytree(parent.clean, dest)
    s = Session(parent.repo, dest, mock)
    state = {"round": 0, "requests": 0, "omitted": False, "failed": False}
    records = []
    route, send = inject(mock, scenario, state)
    with route, send:
        for i in (1, 2, 3):
            state["round"] = i
            out = s.sdlc("tasks", "create", STORY, expect=None)
            real = sorted(k for k, issue in mock.S["issues"].items() if issue.get("parent") == STORY)
            local = dest / WORK / "state.json"
            known = sorted(json.loads(local.read_text()).get("tasks", {})) if local.exists() else []
            records.append(dict(rc=s.rows[-1]["rc"], created=real, tracked=known, output=out[:800]))
    assert state["omitted"] == (scenario in ("delayed", "both"))
    assert state["failed"] == (scenario in ("lost", "both"))
    assert all(row["rc"] == 0 for row in records[1:])
    assert records[0]["rc"] == 0 or scenario in ("lost", "both", "reject")
    return dict(id=uid, scenario=scenario, rounds=records, **state)


def compare(repo, arena, task, lang):
    uid = task + "-" + lang
    with tempfile.TemporaryDirectory() as folder, server(repo, three_state=True) as mock:
        initial = Snapshot(repo, Path(folder) / "setup", mock)
        initial.prepare(arena, task, lang, three_state=True)
        return [trial(initial, uid, scenario) for scenario in ("normal", "reject", "lost", "delayed", "both")]


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--output", type=Path, default=Path("retries"))
    opts = ap.parse_args()
    for family in TASKS:
        for language in LANGS:
            path = opts.output / (family + "-" + language + ".json")
            if not path.exists():
                cases = compare(Path(os.environ["CODEROOT"]), Path(os.environ["ARENA"]), family, language)
                write(path, json.dumps(cases, indent=2)+"\n")
                print(path.name, [(c["scenario"], c["rounds"][0]["rc"], len(c["rounds"][-1]["created"])) for c in cases], flush=True)
