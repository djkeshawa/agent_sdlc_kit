"""Exploratory only. Change at most four comparisons in trusted, disposable copies.

This is distinct from asking whether a patch can be removed. Outcomes are not comparable
edit for edit. The source pattern deliberately covers only simple single-line conditions.
"""
import argparse
import json
import os
import re
import subprocess
import tempfile
import time
from pathlib import Path

import grade
from assignment import names
from prepare import plan, sha, write

TOKEN = re.compile(r'(?<![=<>-])(?:<=|>=|<|>)(?![=>])')
START = re.compile(r'^\s*(?:}\s*)?(?:else\s+)?if\s*\(')


def changes(program):
    offset, comment, taken = 0, False, 0
    for number, raw in enumerate(program.splitlines(keepends=True), 1):
        line = raw.split("//")[0]
        if "/*" in line or comment:
            comment = "*/" not in line
        elif (m := START.match(line)) and not any(c in line for c in "\"'\x60"):
            level = 1
            for i in range(m.end(), len(line)):
                level += (line[i] == "(") - (line[i] == ")")
                if not level:
                    for op in TOKEN.finditer(line, m.end(), i):
                        # Ignore type brackets, shifts and arrow functions.
                        if not (line[op.start()-1].isspace() or line[op.end()].isdigit()):
                            continue
                        old, new = op.group(), op.group()[0] + ("=" if len(op.group()) == 1 else "")
                        changed = program[:offset+op.start()] + new + program[offset+op.end():]
                        yield number, op.start()+1, old, new, changed
                        taken += 1
                        if taken == 4:
                            return
                    break
        offset += len(raw)


def one_call(root, test, lang):
    command = grade.command(test, lang)
    command.insert(1, "-Xmx256m" if lang == "java" else "--max-old-space-size=256")
    try:
        r = subprocess.run(command, cwd=root, timeout=8, capture_output=True)
    except subprocess.TimeoutExpired:
        return "timeout"
    if r.returncode == 0:
        return "pass"
    trace = r.stderr.decode("utf-8", "replace")
    marker = 'Exception in thread "main" java.lang.AssertionError' if lang == "java" else "AssertionError [ERR_ASSERTION]"
    frame = re.search(re.escape(test) + r":(\d+)", trace)
    return "assertion@" + frame[1] if frame and marker in trace else "error"


def probe(impl, driver, code, test_code, lang):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        write(root / impl, code)
        write(root / driver, test_code)
        issue = grade.build(root, lang)
        if issue:
            return "compile"
        first = one_call(root, driver, lang)
        second = one_call(root, driver, lang)
        return first if first == second else "unstable"


def run(src, task, lang):
    implementation, driver, _ = names(task, lang)
    program, tests = (src / implementation).read_text(), (src / driver).read_text()
    result = dict(files={k: sha((src / k).read_bytes()) for k in [implementation, driver]}, trials=[])
    result["control"] = probe(implementation, driver, program, tests, lang)
    if result["control"] != "pass":
        return result
    for line, column, old, new, code in changes(program):
        started = time.monotonic()
        response = probe(implementation, driver, code, tests, lang)
        trial = dict(line=line, column=column, old=old, new=new, response=response,
                     seconds=round(time.monotonic()-started, 3))
        if response == "pass":
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                write(root / implementation, code)
                seen = grade.behavior(root, task, lang)
                trial["challenge"] = {"correct": seen["passed"], "total": seen["total"], "error": seen["fatal"]}
                if seen["errors"]:
                    # A corpus index is reproducible and avoids copying long captures or stock histories.
                    by_size = min(seen["errors"].values(), key=lambda e: len(grade.compact(e["args"])))
                    trial["witness"] = by_size["index"]
                    trial["observed"] = by_size["observed"][:240]
        result["trials"].append(trial)
    assert all(sha((src / name).read_bytes()) == digest for name, digest in result["files"].items())
    return result


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("ids", nargs="*")
    ap.add_argument("--data", type=Path, default=Path.cwd())
    opts = ap.parse_args()
    os.environ.setdefault("JAVA_TOOL_OPTIONS", "-Xmx256m")
    os.environ.setdefault("NODE_OPTIONS", "--max-old-space-size=256")
    for row in plan():
        uid = row["run"]
        src, out = opts.data / "archive" / uid, opts.data / "boundaries" / (uid+".json")
        original = opts.data / "results" / (uid + ".json")
        if (opts.ids and uid not in opts.ids) or out.exists() or not original.exists():
            continue
        result = run(src, row["task"], row["language"])
        prior = json.loads(original.read_text())
        assert result["files"] == prior["files"]
        result["originalPassed"] = prior["behavior"]["passed"] == prior["behavior"]["total"]
        write(out, json.dumps(result, indent=2)+"\n")
        print(uid, result["control"], [(r["response"], r.get("witness")) for r in result["trials"]], flush=True)


if __name__ == "__main__":
    main()
