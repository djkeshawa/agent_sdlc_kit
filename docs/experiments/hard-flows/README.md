# Can the next change break the fix?

**Local SDLC Kit finished ahead of all four other frameworks in all 48 matched timing comparisons.** Its tests caught 116 of 120 primary faults by assertion, the most in this sample. Counting write errors against frozen inputs as detections changed the result. The plain agent tied on that measure, finished fastest and caught the most additional faults. The simulated Jira route led the frameworks on median delivery time and finished last on the additional panel.

Every route produced correct programs on these inputs. The clearest next improvement for teams is to reconcile sub-tasks before retrying a Jira write. For local reviews it is to find useful tests for coupled changes that fail to compile when partially undone. [Team results](TEAM.md) · [Recalculate the numbers](REPRODUCE.md)

## Same six assignments, twice

Each route had 12 fresh sessions. All 84 submissions had a review note and the expected workflow artifacts. They passed **180,334 of 180,334** external behavior checks, including 90,090 in Java and 90,244 in JavaScript. The JS total includes 11 extra type checks for each of 14 Dispatch programs. Every submitted regression suite failed with an assertion on the starter and passed on its own solution.

The table counts faults caught by test assertions, including only tests that passed on a correct reference. Each submitted suite received ten primary faults and six additional ones. Times are median elapsed seconds. The last column counts JS input writes that threw an error instead of reaching an assertion. They are excluded from both assertion columns. [Delivery records](runs.csv) · [Review cases](reviewer.csv) · [Flow replays](flows.csv)

| Workflow | Seconds | Java / JS seconds | Primary / 120 | Extra / 72 | Write errors |
| --- | ---: | ---: | ---: | ---: | ---: |
| Kit local | 126.5 | 136.5 / 107 | 116 | 68 | 0 |
| Kit Jira simulator | 120.5 | 119 / 121 | 114 | 67 | 0 |
| Spec Kit | 222.5 | 231 / 203 | 113 | 69 | 2 |
| OpenSpec | 175 | 175 / 174.5 | 112 | 69 | 3 |
| BMAD | 169 | 171.5 / 163 | 114 | 68 | 0 |
| Rosetta | 165 | 174.5 / 165 | 113 | 69 | 2 |
| Plain agent | 91 | 94.5 / 88 | 112 | 70 | 4 |

* All seven routes tied on Java primary assertions at **58/60**. On JS the local kit led at **58/60**, two ahead of Jira and BMAD. If a write error also counts as a useful warning, the local kit and plain agent tie on the primary panel at 116/120. Spec Kit, OpenSpec and Rosetta each reach 115/120.
* The local kit tied BMAD on the additional faults and missed one more than each of Spec Kit, OpenSpec and Rosetta. OpenSpec and Rosetta led on Java at 36/36. The plain agent led on JS at 35/36. The differences are small enough for a single submission to affect the order.
* Comparing like task, language and block, the local kit finished sooner than the Jira route 7/12 times despite a higher overall median. Jira finished sooner than the four peer frameworks in 42/48 comparisons. The plain agent beat the local kit on time 11/12 times and Jira 12/12. Jira coding started **after** fixture approvals and task creation. That timing excludes real review queues and service latency.

**Grading correction.** The original JS reference bridge turned `new Number(1)` into the primitive `1`. Two correct tests expected rejection, so the reference failed for d29 (OpenSpec) and d74 (local). The [preserved scores](faults.csv) leave both unscored. OpenSpec originally had 104/110 primary and 63/66 extra, local 107/110 and 62/66. Across all routes the original counts were 777/820 and 468/492. The table uses the [separate rerun](adapter.csv) of **all** JS Dispatch drivers after fixing the transport. Every previously eligible classification was unchanged. Corrected totals were 794/840 and 480/504. The change is in the grader alone.

## What the reviewer added

A two-number test exposed a shared gap. Every one of the 28 assignment suites let a cost truncated to 32 bits pass. For one job and two workers, choose the second worker from `[[4294967296, 1]]`. Truncation makes the first worker look free. Seven suites also missed rounding differences in large costs.

