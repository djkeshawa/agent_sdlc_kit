---
name: ticket-ask
description: 'Reads a ticket against itself, the team''s rules and the code of today before any code is written. Asks only where two lines cannot both hold.'
agent: agent
argument-hint: 'KEY | file | the ticket''s words'
tools: ['read', 'search', 'edit', 'execute']
---

Find out before any code is written whether the ticket can be built as it stands. Most tickets can: they get no question. A question costs a person's time, so each one needs its proof.
If a person typed this command, they want the questions only: write no code. If you follow it on the way to building the ticket, go on with the work where a step says so. Where this repository works by the flow in AGENTS.md, those rules hold: an edit of code still needs its task.

1. The ticket is what the user typed after the command: a Jira key, a file, or the ticket's words. If nothing was typed, it is the ticket of this conversation. If there is none, ask for it and wait.
   For a key, `java .agent/Sdlc.java jira get <KEY>` must print the ticket. If it does not, ask the person for the ticket's words and wait.
2. Read what the ticket touches, as you would before building it: the code and settings it changes, who reads what they give out, and the documents that rule them (docs/, its decisions and contracts, docs/agent/lessons.md, docs/agent/project-profile.md). If docs/agent/ticket-answers/ has a file on this ticket, run step 6 on it: what a person answered there is settled, never ask it again.
3. Look for two lines that cannot both hold:
   - the ticket against itself: work out each amount, time and example from the rule it states, and try the case between two of its criteria;
   - the ticket against a rule, a decision or a contract of the team;
   - what the ticket says about today against what the code does;
   - a value or a case that the ticket leaves out, where two sensible readings give another result. Think of the message you would write when the work is done: a sentence like "I read the ticket that way" or "if they meant the other, it needs a correction" is a question now.
   It is no question when:
   - the ticket asks for something other than the code does today: that is the work;
   - the ticket says that it changes the rule, or a newer decision has replaced the rule;
   - a rule, a document or the way the code does the same thing elsewhere settles it: do it that way;
   - nobody outside would see another result, or it is a name, a style or a test: choose yourself.
4. If nothing is left, write no file and go on with the work. If a person typed the command, say in one line that the ticket holds.
5. Else write docs/agent/ticket-answers/<KEY or short name>.md on the branch of this work, with one entry for each question. Add to a file that is there, and leave its answers as they are.

   ```
   Ticket: <KEY, the file's path, or typed>

   ## 1. Does the 50 EUR count before or after the voucher?
   - Says: ticket:4 "Orders of 50 EUR or more ship free"
   - Says: docs/decisions/0007-totals.md:12 "All limits count after discounts"
   - Example: an order of 52 EUR with a voucher of 10 %
   - A: 52.00 counts, it ships free
   - B: 46.80 counts, it pays 4.90
   - Take: B, the decision holds for every limit
   - Answer: open
   ```

   Copy the words of each line exactly. A and B say what comes out for the example, in one short sentence each. `Take` is the one you would choose, with one reason. Where the ticket leaves something out there is only one line: then add `- Looked: <files where the answer could stand>`.
6. Run `java .agent/Sdlc.java ticket-ask <that file>`. It reads the lines itself and shows a person nothing that is not proven. Do what it says about each entry. If no entry is left, remove the file and go on with the work.
7. Give the person the questions as it prints them, with nothing added, and end your turn. Write no code before the answer.
8. When the person has answered, put their words in `- Answer:` with their name and the day, such as `B (Ann, 2026-01-31)`. If they leave it to you: `your call, so B (Ann, 2026-01-31)`. Run step 6 again, build it that way, and commit the file with the change. An answer that is a rule for every ticket goes into docs/agent/lessons.md too.
   If nobody can answer (a run without a person), write `- Answer: nobody to ask: B`, build that, and put the question into your last message and the pull request.
