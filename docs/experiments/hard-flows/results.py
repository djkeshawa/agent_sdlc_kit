"""Recalculate the report from the small CSVs only. No network or external packages."""
import argparse
from collections import Counter, defaultdict
from pathlib import Path
from statistics import median

from costs import report as check_costs
from exchange import summarize as exchange
from integrity import HERE, PANELS, checks, faults, inputs, other, reviewers, timings
from invariants import validate as check_pairs
from prepare import LANGS, ROUTES, TASKS


def total(rows, field):
    return sum(int(r[field]) for r in rows)


def mid(rows, field):
    return median(float(r[field]) for r in rows)


def scores(rows, records, panel, extra=None, tier=None):
    total_checks = Counter()
    for row in rows:
        item = records[row["run"], panel]
        if item["eligible"] == "0":
            total_checks["unscored"] += 1
            continue
        kept = set(item["survived"].split())
        if extra:
            additional = kept & set(extra[row["task"], row["language"], tier][panel].split())
            kept -= additional
            total_checks["gain"] += len(additional)
        total_checks["survived"] += len(kept)
        total_checks["assertions"] += len(item["caught"].split())
        total_checks["other"] += len(item["errors"].split()) + len(item["timeouts"].split())
        total_checks["readonly"] += len(item["readonly"].split())
        total_checks["n"] += len(PANELS[panel][row["task"]])
    assert sum(total_checks[k] for k in ("assertions", "survived", "gain", "other")) == total_checks["n"]
    return total_checks


def fmt(score):
    return f"{score['assertions']+score['gain']}/{score['n']} ({score['other']} other, {score['survived']} green)"


def routes(runs, records):
    print("route | deliveries | complete programs | median seconds (all, Java, JS) | primary | additional")
    for route in [*ROUTES, "all"]:
        rows = [r for r in runs.values() if route in ("all", r["route"])]
        times = [mid([r for r in rows if lang in ("all", r["language"])], "seconds") for lang in ["all", *LANGS]]
        print(route, len(rows), sum(r["passed"] == r["total"] for r in rows), times,
              *(fmt(scores(rows, records, k)) for k in PANELS), sep=" | ")


def signals(runs, records):
    print("Primary assertions plus read-only exceptions, Java and JS assertions, additional panel by language, median other files")
    for route in ROUTES:
        rows = [r for r in runs.values() if r["route"] == route]
        primary = scores(rows, records, "primary")
        by_lang = [scores([r for r in rows if r["language"] == lang], records, panel)
                   for panel in PANELS for lang in LANGS]
        print(route, primary["assertions"] + primary["readonly"], "of", primary["n"],
              [s["assertions"] for s in by_lang], mid(rows, "other_files"))


def matches(runs, records):
    matrix = {(r["route"], r["task"], r["language"], r["block"]): r for r in runs.values()}
    for left in ("local", "jira"):
        print(left, "against each alternative. Matched faster / equal / slower, median paired seconds delta.")
        for right in ROUTES:
            if left == right:
                continue
            deltas, scores_by_panel = [], defaultdict(list)
            for (route, *trial), r in matrix.items():
                if route != left:
                    continue
                other_run = matrix[(right, *trial)]
                deltas.append(int(r["seconds"])-int(other_run["seconds"]))
                for panel in PANELS:
                    mine, theirs = records[r["run"], panel], records[other_run["run"], panel]
                    if mine["eligible"] == theirs["eligible"] == "1":
                        scores_by_panel[panel].append(len(mine["caught"].split()) - len(theirs["caught"].split()))
            print(right, sum(s < 0 for s in deltas), deltas.count(0), sum(s > 0 for s in deltas),
                  median(deltas), "net assertion delta", {k: sum(v) for k, v in scores_by_panel.items()})


def handoff(runs, records, packs):
    for block in "12":
        print("Block", block, "with original submitted tests, owner examples, then selected examples.")
        for panel in PANELS:
            for group in [*TASKS, "all", "local", "jira", *LANGS]:
                rows = [r for r in runs.values() if r["block"] == block and group in ("all", r["task"], r["route"], r["language"])]
                before = scores(rows, records, panel)
                base, chosen = (scores(rows, records, panel, packs, label) for label in ("owner", "selected"))
                assert base["gain"] <= chosen["gain"]
                print(panel, group, before["n"], before["assertions"], base["assertions"]+base["gain"],
                      chosen["assertions"]+chosen["gain"], "unscored", before["unscored"])
    for task in TASKS:
        for panel in PANELS:
            misses = Counter(name for (uid, key), row in records.items() if key == panel and runs[uid]["task"] == task
                             for name in row["survived"].split())
            print(task, panel, "survived", misses.most_common())


