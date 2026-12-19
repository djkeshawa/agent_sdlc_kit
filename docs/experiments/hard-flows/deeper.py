"""Out-of-panel regression models. Not used to choose the extra reviewer cases."""
import argparse
import json
import re
import tempfile
import unicodedata
from pathlib import Path
from unittest.mock import patch

import grade
from assignment import names
from controls import vectors
from prepare import TASKS, plan, write
from reference import MAX, answer, dispatch, frames, leases

EXTRA = {
    "leases": ("time32", "caseFold", "reuse", "batched", "order", "expiredConflict"),
    "dispatch": ("limit32", "zeroWidth", "floatSum", "saturate", "backward", "rowShift"),
    "frames": ("segmentUtf8", "lineEndings", "nul", "normalize", "surrogate", "emptyStop"),
}
# Minimum positive examples. Confirm each is a semantic difference using executable controls.
EXAMPLES = {
    "leases": [
        [[1], ["2147483647 H A 1 0 1", "2147483648 C A"]],
        [[1], ["1 H a 1 0 1", "1 C A"]],
        [[2], ["0 H x 2 0 1", "1 R x", "2 H x 2 0 1"]],
        [[1], ["0 Q", "0 H x 5 0 1"]],
        [[1, 1], ["1 H x 2 0 1 1 1", "2 H x 2 1 1 0 1"]],
        [[1], ["0 H x 1 0 1", "2 H x 2 0 1"]],
    ],
    "dispatch": [
        [[[1] * 32 + [0]]], [[[], []]], [[[MAX, MAX - 1], [MAX - 1, MAX - 1]]], [[[2**31, 2**31 - 1]]],
        [[[1, 1], [1, 1]]], [[[7], [1]]],
    ],
    "frames": [
        [[list(b"@2:\xc3"), list(b"\xa9,")]], [[list(b"@2:\r\n,")]], [[list(b"@1:\x00,")]],
        [[list(b"@3:e\xcc\x81,")]], [[list(b"@3:\xed\xa0\x80,")]], [[[], list(b"@0:,")]],
    ],
}


def reservation_fault(stock, events, fault):
    if fault in ("time32", "caseFold"):
        normalized = []
        for event in events:
            parts = event.split()
            if fault == "caseFold" and len(parts) > 2:
                parts[2] = parts[2].lower()
            elif fault == "time32":
                parts[0] = str(int(parts[0]) % (1 << 31))
            normalized.append(" ".join(parts))
        return leases(stock, normalized)
    result = leases(stock, events)
    if fault == "batched":
        end = {line.split()[0]: out.split("|")[1] for line, out in zip(events, result, strict=True)}
        return [out.split("|")[0] + "|" + end[line.split()[0]] for line, out in zip(events, result, strict=True)]
    prior, changed, expiry, modified = {}, {}, {}, []
    for i, event in enumerate(events):
        t, op, *args = event.split()
        if not args:
            modified.append(event)
            continue
        name = args[0]
        status, free = result[i].split("|")
        if op == "H":
            if name not in prior:
                prior[name] = args[1:]
                if status == "HELD":
                    expiry[name] = int(t) + int(args[1])
            elif fault == "order" and status != "CONFLICT" and args[1:] != prior[name]:
                result[i] = "CONFLICT|" + free
            elif fault == "expiredConflict" and status == "CONFLICT" and name in expiry and int(t) >= expiry[name]:
                result[i] = "EXPIRED|" + free
            elif fault == "reuse" and status == "RELEASED" and name not in changed:
                changed[name] = "_" + name
        elif status in ("RELEASED", "SOLD"):
            expiry.pop(name, None)
        modified.append(" ".join([t, op, changed.get(name, name)] + args[1:]))
    return leases(stock, modified) if changed else result


