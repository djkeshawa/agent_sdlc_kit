"""Pure reference functions and one deliberately wrong behavior at a time."""
from collections import Counter

MAX = (1 << 53) - 1
FAULTS = {
    "leases": ("late", "lazy", "retry", "basket", "reject", "conflict", "purchase", "double", "partial", "write"),
    "dispatch": ("greedy", "forbidden", "cardinality", "ties", "unmatched", "rounded", "narrow", "shape", "invalid", "write"),
    "frames": ("boundary", "leading", "limit", "resync", "truncated", "replace", "bom", "embedded", "precedence", "write"),
}


def leases(stock, commands, fault=""):
    # Keep the history. Recompute availability from the bookings, never a running counter.
    active = {}
    leaked = Counter()

    def free():
        res = [s - leaked[k] for k, s in enumerate(stock)]
        for state, _, _, basket in active.values():
            if state == "HELD" or state == "SOLD" and fault != "purchase":
                for k, qty in basket.items():
                    res[k] -= qty
        return res

    out = []
    for command in commands:
        stamp, op, *parts = command.split()
        t = int(stamp)
        if fault != "lazy" or op == "H":
            for item in active.values():
                if item[0] == "HELD" and t - item[1] >= item[2] + (fault == "late"):
                    item[0] = "EXPIRED"
        status = "STOCK"
        if op == "H":
            key, ttl, *pairs = parts
            ttl = int(ttl)
            basket = Counter()
            for k, qty in zip(pairs[::2], pairs[1::2], strict=True):
                if fault == "basket":
                    basket[int(k)] = int(qty)
                else:
                    basket[int(k)] += int(qty)
            old = active.get(key)
            if old and not (fault == "reject" and old[0] == "REJECTED"):
                if old[3] != basket or old[2] != ttl and fault != "conflict":
                    status = "CONFLICT"
                else:
                    status = old[0]
                    if fault == "retry":
                        old[1] = t
            else:
                available = free()
                enough = all(available[k] >= v for k, v in basket.items())
                status = "HELD" if enough else "REJECTED"
                active[key] = [status, t, ttl, basket]
                if fault == "partial" and not enough:
                    leaked.update({k: v for k, v in basket.items() if v <= available[k]})
        elif op in ("C", "R"):
            old = active.get(parts[0])
            if old and old[0] == "HELD":
                old[0] = "SOLD" if op == "C" else "RELEASED"
            elif old and old[0] == "RELEASED" and op == "R" and fault == "double":
                leaked.subtract(old[3])
            status = old[0] if old else "MISSING"
        out.append(status + "|" + ",".join(map(str, free())))
    return out


def minimize(a):
    """Rectangular Hungarian algorithm, with arbitrary precision integer potentials."""
    n, m = len(a), len(a[0])
    p, path = [0] * (m + 1), [0] * (m + 1)
    u, v = [0] * (n + 1), [0] * (m + 1)
    for row in range(1, n + 1):
        p[0] = row
        best, used = [None] * (m + 1), set()
        j = 0
        while p[j]:
            used.add(j)
            i = p[j]
            dest = None
            for k in range(1, m + 1):
                if k in used:
                    continue
                cost = a[i - 1][k - 1] - u[i] - v[k]
                if best[k] is None or cost < best[k]:
                    best[k], path[k] = cost, j
                if dest is None or best[k] < best[dest]:
                    dest = k
            delta = best[dest]
            for k in range(m + 1):
                if k in used:
                    u[p[k]] += delta
                    v[k] -= delta
                else:
                    best[k] -= delta
            j = dest
        while j:
            p[j], j = p[path[j]], path[j]
    result = [None] * n
    for col, job in enumerate(p):
        if col and job:
            result[job - 1] = col - 1
    return result


def dispatch(matrix, fault=""):
    if not isinstance(matrix, list) or len(matrix) > 48 or any(not isinstance(row, list) for row in matrix):
        raise ValueError()
    if not matrix:
        return []
    n, m = len(matrix), len(matrix[0])
    if m > 48 or any(len(row) != m for row in matrix):
        if fault == "shape":
            return [-1] * n
        raise ValueError()
    if any(type(x) is not int or not -1 <= x <= MAX for row in matrix for x in row):
        if fault == "invalid":
            return [-1] * n
        raise ValueError()
    if fault == "greedy":
        free = set(range(m))
        ans = []
        for row in matrix:
            j = min((k for k in free if row[k] != -1), key=lambda k: (row[k], k), default=-1)
            free.discard(j)
            ans.append(j)
        return ans
    # Each lexicographic digit has a place. The full tie term is less than one cost unit.
    unit = (m + 1) ** n
    missing = (MAX + 1) * (n + 1) if fault != "cardinality" else 1

    def edge(i, j, x):
        rank = j
        if j == m:
            x = missing
            if fault == "unmatched":
                rank = -1
        elif x < 0:
            x = 0 if fault == "forbidden" else 3 * missing
        elif fault == "narrow":
            x %= 1 << 32
        elif fault == "rounded" and x >= 1 << 52:
            x -= x % 2
        if fault == "ties" and j < m:
            rank = m - j - 1
        return x * unit + rank * (m + 1) ** (n - 1 - i)

    costs = [[edge(i, j, x) for j, x in enumerate(row)] + [edge(i, m, 0)] * n for i, row in enumerate(matrix)]
    return [c if c < m else -1 for c in minimize(costs)]


def frames(chunks, fault=""):
    if fault == "boundary":
        return [item for chunk in chunks for item in frames([chunk])]
    data = b"".join(bytes(part) for part in chunks)
    out = []
    pos = 0
    while (start := data.find(b"@", pos)) != -1:
        pos = start + 1
        size = 0
        first = pos
        while pos < len(data):
            c = data[pos]
            if c == 58 and pos > first:
                pos += 1
                end = pos + size
                if end >= len(data):
                    return out if fault == "truncated" else out + ["SHORT"]
                if fault == "embedded" and b"@" in data[pos:end]:
                    out.append("TRAILER")
                    break
                try:
                    payload = data[pos:end].decode("utf-8-sig" if fault == "bom" else "utf-8",
                                                    errors="replace" if fault == "replace" else "strict")
                    status = "OK:" + payload
                except UnicodeDecodeError:
                    status = "UTF8"
                if data[end] == 44:
                    out.append(status)
                    pos = end + 1
                else:
                    out.append(status if fault == "precedence" and status == "UTF8" else "TRAILER")
                    pos = end + (data[end] != 64 or fault == "resync")
                break
            size = 10 * size + c - 48
            if (not 48 <= c <= 57 or size > 1024 - (fault == "limit")
                    or pos > first and data[first] == 48 and fault != "leading"):
                out.append("HEADER")
                pos += c != 64 or fault == "resync"
                break
            pos += 1
        else:
            if fault != "truncated":
                out.append("SHORT")
            break
    return out


def answer(task, args, fault=""):
    try:
        return {"leases": leases, "dispatch": dispatch, "frames": frames}[task](*args, fault=fault)
    except ValueError:
        if task != "dispatch":
            raise
        return None   # specified rejection
