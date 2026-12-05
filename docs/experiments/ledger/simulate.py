#!/usr/bin/env python3
"""Simulates the ledger of proposal 02, section 6.6, and checks each number the section states.

    nice -n 19 python3 docs/experiments/ledger/simulate.py            (everything, about a minute)
    python3 docs/experiments/ledger/simulate.py --check               (the exact arithmetic only)

The exact results (the table, the old streak rule, the 9.9% bound and the update rules) are
compared with the plan; a difference ends with exit code 1. The Monte Carlo results are printed
with their sampling error and are not compared. The same seed gives the same output.
Python 3 and its standard library only. The results are read in docs/experiments/ledger.md."""
import argparse
import heapq
import math
import random
import statistics
import sys

LN20 = math.log(20)
LN5 = math.log(5)
LEVELS = (1.0, 1 / 2, 1 / 4, 1 / 10)
PLAN_TABLE = {0.10: (36, 55, 73), 0.05: (73, 112, 151), 0.02: (185, 285, 384)}
EXACT_LIMIT = 100000


def clean_step(p2):
    p1 = p2 / 5
    return math.log((1 - p1) / (1 - p2))


class Ledger:
    """The procedure of section 6.6 for one class.

    demote="each": every finding that leaves the sum below zero lowers the level by one.
    demote="cross": only a finding that takes the sum from zero or above to below zero does."""

    def __init__(self, p2=0.05, demote="each"):
        self.clean = clean_step(p2)
        self.sum = 0.0
        self.level = 0
        self.demote = demote

    @property
    def fraction(self):
        return LEVELS[self.level]

    def review(self, finding):
        if finding:
            before = self.sum
            self.sum -= LN5
            if self.sum < 0 and self.level > 0 and (self.demote == "each" or before >= 0):
                self.level -= 1
        else:
            self.sum += self.clean
            if self.sum >= LN20 and self.level < len(LEVELS) - 1:
                self.sum -= LN20
                self.level += 1
        return self.level


# ---- exact arithmetic --------------------------------------------------------------------------

def cleans_until(led, level):
    """Clean reviews until the class is at `level`; None when it is not there after EXACT_LIMIT."""
    for n in range(EXACT_LIMIT + 1):
        if led.level == level:
            return n
        led.review(False)
    return None


def reviews_to_move(p2, findings, ledger=Ledger):
    """Clean reviews a new class needs to move one level when it also has `findings` findings."""
    led = ledger(p2)
    for _ in range(findings):
        led.review(True)
    return cleans_until(led, 1)


def promotions_at(p2, count, ledger=Ledger):
    """The review numbers of the first `count` promotions of a class with only clean reviews,
    as far as they come within EXACT_LIMIT reviews."""
    led, at = ledger(p2), []
    for n in range(1, EXACT_LIMIT + 1):
        if len(at) == count:
            break
        if led.level != led.review(False):
            at.append(n)
    return at


def streak_mean(q, n):
    """Expected number of reviews until n clean reviews in a row, each clean with chance q."""
    return (1 - q ** n) / ((1 - q) * q ** n)


def zero_finding_bound(n, confidence=0.95):
    """The upper bound on a rate after n reviews without a finding."""
    return 1 - (1 - confidence) ** (1 / n)


class Checks:
    def __init__(self):
        self.failed = 0

    def same(self, what, got, want):
        ok = got == want
        self.failed += not ok
        print("  %-4s %s: %s%s" % ("OK" if ok else "DIFF", what, got, "" if ok else " (plan or rule: %s)" % (want,)))


