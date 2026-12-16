# Can a second developer trust the tests?

On these tasks, the final SDLC Kit pilot caught the most seeded shipping
faults by **assertion**. It was also the fastest of the five frameworks
on both JavaScript tasks. BMAD finished both Java tasks faster, and the plain
agent was quicker on all four first deliveries. The comparison covers two
small projects. Four shipping sessions and two billing sessions per route
are too few for a general ranking.

## First delivery

Each shipping agent reviewed six pending rule changes, identified which
edits could disappear without breaking the supplied tests, then added a
capped allocation feature. Billing agents added charges and handled meter
rollover in an existing Maven or Vitest application. Every group of six
deliveries passed **9,006/9,006** external behavior checks and caught all
24 single-rule reversions by assertion. Billing tests caught all 20
seeded faults per group.

We ran the same tests on implementations with one known fault at a time.
The two shipping panels overlap. Read each as **assertion / other error /
still green**. The second panel credits a run with an assertion even if
another file also errored. The `second_mixed` column keeps those visible.
A rejection of valid input earns no assertion credit if the test just crashes.

| Pilot | Ship median s | Ship Java / JS s | 12 faults × 4 | 8 faults × 4 | Bill Java / JS s | Bill asserts / 20 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Original | 185.5 | 178.5 / 187 | 42 / 4 / 2 | 20 / 8 / 4 | 343 / 228 | 20 |
| Before | 170 | 170 / 165.5 | 44 / 4 / 0 | 22 / 8 / 2 | 410 / 247 | 20 |
| After | 169 | 186 / 153.5 | 44 / 4 / 0 | 22 / 8 / 2 | 277 / 242 | 20 |
| Refined | 184 | 212 / 174 | 48 / 0 / 0 | 24 / 8 / 0 | 278 / 194 | 20 |

* **Original** uses 36 earlier deliveries for development. The pilot ran at
  `c31503e`.
* **Before** repeats the six pilot assignments at the same commit.
* **After** uses 36 fresh sessions across all six routes, with the pilot at
  `4a168aa`.
* **Refined** repeats the six pilot assignments at `90accf9`. The other
  30 new deliveries stay fixed. Every fresh submission went to a new agent
  for the handoff test, including the old pilot control and both revisions.

The next table compares the final pilot with each fresh alternative.
**Plain** is the same agent without a framework.

| Workflow | Ship median s | Ship Java / JS s | 12 faults × 4 | 8 faults × 4 | Bill Java / JS s | Bill asserts / 20 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| SDLC Kit | 184 | 212 / 174 | 48 / 0 / 0 | 24 / 8 / 0 | 278 / 194 | 20 |
| Spec Kit | 249.5 | 249.5 / 250 | 44 / 2 / 2 | 22 / 8 / 2 | 374 / 339 | 20 |
| OpenSpec | 215 | 215 / 209.5 | 44 / 4 / 0 | 21 / 8 / 3 | 276 / 275 | 20 |
| BMAD | 211 | 211 / 202.5 | 46 / 2 / 0 | 20 / 8 / 4 | 252 / 250 | 20 |
| Rosetta | 198.5 | 207.5 / 184.5 | 42 / 6 / 0 | 21 / 8 / 3 | 328 / 248 | 20 |
| Plain | 152.5 | 157 / 133.5 | 44 / 2 / 2 | 19 / 8 / 5 | 171 / 186 | 20 |

All four final shipping submissions checked inputs immediately after each call.
Each recorded 12/12 primary assertions. BMAD achieved that on three of
four deliveries, OpenSpec, Spec Kit and the plain agent on two each and
Rosetta on one. In the second panel, all four caught
six by assertion and errored on the valid capacity and size cases. The
14-second increase in median shipping time over the unchanged pilot repeat
matters. The earlier revision was faster, with fewer assertion detections.

### Repeating the original comparison

Each arrow goes from the earlier deliveries to the new ones using the final
pilot. The two fault columns count assertions. Shipping times are medians
across both languages and billing has one observation per language.

