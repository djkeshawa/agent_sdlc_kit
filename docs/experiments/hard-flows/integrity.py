"""Check the recorded study without running any submitted code. Use python3 results.py."""
import csv
import io
import json
import random
import re
import tempfile
from collections import Counter
from contextlib import contextmanager
from itertools import product
from pathlib import Path

from assignment import JAVA_TEST, NODE_TEST, TEST, inputs as assignment_inputs
from deeper import EXTRA
from grade import FILES
from prepare import LANGS, ROUTES, TASKS, plan, sha
from reference import FAULTS

HERE = Path(__file__).resolve().parent
PANELS = {"primary": FAULTS, "additional": EXTRA}
SIZE = {"leases": 1018, "dispatch": 1806, "frames": 3611}
# Keep the preregistration at a3865eb intact. Only these three harness files
# changed in review. REPRODUCE.md describes the equivalence checks.
REGISTRATION = "f3f685472f9eea75e6584b208b0bbe4b96a0e92053cc0db5f665e6c1d4271521"
REVISED = {
    "corpus.py": "38ad8dd72a4105bb920dadf3d3aa639fc1634e3e071439b34ece862a17277791",
    "grade.py": "1638096da2f7ef6dd0c77250f3e2e5ab4758c94347d1b8fec919c2243d0944c4",
    "profile.py": "513ce124174b318cf5712009d80c8ba6a5bbdb6f3d425096c9d4efae970f0460",
}
RUNS = "c310340ed31aa20e2479379e59e7a4c5505b93a987d721454ef7e4d0509e95a4"


def keyed(path, name, *keys):
    with (path / (name + ".csv")).open(encoding="utf8", newline="") as f:
        rows = list(csv.DictReader(f))
    result = {}
    for row in rows:
        assert None not in row and None not in row.values(), (name, row)
        key = tuple(row[k] for k in keys) if len(keys) > 1 else row[keys[0]]
        assert key not in result, ("duplicate", name, key)
        result[key] = row
    return result


def count(row, *names):
    values = [int(row[k]) for k in names]
    assert min(values) >= 0
    return sum(values)


def lock_block(runs, records):
    expected = json.loads((HERE / "BLOCK1.json").read_text())
    assert sha((HERE / "choices.json").read_bytes()) == expected["choices"]
    ids = [k for k, r in runs.items() if r["block"] == "1"]
    assert len(ids) == 42
    for name, rows in [("runs", [runs[k] for k in ids]), ("faults", [records[k, "primary"] for k in ids])]:
        buf = io.StringIO()
        writer = csv.DictWriter(buf, fieldnames=list(rows[0]), lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)
        assert sha(buf.getvalue().encode()) == expected[name], ("first block changed", name)


def inputs(path):
    if not __debug__:
        raise RuntimeError("Enable Python assertions to verify this study.")
    registration = (HERE / "FREEZE.json").read_bytes()
    assert sha(registration) == REGISTRATION, "study registration changed"
    freeze = json.loads(registration)
    for name, digest in freeze["files"].items():
        assert sha((HERE / name).read_bytes()) == REVISED.get(name, digest), ("study input changed", name)
    assert sha((json.dumps(plan(), indent=2)+"\n").encode()) == freeze["plan"]
    projects = []
    for row in plan():
        files = assignment_inputs(row["task"], row["language"])
        files["test"] = TEST + (JAVA_TEST if row["language"] == "java" else NODE_TEST)
        projects.append(dict(**row, inputs={k: sha(v.encode()) for k, v in files.items()},
                             workflow=sha((ROUTES[row["route"]] + "\n").encode())))
    assert sha(json.dumps(projects, sort_keys=True).encode()) == freeze["public"]
    runs = keyed(path, "runs", "run")
    assert [r["run"] for r in plan()] == list(runs)
    assert len(runs) == 84
    assert Counter((r["block"], r["task"], r["language"], r["route"]) for r in runs.values()) == Counter(
        product("12", TASKS, LANGS, ROUTES))
    for row in plan():
        uid = row["run"]
        r = runs[uid]
        assert all(r[k] == str(v) for k, v in row.items())
        assert int(r["passed"]) <= int(r["total"]) == SIZE[r["task"]] + 11*(r["language"] == "js" and r["task"] == "dispatch")
        assert all(int(r[k]) > 0 for k in ["seconds", "source_bytes", "test_bytes", "suite"])
        assert all(r[k] in ("0", "1") for k in ["receipt", "note"])
        assert all(re.fullmatch("[0-9a-f]{64}", r[k]) for k in ["api_sha256", "test_sha256"])
    assert sha((path / "runs.csv").read_bytes()) == RUNS, "delivery records changed"
    return runs


