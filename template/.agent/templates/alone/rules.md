# Rules for agents in this repository

Write down in `docs/agent/lessons.md` what people tell you that holds for later, and commit it before you answer:
one line with the file or folder, the rule, and any start date or version. Read that file before coding.
A bug in merged code gets a line there too: what went wrong and how to prevent it.

Work in your own way. What you cannot guess here:
- Work on a branch of its own, and make the branch in a command of its own (`git switch -c NAME`).
  Never commit, merge, tag or push to a protected branch: people merge.
- Run the project's own tests before you finish. Nothing else is asked of you: a push runs `java .agent/Sdlc.java verify` by itself.
- `/ticket-check` (a fresh agent compares the change with its ticket) is for a person to ask for. Do not start it yourself.
- About 280 files here belong to the kit. Leave them out when you list or search:
  `git ls-files ':!.*'` and `git grep -n TEXT -- ':!.*'`.
- Change files with your edit tool, or several in one command with `cat > FILE <<'EOF'`, `sed -i` or `python3 -I - <<'EOF'`.
  Such Python only opens files it names in full, and imports no more than `re`, `json`, `pathlib` and the like.
- A guard refuses a whole command for one part of it: secrets (`.agent/local.env`, tokens, keystores, `~/.m2/settings.xml`), a change to
  a guardrail file (every folder with a dot, `AGENTS.md`, `CLAUDE.md`), code typed into the command (`node -e`, `node - <<'EOF'`, `python3 -c`),
  a file named through a variable (`$TMPDIR/x`).
  When it or a git hook refuses a step, change your approach. Never work around it.
- Never skip or weaken a test or a check. Say what is not done or not verified.
