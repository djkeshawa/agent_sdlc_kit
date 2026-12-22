# Does the revised kit do better on new tasks?

**No, not on small tasks.** Its programs were about as correct as everyone else's. It took about ten times as long as a plain agent and cost about fifteen times as much. The revised versions were level with the original. No kit version received a favourite vote for creative work.

The study ran on 21 and 22 December 2026 with workers on `gpt-6.1-terra` at high effort. Each workflow ran once per task, so small differences mean little. The [method](AUDIT.md) and [one row per run](results.csv) are here. `python3 summarize.py` prints every number below.

## Seven finished tasks

| | Original kit | Plain agent | Ratio |
| --- | ---: | ---: | ---: |
| Agent time | 85.1 min | 8.7 min | 9.8 |
| Estimated cost | $3.13 | $0.21 | 15.0 |

Over 17 pairs on the same task, a revised kit took 0.96 of the original's time (median) and 0.96 of its cost. With one run each, that is no measured change.

## Correctness

On six of the seven tasks every workflow passed every behavior check. Two differences remain:

- On `dispatch`, the kit, OpenSpec, Spec Kit and Rosetta passed all 140 exact-arithmetic checks. The plain agent and BMAD passed 131.
- On `press`, nobody passed all 50 checks. The original kit led with 49, OpenSpec had 48, the plain agent 47 and Spec Kit 46. BMAD and Rosetta have no result there.

## Planted bugs

Each delivered test suite met wrong versions of the program. A bug counts as caught when a test fails by assertion. These are the four tasks where every workflow could be scored.

| Workflow | Caught | Minutes | Cost |
| --- | ---: | ---: | ---: |
| Spec Kit | 40/46 | 14.6 | $0.53 |
| BMAD | 40/46 | 20.5 | $0.94 |
| Rosetta | 38/46 | 16.8 | $0.84 |
| Original kit | 38/46 | 37.7 | $1.33 |
| OpenSpec | 37/46 | 12.3 | $0.51 |
| Plain agent | 34/46 | 4.1 | $0.10 |

The kit caught four more than the plain agent for nine times the time.

## Creative work

Three AI reviewers saw anonymous screenshots of three tasks, marked four criteria from 1 to 5 and named a favourite. These are model judgments. No people took part.

| Workflow | Mean mark | Favourite votes of 9 |
| --- | ---: | ---: |
| Rosetta | 4.25 | 2 |
| Plain agent | 4.08 | 7 |
| OpenSpec | 3.75 | 0 |
| Spec Kit | 3.67 | 0 |
| BMAD | 3.50 | 0 |
| Original kit | 3.50 | 0 |
| Revised kits (8 entries) | 3.44 | 0 |

The creative wording added after the third revision has not been judged.

## What was stopped

`launch`, `radio`, `fable` and `span` have no finished kit delivery. The study ended when the credits for its model ran out, and another model would not be comparable. The rows of the workflows that did finish them stay in the table.

## What follows from it

- **The checks are not the likely cost.** In [an earlier study](../hard-flows/README.md) one agent used the kit with an approved design and finished ahead of all four other frameworks. Here the work passed through at least five roles, and each started by reading the same material. The next step is one author and one independent reviewer for small work.
- **These tasks are too easy to show what the kit is for.** Hidden checks rarely separate the workflows. Risky requests, unclear stories and large codebases need their own tasks.
- **More creative wording did not help.** The next attempt compares structures, such as several drafts and a choice from pictures.
