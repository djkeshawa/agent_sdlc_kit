"""Print the tables of README.md from results.csv, so that no number there is typed by hand."""
import csv
from pathlib import Path
from statistics import mean, median

ROWS = list(csv.DictReader((Path(__file__).parent / "results.csv").open()))
ORDER = ["Plain Terra", "OpenSpec", "Spec Kit", "Rosetta", "BMAD", "Kit original"]


def of(task, workflow):
    return next((r for r in ROWS if r["task"] == task and r["workflow"] == workflow), None)


def total(tasks, workflow, field):
    found = [of(t, workflow) for t in tasks]
    return None if any(r is None or r[field] == "" for r in found) else sum(float(r[field]) for r in found)


def main():
    tasks = sorted({r["task"] for r in ROWS})
    finished = [t for t in tasks if of(t, "Kit original")]
    print("Tasks with a finished original kit run:", ", ".join(finished))
    print("Tasks without one:", ", ".join(t for t in tasks if t not in finished))

    print("\nOriginal kit against plain, all finished tasks")
    for field, unit in (("active_seconds", "s"), ("estimated_USD", "USD")):
        kit, plain = total(finished, "Kit original", field), total(finished, "Plain Terra", field)
        print(f"  {field}: kit {kit:.2f} {unit}, plain {plain:.2f} {unit}, {kit / plain:.1f} times")

    scored = [t for t in finished if all(of(t, w) and of(t, w)["evaluated"] not in ("", "0") for w in ORDER)]
    print("\nPlanted bugs caught by assertion on", ", ".join(scored))
    for w in ORDER:
        print(f"  {w}: {total(scored, w, 'faults'):.0f}/{total(scored, w, 'evaluated'):.0f}, minutes {total(scored, w, 'active_seconds') / 60:.1f}, USD {total(scored, w, 'estimated_USD'):.2f}")

    revised = [r for r in ROWS if r["workflow"].startswith("Kit ") and r["workflow"] != "Kit original"]
    pairs = [(r, of(r["task"], "Kit original")) for r in revised]
    for field in ("active_seconds", "estimated_USD"):
        print(f"\nRevised kits against the original, {len(pairs)} pairs, median ratio of {field}: {median(float(a[field]) / float(b[field]) for a, b in pairs):.2f}")

    judged = [r for r in ROWS if r["idea"]]
    print("\nCreative tasks:", ", ".join(sorted({r["task"] for r in judged})))
    for name, rows in [(w, [r for r in judged if r["workflow"] == w]) for w in ORDER] + [("Revised kits", [r for r in judged if r in revised])]:
        marks = [float(r[c]) for r in rows for c in ("idea", "composition", "craft", "translation")]
        print(f"  {name}: mean mark {mean(marks):.2f} over {len(rows)} entries, favourite votes {sum(int(r['votes']) for r in rows)}")


if __name__ == "__main__":
    main()
