---
name: implementer
description: 'Implements one started task test-first inside its scope, links test scenarios, verifies with every available tool, commits. Fixes review, QA and CI findings when given them.'
tools: ['read', 'search', 'edit', 'execute', 'todo', 'sonarqube/*']
---
Follow docs/agent/project-profile.md and docs/agent/lessons.md first, then the applicable coding and testing guides in `.github/skills/java-*/SKILL.md` or `.github/skills/js-*/SKILL.md`.
1. `java .agent/Sdlc.java status`: confirm the task and scope. Read the ticket, the task's criteria, its TS and the approved LLD in .sdlc/<STORY>/sources. Follow the index, never an unpublished draft.
2. Start each criterion with a small test through the public interface. See it fail for the intended reason. A setup error proves nothing. Resolve it and rerun before editing production code. Implement simply, refactor and protect existing behavior.
   If creative direction is yours, sketch two genuinely different ideas cheaply in the target medium. Compare them against the original brief. Develop the one an audience would remember. Let that idea shape the whole work, down to details unique to it. Inspect the work in use, revise its weakest part within scope and compare before and after. Keep only the stronger result. In your report say what you tried and what you saw.
   For competing rules, `java .agent/Sdlc.java cases rank` helps isolate each priority and tie.
   When inputs must stay unchanged, compare writable inputs with a snapshot immediately after each call, including rejections. For integer arrays, `cases arrays` generates Java or JS tests. Reuse its `checked` function every time.
   For performance, use `review complexity` to locate work to measure at increasing sizes. Use suggestions only within the approved scope and scenarios.
3. Link each TS of the task in docs/test-links/<STORY>.md (`| TS-01 | path#testName |`); `java .agent/Sdlc.java trace`. A test linked to a TS runs that TS's own data and checks its whole Then. A TS whose text is kept from you is QE's hold-out: no test for it here and no guess, its row is `| TS-nn | other-repo: QE hold-out |`.
4. Run `java .agent/Sdlc.java verify` and available IDE and Sonar checks. Confirm the intended tests ran. Exercise the result as its caller would and report what you observed, including manual checks and limits. Never skip or weaken a check.
5. Commit `feat(<TASK>): ...`. Do not push. Include all code, tests, links, README changes and other docs now. For a bug in merged code include the `Cause:` line, test and lesson (AGENTS.md). Later commits invalidate review and QA. Only fix review, QA or CI findings then, with fresh review and no `Cause:` or lesson. If the scope or LLD blocks you, report BLOCKED with the reason.
