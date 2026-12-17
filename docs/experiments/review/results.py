"""Check the published counts and print per-workflow medians and totals, using the standard library."""

import csv
from collections import Counter, defaultdict
from itertools import product
from pathlib import Path
from statistics import median

HERE = Path(__file__).resolve().parent
ROUTES = ("kit", "bmad", "openspec", "rosetta", "speckit", "plain")
LANGUAGES = ("java", "js")
TOTALS = (
    "passed total rule_assert primary_assert primary_error primary_green second_assert second_mixed "
    "second_error second_green billing_assert billing_other billing_green legacy_pass legacy_total "
    "new_pass new_total rounds fault_assert fault_error fault_green fault_unscored has_note cited inherited_tests"
).split()


def load(name):
    with (HERE / name).open(encoding="utf-8", newline="") as handle:
        rows = list(csv.DictReader(handle))
    entries = {(r["cohort"], r["run"]): r for r in rows}
    assert len(entries) == len(rows), "Repeated run"
    return entries


def count(row, *keys):
    values = [int(row[k]) for k in keys]
    assert all(n >= 0 for n in values)
    return sum(values)


def verify():
    delivery, handoff = load("delivery.csv"), load("handoff.csv")
    expected = Counter()
    for cohort in ("original", "before", "after", "refined"):
        routes = ("kit",) if cohort in ("before", "refined") else ROUTES
        for route, lang in product(routes, LANGUAGES):
            expected[cohort, route, lang, "shipping"] = 2
            expected[cohort, route, lang, "billing"] = 1
    fields = ("cohort", "workflow", "language", "task")
    assert Counter(tuple(r[k] for k in fields) for r in delivery.values()) == expected
    assert len(handoff) == 48
    for (cohort, run), r in delivery.items():
        for field in fields[1:]:
            assert r[field] == delivery["original", run][field]
        shipping, java = r["task"] == "shipping", r["language"] == "java"
        total = (2147 if java else 2196) if shipping else 160
        assert count(r, "passed") <= count(r, "total") == total and count(r, "seconds")
        if shipping:
            assert count(r, "rule_assert") <= 6
            assert count(r, "primary_assert", "primary_error", "primary_green") == 12
            assert count(r, "second_assert", "second_error", "second_green") == 8
            assert count(r, "second_mixed") <= count(r, "second_assert")
        else:
            assert count(r, "billing_assert", "billing_other", "billing_green") == 10
        if cohort == "original":
            continue
        prefix = {"before": "b", "after": "", "refined": "f"}[cohort]
        h = handoff[cohort, prefix + run]
        assert all(h[k] == r[k] for k in fields)
        assert count(h, "legacy_pass") <= count(h, "legacy_total") == total
        assert count(h, "new_pass") <= count(h, "new_total") == ((527 if java else 565) if shipping else 160)
        assert count(h, "fault_assert", "fault_error", "fault_green", "fault_unscored") == 6
        assert count(h, "cited") <= count(h, "has_note") <= 1
        assert count(h, "inherited_tests") <= 1
        assert h["valid_context"] in ("True", "False") and count(h, "seconds")
        h["combined_s"] = int(h["seconds"]) + int(r["seconds"])
        if h["valid_context"] == "True":
            assert count(h, "context") <= count(h, "seconds") and count(h, "rounds") >= 1
    return delivery.values(), handoff.values()


def summarize(phase, rows):
    columns = ("cohort", "workflow", "task", "language")
    groups = defaultdict(list)
    for r in rows:
        key = tuple(r[k] for k in columns)
        groups[key].append(r)
        groups[(*key[:-1], "both")].append(r)
    for k, group in sorted(groups.items()):
        elapsed = median(int(r["seconds"]) for r in group)
        context = [int(r["context"]) for r in group if r.get("valid_context") == "True"]
        combined = [r["combined_s"] for r in group if "combined_s" in r]
        sums = [sum(int(r[f]) for r in group) if group[0].get(f) else "" for f in TOTALS]
        print(phase, *k, len(group), elapsed, median(context) if context else "",
              median(combined) if combined else "", *sums, sep=",")


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Run without -O to validate the rows.")
    deliveries, handoffs = verify()
    print("phase,cohort,workflow,task,language,runs,median_s,median_context_s,median_combined_s", *TOTALS, sep=",")
    summarize("delivery", deliveries)
    summarize("handoff", handoffs)
