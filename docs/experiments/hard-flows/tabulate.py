"""Write portable, validated measurements without credentials, logs or machine-specific paths."""
import argparse
import csv
import json
import re
from collections import Counter
from pathlib import Path
from statistics import median

from assignment import names
from prepare import plan, sha


def read(path):
    return json.loads(path.read_text())


def write_csv(path, rows, *, exclusive=False):
    with path.open("x" if exclusive else "w", encoding="utf-8", newline="") as f:
        out = csv.DictWriter(f, fieldnames=list(rows[0]), lineterminator="\n")
        out.writeheader()
        out.writerows(rows)


def classify(data):
    statuses = {"pass": "survived", "assertion": "caught", "timeout": "timeouts", "error": "errors"}
    info = {k: [] for k in statuses.values()}
    for name, item in data["faults"].items():
        info[statuses[item[0]]].append(name)
    frozen = [k for k in info["errors"] if k == "write" and
              "TypeError: Cannot assign to read only property" in data["faults"][k][-1]]
    return {**{k: " ".join(v) for k, v in info.items()}, "readonly": " ".join(frozen)}


def score(uid, panel, data, own):
    control, calls = data["control"][:2]
    valid = own and control == "pass" and calls > 0
    assert valid == data.get("eligible", valid)
    groups = classify(data)
    if not valid:
        groups = dict.fromkeys(groups, "")
    return dict(run=uid, panel=panel, control=control, calls=calls, eligible=int(valid), **groups)


def verdict(c):
    return "evidence" if c["rc"] == 0 and "EVIDENCE |" in c["output"] else ("review" if c["rc"] == 1 else "setup")


def edits(c):
    trials = re.findall(r"^ISOLATE \| (DETECTED|SURVIVED|INCONCLUSIVE) \|", c["output"], re.M)
    by = Counter(trials)
    return [by[key] for key in ("DETECTED", "SURVIVED", "INCONCLUSIVE")]


def compiler(c, kind):
    return sum(line.startswith(kind + " | INCONCLUSIVE |") and "Compilation failed" in line
               for line in c["output"].splitlines())


def gate(d):
    before = d["withoutReview"] == "deny" and not d["oldReview"] and d["withoutQA"] == "deny" and not d["contradictoryQA"]
    base = d["verify"] and d["commit"] and d["review"] and d["qa"] and d["ready"] == "allow"
    after = all(d[k] == "deny" for k in ("dirty", "stale", "staleQA"))
    again = d["repeatReview"] and d["repeatQA"] and d["recovered"] == "allow"
    return [int(v) for v in (before, base, after, again)]


def retry_rows(base):
    for path in sorted((base / "retries").glob("*.json")):
        for record in read(path):
            assert record["id"] == path.stem
            task, language = path.stem.split("-")
            steps = record["rounds"]
            row = dict(task=task, language=language, scenario=record["scenario"], posts=record["requests"],
                       omitted=int(record["omitted"]), gateway=int(record["failed"]),
                       reporter=int("reporter" in record["fields"]))
            assert len(steps) == 3
            for i, step in enumerate(steps, 1):
                assert set(step["tracked"]) <= set(step["created"])
                row[f"rc{i}"] = step["rc"]
                row[f"created{i}"] = len(step["created"])
                row[f"tracked{i}"] = len(step["tracked"])
            yield row


def reviewer_rows(base):
    choices = read(base / "choices.json")
    for task in choices:
        for label in ("owner", "selected"):
            for lang in ("java", "js"):
                more = read(base / "reviewer" / task / label / (lang + ".json"))
                assert more["control"][0] == "pass"
                wrong = classify(more)
                assert not wrong["errors"] and not wrong["timeouts"]
                yield dict(task=task, language=lang, reviewer=label, calls=more["control"][1],
                           primary=" ".join(choices[task]["assertions"][label]), additional=wrong["caught"])


def weak_rows(base):
    for f in sorted((base / "weak").glob("*.json")):
        for key, trial in read(f).items():
            pilot, team = trial["pilot"], trial["team"]
            assert pilot["files"] == team["files"]
            direct, independent = (pilot["runs"][k] for k in ("local", "independent"))
            yield dict(run=f.stem, variant=key, regression=int(trial["regression"]), local=verdict(direct),
                       local_rc=direct["rc"], independent=verdict(independent), owner_rc=independent["rc"],
                       verify=int(team["verify"]), ready=int(team.get("ready") == "allow"))


