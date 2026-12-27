# End-to-end test of the kit

One story from ticket to merge, against mock services, in about a minute:

```bash
python3 tests/e2e/run.py
```

It needs a JDK 17+, git and Python 3 on Linux or macOS (WSL on Windows). No Maven, no network,
no accounts. The flow ends with `N/N checks passed`, and the conformance cases after it with
`N/N examples pass sdlc mandate check` and `N/N conformance cases passed`; the exit code is 0
only when all pass.
`flow.py` takes `GIT_*`, `JIRA_*`, `CONFLUENCE_*`, `JENKINS_*`, `SONAR_*` and `*_proxy` of your
shell out of its environment, so the run stays in its temporary folder and talks to the mock only.
`--keep` leaves the test project on disk so you can look at `.sdlc/` and the git history.

## What it does

`run.py` starts `mock.py` on a free local port, runs `flow.py` against `template/` in a
temporary folder, then stops the mock. At the same time, `conformance.py` replays up to four
independent cases at once in separate repositories. Its report follows the flow in the log.
Both processes must succeed.

| File | Role |
| --- | --- |
| `mock.py` | Jira Cloud, Confluence Cloud, Jenkins and SonarQube in one small HTTP server, plus a PR store for the fake `gh`. Test control is under `/__admin/*` |
| `bin/gh` | a fake GitHub CLI: `pr create`, `pr view`, `pr checks`, `auth status` |
| `flow.py` | the test itself: installs the template into a scratch repository and walks the flow |
| `bugroute.py` | a ticket of type Bug on the one-page route (one page, one approval, no test design), run by `flow.py` in its namespace, in a copy of its project |
| `smallroute.py` | a small story on the one-page route: one page, one approval, a contract file touched late that the gates refuse, and the way out through a test design. Run by `flow.py` in its namespace, in a copy of its project |
| `jiraflow.py` | what a team lead sees in Jira: a person's status that stays, a status that cannot be reached, one comment for a stop and one when the work goes on, a busy Jira, an answer that got lost, the merge found from another branch. Run by `flow.py` in its namespace, in a copy of its project |
| `authorroute.py` | `/story`: a small story from ticket to green CI with the commands of `author.agent.md`, taken from that file and run in its order behind the guard's hook: a wrong value on the approved page corrected and approved again, a review finding fixed in a new session and reviewed again, a red CI, a new version of the page after the pull request, and a page that outgrows the route. Then a bug from ticket to green CI, all commands in order again. Run by `flow.py` in its namespace, in a copy of its project |
| `vitest.py` | `sdlc check` against real Vitest, run by `flow.py` in its namespace (below) |
| `maven.py` | `sdlc check` against real Maven, Surefire and JUnit 4 and 5: `python3 tests/e2e/maven.py BUILD WORKDIR`. Not part of `run.py`; `sh verify/run.sh real` runs it |
| `gradle.py` | `sdlc check` against real Gradle and JUnit 4 and 5: `python3 tests/e2e/gradle.py BUILD WORKDIR` ([below](#real-gradle)). Not part of `run.py`; `sh verify/run.sh real` runs it |
| `vitest-runtime/` | the pinned Vitest that `vitest.py` runs against (`npm ci` there; `verify/run.sh real` does it) |
| `multi.py` | the multi-component checks (scoping eval, catalog, solution design, stories, contracts, locks, hold-outs), run by `flow.py` in its namespace |
| `prreport.py` | `sdlc check --pr-report` as CI runs it: the tool's classes from outside the checkout, the base from the event, a pull request that edits `sdlc.yml` and the tool in the checkout. Run by `flow.py` in its namespace; by hand `python3 -I tests/e2e/prreport.py BUILD WORKDIR` |
| `attacks.py` | the three local attacks on `sdlc check --pr-report` (an edited `sdlc.yml`, an edited tool, a changed base branch name), each against its honest twin, with the report step of the installed workflow, real Docker and the kit's image named by its digest: `python3 -I tests/e2e/attacks.py --build REPO WORKDIR` (or `--image IMAGE`). Not part of `run.py`; `sh verify/run.sh package` runs it ([docs/11](../../docs/11-verification.md#the-attacks-on-the-report-on-a-pull-request)) |
| `conformance.py` | replays the conformance cases of [spec/conformance](../../spec/conformance/README.md) against `sdlc check --mandate`: `run.py` runs it alongside the flow for the cases that run no test; `sh verify/run.sh real` runs it with `--runs` for the cases that run tests (below) |
| `start.py` | the small start as a person meets it: old bugs put back in small Node projects, each feature added and removed with a comparison byte by byte, the launcher, a clone with Windows line ends. `python3 -I packaging/start.py && python3 -I tests/e2e/start.py dist/sdlc.jar [folder with node_modules/mocha]`. Not part of `run.py`, and CI does not run it yet: run it by hand |
| `run.py` | starts and stops everything |
| `live.py` | the same tool against a real Jira and Confluence test project. Not part of `run.py`; `sh verify/run.sh live` runs it ([below](#the-live-run)) |

`flow.py` covers: setup, `config check` / `config apply`, doctor, the git hooks, `docs pull`,
test design publish with the mind map, approvals (wrong person, edited comment, changed page,
four eyes), LLD publish, sub-tasks, task scope, test-first `verify`, the commit hooks (message,
secret, disabled test), the review loop, QA, the PR gate, the push guard, two CI rounds (red on
the Sonar gate, then green), retro, merge sync, and the hook payloads of Copilot, Claude Code
and Codex. The build is a stand-in (`tools/Build.java` compiles `src/` and runs the tests) so
that the test does not need Maven.

It also replays the spellings that once got past the guard, and must stay refused or ask:
escaped and decoded secret paths, `-DskipTests` through a wrapper shell or `MAVEN_OPTS`, git
settings that run a program, `gh pr new`, `gh pr review -a`, `cd` followed by a relative path,
a symbolic link in the drafts folder, patches and archives, and scripts nobody reviewed.

## JavaScript pilot compatibility

Run the pilot against temporary Git repositories with Node 22 and an existing set of test
packages. The suite accepts either the extracted launcher or the portable JAR. Use a
separate npm prefix for fixtures. The following versions reproduce the Linux examples.

```sh
rt=$(mktemp -d)
npm install --prefix "$rt" --no-save --ignore-scripts --no-audit --no-fund \
  jest@30.2.0 vitest@3.2.4 vue@3.5.22 @angular/core@20.3.0 \
  react@19.2.0 react-dom@19.2.0 next@16.0.10
python3 -I packaging/pilot.py --bundle
unzip dist/sdlc-pilot-linux-x64.zip -d "$rt"
python3 -I tests/e2e/pilot_js.py "$rt/sdlc-pilot-linux-x64/sdlc-pilot" "$rt/node_modules"
```

Append the full CLI JAR or compiled classes directory as the third argument to also check
Jest mandate evidence, missing approval, separate reviewer tests and parallel replay.
The Maven `acceptance` shape tests a partial fix against an independent JUnit requirement.

For Jest 29, use a fresh fixture folder and substitute jest@29.7.0. The suite exercises
Node URL parsing, a Next.js TypeScript route using next/jest, React JSX rendering, Vue
computed values and Angular signals. It also checks retries, missing imports, disabled
tests and runner selection in packages using both Jest and Vitest. It covers unit tests.
Browser interactions, framework CLI builds and type checking stay in the project suite.

## Real Vitest

The self test runs the check's own reporter for Vitest under `node` when `node` is on the PATH
(it says in one line when it is not); the flow then checks that it ran. `vitest.py` runs `sdlc
check` against real Vitest on throw-away repositories (retries, a guard replaced, ordinary work,
titles with line breaks, tabs and the characters XML changes) only where it is told where Vitest
is installed, as the test installs nothing from the network:

```bash
SDLC_E2E_VITEST_NODE_MODULES=/path/to/node_modules python3 tests/e2e/run.py
```

The folder is linked into each repository, never changed by the test (Vitest writes its own cache
there, under `.vite`). Without the variable the flow prints one `SKIP` line for these checks. By
hand: `python3 -I tests/e2e/vitest.py BUILD NODE_MODULES WORKDIR`, with BUILD a copy of a self-test
copy's `.agent/.build` outside any `.agent` folder.

## Real Gradle

`gradle.py` checks the Gradle runner of `sdlc check` in two ways. A small Java program, run from
its source, calls the runner on a project and prints what it gave: a passing, failing and erroring
test, code and tests that do not compile, a class with no test, tests named by their methods where
Gradle reports display names, a test run alone, a second run with
nothing changed (build cache and configuration cache on), a build that writes its reports
elsewhere, a multi-project build (a child project, a project named apart from its folder, one with
no build file, a `buildSrc`, an included build), a Kotlin DSL build, a test file swapped for one of
the same size and time, and a run stopped at its bound. Then `sdlc check` and `sdlc check
--mandate` on git repositories, as `maven.py` does; two of the changes (`collide`, `replace-param`)
were given to Maven too, and the Gradle runner must say what Maven said. Its last line is `N/M real-Gradle checks
passed`.

`gradle` must be on the PATH. `sh verify/run.sh real` puts a stand-in there that runs the image
pinned in `verify/run.sh` when the machine has no Gradle; then `gradle.py` also runs the check in one
container and lists every process left there after a run stopped at its bound. The repository's
Gradle wrapper of one check is made by `gradle wrapper` from a zip of that same Gradle, so nothing
is downloaded for it. By hand, with BUILD a copy of a self-test copy's `.agent/.build`:

```bash
python3 tests/e2e/gradle.py BUILD WORKDIR [--show] [--only NAME]
```

## Conformance cases that run tests

The conformance cases whose `runTests` is `true` hold a small Maven, Gradle or Vitest project,
and run separately from `run.py`. The real layer replays them after `maven.py`, `gradle.py`
and `vitest.py`, with the same Maven (`mvn` on the PATH, or the pinned container with the layer's
Maven repository), the same Gradle (`gradle` on the PATH, or the pinned Gradle 9.9.2 container
with the Gradle user home of `gradle.py`) and the same Vitest (`vitest-runtime/`). By hand:

```bash
python3 tests/e2e/conformance.py --runs --node-modules /path/to/node_modules --work DIR
```

`mvn` must be on the PATH for the Maven cases, and `gradle` for the Gradle cases. A case whose
runner is not there is `NOT RUN` (exit code 2), never passed. With Maven or Gradle in a
container, `--work` must be a folder Docker may mount: the tool builds the change in it. The last line is `N/M conformance runs passed`, and
`verify/conformance-runs-count.txt` holds the least number of such cases.

## The live run

The mock answers the way we think Jira and Confluence answer. `live.py` asks the real services. It
makes one story and a few pages in a **test** project and a **test** space, runs the tool against
them, and then reads what the services hold through their own REST API.

```bash
export SDLC_LIVE_SITE=https://yourtest.atlassian.net
export SDLC_LIVE_PROJECT=SKE          # the key of the Jira test project
export SDLC_LIVE_SPACE=SKE            # the key of the Confluence test space
export SDLC_LIVE_PARENT=131387        # the id of a page in that space; the run makes its pages under it
export SDLC_LIVE_ENV=/path/to/local.env   # JIRA_USER and JIRA_TOKEN of the bot account
sh verify/run.sh live                 # or: python3 tests/e2e/live.py
```

| It checks | Why the mock cannot |
| --- | --- |
| `doctor` logs in as the bot and reaches Confluence | The mock takes any login |
| `docs pull` finds a page through the search of Confluence, and reads the story and the page text | The real search lags behind a write (the run waits up to 7 minutes for it), and the real text has the real format |
| A published page lands directly under the configured parent page, with its table and its mind map image | The mock keeps no page tree and no real attachment |
| The comment the tool posts links to the page on the site | The mock has no address of its own to get wrong |
| That comment, and the exact approval line posted by the bot account, are no approval | The mock gives the account ids that the test hands it |
| `tasks create` is refused by the gate, with the line to post, and Jira holds no sub-task | It reads the real ticket afterwards |

With `SDLC_LIVE_ROLES=/path/to/roles.env` (`QELEAD_USER`, `QELEAD_TOKEN`, `TECHLEAD_USER`,
`TECHLEAD_TOKEN`) the run also posts the approvals as those two people and goes on: the wrong
approver, the right one, a page edited after its approval, two real sub-tasks (made with the real
issue type of the project), and `task start` moving the real tickets. The four-eyes rule is not
tested live: the bot saves every page version of the run. Only a person starts it this way: the approvals of the leads are theirs
to give. Without the variable the last line says `gates only`.

What to know before you run it:

- **Use a project and a space that nobody works in.** The run writes there.
- **It runs only when named.** It is not in the default layers and not in CI, which has no accounts.
- **It tidies up as far as the bot may.** Its pages go to the trash of the space (a page the bot
  may not delete is archived, and named). A bot without the permission to delete issues leaves
  its story and sub-tasks behind; the last lines name them, and each has the label
  `sdlc-live-run`, so `labels = sdlc-live-run` finds them all.
- **The secrets stay out of the output.** Tokens are replaced by `***` in what is printed, and a
  redirect is not followed. The copy of `local.env` in the test project is removed at the end,
  also with `--keep`, after a failure, and when the run is stopped by Ctrl-C, `kill` or a closed
  terminal. A stop that Python cannot catch (`kill -9`) leaves it, in the temporary folder,
  readable by you alone.
- **The login goes to `SDLC_LIVE_SITE` only.** The tool lets `JIRA_*` and `CONFLUENCE_*` of the
  shell win over `local.env`, so the run takes those (and `JENKINS_*`, `SONAR_*`) out of the
  tool's environment. A scoped token with `JIRA_BASE_URL` is therefore not supported here.
- **The run stays in its own folder.** It takes `GIT_*` out of the tool's environment too: a
  `GIT_DIR` of the shell would make the run commit into that repository.
- Exit code 2 means nothing was tested: a setting is missing, or the site does not answer or
  refuses the bot.

## When to run it

After any change in `template/.agent/src`. The flow checks the quick self tests during
`setup`. Run `sh verify/run.sh selftest` for the full suite and coverage. CI runs the flow
on every push to main and every pull request
(`.github/workflows/selftest.yml`).

Add a check to `flow.py` when you add a rule that needs the whole flow to prove (a gate, a
Jira or Confluence call over HTTP). A rule that only decides allow / ask / deny belongs in
the test classes in `template/.agent/src/sdlc/selftest/`, and so does the logic of a workflow
step: `WorkflowTests` runs `Approvals`, `Docs` and `Tasks` against an issue tracker and a wiki in memory.

## What it does not prove

Real Maven or Gradle builds in the flow (`maven.py` and `gradle.py` run `sdlc check` against
them), Windows, a live agent session in an IDE, and the real services
(Jira and Confluence: [the live run](#the-live-run) does; Jenkins, SonarQube and GitHub: nothing here does).
[docs/02](../../docs/02-setup.md#step-8-the-hook-test) has the hook test to do once per machine.

## Reviewer plans

The pilot package smoke run compiles and runs `ReviewPlanTest.java` once against
the supplied full kit JAR or class directory. It uses a separate temporary
class directory and treats compiler warnings as errors.

For the real Maven and Jest reviewer fixtures, use JDK 21, the full kit classes
and the pilot JAR extracted from the distribution. Point `JEST_MODULES` at a
local Jest 30.2.0 installation. Maven needs JUnit Jupiter 5.11.4 and Surefire 3.5.2.

```sh
python3 -I tests/e2e/review_plan.py "$CLASSES" "$PILOT_JAR" "$JEST_MODULES" "$SCRATCH/review-logs"
```

The tests create disposable repositories and write bounded command logs in the
supplied directory. The Maven fixture covers a new overload whose changed test
fails to compile on the baseline, then verifies the reviewer assertion against
a known fault and an actual partial fix.

The pilot smoke run also invokes `linked.py` with those full classes and the
portable pilot JAR. It checks advisory helper/caller replays in Java and
CommonJS, including an unrelated intervening edit, and distinguishes a
missing API on the baseline from a broken reversion. It checks the units in
both money tables and runs the generated array tests against copying and
mutating implementations.

The existing pilot end-to-end run also exercises the offline case generator and invokes
`standalone.py` once with the portable pilot JAR it just built. To run only the flat
Java and Node fixtures, use `python3 -I tests/e2e/standalone.py "$PILOT_JAR" "$CLASSES"`.
Those fixtures also combine acceptance and review plans with the opt-in standalone runner.

On POSIX the pilot integration runs `maven_probe.py` once. The fixture checks
one successful discovery per scratch checkout and three actual launcher
invocations per side in sequential and parallel replay. Its fake Maven launcher
is for counting calls. Use real Maven for wall-time measurements.
