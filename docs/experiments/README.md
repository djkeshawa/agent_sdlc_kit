# Experiments

This directory includes the inputs and results for section 9 of
[proposal 02](../proposals/02-mandate-direction.md) and subsequent comparisons.

## The final comparison (60 runs, 26 December 2026)

[Results](final-comparison/RESULTS.md), [protocol](final-comparison/PROTOCOL.md) and [instructions](final-comparison/README.md) for the three small tools
against a plain agent and four frameworks on ten new tasks with hidden checks.

## Does the delivered change work?

[The outcome audit](outcomes/AUDIT.md) traces failures in design handoff,
review and QA. [The comparison](outcomes/README.md) covers an asynchronous
bug, a performance refactor and an offline browser tool. It separates program
behavior, regression strength and delivery cost. [The timing study](outcomes/PERFORMANCE.md)
measures the engine separately.

## Does it carry over to new tasks?

[The transfer study](transfer/README.md) runs the kit, four frameworks and a plain
agent on new small tasks and creative briefs. The kit is about ten times slower than
the plain agent there and wins no creative vote.

## Matched Java and JavaScript tasks

[Hard changes and the Jira flow](hard-flows/README.md) compares 84 independent
deliveries across seven workflows. It separates program behavior, test strength
and delivery time. The [team experiments](hard-flows/TEAM.md) cover approval
freshness, duplicate sub-tasks, three-state workflows and test links.

## Local verification

[Review and handoff](review/README.md) compares the pilot on the same Java and
JavaScript tickets before and after two revisions. It includes per-session
results, the scoring rules and a script to recalculate the tables.

[Which fix can disappear?](isolate.md) compares weak and strong Java and Node
tests across the baseline, the full CLI and the pilot. Run it offline with
temporary Git repositories.

## E-A: what the short review view loses

`e-a-tasks.json` lists the 60 tasks selected for experiment E-A from
[CRBugBench](https://github.com/malusamayo/CRBugBench): 30 from its `fix` track (a pull request
introduced a bug that escaped review) and 30 from its `comments` track (a reviewer caught the
bug). All 60 are Java projects that build with Maven, from 13 repositories; 47 of the pull
requests change test files.

Only task ids, repository names and base commits are recorded here. The benchmark states no
licence, so none of its content is copied. The benchmark has a container image for each task;
this experiment pulls and runs none of them (see `e-a/protocol.md`).

Not verified: the build tool was checked at the base commit of one task per repository, and
"changes test files" is read from file paths in each task's diff.

### Phase A: the first 30 tasks, without test runs

Phase A takes the 30 tasks marked `"phase_a": true` in `e-a-tasks.json`: 15 of each track, from 7
repositories. Each project is cloned from its own public repository. No container of the
benchmark is pulled or run. No test is run: `sdlc check --mandate` is called with `--no-run`.

Two selected tasks carry a `note`: a probe found them unusable. They are not in phase A.

`e-a/harness.py` is the part of phase A that needs no model. It is one Python file with no
dependency. It needs Python 3.11 or newer (it reads `task.toml` with `tomllib`), and so does
`e-a/draft.py`, which imports it. Every input is a local path, and every result goes to a folder
outside this repository.

| Command | What it does |
| --- | --- |
| `tool` | Compiles the kit's tool into a folder outside any `.agent` folder |
| `prepare` | Makes a repository from a task folder and a clone of the project. Its branch `main` is the base commit. Its branch `change` is `main` and the task's diff, as one commit. It also makes `drafter/`: the title and description of the pull request and the project at the base. That is all a mandate drafter may see |
| `check` | Puts a mandate into that repository, runs `sdlc check --mandate <id> --base main --no-run`, and saves the output, the exit code and `verdict.json` |
| `views` | Writes the two texts a reviewer gets. `full.txt`: title, description and the whole diff. `short.txt`: the mandate's card, each line of the verdict that is `unknown`, `violated` or `not run`, and one hunk. Counts go to `views.json` |
| `summarise` | Prints one table over all tasks: ids, tracks, verdict words and counts. Only this table is meant to be published |
| `self-check` | Runs all of it on the made-up task in `e-a/sample/` and compares. Exit code 1 on a difference |

```bash
H=docs/experiments/e-a/harness.py
python3 $H tool --out ~/e-a/classes
git clone --filter=blob:none https://github.com/netty/netty ~/e-a/clones/netty
python3 $H prepare --task ~/e-a/tasks/netty_comment10919 --clone ~/e-a/clones/netty --work ~/e-a/work
# a drafter writes mandate.json from a copy of ~/e-a/work/netty_comment10919/drafter/
python3 $H check --prepared ~/e-a/work/netty_comment10919 --mandate mandate.json --classes ~/e-a/classes
python3 $H views --prepared ~/e-a/work/netty_comment10919 --mandate mandate.json
python3 $H summarise --work ~/e-a/work
```

