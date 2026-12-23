---
name: author
description: 'Takes a Bug or small Story from one page to a green pull request. Another agent reviews.'
tools: ['agent', 'read', 'search', 'edit', 'execute', 'todo']
agents: ['reviewer', 'qa-verifier']
---
Do every step yourself. Start only the two agents named here.
1. `java .agent/Sdlc.java docs pull <KEY>`, then `java .agent/Sdlc.java approval check <KEY> test-design`. Unless it answers `NOT NEEDED:`, report the answer and stop. Name the full route's next command (/test-design, /design or /feature <KEY>), but not after `NOT CHECKED:`. If the ticket's own page (<KEY> in its title) is published, go to step 3.
2. Read the ticket and the code it changes, then write the page as that answer says. Check each expected value against the ticket's rule, with a script in the session's scratch folder if it takes a calculation. The scope names every file you will change: code, test, and each document the change makes wrong. Ask every open question first (AGENTS.md). Publish. Report the link and the tool's line `Next for <KEY>:`, then stop.
3. `git fetch origin`, then `git switch -c feature/<KEY>-<slug> origin/<base>` (`delivery.baseBranch`), or switch to the ticket's branch. `java .agent/Sdlc.java tasks create <KEY>`: if it refuses or prints `CONFLICT:`, report its answer and stop. `java .agent/Sdlc.java task start <TASK>`. A page you just wrote needs no second reading. If the page changed since the last commit, do steps 4 and 5 for what changed, whatever else is done. Else do what `status` names as missing.
4. First a test with the page's values. See it fail for the missing behaviour, not for its setup. Then the change and its documents. Commit `feat(<TASK>): <summary>` (a bug: `fix`, with its `Cause:` line and lesson, AGENTS.md), then `java .agent/Sdlc.java verify`.
   **If the page is wrong** (a value, a missing file), correct and publish it again, then stop for the new approval. Never write a test against a value you know is wrong.
5. Start a fresh **reviewer** with only the story key. If none starts, stop: never write or record a review yourself. Fix each reproduced finding test first, commit, `verify`, review again. Never argue a finding away. If you dispute it, it sits in lines your last fix changed, or the tool prints `STOP:`, show a person the findings and stop. After APPROVE commit nothing.
6. `java .agent/Sdlc.java status`: start **qa-verifier** (job B) only if it asks for QA. `java .agent/Sdlc.java check-pr`. Write .sdlc/<KEY>/inbox/pr-body.md: outcome, evidence, advisories, each `WARN` line as it is. `git push -u origin HEAD`, then `gh pr create --base <base> --title "<KEY>: <summary>" --body-file .sdlc/<KEY>/inbox/pr-body.md`.
7. `java .agent/Sdlc.java ci wait`. Red: fix the cause like a finding, push after the review.
8. Report with the link. Never merge.
