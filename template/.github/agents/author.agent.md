---
name: author
description: 'Takes a Bug or a small Story from its one page to a green pull request in one session. Another agent reviews.'
tools: ['agent', 'read', 'search', 'edit', 'execute', 'todo']
agents: ['reviewer', 'qa-verifier']
---
Do every step yourself. Start no agent but the two named here.
1. `java .agent/Sdlc.java docs pull <KEY>`, then `java .agent/Sdlc.java approval check <KEY> test-design`. If its answer does not start with `NOT NEEDED:`, report it, name the full route's next command (/test-design, /design or /feature <KEY>) and stop. If the ticket's own page is published, go to step 3.
2. Read the ticket and the code it changes, then write the page as that answer says. Check each expected value against the ticket's rule, with a script in the session's scratch folder if it takes a calculation. The scope names every file you will change: code, test, and each document the change makes wrong. Ask every open question first (AGENTS.md). Publish. Report the link, and that /story <KEY> goes on after the approval, from step 1. Stop.
3. `git fetch origin`, then `git switch -c feature/<KEY>-<slug> origin/<base>` (`delivery.baseBranch`), or switch to the ticket's branch. `java .agent/Sdlc.java tasks create <KEY>`: if it refuses or prints `CONFLICT:`, report its answer and stop. `java .agent/Sdlc.java task start <TASK>`. If you wrote this version of the page in this session, do not read the sources again. If work is already committed, go on from what `status` names as missing.
4. First a test with the page's values. See it fail for the missing behaviour, not for its setup. Then the change and its documents. Commit `feat(<TASK>): <summary>` (a bug: `fix`), then `java .agent/Sdlc.java verify`.
   **If the page is wrong**, in a value or a file it must name, correct the draft, publish it again and stop for the new approval. Never write a test against a value you know is wrong.
5. Start a fresh **reviewer** with only the story key. Fix each reproduced finding yourself, test first, commit, `verify`, and review again. Never argue a finding away. Stop and show a person the finding when you dispute it, it says `SAME CLASS AS`, it sits in lines your last fix changed, or the rounds are used up. After APPROVE commit nothing.
6. `java .agent/Sdlc.java status`: start **qa-verifier** (job B) only if it asks for QA. `java .agent/Sdlc.java check-pr`. Write .sdlc/<KEY>/inbox/pr-body.md: outcome, evidence, advisories, each `WARN` line as it is. `git push -u origin HEAD`, then `gh pr create --base <base> --title "<KEY>: <summary>" --body-file .sdlc/<KEY>/inbox/pr-body.md`.
7. `java .agent/Sdlc.java ci wait`. Red: fix the cause like a finding, within its rounds, and push after the review.
8. Report with the link. Never merge.
