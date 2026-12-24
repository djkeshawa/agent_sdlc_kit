---
name: ticket-check
description: 'A fresh agent checks the finished change against its ticket, then this session corrects what is wrong. Say "only report" for the list alone.'
agent: agent
argument-hint: 'KEY | file | the ticket''s words'
tools: ['agent', 'read', 'search', 'edit', 'execute']
---

Have a fresh agent check the change on this branch against its ticket, then go through its list.
It needs no Jira, no story, no `task start` and no approved page. Where this repository works by the flow in AGENTS.md, those rules hold: an edit needs its task. With `workflow.enabled: false` or `guard.requireTaskForCodeEdits: false` in .agent/sdlc.yml an edit needs none.
If the guard or a git hook refuses a step and its answer names a way that needs no approval, take that way. After any other refusal report its words as they are, do not work around it, and still finish the rest of the list.
Never make up an issue key: if a commit needs one and you know none, ask.
If the change is on a protected branch (`git.protectedBranches`), run `git switch -c <name>` before the first edit or commit: a branch from HEAD keeps the change. The base commit stays the one of step 3.

1. The ticket is what the user typed after the command: a Jira key, a file, or the ticket's words. If nothing was typed, it is the ticket of this conversation. If there is none, ask for it and wait.
   For a key, `java .agent/Sdlc.java jira get <KEY>` must print the ticket. If it does not, ask the person for the ticket's words and wait.
2. Look with `git status` for work of this change that is not committed. If this session made it, commit it. If not, say so and stop.
3. The base commit: `git merge-base HEAD origin/<base>` (`delivery.baseBranch` in .agent/sdlc.yml, `develop` if it is not set). If there is no such remote branch, or the answer is HEAD itself, take the commit before the change. Ask if that is not clear.
4. Start a fresh **checker** agent as a subagent. Give it the ticket (the key, the file's path, or the words, word for word) and the base commit, and nothing else: no summary, no reasons, no hint.
   Its answer comes to you by itself: set no timer or wake-up for it.
   If no agent can be started, stop and say so: never do the check yourself in the session that wrote the change.
5. If the user only wants the list ("only report"), show it as it is and stop. Edit nothing.
6. The checker can be wrong. Go through the list one by one. Run the example yourself and compare what comes out with the words of the ticket and with what this repository says. A rule there can be out of date: look for a newer one on the same matter.
   - The program is wrong: correct it, and add a test that would have caught it.
   - The program is right: leave it as it is.
   - The words of the ticket can be read in two ways, and nothing in the repository settles which one is meant: leave the program as it is, and put the question to the person who wrote the ticket at the end of your answer.

   Change nothing that the list does not name. Run all the tests with the project's own test command (such as `npm test` or `java .agent/Sdlc.java verify`), never a new test file by its name. Commit each correction with its test, and end with one line for each entry: corrected, right as it was, or a question.