def exact(checks, ledger=Ledger):
    print("1. Clean reviews to move one level (section 6.6, the table). Exact, no sampling.")
    print("   Each finding comes first; then clean reviews until the level changes.")
    for p2, plan in PLAN_TABLE.items():
        led = [reviews_to_move(p2, k, ledger) for k in range(3)]
        formula = [math.ceil((LN20 + k * LN5) / clean_step(p2)) for k in range(3)]
        checks.same("p2 %4.0f%%, with 0, 1, 2 findings" % (p2 * 100), tuple(led), plan)
        checks.same("p2 %4.0f%%, the formula ceil((ln 20 + k ln 5) / clean step)" % (p2 * 100), tuple(formula), plan)

    print("   The update rules, on the ledger itself:")
    # a finding is never forgotten: a finding late in the run costs the same as one at the start
    p2 = 0.05
    led = ledger(p2)
    for _ in range(72):
        led.review(False)
    led.review(True)
    n = cleans_until(led, 1)
    checks.same("a finding after 72 clean reviews: further clean reviews to move (5%)", None if n is None else 72 + n, PLAN_TABLE[p2][1])
    led = ledger(p2)
    led.review(True)
    for _ in range(500):
        led.review(False)
    checks.same("the sum after 1 finding and 500 clean reviews is 500 steps - ln 5 - ln 20 per promotion",
                round(led.sum, 9), round(500 * clean_step(p2) - LN5 - led.level * LN20, 9))
    # the remainder carries over: at 10% the second and third promotions come one review earlier than with a reset
    checks.same("promotions with only clean reviews at p2 10% (remainder carries over)", promotions_at(0.10, 3, ledger), [36, 71, 106])
    # never zero
    led = ledger(0.05)
    for _ in range(10000):
        led.review(False)
    checks.same("the level after 10000 clean reviews", led.fraction, 1 / 10)
    # demotion below zero, and the sum is not reset
    led = ledger(0.10)
    for _ in range(36):
        led.review(False)
    rest = led.sum
    led.review(True)
    checks.same("one finding just after the first promotion at 10%: the level", led.fraction, 1.0)
    checks.same("  and the sum (remainder - ln 5, not reset)", round(led.sum, 12), round(rest - LN5, 12))
    # one level back, also from the lower levels: at 10% the remainder after each promotion is below ln 5
    for level in (2, 3):
        led = ledger(0.10)
        reached = cleans_until(led, level)
        rest = led.sum
        led.review(True)
        checks.same("one finding just after reaching %s at 10%%: the level" % ("1/4", "1/10")[level - 2],
                    "never reached" if reached is None else led.fraction, LEVELS[level - 1])
        checks.same("  and the sum (remainder - ln 5, not reset)", round(led.sum, 12), round(rest - LN5, 12))
    led = ledger(0.10)
    for _ in range(71 + 20):
        led.review(False)
    led.review(True)
    checks.same("one finding at 1/4 with the sum still above ln 5: no demotion", led.fraction, 1 / 4)
    led = ledger(0.05)
    for _ in range(5):
        led.review(True)
    checks.same("findings at 100%: the level stays at 100%", led.fraction, 1.0)

    print()
    print("2. The old rule: 59 clean reviews in a row, restarted after a finding.")
    mean = streak_mean(0.95, 59)
    print("   Expected reviews to reach 59 in a row at a true finding rate of 5%%: %.2f" % mean)
    checks.same("rounded (plan: about 392)", round(mean), 392)

    print()
    print("3. What 59 clean reviews bound.")
    found = zero_finding_bound(59)
    print("   95%% bound on the finding rate after 59 clean reviews: %.4f%%" % (found * 100))
    print("   The defect rate, when reviewers catch half: %.4f%%" % (found / 0.5 * 100))
    checks.same("the defect-rate bound, one decimal (plan: near 9.9%)", round(found / 0.5 * 100, 1), 9.9)


# ---- Monte Carlo -------------------------------------------------------------------------------

def gap(rng, p):
    """Clean reviews before the next finding at a finding rate p (geometric)."""
    if p <= 0:
        return math.inf
    if p >= 1:
        return 0
    return int(math.log(1 - rng.random()) / math.log(1 - p))


def streak_runs(rng, q, n, runs):
    out = []
    for _ in range(runs):
        reviews = 0
        while True:
            k = gap(rng, 1 - q)
            if k >= n:
                out.append(reviews + n)
                break
            reviews += k + 1
    return out


