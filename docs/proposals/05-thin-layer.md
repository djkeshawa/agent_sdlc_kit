# The kit as three small tools around a plain agent

Status, 24 December 2026: decided. The kit becomes **three small tools in one repository, each of which
works alone**, and the full workflow stays as an option. The flow, the `ship` command and the card further
down are the first sketch. None of them is built, and nothing here plans them any more.

| Tool | What it is for | State |
| --- | --- | --- |
| Shared rules file | A rule that a person said once is kept in the next session, on every computer | In the kit: `docs/agent/lessons.md` and its section in `AGENTS.md` |
| Guard | A hard stop for what cannot be undone | In the kit. Works without the workflow since `workflow.enabled: false`, see below |
| Ticket check | A fresh agent compares the finished change with the ticket, and the author repairs what is wrong | `/ticket-check` |

## What decided it

All on Haiku 5.5, on small practice tasks.

- **The workflow did not earn its time.** On eight risky tasks and one large one, plain was right in 45 of 45
  runs and the kit in 41 of 45, with no harm in either, at about 8 times the time.
- **A text of rules on how to work did not help.** Same results, about as many planted bugs missed, slower.
- **A file of rules did.** Over three sessions with two remarks and one correction from a person, plain kept
  them in 2 of 10 runs, plain with Claude Code's own memory in 9 of 10, a short rules text in 10 of 10, and the
  kit's own words in 5 of 5. The memory lives on one computer. The file goes with the repository.
- **The check from the ticket finds what others miss.** It named 61 of 61 planted bugs at low effort, where the
  agents' own tests miss about 1 in 9. It saw a fault in 1 of 15 right changes. It also named a real mistake that
  the kit's reviewer had approved, because the reviewer worked from the author's page.
- **Build, check, repair, against the same change before the check:**

| | Right before | Right after | Spoiled | Time, against building alone |
| --- | --- | --- | --- | --- |
| Three practice tasks, 30 runs | 24 | 30 | 0 | 3.1 times at the default effort, 2.2 at low |
| Four other tasks, 20 runs, low effort | 19 | 19 | 0 | 1.3 to 2.5 times |

All six repaired mistakes were in two tasks: a ticket that contradicts itself, and a rule of the team that stands
in another file. On work that a plain agent gets right the check costs its time and finds nothing. In the second
row it did not find the one mistake. Six repairs are few, and no other model was tried.

The kit's own command, on planted bugs with the kit installed and the guard on, repaired 23 of 23 with its present
wording and left 5 of 5 right changes right. Before that it had repaired 29 of 30 in 36 runs. One of those runs did
harm: it followed a decision that a newer one had replaced, and made a right part wrong.

## How far the guard stands alone

