# Rules for agents in this repository

Work in your own way. These rules hold for every change.

## What this team has learned
Read `docs/agent/lessons.md` before coding, and `docs/agent/project-profile.md` if there is one.
- When a person tells you a rule of the team, add it to `docs/agent/lessons.md` and commit it at once,
  before other work: one line with the file or folder, the rule, and any start date or version.
- When you fix a bug in merged code, add one line there too: the file, what went wrong and how to
  prevent it. Add a test that fails without the fix.

## Before you write code for a ticket
Read the ticket against itself, against the team's rules and decisions, and against what the code does today.
- They agree: say nothing about it and start. That a ticket changes what the code does is no conflict.
- Two lines cannot both hold, or you would have to write "I read the ticket that way" about a result: ask
  before you build, not after. Follow `.github/prompts/ticket-ask.prompt.md` (`/ticket-ask`). It shows a
  person the lines and one short question.

## Check against the ticket
`/ticket-check` lets a fresh agent compare the committed change with its ticket. Then you correct what
it finds; "only report" is for a person to say. It takes about as long as the work itself.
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
