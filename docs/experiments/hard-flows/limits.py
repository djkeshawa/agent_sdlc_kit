"""Run fixed upper-bound cases in fresh runtimes, one at a time. See LIMITS.md."""
import argparse
import json
import random
import shutil
import subprocess
import tempfile
from functools import lru_cache
from pathlib import Path
from statistics import median

import crosscheck
import grade
from assignment import HERE, METHOD, names
from corpus import packet
from prepare import TASKS, plan, sha, write
from reference import MAX, answer


def samples(task):
    if task == "leases":
        basket = " ".join(f"{i} 1" for i in range(32))
        yield "live", [[1000000]*32, [f"0 H {i:020} 1000000 {basket}" for i in range(512)]]
        wave = [f"{i} H v{i} {256-i} 0 1" for i in range(256)]
        yield "wave", [[256], wave + [f"256 H x{i} 1 0 2" for i in range(256)]]
        retries = [f"{MAX-1} H a{i} 2 1 1 1 1" for i in range(256)]
        yield "conflict", [[1, 512], retries + [f"{MAX} H a{i} 2 1 {2+i%2}" for i in range(256)]]
    elif task == "dispatch":
        yield "dense", [[[MAX - ((i+j) % 3 == 2) for j in range(48)] for i in range(48)]]
        yield "chain", [[[MAX if j == (i+1) % 48 else 0 if i == j < 47 else -1 for j in range(48)] for i in range(48)]]
        yield "rectangular", [[[MAX - (i*j % 7) if j % 4 and i % 7 else -1 for j in range(41)] for i in range(48)]]
    else:
        for kind, part in [("markers", b"@"), ("unicode", packet("e\u0301\0🐈,\ufeff".encode())),
                           ("recovery", b"@@1025@2:\xc3\x80@0:,@3:\xed\xa0\x80,@0:@1:?,")]:
            data = (part * (65536 // len(part)+1))[:65536]
            yield kind, [[list(data[i:i+128]) for i in range(0, 65536, 128)]]


@lru_cache(maxsize=3)
def checked(task):
    check = {"leases": crosscheck.replay, "frames": crosscheck.stream, "dispatch": crosscheck.flow}[task]
    cases = []
    for name, args in samples(task):
        expected = answer(task, args)
        assert check(*args) == expected
        cases.append((name, args, expected))
    assert len(cases) == 3
    return cases


def measure(work, project, task, lang):
    inputs = checked(task)
    implementation = names(task, lang)[0]
    shutil.copyfile(project / implementation, work / implementation)
    file = "Timing.java" if lang == "java" else "timing.cjs"
    template = (HERE / (file+".in")).read_text()
    code = template.replace("@CALL@", grade.CALL[task]).replace("@TASK@", task).replace("@METHOD@", METHOD[task])
    write(work / file, code)
    if lang == "java":
        write(work / "Behavior.java", grade.expand("Behavior.java", task))
    issue = grade.build(work, lang)
    if issue:
        return {"failure": "compilation"}
    cmd = grade.command(file, lang)
    cmd.insert(1, "-Xmx256m" if lang == "java" else "--max-old-space-size=256")
    raw = "".join(grade.wire(task, lang, args)+"\n" for _, args, _ in inputs)
    try:
        result = subprocess.run(cmd, cwd=work, input=raw.encode(), capture_output=True, timeout=45)
    except subprocess.TimeoutExpired:
        return {"failure": "timeout"}
    if result.returncode:
        return {"failure": "runtime", "detail": result.stderr.decode("utf-8", "replace")[:240]}
    lines = result.stdout.decode().rstrip("\n").split("\n")
    assert len(lines) == 2*len(inputs)
    trials = {}
    for i, (name, _, expected) in enumerate(inputs):
        timings = json.loads(lines[2*i+1])
        assert len(timings) == 11 and min(timings) > 0 and lines[2*i].startswith("::")
        ok = grade.compare(task, lang, lines[2*i][2:], expected)
        trials[name] = {"correct": ok, "median_ns": median(timings), "ns": timings}
    return {"trials": trials}


def run(base, preview):
    order = plan()
    if preview:
        order = order[:6]
    random.Random(70077).shuffle(order)
    for repeat, assignments in enumerate((order, order[::-1]), 1):
        for i, r in enumerate(assignments):
            task, lang, uid = (r[k] for k in ("task", "language", "run"))
            dest = base / ("dry-limits" if preview else "limits") / f"{uid}-{repeat}.json"
            if dest.is_file():
                continue
            program = base / "archive" / uid
            impl = names(task, lang)[0]
            expected = json.loads((base / "results" / (uid+".json")).read_text())["files"][impl]
            assert expected == sha((program / impl).read_bytes())
            with tempfile.TemporaryDirectory() as folder:
                data = measure(Path(folder), program, task, lang)
            data.update(run=uid, repeat=repeat, position=i+1, sha=expected)
            write(dest, json.dumps(data, indent=2)+"\n")
            print(uid, repeat, data.get("failure"), [(k, v["correct"], v["median_ns"]) for k, v in data.get("trials", {}).items()], flush=True)


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("--preview", action="store_true")
    args.add_argument("--check", action="store_true")
    opts = args.parse_args()
    if opts.check:
        for name in TASKS:
            print(name, [k for k, _, _ in checked(name)])
    else:
        run(Path.cwd(), opts.preview)
