# Rules for agents in this repository

Write down in `docs/agent/lessons.md` what people tell you that holds for later, and commit it before you answer:
one line with the file or folder, the rule, and any start date or version. Read that file before coding.
A bug in merged code gets a line there too: what went wrong and how to prevent it.

Work in your own way. What you cannot guess here:
- Work on a branch of its own, and make the branch in a command of its own (`git switch -c NAME`).
  Never commit, merge, tag or push to a protected branch: people merge.
- Test single files freely. Before you commit code, run `java .agent/Sdlc.java verify` instead of all tests. The push reuses it.
- `/ticket-check` (a fresh agent compares the change with its ticket) is for a person to ask for. Do not start it yourself.
- About 280 files here belong to the kit. Leave them out when you list or search:
  `git ls-files ':!.*'` and `git grep -n TEXT -- ':!.*'`.
- Change files with your edit tool, or several in one command with `cat > FILE <<'EOF'` or `sed -i`.
- A guard refuses a whole command for one part of it: secrets (`.agent/local.env`, tokens, keystores, `~/.m2/settings.xml`), a change to
  a guardrail file (every folder with a dot, `AGENTS.md`, `CLAUDE.md`), code typed into the command (`node -e`, `python3 -c`),
  a file named through a variable (`$TMPDIR/x`).
  In place of typed code, write a script file in your scratch folder and run it in a command of its own.
  When it or a git hook refuses a step, change your approach. Never work around it.
- Never skip or weaken a test or a check. Say what is not done or not verified.
