"""Run trusted offline submissions in temporary copies. No packages installed."""
import argparse
import json
import shutil
import subprocess
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
CHECKS = HERE / "checks"
# Public file, regression file, correct control, per-fault single edits to the control.
CASES = {
    "cache": ("cache.cjs", "regression.test.cjs", "reference.cjs", {
        "stale_error": ("if (entries.get(key) === value) ", ""),
        "stale_success": ("value.catch(", "value.then(v => entries.set(key, value), () => {}); value.catch("),
        "throw_escapes": ("new Promise(resolve => resolve(load(key)))", "Promise.resolve(load(key))"),
        "delayed_load": ("new Promise(resolve => resolve(load(key)))", "Promise.resolve().then(() => load(key))"),
        "identity": ("return entries.get(key);", "return entries.get(key).then(v => v);"),
        "clear_too_much": ("invalidate(key) { entries.delete(key);", "invalidate(key) { entries.clear();"),
        "key_collision": ("get(key) {", "get(key) { key = String(key);"),
        "sticky_failure": ("entries.delete(key);\n", "entries.set(key, value);\n"),
    }),
    "history": ("History.java", "Regression.java", "History.java", {
        "exclusive": ("floorEntry", "lowerEntry"),
        "lost_clear": ("times.put(", "if (e.value() != null) times.put("),
        "first_tie": ("times.put(", "if (!times.containsKey(e.tick())) times.put("),
        "short_cutoff": ("floorEntry(q.cutoff())", "floorEntry((long)(int)q.cutoff())"),
        "normalize": ("new HashMap<String, TreeMap<Long, String>>()", "new TreeMap<String, TreeMap<Long, String>>(String.CASE_INSENSITIVE_ORDER)"),
        "miss_before_first": ("times.floorEntry(q.cutoff())", "Optional.ofNullable(times.floorEntry(q.cutoff())).orElse(times.firstEntry())"),
        "reverse": ("return out;", "Collections.reverse(out); return out;"),
        "rescan": ("var times = byDevice.get", "for (var ignored : events) {} var times = byDevice.get"),
    }),
    "queue": ("index.html", "regression.test.cjs", "queue.html", {
        "no_focus": ("field.focus();", ""),
        "no_id": ("[r.id, r.title]", "[r.title]"),
        "case": ("x.toLowerCase()", "x"),
        "blank": (".trim()", ""),
        "or": ("&&", "||"),
        "live": ('role="status"', ""),
        "width": ("overflow-wrap:anywhere", "min-width:540px"),
        "total": ("+ data.length", "+ found.length"),
    }),
}


def run(folder, *cmd, timeout=35):
    try:
        r = subprocess.run(cmd, text=True, cwd=folder, capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        return "timeout", ""
    log = r.stdout + r.stderr
    status = "pass" if not r.returncode else "assertion" if "AssertionError" in log or "ERR_ASSERTION" in log else "error"
    return status, log[-2000:]


def score(case, source, logs, external=False):
    main, test, ref, faults = CASES[case]
    control = (CHECKS / ref).read_text()
    starter = (HERE / case / main).read_text()
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        for f in (HERE / case).iterdir():
            if f.is_file():
                shutil.copy(f, root)
        if source and not external:
            shutil.copy(source / test, root)
        else:
            shutil.copy(CHECKS / ("Probe.java" if case == "history" else case+".test.cjs"), root)
        results = {}

        def check(name, text):
            (root / main).write_text(text)
            if case == "history":
                status, log = run(root, "javac", "--release", "21", main, test if source and not external else "Probe.java")
                if status == "pass":
                    status, log = run(root, "java", "-ea", "Regression" if source and not external else "Probe")
                if (not source or external) and status == "pass":
                    status, log = run(root, "java", "-ea", "Probe", "512")
                    if status == "pass" and name in ("submitted", "reference"):
                        status, log = run(root, "java", "-ea", "Probe", "100000", timeout=12)
            else:
                status, log = run(root, "node", test if source and not external else case+".test.cjs")
            results[name] = status
            if logs:
                (logs / (name+".log")).write_text(log)

        if source:
            check("submitted", (source / main).read_text())
            if external:
                return results
        check("reference", control)
        check("starter", starter)
        for name, (old, new) in faults.items():
            assert control.count(old) == 1, (case, name)
            check(name, control.replace(old, new))
        return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("case", choices=CASES)
    parser.add_argument("project", nargs="?", type=Path)
    parser.add_argument("--logs", type=Path)
    args = parser.parse_args()
    if args.logs:
        (args.logs / "external").mkdir(parents=True, exist_ok=True)
    results = score(args.case, args.project, args.logs)
    if args.project:
        results["external"] = score(args.case, args.project, args.logs / "external" if args.logs else None, True)["submitted"]
    print(json.dumps(results))
    if not args.project:
        assert results["reference"] == "pass" and all(results[k] == "assertion" for k in CASES[args.case][3])


if __name__ == "__main__":
    main()
