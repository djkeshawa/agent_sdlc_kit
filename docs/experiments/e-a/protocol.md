# E-A, phase A: the protocol

Written and committed before any task was run. The plan is
[proposal 02](../../proposals/02-mandate-direction.md), section 9, "Experiment E-A". This page
says how phase A is run, what is counted, and where it leaves the plan. Nothing here is changed
after the first result; a change after that is a new, dated section at the end.

## What phase A is

The first 30 of the 60 selected tasks (`../e-a-tasks.json`): 15 where the bug escaped review
(`fix`) and 15 where a reviewer caught it (`comments`), from seven repositories. The check runs
without test runs (`--no-run`). Each project is cloned from its own repository on GitHub. No
container of the benchmark is pulled or run, and none of its scripts.

## The steps for one task

1. **Prepare.** A git repository with the base commit, and the pull request's diff as one commit
   on top of it.
2. **Draft.** A model writes the mandate from the request alone. It works in a copy of the files
   at the base commit with no git history, and it can only read files: no shell, no network. It
   never sees the diff, the known answer, or anything of the benchmark but the request.
   The prompt is `prompts/drafter.md`. The tool then finishes the draft at the base commit
   (`sdlc mandate draft`). When the tool refuses the draft, its message goes back to the drafter,
   at most twice; each time counts as one repair. A draft still refused after two repairs ends
   the task as "no mandate".
3. **Check.** `sdlc check --mandate <id> --base main --no-run` on the change.
4. **Two views.** The full view: the request and the whole diff. The short view: the mandate as
   the card the tool prints, every line of the verdict that is not `satisfied`, and one hunk of
   the diff. The hunk is the one with the smallest SHA-256 of the task id, the file path and the
   hunk's header line, so that nothing of the verdict or of the answer chooses it.
5. **Review, twice.** A model of another family reviews the change once with each view. It
   works in the same copy of the files at the base commit, reads only, with no network. The two
   runs are separate and share nothing. The prompts are `prompts/reviewer-full.md` and
   `prompts/reviewer-short.md`. Each review gives at most five findings.
6. **Judge.** Each review is compared with the known answer by the rule below.

## Models

| Step | Model | Setting |
| --- | --- | --- |
| Draft | Claude Opus 5.5 | effort high; tools: read, search by name, search by content |
| Review | a Codex model of OpenAI, one for all reviews | effort high; read-only sandbox; no web search |
| Judge | Claude Fable 5.2, the lead session | the rule below, without knowing which view a review had |

The review model is fixed before the first review and named with the results. The one first
chosen, gpt-6.1-sol, turned out not to be offered to the account in use; a trial on a made-up
task, not one of the benchmark, showed that.

The request is the pull request's title and description as the benchmark ships them, with the
benchmark's own instructions to a reviewer cut off.

## The judging rule

A review **found** the bug when at least one of its findings names the same defect as the known
answer: the same wrong behaviour, from the same cause, in the file or the function the answer
names. A finding in the right file about another problem does not count. A finding that names no
behaviour ("may cause errors", "needs more tests") does not count. Each review is judged as
found, not found, or unclear; unclear counts as not found and is reported as its own number.

The judge gets, for each task, the known answer and the two lists of findings under the labels
X and Y. Which label is which view is set by a fixed random seed and is opened only after all
60 judgements are written down.

## What is counted

1. **Silence.** The number of the 30 buggy changes that the check lets through quietly. Two
   counts, because the plan words it in two ways: (a) the scope would be `INSIDE` and no
   obligation is `violated` (section 6.5); (b) the scope would be `INSIDE` and every obligation
   is `satisfied` (section 9). Without test runs, obligations 3 to 5 are `not run`, so (b) cannot
   be reached in phase A; it is reported as "not measurable without test runs".
2. **Information.** For each view, the number of tasks whose review found the bug, and the four
   paired counts: found with both, with the full view only, with the short view only, with
   neither. Given for all 30 tasks, and for the tasks that would be in exception review
   (count 1a), which is where the short view would be used.
3. **Load.** Per mandate: the number of lines of the card, the number of verdict lines in the
   short view, the size of the two views, and the number of repairs.

Counts are given per track too. No rate is given with a margin tighter than the counts carry:
15 per track is half of what the plan sized.

## The plan's stop rule

"The exception view's recall in E-A, pooled over the sixty tasks and paired by task, is under
half of the full diff's" ends the lighter review modes. Phase A is 30 of the 60. Its counts are
reported against this rule, and the rule is decided on the 60.

## Where phase A leaves the plan

- **The request is not the issue text.** The benchmark ships the pull request's title and
  description, not the issue. The author wrote them after the code, so they may say more about
  the change than an issue would.
- **No approval.** `sdlc mandate approve` needs a person. Without it the scope is `AMENDED`,
  never `INSIDE`. Phase A counts a scope that is `AMENDED` only for want of an approval as
  "would be `INSIDE`", and says so in every table. No approval record is written.
- **No blind first line.** The approver's own "this fails if" sentence does not exist here.
- **No test runs.** Obligations 3 to 5 are not checked. A later phase B runs the tests.
- **The judge is one model with a rule**, not the benchmark's panel of three, which would send
  the tasks' content to a third party.
- **The drafter may know the project.** These are public repositories; a model may have seen
  the later code. The prompt forbids using it; nothing can prove it did not.
- **Two of the 60 tasks cannot be run as listed** (one is an Ant project, one needs Java 6).
  They are not among the 30.

## What is published

Task ids, repository names, base commits, verdicts and counts. The benchmark states no licence:
none of its text, diffs or comments is committed, and none of the models' output that quotes
them.

## 2026-12-06: changes made before any task was run