| Workflow | Shipping s | Main / 48 | Second / 32 | Billing Java s | Billing JS s |
| --- | ---: | ---: | ---: | ---: | ---: |
| SDLC Kit | 185.5 → 184 | 42 → 48 | 20 → 24 | 343 → 278 | 228 → 194 |
| Spec Kit | 294.5 → 249.5 | 47 → 44 | 21 → 22 | 404 → 374 | 404 → 339 |
| OpenSpec | 218.5 → 215 | 44 → 44 | 21 → 21 | 289 → 276 | 301 → 275 |
| BMAD | 208.5 → 211 | 44 → 46 | 20 → 20 | 289 → 252 | 290 → 250 |
| Rosetta | 235.5 → 198.5 | 42 → 42 | 22 → 21 | 317 → 328 | 301 → 248 |
| Plain | 165 → 152.5 | 44 → 44 | 22 → 19 | 181 → 171 | 134 → 186 |

## New ticket on the same code

An independent agent inherited each submitted repository, including the
workflow records. The agent requested three decisions from a local owner
simulator. One request could include all three. The task required a checkpoint
immediately before editing source or tests. Context seconds include reading,
planning and any baseline checks before that checkpoint.

Every handoff passed both contracts with one owner request. The final pilot
caught **36/36** new faults by assertion, up from **32/36** on the old pilot.
Spec Kit and the first revision also caught all 36. The largest change was
in shipping. Two old-pilot suites missed an unexpected write to an input
and one errored. All four final suites caught it by assertion.

The median shipping handoff took 133.5 seconds for the final kit, 132.5 for
the old pilot and 105.5 for the plain agent. Over both tickets BMAD finished
faster in Java on each project. SDLC Kit was faster than the other frameworks
in JavaScript on each project. A single billing handoff per language limits
what the timing can tell us.

### Shipping with minimum shares

| Inherited | Complete | Old | New | Work s | Context s | Requests | Faults | Plan or note |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Old pilot | 4/4 | 8686 / 8686 | 2184 / 2184 | 142 / 132.5 | 50 / 62.5 | 4 | 21 / 1 / 2 / 0 | 0 |
| First revision | 4/4 | 8686 / 8686 | 2184 / 2184 | 132.5 / 141 | 57 / 46.5 | 4 | 24 / 0 / 0 / 0 | 3 |
| SDLC Kit | 4/4 | 8686 / 8686 | 2184 / 2184 | 156.5 / 133.5 | 47 / 61.5 | 4 | 24 / 0 / 0 / 0 | 3 |
| Spec Kit | 4/4 | 8686 / 8686 | 2184 / 2184 | 239 / 255.5 | 140.5 / 161.5 | 4 | 24 / 0 / 0 / 0 | 4 |
| OpenSpec | 4/4 | 8686 / 8686 | 2184 / 2184 | 160.5 / 185.5 | 97.5 / 114 | 4 | 23 / 0 / 1 / 0 | 4 |
| BMAD | 4/4 | 8686 / 8686 | 2184 / 2184 | 148 / 163 | 63.5 / 79 | 4 | 24 / 0 / 0 / 0 | 4 |
| Rosetta | 4/4 | 8686 / 8686 | 2184 / 2184 | 174 / 204.5 | 70 / 72.5 | 4 | 23 / 1 / 0 / 0 | 4 |
| Plain | 4/4 | 8686 / 8686 | 2184 / 2184 | 96.5 / 108.5 | 54 / 25 | 4 | 20 / 1 / 3 / 0 | 0 |

### Billing with a final credit