The task folder holds three files of the benchmark: `instruction.md`, `task.toml` and
`pr_to_review.diff`. You fetch them yourself, to a folder outside this repository.

How to read `verdict.json`:

- **The scope ends `AMENDED`, not `INSIDE`.** A run without people cannot approve a mandate. The
  harness records the scope as the tool gives it. It adds `would_be_inside`: true for `INSIDE`,
  and for `AMENDED` when the only cause is that the mandate is not approved. The tool names the
  cause. The other cause, a mandate edited after its approval, does not count as inside.
- **"Silent" has two definitions.** `silent_all_satisfied`: would be inside, and every obligation
  is `satisfied`. `silent_none_violated`: would be inside, and no obligation is `violated`.
  Without test runs obligations 3 to 5 are always `not run`. So in phase A
  `silent_all_satisfied` is never true. Where it is not already false (the change is outside, or
  a line is `violated` or `unknown`), it reads "not measurable without test runs", in
  `verdict.json` and in the table, as the protocol says. Only `silent_none_violated` can differ
  between tasks.
- **The hunk in `short.txt` does not depend on the verdict.** It is the hunk with the smallest
  SHA-256 of `<task id>\n<file path>\n<hunk header line>`.
- **A task that cannot be prepared is recorded as "not prepared", with the reason.** The diff
  must apply to the base commit exactly as it is written. Its lines are cut where git cuts them,
  at line feeds only. A carriage return or a form feed inside a line is part of that line.

What the harness does not do:

- It runs no test. Nothing is known about obligations 3 to 5.
- It uses no model. It drafts no mandate and reviews nothing.
- It never approves. It writes no approval record and never calls `sdlc mandate approve`. So the
  card in `short.txt` has no "this fails if" sentence.
- It fetches nothing of the benchmark and opens no connection of its own. One step can reach
  the network: when the clone is a partial clone, `prepare` asks git to fetch the files of the
  base commit from the clone's own remote.
- It copies nothing into this repository. A work folder inside any checkout of it is refused:
  the one the harness runs from, the main checkout, and every worktree. If git cannot list
  them, every work folder is refused.

Two things to know before a drafter is run:

- `instruction.md` of a task also speaks to the benchmark's own review agent. `prepare` keeps only
  the title and the description, for the drafter and for `full.txt`.
- A task's id names its track, and in the `fix` track the pull request that fixed the bug.
  `drafter/` does not hold the id, but its path does. Give the drafter a copy under another path.

#### The drafter: `e-a/draft.py`

`e-a/draft.py` is step 2 of [the protocol](e-a/protocol.md): a model writes the mandate, and the
tool finishes it. It runs between `prepare` and `check`.

```bash
D=docs/experiments/e-a/draft.py
python3 $D draft --prepared ~/e-a/work/netty_comment10919 --classes ~/e-a/classes
python3 $H check --prepared ~/e-a/work/netty_comment10919 --mandate ~/e-a/work/netty_comment10919/draft/mandate.json --classes ~/e-a/classes
python3 $D self-check
```

- **Where the drafter works.** A copy of `drafter/checkout` as `project/`, in a new temporary
  folder that holds nothing else. No relative path from there reaches the diff, `task.toml` or
  any other task. The copy is removed after the call.
- **What it gets.** `prompts/drafter.md` with the request filled in, on stdin. The command is
  `claude -p --model opus --effort high --tools "Read,Grep,Glob"`, with flags that keep the
  user's own settings, hooks, `CLAUDE.md`, skills, plugins and MCP servers out. `draft.json`
  records the exact command.
- **The answer must be one JSON object and nothing else.** Text or a code fence around it is
  refused with a fixed message. It is never mended.
- **The tool finishes the draft at the base.** The answer becomes `docs/mandates/change.json` on
  the branch `main` of `repo/`, and `sdlc mandate draft change` runs there. A test that must
  stay true is locked at its blob of the base commit. The id is always `change`, so nothing of
  the task's id reaches the drafter.
- **Repairs.** When the tool refuses, the drafter is called again with the same prompt, then
  `prompts/drafter-repair.md`: its last answer and the tool's message, word for word. After two
  repairs that are still refused, the outcome is "no mandate".
- **What is saved** under `draft/`: for each attempt, the prompt, what the drafter printed, its
  answer and the tool's message. Also `draft.json` (outcome, repairs, the model the CLI names,
  turns, cost and seconds as the CLI reports them, and the number of permission denials) and
  `mandate.json`, the finished mandate.