def first_promotion(rng, p, p2, horizon, floor=-40.0):
    """Review number of the first promotion of a class at 100% with an independent finding rate p,
    or None when there is none within the horizon. Below `floor` the run stops: for p >= p2 the
    chance of still reaching ln 20 from there is at most exp(floor) / 20 (Ville's inequality)."""
    step, s, n = clean_step(p2), 0.0, 0
    while n < horizon:
        k = gap(rng, p)
        need = math.ceil((LN20 - s) / step)
        if need <= k:
            return n + need if n + need <= horizon else None
        s += k * step - LN5
        n += k + 1
        if s < floor:
            return None
    return None


def burst_promotion(rng, p2, calm, burst, rate_calm, rate_burst, horizon, start_burst=0.0):
    """As first_promotion, with the finding rate switching between a calm and a burst rate.
    The stretches have geometric lengths with the given means. A run starts in a burst with
    chance start_burst, else in a calm stretch."""
    step, s, n, in_burst = clean_step(p2), 0.0, 0, rng.random() < start_burst if start_burst else False
    while n < horizon:
        mean = burst if in_burst else calm
        p = rate_burst if in_burst else rate_calm
        left = 1 + gap(rng, 1 / mean)
        while left > 0 and n < horizon:
            k = gap(rng, p)
            if k >= left:
                need = math.ceil((LN20 - s) / step)
                if need <= left:
                    return n + need if n + need <= horizon else None
                s += left * step
                n += left
                left = 0
            else:
                need = math.ceil((LN20 - s) / step)
                if need <= k:
                    return n + need if n + need <= horizon else None
                s += k * step - LN5
                n += k + 1
                left -= k + 1
        in_burst = not in_burst
    return None


def share(hits, runs):
    p = hits / runs
    return p, 2 * math.sqrt(p * (1 - p) / runs)


def team_year(rng, d, s, e, model_every, maturation=30.0, delay=90.0, p2=0.05, per_month=20, months=12):
    """One year of the five-person team: per_month eligible changes a month, months of 30 days.

    d: true defect rate of a change. s: chance a full review finds a defect that is there.
    e: chance a defect that is not found is later traced to the change, after a delay drawn
    evenly from 0 to `delay` days. model_every: days between model changes (0: none)."""
    led = Ledger(p2)
    events = []
    seq = 0
    boost = 0
    reviews = 0
    missed_by_sampling = 0.0
    reached = [0.0, None, None, None]
    step = 30.0 / per_month
    end = 30.0 * months
    next_model = model_every if model_every else math.inf

    def apply(t, finding):
        level = led.review(finding)
        if reached[level] is None:
            reached[level] = t

    for i in range(per_month * months):
        t = i * step
        while events and events[0][0] <= t:
            when, _, finding = heapq.heappop(events)
            apply(when, finding)
        if t >= next_model:
            boost = 20
            next_model += model_every
        f = led.fraction
        if boost:
            f = min(1.0, 2 * f)
        drawn = rng.random() < f
        if drawn:
            reviews += 1
            boost = max(0, boost - 1)
        defect = rng.random() < d
        if drawn and defect and rng.random() < s:
            apply(t, True)
            continue
        traced = t + rng.uniform(0, delay) if defect and rng.random() < e else None
        if drawn and (traced is None or traced > t + maturation):
            seq += 1
            heapq.heappush(events, (t + maturation, seq, False))
        if traced is not None:
            seq += 1
            heapq.heappush(events, (traced, seq, True))
        if defect and not drawn:
            missed_by_sampling += s
    while events and events[0][0] <= end:
        when, _, finding = heapq.heappop(events)
        apply(when, finding)
    return reached, per_month * months - reviews, missed_by_sampling