We used only the first 42 deliveries to [select examples](TRANSFER.md). The starting set had three human-readable, hand-calculated cases per task written before grading. A greedy search over valid cases could add up to two per task. It chose only that one assignment case, based on 13 eligible training misses. We [saved the selection](choices.json) and [locked the first block](BLOCK1.json) before launching any of the 42 new sessions or scoring the extra faults. No agent received those examples.

Each column adds to the same submitted tests. An extra example gets credit only when a previously passing faulty variant now fails by assertion. These are corrected JS results. The original block totals and the separate rerun are both printed by [results.py](results.py).

| Held-out deliveries | Submitted | Add three fixed cases | Include selected case |
| --- | ---: | ---: | ---: |
| Primary, all | 398/420 | 402/420 | 416/420 |
| Primary, Java | 203/210 | 203/210 | 210/210 |
| Primary, JS | 195/210 | 199/210 | 206/210 |
| Primary, kit local | 58/60 | 58/60 | 60/60 |
| Primary, kit Jira | 57/60 | 58/60 | 60/60 |
| Extra, all | 237/252 | 240/252 | 240/252 |
| Extra, kit local | 33/36 | 33/36 | 33/36 |
| Extra, kit Jira | 33/36 | 34/36 | 34/36 |

On the primary panel, the chosen case added 14 detections on the second block, seven per language. Four writes to frozen JS inputs remained separate errors. **The chosen case added no detections on the new fault models.** The fixed set added three. This measures reuse on fresh submissions to the same contracts, with a correct reference available. It does not establish that the kit discovers these cases for other tasks. No shipped workflow was changed.

The 24 missed detections on the additional panel comprised 11 timestamp wraps, seven conversions of CRLF inside a framed payload, four saturated costs and two incorrectly rounded assignment totals. The next holdout should use new contracts. Try cases that cross a time boundary mid-operation, preserve a two-byte line ending inside a byte-counted record, or choose between two feasible assignments whose exact sums differ by one.

## Can another implementation's tests help?

The two approaches helped on different faults. In an exploratory [test exchange](exchange.py), each of the 42 second-block programs ran the seven first-block suites for its language and task, one at a time in fresh directories. The smoke test and borrowed suite passed on [all 294 pairs](exchange.csv), 147 per language. No agent saw another solution during development.

Each row starts with the second-block tests. A borrowed suite earns credit only for its measured assertions on previously surviving faults, once per fault per delivery. The reviewer row uses the fixed cases and the one selected case. The four JS write errors remain separate.

| Tests added to the delivered suite | Primary / 420 | Additional / 252 |
| --- | ---: | ---: |
| None | 398 | 237 |
| Earlier suite from the same workflow | 400 | 248 |
| All seven earlier suites | 402 | 252 |
| Reviewer examples | 416 | 240 |
| Earlier suite from the same workflow and reviewer examples | 416 | 249 |
| All seven suites and reviewer examples | 416 | 252 |

The seven suites added five detections on new Java faults and ten on new JS faults. For both kit routes the additional score rose from 33 to 36 of 36. Yet **all seven missed the same 32-bit cost error** in both languages. The selected example caught it.

### What would a smaller second check cost?

One earlier suite from the same workflow plus the reviewer examples caught 12 of the 15 additional faults the second block had missed. The three remaining silent failures were in JS. Two missed a timestamp truncated to 32 bits and one missed a changed line ending in a frame. With this combination both kit routes reached 60/60 primary. On the additional panel local reached 35/36 and simulated Jira 36/36.