def assignment_fault(matrix, fault):
    if not matrix:
        return dispatch(matrix)
    n, m = len(matrix), len(matrix[0])
    if fault == "limit32":
        return dispatch([row[:32] for row in matrix])
    if fault == "zeroWidth" and not m:
        return []
    if fault == "floatSum" and n == m == 2 and all(x >= 0 for row in matrix for x in row):
        plus = float(matrix[0][0]) + matrix[1][1]
        minus = float(matrix[0][1]) + matrix[1][0]
        return [0, 1] if plus <= minus else [1, 0]
    if fault == "saturate":
        return dispatch([[min(x, 2**31-1) for x in row] for row in matrix])
    if fault == "backward":
        return dispatch(matrix[::-1])[::-1]
    if fault == "rowShift":
        minima = [min((x for x in row if x >= 0), default=0) for row in matrix]
        return dispatch([[x - minima[i] if x >= 0 else -1 for x in row] for i, row in enumerate(matrix)])
    return dispatch(matrix)


def frame_fault(chunks, fault):
    parts = list(map(bytes, chunks))
    if fault == "segmentUtf8":
        return frames([p.decode("utf8", "replace").encode() for p in parts])
    if fault == "emptyStop":
        return frames(parts[:parts.index(b"")] if b"" in parts else parts)
    buf = b"".join(parts)
    if fault == "lineEndings":
        buf = buf.replace(b"\r\n", b"\n")
    if fault == "nul":
        buf = buf.partition(b"\x00")[0]
    if fault == "surrogate":
        buf = re.sub(b"\xed[\xa0-\xbf][\x80-\xbf]", b"\xef\xbf\xbd", buf)
    results = frames([buf])
    return [unicodedata.normalize("NFC", s) for s in results] if fault == "normalize" else results


def injected(task, args, fault):
    if not fault:
        return answer(task, args)
    if fault not in EXTRA[task]:
        raise ValueError(fault)
    if task == "dispatch":
        if answer(task, args) is None:
            return None
        return assignment_fault(args[0], fault)
    if task == "leases":
        return reservation_fault(*args, fault)
    return frame_fault(args[0], fault)


def trial(task, lang, text):
    impl, test, _ = names(task, lang)
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        write(root / impl, grade.expand("Reference.java" if lang == "java" else "reference.cjs", task))
        write(root / test, text)
        issue = grade.build(root, lang)
        if issue:
            return {"control": ["compile", 0, issue], "faults": {}}
        with patch.object(grade, "answer", injected):
            control = grade.evaluate_driver(root, lang, task, test, "")
            faults = {f: grade.evaluate_driver(root, lang, task, test, f) for f in EXTRA[task]}
        return {"control": control, "faults": faults}


def verify():
    for task, flags in EXTRA.items():
        examples = []
        for flag, args in zip(flags, EXAMPLES[task], strict=True):
            correct = answer(task, args)
            assert correct != injected(task, args, flag), (task, flag, args)
            examples.append((args, correct))
        for lang in ("java", "js"):
            result = trial(task, lang, vectors(task, lang, examples))
            assert result["control"][0] == "pass"
            assert all(v[0] == "assertion" for v in result["faults"].values()), result
            print(task, lang, "six witnessed", flush=True)


def run(folder):
    choices = json.loads((folder / "choices.json").read_text())
    for task in TASKS:
        for label in ("owner", "selected"):
            for lang in ("java", "js"):
                test = names(task, lang)[1]
                p = folder / "reviewer" / task / label
                results = trial(task, lang, (p / test).read_text())
                assert results["control"][0] == "pass" and task in choices
                write(p / (lang + ".json"), json.dumps(results, indent=2)+"\n")
    for row in plan():
        task, lang, uid = row["task"], row["language"], row["run"]
        path = folder / "archive" / uid / names(task, lang)[1]
        out = folder / "additional" / (uid + ".json")
        if path.is_file() and not out.exists():
            data = trial(task, lang, path.read_text())
            write(out, json.dumps(data, indent=2)+"\n")
            print(uid, data["control"][:2], [k for k, v in data["faults"].items() if v[0] != "assertion"], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", type=Path, default=Path.cwd())
    parser.add_argument("--verify", action="store_true")
    args = parser.parse_args()
    if args.verify:
        verify()
    else:
        run(args.data)
