"""Two approved workspaces creating the same breakdown on loopback Jira.

Compare serial, simultaneous, locally tracked, paged and ambiguous children. The barrier makes
both readers see the same initial state. The lock serializes actual fixture writes. These are
constructed interleavings with no assumptions about how often real sites encounter them.
"""
import argparse
import copy
import json
import os
import shutil
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from threading import Barrier
from unittest.mock import patch

from prepare import LANGS, TASKS, write
from retries import Snapshot
from ticket import ITEM, STORY, WORK, Session, server


def client(parent, label, local):
    dest = parent.clean.parent / label
    shutil.copytree(parent.clean, dest)
    if local:
        config = dest / ".agent/sdlc.yml"
        original = config.read_text()
        assert original.count("createSubtasks: true") == 1
        write(config, original.replace("createSubtasks: true", "createSubtasks: false"))
    return Session(parent.repo, dest, parent.mock)


def create(session):
    session.sdlc("tasks", "create", STORY, expect=None)
    state = session.project / WORK / "state.json"
    keys = sorted(json.loads(state.read_text()).get("tasks", {})) if state.exists() else []
    return {"rc": session.rows[-1]["rc"], "keys": keys}


def trial(parent, scenario, real):
    mock = parent.mock
    mock.S = copy.deepcopy(parent.saved)
    issues = mock.S["issues"]
    simultaneous = scenario in ("concurrent", "local")
    first, second = (client(parent, scenario + n, scenario == "local") for n in ("1", "2"))
    original = mock.H.route
    counts = dict(search=0, next_page=0, posts=0)
    barrier = Barrier(2, timeout=20)

    if scenario == "paged":
        for i in range(200):
            issues[f"PAY-{500+i}"] = dict(real, summary=f"Other task {i}")
    if scenario in ("paged", "ambiguous"):
        issues[ITEM] = dict(real, status="To Do")
        mock.S["next_issue"] = 102
    if scenario == "ambiguous":
        issues["PAY-200"] = dict(real, summary="[T1] Archived scope", status="Done")

    def matches():
        return [k for k, v in issues.items() if v.get("parent") == STORY and v["summary"].startswith("[T1]")]

    def route(self, method, path, query, raw):
        if method == "POST" and path == "/rest/api/2/issue":
            counts["posts"] += 1
            return original(self, method, path, query, raw)
        if method == "POST" and path == "/rest/api/3/search/jql":
            request = json.loads(raw)
            if request["jql"] == "parent = " + STORY:
                counts["search"] += 1
                hits = [mock.issue_json(k) for k, v in issues.items() if v.get("parent") == STORY]
                if scenario == "concurrent" and counts["search"] <= 2:
                    # handle_any holds the simulator lock for the entire request.
                    # Let the other reader take its snapshot before either gets a reply.
                    mock.LOCK.release()
                    try:
                        barrier.wait()
                    finally:
                        mock.LOCK.acquire()
                if scenario == "ambiguous" and counts["search"] == 2:
                    hits.reverse()
                if scenario == "paged":
                    assert request["maxResults"] == 200
                    if request.get("nextPageToken") == "second":
                        counts["next_page"] += 1
                        hits = hits[200:]
                    else:
                        return self.send(dict(issues=hits[:200], isLast=False, nextPageToken="second"))
                return self.send(dict(issues=hits, isLast=True))
        return original(self, method, path, query, raw)

    before = len(matches())
    with patch.object(mock.H, "route", route):
        if simultaneous:
            with ThreadPoolExecutor(max_workers=2) as pool:
                a, b = pool.map(create, [first, second])
        else:
            a, b = create(first), create(second)
    assert not barrier.broken
    assert a["rc"] == b["rc"] == 0, (scenario, a, b)
    assert len(matches()) == before + counts["posts"]
    return dict(scenario=scenario, initial=before, final=len(matches()), a=a, b=b, **counts)


def compare(repo, arena, task, lang):
    with tempfile.TemporaryDirectory() as tmp, server(repo, three_state=True) as mock:
        parent = Snapshot(repo, Path(tmp) / "setup", mock)
        parent.prepare(arena, task, lang, three_state=True)
        real = dict(mock.S["issues"][ITEM])
        return [trial(parent, key, real) for key in ("serial", "concurrent", "local", "paged", "ambiguous")]


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, default=Path("clients"))
    parser.add_argument("--task", choices=TASKS)
    parser.add_argument("--language", choices=LANGS)
    opts = parser.parse_args()
    for family in [opts.task] if opts.task else TASKS:
        for language in [opts.language] if opts.language else LANGS:
            dest = opts.output / f"{family}-{language}.json"
            if not dest.exists():
                rows = compare(Path(os.environ["CODEROOT"]), Path(os.environ["ARENA"]), family, language)
                write(dest, json.dumps(rows, indent=2)+"\n")
                print(dest.name, [(r["scenario"], r["posts"], r["final"], r["a"] == r["b"]) for r in rows], flush=True)
