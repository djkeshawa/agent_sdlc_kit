# Ledger simulation

The ledger of [proposal 02](../proposals/02-mandate-direction.md), section 6.6, is a design. In
the 90 days it gets a simulation and nothing more. This is that simulation. It is an experiment,
not product code.

```
nice -n 19 python3 docs/experiments/ledger/simulate.py            # everything, under a minute
python3 docs/experiments/ledger/simulate.py --check               # the exact arithmetic only
```

Python 3 and its standard library. The default seed is 20261206; the same seed gives the same
output. `--check` compares the exact results with the plan and exits 1 on a difference. The
Monte Carlo results are printed with two standard errors and are not compared. The numbers below
are from the default seed.

## The procedure as built

`Ledger` in `ledger/simulate.py` follows section 6.6 as written. p1 is p2/5. A clean review adds
ln((1-p1)/(1-p2)). A finding subtracts ln 5. The sum is never reset. At ln 20 the class moves
one level and ln 20 is subtracted; the rest carries over. The levels are 100%, 1/2, 1/4 and
1/10. Below zero the class moves back one level.

The plan does not settle three points. The choices made:

- **"Falls below zero".** Every finding that leaves the sum below zero lowers the level by one.
  The other reading is that only a finding that takes the sum from zero or above to below zero
  lowers it. Under that reading a class that turns bad stays on a reduced level: a class at 1/4
  whose finding rate rises to 10% is still below 100% after 2000 reviews in 93% of runs. Under
  the reading used here, in none. The plan text should say which one it means.
- **At 1/10.** There is no lower level, so nothing is subtracted and the sum keeps growing.
  Each clean sampled review there adds 0.041 at p2 5%; about 39 of them hide one finding. A long
  stay at 1/10 makes the next demotion slower.
- **At 100%.** A finding cannot lower the level further. The sum goes below zero and stays
  there until clean reviews bring it back.

A severe escape (demotion without the sum) is not modelled.

## 1. The table

Exact, no sampling. The findings come first; then clean reviews until the level moves. The
formula ceil((ln 20 + k ln 5) / clean step) gives the same numbers.

| p2 | Clean reviews | With one finding | With two |
| --- | --- | --- | --- |
| 10% | 36 | 55 | 73 |
| 5% | 73 | 112 | 151 |
| 2% | 185 | 285 | 384 |

All nine are as in the plan. `--check` also checks the rules on the ledger itself: a finding
after 72 clean reviews costs as much as one at the start; at 10% the second and third
promotions come at review 71 and 106, one and two earlier than with a reset; the level after
10000 clean reviews is 1/10, not zero; one finding just after a promotion to 1/2, 1/4 or 1/10
moves the class back one level, to 100%, 1/2 or 1/4, and leaves the sum at the remainder minus
ln 5. Every loop of the exact part stops after 100000 reviews, so a fault that stops a class from
moving ends as a difference, not as a run that never ends.

## 2. The old streak rule

The expected number of reviews until 59 clean in a row, at a true finding rate of 5%, is
(1 - 0.95^59) / (0.05 x 0.95^59) = 392.4. Monte Carlo: 393.3 +- 4.9. The plan says about 392.
As in the plan.

## 3. What 59 clean reviews bound

The 95% bound on the finding rate after 59 clean reviews is 1 - 0.05^(1/59) = 4.95%. If reviewers
catch half, the defect rate is bound at 9.90%. The plan says near 9.9%. As in the plan.

## 4. The chance of ever promoting a bad class