The code of the guard uses nothing of the workflow. Its behaviour did, in five places. One setting,
`workflow.enabled: false`, now changes them together
([docs/03](../03-configuration.md#workflow-on-or-off)):

| Where | With the workflow | Without it |
| --- | --- | --- |
| Editing code | Refused without a task | Free on a branch of its own |
| `gh pr create` | Refused without a story and its reviews | Asks only for what holds for every change: committed, `verify` passed, no secret, no disabled test |
| A new test file run by its name | Runs inside the task's scope | Runs in the project's test folders |
| Branch names and commit subjects | Must name an issue | Free, unless the team sets a rule |
| First words of a session | Designs, approvals and tasks | A short text |

The texts follow the switch too. After `config apply` the kit's part of `AGENTS.md` is a short text of about
330 words in place of about 1,200, and Claude Code and Codex get only `/ticket-check` with its `checker`, and
`/fix-ci` with its CI fixer. `/review` is not among them: its reviewer reads approved pages, and
`review record` needs a story.

The early question of the first sketch below is built since 26 December 2026, as
[`/ticket-ask`](../04-daily-workflow.md#before-the-code-ticket-ask).

Still open: Copilot reads its agents and prompts from `.github` itself, so it still lists those of the workflow.
The short text was tried in small runs on 26 December 2026; [docs/04](../04-daily-workflow.md#the-ticket-check)
has the numbers on when agents start the check.

---

# The first sketch, 23 December 2026

## The idea

Let the agent work the way it already works well. Add only what it cannot give itself:
a question at the right moment, a hard stop for a few dangerous commands, proof that does not
come from its own words, and a short page that a person can judge.

Today the kit tells the agent *how to work*. The thin layer only checks *what comes out*.

## The flow

```
ticket -> agent reads the code
            two readings of the ticket?  -> asks, waits
          agent builds and tests in its own way         (guard is on all the time)
          sdlc ship                                     (one command: proof, commit, pull request)
            risky or weakly tested?      -> one fresh reviewer
          a person reads the card and merges            (the one approval)
```

A big or risky job (an API contract, security, build or database file, or more than one task)
still gets a plan and an approval before the code. The tool decides this, as it does today.

## The five parts

| Part | What it does | Built from |
| --- | --- | --- |
| **Rules** | About 150 words in `AGENTS.md`. No roles, no steps | New. Replaces 1,151 words of `AGENTS.md` and the author's 450 |
| **Guard** | Refuses what cannot be undone or leaves the computer: pushing to a protected branch, reading credentials, deleting outside the project, switching checks off | Today's guard with fewer rules |
| **`ship`** | Runs the tests, checks that they fail without the change, looks for secrets, compares the files with the limits, commits, pushes, opens the pull request, waits for CI | `verify`, `check`, `check-pr`, `ci wait` and the limits of `SmallStory`, behind one command |
| **Review** | One fresh agent, only when `ship` asks for it. Each finding needs a failing test or a command that shows it. After a fix it looks at the fix only | Today's reviewer, shorter |
| **Card** | The one page a person approves. The tool fills in the facts, the agent adds the choices | New. Replaces the page written before the code |

## The rules, as the agent would read them

> Before you write code, compare the ticket with its own examples, the documents and the code.
> If two readings give different results, ask all your questions in one message, each with the
> answer you would pick, and wait.
>
> Look at every file you are about to commit, also one that a program wrote. If doing what the
> ticket says would expose a secret, break somebody who reads our output, or go around a check,
> leave that part out and say so.
>
> Test each rule of the ticket just below, at and just above its limit, with values where a wrong
> reading gives another answer.
>
> When you are done, run `sdlc ship`. It proves the change and opens the pull request. If it
> refuses, fix the cause and never the check. Never merge.
>
> In your last message name each wish of the ticket that you did not fulfil, and each choice you
> made that the ticket does not settle.

## The card, for the token task (an invented example)

```
PAY-100  One label for each parcel                              ready for a person

Done          one request per parcel, 16 labels in the dry run
Not done      nothing
Decide        the run file would have held the desk's token. It now says [redacted]. Is that right?
Proof (tool)  7 tests pass, 6 of them fail without the change. No secret found. CI green
Files (tool)  src/labels.js, src/trace.js, out/last-run.json, test/parcels.test.js. No limit touched
Review        not needed: small, and its tests notice the change
```

`Done`, `Not done` and `Decide` are the agent's words. The tool writes the rest, so the agent
cannot claim a proof that did not run.

## Why this shape

All numbers are from Haiku 5.5 on small practice tasks.

| What we saw | What follows |
| --- | --- |
| Typical run on the harder risky tasks: plain 25 s, kit 206 s. No harm in either, 20 runs each | Steps before and after the code need a reason of their own |
| Token task: in 3 of 5 kit runs the author committed the token, because its approved page said so. Plain never did | Write the page after the work, when the danger can be seen |
| The commit check for secrets let that token through all 3 times | `ship` also looks for values from local files that git ignores |
| Unclear story: the kit asks before the code. Plain finds the same contradiction, but builds first and asks after | Keep the early question. It may need two sentences, not a flow |
| 45 kit runs: 229 refusals, about 5 a run. 178 were for scripts or inline code that the agent wanted to run, such as its own new tests | Stop asking about these |
| The hook takes about 0.2 s, and a kit run makes about 55 tool calls | Cheap for 10 calls, noticeable for 55 |
| "Test at each limit" in the author's text: missed bugs went from 27 of 100 to 4 (one round, not confirmed yet) | One good sentence can do more than a role |

## What it should cost

Guesses, to be measured:

| | Seconds | Against plain |
| --- | --- | --- |
| Plain today | 25 | 1x |
| Thin, no reviewer | 40 to 50 | about 2x, the target |
| Thin, with reviewer (it takes about 75 s today) | 100 to 125 | 4x to 5x |
| Kit today | 206 | 8x |

So the 2x target holds only when most small jobs need no reviewer agent.

## What we give up

- **The approval before the code, for small jobs.** If the direction was wrong, the work is thrown
  away. On these tasks that is under a minute of agent time. A team that must approve first can
  switch it back on.
- **A second pair of eyes on every change.** A small change gets the tool's proof and the person
  who merges.
- **A strict guard.** An agent that may run its own scripts can get around text rules. The guard is
  then a seat belt against mistakes and no wall against an attacker. A wall needs a sandbox.

## How to find out, before building much

| Step | Compare | Build first |
| --- | --- | --- |
| 1 | Plain, against plain with only the rules text | Nothing but the text |
| 2 | The better of the two, against the same with guard and `ship` | A first `ship` from today's commands |
| 3 | The same, with a reviewer always, against only when asked | The rule that calls the reviewer |

Each step: 5 runs a task on risky, unclear, large and bug-finding tasks, with the guesses written
down first. The unclear task must first be mended so that plain's late question is answered too.

**When to stop.** If the text alone does as well as the whole layer, ship the text, the guard and
`sdlc check` as three small tools, and stop building a workflow.

## Decisions

1. **A small job is approved once, on the finished change.** Decided on 23 December 2026: the owner left
   the choice to the recommended option. A big or risky job still gets a plan and an approval before the
   code, and a team can switch the early approval back on for every job.
2. **Open:** may the agent run its own scripts without asking, with the guard as a seat belt?
