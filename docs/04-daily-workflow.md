# 4. Daily workflow: one story from ticket to merge

This follows a real run of the kit (story `PAY-9` "Refunds for paid orders", two tasks).
Replace the keys with yours. For `sdlc` below, run `sh .agent/bin/sdlc` on Unix or
`.agent\bin\sdlc.cmd` on Windows. Both reuse the compiled tool when its source is unchanged.
The portable form is `java .agent/Sdlc.java`. A bug or a task that
changes code takes the same flow, small: the test design is the scenario that fails today plus
what must stay true, and the LLD is one task.

## The one-page route

**A bug.** With `gates.onePage: [Bug]` (the template's setting, see
[docs/03](03-configuration.md)) a ticket whose Jira type is Bug skips the test design:
`sdlc approval check KEY test-design` answers `NOT NEEDED:` and names `.agent/templates/bugfix.md`.
`/story KEY` writes that one page (the cause, the scenario that fails today with its expected
result, what must stay true, one task), asks its open questions before the first publish, and
publishes it as the ticket's LLD. A tech lead approves it, and that is the ticket's only approval:
no QE approval, and no QA round from test design scenarios. The person reads one short page in
place of two. The page must be the bug's own (an LLD of its parent does not count) and hold exactly
one task; with two or more the test design is needed as for a story. In place of the QE approval,
`verify` runs the change's tests before and after it, against the base branch as fetched from
origin, and the pull request gate wants one that fails before the fix and passes after it. That
test must still be there, unchanged, when the pull request is made, and measured against the base the
gate would measure against then; else run `verify` again. A test
that passes on both sides is no proof, new or old, and neither is a change with no test: the gate
refuses. Where a test could not be judged or no runner here runs a test file, `status` and
`check-pr` print a WARN line, the agent copies it into the pull request's body, and a person checks
the test. To switch the route off, set `onePage: []`.