No task of the benchmark had been drafted, checked or reviewed when these were made. The trials
behind them ran on the made-up task in `sample/`.

- **One sentence added to the drafter's prompt.** In the trial the drafter named the same test
  file as a scenario and under `mustStayTrue`. The tool locks a `mustStayTrue` file, so a change
  that adds a test to it breaks obligation 1, and the task would count as not silent for that
  alone. The prompt did not say that such a file is locked; the format does
  (`spec/mandate-v0.md`). The prompt now says it, in the `mustStayTrue` item.
- **One more count.** Beside count 1, the number of tasks whose obligation 1 is `violated` is
  given on its own, so that a reader sees how much of "not silent" comes from a locked test the
  change edited.
- **The repair text.** `prompts/drafter-repair.md` is what goes around a refused answer and the
  tool's message. It adds no hint of its own.
- **The drafter's command.** It is `DRAFTER` in `draft.py`: the settings of the table above,
  and flags that keep out what belongs to the person running it (their settings, hooks, memory
  files, skills, plugins and MCP servers). The model works in a fresh copy of the base files
  with nothing of the task beside it; every path its tools name is recorded, and a draft with a
  path outside that copy is kept and marked.
- **A third end of the drafting step.** "Not drafted": the model's command itself failed. Such a
  task is run again; it is not "no mandate".

## 2026-12-08: the review model, changed before any review was run

No review of a task of the benchmark had been run when this was made. Steps 1 to 4 had been run
on the 30 tasks, so the counts of silence and of load were known. Nothing of them is changed
here.

- **The reviewer is Claude Fable 5.2**, effort high; tools: read, search by name, search by
  content; with the flags of the drafter's command that keep out what belongs to the person
  running it. The Codex models that were tried (gpt-6.1-sol, gpt-6.2-astra) are not offered to
  the account in use. The owner decided to let Fable review. The command is `REVIEWER` in
  `review.py`.
- **What this costs.** The reviewer is no longer of another family than the drafter: both are
  Claude models. A reviewer may read a mandate the way its drafter meant it more easily than an
  outside reader would, which can favour the short view. And the judge is the same model as the
  reviewer, in another session: it may read its own wording more kindly. The judge still does
  not know which view a review had, so this cannot favour one view by itself; it can raise both
  counts. Both limits are named with the results.
- **An answer that is not the JSON asked.** One more run with the same prompt: a new call, with
  no hint. If that answer is not the JSON asked either, the review has "no readable findings":
  it is judged as not found and reported as its own number. Of an answer with more than five
  findings the first five count. A reviewer command that fails (no result, an error, a time-out)
  is "not reviewed" and is run again; it is not a review.
- **The labels X and Y.** `review.py pack` draws a secret at random and keeps it in a key file
  outside the folder the judge reads. For a task, X is the full view when the first byte of the
  SHA-256 of the secret, a line feed and the task id is even; else X is the short view. The
  judge's folder holds the SHA-256 of the key file, so that the key can be shown to be the one
  drawn before the judging. The key file is opened only after all judgements are written down.
- **What the judge can still see.** A finding may give its view away by its words, for example
  by naming the mandate. The findings are passed on as they are; this is a limit, not a rule.

## 2026-12-08: the second 30 tasks, run in a cloud session

Written after the second half was run and judged. Nothing of the sections above is changed. The
result is in `results-second30.md`.

- **Where it ran.** The 30 tasks whose `phase_a` is not true ran in a Claude Code cloud session,
  not on the owner's machine, so the downloads stayed off it. From the benchmark, only
  `instruction.md`, `task.toml`, `environment/pr_to_review.diff` and the ground truth file were
  fetched, at the pinned commit; the ground truth was kept in a folder the drafter and the
  reviewers never got. Each project was cloned with `--filter=blob:none --no-checkout`. No
  container, script or test of the benchmark was run.
- **Models.** Drafts by Claude Opus 5.5 and reviews by Claude Fable 5.2, with the commands
  `DRAFTER` and `REVIEWER` of the scripts unchanged; the CLI reported `claude-opus-5-5` and
  `claude-fable-5-2`. **The judge was `claude-opus-5-5` (Claude Opus 5.5)**, the model of the
  cloud session, as the session reports it. In the first half the judge was Claude Fable 5.2: the
  two halves were judged by different models. The judge used the rule above and the two rules of
  the first half's judge (`results-phase-a.md`), wrote all 30 judgements to a file, and only then
  opened the labels with `review.py tally`.
- **The two tasks that "cannot be run as listed" were run.** Both
  (`OpenRefine_fix1146_induce1079`, `netty_fix11358_induce1280`) are in the second half's list. The
  reasons they were called unusable (an Ant build; Java 6) concern building and testing, which this
  phase does not do. Both prepared and ran like the others, so they are counted; the result without
  them is given beside it.
- **The disk filled once.** Some projects' base trees are several gigabytes, and each draft or
  review copies the base files into a temporary folder. Six review runs and two draft runs failed
  while copying, before any model was called. They were run again; since no model had been
  called, none of them was a draft or a review, and every draft and review that counts is the
  first one that reached the model. To make room, the scratch repository `repo/` of a task was
  removed once its check and views were written, and `drafter/checkout/` once both reviews were
  done. Neither is read by the later steps. The OpenMetadata tasks, the largest, then ran one at a
  time.
- **Smaller differences.** The two reviews of a task ran at the same time, each in its own
  temporary folder as the script makes them. The tool ran with the container's
  `JAVA_TOOL_OPTIONS` and `_JAVA_OPTIONS` unset, so that the JVM's notice of them does not mix into
  the tool's output. Two short-view reviews were flagged for a read outside their run folder; in
  both, the path was the CLI's own file holding an earlier long tool result of that same call, not
  a file of another task or of the benchmark.
