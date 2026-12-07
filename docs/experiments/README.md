# Experiments

Inputs and results of the experiments in [proposal 02](../proposals/02-mandate-direction.md),
section 9.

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

## Ledger simulation

`ledger/simulate.py` simulates the ledger of section 6.6 and checks each number the section
states. `ledger.md` has the results: where they agree with the plan, where they differ, and the
assumptions added. Run `python3 docs/experiments/ledger/simulate.py --check` for the exact part
only.