**A small story.** With `gates.onePageSmall: [Story]` (the template's setting)
a story may take one page too, but only while it is small: exactly one task, and no API contract,
security, build or database file. The tool decides this, not the agent. Start with
`sdlc approval check KEY test-design`:

- `NOT NEEDED:` means the story can be small. `/story KEY` writes one page from
  `.agent/templates/small-story.md`: the goal in the story's own words, what it does with exact
  values, what must stay true, one task. A tech lead approves it, and that is the only approval.
- Any other answer names the reason, for example `task T1 may change pom.xml (paths.ask)`. The story
  then takes the full route below, as it does when it has a test design already, uses its parent's
  LLD, or belongs to a solution design.
- `NOT CHECKED:` means that Jira or Confluence did not answer. That is not the full route: try again.

The tool looks again when the page is published, when `tasks create` runs, and before the pull
request, and again before each fix that is pushed to an open pull request. Those last looks read the
real change, so a security file that was moved late is found as well. The tool knows such files by
their names only ([the list](03-configuration.md)); a security rule in a file with an ordinary name is
for the approver and the reviewer to see:

    PAY-9 took the one-page route as a small story, but its change touches openapi/orders.yaml (paths.fullRoute). ...

If the story turned out bigger, that is no fault: run `/test-design PAY-9`, have it approved, and run
`sdlc tasks create PAY-9` again. The story is then on the full route and the refusal is gone. The proof
is the same as for a bug: `verify` wants a test that fails before the change and passes after it. A new
test often does not compile on the old code. That is no proof, so you get a WARN line and a person
checks the test. To switch the route off, set `onePageSmall: []`.

**One command, one author.** `/story KEY` is all a developer types for such a ticket, once before
the approval and once after it:

1. `/story PAY-9` reads the ticket and the code, asks its open questions, publishes the page and stops.
2. The tech lead posts the approval line, as for any page.
3. `/story PAY-9` again makes the branch and the task, writes a test that fails, then the code, and
   runs `verify`. A separate reviewer, who gets only the story key, checks the result. The author
   fixes what the reviewer proved. Then it opens the pull request and waits for CI. You merge.

The author works in your session, so it does not read the ticket and the code again for each step.
If it finds later that its approved page is wrong (say the page expects 4.90 where the ticket's rule
gives 4.95), it corrects the page, publishes it again and stops for a new approval. It does not write
a test against the wrong value. When a person changes the page later, also after the pull request is
open, get the new version approved and type `/story PAY-9` again: it changes the test and the code
for the new page and has them reviewed again. When a review stops with findings, `sdlc status` names
the report that holds them, so a new session finds them too. For a ticket that needs the full route,
`/story` says so, names the next command and stops. `/design KEY` and then `/feature KEY` still work
for a one-page ticket, with more agents.

## Before you start

- The story exists in Jira with a clear description, under its epic.
- The one pager (title contains the story or epic key) and the HLD (usually the epic key) are in
  a space listed in `confluence.searchSpaces`.
- `sdlc doctor` is all OK on your machine.

## 1. QE: the test design

In Copilot Chat: `/test-design PAY-9`. The qe-designer agent:

1. `sdlc docs pull PAY-9`: copies the story, its epic, the one pager, the HLD and any other
   team's LLD for these keys into `.sdlc/PAY-9/sources/` and writes an `index.md`.
2. Writes `.sdlc/PAY-9/drafts/test-design.md` from `.agent/templates/test-design.md`:
   requirements `R-..` quoted from the sources, scenarios `### TS-01 ...` grouped under `## area`
   headings, each with Requirements, Level (`unit`, `integration`, `contract`, `e2e`, ...),
   Priority, Type and Given/When/Then.
3. `sdlc docs publish PAY-9 test-design --file .sdlc/PAY-9/drafts/test-design.md`: creates the
   page `PAY-9 - Test scenarios` with a mind map image, and comments on the story:

   ```
   [sdlc-bot] Test design v1 published: PAY-9 - Test scenarios
   Waiting for approval since 2026-01-15 09:12 UTC by Ann Lee.
   ... approve this exact version by posting this line as a NEW comment:
   SDLC-APPROVED PAY-9 test-design 65671v1 1139650cf0f7
   ```

**QE lead:** read the page. To change it, edit it in Confluence (or ask the agent to re-publish
from an updated draft); then get a fresh line with `sdlc approval line PAY-9 test-design`.
To approve, post the line as a **new** comment on the story, as plain text. Check:

```bash
sdlc approval check PAY-9 test-design
# APPROVED: Test design v1 of PAY-9 by Jane QE on 2026-11-09T12:36:53
```

## 2. Developer: the LLD

`/design PAY-9`. While the test design is not approved (and `gates.testDesign` is not `optional`
or `off`), it stops and reports the answer of `approval check` as it is: that answer names the next
step (draft the test design, or the line the approver posts). Else the designer agent pulls the sources
again (now with the approved test design), reads other teams' LLDs and repositories, `docs/agent/project-profile.md` and the code,
and writes `.sdlc/PAY-9/drafts/lld.md` from `.agent/templates/lld.md`. Section 9 is the work
breakdown the tool turns into Jira sub-tasks:

```yaml
# sdlc-tasks
tasks:
  - id: T1
    title: Refund window policy
    scope:
      - src/main/java/com/acme/payments/refund/policy/**
      - src/test/java/com/acme/payments/refund/policy/**
    scenarios: [TS-01, TS-02]
    acceptance:
      - Given an order paid 3 days ago, when checked, then allowed (TS-01)
      - Given an order paid 31 days ago, when checked, then REFUND_WINDOW_CLOSED (TS-02)
  - id: T2
    title: Refund service
    dependsOn: [T1]
    scope:
      - src/main/java/com/acme/payments/refund/RefundService.java
      - src/test/java/com/acme/payments/refund/RefundServiceTest.java
    scenarios: [TS-03]
    acceptance:
      - Given the service, when a refund is requested, then the policy result is returned (TS-03)
```

Rules the tool enforces when publishing: unique ids, a title, a non-empty scope that is not
`**`, `src/**` or outside the repository, and acceptance criteria for every task. Keep scopes
narrow: **agents can edit nothing else**.

**Tech lead:** review the page and post `SDLC-APPROVED PAY-9 lld 229614v1 b6bf6e6c6ece` as a new
comment. Any later edit of the page needs a new line, and tasks already started are refused
until the new version is approved and `sdlc tasks create` runs again.

An approval covers one version of a page. To keep a second approval short, the tool publishes
nothing when the draft did not change, and the comment for a new version names the version that
was approved before and links Confluence's own comparison with it, so the approver reads only
what changed. The agents ask all open questions of a draft in one batch before they publish,
each with the default the draft uses, so the first version to approve is the final one. "Your
call" keeps that default. The page's "Overview for the approver" lists what a person decided
(their words), what the agent assumed, and what is still open. A `<!-- ... -->` hint of a template
is a note for the writer: `docs publish` leaves a hint on one line off the page, backticks in it
too, and a line that held only a hint (`- <!-- add more lines -->`) goes with it. It keeps
anything inside code, and keeps a line whole when a backtick before the hint opens a code span
that nothing on that line closes: that span may end on the next line, so take such a hint out by
hand.

## 3. Developer: deliver the story

`/feature PAY-9`. The orchestrator does the rest; you approve the terminal commands it asks
for (pushes, PR creation). What happens, with the tool's output from the real run:

**Branch and tasks**

```bash
git switch -c feature/PAY-9-refunds origin/develop
sdlc tasks create PAY-9
# LLD of PAY-9 APPROVED by Tom Lead
# Created PAY-10 [T1] Refund window policy
# Created PAY-11 [T2] Refund service
```

Running it again finds the existing sub-tasks instead of creating new ones. It reads every page
of the story's children before it creates any, and creates nothing when a read fails. Two
children whose summaries start with the same `[T1]` stop the whole command, naming both keys
and their statuses, unless an earlier run of this workspace recorded one of them. A key this
workspace recorded is looked up in Jira directly when the search does not list it yet, and is
used whenever Jira confirms it, also with `--create-anyway`. Before each create it notes the
attempt in `.sdlc/<STORY>/state.json`, and drops the note when Jira refuses the create with an
error that says nothing was made (a 4xx other than 408): the next run then simply creates
it. When the create got no answer (a timeout, 408 or a 5xx), the next run creates that task
only after you checked the story's children in Jira and run
`sdlc tasks create PAY-9 --create-anyway`, since Jira's search can lag behind a create that worked.

Two workspaces can still create the same task at the same moment: no lock covers two machines.
After creating, each reads the children again. What is guaranteed: every run that sees two
children with one `[T1]` prints the same `CONFLICT` line, which names the lower issue number to
keep and the other for a person to close. A run that has just created the task takes the lower
number at once; on a later run, a workspace that recorded the higher key keeps using it, since
its task's progress is recorded under it, and says so. When Jira's search lags at the moment of
that second read, the conflict shows on the next run of `tasks create`, not at once.
`stories create EPIC` works the same way for the stories of an epic.

**Per task:** `sdlc task start PAY-10` checks the LLD is still the approved version, refuses a
task whose `dependsOn` is not started yet (not approved yet with `loops.review.each: task`),
moves the task and the story to In Progress, and limits agent edits to the task's scope. The implementer writes a failing test, watches it fail
(`sdlc verify`), writes the code, links each scenario in `docs/test-links/PAY-9.md`:

```
| TS-01 | src/test/java/com/acme/payments/refund/policy/RefundPolicyTest.java#allowsRefundWithinWindow |
| TS-02 | src/test/java/com/acme/payments/refund/policy/RefundPolicyTest.java#refusesRefundOnDay31 |
```

then runs `sdlc verify`, checks that the intended tests ran and commits `feat(PAY-10): add refund window policy`.
The configured build can exit successfully even when it selects zero tests. Check its output.

After the story's last task the reviewer gets only the story key (with `loops.review.each: task`,
the task key after each task). Before reading the diff, the reviewer derives a check from the
original request and approved decisions. It runs the tests, exercises the result through its
public interface and reports what it observed for each criterion. A qualitative goal can be
assessed directly. A preference or an unobserved outcome stays explicit in the report.
The report ends in `VERDICT:` and `REVIEWED_COMMIT:`.
`sdlc review record PAY-9` records it as a round of every started or approved task.
`sdlc review record` refuses a report for another commit than HEAD, an APPROVE with BLOCKING
findings, a BLOCKING finding without `repro:` (a finding blocks only when it was reproduced),
a BLOCKING finding that cites no criterion, scenario or defect class (see below),
uncommitted changes, a copy of the previous round's report, a second round on the commit the
round before it reviewed (commit the fix first; with `loops.review.min: 2` the one confirmation
round after an approval may review the same commit), and rounds past `loops.review.max`. When a
person accepts a blocking finding as it is, or says it is no defect, no code changes: the agent
writes the decision as one line in `docs/agent/review-decisions/<STORY>.md` (round and finding
id; the finding in words; who decided what; the person's words in quotes; the date) and commits
it. The next round reviews that commit and lists the finding as advisory; it counts against
`loops.review.max`. An answer that leaves the choice to the agent ("your call") decides nothing. The file is in the pull request's diff, where a tech lead reads it
(`.github/CODEOWNERS`): an agent writes the line, so check that the words are yours. A real
round 1:

```
VERDICT: CHANGES_REQUESTED
REVIEWED_COMMIT: 56fdcaa
- [BLOCKING] F1 .../RefundPolicyTest.java:13 - no boundary test for day 30 - cites TS-02 - repro: mvn test -Dtest=RefundPolicyTest -> Tests run: 3, Failures: 0 (day 30 never tried)
```

The implementer fixes it (after `task start` of the task whose paths hold the file), and the
reviewer approves round 2.

**What may block.** A BLOCKING finding says what is broken. After `cites` it names one of these:

- an acceptance criterion: `cites criterion 2`
- a scenario of the test design: `cites TS-02`
- a defect class (correctness, security, data loss, regression, performance): `cites correctness`

A rule id may stand beside it (`cites correctness, JV-07`). A rule about design or style alone is
advice, so the tool refuses this finding, says how to correct it, and no round is used up:

```
- [BLOCKING] F1 src/Refund.java:12 - the name says nothing - cites P-03 - repro: ...
```

When the tool cannot tell what is cited (`cites the approved LLD`), it records the report and
prints a `WARNING`.

**When the review loop stops.** After each round the tool compares the recorded rounds. It stops
the loop and hands over to a person when:

- **a blocking finding comes back.** Same file and same cited scenario, criterion or rule as in an
  earlier round. Other words or another line number do not hide it. When the file or the citation
  is another one, the reviewer writes `SAME CLASS AS round 1` right after the finding's number
  (or after its place and a dash), and that stops it too.
- **the number of blocking findings does not fall** from one round to the next: 2 then 2, or 1 then 1,
  even when they are other findings. A finding written twice in one report (`F1` in the text and
  again under `FINDINGS:`, for the same file and line) counts once.
- **all rounds are used** (`loops.review.max`, 3 by default).

An approval ends the loop. The rounds before it are not compared with those after it, but they still
count for `loops.review.max`.

```
STOP: PAY-10 cannot go on: the blocking finding of round 1 in src/Refund.java (TS-02) is back in round 2. Show a person the findings and ask what to do. Commit their answer as one new line in docs/agent/review-decisions/PAY-9.md, not starting with # (that is a heading): it allows one more round. Start no implementer run: hand over to the human.
```

`status` shows the same line. `review record`, `task start` of that task and the start of another
implementer are refused. The person says what to do: accept the finding, or fix it in a certain way.
Their answer is one line in `docs/agent/review-decisions/<STORY>.md`. Once it is committed, one more
round may run, but never more than `loops.review.max`. Only a new line counts: a heading (a line
that starts with `#`), a comment, a moved line or other white space does not. When all rounds are
used, a person raises `loops.review.max` or finishes the work. A stop and a decision approve
nothing: the pull request gate stays closed until a review approves.

**The time budget.** With `loops.time.maxMinutes` set (say 120), the story's first `task start`
starts its clock, and `status`, `task start`, `task finish` and `tasks list` show where it stands,
so an agent does not have to guess the time:

```
Time budget: time used: 37 min, left: 83 min of 120 (since 2026-12-09T09:00:00Z)
```

At or past the budget, `task start` refuses a task that has not started yet and hands over; the
task already under way may finish its loops:

```
REFUSED: PAY-9 used its time budget (time used: 121 min, left: 0 min, loops.time.maxMinutes: 120). No new task starts; a task already started may finish. Hand over to the human (java .agent/Sdlc.java retro PAY-9).
```

**QA** runs by default for integration, API, contract and e2e scenarios. The qa-verifier
records `VERDICT: PASS` only after observing each required result. Use one line per id,
such as `- TS-03 PASS - sh test - denied with 404` (`sdlc qa record PAY-9 --file ...`).
Resolve any missing evidence reported by `qa record` or `status`. This warning is advisory.

**The PR gate.** `sdlc status` shows what is missing; `gh pr create` is refused until every
task has at least `loops.review.min` rounds ending in APPROVE at the current HEAD, QA passed at
HEAD (if required), nothing is uncommitted, the build is verified for these exact files, and the
PR policy passes (branch name, commit subjects, tests with main changes, no usual switch that
turns a test off on the added test lines, no secrets, scenario links checked, no changed code outside the tasks' paths).

The gate also looks at the LLD. When `docs publish` made a newer version than the one the tasks
came from, it refuses until a person approved that version and `tasks create` took it. The last
review of every task must then be newer than that: a page that says 50 EUR is not met by code
that was reviewed against 100 EUR. If the code is right for the new page as it is, the reviewer may
review the same commit again. With a pull request open, an agent's push waits for the same.
A page edited by hand in Confluence is seen by `check-pr` on your machine, which reads the live
page, and by `task start`. If Confluence does not answer, `check-pr` prints a WARN line.

```
PR gate: READY
```

After `gh pr create`, the hook moves the story and its sub-tasks to In Review, links the PR on
the story and comments there.

**The CI loop.** `sdlc ci wait` waits for the PR's checks, then writes a digest to
`.sdlc/PAY-9/inbox/ci-round-N.md`. A real red round:

```
- FAIL continuous-integration/jenkins/pr-merge - http://jenkins/job/payments/5/display/redirect
First failing stage: **SonarQube Cloud**
## SonarQube quality gate: ERROR
- FAILED condition: new_coverage = 30.0 (threshold LT 80)
RESULT: FAILED - fix the causes above (never the checks), get the fix reviewed, then push.
```

The ci-fixer adds the missing tests; the push is refused until the reviewer approved the fix
commit and `verify` passed for it; the next round is green. After `loops.ci.max` failed rounds
pushes are refused and a human takes over; the story in Jira then says so
([What Jira shows](#what-jira-shows)).

`ci failures` prints the same digest at once, without waiting and without recording a round. Both end
with one of three results: `RESULT: GREEN` (exit code 0) only when at least one check was reported, all
have ended, none failed, they are of your local HEAD, and SonarQube's gate passed where one is
configured; `RESULT: FAILED` (1); and `RESULT: NOT KNOWN` (2), which is neither: checks have not ended,
none is reported, they are of another commit than your HEAD (push first; `--pr` too), or
SonarQube's gate could not be read. The line names the next step. It is no round either. `ci wait` also
exits with 2, without that line, when checks are still open or missing at its limit, and both exit with 3
when `gh` finds no pull request or fails. A push while `ci wait` waits is noticed: it says so and waits for
the checks of the new commit, within the same limit.

**The report.** `sdlc retro PAY-9` lists every mistake found and fixed (review findings, CI
failures, Sonar conditions), the loop counts, every hook refusal and every question nobody could answer; `--comment` posts it on the
story.

## 4. Human: review and merge

Review the PR like any other (the template lists what to check), with CODEOWNERS for guardrail
files. Merge when Jenkins and SonarQube are green. `sdlc sync PAY-9` then comments "merged" on the
story, from whichever branch you run it (it finds the pull request by its number); moving tickets to Done stays with you unless `jira.agentMayClose: true`.

## What Jira shows

**A person's status wins.** The kit moves an issue only forward: to In Progress at `task start`, to In
Review when the pull request is open, to Done only with `jira.agentMayClose`.

- **Work starts from a ready status.** `task start` moves an issue when its status is
  - the one it was created with, or one that you name in `jira.statuses.ready`; or
  - one that Jira counts as "to do", with a usual name: To Do, Todo, Open, Reopened, New, Backlog, Sprint
    Backlog, Product Backlog, Selected for Development, Ready, Refined, Groomed, Planned, Approved, Next,
    Next up, Zu erledigen; or "Ready for" (or "Ready to") dev, development, work, implementation, coding,
    sprint, build or start.

  This holds also after you opened the issue again or planned it anew. `sync` moves an issue from there
  only if it was never further.
- **Any other status stays**, for example Blocked, Triage or Waiting for customer, also when Jira counts
  it as "to do". No command and no hook moves the issue until you put it back on the way.
- **What you did before `task start` is where the work begins.** You may open an issue again and set it
  to In Progress yourself; the kit goes on from there.
- **A move back stays**, in one step or in several (In Review to To Do to In Progress). What you changed
  since the kit's own last move or the last `task start` counts. When the issue is ready again, you move
  it forward yourself.
- **A new `task start` after your move back from In Review** asks the host for the story's pull request.
  While one is open, the issue is In Progress and stays there until you move it to In Review. If none is
  open, the work begins anew. If `gh` gives no answer, the kit takes it as open and says so.

The kit sees this in the issue's history in Jira, so it holds in every copy of the repository. It knows
its own moves there, also when your workflow calls the status "Doing" and only the button "In
Progress". It tells you once what it leaves, for example:

```
PAY-9 is 'Blocked' in Jira, set by Ann Lee. The kit did not set that and leaves it: it did not move PAY-9
to In Review. To let the work go on, move PAY-9 to In Review in Jira.
```

**After a move back, one comment says when to look again.** You moved the issue back, a new commit is in the
pull request, and its CI is green:

```
[sdlc-bot] @Ann Lee The changes after the move back of 2026-01-16 14:05 UTC are in and CI is green: ready
for another look. Pull request: https://github.com/acme/payments/pull/7
The kit leaves the status to you; move PAY-9 to In Review.
```

It comes once for each move back, on the story (on the task if you moved only that), and addresses you if
the history names you. A story and its tasks moved back together get one comment, also when you accept them
one after the other. Without a commit made after your move there is none. `ci wait`, `status` and `sync`
say the same in one line.

**If your Jira keeps no marks** (some do not store the kit's note beside a move), name the kit's account in
`gates.botAccounts`. Without it, a second copy of the repository cannot tell the kit's moves from yours;
`task start` then says so where it matters.

When a status cannot be reached (renamed, or a step lies between), `sync` and `task start` name the
issue, the wanted status and the ones that Jira offers.

**A stop is one comment.** When the work waits for a person, the story says for what and since when:

```
[sdlc-bot] Waiting for a person since 2026-01-16 14:05 UTC: CI failed 3 time(s) for pull request #7, and
the agent may not try again.
Needed: a developer looks at the failed checks and decides how to go on.
```

This is so for an approval (with the people of `gates.approvers`), a review or QA that ended without a
pass, the last failed CI round, and a time budget that is used up. When the work goes on, one short
comment says that too. No command repeats a comment that is there, also not from another copy of the
repository.

**A slow Jira makes no doubles.** When Jira is busy, the tool waits as long as Jira asks (at most 60
seconds in one command) and says so. When the answer to a comment or a move gets lost, it first looks
whether Jira has it, and only then sends it once more.

**No comment for each CI round.** A failed round that the agent may still fix is in `sdlc retro` and in
the pull request, not in Jira. Jira hears that CI is green and the pull request waits for a review, and
one comment more when CI fails after that, so that nobody merges on old news.

## Before the code: `/ticket-ask`

`/ticket-ask [KEY | file | the ticket's words]` asks one question before anything is built: can this ticket
be built as it stands? The agent reads the ticket against itself, against the team's rules and decisions,
and against what the code does today. If all three agree, nobody hears about it and the work starts. If two
lines cannot both hold, a person gets both lines and one short question.

With `workflow.enabled: false` the rules file tells the agent to do this by itself for every ticket. It
needs no second agent: nothing is written yet, so there is no work of its own to defend. You can also type
the command on a ticket that nobody works on yet, before a sprint: then it asks and writes no code.

**The proof.** A model that is asked to look for conflicts finds some everywhere. So the agent only writes
the question down, and the tool decides whether a person sees it. `sdlc ticket-ask <file>` opens each quoted
file itself. It refuses a question when a quoted line is not there, when both answers give the same result,
or when a part is too long to read at a glance. It shows the whole sentence of the file, so a "not" cannot be
lost on the way, and it marks a line that the agent itself added on this branch.

**An example.** What the person sees:

    One question before any code (PAY-42):

    1. Does the 50 EUR count before or after the voucher?
       ticket:4  "Orders of 50 EUR or more ship free."
       docs/decisions/0007-totals.md:12  "All limits count after discounts."
       Example: an order of 52 EUR with a voucher of 10 %
         A: 52.00 counts, it ships free
         B: 46.80 counts, it pays 4.90   <- I would take this: the decision holds for every limit
       Answer A, B or in your own words.

The person answers `B`. The agent keeps the answer with the name and the day in
`docs/agent/ticket-answers/PAY-42.md`, builds it that way and commits the file with the change. So the
reviewer sees who decided what, and `/ticket-check` reads it as part of the ticket. When the ticket or the
decision changes later, the tool says `ASK AGAIN`.

**When nobody can answer**, as in a run without a person, the agent takes the way it would choose, marks it
`nobody to ask: B`, and names the question in the pull request. `/ticket-check` then lists it as unclear.

**What it is not.** It is no approval and no gate, and a ticket without a question is no proof that the
ticket is right. The tool proves that the lines stand there and that the two results differ. Whether they
matter is for the person to say. It cannot prove who answered either: the answer stands in the change with a
name, so the reviewer sees it.

**Measured** on 24 practice tickets for one small Spring Boot and Kafka service, one run each, with a strong
model. Of 12 tickets with a planted problem, 11 got the right question before any code, after half a minute in
the middle. The 12 tickets without one got no question. The same model without the kit named the same 11
problems, but it built first on 10 of the 12 tickets and told the person at the end.

**The one it missed** says that a partner over 500 parcels gets a discount, and not whether it holds for the
first 500 too. Three runs out of three built one reading without asking. The lines do not contradict each
other there, something is not said, and that is harder to see. So write an example on each side of a limit
into the ticket. Smaller models and Copilot have not been measured.

## The ticket check

`/ticket-check [KEY | file | the ticket's words]` asks one question: does the program do what the
ticket says? A fresh agent, the `checker`, gets only the ticket and the commit the change started
from. It takes the ticket sentence by sentence and runs small examples of its own. It does not read
the author's page or reasons, which may repeat the author's misreading. Then your session runs each
example again, corrects what is wrong, with a test, and leaves the rest.

**When to use it.** When the code is finished and committed. It takes about as long as the work
itself, so it pays only where a careful agent still goes wrong: a ticket with many rules or special
cases (about eight or more), rules that stand in other files, or a mistake that cannot be taken
back, such as money paid or a message sent. With `workflow.enabled: false` the rules file says so,
and the agent decides by itself; it does not always see that a case is there (figures below). You can
always ask for it.
In the flow above, run it before the review: a correction after the reviewer's APPROVE needs a new
review. It also runs in a project that
uses nothing else of the workflow, with no Jira, story, task or page. There, set
[`workflow.enabled: false`](03-configuration.md#workflow-on-or-off), or the guard refuses the
corrections and the git hooks ask for an issue key in each branch name and commit. If the
change is on a protected branch such as `main`, the session first makes a branch from it with
`git switch -c`, so the change comes along. After `config apply` such a project has only two
commands in Claude Code and Codex: this one, and `/fix-ci`, which mends the failed CI checks of the
branch's pull request, pushes and waits for CI again.

**An example.** The ticket: "Orders of 50 EUR or more ship free, others pay 4.90. A voucher takes
10 % off the order." The code says `total > 50`, and its own test tries 60 EUR, so it passes.
`/ticket-check ticket.md` gives this list:

    1. fault: "Orders of 50 EUR or more ship free". Ran shipping(50): got 4.90, the ticket says 0.
    2. unclear: "Orders of 50 EUR or more". An order of 52 EUR with a voucher comes to 46.80 EUR.
       Free if 50 is meant before the voucher, 4.90 if after it. Ran it: got 4.90.

The session changes `>` to `>=` and adds a test with 50 EUR. Nothing in the repository settles the
second entry, so the code stays as it is and the question goes to the person who wrote the ticket:

    1. corrected
    2. a question: does the 50 EUR count before or after the voucher?

For the list alone, with no edit, add "only report".

**What it is not.** It is no approval and no gate, it records nothing, and it replaces neither the
reviewer nor QA. An empty list is no proof that the change is right.

**Measured** on Haiku 5.5, on small practice tasks. At the default effort of Claude Code the check
named 60 of 61 planted bugs and 9 of 11 real mistakes, and the author then repaired all 60 and
spoiled none of 6 right changes. At low effort it named 61 of 61 planted bugs, saw a fault in 1 of
15 right changes (2 at the default), and took a median of 61 seconds in place of 96. So the checker
runs at low effort in Claude Code and Codex; `agents.checker.effort` changes it
([docs/03](03-configuration.md)). For Copilot the kit sets no effort.

Agents also built whole changes, which were then checked and repaired. Of 30 small changes on three
practice tasks, 24 were right before the check and all 30 after it. Of 20 changes on four other
tasks, 19 were right before and 19 after: the check did not find the one mistake. It spoiled none of
the 50. Check and repair together take about as long again as building the change (on the first three
tasks the median was about 1.2 times the building time).

The command itself was tried in projects with the kit installed and the guard on, on planted bugs. With
its present wording it repaired 23 of 23 on one task and left 5 of 5 right changes right. In the 36 runs
before that it had repaired 29 of 30, and one run also made a right part wrong: it followed a decision
that a newer one had replaced. So read the corrections like any other change.

With `workflow.enabled: false` the agent decides by itself, by the three cases above. This was tried
on small practice tickets:

| Check started | before the file named the cases | now |
| --- | --- | --- |
| Sonnet 5.6, four small tickets with three to six rules | 2 of 12 | 0 of 12 |
| Sonnet 5.6, two tickets with many rules | 4 of 4 | 6 of 6 |
| Haiku 5.5, three tickets with many rules | 0 of 15 | 9 of 9 |
| Haiku 5.5, a bug report whose rules stand in another file | 0 of 5 | 0 of 3 |

The last row is a miss: by the second case the check should have run. So if your rules stand in
documents, ask for it. On the small tickets 2 of 12 against 0 of 12 may be chance, and the wording was
improved on two of the four; on the two others it was 2 of 6 against 0 of 6.

All these changes were right in the end, with the check and without it. So this shows when the check
runs, not that it makes more work right. On Haiku the three tickets took 98 to 148 seconds without the
check and 185 to 212 with it.

**Beside a plain agent and four frameworks** ([60 runs](experiments/final-comparison/RESULTS.md), Sonnet 5.6,
ten small tickets, one run each): plain Claude Code was right in 10 of 10, the kit with
`workflow.enabled: false` in 9 of 10. The kit took 2.3 times the time and 2.5 times the money of plain
(medians). About four fifths of the extra time and two thirds of the extra money came after this check
started. The agent ran it in 8 of 14 sessions, by the three cases above, and it found one real fault. So
even in those cases it mostly finds nothing on a small ticket: it is worth its price where a mistake would
be expensive.

## Useful commands

| Command | Does |
| --- | --- |
| `sdlc status` | branch, story, task, scope, loops, PR gate and what is missing |
| `sdlc docs find KEY` | the pages found for a key and its parents |
| `sdlc approval check KEY test-design\|lld` | approved? if not, why, and the line to post |
| `sdlc tasks list STORY` | tasks with status and review rounds |
| `sdlc trace STORY` | Check scenario references, showing manual, external and inapplicable cases separately. |
| `sdlc check-pr --title "..."` | the PR policy, locally, and whether the LLD in Confluence is still the one the tasks came from |
| `sdlc ci status` / `ci failures` | the PR's checks / the digest without recording a round |
| `sdlc sync` | move Jira tickets to match the work |
| `sdlc retro STORY [--comment]` | mistakes, loops, refusals |

## Working without the agents

Everything above works by hand: run the same `sdlc` commands yourself. The git hooks apply to
humans too (including the policy and verify checks on push); the IDE hook rules, such as the PR
gate on `gh pr create`, apply to agents. `sdlc status` shows you the same gate.
