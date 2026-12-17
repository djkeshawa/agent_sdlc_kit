"""Follow-up paired stress tests. With --archive, execute trusted submissions only."""
import argparse
import random
from collections import Counter
from functools import lru_cache
from itertools import pairwise
from pathlib import Path
from unittest.mock import patch

import crosscheck
import grade
import integrity
from assignment import names
from corpus import packet
from prepare import TASKS, sha
from reference import MAX, answer
from tabulate import write_csv

PAIRS = 24


def histories(rng, index):
    ids = ["a", "A", "0", "00"] + [f"id{k}" for k in range(60)]
    remap = ["constructor", "toString", "n", "N"] + [f"{k:020}" for k in range(60)]
    shift = (2**31, 2**32, MAX)[index % 3] - (127 if index % 3 == 2 else 32)
    events, moved = [], []
    ttl = [rng.choice([1, 8, 32, 63, 64, 70, 127, 1000000]) for _ in ids]
    for t in range(128):
        i = t % 64
        a, b = i % 4, (i+1) % 4
        events.append(f"{t} H {ids[i]} {ttl[i]} {a} 1 {b} 1 {a} 2")
        moved.append(f"{shift+t} H {remap[i]} {ttl[i]} {b} 1 {a} 3")
        action = rng.choice(["C", "R"])
        j = rng.randrange(len(ids))
        events.append(f"{t} {action} {ids[j]}")
        moved.append(f"{shift+t} {action} {remap[j]}")
    stock = [rng.randint(12, 45) for _ in range(4)]
    return [stock, events], [stock, moved]


def assignments(rng, index):
    n, m = [(48, 48), (17, 48), (48, 15), (33, 34)][index % 4]
    costs = [[rng.choice([-1, -1, 0, 0, 1, 3, 4]) for _ in range(m)] for _ in range(n)]
    for row in costs:
        row[1] = -1
    for i in range(3):
        costs[i] = [-1] * (m-1) + [rng.randrange(5)]
    shift = MAX - 4
    return [costs], [[[x+shift if x >= 0 else x for x in row] for row in costs]]


def captures(rng, index):
    pieces = [packet("\ufeff\r\n\x00é🎯e\u0301@".encode()), b"@@00@1:\xff!", packet(b"\xed\xa0\x80"),
              packet(b"@0:,") + b"@1025@", packet(b"a"*1024), packet(rng.randbytes(index+1))]
    rng.shuffle(pieces)
    raw = b"".join(pieces) + b"@1024:unfinished"
    cuts = [0, *sorted([*range(100), *rng.choices(range(len(raw)+1), k=411)]), len(raw)]
    return [[list(raw)]], [[list(raw[a:b]) for a, b in pairwise(cuts)]]


@lru_cache(maxsize=3)
def examples(task):
    generate, check = {"leases": (histories, crosscheck.replay), "dispatch": (assignments, crosscheck.flow),
                       "frames": (captures, crosscheck.stream)}[task]
    cases = []
    rng = random.Random(70229)
    for k in range(PAIRS):
        base, transformed = generate(rng, k)
        expected = answer(task, base)
        assert expected is not None and base != transformed
        for kind, args in (("base", base), ("transformed", transformed)):
            assert answer(task, args) == check(*args) == expected, (task, k, kind)
            cases.append((kind, args, expected))
    return cases


def with_views(name, task, original=grade.expand):
    template = original(name, task)
    if name != "behavior.cjs" or task != "frames":
        return template
    marker = "Uint8Array.from(b)"
    assert template.count(marker) == 1
    return template.replace(marker, """a[0].length === 1 ? Uint8Array.from(b)
    : Uint8Array.from([64,48,58,44,...b,64,48,58,44]).subarray(4,4+b.length)""")


def replay(archive, rows):
    for uid, row in rows.items():
        task, lang = row["task"], row["language"]
        impl = archive / uid / names(task, lang)[0]
        assert not impl.is_symlink() and sha(impl.read_bytes()) == row["api_sha256"]
        with patch.object(grade, "panel", return_value=examples(task)), patch.object(grade, "expand", with_views):
            result = grade.behavior(impl.parent, task, lang)
        outcome = "error" if result["fatal"] else "wrong" if result["errors"] else "pass"
        first = min((v["index"] for v in result["errors"].values()), default="")
        scores = {k: passed for k, (passed, count) in result["groups"].items() if count == PAIRS}
        assert set(scores) == {"base", "transformed"}
        print(uid, outcome, scores, first, flush=True)
        yield dict(run=uid, outcome=outcome, **scores, first=first)


def validate(data, rows):
    values = integrity.keyed(data, "invariants", "run")
    assert set(values) == set(rows)
    for r in values.values():
        a, b = int(r["base"]), int(r["transformed"])
        assert 0 <= min(a, b) <= max(a, b) <= PAIRS
        assert r["outcome"] in ("pass", "wrong", "error")
        assert (a == b == PAIRS) == (r["outcome"] == "pass")
        if r["outcome"] == "wrong":
            assert 0 <= int(r["first"]) < 2*PAIRS
        else:
            assert not r["first"]
        if r["outcome"] == "error":
            assert a == b == 0
    print("Paired stress tests", Counter(r["outcome"] for r in values.values()),
          {k: sum(int(r[k]) for r in values.values()) for k in ("base", "transformed")}, "of", len(values)*PAIRS)


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--archive", type=Path)
    args.add_argument("--output", type=Path)
    args.add_argument("--data", type=Path, default=integrity.HERE)
    opts = args.parse_args()
    if not __debug__:
        raise RuntimeError("Enable assertions to check the references.")
    if bool(opts.archive) != bool(opts.output):
        args.error("supply both --archive and --output or neither")
    for family in TASKS:
        print(family, len(examples(family)), "reference answers agree", flush=True)
    if opts.archive:
        if opts.output.exists():
            args.error("choose a new output path")
        write_csv(opts.output, list(replay(opts.archive, integrity.inputs(opts.data))))
