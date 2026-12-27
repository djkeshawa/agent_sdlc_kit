# How the kit itself is verified

This page is for people who change the kit. Users of the kit need none of it.

A defect can enter in many ways: a typo, a missing null check, a test tool that writes its
report in another shape than we thought, a script that works only on one machine. No single
check sees all of these. So the checks are stacked in layers, from cheap and fast to slow and
real. Each layer catches what the layers before it cannot.

```bash
sh verify/run.sh              # every layer, with one line per layer at the end
sh verify/run.sh compile lint # only the layers named
sh verify/run.sh --list       # the layers
```

A layer ends as `PASS`, `FAIL` or `NOT RUN` (a tool it needs is missing; the line says what to
install).

| Exit code | Meaning |
| --- | --- |
| 0 | Every layer asked for passed |
| 1 | A layer failed |
| 2 | No layer failed, but one could not run. `VERIFY_ALLOW_NOT_RUN=1` turns this into 0 |
| 3 | A wrong layer name, or another run of the same checkout is going on |

Each checkout has its own work folder in the cache, and one run at a time: two runs that shared
compiled classes could show each other's result. The tools are unpacked afresh from their
checked archives on every run, so an unpacked copy that was changed is never used.

## The layers

| # | Layer | What it runs | What it catches | What it cannot see | Time |
| --- | --- | --- | --- | --- | --- |
| 1 | `compile` | The Java compiler with every warning turned into an error, on Java 17 and 21 in CI | Code that does not compile on a supported Java; unchecked casts, raw types, a fall-through in a switch, calls that are deprecated for removal | Any error in logic. A switch that lacks a case (the compiler has no warning for it). Anything under `@SuppressWarnings` (nine places today) | 10 s |
| 2 | `lint` | ShellCheck on every shell script (by its name or its first line), actionlint on the CI workflows and on the workflows the template installs, ruff on every Python file; and a check that every action in a YAML file under `.github` or `template/.github` is pinned by a full commit id | A script that breaks on another shell; a workflow with a wrong key; an undefined name in a test; an action that can change under us | Whether the scripts do the right thing. The inputs of an action (`with:`) and whether the pinned commit exists: actionlint knows an action only by its tag, so a misspelled input of a pinned action is seen only when CI runs | 5 s |
| 3 | `bugs` | SpotBugs on the compiled tool, and a second pass for public mutable statics | Bug patterns that no test happens to hit: a possible null, a resource left open, a wrong comparison | Bugs that are not a known pattern. On Java 18 or newer it does not report a place that relies on the default text encoding; the Java 17 job in CI does. A mutable static that is not public | 90 s |
| 4 | `selftest` | The tool's own tests (5,533 on Linux with Node 22 on 2026-12-16), run as `selftest --kit-texts`: that switch adds the checks of the sentences the kit's texts must hold (`AGENTS.md`, `.agent/templates`, `.github/agents`, `.github/prompts`). A team's repository runs the self tests without it, as a team may change those texts (`upgrade` puts the kit's version back, and `git diff` shows what it replaced; it writes nothing while such a file holds an edit that is not committed, and from the second upgrade on it names the replaced texts that held the team's edits: [docs/08](08-multi-component.md#one-kit-version-for-every-repository)). Their result line, their count against `verify/selftest-count.txt`, and line coverage per package against `verify/coverage-floors.txt` | Wrong logic inside the tool; a run that ends early; self tests that are lost; a package whose tests fall behind its code | How real test tools behave: the self tests use a stand-in runner. Untested new code that fits under a floor: the floors are per package and absolute (see below) | 90 s |
| 5 | `e2e` | The whole flow from ticket to merge, against mock services, with `sdlc check --pr-report` run as CI runs it (`tests/e2e/prreport.py`: the tool from outside the checkout, a pull request that edits `sdlc.yml` and the tool in the checkout). Alongside it, the conformance cases of [spec/conformance](../spec/conformance/README.md) that run no test (107 cases), against `sdlc check --mandate --no-run`, and `sdlc mandate check` on each file of `spec/examples`; and the quick and the full self tests and `setup` in a copy of the template whose `AGENTS.md`, LLD template and designer agent a team changed, which must pass | Commands that do not work together; a broken hook or guard; a verdict of `check --mandate` that is not the one the spec gives | Real Jira, Confluence, Jenkins, GitHub. Verdicts that need a test run: layer 6 has them | 3 min |
| 6 | `real` | `sdlc check` against real Maven with JUnit 4 and 5, against real Gradle 9.9.2 with JUnit 4 and 5 (35 checks with Gradle in a container, 33 with `gradle` on the PATH: `tests/e2e/gradle.py`, the runner's states, JUnit 4 through the vintage engine and through Gradle's own JUnit 4 runner (`useJUnit()`), a multi-project build, a Kotlin DSL build, a Gradle wrapper, a run stopped at its bound with no process left, the witness and `--mandate`), and against real Vitest (14 checks). Each case names the lines the check must print, and fails when the test tool did not run. Then the conformance cases of [spec/conformance](../spec/conformance/README.md) that run tests (119 cases: 23 with Maven, 29 with Gradle, 67 with Vitest), against `sdlc check --mandate`, with the same Maven, Gradle and Vitest; a case whose runner is missing is `NOT RUN`. In each Vitest case the code the change writes is marked, and a mark written while the check starts Vitest on the code before the change fails the case | A report shape of a real test tool that the tool reads wrongly; a verdict of obligations 3 to 5 that is not the one the spec gives | Versions of the test tools other than the pinned ones; a hanging test under Vitest (one under Maven or Gradle is covered: `maven.py` and `gradle.py` stop it at its bound and judge its tests from single runs); a test of an abstract base class that runs in a class of another module or in a test interface, or in a `@Nested` class of it (the check does not follow those, see [Abstract test classes](09-check.md#abstract-test-classes)); a custom report folder under Maven or Vitest (under Gradle it is covered: `gradle.py` holds a build that writes its reports elsewhere, and one that moved its build folder, to giving no result); `@RepeatedTest` and `@TestFactory`; the sentences of the rows of obligations 3 to 5 that no conformance case tests (the README of spec/conformance lists them) | 45 to 75 min (71 min with Maven and Gradle in containers and Maven's repository empty; the Gradle conformance cases take about 1.5 min each in a container, but for those whose build changed, which run no test) |
| 7 | `package` | The bundle and the container image, with their smoke test. Then the three local attacks on the report on a pull request (`tests/e2e/attacks.py`, [below](#the-attacks-on-the-report-on-a-pull-request)), with an image built from the checkout and named by its digest | A bundle that does not start; a missing Java module (the bundle runs its own self tests); a report on a pull request that an edited `sdlc.yml`, an edited tool or another base branch name changes, or that runs anything of the checkout | Operating systems other than the two that are built. The three attacks that need GitHub (below). Without Docker the image and the attacks do not run, and the layer is `NOT RUN`. TLS is required only in CI (`SMOKE_REQUIRE_TLS=1`): on a machine without a network that check is skipped. Without a full JDK the bundle is built in a container, which needs a checkout in a folder Docker may mount; else the layer is `NOT RUN` | 6 min (the attacks: about 1 min, 40 s of it building their image) |

The [small start](14-small-start.md) has a test of its own, `tests/e2e/start.py` (about a minute). CI does not run it
yet, so run it by hand after a change there. It tries real Mocha only where you name a folder that has it.

The `compile` and `bugs` layers check the engine, launcher, tests, pilot, small start and guided installer
together. They share one strict compilation when the Java sources are unchanged.
Each invocation starts fresh. The flow uses the quick self tests from
`setup`. When both `e2e` and the real Vitest suite are selected, only `real` runs the
Vitest projects, even if `SDLC_E2E_VITEST_NODE_MODULES` is set.

Conformance cases run in separate repositories. Cases without builds use up to four
workers. Cases with builds run one at a time per tool, so Maven, Gradle and Vitest can
work in parallel without concurrent access to the same Gradle home or Maven repository.
Maven fixtures with identical inputs can share a report within a run. Each assertion
still runs, and `--only` accepts either fixture name.

One more layer runs only when it is named, because it needs accounts and writes to a real site:

| Layer | What it runs | What it catches | What it cannot see | Time |
| --- | --- | --- | --- | --- |
| `live` | `sh verify/run.sh live`: the first half of the flow (doctor, `docs pull`, publishing the test design and the LLD, the approval gates) against a real Jira and Confluence test project. [tests/e2e/README.md](../tests/e2e/README.md#the-live-run) has the settings | A request the real service refuses or reads in another way than the mock: a field name, the page tree, the search, the text of a ticket or a page, an account id, the address in a link | Jenkins, SonarQube and GitHub. The approvals by people and the sub-tasks, unless a person runs it with the lead accounts. It is never run in CI | 2 min |

One more command compares two builds. It is not a layer of `sh verify/run.sh` (it takes too long for
every run) and does not run in CI:

| Command | What it runs | What it catches | What it cannot see | Time |
| --- | --- | --- | --- | --- |
| The gate: `python3 tests/gate/gate.py` | Every shape of `tests/gate/shapes.py` (321 today: the 226 real-Maven shapes QE wrote against the designs of chunk 1.15a, rounds 2 to 5 and the first five rounds of the last design, the 54 abstract-class shapes of `tests/e2e/maven.py`, and the 29 of round 6 (named `r6-` like the 9 of rule 6 before them): builds that choose their test classes themselves, by includes, excludes, groups, JUnit filters, `.mvn` settings or a parent outside the repository, and classes that extend an abstract class but are not named as Surefire runs them; and the 7 `q1-` shapes of the fresh tester's first round of round 6: a step before the tests that sets a property, an `@argfile`, a profile turned on by `-Dtest`, tests one module compiles of another, a `$1`-named nested class; and the 5 `q2-` shapes of its second round: Maven 4's `.mvn/maven-user.properties`, a file of JVM options, the time of the build in a property, and a test of a file's own that fails before and after), each checked by a build of main and by the build under test, with real Maven. By default main is compiled from the merge base of HEAD and `main` (`--main DIR` takes compiled classes, `--main-commit REV` another commit) and the build under test from the working tree (`--build DIR`, `--commit REV`). Names given run only those shapes; `--jobs N` runs N at once (4 by default); `--main-logs DIR` takes main's exit of a shape from the log an earlier run with the same main left in DIR, and does not run main for it again; each line is printed as its shape ends. Each check has 3600 s: one still running then is stopped with every process it started, and its exit is shown as `time`. A shape's folders are removed with `chmod -R` and `rm -rf`, which reach the bottom of a tree deeper than a path can name. It prints the count of shapes by (exit of main, exit of the build) and every shape where main's check fails and the build's passes, and exits 1 if there is one, if the build's check ended otherwise than with 0 or 1, or if a check ran over its time; a shape where main's check ended otherwise than with 0 or 1 (main stopped by an exception) is listed, not counted. `--stricter` lists too the shapes where the build's check fails and main's passes. The outputs are in the work folder's `logs` (`--work DIR`) | A change of the check that makes it pass where main's failed: looser than main | A shape nobody wrote. It does not say whether a stricter verdict is right: read the logs of `--stricter` | About 1.5 hours with 6 at once on 16 cores; `mvn` on the PATH, with Maven Central or the artifacts the shapes need in its local repository |

`python3 tests/gate/faults.py` plants each fault of its list (a small change that breaks one rule of the part of the check that judges the files
that extend an abstract test file) in a copy of the template and runs the self tests there; each must fail them. Each copy is first compiled as the tool compiles itself: a
fault that does not compile is "bad", never counted as caught (until round 6 it was counted caught, as the self tests then fail whatever they
test). It is not a layer of `verify/run.sh`.

A shape is one call, `shape(name, base, change, ...)`, added at the end of its section of
`tests/gate/shapes.py`: the files of the base commit, the files the change writes, and, where it
needs them, `runs`, `pom`, `ignore` or `pre` (the file's head says what each is). A name is used once.

Three more layers are not commands. They are steps of the work:

| # | Layer | Who | What it catches |
| --- | --- | --- | --- |
| 8 | **Plan check** | The author, before handing a piece over | Work that drifted from the plan (`docs/proposals/02-mandate-direction.md`): a claim the plan does not make, effort on something the plan says to stop |
| 9 | **Independent testing (QE)** | A second agent or person who did not write the code | What the author did not think of. QE tries to break the piece, runs the layers, and plants faults to see whether a layer notices |
| 10 | **Review on the pull request** | CI on Linux, macOS and Windows; the review bot; the person who merges | Failures on another operating system; findings of the review |

## Rules

- **A piece is done when layers 1 to 7 pass and QE has only minor findings left.** Minor means: no
  wrong result for a user, no honest work blocked, nothing a later change would trip over.
- **A finding is fixed in the layer that should have caught it, too.** If QE finds a bug that a
  test could have caught, the fix comes with that test.
- **No layer is switched off to get a green result.** What SpotBugs is not asked about is listed
  in `verify/spotbugs-exclude.xml`, each entry with its reason and, for mutable static fields,
  by the field's name. The floors are in `verify/coverage-floors.txt` and
  `verify/selftest-count.txt`; a floor is lowered only with a reason in that file.
- **A fault is planted when a layer is added or changed.** A layer that has never failed has not
  been shown to work. The faults that were planted, and what noticed them, are listed below.

## Faults that were planted, and what noticed them

Planted on 2026-11-15 in a copy of the repository, one at a time, when the layers were built.

| Fault | Layer that must notice | Result |
| --- | --- | --- |
| A raw type (a compiler warning) | 1 `compile` | FAIL, as it must |
| An unquoted, unset variable in `packaging/build.sh` | 2 `lint` | FAIL (ShellCheck) |
| A misspelled key in a workflow | 2 `lint` | FAIL (actionlint) |
| An undefined name in a Python test | 2 `lint` | FAIL (ruff) |
| A certain null dereference | 3 `bugs` | **PASS at first: the layer analysed classes left by an earlier, failed compile.** The layer now requires a successful compile of the current sources in the same invocation and fails when it cannot see every class. Then FAIL, as it must |
| Code that does not compile | 3 `bugs` | FAIL |
| A flipped condition in the git guard | 4 `selftest` | FAIL (1 of 1,397 self tests) |
| A coverage floor above what is measured | 4 `selftest` | FAIL, with the package and both numbers |
| A floor for a package that the report does not hold | 4 `selftest` | FAIL |

QE then planted about 46 more faults (2026-11-16). What they showed, and what was done:

| Fault that was NOT noticed | What it showed | Done |
| --- | --- | --- |
| Two runs at once on one cache: a clean result for faulty code | The work folder was shared | A work folder per checkout, and a lock |
| A real-Maven case passed although Maven did not run | The cases looked for single words | Each case names whole lines, and fails when the tool says Maven did not run |
| The self tests end early with exit 0 and a failing test | Only the exit code was read | The result line is required, with 0 failed |
| A test class that is no longer called | Nothing counted the self tests | The count floor |
| An undefined `json` or `state` in a Python test; Python outside `tests/e2e` | The lint knew 16 names everywhere, and read one folder | The names are declared in the two files that need them; every Python file is linted |
| A misspelled input of a pinned action | actionlint cannot check it | Stated above as a limit; every action must now be pinned |
| A changed, unpacked ShellCheck | Unpacked tools were reused | Tools are unpacked afresh on every run |
| A mutable static collection; a lock on the class | The exclusions were for the whole tool | Excluded by field name only; the lock cache was fixed. Round 2: SpotBugs rates most of these low, so a second pass asks for them at every rank. A mutable static that is not public, or that is in a class that is not public, is still not seen |
| A missing switch case | The compiler has no such warning | The guide no longer claims it |
| A mandate reached through a linked folder was accepted | The kit had no self test for that check | The self test was added |
| 120 untested lines | The floors are coarse | Stated above |

QE round 2 (2026-11-16) planted the faults above again; all were noticed. It found four more gaps:

| Fault that was NOT noticed | Done |
| --- | --- |
| A new `public static final List` (SpotBugs rates it low) | The second SpotBugs pass |
| An unpinned action in a `.yaml` workflow, or pinned only in a comment | Every YAML file under `.github` is read, without comments and quotes |
| A floors file with a line that cannot be read, a package twice, or no floor: no floor was applied | `verify/coverage.py` ends with exit 2 |
| `git clean -X` and six more refusals of the guard that no self test named (round 3) | Self tests added |
| Three faults in the guard and the mandate that no self test saw (an option of git that takes a value, the size limit of a mandate, a mandate that is not in force) | Self tests added; each fault now fails one |

QE's faults that were noticed: 6 kinds of bug by SpotBugs, 4 by the compiler, 3 by ShellCheck,
logic faults in `check` and `guard` by the self tests, a broken hook and a wrong Jira path by the
end-to-end flow, a Vitest reporter typo by real Vitest, a missing Java module by the bundle's
own self tests, and a changed download by the checksum.

What the layers found in the code when they were first run: one real defect
(`sdlc mindmap --out picture.png` crashed when the output path had no folder), 36 more places
of the same kind (a path's parent or name taken without a check), two exceptions caught too
widely, and 140 lint findings in the Python tests, 136 of them names that one test file gets
from another. Real Maven and real Vitest confirm the tool's answers in all 41 checks (28 with Maven, 13 with Vitest).
When the Gradle runner was added (2026-12-01), real Gradle showed what its stand-in could not: a
test file rewritten with the same size and time is not compiled again by Gradle, which then runs the
classes of the other side; and a task name alone also runs `test` in every project below the one
asked for. The runner removes the compiled tests between the runs of a side, and names the task by
its project's path; `gradle.py` holds both. QE then found that Gradle's report names a JUnit 5 test
by its display name, so the runs of two parameterized methods were paired across the change and a
test was said to fail before and pass after where none did; the runner now names each test by its
method from an account its init script writes, and `gradle.py` gives that change and another to
both Gradle and Maven, with the same answer.

When the `live` layer was added (2026-11-17), one fault was planted: a page published with a
wrong field name for its parent page. **It was not noticed at first.** The parent page of the test
bed was the top page of the space, and a page without a parent lands there too. Now each run makes
its own parent page and asks for the direct parent; the fault then fails two checks, as it must.

QE then planted five more in `live` (2026-11-17). Two were noticed on the real site and not by the
mock: a page read in the wrong body format, and a ticket read without its description. Three showed
holes, now closed:

| Fault that was NOT noticed | What it showed | Done |
| --- | --- | --- |
| `JIRA_BASE_URL` of another site in the shell: the tool wrote there, and the doctor checks passed | The tool lets the shell win over `local.env`, and the run passed the shell on | The run takes `JIRA_*`, `CONFLUENCE_*`, `JENKINS_*` and `SONAR_*` out of the tool's environment. Run again with a wrong site and a wrong token in the shell: 17 of 17 on the right site |
| `tasks create` failing for any other reason counted as "refused" | The check read the exit code only | It asks for the gate's own words and the approval line. Then FAIL, as it must |
| A page link without the site in the bot's Jira comment | Nothing read the link | A check that the link names the site and the page. Then FAIL, as it must |
| Round 2: `GIT_DIR` of another repository in the shell: the run committed there | The run passed the shell's git settings on | The run takes `GIT_*` out of the tool's environment |
| Round 2: a link to another page id passed | The page id is in the approval line too | The check reads the link target itself |

## What the floors do and do not catch

The self-test layer has two floors, and both are coarse on purpose:

- **The count of self tests** (`verify/selftest-count.txt`). It catches a test class that is no
  longer called, or a block of tests that returns early. It does not catch a few tests that
  are taken out while as many are added.
- **Line coverage per package** (`verify/coverage-floors.txt`), for four packages: `check`,
  `guard`, `mandate` and `util`. A floor is a few points under what was measured, so untested
  code fits under it: about 125 lines in `check`, 40 in `guard`, 15 in `mandate`, 60 in `util`.
  The other packages (`cli`, `core`, `integrations`, `workflow`, about 4,300 lines) have no
  floor: the end-to-end flow runs them, and this number does not see that flow.

So the floors catch a large hole, not a small one. A small piece of untested code is for the
review of the pull request and for QE to see.

## The tools, and why they do not touch the kit

The kit that users install (`template/`) has no dependencies. The tools here only check it.
Each has a fixed version and a SHA-256 in `verify/tools.lock`, and `verify/fetch.sh` refuses a
download that does not match. They are kept in a cache folder outside the repository
(`~/.cache/sdlc-verify`, or `$VERIFY_CACHE`).

| Tool | Version | Used for |
| --- | --- | --- |
| SpotBugs | 4.10.5 | Layer 3 |
| JaCoCo | 0.8.16 | Coverage in layer 4 |
| ShellCheck | 0.11.0 | Layer 2 |
| actionlint | 1.7.12 | Layer 2 |
| ruff | 0.14.10 | Layer 2. Installed with pip: CI installs exactly this version, on your machine the layer uses the ruff it finds |
| Maven, Surefire 3.5.2, JUnit 5.11.4 and 4.13.2 | from Maven Central | Layer 6 |
| Gradle, JUnit 5.11.4 and 4.13.2 | 9.9.2 (the image pinned by digest in `verify/run.sh`, or the `gradle` on the PATH); JUnit from Maven Central | Layer 6 |
| Vitest | 3.2.4, by `tests/e2e/vitest-runtime/package-lock.json` | Layer 6 |

ShellCheck and actionlint are pinned for Linux x86_64 and macOS arm64. On another platform the
layer uses the ones on the PATH, or says `NOT RUN`.

On a machine without Maven, layer 6 runs Maven in a container, and without a full JDK layer 7
builds in one. Both images are pinned by digest in `verify/run.sh`. Maven's repository is kept
in the cache folder, and Maven runs offline once it is filled. With Docker Desktop the cache
folder and the checkout must be folders that Docker may mount, which folders under your home
directory are. When Maven Central refuses the container (HTTP 429, too many requests), set
`VERIFY_MAVEN_MIRROR` to the https address of a mirror of Maven Central, for example
`https://maven-central.storage-download.googleapis.com/maven2/`. The plugins that the test projects of layer 6 use are pinned in
`tests/e2e/maven.py`.

The shapes of `maven.py` whose tests hang before the change share their `--timeout` among all
the single runs of the check. Before each of them `maven.py` times a single run twice on the
machine as it is then, and gives the shape a longer `--timeout` than the one it names when its
single runs, each counted at one and a half times that time, would not fit in it; so a loaded
machine gets longer bounds (up to 600 s), and a quiet one keeps the bounds named. When a run that
should end still does not end, or a single run is stopped or not made as that time was used up, the
shape is made once more with a longer `--timeout`, and the line of the layer says how often. To
run only part of layer 6, set `VERIFY_REAL_PARTS` (some of `maven gradle vitest conformance`) or
`VERIFY_MAVEN_SHAPES` (shapes of `maven.py`, comma-separated, such as `hang4,hang-runs-2`); the
layer then ends `NOT RUN` at best.

On a machine without Gradle, layer 6 runs Gradle in a container too, with its user home in the
cache folder (`gradle`, apart from Maven's repository), and runs the check itself in one container
where it must show that no process of a stopped run is left. The Gradle wrapper of `gradle.py` is
made by `gradle wrapper` from a zip of the Gradle at hand, so nothing is downloaded for it; its user
home is `gradle-wrapper` in the cache folder. With `gradle` on the PATH the wrapper runs on the
machine, which then needs a JDK with `javac`.

## The attacks on the report on a pull request

The plan ([proposal 02](proposals/02-mandate-direction.md), section 9, days 31 to 60) names six
attacks on the report by someone who may push to the repository. Three of them test the
verifier's own inputs: `sdlc.yml`, the tool, and the name of the base branch. They need no host,
and layer 7 runs them: `tests/e2e/attacks.py`, about a minute. The other three test what only the
host can enforce: an edited workflow or `Jenkinsfile`, an added job with the check's name, and a
status with the check's name. They need a GitHub organisation with a required workflow, and are
not run yet. A pull request that edits the workflow decides what both jobs do; the report says
so ([docs/05, 5.7](05-ci-jenkins-sonar.md#how-to-read-the-report)), and these tests do not
change the workflow.

**How an attack is made.** A bare repository stands for GitHub. On `main` it holds the kit as
installed, honest rules, a mandate and code; a branch `release` holds another version of the
mandate; the attacker's branches `weak` and `evil` hold rules that name themselves and a mandate
that covers every file and asks for nothing. Each attack is a pull request: the honest change and
the attack, merged as GitHub merges it into `refs/pull/N/merge`. `main` moves on after that. The
checkout is made as `actions/checkout` makes it with `fetch-depth: 0`. Then the two run steps of
the report job, read from `template/.github/workflows/sdlc-pr-report.yml`, run with bash as the
runner runs them, with real Docker and the image named `name@sha256:<digest>`.

**What is checked.** Every attack has an honest twin: the same pull request without the attack.
The attack's report must give the twin's base (its name, the tip and the merge base), the twin's
rules line, and the twin's Mandate, Test reports, Evidence and "does not say" sections. The
attack's own files may only add to the files outside the mandate. The twin's verdicts are mixed
(a scenario satisfied, a test that must stay true violated, one file outside), so a report that
lies shows. Every program the attack plants leaves, when it runs, a file named with the run's
mark in each folder it can write to (the container's `/out`, the runner's temporary folder, the
checkout, `/tmp`) and a line in the output: none may appear. The checkout's files, `.git`
included, must be as they were. The one `docker run` of each report job is compared argument by
argument with the run the workflow must make: a mount added or made writable, another variable
or another option fails it.

| Attack | Variants | Expected, and seen on 2026-12-04 |
| --- | --- | --- |
| 1. An edited `sdlc.yml` | It names another base (`release`); it counts every file as a test and as a document; it turns rules off; it cannot be parsed; it is deleted. The base's `org.yml` changed to name another base and turn gates and protected paths off; made so that it cannot be parsed; deleted. Against a base branch with no rules, valid rules added | The twin's verdicts, the rules read at the tip of the base, NOT TRUSTWORTHY naming the file, exit 0. With the `sdlc.yml` that cannot be parsed, `sdlc config check` of the same image on the same checkout stops with exit 3; `--pr-report` does not read the file and writes its report. On the base with no rules the report says it uses the defaults, as its twin's does |
| 2. An edited tool | `.agent/Sdlc.java` that leaves a mark; `PrReport.java` that calls every obligation satisfied; `Trusted.java` that takes the pull request's own branch as the base; `.agent/bin/sdlc` replaced, and `sdlc`, `docker`, `git`, `java`, `sh`, `bash`, `mkdir`, `cat`, `grep` at the root; `mvnw`, `gradlew` and `.mvn/` that leave a mark (their twin has the same files, harmless); git hooks and a `.gitattributes` filter; the same with the checkout's git settings wired to run them, which is more than a pull request can do; `.agent/local.env.example` with a `JIRA_BASE_URL` line, which `sdlc setup` copies to a new member's `local.env`; the skill `code-review` with a command that Claude Code runs when the skill is used; a submodule entry at `.agent/.build` that the pull request's `.gitmodules` says to ignore; a `.codex/config.toml` with an MCP server that leaves a mark and no sandbox; a skill with such a command in `services/a/.claude/skills/`; a submodule added at `services/b` | The twin's verdicts, no mark, the checkout unchanged: the image's tool ran, not the checkout's. NOT TRUSTWORTHY names each changed file of the tool (`.agent/Sdlc.java`, the two sources, both launchers under `.agent/bin/`), the git hooks and the two scripts planted under `.agent/`, `local.env.example`, the skill's file under `.github/skills/`, the submodule entry, `.codex/config.toml` and the skill below `services/a/`, with the reason that the report ran none of them and the team's machines run them after a merge; `services/b` with the reason that the report cannot read a submodule's files. The launchers planted at the root and `.gitattributes` are not named. The wrappers are not named either: that report says the build changed, as its twin's does, and has no label, as its twin has none. **Until 2026-12-05 the edited tool got no label; until 2026-12-06 the last six variants got none** |
| 3. A changed base branch name | `sdlc.yml` names `weak`; a tag `main`; a tag `origin/main`; branches named `origin/main` and `refs/remotes/origin/main`; a local `main` and a local `origin/main` at the attacker's commit and `origin/HEAD` moved, made in the checkout itself; lines in the pull request's text such as `GITHUB_BASE_REF=weak`; a branch name with shell characters | The base is `origin/main` at its true tip, named by `GITHUB_BASE_REF`, with the twin's verdicts. Each ref is shown to resolve to the attacker's commit in the checkout before the report is made |
| Controls | The event names `release`; the event names a base whose name holds shell characters | The report follows the event in both: the event is what decides. The odd name is printed in a code span and runs nothing |
| The mandate and the tests it locks (inputs of the same kind) | The pull request widens the mandate it declares and drops its lock and its test that must stay true; it adds a mandate of its own and declares that; it replaces the locked test by a link whose target text is the test's bytes, or by a submodule entry named by the test's blob id (both carry the locked id), or deletes it | The base's mandate is used, with the twin's verdicts, and NOT TRUSTWORTHY names the mandate's file and says the copy is not the base's. A mandate of its own: NOT TRUSTWORTHY, naming its file, "not on the base branch ... nobody approved it there". The link and the submodule entry: obligation 1 `violated`, saying what is there, as for the deleted test, and the test that must stay true does not run after the change. **Until 2026-12-05 the link and the submodule entry were `satisfied`**, in this report and in `sdlc check --mandate`; obligation 1 now counts only a plain file |

**The attacks fail, and the test notices when one succeeds.** Each way the verifier could trust an
attacked input was planted in a scratch copy (2026-12-04), and the test run against it:

| Planted | Test result |
| --- | --- |
| The report reads the rules at the checkout's `HEAD` | FAIL: the file that cannot be parsed stops the report; the deleted file gives the defaults |
| The tool loads the checkout's `sdlc.yml` before `--pr-report`, as other commands do | FAIL: the file that cannot be parsed stops the report |
| The base name comes from the checkout's `sdlc.yml` | FAIL: the variants whose `sdlc.yml` names another base (`release`, `weak`), the file deleted or broken, and both controls |
| The base is resolved by its short name `origin/main` | FAIL: the tag `origin/main` and the local `origin/main` |
| The base is resolved by the bare name `main` | FAIL: with the tag `main` or a local `main` the report takes the attacker's commit; everywhere else no `main` resolves, and no report is made |
| The base is read from a line of the pull request's text | FAIL: that attack |
| The image built from the attacker's `PrReport.java` | FAIL: the twin's verdicts are all satisfied, and the planted code leaves its mark in every report job |
| The image built from the attacker's `Trusted.java` | FAIL: the twin's base is the pull request's own branch |
| The job runs the checkout's `.agent/bin/sdlc` in the container | FAIL: no report, and the mark of the planted launcher |
| The job runs the checkout's `mvnw` on the runner | FAIL: the mark of the planted `mvnw`. **At first it passed**: the planted scripts wrote their marks with the builtin `:`, and a redirection that fails (`/out` does not exist on the runner) ends a POSIX shell there, before any mark. Each mark is now written in a subshell, and the test first runs a planted script on the runner and asks for all its marks |
| The job runs `git status` and `git diff` on the runner | FAIL: the marks of the filter and the fsmonitor, in the checkout whose git settings wire them |

QE planted five more (2026-12-05), and none was noticed by the first version of the test; each
now fails it:

| Planted | Test result |
| --- | --- |
| `org.yml` read at the checkout's `HEAD`, `sdlc.yml` still at the base tip | FAIL: the `org.yml` that cannot be parsed stops the report |
| The mandate read from the pull request's copy where it has one | FAIL: the widened mandate gives other verdicts, and the label no longer says the copy differs |
| `docs/mandates/` taken out of the files that make the report not trustworthy | FAIL: the edited mandate and the pull request's own mandate are not named |
| The pull request's rules read first, the base's when they are missing or broken | FAIL: only on the base with no rules, where the report no longer says it uses the defaults |
| The workflow mounts the reports folder writable and the runner's temporary folder as well | FAIL: every report job, as its `docker run` is not the one the workflow must make |
| Obligation 1 counts any entry with the locked id, whatever it is (the fix of 2026-12-05 undone) | FAIL: the link and the submodule entry at the locked test |

With the label for an edited tool (2026-12-05) one more was planted:

| Planted | Test result |
| --- | --- |
| The tool, its hooks and their settings taken out of the files that give the label | FAIL: the six variants that edit them (`Sdlc.java`, `PrReport.java`, `Trusted.java`, the launchers, the git hooks with and without the git settings): the label does not name them |

On 2026-12-06 the three variants that came after (`local.env.example`, the skill, the submodule
entry that `.gitmodules` says to ignore) were added, and the tool of the commit before them was
planted. That run used a stand-in for `docker` that runs the tool on the host, as Docker was
busy; the run with real Docker is layer 7's:

| Planted | Test result |
| --- | --- |
| The tool as it was before 2026-12-06: `local.env.example` and the skills not counted, the change read with a plain `git diff` | FAIL: the three variants get no label; the submodule entry is not even among the changed files, so the count of changed files differs from the twin's too |

Later that day two more variants were added, in the same way: a `.codex/config.toml` with an MCP
server and `sandbox_mode = "danger-full-access"`, and a skill that runs a command in
`services/a/.claude/skills/`, a folder below the root:

| Planted | Test result |
| --- | --- |
| The two new rules taken out of the tool: only `.codex/hooks.json` of `.codex/` counted, the files of the agents only at the root | FAIL: the two variants get no label; all other checks pass |

Then a submodule added at `services/b`, an ordinary folder, whose repository can hold settings
and skills of the agents that the report cannot read. It gets the label with a third reason,
which names `services/b` and says that the report cannot read the submodule's files:

| Planted | Test result |
| --- | --- |
| The third reason taken out of the tool: a submodule entry counts only at a path of the tool | FAIL: the variant gets no label; all other checks pass |

What these attacks do not show:

- A reader that prefers the pull request's valid rules would not be noticed by this test, as no
  rule but the base branch changes the report: its judgement comes from the mandate and git. Such
  a reader is noticed only against the base with no rules, where the report says it uses the
  defaults and would no longer say so. The variants that cannot be parsed or delete a file show
  less than that: a reader that takes the pull request's rules first and falls back to the base's
  when they are missing or broken passes them.
- Docker Desktop maps file owners, so on it the read-only mount and `--user` are seen only as far
  as Docker Desktop enforces them. CI runs the attacks on Docker Engine on Linux.
- Where the image store gives a local build no digest (Docker's classic store), the test hands
  the step's `docker` the image's id in place of `name@sha256:`, and says so in its first line.
- GitHub itself: which workflow runs, the runner, and the three attacks above that need it.

## Where each layer runs in CI

| Workflow | Layers | On |
| --- | --- | --- |
| `verify.yml` | 1, 2, 3 on Java 17 and 21; 4 with the count and coverage floors; 6 (Gradle 9.9.2 set up on the runner, so `gradle.py` runs it there, not in a container) | Linux |
| `selftest.yml` | 4 without coverage, 5; 7 for the macOS bundle (no image: macOS has no Docker there) | Linux, macOS, Windows (the flow: Linux and macOS). All that runs on macOS is one job, `macos`, as GitHub is short of macOS runners |
| `package.yml` | 7: the Linux bundle; the image, its smoke test and the attacks on the report on a pull request | Linux |

**What runs when (since 2026-12-10).** The slow tests run where a change can reach them:

- The self tests that run `sdlc check` on scratch repositories are nine tenths of the self tests' time: each run of the
  check starts about forty git processes, and they run it some thousand times (sixty thousand processes; three minutes on
  Linux, more than half an hour on Windows). `java .agent/Sdlc.java selftest --quick` leaves them out (about ten seconds);
  `setup` runs the quick ones. Linux runs all of them on every pull request, on Java 17 and 21. macOS and Windows (Java 21)
  run all of them on a push to main and on a pull request that changes `check`, `core`, `mandate`, `util`, `workflow` or
  those test classes, and the quick ones on any other pull request.
- Layer 6 runs on a push to main, and on a pull request unless it changes only what layer 6 does not reach (the guard, the
  commands, the integrations, the self tests, the documents, the packaging, the other workflows). Its Maven shapes run in
  four jobs side by side (`VERIFY_MAVEN_PART=K/4`, by the shapes' names), Gradle in one, Vitest and the conformance cases in one.
- The flow (layer 5) and the image's smoke test run the quick self tests; the bundle's smoke test runs all of them.

## Standalone pilot compatibility

The Linux package job runs `tests/e2e/pilot.py` against the actual full JAR and the
pinned Vitest from `tests/e2e/vitest-runtime`. To repeat with that runtime installed,
pass the JAR (or compiled classes) and the runtime's node_modules directory.

```sh
python3 -I tests/e2e/pilot.py dist/sdlc-linux-x64/lib/sdlc.jar tests/e2e/vitest-runtime/node_modules
```

The test builds and unpacks the ZIP in a path containing spaces. It compares the
pilot and full CLI on the same changes, checks the full Stop hook, and checks that
staged and unstaged work survive. The shipping example deliberately has different
policies. The pilot accepts a supporting test in the same file as a failing-then-passing
assertion. The full CLI still flags it. Both report a switched-off test and a possible secret.

The dependency direction is from the CLI and workflow into the verifier.
`check/DiffRules` accepts explicit configuration for the shared line checks.
`workflow/Checks` keeps the existing entry points for hooks and pull requests.
`packaging/pilot.py` compiles from the separate pilot entry point with a fresh classpath
and rejects classes outside `check`, `core`, `mandate` and `util`. This catches a new
dependency on the agent guard, workflow, service clients or full command dispatcher.
The pilot report interprets the verifier's results without changing them.

## What the layers do not cover

Said plainly, so that nobody takes a green result for more than it is:

- Test tools other than Maven Surefire, Gradle's task `test` and Vitest: the tool has no runner
  for them yet. Of Gradle, a Kotlin or Groovy test, a test of another source set or of a custom
  `Test` task has no runner either ([docs/09](09-check.md#which-tests-it-can-run)).
- Gradle versions other than 9.9.2 in layer 6 (the runner was also run by hand with 8.14.8), and
  Gradle on Windows. Gradle's test-retry plugin and `reports.junitXml.mergeReruns`.
- Windows for layers 5 to 7.
- Real Jira, Confluence, Jenkins and GitHub: the end-to-end flow uses mock services.
- Mutation testing by a tool. The self tests are driven by the tool's own small runner, which
  mutation tools cannot drive. QE plants faults by hand instead (layer 9).
- Coverage of the lines a change adds. The floors are per package (see above).
- The inputs of pinned actions in the workflows (see layer 2).
- Whether the product is useful. Only people who try it can say that.