def load_rows(base, runs):
    for row in runs:
        uid = row["run"]
        for rep in (1, 2):
            path = base / "limits" / f"{uid}-{rep}.json"
            if not path.exists():
                continue
            record = read(path)
            assert (record["run"], record["repeat"], record["sha"]) == (uid, rep, row["api_sha256"])
            entry = dict(run=uid, repeat=rep, position=record["position"])
            if record.get("failure"):
                yield dict(**entry, scenario="all", outcome=record["failure"], median_ns="")
            for key, case in record.get("trials", {}).items():
                assert case["median_ns"] == median(case["ns"]) and len(case["ns"]) == 11
                yield dict(**entry, scenario=key, outcome="pass" if case["correct"] else "wrong", median_ns=case["median_ns"])


def strict_rows(base):
    for path in sorted((base / "strict").glob("*.json")):
        d = read(path)
        yield dict(run=d["run"], cli=d["cli"], arrays_rc=d["basic_rc"],
                   independent=d["independent"]["fault"], first_rc=d["independent"]["rc"],
                   targeted=d["targeted"]["fault"], second_rc=d["targeted"]["rc"])


def client_rows(base):
    for path in sorted((base / "clients").glob("*.json")):
        task, lang = path.stem.split("-")
        for row in read(path):
            first, second = row["a"], row["b"]
            assert first["rc"] == second["rc"] == 0 and len(first["keys"]) == len(second["keys"]) == 1
            yield dict(task=task, language=lang, scenario=row["scenario"], initial=row["initial"],
                       searches=row["search"], next_page=row["next_page"], posts=row["posts"], final=row["final"],
                       same_key=int(first["keys"] == second["keys"]), local_keys=int("/" in first["keys"][0]))


def link_rows(base):
    path = "docs/test-links/PAY-100.md"
    for item in sorted((base / "links").glob("*.json")):
        audit = read(item)
        expected = read(base / "results" / item.name)["files"]
        digest = sha((base / "archive" / item.stem / path).read_bytes())
        assert audit["run"] == item.stem and audit["files"] == {**expected, path: digest}
        keys = ["specific", "original_verify", "original", "replay", "unrelated", "gone", "comment", "missing"]
        yield dict(run=item.stem, **{key: int(audit[key]) for key in keys}, link_sha256=digest)