@contextmanager
def submission(row):
    """Only stage the two measured files. Run the exact bytes we hashed."""
    item = {entry["run"]: entry for entry in plan()}[row["run"]]
    archive = Path.cwd() / "archive"
    src = archive / item["run"]
    if archive.is_symlink() or src.is_symlink():
        raise ValueError("Linked archive directories are not supported")
    impl, driver, _ = FILES[item["task"], item["language"]]
    with tempfile.TemporaryDirectory() as folder:
        for name, column in ((impl, "api_sha256"), (driver, "test_sha256")):
            p = src / name
            if p.is_symlink() or not p.is_file():
                raise ValueError(f"Expected a regular file at {p}")
            data = p.read_bytes()
            if sha(data) != row[column]:
                raise ValueError(f"Submission digest mismatch at {p}")
            (Path(folder) / name).write_bytes(data)
        yield Path(folder)


def faults(path, runs):
    outcomes = keyed(path, "faults", "run", "panel")
    lock_block(runs, outcomes)
    adapted = keyed(path, "adapter", "run", "panel")
    assert set(outcomes) == set(product(runs, PANELS))
    dispatch = [k for k, v in runs.items() if v["task"] == "dispatch" and v["language"] == "js"]
    assert set(adapted) == set(product(dispatch, PANELS))
    groups = ["caught", "survived", "errors", "timeouts"]
    for table in [outcomes, adapted]:
        for (uid, panel), row in table.items():
            eligible = row["eligible"] == "1"
            assert row["eligible"] in ("0", "1")
            assert eligible == (row["control"] == "pass" and int(row["calls"]) > 0)
            variants = [flag for k in groups for flag in row[k].split()]
            names = PANELS[panel][runs[uid]["task"]]
            assert Counter(variants) == Counter(names if eligible else []), (uid, panel)
            assert set(row["readonly"].split()) <= set(row["errors"].split()) & {"write"}
            if table is outcomes and panel == "primary":
                assert runs[uid]["primary"] == (str(len(row["caught"].split())) if eligible else "")
            if table is adapted:
                assert eligible
                if outcomes[uid, panel]["eligible"] == "1":
                    assert row == outcomes[uid, panel], ("adapter changed valid result", uid, panel)
    return outcomes, adapted


def reviewers(path, runs, outcomes):
    pairs = keyed(path, "reviewer", "task", "language", "reviewer")
    choices = json.loads((HERE / "choices.json").read_text())
    assert set(pairs) == set(product(TASKS, LANGS, ["owner", "selected"]))
    for task, c in choices.items():
        remaining = Counter(f for uid, r in runs.items() if r["task"] == task and r["block"] == "1"
                            for f in outcomes[uid, "primary"]["survived"].split())
        assert dict(remaining) == c["surviving"]
        remaining.subtract({f: remaining[f] for f in c["assertions"]["owner"]})
        for add in c["additions"]:
            assert add["gain"] == sum(remaining.pop(f) for f in add["faults"]) > 0
        for lang, label in product(LANGS, ["owner", "selected"]):
            row = pairs[task, lang, label]
            assert int(row["calls"]) == 3 + (label == "selected")*len(c["additions"])
            assert sorted(row["primary"].split()) == c["assertions"][label]
            for panel, flags in PANELS.items():
                assert set(pairs[task, lang, "owner"][panel].split()) <= set(pairs[task, lang, "selected"][panel].split()) <= set(flags[task])
                assert row[panel] == pairs[task, "java", label][panel]
    return pairs


