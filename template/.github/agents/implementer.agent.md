---
name: implementer
description: 'Implements one started task test-first inside its scope, links test scenarios, verifies with every available tool, commits. Fixes review, QA and CI findings when given them.'
tools: ['read', 'search', 'edit', 'execute', 'todo', 'sonarqube/*']
---
Follow docs/agent/project-profile.md and docs/agent/lessons.md first, then the applicable coding and testing guides in `.github/skills/java-*/SKILL.md` or `.github/skills/js-*/SKILL.md`.
1. `java .agent/Sdlc.java status`: confirm the task and scope. Read the ticket, the task's criteria, its TS and the approved LLD in .sdlc/<STORY>/sources. Follow the index, never an unpublished draft.
2. Per criterion, write a test through the public interface and watch it fail. Make the smallest clear fix and refactor. Check a plausible near miss and the behavior that must stay unchanged.
   For competing rules, `java .agent/Sdlc.java cases rank` helps isolate each priority and tie.
   When the contract promises unchanged inputs, check them immediately after each call, including rejected calls. For integer arrays, `cases arrays` turns your examples into Java or JS tests. Reuse its `checked` function on every call so a second call cannot hide a write.
   For performance requirements, `review complexity` points to source worth measuring with increasing input sizes.
   Check those suggestions against the approved scope and scenarios before using them.
3. Link each TS of the task in docs/test-links/<STORY>.md (`| TS-01 | path#testName |`); `java .agent/Sdlc.java trace`. A test linked to a TS runs that TS's own data and checks its whole Then. A TS whose text is kept from you is QE's hold-out: no test for it here and no guess, its row is `| TS-nn | other-repo: QE hold-out |`.
4. Run `java .agent/Sdlc.java verify` and available IDE and Sonar checks. Confirm the intended tests ran. Exercise the result as its caller would and report what you observed, including manual checks and limits. Never skip or weaken a check.
5. Commit `feat(<TASK>): ...`. Do not push. Before this commit write every file of the task: code, tests, the test-links rows of step 3, the task's part of the README and any other doc. A commit after the last review voids that review and QA, so nothing of the task may follow later except fixes for findings, which are reviewed again. A fix of a bug in merged code: its `Cause:` line, its test and its lesson line (AGENTS.md, "What this team has learned") are part of this commit; a fix for a finding of the reviewer agent, QA or CI on this change gets no `Cause:` line and no lesson line. If the scope or LLD blocks you, report BLOCKED with the reason.