Changes are independent here, with one finding rate p. A run ends at its first promotion, at
10000 reviews, or when the sum is below -40. From -40, the chance of still reaching ln 20 at
p >= p2 is below 1e-18 (Ville's inequality), so the early end changes nothing that shows.
100000 runs at p = p2, 20000 above it.

| p2 | p | Promoted within 240 reviews | 2000 | 10000 |
| --- | --- | --- | --- | --- |
| 10% | 10% | 4.60% +- 0.13% | 4.61% +- 0.13% | 4.61% +- 0.13% |
| 10% | 15% | 0.40% +- 0.09% | 0.40% | 0.40% |
| 5% | 5% | 4.66% +- 0.13% | 4.95% +- 0.14% | 4.95% +- 0.14% |
| 5% | 7.5% | 0.46% +- 0.10% | 0.46% | 0.46% |
| 2% | 2% | 2.39% +- 0.10% | 5.03% +- 0.14% | 5.03% +- 0.14% |
| 2% | 3% | 0.36% +- 0.08% | 0.47% | 0.47% |

The claim holds. At p = p2 the share is at the 5% bound within sampling error. The bound is
nearly tight: the clean step is small, so the sum overshoots ln 20 by very little. Above p2 the
share falls fast. Almost every promotion that will ever happen has happened by review 2000.

For contrast, at p2 5% a class with a true rate of 1% is promoted in every run, at review 113 in
the median; at 2.5% in 91% of runs; at 4% in 15%.

## 5. The five-person team

The plan: 30 changes a month, 20 eligible, p2 5%. Reading half from about month five, a quarter
from about month twelve, roughly 70 of 240 eligible full reviews saved in the first year. At one
half, about 0.3 more escaped defects per 100 changes when reviewers catch half and the true rate
is 2 to 5%.

The plan does not give all the inputs. Assumptions added:

- Months of 30 days. The 20 eligible changes come evenly, one every 1.5 days. The 10 others are
  always read and are not in the ledger.
- Each eligible change is drawn on its own, with the chance of the level.
- A change has a defect with chance d, independently. A full review finds it with chance s
  (the reviewer sensitivity). There are no false findings.
- A defect that is not found is traced to its change with chance e, after a delay drawn evenly
  from 0 to 90 days. A person confirms each trace, so no trace is wrong.
- A finding in a review counts at once. A clean sampled review counts after 30 days. A trace
  within those 30 days makes it a finding instead; a later trace is one more finding.
- A model change every 90 days. It doubles the sampling fraction for the next 20 sampled
  reviews, at most to 100%, and those 20 are counted at 100% too.
- Extra escapes: each defect on a change that was not read, times s. That is what reading
  everything would have caught.

The base row is d 0%, s 0.5, e 0.5. Each other row changes one input. 2000 runs per row. "Month"
is the median elapsed month: 4.6 is during month five. ">12" means fewer than half the runs got
there in the year.

| Inputs | At 1/2 in year one | Month | At 1/4 in year one | Month | Saved, of 240 | Extra escapes per 100 changes |
| --- | --- | --- | --- | --- | --- | --- |
| d 0% (no findings) | 100% | 4.6 | 100% | 9.9 | 64.7 | 0 |
| d 0%, no model changes | 100% | 4.6 | 98% | 10.9 | 79.2 | 0 |
| d 0%, model change every 30 days | 100% | 4.6 | 100% | 8.2 | 37.5 | 0 |
| d 0%, no maturation | 100% | 3.6 | 100% | 9.2 | 73.6 | 0 |
| d 1% | 95% | 4.6 | 39% | >12 | 36.2 | 0.05 |
| d 2% | 70% | 8.6 | 12% | >12 | 17.5 | 0.05 |
| d 3% | 42% | >12 | 4% | >12 | 8.1 | 0.04 |
| d 5% | 11% | >12 | 0.1% | >12 | 1.3 | 0.01 |
| d 2%, s 1.0 | 45% | >12 | 6% | >12 | 9.8 | 0.05 |
| d 2%, e 0 (nothing traced) | 86% | 6.6 | 30% | >12 | 29.3 | 0.08 |
| d 2%, e 1.0 (everything traced) | 54% | 10.6 | 5% | >12 | 9.9 | 0.03 |
| d 2%, no model changes | 70% | 8.6 | 6% | >12 | 24.3 | 0.07 |
| d 2%, model change every 30 days | 73% | 8.6 | 20% | >12 | 4.3 | 0.01 |
| d 2%, no maturation | 83% | 5.6 | 15% | >12 | 22.2 | 0.06 |

The cost at one half is exact: 100 x 1/2 unread x d x s x 20/30 eligible.

| d | s | Per 100 changes | Per 100 eligible changes |
| --- | --- | --- | --- |
| 2% | 0.5 | 0.33 | 0.50 |
| 5% | 0.5 | 0.83 | 1.25 |
| 2% | 1.0 | 0.67 | 1.00 |
| 5% | 1.0 | 1.67 | 2.50 |

What agrees with the plan:

- With no findings, the class reads half from month five (4.6 months: 73 reviews, then 30 days
  to mature). It saves 65 full reviews in the year with a model change every 90 days, 79 with
  none. The plan says roughly 70. (With a model change every 30 days: 38.)

Where the simulation gives other numbers:

- **A quarter comes earlier.** With no findings: month 10 to 11, not about twelve. With only
  clean reviews the promotions come at reviews 73, 146 and 218. The 73rd review matures when
  92 changes are merged. The 19 reviews done at 100% in that time count after the first
  promotion, so only 54 reviews at one half are needed. Model changes add reviews and bring it earlier still.
- **The timeline holds only with almost no findings.** The plan's own cost sentence assumes a
  true defect rate of 2 to 5% with half caught. Then the finding rate is 1 to 2.5%, plus traced
  escapes. At d 2% only 70% of runs read half within the year, at month 8.6 in the median, and
  save 17.5 reviews, not 70. At d 5% 11% of runs read half, and they save 1.3 reviews. The
  plan's months and its 70 fit a class with no findings in the first year, not one at 2 to 5%.
- **The cost of one half is 0.3 only at the low end.** 0.33 per 100 changes at d 2% and s 0.5.
  At d 5% it is 0.83. The plan's figure is per 100 of all 30 changes, not per 100 eligible
  changes; per eligible change it is 0.50 to 1.25. In year one the actual extra is small (0.01
  to 0.08 per 100 changes), because a class at 2 to 5% spends most of the year at 100%.
- **Tracing escapes slows promotion.** With nothing traced (e 0) the class at d 2% saves 29
  reviews; with everything traced, 10. The ledger leans optimistic when escapes are not traced,
  as section 6.6 says.

## 6. Findings that come in bursts

Section 6.6 states the limit: changes are not independent. Here the finding rate switches
between calm stretches at 1.25% and bursts at 20%, for example a model change that makes the
agent worse for a while. The stretches have random (geometric) lengths. Bursts are a fifth of
all reviews, so the mean rate is 5%, equal to p2. p2 5%, 10000 runs per row, no early end.

The start matters. Two are measured. **Calm start:** every run starts in a calm stretch, as a
new class might after a quiet period. **Random start:** a run starts in a burst with chance 20%,
the long-run share; the lengths are memoryless, so this is the long-run state.

| Calm stretch, mean reviews | Burst, mean reviews | Calm start: within 240 reviews | Within 2000 | Random start: within 240 | Within 2000 |
| --- | --- | --- | --- | --- | --- |
| 5 | 1.25 | 5.03% +- 0.44% | 5.25% +- 0.45% | 4.64% +- 0.42% | 4.92% +- 0.43% |
| 20 | 5 | 12.9% +- 0.7% | 14.1% +- 0.7% | 12.1% +- 0.7% | 13.3% +- 0.7% |
| 50 | 12.5 | 27.2% +- 0.9% | 30.7% +- 0.9% | 23.8% +- 0.9% | 27.3% +- 0.9% |
| 100 | 25 | 42.2% +- 1.0% | 48.1% +- 1.0% | 37.2% +- 1.0% | 43.8% +- 1.0% |
| 200 | 50 | 57.6% +- 1.0% | 66.1% +- 1.0% | 48.4% +- 1.0% | 57.9% +- 1.0% |
| 400 | 100 | 68.9% +- 0.9% | 79.3% +- 0.8% | 56.6% +- 1.0% | 67.5% +- 0.9% |

With short stretches the result is the independent one, about 5%, from either start. With
longer stretches the "at most 5%" claim fails: a class whose mean rate is p2 is promoted in up
to 79% of runs from a calm start and up to 68% from a random start. A long
calm stretch is enough to earn a level, and the burst that follows is then read at half. This is
a measured limit, not repaired here. The model-change rule (twice the sampling for 20 samples)
does not change these numbers: it acts only below 100%, and these runs end at the first
promotion.

## Not covered

Sub-classes and the 100 matured observations they need; severe escapes; the sticky draw;
wrong attributions; more than one defect per change. The numbers in section 6.6 that come from
these are not checked here.
