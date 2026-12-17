"""Supplementary diagnostic. Selection uses block 1 and the primary panel exclusively."""
import argparse
import json
import tempfile
from collections import Counter
from pathlib import Path

from assignment import names
from controls import vectors
from corpus import cases
from grade import compact, tests_on_variants
from prepare import TASKS, plan, write
from reference import FAULTS, answer
from reviewer import PACKS


def hits(task, args, expected, wanted):
    def write_applies():
        return task == "leases" or any(args[0])
    return {f for f in wanted if (write_applies() if f == "write" else answer(task, args, f) != expected)}


def select(task, folder):
    sessions = [r for r in plan() if r["block"] == 1 and r["task"] == task]
    assert len(sessions) == 14
    weights = Counter()
    for row in sessions:
        data = json.loads((folder / "results" / (row["run"] + ".json")).read_text())["testing"]
        if data["eligible"]:
            weights.update(k for k, v in data["faults"].items() if v[0] == "pass")
    remaining = {f for f in FAULTS[task] if weights[f]}
    for args, expected in PACKS[task]:
        remaining -= hits(task, args, expected, remaining)
    additions = []
    for _ in range(2):
        if not remaining:
            break
        best = None
        for index, (_, args, expected) in enumerate(cases(task, "java")):
            if expected is None:
                continue
            changed = hits(task, args, expected, remaining)
            gain = sum(weights[f] for f in changed)
            key = (-gain, len(compact(args)), index)
            if gain and (best is None or key < best[0]):
                best = key, changed, args, expected
        if not best:
            break
        key, removed, a, exp = best
        additions.append(dict(index=key[2], gain=-key[0], faults=sorted(removed), args=a, expected=exp))
        remaining -= removed
    return {"surviving": dict(weights), "additions": additions}


def run(folder):
    choices = {task: select(task, folder) for task in TASKS}
    for task, choice in choices.items():
        packs = {"owner": PACKS[task], "selected": PACKS[task] + [(r["args"], r["expected"]) for r in choice["additions"]]}
        choice["assertions"] = {}
        for label, examples in packs.items():
            for lang in ["java", "js"]:
                tests = names(task, lang)[1]
                driver = vectors(task, lang, examples)
                with tempfile.TemporaryDirectory() as work:
                    write(Path(work) / tests, driver)
                    actual = tests_on_variants(Path(work), task, lang, True)
                    assert actual["eligible"], actual["control"]
                    assert {v[0] for v in actual["faults"].values()} <= {"pass", "assertion"}
                    detected = sorted(f for f, v in actual["faults"].items() if v[0] == "assertion")
                    predicted = set().union(*(hits(task, a, y, FAULTS[task]) for a, y in examples))
                    assert set(detected) == predicted
                    assert choice["assertions"].setdefault(label, detected) == detected
                write(folder / "reviewer" / task / label / tests, driver)
        print(task, choice["surviving"], [r["faults"] for r in choice["additions"]], flush=True)
    write(folder / "choices.json", json.dumps(choices, indent=2, sort_keys=True)+"\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", type=Path, default=Path.cwd())
    run(parser.parse_args().data)
