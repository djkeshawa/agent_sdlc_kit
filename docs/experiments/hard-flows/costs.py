"""Check isolated driver times. With --execute run inspected submissions under ./archive."""
import argparse
import csv
import json
import random
import statistics
import time
from pathlib import Path

import controls
import grade
import integrity
from reviewer import PACKS

LABELS = ("submitted", "same", "selected")


def partner(row, runs):
    matches = [uid for uid, prior in runs.items() if prior["block"] == "1" and all(
        row[key] == prior[key] for key in ("language", "task", "route"))]
    assert len(matches) == 1
    return matches[0]


def schedule(runs):
    draws = [(k, label) for k, r in runs.items() if r["block"] == "2" for label in LABELS]
    random.Random(71267).shuffle(draws)
    assert len(draws) == 126
    return draws + draws[::-1]


def driver_id(runs, uid, label):
    return {"submitted": uid, "same": partner(runs[uid], runs), "selected": "reviewer"}[label]


def trial(row, source, label, runs, choices):
    task, lang = row["task"], row["language"]
    driver = grade.FILES[task, lang][1]
    with integrity.submission(row) as project:
        if label == "same":
            with integrity.submission(runs[source]) as first:
                (project / driver).write_bytes((first / driver).read_bytes())
        if label == "selected":
            cases = PACKS[task] + [(x["args"], x["expected"]) for x in choices[task]["additions"]]
            (project / driver).write_text(controls.vectors(task, lang, cases))
        start = time.monotonic_ns()
        result = grade.submitted(project, task, lang)
        elapsed = time.monotonic_ns() - start
    return result.split()[0], elapsed


def execute(runs):
    integrity.faults(integrity.HERE, runs)
    choices = json.loads((integrity.HERE / "choices.json").read_text())
    with (Path.cwd() / "costs.csv").open("x", encoding="utf-8", newline="") as table:
        record = csv.writer(table, lineterminator="\n")
        record.writerow(("position", "program", "driver", "label", "outcome", "ns"))
        for order, (uid, label) in enumerate(schedule(runs), start=1):
            source = driver_id(runs, uid, label)
            outcome, elapsed = trial(runs[uid], source, label, runs, choices)
            record.writerow((order, uid, source, label, outcome, elapsed))
            table.flush()


def report(data, runs):
    timings = integrity.keyed(data, "costs", "position")
    costs = {}
    for position, (uid, label) in enumerate(schedule(runs), start=1):
        item = timings[str(position)]
        assert item["driver"] == driver_id(runs, uid, label)
        assert item["label"] == label and item["program"] == uid
        assert int(item["ns"]) > 0 and item["outcome"] == "pass", item
        costs.setdefault((uid, label), []).append(int(item["ns"]) / 1e6)
    assert len(timings) == 252 and len(costs) == 126 and all(len(v) == 2 for v in costs.values())
    print("Matching program and test executions passed", len(timings))
    for group in ("java", "js", "local", "jira"):
        ids = [k for k, r in runs.items() if r["block"] == "2" and group in (r["language"], r["route"])]
        for labels in [(k,) for k in LABELS] + [LABELS[1:]]:
            value = statistics.median(sum(statistics.mean(costs[uid, key]) for key in labels) for uid in ids)
            print(group, len(ids), "+".join(labels), "median isolated milliseconds", round(value, 2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--execute", action="store_true")
    options = parser.parse_args()
    records = integrity.inputs(integrity.HERE)
    if options.execute:
        execute(records)
    report(Path.cwd() if options.execute else integrity.HERE, records)
