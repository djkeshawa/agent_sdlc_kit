"""Cross-run trusted first-block tests against second-block programs with the same API.

By default, summarize recorded results only. --execute runs inspected submissions
from ./archive and emits CSV on standard output. Use a disposable environment.
"""
import argparse
import csv
import sys
from collections import Counter, defaultdict

import grade
import integrity
from prepare import LANGS, TASKS


def pairs(runs):
    for target, delivery in runs.items():
        if delivery["block"] != "2":
            continue
        for donor, suite in runs.items():
            if suite["block"] == "1" and (suite["task"], suite["language"]) == (delivery["task"], delivery["language"]):
                yield target, donor


def check(delivery, suite):
    task, lang = delivery["task"], delivery["language"]
    driver = grade.FILES[task, lang][1]
    with integrity.submission(delivery) as project, integrity.submission(suite) as donor:
        (project / driver).write_bytes((donor / driver).read_bytes())
        result = grade.submitted(project, task, lang)
    if result == "pass" or result.startswith("compile ") or result.startswith("timeout "):
        return result.split()[0]
    return "driver" if result.startswith(driver + " exit ") else "smoke"


def execute(runs):
    out = csv.writer(sys.stdout, lineterminator="\n")
    out.writerow(["program", "driver", "outcome"])
    for target, donor in pairs(runs):
        out.writerow([target, donor, check(runs[target], runs[donor])])
        sys.stdout.flush()


def gains(target, panel, runs, records, donors, selected):
    base = records[target, panel]
    assert base["eligible"] == "1"
    missed = set(base["survived"].split())
    same, pool = set(), set()
    for donor in donors:
        peer = records[donor, panel]
        assert peer["eligible"] == "1"
        caught = set(peer["caught"].split())
        pool.update(caught)
        if runs[donor]["route"] == runs[target]["route"]:
            same.update(caught)
    return dict(submitted=len(base["caught"].split()), same=len(missed & same), pool=len(missed & pool),
                selected=len(missed & selected), same_selected=len(missed & (selected | same)),
                pool_selected=len(missed & (selected | pool)))


def summarize(data, runs, records, packs):
    trials = integrity.keyed(data, "exchange", "program", "driver")
    assert list(trials) == list(pairs(runs)) and len(trials) == 294
    assert {r["outcome"] for r in trials.values()} <= {"pass", "compile", "timeout", "driver", "smoke"}
    print("Exchange outcomes", Counter(row["outcome"] for row in trials.values()))
    passing = defaultdict(list)
    for (target, donor), trial in trials.items():
        if trial["outcome"] == "pass":
            passing[target].append(donor)
    for panel in integrity.PANELS:
        totals = defaultdict(Counter)
        for target, row in runs.items():
            if row["block"] == "2":
                selected = set(packs[row["task"], row["language"], "selected"][panel].split())
                change = gains(target, panel, runs, records, passing[target], selected)
                for key in ("all", row["language"], row["task"], row["route"]):
                    totals[key].update(change)
        for group in ("all", *LANGS, *TASKS, "local", "jira"):
            print(panel, group, "submitted then gains", dict(totals[group]))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--execute", action="store_true")
    inputs = integrity.inputs(integrity.HERE)
    if parser.parse_args().execute:
        execute(inputs)
    else:
        original, adapted = integrity.faults(integrity.HERE, inputs)
        summarize(integrity.HERE, inputs, original | adapted, integrity.reviewers(integrity.HERE, inputs, original))
