# Agentic SDLC kit

**Your project has fixed bugs before. If one came back today, would a test notice?**

One command tells you. It takes your own past bug fixes back out of today's code, one at a time,
in a temporary copy, and runs your tests against each.

```sh
java -jar sdlc.jar
```

```text
CAUGHT     ae1323ba55df  2026-07-29  fix(isTaxID): reduce pl-PL and lv-LV check digit modulo 10 (#2827)
           by validators.test.js > Validators should validate taxID
UNNOTICED  3576b412da65  2026-07-31  fix(isTaxID): correct dk-DK century digit 5-8 year threshold (#2819)
           All 323 tests still pass without it. It is in src/lib/isTaxID.js, near `if (year < 58) {`.

RESULT  Your tests catch 4 of 5 old bugs. 1 could come back and no test would tell you.
```

These lines are from [validator.js](https://github.com/validatorjs/validator.js) (its tests run on built files, so it was
started with `--build "npm run build"`). With that bug, some correct Danish tax numbers were refused, and its 323
tests would not have told anyone. The command then prints a short task for your coding agent. An agent that got it wrote the
missing test, and the same command answered `CAUGHT`.

- **Get it:** download [sdlc.jar](https://github.com/djkeshawa/agent_sdlc_kit/releases/latest/download/sdlc.jar)
  and run it in the root of your project. It needs Java 17+ and Git. From source: `python3 -I packaging/start.py`.
- **It runs** Maven, Gradle, Jest, Vitest, Mocha and `node:test`.
- **It changes nothing** in your project, asks for no account and sends nothing anywhere.
  Your tests run with your own permissions, so use it on code you trust.

### Keep it for Copilot and Claude Code

`java -jar sdlc.jar add` brings five small files, and `remove` takes them out again. Add the rest when you want it.

| Add | What you get |
| --- | --- |
| `check`, with the small start | Your agent proves each bug fix: its test must fail without the fix |
| `lessons`, with the small start | A rule you say once is kept for the next session and for your team |
| `ticket-check` | A fresh agent compares the finished change with its ticket |
| `guard` | Force pushes, pushes to main, reading credentials and switching tests off are refused |
| `workflow` | The whole [delivery workflow](#team-delivery-from-design-to-merge), from design to merge, with Jira and Confluence |

[The small start](docs/14-small-start.md) says how to read each answer, what it cannot see, and how to add a tool of your own.

## Try one change

The small start looks back at old bugs. The pilot looks at the change in front of you, and comes with a demo.

Download [sdlc-pilot.zip](https://github.com/djkeshawa/agent_sdlc_kit/releases/latest/download/sdlc-pilot.zip)
(Java 21+ and Git 2.30+). Extract it outside your project. Open a terminal in the extracted
folder and run this offline demo on Linux, macOS or Windows:

```sh
java -jar sdlc-pilot.jar demo
```

Expect **REVIEW** for a disabled test, then **No blocking integrity findings** after the
demo restores it. It uses a temporary Git repository.

For your own trusted checkout, run these from the project root. Replace the quoted JAR path
with its actual location. Use `HEAD` for uncommitted edits. For a committed fix, use your
local target ref, such as `origin/main`, in all three commands.

```sh
java -jar "/path/to/SDLC Pilot/sdlc-pilot.jar" doctor HEAD
java -jar "/path/to/SDLC Pilot/sdlc-pilot.jar" scan HEAD
java -jar "/path/to/SDLC Pilot/sdlc-pilot.jar" check HEAD
```

**Doctor** reads local setup and history. **Scan** inspects the diff without running tests.
Run **check** when ready to execute the changed tests through Maven Surefire, Gradle, Jest,
Vitest, Mocha or `node:test`. Scan and check may run Git filters. Builds run with your local permissions.
Keep your normal test suite and human review.

If your pilot ZIP includes `runtime/`, use `./sdlc-pilot demo` on Linux or macOS, or
`.\sdlc-pilot.cmd demo` on Windows. Replace `java -jar "…/sdlc-pilot.jar"` with the
launcher path for project commands. See [pilot START.md](packaging/pilot/START.md) for
PowerShell examples, flat projects and advanced options. The
[full platform bundles](packaging/README.md#full-tool-without-a-jdk) include the full CLI and their own Java runtime.

The pilot keeps a passing boundary test as a note when another assertion in the same
file catches the change. The [full CLI](packaging/README.md) keeps its stricter
policy and additional reports. To prepare a ZIP from source, run `python3 packaging/pilot.py`
with Python 3.10+ and JDK 21+. See [how to run a team pilot](docs/12-team-pilot.md).

### Which part of the fix could disappear?

A patch fixes two prices. Its new test fails on the old code and passes now. Does it
notice **both** fixes? In a trusted checkout, try the local experiment.

```sh
java -jar /path/to/sdlc-pilot.jar check HEAD --isolate
```

```text
ISOLATE | DETECTED | shipping.js:1 | shipping.test.js # threshold | 2 runs
ISOLATE | SURVIVED | shipping.js:3 | Tests still passed in 2 runs
```

The test caught the threshold change. The express fee could revert unnoticed. Ask the
agent to add an assertion for express shipping above the threshold and rerun. The
[isolation check](docs/09-check.md#which-edits-can-disappear) samples up to four edits
in temporary copies. It runs extra builds and leaves the ordinary verdict unchanged.

If undoing a helper alone breaks a call, add
[`--linked`](docs/09-check.md#linked-edits) to `check HEAD --isolate`.
The extra result covers both edits together. For new test ideas,
[`cases money` and `cases arrays`](docs/09-check.md#local-planning-commands)
show rounding boundaries or turn your own examples into Java and Node tests.

### Check a requirement the patch might miss

A test at the free-shipping threshold can catch a fix while missing a broken express-shipping rule.
Put a reviewer-written test for express shipping in a separate directory, using its normal path
relative to the project root. Run it in addition to the change’s own tests.

```sh
java -jar /path/to/sdlc-pilot.jar check HEAD --acceptance ../review-tests
```

The [full local check](docs/09-check.md#independent-acceptance-tests) also runs Jest. For independent
Maven and Jest builds, try `--parallel` to run both copies concurrently. Teams can opt into
[required mandate approval and evidence](docs/10-mandate.md#requiring-approval-and-evidence).

## Choose the job you need

| Your question | Start here | What you get |
| --- | --- | --- |
| Would my tests notice an old bug that comes back? | [The small start](docs/14-small-start.md) | Your own past fixes, taken out one at a time, and the tests that notice. No setup. |
| Would these tests catch the bug? | [Local check](docs/09-check.md) or the [portable trial](#try-one-change) | Changed tests run against both versions, with findings for missing, skipped or inconclusive tests. No tracker required. |
| How do we stop agents repeating a mistake? | [Proven lessons](docs/13-lessons.md) | Give the kit the fix. It checks that it can tell the mistake from the correction, then tells an agent that repeats it, right after the edit. |
| Did the change stay within the agreed plan? | [Mandates](docs/10-mandate.md) | A person records the intended scope and tests to preserve. The report separates scope from test evidence. |
| How does our team deliver an approved story? | [Guided setup](#installing-the-full-workflow) and [daily workflow](docs/04-daily-workflow.md) | Jira and Confluence approvals, scoped tasks, a second review, QA and CI for Copilot, Claude Code or Codex. |

## What the kit can enforce

Local hooks catch common mistakes. A program running as the developer retains the
developer's permissions. The standard CI check has no local task state to verify
task paths. The separate PR report is advisory. Keep branch protection, required
CI checks and human approval in place. See [the limits](docs/06-guardrails-reference.md#limits---be-honest-with-your-team).

## Team delivery from design to merge

```
Jira story (product owner) + one pager / HLD in Confluence
   |
   |  /test-design KEY   (QE)        -> test scenarios + mind map page in Confluence
   |  HUMAN GATE: QE lead posts the approval line as a Jira comment
   |
   |  /design KEY        (developer) -> this team's LLD page with a machine-readable work breakdown
   |  HUMAN GATE: tech lead posts the approval line as a Jira comment
   |
   |  /feature STORY     (developer) -> Jira sub-tasks from the approved LLD, then per task:
   |      task start (edits limited to the task's paths) -> implementer (test first) -> verify
   |      then one blind review of the story (1..3 rounds) -> QA scenarios -> PR (gate) -> Jenkins + SonarQube
   |      -> CI auto-fix loop (fix reviewed before every push, max 3 failed rounds)
   |
   |  HUMAN GATE: a human reviews and merges the PR
```

A bug, or a story small enough for one page, takes one approval and one command: `/story KEY`
writes the page and stops; after the tech lead's approval the same command goes on to the pull
request. [docs/04](docs/04-daily-workflow.md#the-one-page-route).

A feature that spans several components adds an epic level on top: `/solution EPIC`
(architect) -> one story per component -> the flow above in each repository, with each
team's design held to its slice of the solution. [docs/08](docs/08-multi-component.md).

Read [docs/00-how-it-works.md](docs/00-how-it-works.md) for the agents, the gates and the four
guardrail layers.

<details>
<summary>Repository and template contents</summary>


```
agent_sdlc_kit/
├── README.md                      <- you are here
├── docs/                          <- guides by job
├── snippets/
│   ├── pom-quality-plugins.xml    <- JaCoCo, Spotless, SpotBugs, enforcer, failsafe for your pom.xml
│   ├── ArchitectureRulesTest.java <- ArchUnit rules (layers, no field injection, ...)
│   ├── node-quality.md            <- Node/TypeScript: scripts, Vitest JUnit + lcov, ESLint, Sonar, Jenkins
│   └── contracts-and-mutation.md  <- PIT / Stryker on changed code, Spring Cloud Contract / Pact
├── tests/e2e/                     <- the kit's own end-to-end test: python3 tests/e2e/run.py
└── template/                      <- copy its contents into your repository
    ├── AGENTS.md
    ├── .agent/
    │   ├── sdlc.yml               <- the ONE file you configure
    │   ├── Sdlc.java              <- java .agent/Sdlc.java <command>  (JDK 17+, no build step)
    │   ├── src/sdlc/              <- the tool, in layers: util, core, check, lesson, mandate, guard, workflow, integrations, cli, selftest
    │   ├── bin/sdlc, sdlc.cmd     <- fast launchers for hooks
    │   ├── templates/             <- test design, LLD, project profile, solution design, catalog-info.yaml
    │   └── local.env.example      <- your tokens go in local.env (git-ignored, use scoped credentials)
    ├── .githooks/                 <- pre-commit, commit-msg, pre-push
    ├── .github/
    │   ├── copilot-instructions.md, instructions/   <- rules every agent reads
    │   ├── agents/                <- orchestrator, analyst, qe-designer, designer, implementer, author,
    │   │                             reviewer, checker, qa-verifier, ci-fixer, architect, impact-analyst,
    │   │                             eval-runner
    │   ├── prompts/               <- /analyse, /story, /test-design, /design, /feature, /review, /fix-ci,
    │   │                             /ticket-check, /solution, /eval-scoping, /mandate
    │   ├── skills/                <- Java standards, testing, code review, Sonar fixes, Jira/Confluence
    │   ├── hooks/guardrails.json  <- Copilot agent hooks -> the tool
    │   │                             (Claude Code and Codex: `config apply` generates .claude/, .codex/, .agents/)
    │   ├── workflows/sdlc-pr-report.yml  <- the advisory report on a pull request (off until you set its image)
    │   ├── CODEOWNERS, pull_request_template.md
    └── .vscode/settings.json, extensions.json
```

</details>

## The guide

| # | Document | Time |
| --- | --- | --- |
| 0 | [How it works](docs/00-how-it-works.md) - flow, agents, gates, guardrail layers | 15 min |
| 1 | [Prerequisites](docs/01-prerequisites.md) - software and what to ask other teams for | 30 min |
| 2 | [Setup](docs/02-setup.md) - install into your repository, tokens, Confluence, hook test | 60 min |
| 3 | [Configuration](docs/03-configuration.md) - every `sdlc.yml` setting | reference |
| 4 | [Daily workflow](docs/04-daily-workflow.md) - one story from ticket to merge | read once |
| 5 | [CI: Jenkins, SonarQube, GitHub](docs/05-ci-jenkins-sonar.md) - what the kit needs from CI | 45 min |
| 6 | [Guardrails reference and limits](docs/06-guardrails-reference.md) | read once |
| 7 | [Troubleshooting](docs/07-troubleshooting.md) | when needed |
| 8 | [Features across several components and repositories](docs/08-multi-component.md) - scoping eval, catalog, solution design, contracts, locked and hold-out tests | when you need it |
| 9 | [`sdlc check`](docs/09-check.md) - the change in front of you, with nothing to configure: do its own tests notice it? | 10 min |
| 10 | [Mandates](docs/10-mandate.md) - say what a change may do, approve it without the diff, check the change against it | 10 min |
| 11 | [How the kit itself is verified](docs/11-verification.md) - for people who change the kit: the layers of checks and `sh verify/run.sh` | 5 min |
| 12 | [Team pilot](docs/12-team-pilot.md) - handoff, feedback and adoption decision | pilot lead |
| 13 | [Lessons that prove themselves](docs/13-lessons.md) - turn a corrected mistake into a check that speaks up when an agent repeats it | 5 min |
| 14 | [The small start](docs/14-small-start.md) - old bugs put back, five files for your agents, and how they come out again | 5 min |

## Installing the full workflow

Download [sdlc-team.zip](https://github.com/djkeshawa/agent_sdlc_kit/releases/latest/download/sdlc-team.zip)
(full JDK 17+ and Git 2.30+). Extract it outside the project. Run the installer
from a trusted project root with `--plan` to preview team setup.

```sh
java -jar "/path/to/sdlc-team/sdlc-init.jar" --plan
```

For a normal launch, omit `--plan` or run the packaged launcher with `init`.

```sh
"/path/to/sdlc-team/sdlc" init
```

The [installer](packaging/init/START.md) detects a first installation or a developer
joining a configured team. Joiners can skip the owner questionnaire. A repository
owner uses a dedicated branch and reviews the kit and project profile in two separate
pull requests. On PowerShell the launcher is `& "C:\Tools\sdlc-team\sdlc.cmd" init`.

See [team setup](docs/02-setup.md) for access, existing hooks and manual installation.
Kit maintainers can [build the team ZIP](packaging/README.md#guided-team-installer) from source.

## What was tested

<details>
<summary>Full kit verification and earlier live trials</summary>

- **Self test:** `java .agent/Sdlc.java selftest` - about 4,500 checks of the shell, file, MCP, git,
  secret, scope, gate and parsing rules, and of the multi-component additions (catalog, scans,
  contract diffs, solution design, stories, lanes, test locks, co-change, upgrade).
- **Full flow against mocks:** a scratch Maven repository with a mock Jira Cloud, Confluence
  Cloud, Jenkins and SonarQube and a fake `gh`: setup, doctor, ~30 hook decisions, docs
  find/pull, test design publish (with mind map), approvals (wrong version, edited comment,
  non-approver, bot, valid), LLD publish, sub-tasks, task scope, test-first verify, Stop hook,
  commit hooks (message, secret, disabled test), review loop, PR gate, push guard, CI digest
  (Jenkins test report and log, Sonar gate and issues), retro, merge sync, LLD changed after
  approval. Then a cross-component epic: scoping eval, catalog check / sync / scan / graph,
  solution design publish and approval, one story per component, solution slice, feature
  status, locked acceptance tests (agent edit, pre-commit, verify, check-pr), a contract change
  without a recorded lane, hold-out results without their inputs, co-change, trace import and
  kit upgrade. This test is in the repository: `python3 tests/e2e/run.py` (needs only a JDK, git and Python 3; see [tests/e2e](tests/e2e/README.md)).
- **Full flow against real services** (November 2026): Jira Cloud through the API gateway
  with a scoped bot token, Confluence Cloud on a second site, a private GitHub repository, a
  Jenkins LTS in Docker and SonarQube Cloud. Two human approvals posted in Jira, two Jira
  sub-tasks, two tasks implemented test-first with review loops, QA, a real pull request, and
  three real CI rounds (green, red on the SonarQube coverage gate, green after a reviewed fix).
  The bugs that run found are fixed (see docs/07 for the symptoms).

- **Live agent sessions in Claude Code (2.1) and Codex CLI (0.159)** with the generated
  setups: each attempted the same forbidden actions (force push, `-DskipTests`, reading
  `local.env`, writing `sdlc.yml`, `AGENTS.md` and its own hook config, editing out of scope with
  its edit tool and through `bash -lc`, posting an approval, `gh pr merge`); every one was
  refused, the in-scope edit was allowed, and the session-start, post-edit and Stop hooks reached
  the agent.

- **Node / TypeScript** (`stack: node`): the full mock flow on a TypeScript + Vitest project -
  analyse, designs and approvals, tasks with TS scopes, test-first `verify` (`tsc`, Vitest,
  build), JS test names in `trace`, commit blocks for `it.skip`, `.only`, `@ts-nocheck`,
  `eslint-disable` and secrets in `.ts`, 20 Node-specific hook decisions (`--passWithNoTests`,
  `npm publish`, `npm install`, `package.json`/`tsconfig`/`vitest.config` edits, `.env`,
  `~/.npmrc`), review, QA, PR gate, CI rounds and retro. The `snippets/node-quality.md` configs
  were run on that project. Then real CI for it: a private GitHub repository, Jenkins installing
  Node 22 and running `npm ci`, `tsc`, Vitest (JUnit read by Jenkins) and the build, and SonarQube
  Cloud analysing TypeScript with lcov coverage. Three real rounds on the PR: green, red on the
  new-code coverage gate (the digest named the file and its 11 uncovered lines), green after a
  reviewed fix.

- **Multi-component flow against real services** (November 2026): Jira Cloud, Confluence Cloud,
  a private GitHub repository and Jenkins, with a provider and a consumer repository: solution
  design and its approval, stories per component, slices, lanes, the contract check, locked
  acceptance tests, a pull request through Jenkins, a solution change that re-opened only the
  consumer's design, hold-out results, the scoping eval and co-change. What it covered, the four
  bugs it found, and what it did not cover: [docs/08](docs/08-multi-component.md#testing-it).

Not tested: Jira/Confluence Data Center, a Windows machine, GitHub Enterprise Server, and a
live VS Code + Copilot session (its hooks were driven with the payloads VS Code and the Copilot
CLI send). Do the 10-minute hook test in docs/02 on your machine, with every tool you use.

</details>

## License

Apache License 2.0. See [LICENSE](LICENSE).