We separately ran each delivered suite, the earlier suite and the reviewer examples on each held-out program. All [252 executions](costs.csv) passed over two rounds in reverse order. The last column is the median additional time to run both extra suites as separate processes, including fresh compilation for Java and the public smoke checks. [Timing method](REPRODUCE.md#time-the-extra-checks)

| Median per delivery | Original suite | Earlier suite | Reviewer cases | Both extras |
| --- | ---: | ---: | ---: | ---: |
| Java | 688 ms | 702 ms | 620 ms | 1,306 ms |
| JS | 62 ms | 64 ms | 50 ms | 111 ms |

The detection totals combine separate outcomes against the same reference faults. The timings exclude writing the tests. We already had independent suites for these exact contracts. A practical next trial is to give a fresh test author only the contract, combine those tests with targeted cases, and measure both generation and execution on new tasks.

## Same edits, two forms of verification

We replayed every delivery, including all peers, through both modes with the same source and test bytes. This isolates what each command establishes. Framework-specific planning files were excluded from replay. The 84 local runs used [standalone checks](../../09-check.md), including linked review. For the team runs we supplied a common link to the regression file. The [separate link experiment](TEAM.md#what-a-scenario-link-proves) used the 12 original Jira submissions.

* In all 84 flat projects, `doctor` exited 2 because no supported build manifest was present. `scan` passed, and the standalone check produced evidence both with and without the fixed reviewer examples. With the same implementations and a JUnit or Vitest wrapper for each kit submission, all 24 native builds, doctor runs and checks passed. Median native check time was 27.37 seconds for Maven and 7.16 for Vitest. Each wrapper invokes a complete driver as one test.
* All 84 team replays rejected missing review, a review of the wrong revision, missing QA and a contradictory QA report. The guard permitted the simulated PR command after positive fixtures. An uncommitted edit, a fresh commit and a new review with old QA each stopped it again. Fresh evidence restored permission in all 84. This exercises the guard's decision. It publishes nothing. Median times for the first successful commands were 0.69 s for project verification, 0.23 s to record each of review and QA, and 0.34 s for the pre-PR decision. These measure fixture processing only.
* In [six deliberately broken copies](TEAM.md#what-a-green-review-covers), a real regression test for the ticket example still let a second defect through both routes. One targeted example in the maintained suite stopped all six. Strict review also distinguished the two test strengths on both CLIs. For an important requirement, retain a case that fails on the specific behavior you want to prevent.

### How much did removing edits tell us?

| Standalone replay | Detected | Still passed | Inconclusive |
| --- | ---: | ---: | ---: |
| Java, one edit | 13 | 2 | 152 |
| JS, one edit | 38 | 0 | 33 |
| Java, linked pair | 0 | 0 | 15 |
| JS, linked pair | 3 | 0 | 11 |

Of 238 individual reversions, 185 were inconclusive. Every inconclusive Java reversion failed to compile. The JS runs errored before a qualifying assertion. The two Java edits that could disappear restored an unused variable (d37) or removed a comment (d48). Both altered copies passed their submitted tests and all 1,018 stock-history checks. A surviving edit alone is a review question.

A [separate exploratory check](boundaries.py) flipped at most four simple comparisons per program. It found candidates in 70 of 84 programs. Of 192 changes, 91 reached a failing assertion, 85 errored, and 16 passed twice. The external behavior corpus demonstrated no wrong answer for those 16. They may still differ on other inputs. These edits test a different hypothesis from removing a patch, and source style affects eligibility. We would first test grouping changes into compilable units and measuring useful detections per second before expanding the default review.

## Stress beyond the original cases

[Paired inputs](INVARIANTS.md) exercised large time offsets, regrouped baskets, uniform cost shifts, resegmented byte streams and JavaScript array views. Both independent references agreed on all 144 generated inputs. All 84 programs passed their 24 base cases and 24 transformed cases, **4,032/4,032**. The starters failed at least 22 of 24 cases in each group in both languages.

[Load checks](LIMITS.md) used nine scenarios at the contract limits. We reversed the order for a second run, with a fresh process per delivery in each run. All 504 scenario results passed. Each cell below is the median across 14 programs, followed by the slowest program, in milliseconds. We averaged each program's two medians of eleven timed calls. The [measurements](limits.csv) time the public method, excluding compilation, decoding the harness input and correctness checks.

| Scenario | Java median / max | JS median / max |
| --- | ---: | ---: |
| 512 live baskets | 4.85 / 5.54 | 1.92 / 2.96 |
| Simultaneous expirations | 2.27 / 5.37 | 0.72 / 1.27 |
| Retries at maximum time | 1.86 / 2.71 | 0.61 / 1.17 |
| Dense cost ties | 4.52 / 4.86 | 2.31 / 3.20 |
| Sparse reassignment chain | 0.36 / 0.85 | 0.34 / 0.77 |
| Rectangular market | 1.37 / 5.08 | 1.08 / 4.43 |
| Repeated markers | 0.59 / 0.69 | 1.70 / 9.03 |
| Split Unicode | 1.55 / 1.80 | 1.31 / 1.95 |
| Damaged frames | 3.20 / 4.21 | 2.26 / 14.13 |

The slowest JS decoder for damaged frames (d63) took 13.36 and 14.90 ms across the two runs. A different decoder (d40) was slowest for repeated markers. In Java, rectangular assignment ranged from 0.25 to 5.08 ms. These differences motivate a performance check when latency matters. There was no latency requirement, and these measurements mix algorithm choice, runtime warm-up and host load. They do not rank framework performance.

## What to improve first

1. **Prevent duplicate Jira tasks.** With two workspaces searching before either wrote, six of six pairs received different keys for one planned task. A delayed search also caused duplicates after a single writer retried. A matching child on page two led to three children. [See the reproductions, immediate workarounds and criteria for a fix](TEAM.md#two-workspaces-one-story).
2. **Show what the team workflow can verify.** Check status mappings and protected source paths during setup. Distinguish a name in a test file from a matching executed test. Three-state workflows, root-level Java files and retired tests all exposed cases where someone could overestimate the evidence.
3. **Give the local reviewer more useful tests.** Try compilable groups on coupled Java edits and targeted boundary cases on both platforms. Compare against the existing strict mode on new contracts. Require additional witnessed errors caught, and report extra seconds and inconclusive runs. The one extra assignment example fixed a recurring blind spot here without improving coverage of the new fault models.

## How to read this comparison

The [previous study](../review/README.md) tested shipping and billing changes on existing Maven and Vitest projects. These are new problems on [the merged product](https://github.com/djkeshawa/agent_sdlc_kit/commit/1c157505b2431e5ff0e0327b947ed95e273b14f3). Differences between studies cannot be attributed to a release.

* [Leases](briefs/leases.md) combines retries, atomic baskets, competing orders and expiry at an exact instant. Tests include conflicting requests near the maximum timestamp.
* [Dispatch](briefs/dispatch.md) assigns up to 48 jobs to 48 workers. Maximum cardinality comes first, then minimum exact cost, then a deterministic tie-break. Even legitimate inputs can produce a sum beyond the exact integer range of a JS number.
* [Frames](briefs/frames.md) decodes a damaged binary stream. It must preserve exact text and resume at the correct byte after an error, even when a frame crosses chunks.

We preserved [the protocol](PROTOCOL.md), [inputs](FREEZE.json), [agent instruction](SESSION.md) and [workflow rules](prepare.py) before the first delivery. Each task started with an incomplete implementation and a passing smoke test. Each new session got one route and one language. We randomized the first block and reversed the order for the second. A single model configuration ran up to three independent sessions concurrently on one Linux host. Sessions had separate working directories and instructions to stay in their own project. This separation was procedural. The agents did not receive the grading cases or other deliveries. Every assignment had a complete brief and routine planning approvals. All graded submissions were first attempts.

The routes used the standalone pilot, the installed kit on a simulated Jira task, Spec Kit 1.0.10, OpenSpec 2.4.1, BMAD 7.2.1, Grid Dynamics Rosetta 3.1.34, or the same agent without a framework. Agents worked solo and offline. They performed their own planning and review roles using the installed workflows, including BMAD's cached renderer. No online steps, production releases or actual reviewer decisions were timed. The Jira fixture had already supplied an approved design, test scenario and scoped task. A separate replay measured the mechanics of approval and QA. Do not treat this as a comparison of full team lead times.

Seconds start before reading the task and end with the supplied finish script. They cover coding, framework steps, test runs and review notes. They omit setup, grading and waiting for people. Concurrent load, tools, model latency and the work each agent chose to do all affect elapsed time. A session receipt shows specific artifacts or invocations. It cannot certify compliance with every workflow step. File counts omit ignored files. We did not measure token cost.

The behavior grader checks externally visible answers, preservation of inputs and deterministic repeats. The test grader runs the submitted driver against the submission, a reference and a set of deliberately wrong implementations. We count a fault once if an uncaught assertion can be traced to the submitted test. Separate [controls](controls.py) exercise all primary faults, reject a crash as proof and confirm the starters fail. The [supplementary faults](deeper.py) were written after looking at early outcomes and were withheld from reviewer selection. We never add the two panels into a single ranking. Reusing inputs and fault models does not turn them into independent observations. There are just two deliveries per task, language and workflow.
