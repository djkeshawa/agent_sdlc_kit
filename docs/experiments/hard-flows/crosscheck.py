"""Independent checks for generated answers. Run before and after the trial."""
import codecs
from collections import Counter

from corpus import brute, cases
from reference import FAULTS


def replay(stock, commands):
    stock, state, seen, expires = stock[:], {}, {}, {}
    outputs = []
    for line in commands:
        t, verb, *fields = line.split()
        for k, deadline in list(expires.items()):
            if int(t) >= deadline:
                for i, q in enumerate(seen[k][1]):
                    stock[i] += q
                state[k] = "EXPIRED"
                del expires[k]
        tag = "STOCK"
        if fields:
            name = fields[0]
            tag = state.get(name, "MISSING")
            if verb == "H":
                recipe = [0] * len(stock)
                for j in range(2, len(fields), 2):
                    recipe[int(fields[j])] += int(fields[j+1])
                if name in seen:
                    if seen[name] != (fields[1], recipe):
                        tag = "CONFLICT"
                else:
                    seen[name] = (fields[1], recipe)
                    if any(x > stock[i] for i, x in enumerate(recipe)):
                        tag = "REJECTED"
                    else:
                        for i, x in enumerate(recipe):
                            stock[i] -= x
                        expires[name] = int(t) + int(fields[1])
                        tag = "HELD"
                    state[name] = tag
            elif tag == "HELD":
                del expires[name]
                tag = "SOLD" if verb == "C" else "RELEASED"
                if verb == "R":
                    for i, x in enumerate(seen[name][1]):
                        stock[i] += x
                state[name] = tag
        outputs.append(tag + "|" + ",".join(map(str, stock)))
    return outputs


def stream(chunks):
    # No concatenation. Each state processes exactly one byte.
    outputs, mode, header, body = [], "idle", "", bytearray()
    for chunk in chunks:
        for b in chunk:
            if mode == "body":
                body.append(b)
                if len(body) == int(header):
                    mode = "trailer"
                continue
            if mode == "trailer":
                if b != 44:
                    outputs.append("TRAILER")
                else:
                    try:
                        outputs.append("OK:" + codecs.decode(bytes(body), "utf8", "strict"))
                    except UnicodeError:
                        outputs.append("UTF8")
            elif mode == "header":
                if b == 58 and header:
                    body = bytearray()
                    mode = "trailer" if header == "0" else "body"
                    continue
                if chr(b) in "0123456789" and header != "0" and int(header + chr(b)) <= 1024:
                    header += chr(b)
                    continue
                outputs.append("HEADER")
            mode, header = ("header" if b == 64 else "idle"), ""
    if mode != "idle":
        outputs.append("SHORT")
    return outputs


def flow(matrix):
    # Successive shortest augmenting paths. Optimize a tuple (sum, assignment digits)
    # with no dummy edges. This cross-checks the weighted Hungarian oracle at full size.
    n, m = len(matrix), len(matrix[0])
    match, owner = [-1] * n, [-1] * m
    for _ in range(min(n, m)):
        row = {i: (0, 0) for i in range(n) if match[i] < 0}
        col, prev = {}, {}
        for _ in range(n + 1):
            progress = False
            for i in list(row):
                for j, price in enumerate(matrix[i]):
                    if j == match[i] or price < 0:
                        continue
                    key = row[i][0] + price, row[i][1] + ((j-m) << (6 * (n-i)))
                    if j in col and col[j] <= key:
                        continue
                    prev[j], col[j] = i, key
                    k = owner[j]
                    if k >= 0:
                        row[k] = key[0] - matrix[k][j], key[1] - ((j-m) << (6 * (n-k)))
                        progress = True
            if not progress:
                break
        j = min((k for k in col if owner[k] < 0), key=col.get, default=-1)
        if j < 0:
            break
        while j >= 0:
            i = prev[j]
            owner[j], match[i], j = i, j, match[i]
    return match


def main():
    for task in FAULTS:
        group = Counter()
        for kind, args, value in cases(task, "java"):
            if task == "frames":
                checked = stream(*args)
            elif task == "leases":
                checked = replay(*args)
            elif kind == "invalid":
                checked = None
            else:
                checked = flow(*args) if kind == "scale" else brute(*args)
            assert checked == value, (task, kind, args, value, checked)
            group[kind] += 1
        print(task, sum(group.values()), "agree", dict(group), flush=True)


if __name__ == "__main__":
    main()