def print_counts(rows, *columns):
    print(*columns, sorted(Counter(tuple(r[k] for k in columns) for r in rows).items()))


def verification(data, runs):
    flow, native, boundaries, links = checks(data, runs)
    for group in ["all", *LANGS, *TASKS]:
        rows = [r for uid, r in flow.items() if group in ("all", runs[uid]["language"], runs[uid]["task"])]
        print(group, len(rows), "edits and linked", {k: total(rows, k) for k in (
            "detected", "survived", "inconclusive", "compile", "linked", "linked_detected", "linked_survived", "linked_compile")})
        print("medians (s)", {k: mid(rows, k) for k in ("local_s", "independent_s", "verify_s", "review_s", "qa_s", "guard_s")})
    print_counts(flow.values(), "doctor", "scan", "local", "independent", "acceptance", "before")
    print_counts(flow.values(), "missing_closed", "ready", "stale_closed", "recovered")
    print_counts(native.values(), "smoke", "build", "doctor", "check", "acceptance")
    for lang in LANGS:
        cells = [r for uid, r in native.items() if runs[uid]["language"] == lang]
        print(lang, "native median seconds", mid(cells, "seconds"))
    print(len({r["run"] for r in boundaries.values()}), "with comparator edits, witnessed misses",
          sum(bool(r["witness"]) for r in boundaries.values()))
    print_counts(boundaries.values(), "response", "challenge_error")
    print_counts(links.values(), "specific", "original_verify", "original", "replay", "unrelated", "gone", "comment", "missing")
    weak, strict, states, retries, clients = other(data, runs)
    print_counts(weak.values(), "variant", "local", "independent", "verify", "ready")
    print_counts(strict.values(), "cli", "arrays_rc", "independent", "first_rc", "targeted", "second_rc")
    print_counts(states.values(), "states", "links", "reminders", "on_open", "up_to_date", "mapping")
    print_counts(states.values(), "language", "extended", "preStart", "conventionalBefore", "inScope", "outside", "conventionalAfter")
    print_counts(retries.values(), "scenario", "rc1", "created1", "tracked1", "rc2", "created2", "tracked2", "rc3", "created3", "tracked3")
    print_counts(clients.values(), "scenario", "initial", "searches", "next_page", "posts", "final", "same_key", "local_keys")


def load_test(data, runs):
    limits = timings(data, runs)
    print_counts(limits.values(), "outcome")
    values = defaultdict(list)
    for (uid, _, case), r in limits.items():
        if r["outcome"] == "pass":
            values[uid, case].append(int(r["median_ns"]) / 1e6)
    for lang in LANGS:
        for case in sorted({key[1] for key in values}):
            times = [(median(samples), uid) for (uid, label), samples in values.items()
                     if label == case and runs[uid]["language"] == lang and len(samples) == 2]
            if times:
                print(lang, case, len(times), "ms (min, median, max)", min(times), median(x for x, _ in times), max(times))


def report(data):
    runs = inputs(data)
    original, adapter = faults(data, runs)
    packs = reviewers(data, runs, original)
    print("Runs", len(runs), "workflow receipts", total(runs.values(), "receipt"), "notes", total(runs.values(), "note"))
    print("Correct behavior", total(runs.values(), "passed"), "/", total(runs.values(), "total"))
    for lang in LANGS:
        rows = [r for r in runs.values() if r["language"] == lang]
        print(lang, total(rows, "passed"), "/", total(rows, "total"))
    print("Original ineligible", [k for k, v in original.items() if v["eligible"] != "1"])
    routes(runs, original)
    handoff(runs, original, packs)
    print("JS dispatch adapter sensitivity analysis")
    adjusted = {**original, **adapter}
    routes(runs, adjusted)
    signals(runs, adjusted)
    matches(runs, adjusted)
    handoff(runs, adjusted, packs)
    verification(data, runs)
    load_test(data, runs)
    check_pairs(data, runs)
    exchange(data, runs, adjusted, packs)
    check_costs(data, runs)


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--data", type=Path, default=HERE)
    report(args.parse_args().data)