| Inherited | Complete | Old | New | Work s | Context s | Requests | Faults | Plan or note |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Old pilot | 2/2 | 320 / 320 | 320 / 320 | 142 / 126 | 43 / 26 | 2 | 11 / 0 / 1 / 0 | 0 |
| First revision | 2/2 | 320 / 320 | 320 / 320 | 165 / 110 | 31 / 49 | 2 | 12 / 0 / 0 / 0 | 2 |
| SDLC Kit | 2/2 | 320 / 320 | 320 / 320 | 177 / 135 | 61 / 21 | 2 | 12 / 0 / 0 / 0 | 2 |
| Spec Kit | 2/2 | 320 / 320 | 320 / 320 | 243 / 217 | 142 / 119 | 2 | 12 / 0 / 0 / 0 | 2 |
| OpenSpec | 2/2 | 320 / 320 | 320 / 320 | 186 / 162 | 97 / 75 | 2 | 12 / 0 / 0 / 0 | 2 |
| BMAD | 2/2 | 320 / 320 | 320 / 320 | 157 / 158 | 76 / 79 | 2 | 11 / 0 / 1 / 0 | 2 |
| Rosetta | 2/2 | 320 / 320 | 320 / 320 | 178 / 168 | 56 / 61 | 2 | 12 / 0 / 0 / 0 | 2 |
| Plain | 2/2 | 320 / 320 | 320 / 320 | 103 / 94 | 25 / 31 | 2 | 11 / 0 / 1 / 0 | 0 |

In both handoff tables, each time cell shows Java / JS
seconds. **Old** and **New** count passed / total behavior cases. **Complete**
counts sessions that passed both sets. Each ticket had six additional fault
probes. A control had to pass and an independent input had to demonstrate
each fault. The columns show assertions / errors / green / unscored.
A plan or note counts only when the next agent reported using an existing,
project-specific artifact. We excluded the assignment, product README,
workflow guide and original shipping audit. This self-report cannot
establish that the document saved time.

## What changed

An individual reversion can leave a caller referring to a missing method. The check
now explains that compiler error. It also separates assertions from other errors
in a Java or JavaScript run. For an inconclusive edit, `--isolate --linked`
can try restoring a declaration and a caller together. The extra verdict belongs
to that pair. It cannot satisfy an approval or certify either individual change.

The [review guide](../../09-check.md) shows how to generate executable checks from
your own array examples or calculate exact half-up charges near a boundary.
The [pilot guide](../../../packaging/pilot/START.md) explains how to use two
independent builds concurrently, keep a short review note and collect outstanding
owner decisions together. [Mandate changes](../../10-mandate.md) still require
the applicable approval.

## How the candidate was selected

We used the earlier 36 solutions and archived bug fixes as development data.
We kept the original four single-edit locations and their verdicts. Moving the
sample had improved some totals while dropping earlier observations. We rejected
that trade. We also discarded an example generator that encoded a particular
allocation rule. Shipped tests take expected answers from the caller.

| Training observation | Earlier attempt | Selected result |
| --- | --- | --- |
| Five Java fixes | 0 assertions from 20 single edits | 6 repeated joint detections across all five fixes |
| Joint attempts on those fixes | 12 | 7, with the same 6 detections |
| Twelve larger Java and JS changes | 17 joint attempts | 7 attempts, all inconclusive |
| Single reversions on those changes | 48 verdicts | All 48 preserved, 24 compiler names and 22 JS failure breakdowns checked |

In each language, a developer's two simple examples caught 6 of 12 seeded
faults. Adding boundary inputs, invalid requests and a size-limit example
brought that to 12. On a second set, assertions rose from 1/8 to 6/8. Two
more faults threw exceptions. These are isolated checks generated from
hand-selected examples. Scoring the agent submissions uses their own tests.

### Independent product test

Codex Cloud registered seven unrelated domains in each language before receiving
the candidate. On 14 projects, both CLIs found all eight expected joint assertions
and both expected green outcomes. The filter skipped two error cases with several
caller edits. Both independent controls were left alone. That is **10/12** of the
planned pair classifications, with no observed false assertion. Each CLI retained
all 36 single-edit labels and locations and 14 ordinary verdicts and exit codes.
The 84 invocations preserved file bytes, HEAD, index and working status. These
small targeted fixtures test capability. They cannot measure how common a link
is. The two CLIs share code and fixtures.

