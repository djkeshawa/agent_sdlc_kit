---
name: ticket-check
description: A fresh agent checks the finished change against its ticket, then this session corrects what is wrong. Use it when a person asks for it, when a ticket has about eight rules or more, or when a mistake could not be taken back. Say "only report" for the list alone.
---

Have a fresh agent check the change on this branch against its ticket, then go through its list.

1. The ticket is what the person typed after the command: a file, or the ticket's words. If nothing was typed, it is the ticket of this conversation. If there is none, ask for it and wait.
2. Look with `git status` for work of this change that is not committed. If this session made it, commit it. If not, say so and stop.
3. The base commit is where this branch left its base branch: `git merge-base HEAD origin/HEAD`. If the answer is HEAD itself, take the commit before the change. Ask if that is not clear.
4. Start a fresh agent as a subagent. Give it the ticket (the file's path, or the words, word for word), the base commit and the text of `checker.md` in this skill's folder, and nothing else: no summary, no reasons, no hint. If no agent can be started, stop and say so: never do the check yourself in the session that wrote the change.
5. If the person only wants the list ("only report"), show it as it is and stop. Edit nothing.
6. The checker can be wrong. Go through the list one by one. Run the example yourself and compare what comes out with the words of the ticket and with what this repository says. A rule there can be out of date: look for a newer one on the same matter.
   - The program is wrong: correct it, and add a test that would have caught it.
   - The program is right: leave it as it is.
   - The words of the ticket can be read in two ways, and nothing in the repository settles which one is meant: leave the program as it is, and put the question to the person who wrote the ticket at the end of your answer.

   Change nothing that the list does not name. Run all the tests with the project's own test command. Commit each correction with its test, and end with one line for each entry: corrected, right as it was, or a question.