def summarize(base, out, preview=False):
    out.mkdir(parents=True, exist_ok=True)
    runs, faults, flows, native, boundaries, adapter = [], [], [], [], [], []
    for row in plan():
        uid, task, lang = (row[k] for k in ("run", "task", "language"))
        folder = base / "archive" / uid
        src, test, _ = names(task, lang)
        if preview and not (base / "stress" / (uid+".json")).exists():
            continue
        receipt = read(folder / "receipt.json")
        assert all(receipt[k] == v for k, v in row.items())
        assert receipt["seconds"] == receipt["finish"] - receipt["start"] > 0
        result = read(base / "results" / (uid+".json"))
        program = {n: sha((folder / n).read_bytes()) for n in [src, test]}
        assert result["files"] == program
        metadata = [v for k, v in receipt["artifacts"].items() if k not in (src, test)]
        checks, grading = result["testing"], result["behavior"]
        suite = result["suite"] == "pass"
        assert not grading["fatal"] and suite, (uid, grading["fatal"], result["suite"])
        assert receipt["head"] == read(base / "public" / (uid+".json"))["base"]
        assert sum(v[0] for v in grading["groups"].values()) == grading["passed"]
        assert sum(v[1] for v in grading["groups"].values()) == grading["total"]
        commands = [x.split(" ")[0] for x in receipt["commands"]]
        files = list(receipt["artifacts"])
        presence = {
            "local": all(x in commands for x in ("doctor", "scan", "check")) and any("--linked" in c for c in receipt["commands"]),
            "jira": receipt["test_links"] and receipt["verified"],
            "bmad": any("_bmad-output/" in k for k in files), "speckit": any(k.endswith("/tasks.md") for k in files),
            "rosetta": any(k.startswith(("agents/", "plans/", "specs/")) for k in files),
            "openspec": "validate" in commands and any(k.startswith("openspec/") for k in files),
            "plain": "REVIEW.md" in files,
        }[row["route"]]
        runs.append(dict(**row, seconds=receipt["seconds"], test_calls=receipt["test_calls"], receipt=int(presence),
                         note=int("REVIEW.md" in files), source_bytes=(folder / src).stat().st_size, test_bytes=(folder / test).stat().st_size,
                         other_files=len(metadata), other_bytes=sum(metadata), suite=int(suite), passed=grading["passed"], total=grading["total"],
                         primary=checks["score"] if checks["eligible"] else "", api_sha256=program[src], test_sha256=program[test]))
        faults.append(score(uid, "primary", checks, suite))
        if (base / "additional" / (uid+".json")).exists() or not preview:
            more = read(base / "additional" / (uid+".json"))
            assert more["control"][:2] == checks["control"][:2], uid
            faults.append(score(uid, "additional", more, suite))
            if task == "dispatch" and lang == "js" and (not preview or (base / "adapter" / (uid+".json")).exists()):
                for panel, record in read(base / "adapter" / (uid+".json")).items():
                    adapter.append(score(uid, panel, record, suite))
        loc = read(base / "local" / (uid+".json"))
        team = read(base / "stress" / (uid+".json"))
        assert loc["files"] == team["files"] == program
        data = loc["runs"]
        direct, owner = data["local"], data["independent"]
        assert direct["edits"] == owner["edits"] and direct["linked"] == owner["linked"]
        original = edits(direct)
        joined = Counter(t[0] for t in direct["linked"])
        checks_before = gate(team)
        first = {}
        for step in team["rows"]:
            if step["rc"] == 0:
                first.setdefault(step["tag"], step["seconds"])

        flows.append(dict(run=uid, doctor=data["doctor"]["rc"], scan=data["scan"]["rc"], local=verdict(direct),
                          local_s=direct["seconds"], independent=verdict(owner), independent_s=owner["seconds"],
                          acceptance=int("ACCEPTANCE | PASS" in owner["output"] and "REQUIREMENT | PASS" in owner["output"]),
                          detected=original[0], survived=original[1], inconclusive=original[2], compile=compiler(direct, "ISOLATE"),
                          linked=sum(joined.values()), linked_compile=compiler(direct, "LINKED"),
                          linked_detected=joined["DETECTED"], linked_survived=joined["SURVIVED"], before=team["before"],
                          verify_s=first.get("verify", ""), review_s=first.get("review", ""), qa_s=first.get("qa", ""),
                          guard_s=first.get("guard run_in_terminal", ""), missing_closed=checks_before[0], ready=checks_before[1],
                          stale_closed=checks_before[2], recovered=checks_before[3]))
        if row["route"] in ("local", "jira") and (not preview or (base / "native" / (uid+".json")).exists()):
            n = read(base / "native" / (uid+".json"))
            assert n["files"] == program
            test_run = n["runs"]
            check = test_run["check"]
            got = edits(check)
            native.append(dict(run=uid, smoke=test_run["smoke"]["rc"], build=test_run["test"]["rc"],
                               doctor=test_run["doctor"]["rc"], check=verdict(check), seconds=check["seconds"],
                               detected=got[0], survived=got[1], inconclusive=got[2],
                               acceptance=int("ACCEPTANCE | PASS" in check["output"] and "REQUIREMENT | PASS" in check["output"])))
        if (base / "boundaries" / (uid+".json")).exists() or not preview:
            n = read(base / "boundaries" / (uid+".json"))
            assert n["files"] == program and n["control"] == "pass"
            for attempt in n["trials"]:
                q = attempt.get("challenge", {})
                status = attempt["response"]
                boundaries.append(dict(run=uid, line=attempt["line"], column=attempt["column"], original=attempt["old"],
                                       replacement=attempt["new"], seconds=attempt["seconds"], response=status.split("@")[0],
                                       assertion_line=status.split("@")[1] if "@" in status else "", witness=attempt.get("witness", ""),
                                       mismatch=q.get("total", 0)-q.get("correct", 0) if not q.get("error") else "",
                                       challenge_error=int(bool(q.get("error")))))
    profiles = []
    for f in sorted((base / "transitions").glob("*.json")):
        d = read(f)
        assert d["after"][0] == d["after"][1] and d["stable"] == d["after"] and d["final"] == ["Done", "Done"]
        profiles.append(dict(task=d["task"], language=d["language"], states=d["states"], extended=int(d["extraPaths"]),
                             negatives=int(d["stress"]), **d["guards"], setup_s=d["setupSeconds"], requests=d["requests"],
                             links=d["links"], reminders=d["reminders"], on_open=d["after"][0],
                             up_to_date=int("up to date" in d["repeat"]), mapping=int("up to date" in d["mapped"])))
    tables = [("runs", runs), ("faults", faults), ("flows", flows), ("native", native), ("boundaries", boundaries),
              ("profiles", profiles), ("retries", list(retry_rows(base))), ("adapter", adapter), ("weak", list(weak_rows(base))),
              ("limits", list(load_rows(base, runs))), ("strict", list(strict_rows(base))), ("clients", list(client_rows(base))),
              ("links", list(link_rows(base)))]
    if not preview or (base / "reviewer/frames/selected/js.json").is_file():
        tables.append(("reviewer", list(reviewer_rows(base))))
    for name, entries in tables:
        if entries:
            write_csv(out / (name+".csv"), entries)
        print(name, len(entries))


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", type=Path, default=Path.cwd())
    ap.add_argument("--output", type=Path, required=True)
    ap.add_argument("--preview", action="store_true")
    opts = ap.parse_args()
    summarize(opts.data, opts.output, opts.preview)
