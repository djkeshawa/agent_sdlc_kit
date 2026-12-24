---
name: fix-ci
description: 'Fix the failed CI checks of this branch''s pull request, push, and wait for CI again.'
agent: agent
argument-hint: '[PR number]'
tools: ['agent', 'read', 'search', 'edit', 'execute']
---

Fix the failed CI checks of the pull request of this branch. If the user typed a number after the command, it is the pull request's: when that is not the one of this branch, say so and stop.

1. Run `java .agent/Sdlc.java ci wait`. It waits until every check is done, at most `ci.waitMinutes` (60). If your tool cuts it off, run it again.
   - First look for a warning that the PR head is not your local HEAD: the result, green or not, is for an older commit. Run it once more; if it still warns, say so and stop.
   - `RESULT: GREEN`: say so and go to step 5.
   - `RESULT: FAILED`: go on with step 2.
   - Anything else is no result: no pull request, no check reported, checks still pending at the limit, or `gh` failed. Report its words as they are and stop. Never call that green.
2. Start a fresh **ci-fixer** agent as a subagent and give it the whole answer. If no agent can be started, do its work yourself: reproduce each failure, fix its cause and never the check, run `java .agent/Sdlc.java verify`, commit.
3. Look at the commit: it changes only what the failures need. Then run `git push origin HEAD` and step 1 again.
4. Do this at most three times in all. Stop earlier when the same failure comes back, or when the cause is not in the code.
5. Report each failure with its cause and its fix, and what is still red. Never merge.
