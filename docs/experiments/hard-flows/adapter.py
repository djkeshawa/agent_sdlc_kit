"""Separate sensitivity analysis for the Dispatch JS reference bridge.

JSON serialization converts new Number(1) to a primitive 1. The contract rejects boxed numbers.
Preserve non-array and non-number cases as invalid inputs before serialization. Keep the frozen
measurements, including ineligible controls, unchanged. Regrade *every* matching suite.
"""
import json
import tempfile
from pathlib import Path
from unittest.mock import patch

import deeper
import grade
from assignment import names
from prepare import plan, sha, write

BRIDGE = """  args = [Array.isArray(a) ? Array.from(a, row =>
    Array.isArray(row) ? Array.from(row, x => typeof x === 'number' ? x : null) : null
  ) : null];"""
PROBE = """
const assert = require('node:assert/strict');
const { assign } = require('./dispatch.cjs');
assert.deepEqual(assign([[1]]), [0]);
for (const invalid of [new Number(1), 1n, Symbol(), undefined, false, NaN, Infinity, { toJSON: () => 1 }])
  assert.throws(() => assign([[invalid]]), RangeError);
for (const invalid of [null, new Int8Array([1]), { toJSON: () => [1] }, '01'])
  assert.throws(() => assign([invalid]), RangeError);
"""


def adapted(name, task, original=grade.expand):
    assert name == "reference.cjs" and task == "dispatch"
    marker = "  const a = args[0];"
    old = original(name, task)
    assert old.count(marker) == 1
    return old.replace(marker, marker + "\n" + BRIDGE)


def original_panel(folder):
    return grade.tests_on_variants(folder, "dispatch", "js", True)


def check():
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        write(folder / names("dispatch", "js")[1], PROBE)
        original = original_panel(folder)
        assert original["control"][:2] == ("assertion", 2)
        with patch.object(grade, "expand", adapted):
            improved = original_panel(folder)
            assert improved["eligible"] and improved["faults"]["invalid"][0] == "assertion"
        print("Boxed value replicated and correct rejection verified.", flush=True)


def run(base):
    check()
    for session in plan():
        if (session["task"], session["language"]) != ("dispatch", "js"):
            continue
        uid = session["run"]
        path = base / "archive" / uid
        out = base / "adapter" / (uid + ".json")
        if not (base / "additional" / out.name).is_file() or out.exists():
            continue
        test = names("dispatch", "js")[1]
        raw = json.loads((base / "results" / out.name).read_text())
        assert sha((path / test).read_bytes()) == raw["files"][test] and raw["suite"] == "pass"
        with patch.object(grade, "expand", adapted):
            primary = original_panel(path)
            extra = deeper.trial("dispatch", "js", (path / test).read_text())
        assert primary["eligible"] and extra["control"][0] == "pass"
        result = {"primary": primary, "additional": extra}
        write(out, json.dumps(result, indent=2)+"\n")
        print(uid, raw["testing"]["eligible"], primary["score"], extra["control"][:2], flush=True)


if __name__ == "__main__":
    run(Path.cwd())
