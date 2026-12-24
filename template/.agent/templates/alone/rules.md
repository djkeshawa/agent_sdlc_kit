# Rules for agents in this repository

Work in your own way. These rules hold for every change.

## What this team has learned
Read `docs/agent/lessons.md` before coding, and `docs/agent/project-profile.md` if there is one.
- When a person tells you a rule of the team, add it to `docs/agent/lessons.md` and commit it at once,
  before other work: one line with the file or folder, the rule, and any start date or version.
- When you fix a bug in merged code, add one line there too: the file, what went wrong and how to
  prevent it. Add a test that fails without the fix.

## Check against the ticket
When the change is finished and committed, `/ticket-check` lets a fresh agent compare it with its ticket.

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
