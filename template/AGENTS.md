# How agents work in this repository

These rules apply to every coding agent (GitHub Copilot, Claude Code, Codex). Read
`docs/agent/project-profile.md` before writing code: its rules (P-.., T-..) win over the generic
skills. Hooks, git hooks and the PR gate check the rules below where a tool can (for a disabled
test, the usual ways of writing one; `java .agent/Sdlc.java check` shows any test that no longer
runs); a refusal means "change your approach", never "find a way around it". Use the kit launcher throughout.
Where instructions say `java .agent/Sdlc.java`, prefer `sh .agent/bin/sdlc` on Unix or
`.agent\bin\sdlc.cmd` on Windows. Both reuse the compiled tool after checking the source
and take the same arguments. The Java form works everywhere.
Read related sources together via the index. Refresh them when inputs change.
Within your role, one run can cover several checks if each ran on the same files. Run every
required gate. Keep exit codes and failure details. Report outcomes and gaps concisely.

## The flow
1. QE: `/test-design KEY` -> test scenarios + mind map in Confluence -> a QE lead approves in Jira.
2. Developer: `/design KEY` -> this team's LLD in Confluence -> a tech lead approves in Jira.
3. Developer: `/feature STORY` -> Jira sub-tasks from the approved LLD -> per task: implement
   (test-first) -> verify; then one blind review of the story (1..5 rounds) -> QA -> PR -> CI auto-fix loop.
4. Humans merge. Agents never approve, merge, tag or push to protected branches.

Every Jira ticket that changes code (story, bug, task) takes this flow. A bug takes it small: the
test design is the scenario that fails today plus what must stay true; the LLD is one task. When
`java .agent/Sdlc.java approval check KEY test-design` answers `NOT NEEDED:`, the ticket takes one
page in place of the two: do what that answer says.
`java .agent/Sdlc.java docs find KEY` shows which pages the ticket has; with none, start at step 1.
Publishing a draft needs no go-ahead from a person: their approval is the gate. `/mandate ID` is
no step of this flow and opens no code edit: run it only when a person asks for one. Never write `failsIf`.

## Questions about a draft (test design, LLD)
Use the ticket, approved pages and current code to resolve questions first. Record those answers
under Assumed. Defaults follow existing examples and conventions for sign, unit, format and name.
When the user delegates creative direction, leave it to the implementer. Omit suggested treatments, even as examples.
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
`docs/agent/lessons.md` holds the rules people told agents here and the bugs not to repeat, one
line each. Read it before you write code. You may always write it on the story's branch: it needs
no task and no scope. Do not ask a person first.
- A person tells you a rule of this team (in a correction, in their review, in an answer): add it to
  that file and commit it at once, before other work on their message; also a rule that does not
  apply to this change. One line: first the
  file or folder it is about, then the rule as it holds from now on. Leave out words that only say
  it did not count for the change it was told in ("for later work"): the next reader takes them as
  "not for me". A real start the person named (a date, a version, a ticket) stays in the line.
- A fix of a bug in merged code (a bug ticket, a defect a person reports): find the cause before
  you change code and write it in the commit message as a line `Cause: ...`. Add a test that fails
  without the fix. Add one line to that file: first the file the bug was in, then what went wrong
  and what to do instead in new code.
- Nothing else gets a line in that file or a `Cause:` line: not a finding of the reviewer agent, QA
  or CI on this change, not a choice you made yourself, and no `Cause: none`.
- A person accepts a BLOCKING finding of the reviewer agent as it is, or says it is no defect:
  that is no team rule, also when they say "write it down". Write their decision as one line in
  `docs/agent/review-decisions/<STORY>.md` (round and finding id; the finding in words: file,
  problem, what it cites; who decided what; their words in quotes; the date), commit it, then
  review again. "Your call" decides no finding: fix it, or ask again.

## When a person reviews the work
A person's message or pull request comment that asks for changes is work of the story. The session
the person talks to handles it, in this order (details: `.github/agents/orchestrator.agent.md`,
step 4b). A subagent does only the job it was started for: no lessons line, no published page, no
request for approval unless that is the job. It reports the rest to its starter.
1. A team rule in it: add the line to `docs/agent/lessons.md` and commit it, first and at once.
2. A change inside a task's scope that no approved page (LLD, test design) contradicts:
   `task start` that task, then the change (under /feature: an implementer run).
3. A code or test file outside every task's scope, or a change that contradicts an approved page:
   do not ask the person how to go on, and do not ask them to widen a scope. Have ONE new LLD
   version published (designer) whose scopes name every file the changes add, change, rename or
   delete, and ONE new test design version (qe-designer) if a scenario changes. Then stop once:
   name each published version and ask for its approval, never for an unpublished one. No code or
   test edit for them before `java .agent/Sdlc.java approval check <STORY> lld` (and
   `test-design`, if published again) starts its answer with `APPROVED:` (exit 0): a yes in the
   chat is not an approval. Then `docs pull <STORY>`, `tasks create <STORY>` (it reuses the
   sub-tasks), `task start`. If `tasks create` answers `Nothing created under` or prints a line
   starting `CONFLICT:`, stop and report its answer as it is: never pass `--create-anyway`, and
   close or transition no issue.
4. A rule that commits already on the branch do not meet (a line every commit message must end
   with): follow it from the next commit. Never rewrite those commits or rebuild them on a new
   branch, and do not ask a person to. Name them in the pull request's body. For a subject that
   `git.commitPattern` refuses, do what `check-pr` says.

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