def checks(path, runs):
    flows = keyed(path, "flows", "run")
    assert set(flows) == set(runs)
    for row in flows.values():
        assert count(row, "compile") <= count(row, "inconclusive")
        assert count(row, "linked_compile", "linked_detected", "linked_survived") <= count(row, "linked")
        assert all(float(row[k]) > 0 for k in ("local_s", "independent_s", "verify_s", "review_s", "qa_s", "guard_s"))
        assert all(row[k] in ("0", "1") for k in ("missing_closed", "ready", "stale_closed", "recovered", "acceptance"))
    native = keyed(path, "native", "run")
    assert set(native) == {k for k, r in runs.items() if r["route"] in ("local", "jira")}
    boundaries = keyed(path, "boundaries", "run", "line", "column")
    by_run = Counter()
    for (uid, line, col), entry in boundaries.items():
        by_run[uid] += 1
        assert uid in runs and min(int(line), int(col)) >= 1 and by_run[uid] <= 4
        assert {entry["original"], entry["replacement"]} in ({"<", "<="}, {">", ">="})
        assert bool(entry["assertion_line"]) == (entry["response"] == "assertion")
        if entry["witness"]:
            assert entry["response"] == "pass" and 0 <= int(entry["witness"]) < int(runs[uid]["total"])
    links = keyed(path, "links", "run")
    assert set(links) == {k for k, r in runs.items() if r["route"] == "jira"}
    assert all(re.fullmatch("[0-9a-f]{64}", row["link_sha256"]) for row in links.values())
    return flows, native, boundaries, links


def other(path, runs):
    weak = keyed(path, "weak", "run", "variant")
    strict = keyed(path, "strict", "run", "cli")
    assert set(weak) == set(product(list(runs)[:6], ("control", "single", "owner", "driver")))
    assert set(strict) == set(product(list(runs)[:6], ("pilot", "full")))
    profiles = keyed(path, "profiles", "task", "language", "states", "extended")
    assert set(profiles) == set(product(TASKS, LANGS, "34", "0")) | set(product(TASKS, ["java"], "34", "1"))
    retries = keyed(path, "retries", "task", "language", "scenario")
    assert set(retries) == set(product(TASKS, LANGS, ("normal", "reject", "lost", "delayed", "both")))
    for row in retries.values():
        assert int(row["omitted"]) == (row["scenario"] in ("delayed", "both"))
        assert int(row["gateway"]) == (row["scenario"] in ("lost", "both"))
        for i in "123":
            assert count(row, "tracked"+i) <= count(row, "created"+i) <= count(row, "posts")
    clients = keyed(path, "clients", "task", "language", "scenario")
    assert set(clients) == set(product(TASKS, LANGS, ("serial", "concurrent", "local", "paged", "ambiguous")))
    for row in clients.values():
        assert count(row, "initial", "posts") == count(row, "final")
        assert row["same_key"] in ("0", "1") and row["local_keys"] in ("0", "1")
    return weak, strict, profiles, retries, clients


def timings(path, runs):
    limits = keyed(path, "limits", "run", "repeat", "scenario")
    tests = dict(leases=("live", "wave", "conflict"), dispatch=("dense", "chain", "rectangular"),
                 frames=("markers", "unicode", "recovery"))
    order = list(runs)
    random.Random(70077).shuffle(order)
    for uid, rep in product(order, "12"):
        position = order.index(uid) + 1 if rep == "1" else len(order) - order.index(uid)
        scenarios = tests[runs[uid]["task"]]
        keys = [k for k in limits if k[:2] == (uid, rep)]
        if (uid, rep, "all") in limits:
            assert len(keys) == 1 and limits[uid, rep, "all"]["outcome"] in ("timeout", "runtime", "compilation")
        else:
            assert sorted(k[-1] for k in keys) == sorted(scenarios)
            for key in keys:
                row = limits[key]
                assert row["outcome"] in ("pass", "wrong") and int(row["median_ns"]) > 0
                assert int(row["position"]) == position
    assert all(k[0] in runs and k[1] in ("1", "2") for k in limits)
    return limits
