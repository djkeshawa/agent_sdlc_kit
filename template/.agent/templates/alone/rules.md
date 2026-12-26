# Rules for agents in this repository

Work in your own way. These rules hold for every change.

## What this team has learned
Read `docs/agent/lessons.md` before coding, and `docs/agent/project-profile.md` if there is one.
- When a person tells you a rule of the team, add it to `docs/agent/lessons.md` and commit it at once:
  one line with file or folder, rule and any start date or version.
- When you fix a bug in merged code, add one line there too: the file, failure and prevention.
  Add a test that fails without the fix.
- A fix mends every place with the same mistake, not only the reported one.

## Check against the ticket
`/ticket-check` lets a fresh agent compare the committed change with its ticket. Then you correct what
it finds; "only report" is for a person to say. It doubles the time.
Run it once, after the commit, when one of these is true:
- the ticket has many rules or special cases, about eight or more;
- rules for this work stand in other files, such as docs or decisions;
- a mistake could not be taken back: money paid, a message sent, data deleted, access given.
For any other change your own tests are enough: do not run it, unless a person asks for it.

## Hard rules
- Never skip or weaken checks (`-DskipTests`, `--passWithNoTests`, `@Disabled`, `it.skip`, `--no-verify`, lowered thresholds).
- Never read or print secrets (`.agent/local.env`, tokens, keystores, `~/.m2/settings.xml`).
- Never edit guardrail or state files (`.agent/`, `.github/`, `.githooks/`, `.vscode/`, `.claude/`,
  `.codex/`, `.agents/`, `.sdlc/`, `AGENTS.md`, `CLAUDE.md`).
- Change files with your edit tool. The guard stops inline code (`python3 - <<EOF`, `node -e`).
- When the guard or a git hook refuses a step, change your approach. Never work around it.
- Work on a branch of its own. Never merge, tag or push to protected branches: people merge.
- Before you finish, run `java .agent/Sdlc.java verify`.
- Report honestly: what changed, the exact verify result, what is not done or not verified.
