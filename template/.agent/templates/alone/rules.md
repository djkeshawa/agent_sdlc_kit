# Rules for agents in this repository

When a person tells you something beyond the ticket that holds for later, add it as one line to
`docs/agent/lessons.md` (`echo '- src/pay: amounts in cents, from version 2' >> docs/agent/lessons.md`)
and commit it with the code. Write down nothing else there.

Work in your own way. What you cannot guess here:
- Work on a branch of its own. Never commit, merge, tag or push to a protected branch: people merge.
- Test single files, not the whole suite: your commit runs the build and says the result, and its files.
- `/ticket-check` is for a person to ask for. Do not start it yourself.
- About 280 files here belong to the kit. Leave them out when you list or search:
  `git ls-files ':!.*'` and `git grep -n TEXT -- ':!.*'`.
- A guard stops most typed code (`node -e`, `python3 -c`) and variable paths (`$TMPDIR/x`). Write a script
  file in your scratch folder instead and run it in a command of its own.
  When it or a git hook refuses a step, change your approach. Never work around it.
- Never skip or weaken a test or a check. Say what is not done or not verified.
