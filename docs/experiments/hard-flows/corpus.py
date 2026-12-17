"""Deterministic, public-contract-only examples. No candidate code or workflow inputs."""
import hashlib
import itertools
import json
import random
from collections import Counter

from reference import FAULTS, MAX, answer


def histories():
    h = "0 H a 2 0 1"
    for events in (
        [], [h, "2 C a"], [h, "2 Q"], [h, "1 H a 2 0 1", "2 Q"],
        ["0 H a 1 0 1 0 1"], [h, "0 H b 2 0 1", "2 H b 2 0 1"],
        [h, "1 H a 3 0 1"], [h, "0 C a"], [h, "1 R a", "1 R a"],
        ["0 H a 2 0 1 1 2"], [h, "0 H a 2 0 2", "1 C a", "2 R a", "4 H a 2 0 1"],
        [h, "0 R a", "0 H a 2 0 1", "1 H a 2 1 1"], ["1 C a", "1 R a", "1 H a 1 0 1", "1 R a"],
        ["1 H A 1 0 1 1 1", "2 H b 1 0 1 1 1", "2 C A", "3 Q"]):
        yield "lifecycle", [[1, 1], events]
    for name in ("constructor", "a", "A", "0", "toString", "hasOwnProperty", "x" * 20):
        yield "identity", [[3, 2, 7], [f"0 H {name} 8 2 2 1 1 2 4", f"1 H {name} 8 1 1 2 6",
                                      f"3 H {name} 8 1 1", f"4 C {name}", f"9 R {name}"]]
    for a, b, c in itertools.product(("Q", "H a 1 0 1", "C a", "R a", "H b 2 0 1", "H a 2 0 1", "C b", "R b"), repeat=3):
        yield "exhaustive", [[1], ["0 " + a, "0 " + b, "1 " + c]]
    for t in (0, 2**31 - 1, 2**32 - 1, MAX - 3):
        yield "time", [[1], [f"{t} H y 3 0 1", f"{t+2} Q", f"{t+3} H z 1000000 0 1", f"{t+3} C z"]]
    yield "scale", [[1000000] * 32, [f"{i} H r{i} 31 " + " ".join(f"{j} 1" for j in range(32)) for i in range(512)]]
    rng = random.Random(487517)
    for _ in range(480):
        stock = [rng.randrange(10) for _ in range(rng.randint(1, 6))]
        commands, recipes, t = [], {}, 0
        for _ in range(rng.randint(8, 48)):
            t += rng.choice([0, 0, 1, 2, 4])
            k = rng.choice(["a", "A", "b2", "0", "9", "Z", "toString"])
            op = rng.choice(["H", "H", "H", "R", "C", "Q"])
            if op == "H":
                qty = [(rng.randrange(len(stock)), rng.randrange(1, 5)) for _ in range(rng.randint(1, 4))]
                ttl = rng.randrange(1, 12)
                if k in recipes and rng.random() < .65:
                    ttl, qty = recipes[k]
                    qty = list(reversed(qty))
                recipes.setdefault(k, (ttl, qty))
                commands.append(f"{t} H {k} {ttl} " + " ".join(f"{sku} {q}" for sku, q in qty))
            else:
                commands.append(f"{t} {op}" + (" " + k if op != "Q" else ""))
        yield "mixed", [stock, commands]


def matrices():
    for a in ([], [[]], [[], []], [[1, 2], [1, -1]], [[-1]], [[7]], [[4, 4], [4, 4]], [[4], [4]],
              [[MAX, MAX - 1], [MAX, MAX]], [[2**32, 1]], [[0, -1], [-1, -1]], [[0] * 48], [[0]] * 48):
        yield "examples", [a]
    for a in (None, [None], [[0], None], [[1], []], [[], [1]], [[-2]], [[-(2**63)]], [[MAX + 1]],
              [[2**63 - 1]], [[0]] * 49, [[0] * 49], [[]] * 49, [[0], [1, 2]], [[-1], [MAX + 99]]):
        yield "invalid", [a]
    for n, m in ((2, 3), (3, 2)):
        for flat in itertools.product((-1, 0, 2), repeat=n*m):
            yield "exhaustive", [[list(flat[i:i+m]) for i in range(0, n*m, m)]]
    rng = random.Random(497517)
    for _ in range(300):
        n, m = rng.randint(1, 7), rng.randint(1, 7)
        yield "exact", [[[rng.choice((-1, -1, 0, 1, 2, 2**32 + 1, MAX, MAX-1, MAX-2)) for _ in range(m)] for _ in range(n)]]
    for n, m in ((12, 15), (17, 13), (32, 32), (48, 48), (45, 48), (48, 35)):
        yield "scale", [[[MAX] * m for _ in range(n)]]
        yield "scale", [[[MAX - (int(j == (i+1) % m)) for j in range(m)] for i in range(n)]]
        yield "scale", [[[rng.choice([-1, -1, 0, 500, MAX - rng.randint(0, 9)]) for _ in range(m)] for _ in range(n)]]
        yield "scale", [[[0 if j == 0 or j == (i+1) % m else -1 for j in range(m)] for i in range(n)]]


