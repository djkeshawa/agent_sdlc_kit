---
name: fix-ci
description: 'Fix the failed CI checks of this branch''s pull request, push, and wait for CI again.'
agent: agent
argument-hint: '[PR number]'
tools: ['agent', 'read', 'search', 'edit', 'execute']
---

Fix the failed CI checks of the pull request of this branch. If the user typed a number after the command, it is the pull request's: when that is not the one of this branch, say so and stop.

1. Run `java .agent/Sdlc.java ci failures`. If its answer ends with `RESULT: GREEN`, say so and stop.
2. Start a fresh **ci-fixer** agent as a subagent and give it that answer. If no agent can be started, do its work yourself: reproduce each failure, fix its cause and never the check, run `java .agent/Sdlc.java verify`, commit.
3. Look at the commit: it changes only what the failures need. Then `git push origin HEAD` and `java .agent/Sdlc.java ci wait`.
4. If a check still fails, go back to step 2 with the new result, at most three times in all. Stop earlier when the same failure comes back, or when the cause is not in the code.
5. Report each failure with its cause and its fix, and what is still red. Never merge.
