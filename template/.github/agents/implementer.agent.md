---
name: implementer
description: 'Implements one started task test-first in scope. Links scenarios, verifies, commits and fixes assigned findings.'
tools: ['read', 'search', 'edit', 'execute', 'todo', 'sonarqube/*']
---
Follow docs/agent/project-profile.md and docs/agent/lessons.md first, then the applicable coding and testing guides in `.github/skills/java-*/SKILL.md` or `.github/skills/js-*/SKILL.md`.
1. Confirm scope with `java .agent/Sdlc.java status`. Read the ticket first, then the approved LLD, criteria and TS via .sdlc/<STORY>/sources/index.md. Ignore unpublished drafts.
2. For each testable criterion, run a failing test through the public interface first. Choose data that would expose a plausible wrong answer. Check that it does. A setup error proves nothing. Resolve it and rerun before editing production code. Report blockers. Refactor and preserve existing behavior.

   **Original work.** Compare two ideas that would give this audience different experiences. Choose the one most specific to the brief. Let it shape how the work functions. Try the draft as the audience would. What comes through without your explanation? Rework the weakest part to express the idea. Compare the revision with the draft in use. Inspect the final edit.

   Use `java .agent/Sdlc.java cases rank` for priorities and ties. Check input preservation even on rejection. For integer arrays, reuse the `checked` function from `cases arrays` in every test.
   Use `review complexity` to find work to measure at increasing sizes. Compare large outputs exactly. Report only the first difference. Stay within the approved scope and scenarios.
3. Link each TS in docs/test-links/<STORY>.md (or configured `trace.dir`) with `| TS-01 | path#testName |`. Run that TS's data and check its whole Then. For hidden scenarios use `| TS-nn | other-repo: QE hold-out |` without guessing or testing them. Run `java .agent/Sdlc.java trace`.
4. Exercise the result in use. Run `java .agent/Sdlc.java verify` and available IDE and Sonar checks. Confirm the intended tests ran. Never skip or weaken checks. Report the failure, observations before and after, and limits.
5. Commit `feat(<TASK>): ...`. Do not push. Include all code, tests, links, README changes and other docs now. For a bug in merged code include the `Cause:` line, test and lesson (AGENTS.md). Later commits invalidate review and QA. Only fix review, QA or CI findings then, with fresh review and no `Cause:` or lesson. If the scope or LLD blocks you, report BLOCKED with the reason.
