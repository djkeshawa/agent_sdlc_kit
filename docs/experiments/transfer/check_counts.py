"""Recalculate token totals, estimated charges and overlapping work times from the exported tables."""
import csv
import datetime as dt
from decimal import Decimal
from pathlib import Path
import sys

ROOT = Path(sys.argv[1]) if len(sys.argv)>1 else Path(__file__).parent


def read(name):
    with (ROOT / (name + ".csv")).open() as stream:
        return list(csv.DictReader(stream))


def index(rows):
    keyed = {row["name"]: row for row in rows}
    assert len(keyed) == len(rows)
    return keyed


def compare(run, units, spans):
    for field in ("input", "cached", "output", "total"):
        assert sum(int(worker[field]) for worker in units) == int(run[field]), (run["name"], field)
    assert {row["model"] for row in units} == {run["model"]} == {"gpt-6.1-terra/high"}
    assert max(int(row["max_input"]) for row in units) == int(run["max_input"]) <= 272_000
    incoming, reused, outgoing, total = [int(run[key]) for key in ("input", "cached", "output", "total")]
    assert 0 <= reused <= incoming and incoming + outgoing == total
    usd = (incoming - Decimal("0.95") * reused + 5 * outgoing) / 1_000_000
    assert abs(usd - Decimal(run["estimated_USD"])) <= Decimal("0.00000051"), (run["name"], usd)
    deltas = []
    for start, end in spans:
        assert start <= end
        deltas.extend([(start, 1), (end, -1)])
    active = dt.timedelta()
    depth = 0
    last = min(deltas)[0]
    for when, delta in sorted(deltas):
        if depth:
            active += when - last
        depth += delta
        last = when
    assert depth == 0
    elapsed = last - min(deltas)[0]
    assert abs(active.total_seconds() - float(run["active_seconds"])) < .0051, run["name"]
    assert abs(elapsed.total_seconds() - float(run["elapsed_seconds"])) < .0051, run["name"]


def main():
    workers = index(read("workers"))
    runs = index(read("summary"))
    timings = read("turns")
    results = index(read("results"))
    links = {}
    for row in timings:
        assert row["setup"] in runs and row["worker"] in workers
        assert links.setdefault(row["worker"], row["setup"]) == row["setup"]
    assert set(links) == workers.keys() and set(links.values()) == runs.keys()
    for name, run in {**workers, **runs}.items():
        individual = name in workers
        spans = [(dt.datetime.fromisoformat(row["start_UTC"]), dt.datetime.fromisoformat(row["end_UTC"]))
                 for row in timings if row["worker" if individual else "setup"] == name]
        units = [run] if individual else [workers[w] for w, group in links.items() if name == group]
        compare(run, units, spans)
    for name, result in results.items():
        assert result["status"] == "done"
        assert all(result[key] == value for key, value in runs[name].items()), name
    print(f"Validated {len(workers)} workers and {len(timings)} turns, including diagnostics and judging.")
    print(f"{len(results)} deliveries. {sum(int(row['total']) for row in results.values()):,} tokens.")
    print(f"Estimated standard API equivalent USD {sum(Decimal(row['estimated_USD']) for row in results.values()):.6f}")


if __name__ == "__main__":
    main()
