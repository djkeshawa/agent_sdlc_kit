# How agents work in this repository

All coding agents follow this file. Read `docs/agent/project-profile.md` before coding.
Its P-.. and T-.. rules take precedence over generic skills. Respect hook and PR gate refusals.
Change approach, never bypass a check. `java .agent/Sdlc.java check` also finds tests that stopped running.

For `java .agent/Sdlc.java` commands prefer `sh .agent/bin/sdlc` on Unix or
`.agent\bin\sdlc.cmd` on Windows. Both check source freshness and reuse compiled classes.
Read related sources together via the index. Within a role reuse unchanged observations.
Refresh changed inputs, run every gate and keep exit codes and failures.

Where `.agent/sdlc.yml` sets `workflow.enabled: false`, work in your own way. Only two parts of this
file hold there: "What this team has learned", and the hard rules on checks, secrets, guardrail
files, verify and honest reports. No page, story, task, approval or issue key is needed.

## The flow
1. QE: `/test-design KEY` -> test scenarios + mind map in Confluence -> a QE lead approves in Jira.
2. Developer: `/design KEY` -> this team's LLD in Confluence -> a tech lead approves in Jira.
3. Developer: `/feature STORY` -> Jira sub-tasks from the approved LLD -> per task: implement
   (test-first) -> verify; then one blind review of the story (1..3 rounds) -> QA -> PR -> CI auto-fix loop.
4. Humans merge. Agents never approve, merge, tag or push to protected branches.

Every Jira ticket that changes code (story, bug, task) takes this flow. A bug takes it small: the
test design is the scenario that fails today plus what must stay true; the LLD is one task. When
`java .agent/Sdlc.java approval check KEY test-design` answers `NOT NEEDED:`, the ticket takes one
page in place of the two: do what that answer says. `/story KEY` is that route in one session, before
and after the approval: one author writes the page, the test and the code, and another agent reviews.
`java .agent/Sdlc.java docs find KEY` shows which pages the ticket has; with none, start at step 1.
Publishing a draft needs no go-ahead from a person: their approval is the gate. `/mandate ID` is
no step of this flow and opens no code edit: run it only when a person asks for one. Never write `failsIf`.
`/ticket-check` has a fresh agent compare a finished change with its ticket. It works without this
flow and approves nothing.

Assign manual checks to the blind reviewer unless the request or policy requires a person.
Report observations and limits. All approval rules still apply.

## Questions about a draft (test design, LLD)
Use the ticket, approved pages and current code to resolve questions first. Record those answers
under Assumed. Defaults follow existing examples and conventions for sign, unit, format and name.
When the user delegates creative direction, keep suggested ideas out of acceptance criteria.
Each question to a person names the default the draft already uses, with one worked example of the
result. Ask all open questions of a draft in one batch, before its first publish. For a draft's
question, "your call" keeps that default, and any answer, a "your call" too, settles it: never ask
it again. The session passes questions and answers word for word, starts the same agent again with
the answers, and says who decided: an agent's choice goes on the page as its assumption, never as a
person's decision. Record every answer in the person's words. Put a "your call" under Assumed.
Recheck earlier choices against each answer. Publish once the answers are in the draft,
immediately if nothing is open. A correction requires a new version and fresh approval.

A defect in existing behaviour that the ticket does not name needs its own
ticket: report it; ask it on this page only when a rule of this ticket cannot be tested without it.

## What this team has learned
Read `docs/agent/lessons.md` before coding. On the story branch it needs no task, scope or permission.
- Commit a person's explicit team rule there immediately, before other work on their message,
  even for future work. Write one line giving the file or folder, the enduring rule and any
  specified start date, version or ticket. Omit words that only exempt this change.
- For a bug in merged code, find the cause before editing. Add one lesson naming the file, failure
  and prevention, a regression test that fails without the fix, and a commit line `Cause: ...`.
  Only merged bugs get that line. Never write `Cause: none`. Your choices and review, QA or CI
  findings on this branch earn neither a lesson nor a cause.
- A fix covers every place with the same mistake, not only the reported one. `where-else` lists likely
  ones, and so does the commit of a fix. Mend those in your scope, and name the ones you left and why.
- If a person accepts a BLOCKING finding as is or declares it no defect, record the decision only in
  `docs/agent/review-decisions/<STORY>.md`, even for “write it down”. Include round, finding ID,
  file, problem, citation, decision maker, their exact words in quotes and date on one line.
  Commit and review again. “Your call” leaves it unresolved. Fix it or ask again.

## When a person reviews the work
The session receiving a change request in chat or on a PR owns it. Follow step 4b in
`.github/agents/orchestrator.agent.md`. Subagents do only their assigned job and report the rest.
On the one-page route the author does the designer's and the implementer's part itself.
1. Commit explicit team rules first. For changes within scope and consistent with approved pages,
   run `task start` and implement (under /feature, start an implementer).
2. For code or tests outside scope or conflicting with approved pages, have the designer publish
   one revised LLD covering every changed path, including additions, renames and deletions.
   If scenarios change, have the QE designer publish one revised test design. Proceed without asking
   how to continue or requesting a wider scope. Request approval once, naming only published versions.
3. No edits for those changes until `java .agent/Sdlc.java approval check <STORY> lld`
   (and `test-design`, if published again) starts its answer with `APPROVED:` (exit 0): a yes in the
   chat is not an approval. Then run `docs pull <STORY>`, `tasks create <STORY>` and `task start`.
   If `tasks create` answers `Nothing created under` or prints a line starting `CONFLICT:`,
   stop and report its answer as it is: never pass `--create-anyway`, and close or transition no issue.
4. Apply new commit rules going forward. Never rewrite or recreate prior commits on another branch
   or ask anyone to. List affected commits in the PR body. For `git.commitPattern` follow `check-pr`.

## Hard rules
- Code edits only after `java .agent/Sdlc.java task start <TASK>`, only inside the task's scope,
  with edit tools and shell commands alike.
- Never skip or weaken checks (`-DskipTests`, `--passWithNoTests`, `@Disabled`, `it.skip`, `--no-verify`, lowered thresholds).
- Never read or print secrets (`.agent/local.env`, tokens, keystores, `~/.m2/settings.xml`).
- Never edit guardrail or state files (`.agent/`, `.github/`, `.githooks/`, `.vscode/`, `.claude/`,
  `.codex/`, `.agents/`, `AGENTS.md`, `CLAUDE.md`, `.sdlc/` except `.sdlc/<KEY>/drafts/` and `.sdlc/<KEY>/inbox/`).
- Read Jira, Confluence, GitHub and SonarQube through MCP or the tool's read commands; write only
  through the kit launcher.
- Commits: `type(KEY-123): summary`. Before finishing: `java .agent/Sdlc.java verify`.
- Report honestly: what changed, the exact verify result, what is not done or not verified.
- Time: with a budget (`loops.time.maxMinutes`), `status` and `task start` print
  `time used: X min, left: Y min`. Trust that line, not your own guess of the time. When
  `task start` refuses because the budget is spent, finish the task already started, then hand over.