- **Reads outside the folder are flagged.** Every path a tool call names is checked while the
  copy still exists, so a link in it is followed to where it leads. A draft that read outside
  its folder is kept, and `draft.json` lists the paths under `outside_reads`.

`--drafter-cmd` puts any command in place of the model. It must print what
`claude -p --output-format stream-json --verbose` prints. The self-check uses this with stub
drafters on the made-up task. It never approves, and it writes no approval record.

#### The reviewer and the judge's folder: `e-a/review.py`

`e-a/review.py` is steps 5 and 6 of [the protocol](e-a/protocol.md). It runs after `views`. The
reviewer is Claude Fable 5.2 (see the section of 2026-12-08 in the protocol). It imports
`harness.py` and `draft.py`, so it needs Python 3.11 too.

| Command | What it does |
| --- | --- |
| `review` | One review of one task with one view, `full` or `short`. The view is what `views` wrote for `draft/mandate.json` of the task (`--mandate` names another). The reviewer runs as the drafter does: in a fresh copy of `drafter/checkout`, in a temporary folder of its own. Results go to `review/<view>/` |
| `pack` | Makes the judge's folder. For each task with both reviews, one file with the two lists of findings under the labels `X` and `Y`. A secret drawn at random decides the labels. It goes to a key file outside that folder. `pack.json` holds the SHA-256 of the key file and the tasks left out, with the reason |
| `tally` | Reads the judge's words, checks the key file against `pack.json`, opens the labels, and prints the counts: per view, and paired, for all tasks, for those in exception review, and per track |
| `self-check` | Runs all of it on the made-up task with stub reviewers, and `pack` and `tally` on made-up reviews. Exit code 1 on a difference |

```bash
R=docs/experiments/e-a/review.py
python3 $R review --prepared ~/e-a/work/netty_comment10919 --view full
python3 $R review --prepared ~/e-a/work/netty_comment10919 --view short
python3 $R pack --work ~/e-a/work --out ~/e-a/judge --key ~/e-a/key.json
# the judge writes judgements.json: {"<task id>": {"X": "found", "Y": "not found"}, ...}
python3 $R tally --work ~/e-a/work --pack ~/e-a/judge --judgements judgements.json --key ~/e-a/key.json
```

- **The prompts.** The full view fills `prompts/reviewer-full.md` with `task/pr.md` and
  `task/change.diff`. These are the two parts `full.txt` is made of, and `review` checks that
  `full.txt` is still exactly them. The short view fills `prompts/reviewer-short.md` with
  `short.txt`.
- **The two runs share nothing.** Each run gets its own new copy of the files at the base. It
  holds no diff, no card, no view and no other review.
- **The answer.** It must be `{"findings": [...]}` and nothing else. Each finding needs `file`,
  `line` (text or a whole number) and `what`. Only these three are kept. When the answer is not
  that, the same prompt is sent once more, with no hint. A second bad answer gives "no readable
  findings". Of more than five findings the first five count. A command that fails gives "not
  reviewed": run it again.
- **What is saved** under `review/<view>/`: for each attempt, the prompt, what the reviewer
  printed and its answer. Also `review.json`: the outcome, the findings that count, the model,
  turns, cost and seconds, the command, and every path a tool call named outside the run folder.
- **The judge's folder holds findings only.** No task file names its view. The judge does not
  open the key file. `tally` refuses a key file whose SHA-256 is not the one in `pack.json`. It
  also refuses a word other than `found`, `not found` or `unclear`, a task missing or one too
  many, and reviews that changed after the pack.
- **Exit codes of `review`:** 0 reviewed; 2 no readable findings; 3 a wrong input, or not
  reviewed.

#### The result of the first 30 tasks

[e-a/results-phase-a.md](e-a/results-phase-a.md): the review with the full view found the known
bug in 19 of the 30 tasks, the review with the short view in 8. That meets the condition of the
plan's stop rule on this half; the rule is decided on the 60.

#### The result of the second 30 tasks, and of the 60

[e-a/results-second30.md](e-a/results-second30.md): on the other 30 tasks, run in a cloud session,
the full view found the known bug in 15 and the short view in 6. Pooled over the 60 and paired by
task, 34 and 14: the short view's recall is under half of the full view's, so the stop rule's
condition is met. The margin is three tasks, and it would not be met if the unclear judgements
counted as found.

## Ledger simulation

`ledger/simulate.py` simulates the ledger of section 6.6 and checks each number the section
states. `ledger.md` has the results: where they agree with the plan, where they differ, and the
assumptions added. Run `python3 docs/experiments/ledger/simulate.py --check` for the exact part
only.
