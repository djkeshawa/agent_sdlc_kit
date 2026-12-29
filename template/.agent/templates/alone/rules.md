# Rules for agents in this repository

When a person tells you something beyond the ticket that holds for later, add it as one line to
`docs/agent/lessons.md` (`echo '- src/pay: amounts in cents, from version 2' >> docs/agent/lessons.md`)
and commit it with the code. Write down nothing else there.

- About 40 files here belong to the kit. Leave them out when you list or search:
  `git ls-files ':!.*'` and `git grep -n TEXT -- ':!.*'`.
- A guard stops most typed code (`node -e`, `python3 -c`) and variable paths (`$TMPDIR/x`). Write a script
  file in your scratch folder instead and run it in a command of its own.