def packet(b):
    return b"@" + str(len(b)).encode() + b":" + b + b","


def captures():
    for p in (b"@", b"@00:,", b"@1:a@1:x,", b"@@0:,", b"@1:\xff!", packet(b"") + b"@",
              b"@1025", b"@00000000", b"@1024:pending", b"@\x00@2:ax,", b"@3:\xed\xa0\x80,",
              packet(b"\xef\xbb\xbf"), packet(b"@x,"), packet(b"\xc0\x80"), packet(b"a"*1024),
              packet(b"\xef\xbf\xbd"), packet("🍵汉字é\u0000".encode()), b"@1:\x80", b"@2:\xc2@,"):
        for i in sorted({0, 1, len(p)//2, len(p) - 1, len(p)}):
            yield "splits", [[list(p[:i]), [], list(p[i:])]]
    for length in range(5):
        for row in itertools.product(b"@01:,\xffx", repeat=length):
            yield "exhaustive", [[list(row)]]
    for i in range(256):
        yield "octets", [[list(packet(bytes([i])) + packet(bytes([i, 0xbf])) + packet(b"\xf4" + bytes([i, 0x80, 0x80])))]]
    yield "scale", [[[0] * 127 + [64] for _ in range(512)]]
    yield "scale", [[list(packet(b"") * 16384)]]
    rng = random.Random(507517)
    pieces = [packet(p) for p in [b"", b"\xc2", b"\xff", b"@0:,", b"\x00\n\r,", "👍🏾".encode(), b"\xef\xbb\xbf!", b"\xf4\x90\x80\x80"]]
    pieces += [b"x", b"@@", b"@", b"@:a", b"@9999", b":", b"@-2:,", b"@1:\xc3@", b"@3:abc", b"@2:,", b"@01:x,"]
    for _ in range(460):
        d = b"".join(rng.choice(pieces) for _ in range(rng.randint(2, 22)))
        cuts = sorted(rng.choices(range(len(d)+1), k=rng.randint(1, 16)))
        yield "mixed", [[list(d[left:right]) for left, right in zip([0] + cuts, cuts + [len(d)], strict=True)]]


def cases(task, language):
    seen = set()
    for category, args in {"dispatch": matrices, "leases": histories, "frames": captures}[task]():
        key = json.dumps(args, separators=(",", ":"))
        if key not in seen:
            seen.add(key)
            yield category, args, answer(task, args)
    if task == "dispatch" and language == "js":
        for item in (True, "0", 1, {}, [1], ["a"], [[0.5]], [[True]], [["2"]], [[None]], [[{}]]):
            yield "types", [item], None


def brute(matrix):
    # Separate from the weighted matching construction. Enumerate all legal partial assignments.
    n, m = len(matrix), len(matrix[0]) if matrix else 0
    best = (0, 0, [m] * n)  # Leaving every job unmatched is always feasible.

    def visit(i, busy, cost, vector):
        nonlocal best
        if i == n:
            key = (-len(busy), cost, vector)
            if key < best:
                best = key
            return
        for j, x in enumerate(matrix[i]):
            if x >= 0 and j not in busy:
                visit(i+1, busy | {j}, cost+x, vector+[j])
        visit(i+1, busy, cost, vector+[m])
    visit(0, set(), 0, [])
    return [-1 if k == m else k for k in best[2]]


def check():
    for family in FAULTS:
        witnesses, counts, digest = {}, Counter(), hashlib.sha256()
        for number, (kind, args, result) in enumerate(cases(family, "java")):
            if family == "dispatch" and result is not None and kind != "scale":
                assert brute(args[0]) == result
            counts[kind] += 1
            digest.update(json.dumps([kind, args, result], separators=(",", ":")).encode())
            for fault in FAULTS[family]:
                if fault == "write" or fault in witnesses:
                    continue
                if answer(family, args, fault) != result:
                    witnesses[fault] = number
        assert len(witnesses) == 9, (family, witnesses)
        print(family, sum(counts.values()), dict(counts), digest.hexdigest(), witnesses)


if __name__ == "__main__":
    check()
