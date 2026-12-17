"""Six deliberately incomplete fixes. These are experiments on copies, distinct from agent scores.

Use the first delivery in each cell. Inject a single contract error in the production program.
Run just the assigned ticket example, then add a contract witness in the regression driver
or in the independent review. Never replace a real submission, review or approval.
"""
import json
import os
import tempfile
from pathlib import Path
from unittest.mock import patch

import gates
import grade
import local
from assignment import names
from controls import vectors
from prepare import plan, sha, write
from reference import answer
from reviewer import PACKS, reviewer

# The one-scenario regression is meaningful. It fails on the public starter in all six cells.
BASIC = {
    "leases": ([[1], ["0 H a 2 0 1", "2 C a"]], ["HELD|0", "EXPIRED|1"]),
    "dispatch": ([[[1, 2], [1, -1]]], [1, 0]),
    "frames": ([[list(b"@1:x@0:,")]], ["TRAILER", "OK:"]),
}
TARGET = {
    "leases": ([[1], ["0 H a 1 0 1", "0 C A"]], ["HELD|0", "MISSING|0"]),
    "dispatch": ([[[4294967296, 1]]], [1]),
    "frames": ([[list(b"@3:e\xcc\x81,")]], ["OK:e\u0301"]),
}
# Source-specific changes applied to d01..d06. The retained wrong versions are in-memory only.
FAULT = {
    "d01": ("replay(int[] stock, String[] events) {", """replay(int[] stock, String[] events) {
        events = events.clone();
        for (int i = 0; i < events.length; i++) {
            String[] parts = events[i].split(" ");
            if (parts.length > 2) parts[2] = parts[2].toLowerCase(java.util.Locale.ROOT);
            events[i] = String.join(" ", parts);
        }"""),
    "d02": ("return result.toArray(String[]::new);",
            "return result.stream().map(s -> java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)).toArray(String[]::new);"),
    "d03": ("validate(costs);", """validate(costs);
        costs = java.util.Arrays.stream(costs).map(row -> java.util.Arrays.stream(row)
            .map(value -> value < 0 ? value : value & 0xffffffffL).toArray()).toArray(long[][]::new);"""),
    "d04": ("return results;", "return results.map(s => s.normalize('NFC'));"),
    "d05": ("const workers = validate(costs);", """const workers = validate(costs);
  costs = costs.map(row => row.map(c => c < 0 ? c : c >>> 0));"""),
    "d06": ("function replay(stock, events) {", """function replay(stock, events) {
  events = events.map(line => {
    const parts = line.split(' ');
    if (parts.length > 2) parts[2] = parts[2].toLowerCase();
    return parts.join(' ');
  });"""),
}


def targeted(task, lang):
    return reviewer(task, lang)[0], vectors(task, lang, PACKS[task] + [TARGET[task]], "OwnerTest")


def run(base, repo, arena, row):
    uid, task, lang = (row[k] for k in ("run", "task", "language"))
    impl, tests, _ = names(task, lang)
    for args, expected in (BASIC[task], TARGET[task]):
        assert answer(task, args) == expected
    text = (base / "archive" / uid / impl).read_text()
    original, replacement = FAULT[uid]
    assert text.count(original) == 1
    altered = text.replace(original, replacement)
    variants = [("control", text, True, targeted), ("single", altered, False, reviewer),
                ("owner", altered, False, targeted), ("driver", altered, True, reviewer)]
    data = {}
    with tempfile.TemporaryDirectory() as tmp:
        src = Path(tmp)
        for key, code, strong, pack in variants:
            write(src / impl, code)
            samples = [BASIC[task]] + ([TARGET[task]] if strong else [])
            write(src / tests, vectors(task, lang, samples))
            result = grade.submitted(src, task, lang)
            assert result == "pass" if key != "driver" else "AssertionError" in result, (uid, key, result)
            with patch.object(local, "reviewer", pack), tempfile.TemporaryDirectory() as tmp2:
                pilot = local.replay(src, task, lang, arena / "pilot/kit/sdlc-pilot.jar", Path(tmp2))
            if key == "owner":
                team = data["single"]["team"]  # same program and regression, no change to the team command
            else:
                team = gates.replay(repo, arena / "staged" / (task + "-" + lang), src, task, lang, stress=True)
            assert pilot["files"] == team["files"] == {k: sha((src / k).read_bytes()) for k in (impl, tests)}
            assert team["before"] == "assertion"
            data[key] = dict(pilot=pilot, team=team, regression=result == "pass")
            print(uid, key, [(k, v["rc"]) for k, v in pilot["runs"].items()], team.get("ready", "stopped"), flush=True)
    return data


if __name__ == "__main__":
    root = Path.cwd()
    for session in plan()[:6]:
        output = root / "weak" / (session["run"] + ".json")
        if not output.exists():
            records = run(root, Path(os.environ["CODEROOT"]), Path(os.environ["ARENA"]), session)
            write(output, json.dumps(records, indent=2)+"\n")