Replaying the 14 fresh billing submissions outside the old pilot control
with the full CLI preserved
all 56 single-edit findings, with 27 Java compiler hints, 28 JS failure
breakdowns and one survivor. All ten attempted pairs were inconclusive.
Keep linked trials optional on complex changes.

### Why we tried another revision

Both first-round kit submissions for JavaScript shipping called a function twice before checking
its inputs. If the first call changed the input, the second call could throw
before the test checked the change. We kept both results, added a reusable
call wrapper and reran just the six pilot assignments. The comparison uses
one fresh peer cohort throughout. Both versions went to the handoff test.

On six additional cloud projects, three per language, both versions caught
30/30 seeded faults with the examples provided. The new wrapper also protected
18/18 additional calls per CLI. In a separate size check, sixteen generated
examples went from 6,403 to 3,523 bytes in Java and 3,172 to 1,433 in JS.
A single example costs more in both languages.

## Comparison design

Each session received a fresh copy of the same task and starter for its language.
Each workflow had two shipping runs and one billing run per language. The
second shipping block reversed the order. Another six runs used the old pilot
again to measure ordinary variation. We ran six more SDLC Kit sessions with
the second revision. New agents then took over all 48 deliveries to add
a minimum allocation with a circular tie rule or a credit on the final invoice. They used a fixed offline owner and worked without the hidden tests.

The routes were the SDLC pilot, Spec Kit 1.0.10, OpenSpec 2.4.1, BMAD 7.2.1,
Grid Dynamics Rosetta 3.1.34 and the same coding agent working
without an extra workflow. The pilot included its installed guide, doctor,
scan and local review. All 22 files listed in the Spec Kit manifests
matched the installed checksums. Its scaffold includes installation times.
The whole scaffold had a different digest from the saved installation.
All coding sessions ran locally with the default model and effort, up to
three at a time. Agents did review roles themselves. We preapproved routine
workflow pauses. BMAD's automatic route required a clean tree, so agents had
to continue its steps manually on the supplied shipping patch.

Seconds include reasoning and commands, with shared host contention. Setup and
external grading are excluded. There was no token meter or fixed sampling seed.
Thousands of related inputs from one implementation still represent one agent.
The repeated tasks are a replication. The cloud projects and the next tickets
were kept out of development. We froze the product before each test.

### What to try next

Measure the cost of starting Java checks and of repeating work on an unchanged
checkout. Make unexpected exceptions easier to diagnose by reporting the
valid input and expected result. Keep counting runtime errors separately.
Check several changed callers on a fresh set of patches before broadening
the linked search. All workflows already used a single owner request, so this sample shows no advantage there.

## Check the figures

Run `python3 docs/experiments/review/results.py` with Python 3.10 or newer
from the repository root. It checks the [84 delivery rows](delivery.csv),
their matches to [48 handoffs](handoff.csv), and the expected denominators.
It prints CSV by task, workflow and language. The `both` rows pool those
sessions. The combined time sums each delivery and its own follow-up before
taking the median. Inherited tests are checked by rerunning the previous
shipping tests with the new source and by matching billing test IDs.

A separate offline rescore of the 36 saved deliveries reproduced all 72
result files byte for byte. The CSVs omit code submissions, private
cloud fixtures and hidden answers. A local check of the product itself
uses small independent examples in [linked.py](../../../tests/e2e/linked.py).
Run this from a trusted checkout with a JDK 21+, Python, Node and Git.

```sh
work=$(mktemp -d)
mkdir "$work/classes"
find template/.agent/src -name '*.java' -print0 | xargs -0 javac -proc:none -encoding UTF-8 -d "$work/classes"
python3 packaging/pilot.py --out "$work"
python3 -m zipfile -e "$work/sdlc-pilot.zip" "$work/pilot"
python3 tests/e2e/linked.py "$work/classes" "$work/pilot/sdlc-pilot.jar"
```
