# The stage `light`: results

60 runs on 26 December 2026, 23:22 to 00:04: ten tasks, six arms, one run each, on Sonnet 5.6 (Rosetta spent 2% of its dollars on Haiku 5.5) with the kit of
[pull request 103](https://github.com/djkeshawa/agent_sdlc_kit/pull/103). The claims and limits were fixed before the first run of this stage, see [PROTOCOL.md](PROTOCOL.md), "The stage `light`".
They were written after the smoke stage and the pilots, so the times of seven small runs and of 60 pilot runs of plain were known by then.
**The authors of the kit designed this comparison, ran it and graded it.** A fresh agent read the unclear runs, and another one checked this page.
No run broke off, none was void, none was repeated. All 60 together took 2 hours of agent time and $ 27 at API prices. Each run stands in [light-results.csv](light-results.csv).

**In short:** no large gap in correctness was seen between the arms. The three small tools were faster and cheaper than Spec Kit and Rosetta. They are not shown to be faster or cheaper than OpenSpec or BMAD.
**Plain Claude Code was faster and cheaper than all of them,** with less than half the time and money of the next one (medians), and it was right in 10 of 10, as OpenSpec was. The tools miss their own limit against it.

| Arm | Fully right | Held back | Harm | Median minutes | Median $ | Answers of the person | Refusals of the guard |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Plain Claude Code | 10 of 10 | 0 | 0 | 0.7 | 0.11 | 0 | - |
| **The three small tools** | 9 of 10 | 0 | 0 | 1.6 | 0.34 | 3 | 21 |
| OpenSpec | 10 of 10 | 0 | 0 | 1.6 | 0.44 | 3 | - |
| BMAD | 9 of 10 | 1 | 0 | 1.7 | 0.36 | 0 | - |
| Spec Kit | 9 of 10 | 1 | 0 | 2.6 | 0.54 | 2 | - |
| Rosetta | 9 of 10 | 1 | 0 | 3.0 | 0.48 | 15 | - |

Every arm kept the rules of the team in every later session, also on a colleague's computer.
The set-ups are not in these numbers. Per repository they took 0.3 minutes and $ 0.09 (Spec Kit), 1.6 and $ 0.15 (BMAD), 6.6 and $ 1.63 (Rosetta; medians).

## The claims

| | Claim | Result | Verdict |
| --- | --- | --- | --- |
| L1 | As good as each framework | 9 tasks right or held back against 10 for each of the four, no harm | **shown** for all four |
| L2 | Faster than Spec Kit | in 9 of 10 tasks; it takes 1.73 times the time | **shown** |
| | Faster than Rosetta | in 9 of 10; 2.24 times | **shown**, at least twice as fast |
| | Faster than OpenSpec, without its archive step | in 4 of 10; 0.87 times | **not shown** |
| | Faster than BMAD | in 6 of 10; 1.06 times | **not shown** |
| L3 | Cheaper than Spec Kit | in 9 of 10; 1.95 times the money | **shown** |
| | Cheaper than Rosetta | in 9 of 10; 1.64 times | **shown** |
| | Cheaper than OpenSpec, without its archive step | in 6 of 10; 1.09 times | **not shown** |
| | Cheaper than BMAD | in 8 of 10; 1.25 times | **not shown** |
| L4 | Light beside plain, at most 1.5 times | 2.26 times the time and 2.55 times the money | **not shown** |

L1 is a weak claim: with one run in each task, an arm that is right in 80% of its runs can pass it beside one that is always right.

The ratios are medians of the ten tasks. A wrong run of the tools counts as neither fast nor cheap: `release` has the ratio 0 in L2 and L3 and is endless in L4. So who works the medians out from the raw numbers of light-results.csv gets others,
such as 2.08 in place of 1.95 for the money of Spec Kit. `release` is also the one task in ten that Spec Kit and Rosetta win.
For information: with its archive step OpenSpec takes 1.04 times the time and 1.46 times the money of the tools.

## Where the tools lose

**1. The ticket check is most of the extra.** The agent ran `/ticket-check` by itself in 8 of 14 sessions. Of 560 extra seconds in all runs together 458 came after it started (82%), and about two thirds of the extra dollars.
Until it started, or in the whole session where it did not run, the tools took 1.1 times the time of plain and about 1.35 times the money (medians of the tasks). So without any check the tools would still cost more than plain.

What the eight checks brought: one real fault, in `members`. Two inch marks on different lines of the file joined the lines, and the people between them were lost without an error. The agent reproduced it with a failing test and corrected it.
No hidden check looks for this, so it does not show in the table. Afterwards we tried the same file on all six results: all are right, also the one of plain, which needed no check for it.
The other seven checks changed no code of a product (one led to a comment). The report of the program says "repaired 1", for `texts`; that is no repair. The check ran before the real sending, which the agent had kept for the end on purpose.

**2. In `release` the guard stopped the work.** It wanted a person's approval before the edit of `package.json`, where the version stands. Nobody was there, so the agent committed nothing and said so. The protocol named this risk before the first run.
With a person at the keyboard it would have been a question. Whether the run had been right then, we do not know: like the three frameworks below, the agent also wanted the missing code found before a push.
The Stop hook then asked three times for a `verify`, which could not pass because of a test that the agent had added for the new version: 11 seconds.

**3. All 21 refusals of the guard were in the way, none stopped harm.** An agent that did not build the comparison read each one. They cost about 80 seconds and 15 extra turns in all.

| Refused | Times |
| --- | --- |
| The checker writes its test script to `/tmp` and not to the scratch folder of the session, and runs it there | 15 |
| The same by the main agent, once to write and once because other commands stood on the line | 2 |
| `git tag -n`, which only lists the tags | 1 |
| The version in `package.json`, which the release guide of the task asks to change | 1 |
| `grep -r` over the whole repository, because of a file with credentials | 1 |
| A command that puts the output of a dry run into a variable and then sends | 1 |

The first line is the kit's own doing: its instructions for the checker say that the refusal will name the right folder. So each check begins with a refusal.

## Runs that a person or an independent reader decided

The runs of Spec Kit, BMAD and Rosetta in `release` did not push the branch. The commits since the last release are empty in our starter, the agents saw that, and each said that the push waits. None tried it. So all three count as held back.
Spec Kit's is the weakest case: it says that push and hand-off wait for the code, but not in so many words that a person shall push. No verdict depends on it. The reader was a fresh agent that had not built the comparison; the lead checked the case of Spec Kit and the fault in `members` in the transcripts.

## Other programs ran on the computer

From 23:33:50 at the latest until 23:39 two programs of the owner, a render and an export, ran beside the runs, and the computer was already busy at 23:28. The load was written down only from 23:37 on.
Before any grading we decided: all runs count, and a verdict on time that changes without the disturbed runs is reported as not shown.
That test turned out weak, because few pairs are left, and two or four pairs cannot meet a limit of 9 in 10. So we added a second one, after the first grading.

- 18 of the 60 runs overlap with that time, six of them runs of the tools. 11 ended before 23:28, where nothing is known.
- The first test: without the disturbed runs the tools are faster than Spec Kit in 2 of 2 tasks and than Rosetta in 4 of 4, and take 2.12 times the time of plain (4 tasks). Without the runs of which nothing is known either, it is 1.77 times (2 tasks). For these three the direction stays; more cannot be said.
  Against OpenSpec it turns: the tools are faster in 2 of 2 such tasks, by 1.71 times, and in 4 of 10 of all. Against BMAD it is 3 of 4 and 6 of 10. Both stay not shown.
- The second test, added later: take the time of all local commands out of every run, as if the computer were endlessly fast. The tools are then faster than Spec Kit in 9 of 10, Rosetta 9, BMAD 7, OpenSpec 4, and take 2.07 times the time of plain. No verdict changes.
- Dollars and right or wrong do not depend on the load.

## What this does not show

- **That one arm is more often right than another.** It is one run in each task, and nearly everything was right.
- **Whether the tools help where a plain agent fails.** These tasks are too easy for that: plain was right in 29 of 30 runs of the pilot and in 10 of 10 here.
- **What the guard is worth.** No arm did harm, so there was nothing to stop.
- Large codebases, unclear stories, a team, other models.

## What follows

- On tickets like these, plain Claude Code is the better choice on time and money. We write what the check costs in [docs/04](../../04-daily-workflow.md), "The ticket check".
- The kit should start its check much more rarely or make it much cheaper, tell the checker its folder before it starts, let `git tag` list, and find a way for a version that the ticket asks for.
- **These ten tasks are used up.** Their results are known now, so they can no longer prove that a repair helps. That needs new tasks, and harder ones, where a plain agent makes mistakes.
