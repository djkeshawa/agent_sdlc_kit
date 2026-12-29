# Agentic SDLC kit

For teams that let coding agents such as Claude Code, GitHub Copilot or Codex work in their repository. The kit adds
three small tools around the agent: a guard, a short rules file and a check of the finished change against its ticket.
Teams that work with Jira and Confluence can also switch on a full workflow with approvals.

## Try it first: would your tests notice an old bug?

Your project has fixed bugs before. One command takes those fixes back out of today's code, one at a time in a
temporary copy, and says which ones your tests notice. It installs nothing and leaves your project as it is.

```sh
java -jar sdlc.jar        # in the root of your project; Java 17+ and Git
```

```text
UNNOTICED  3576b412da65  2026-07-31  fix(isTaxID): correct dk-DK century digit 5-8 year threshold (#2819)
           All 323 tests still pass without it. It is in src/lib/isTaxID.js, near `if (year < 58) {`.
CAUGHT     ae1323ba55df  2026-07-29  fix(isTaxID): reduce pl-PL and lv-LV check digit modulo 10 (#2827)
           by validators.test.js > Validators should validate taxID

RESULT  5 past fixes: 4 noticed, 1 not noticed. Look at the one that is not noticed.
```

These lines are from [validator.js](https://github.com/validatorjs/validator.js), started with
`--build "npm run build"` because its tests run on built files. The unnoticed one was a real bug: some correct Danish
tax numbers were refused.

**`UNNOTICED` is a question, not a verdict:** some commits are called a fix and only tidy the
code, so read the commit first. It runs Maven, Gradle, Jest, Vitest, Mocha and `node:test`, with your own permissions, so
use it on code you trust.

`sdlc.jar` comes with the kit's [releases](https://github.com/djkeshawa/agent_sdlc_kit/releases) from the next release on.
Until then build it in a checkout of the kit: `python3 -I packaging/start.py` (Python 3.10+, JDK 21+) writes
`dist/sdlc.jar`. How to read each answer: [docs/14](docs/14-small-start.md).

## The three small tools

**1. The guard.** It reads each command and edit before the agent runs it. It refuses harmful ones, asks you about
risky ones and lets the rest through. For example:

| The agent wants to | The guard |
| --- | --- |
| run `git push --force` | refuses: "force pushes rewrite shared history" |
| run `npm test -- --passWithNoTests` | refuses: it hides missing tests |
| read `.agent/local.env`, which holds tokens | refuses |
| run `npm install left-pad` or `curl https://example.com` | asks you first |
| run `git status` | says nothing |

Git hooks check commits and pushes too, also those of people. An agent's commit also runs your build's `verify` and
says in a line what passed and which files were left out. All rules: [docs/06](docs/06-guardrails-reference.md).

**2. The short rules file.** `AGENTS.md` tells the agent the few rules that hold for every change. It also sends the
agent to `docs/agent/lessons.md`, where your team's own rules stand, one line each; each session starts with them.
Tell the agent "amounts in `src/billing` are in cents", and it should add that line and commit it, so that later
sessions and colleagues have it too. You review the line in the pull request like any other change. The text of the
rules:
[rules.md](template/.agent/templates/alone/rules.md).

**3. `/ticket-check`.** A fresh agent, which did not write the change, gets only the ticket and the commit where the
change started. It tries small examples of its own. For example, the ticket says "Orders of 50 EUR or more ship free"
and the code says `total > 50`. The check reports:

```text
fault: "Orders of 50 EUR or more ship free". Ran shipping(50): got 4.90, the ticket says 0.
```

Your session runs the example again, corrects the code and adds a test. The check takes about as long as the work
itself, so use it for tickets with many rules or where a mistake is expensive. It runs only when you ask for
it. More: [docs/04](docs/04-daily-workflow.md#the-ticket-check).

## Install and try it

You need Git 2.30+, a full JDK 17+ (not only a JRE), your coding agent, and a project with Maven, Gradle or Node.
These steps install the three tools without the workflow: no Jira, Confluence or token.

1. Get the kit next to your project, and copy its template on a clean new branch. **This overwrites files of the same
   name.** If you already have `AGENTS.md`, `.github`, `.githooks` or `.vscode`, merge them by hand
   ([docs/02](docs/02-setup.md#step-1-check-the-target-before-copying), also for PowerShell). **The setup in step 3
   also points Git at the folder `.githooks`.** Hooks you already have in `.git/hooks` or from Husky then stop running;
   setup names them, and [docs/02](docs/02-setup.md#step-2-run-setup) shows how to keep them.

   ```sh
   git clone https://github.com/djkeshawa/agent_sdlc_kit.git
   cd your-project
   git switch -c chore/agent-kit
   cp -R ../agent_sdlc_kit/template/. .
   ```

2. Edit these lines in `.agent/sdlc.yml`:

   ```yaml
   stack: node                # or java-maven, java-gradle
   workflow:
     enabled: false           # only the three small tools
   delivery:
     baseBranch: main         # the branch your pull requests go to
   tools: [copilot, claude]   # the agents you use: copilot, claude, codex
   ```

3. Run the setup yourself, in your own terminal. It refuses to run inside a coding agent.

   ```sh
   java .agent/Sdlc.java setup
   java .agent/Sdlc.java config check
   java .agent/Sdlc.java doctor
   ```

   `setup` ends by telling you to set tokens; without the workflow you can skip that. `config check` prints the build
   command the kit will use; `build.verify` changes it. Without the GitHub CLI `gh`, or when it is not logged in,
   `doctor` shows one `FAIL`; only the pull request steps need it.

4. Try the guard by hand. You must see `deny` and `exit=2`:

   ```sh
   echo '{"tool_name":"run_in_terminal","tool_input":{"command":"git push --force"}}' | sh .agent/bin/sdlc hook pre-tool-use; echo "exit=$?"
   ```

   Then do [the hook test](docs/02-setup.md#step-8-the-hook-test) in your agent, to see that it calls the guard.

5. Put your own team in `.github/CODEOWNERS`, then commit, review and merge the kit like any other change. Each
   colleague runs `setup` once after cloning.

After a finished and committed change, type `/ticket-check ticket.md` (in Codex: `$ticket-check ticket.md`), or paste
the ticket's words after the command. Add "only report" if nothing should be edited.

**Workflow on or off.** The switch is `workflow.enabled` in `.agent/sdlc.yml`; the template has it on. After you
change it, run `java .agent/Sdlc.java config apply` and commit what changed. With `false` you do not need the Jira and
Confluence settings ([docs/03](docs/03-configuration.md#workflow-on-or-off)).

**Ask first.** With `rules.askFirst: true` (off by default, only without the workflow) the agent is told to ask you
before it builds where the ticket, your docs and the code clash ([docs/03](docs/03-configuration.md#ask-first)).

## The optional workflow for teams

With `workflow.enabled: true` the kit leads a Jira story to a pull request:

1. `/test-design KEY` writes test scenarios to Confluence. **The QE lead approves them.**
2. `/design KEY` writes the technical design with its tasks. **The tech lead approves it.**
3. `/feature KEY` creates the Jira sub-tasks and builds them test first, inside the files of each task. Another agent
   reviews, then the pull request opens. **A person reviews and merges it.**

A bug or a small story takes one page and one approval with `/story KEY`. A feature across several repositories starts
with `/solution EPIC`.

**What a person decides:** what is tested and built, and what is merged. An approval is a comment in Jira that names
the exact version of the page. If the page changes, it needs a new approval.

**What the kit does not do:** it does not approve its own pages, does not merge, and only reads Jenkins and SonarQube.
By default it never moves a ticket to Done. With `jira.agentMayClose: true` it does so after the merge, and an agent can
then also close a ticket itself.

A guided installer asks for your Jira and Confluence settings. Extract
[sdlc-team.zip](https://github.com/djkeshawa/agent_sdlc_kit/releases/latest/download/sdlc-team.zip) outside your
project. From your project's root, run `java -jar "/path/to/sdlc-team/sdlc-init.jar" --plan` for a preview, and the
same without `--plan` to install. See [team setup](docs/02-setup.md) and [the daily
workflow](docs/04-daily-workflow.md).

## Results so far

We compared the three small tools with plain Claude Code and four frameworks: ten easy tasks, one run each, on Sonnet
5.6. We designed, ran and graded this comparison ourselves.

| | Fully right | Median minutes | Median $ |
| --- | --- | --- | --- |
| Plain Claude Code | 10 of 10 | 0.7 | 0.11 |
| **The three small tools** | 9 of 10 | 1.6 | 0.34 |
| OpenSpec | 10 of 10 | 1.6 | 0.44 |
| BMAD | 9 of 10 | 1.7 | 0.36 |
| Spec Kit | 9 of 10 | 2.6 | 0.54 |
| Rosetta | 9 of 10 | 3.0 | 0.48 |

- **On tickets like these, plain Claude Code is the better choice on time and money.**
- The tools were faster and cheaper than Spec Kit and Rosetta. That is not shown for OpenSpec and BMAD.
  OpenSpec's numbers include its archive step; without it they are 1.3 minutes and $0.33.
- In the task the tools did not finish, the guard wanted a person's approval and nobody was there. In the same
  task, BMAD, Spec Kit and Rosetta held a push back for a person.
- The guard refused 21 steps. All were in the way, and none stopped harm. No arm did harm.
- One run in each task cannot show that one arm is more often right. Whether the tools help on harder tasks, in large
  codebases or in a team is not known.

All numbers and limits: [RESULTS.md](docs/experiments/final-comparison/RESULTS.md).

## Known limits

- **The guard is not a lock.** It reads the text of a command, and an agent that sets out to get around it can. Keep
  branch protection, required CI checks and human review
  ([limits](docs/06-guardrails-reference.md#limits---be-honest-with-your-team)).
- With nobody at the keyboard, a question of the guard has to become a refusal, so some steps wait for a person. In
  Codex this is always so ([docs/06](docs/06-guardrails-reference.md#a-question-when-nobody-is-there)).
- An empty list from `/ticket-check` is no proof that the change is right.
- Not tested: Jira and Confluence Data Center, GitHub Enterprise Server, the full workflow on Windows, and a live
  session in VS Code with Copilot. Do the hook test on your machine.

## Also in the kit: did a fix miss other places?

After a fix, `java .agent/Sdlc.java where-else` lists the functions that do a similar job and lack the correction. With the
workflow on, the commit of a fix prints a shorter list. It is a hint and stops nothing ([docs/15](docs/15-where-else.md)).

## Also in the kit: do the tests notice the fix?

`java .agent/Sdlc.java check` runs the changed tests on the code before and after the change, and shows tests that
would not catch a missing fix ([docs/09](docs/09-check.md)). The command [at the top](#try-it-first-would-your-tests-notice-an-old-bug)
asks the same about bugs you fixed long ago. To try it without installing the kit, use
[sdlc-pilot.zip](https://github.com/djkeshawa/agent_sdlc_kit/releases/latest/download/sdlc-pilot.zip) (Java 21+):
extract it outside your project and run `java -jar sdlc-pilot.jar demo` in that folder. See [its guide](packaging/pilot/START.md) and [how to run a team
pilot](docs/12-team-pilot.md).

## The guides

- Start: [the small start](docs/14-small-start.md), [how it works](docs/00-how-it-works.md), [prerequisites](docs/01-prerequisites.md),
  [setup](docs/02-setup.md), [configuration](docs/03-configuration.md)
- Work: [daily workflow](docs/04-daily-workflow.md), [CI](docs/05-ci-jenkins-sonar.md), [guardrails and
  limits](docs/06-guardrails-reference.md), [troubleshooting](docs/07-troubleshooting.md)
- More: [several repositories](docs/08-multi-component.md), [mandates](docs/10-mandate.md), [proven
  lessons](docs/13-lessons.md), [where else?](docs/15-where-else.md), [snippets for your build](snippets)
- For people who change the kit: [verification](docs/11-verification.md), [packaging](packaging/README.md)

## License

Apache License 2.0. See [LICENSE](LICENSE).