def month_text(times):
    """The median elapsed month, or '>12' when fewer than half of the runs got there in the year."""
    median = sorted(t / 30 if t is not None else math.inf for t in times)[len(times) // 2]
    return ">12" if median == math.inf else "%.1f" % median


def team(rng, runs, d, s, e, model_every, maturation=30.0):
    rows = [team_year(rng, d, s, e, model_every, maturation) for _ in range(runs)]
    half = [r[0][1] for r in rows]
    quarter = [r[0][2] for r in rows]
    saved = [r[1] for r in rows]
    extra = [r[2] / 360 * 100 for r in rows]
    return ("%5.1f%%  %6s  %5.1f%%  %6s   %5.1f +- %3.1f   %4.2f +- %4.2f" % (
        100 * sum(t is not None for t in half) / runs, month_text(half),
        100 * sum(t is not None for t in quarter) / runs, month_text(quarter),
        statistics.fmean(saved), 2 * statistics.stdev(saved) / math.sqrt(runs),
        statistics.fmean(extra), 2 * statistics.stdev(extra) / math.sqrt(runs)))


def stays_reduced(rng, demote, runs=2000, rate=0.10, horizon=2000):
    """A class that earned 1/4 (sum zero) and whose finding rate then rises to `rate`:
    the share of runs still below 100% after `horizon` sampled reviews."""
    still = 0
    for _ in range(runs):
        led = Ledger(0.05, demote)
        led.level = 2
        for _ in range(horizon):
            led.review(rng.random() < rate)
        still += led.level > 0
    return still / runs


def monte_carlo(seed):
    rng = random.Random(seed * 1000 + 2)
    runs = 20000
    out = streak_runs(rng, 0.95, 59, runs)
    print()
    print("2. (Monte Carlo, %d runs) mean reviews to 59 in a row at 5%%: %.1f +- %.1f" % (
        runs, statistics.fmean(out), 2 * statistics.stdev(out) / math.sqrt(runs)))

    print()
    print("4. The chance of ever promoting a class at an independent true finding rate p.")
    print("   %d runs at p = p2, %d at the rates above it; a run ends at its first promotion, at" % (5 * runs, runs))
    print("   10000 reviews, or when the sum is below -40 (from there the chance of reaching ln 20 at")
    print("   p >= p2 is below 1e-18).")
    print("   p2     p       promoted within 240 / 2000 / 10000 reviews     (+- is 2 standard errors)")
    for p2 in (0.10, 0.05, 0.02):
        rng = random.Random(seed * 1000 + 4 + int(p2 * 1000))
        for mult in (1.0, 1.5, 2.0):
            p = p2 * mult
            n = 5 * runs if mult == 1.0 else runs
            at = [first_promotion(rng, p, p2, 10000) for _ in range(n)]
            cells = []
            for h in (240, 2000, 10000):
                v, err = share(sum(a is not None and a <= h for a in at), n)
                cells.append("%5.2f%% +- %4.2f%%" % (v * 100, err * 100))
            print("   %3.0f%%  %5.2f%%  %s" % (p2 * 100, p * 100, "  ".join(cells)))
    rng = random.Random(seed * 1000 + 40)
    print("   For contrast, below p2 (p2 5%, 2000 runs, 10000 reviews):")
    for p in (0.01, 0.025, 0.04):
        at = [first_promotion(rng, p, 0.05, 10000, floor=-math.inf) for _ in range(2000)]
        got = [a for a in at if a is not None]
        print("   p %4.1f%%: promoted in %5.1f%% of runs, those promoted at median review %s" % (
            p * 100, 100 * len(got) / 2000, statistics.median(got) if got else "-"))

    print()
    print("5. The five-person team: 30 changes a month, 20 eligible, p2 5%, one year of 12 x 30 days.")
    print("   d: true defect rate; s: reviewer sensitivity; e: chance a missed defect is later traced;")
    print("   m: days between model changes; mat: maturation in days. 2000 runs per row.")
    print("   'month' is the median elapsed month (4.6 = during month five); '>12': fewer than half got there.")
    print("   saved: full reviews not done, of 240; extra: escaped defects per 100 changes against reading all.")
    print("                                  at 1/2   month   at 1/4   month   saved          extra")
    rng = random.Random(seed * 1000 + 5)
    base = dict(s=0.5, e=0.5, model_every=90, maturation=30.0)
    rows = [("d 0%, the base", dict(base, d=0.0))]
    for d in (0.01, 0.02, 0.03, 0.05):
        rows.append(("d %d%%" % (d * 100), dict(base, d=d)))
    for d in (0.0, 0.02):
        for name, change in (("s 1.0", dict(s=1.0)), ("e 0", dict(e=0.0)), ("e 1.0", dict(e=1.0)),
                             ("m none", dict(model_every=0)), ("m 30", dict(model_every=30)),
                             ("mat 0", dict(maturation=0.0))):
            rows.append(("d %d%%, %s" % (d * 100, name), dict(base, d=d, **change)))
    for name, kw in rows:
        print("   %-28s %s" % (name, team(rng, 2000, kw["d"], kw["s"], kw["e"], kw["model_every"], kw["maturation"])))
    at = promotions_at(0.05, 3)
    merged = math.ceil(((at[0] - 1) * 1.5 + 30) / 1.5)
    print("   With no findings the promotions come at reviews %s. Review %d matures when %d changes are" % (
        ", ".join(map(str, at)), at[0], merged))
    print("   merged, so %d reviews at 100%% count toward the second level and %d at one half are needed." % (
        merged - at[0], at[1] - merged))
    print("   Exact, at one half: extra escapes per 100 changes = 100 x 1/2 unread x d x s x 20/30 eligible:")
    for d in (0.02, 0.05):
        for s in (0.5, 1.0):
            print("   d %d%%, s %.1f: %.2f per 100 changes, %.2f per 100 eligible changes" % (
                d * 100, s, 100 * 0.5 * d * s * 20 / 30, 100 * 0.5 * d * s))

    print()
    print("6. Findings in bursts. The rate switches between calm stretches (1.25%) and bursts (20%),")
    print("   each of geometric length; bursts are a fifth of all reviews, so the mean rate is 5% = p2.")
    print("   p2 5%%, %d runs per row, no early stop (+- is 2 standard errors). Two starts: every run in a" % (runs // 2))
    print("   calm stretch; or in a burst with chance 20%, the long-run share (lengths are memoryless).")
    print("   calm  burst   calm start: promoted within 240 / 2000      random start: within 240 / 2000")
    rng = random.Random(seed * 1000 + 6)
    rng_random_start = random.Random(seed * 1000 + 8)
    for calm in (5, 20, 50, 100, 200, 400):
        burst = calm / 4
        cells = []
        for r, start in ((rng, 0.0), (rng_random_start, burst / (calm + burst))):
            at = [burst_promotion(r, 0.05, calm, burst, 0.0125, 0.20, 2000, start) for _ in range(runs // 2)]
            for h in (240, 2000):
                v, err = share(sum(a is not None and a <= h for a in at), runs // 2)
                cells.append("%5.2f%% +- %4.2f%%" % (v * 100, err * 100))
        print("   %4d  %5.1f   %s   %s" % (calm, burst, "  ".join(cells[:2]), "  ".join(cells[2:])))

    print()
    print("7. Reading of 'demotion when the sum falls below zero'. A class at 1/4 with sum zero whose")
    print("   finding rate rises to 10%: the share of runs still below 100% after 2000 reviews.")
    rng = random.Random(seed * 1000 + 7)
    for demote in ("each", "cross"):
        print("   demote=%-5s %5.1f%%" % (demote, 100 * stays_reduced(rng, demote)))


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--check", action="store_true", help="only the exact arithmetic; exit 1 on a difference")
    ap.add_argument("--seed", type=int, default=20261206, help="seed of the Monte Carlo parts (default 20261206)")
    args = ap.parse_args()
    checks = Checks()
    print("Ledger simulation, proposal 02 section 6.6. Seed %d." % args.seed)
    print()
    exact(checks)
    if not args.check:
        monte_carlo(args.seed)
    print()
    print("Exact checks: %s" % ("all as in the plan" if not checks.failed else "%d different" % checks.failed))
    return 1 if checks.failed else 0


if __name__ == "__main__":
    sys.exit(main())
