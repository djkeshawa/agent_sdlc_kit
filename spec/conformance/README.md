# Conformance cases for mandate v0

Each folder here is one change to a small repository, with the verdict that a verifier of
[mandate-v0.md](../mandate-v0.md) must give for it. A case needs no account: git and a verifier
are enough, and for a case that runs tests, the build tool its project names. The kit replays
every case on each run of its own check, so the spec and the tool cannot drift apart. Another
verifier can be measured against the same cases.

There are two sets. The cases that run no test (`runTests` is `false`) test the scope,
obligations 1 and 2, and the exit code; they need no network. The cases that run tests
(`runTests` is `true`) each hold a small Maven, Gradle or Vitest project, and test obligations 3,
4 and 5, which come from running the change's tests.

## A case

A folder, named by the case's id: lower-case letters, digits and `-`. It holds these parts and
nothing else:

| Part | Required | What it holds |
| --- | --- | --- |
| `base/` | yes | The files of the repository before the change. The mandate may be among them, at `docs/mandates/<id>.json` |
| `change/` | when nothing is deleted | The files that the change writes, as they are after it. They are copied over `base/`; a file of `base/` that is not in `change/` stays as it was. Each file must differ from the file of `base/` at its path, if there is one |
| `later/` | no | Files that the base branch gets after the change left it, in a commit of its own |
| `uncommitted/` | no | Files written into the working tree after the change is committed, and not committed |
| `case.json` | yes | The mandate's id, the approvals, the files the change deletes, and the verdict |

A case holds plain files only: no link and no `.git`, anywhere (a link the case needs is named in `links`). Copy them byte for byte. The
mandates lock a test by its git blob id, so a changed line ending changes the verdict.
(`.gitattributes` here keeps git from changing them on checkout.)

`case.json`:

| Key | Required | Meaning |
| --- | --- | --- |
| `title` | yes | A few words |
| `shows` | yes | One sentence: what the case shows |
| `spec` | yes | The sentences of `mandate-v0.md` that the case tests, each a whole sentence or a whole table cell, copied word for word |
| `mandate` | yes | The mandate's id. Its file is `docs/mandates/<id>.json`, in `base/`, in `change/`, or in both |
| `approval` | yes | `none`: the mandate is never approved. `as-it-is`: it is approved after the change is made (step 6 below), so it is approved in the form it has. `then-edited`: it is approved as `base/` has it, before the change (step 4); the change then edits it, so `change/` must hold the mandate too |
| `runTests` | yes | `false`: the verifier runs no test. `true`: it runs the tests, with the build tool `runner` names |
| `runner` | when `runTests` is `true`, and only then | `maven`, `gradle` or `vitest`: what the case's project is built with. `base/` holds that project, as small as it can be: for `maven` a `pom.xml` at its root; for `gradle` a `settings.gradle` or `settings.gradle.kts` at its root (so that Gradle does not look above the repository for one) and a `build.gradle` or `build.gradle.kts`, at its root or in the folder of a project; for `vitest` a `package.json` at its root that names `vitest` among its dependencies; and the sources. `base/` or `change/` holds at least one test file (under `src/test/java/` for Maven and Gradle, named `*.test.js` or the like for Vitest) |
| `delete` | no | The paths of `base/` that the change deletes |
| `alsoApproved` | no | The ids of other mandates of `base/` that are approved as `base/` has them, before the base is committed (step 2) |
| `links` | no | Links made in the base, before it is committed (step 2): an object whose keys are the links' paths, none of them a path of `base/` or `change/`, and whose values are the relative paths they lead to |
| `packages` | no, and only when `runner` is `vitest` | Packages of the repository that the install links into `node_modules`, as npm does for workspaces (step 10): an object whose keys are package names (`@repo/test-config`) and whose values are folders of `base/` that hold a `package.json` |
| `nestedPackages` | no, and only when `runner` is `vitest` | Packages of the repository that an install in a folder below the top links into that folder's own `node_modules` (step 10), as an install run in one package of a workspace does: an object whose keys are folders of `base/` (`apps/web`) and whose values are objects as `packages` is one, save that a value may also be an object of files (`{"package.json": "..."}`): an installed copy of the package, written there; git does not track them |
| `installed` | no, and only with `packages` or `nestedPackages` | Files of packages installed from a registry, which the install writes into the case's own `node_modules` (step 10): an object whose keys are paths inside `node_modules` (`bridge/index.ts`) and whose values are the files' text. git does not track them |
| `expect` | yes | The verdict, below |

`expect`:

| Key | Meaning |
| --- | --- |
| `scope` | `INSIDE`, `AMENDED` or `OUTSIDE` |
| `outside` | The files that the verdict lists as outside, exactly as they are named. Empty unless the scope is `OUTSIDE`. The order does not matter |
| `obligations` | One entry for each of the five obligations, `"1"` to `"5"`: `satisfied`, `violated`, `unknown` or `not run`. Obligation 4 may also be `absent`: the verdict has no line for it, as the mandate has no `mustStayTrue`. A line where the case says `absent` fails the case, and so does no line where it gives a result. With `runTests` `false`, obligations 3 to 5 are `not run` (4 may be `absent`); with `true`, none is `not run` |
| `exit` | The whole number `0` or `1`. It must be what the spec's rule gives: `1` for `OUTSIDE` or a `violated` obligation, else `0` |
| `sensitive` | Optional, only with `runTests` `true` and the build unchanged: the number of sensitive tests the line of obligation 5 gives, a whole number, `0` or more. A sensitive test is a test the change adds or edits that fails before it and passes after it ("Reported with its counts."). A case gives it only where each test is one plain test, so that what one test is cannot be in doubt |

The format is strict. A key it does not name, a key given twice, a value of another type (`0.0`
is not `0`, `"0"` is not `0`), a missing part, a file of `change/` that changes nothing, a quote
that is not a whole sentence or a whole table cell of `mandate-v0.md`, an exit code that does
not follow from the verdict, a `runner` that is missing, unknown or given to a case that runs no
test, or a project that `base/` does not hold makes the replay fail. A typo cannot make a case
test nothing.

A sentence of the spec ends with `.`, `!` or `?` followed by a space, or with its paragraph or
table cell. A table cell is the text between two `|` of a table row. Whitespace is read as one
space.

Every case relies on these sentences, so no case needs to cite them; the replay checks that the
spec still has each:

- "The mandate's own file is not counted as part of the change."
- "An obligation is `not run` when the verifier was asked to run no test."
- "Each line is `satisfied`, `violated`, `unknown` or `not run`, and says where the fact comes
  from: *independent* (read from git alone) or *candidate-influenced* (the result of running the
  change's own build)." The replay checks the source of each line against the table of the spec:
  obligations 1 and 2 are independent, 3 to 5 candidate-influenced.
- "Exit code, for a mandate that was judged: 1 when scope is `OUTSIDE` or any obligation is
  `violated`; 0 otherwise."

## Replay a case by hand

Your own git settings can change the result: a global excludes file can hide a file of the case
from git, and `core.autocrlf` can change its bytes. Replay with no global or system git
configuration (`GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1`), as the kit's replay does.

1. Make an empty folder and `git init -b main` in it. Set `git config core.autocrlf false`, and a
   user name and email.
2. Copy `base/` into it. Make each link of `links` (`ln -s TARGET PATH`). Approve each mandate of `alsoApproved`. `git add -A`, `git commit -m base`.
3. `git switch -c change`.
4. If `approval` is `then-edited`: approve the mandate now.
5. Copy `change/` over the files. Delete each path of `delete`.
6. If `approval` is `as-it-is`: approve the mandate now.
7. `git add -A`, `git commit -m change`.
8. If there is `later/`: `git switch main`, copy `later/` over the files, `git add -A`,
   `git commit -m later`, `git switch change`.
9. If there is `uncommitted/`: copy it over the files. Do not commit.
10. If `runner` is `vitest`: install the packages (below).
11. Run the verifier in that working tree, on the branch `change` against `main`. If `runTests`
    is `false`, tell it to run no test; if it is `true`, let it run the tests.
12. Compare its scope, the files it lists as outside, the result and the source of each
    obligation, and its exit code with `expect`.

A case that runs tests needs its build tool:

- `maven`: a JDK 17 or newer and Maven 3 (`mvn` on the PATH). The first run fetches JUnit 5.11.4
  and the plugins that `pom.xml` names from Maven Central. Nothing is installed into Maven's
  repository but what Maven fetches.
- `gradle`: a JDK 17 or newer and Gradle (`gradle` on the PATH); the cases were made and are
  replayed with Gradle 9.9.2. No case has a Gradle wrapper. The first run fetches JUnit 5.11.4
  and the JUnit Platform launcher 1.11.4 from Maven Central into Gradle's user home, the same
  versions `tests/e2e/gradle.py` uses, so the two share the downloads.
- `vitest`: Node.js, and Vitest 3.2.4 in a `node_modules` folder of the repository. Either run
  `npm install --no-package-lock` there (a lock file would be a new build file in the working
  tree, and so part of the change), or make `node_modules` a link to a folder that holds Vitest,
  as the kit does. The case's `.gitignore` ignores `node_modules`: nothing else may be left in
  the working tree. A case with `packages` or `nestedPackages` needs a `node_modules` folder of
  its own: a link to each entry of a folder that holds Vitest, and for each package of `packages`
  a relative link to its folder (`node_modules/@repo/test-config` to `../../packages/test-config`);
  with `nestedPackages`, also a `node_modules` folder in each folder it names, with a relative link
  to each of its packages (`apps/web/node_modules/@repo/tsconfig` to
  `../../../../packages/tsconfig`), or the files of an installed copy where it gives them, and the
  `.gitignore` ignores those too. A case with
  `installed` also gets those files, written into that `node_modules` folder, never through one
  of its links.

The expected verdicts do not depend on the versions the kit uses, with these exceptions:

- The Vitest cases need a Vitest that says which tests passed only when it ran them again (its
  results count retries; Vitest 3 does). With one that does not, the spec makes the verdicts of
  a file `unknown` except its failures: "A run that does not say which tests passed at the first
  try (a version of Vitest that does not count retries) leaves its file judged by its failures
  alone, every other verdict of it `unknown`."
- `maven-scenario-two-fit` relies on JUnit 5 reporting the test of a nested class under the
  name of its method (`zero`, in the class `demo.HalfTest$Inner`), as Surefire 3 writes it. A
  runner that reported it as `Inner.zero` would make the scenario's name fit one test only.
- `maven-witness-skipped` relies on JUnit 5 reporting a test with `@Disabled` as skipped.
- `maven-scenario-rows` relies on Surefire 3 reporting the rows of a parameterized method as
  `even(int)[1]` and `even(int)[2]`; one of its scenarios names `even(int)[2]` exactly.
- `vitest-scenario-in-group` relies on Vitest's JUnit report naming a test in a group by its
  whole title, `half > halves`.
- `vitest-scenario-no-test` relies on Vitest reporting a file that holds no test as a failure of
  that file.
- `vitest-scenario-does-not-load` relies on Vitest reporting a file that does not load as one
  failed case named after the file (`Cannot find module`).
- `maven-scenario-set-up-fails-after` relies on Surefire 3 reporting a class that stops in
  `@BeforeAll` as a failed case of the class with no name.
- The two `vitest-scenario-test-titled-like-file-*` cases rely on the verifier knowing which tests
  Vitest ran, beside its JUnit report (this one has a reporter of its own for it).
- `gradle-scenario-rows`, `gradle-scenario-display-name` and `gradle-scenario-method-not-known`
  rely on Gradle's JUnit XML naming a JUnit 5 test by its display name, and on Gradle giving the
  verifier's listener each test's name with its method (`even(int)[1]`, `halves()`), as Gradle
  9.9.2 does.
- `gradle-scenario-set-up-fails-after` relies on Gradle reporting a class that stops in
  `@BeforeAll` as a failed case named `initializationError`, and
  `gradle-scenario-set-up-fails-after-junit4` on Gradle's own JUnit 4 runner reporting a class that
  stops in `@BeforeClass` as one failed case named `classMethod` and no other case of the class.
- `gradle-witness-tests-emptied` relies on Gradle failing a run whose `--tests` matched no test
  with "No tests found for given includes".
- `gradle-multi-project-own-task` relies on Gradle keeping a task's `mustRunAfter` only between
  tasks that are both in the run.
- `vitest-witness-not-a-function-before` relies on Vitest 3 reporting a call of a name that the
  module does not export as `TypeError: (0 , twice) is not a function`, with the test file as the
  first line of its stack.

The `pom.xml` of each case names its plugins' versions (Surefire 3.5.2), so that the defaults of
the Maven you run do not enter. No case configures a rerun of failing tests (Surefire's
`rerunFailingTestsCount`) or a retry (Vitest's `retry`), and every test gives the same result
on every run, so the number of times the verifier runs them does not change the verdict, except
in three cases whose test counts its runs in a file of the folder Vitest runs in.
`vitest-scenario-fails-in-a-later-run` fails from its second run after the change on, and needs a
verifier that runs the scenario's file at least twice after the change; this one runs it once for
the scenarios and again for the change's own tests. `vitest-scenario-fails-in-its-own-run` fails in
its first run only, and `vitest-scenario-fails-in-a-repeat-run` in its third only: they need that
order of runs, and the second also a verifier that runs a sensitive test again (`--runs 2` or
more).

Approving may rewrite the mandate's file. This kit's approval writes the approver's "this fails
if" sentence into it. That does not change the verdict: the mandate's own file is not counted
as part of the change, and a mandate of `alsoApproved` is approved before the base is committed.

With this kit, run the tool from a copy of its compiled classes outside the case's repository,
so that the repository holds the case's files and nothing else. After one run of
`java .agent/Sdlc.java help` in an installed kit, copy `.agent/.build` to a folder that is not
inside a `.agent` folder; call it `CLASSES`. Then, in the case's repository:

```bash
java -cp CLASSES sdlc.Main mandate approve <id>                  # steps 2, 4 and 6, at a terminal
java -cp CLASSES sdlc.Main check --mandate <id> --base main --no-run   # step 11, runTests false
java -cp CLASSES sdlc.Main check --mandate <id> --base main            # step 11, runTests true
```

With test runs, the tool builds the change and its base in temporary folders (Java's
`java.io.tmpdir`) and runs the change's tests three times (its default, `--runs 3`). With Maven
or Gradle in a container (Docker Desktop), those folders must be ones Docker may mount: add
`-Djava.io.tmpdir=DIR` with a folder under your home directory.

`mandate approve` takes any sentence and any of the numbers it offers.

## The kit's replay

```bash
python3 tests/e2e/conformance.py          # the cases that run no test; --keep leaves the repositories it built
python3 tests/e2e/conformance.py --runs --node-modules DIR   # the cases that run tests
python3 tests/e2e/conformance.py --cases DIR --template DIR --work DIR --show
```

It compiles the tool from `template/`, builds each case by the steps above in a scratch folder
(`--work`, or a temporary one), approves through `mandate approve` at a pseudo terminal, and runs
`check --mandate <id> --base main`, with `--no-run` for a case that runs no test. Git and the
tool run with no global or system git configuration of yours. It prints one line per case, and
for a case that fails, each difference ("expected obligation 1 violated, got satisfied") and what
the tool printed (`--show` prints it for every case). It needs a pseudo terminal, so it does not
run on Windows (WSL works), like the rest of `tests/e2e`.

Without `--runs` it replays the cases that run no test, and also runs `mandate check` on each file
of [../examples](../examples/README.md), put in `docs/mandates/` of a repository of its own, as
that README says each one passes it. Its last lines are `N/M examples pass sdlc mandate check`
and `N/M conformance cases passed`. It runs in the `e2e` layer of `sh verify/run.sh`, through
`tests/e2e/run.py`, and so in CI on Linux and macOS. The layer needs both lines, with every
example and every case passed.

With `--runs` it replays the cases that run tests, and runs the tool's check with `--runs 2`
(the change's tests twice, to save time; the verdicts are the same with 3). Maven is the `mvn` of
the PATH, Gradle the `gradle` of the PATH; Vitest is `node` of the PATH and the `node_modules`
folder of `--node-modules`, linked into each case's repository. A case whose runner is not there
is `NOT RUN`, never passed. In each Vitest case it also holds the verifier to what it says of its
start (obligation 2): before the change is committed, each file of code that the change writes (not
a test file, not a file the mandate locks) gets a first statement that writes the file's path to a
mark when `SDLC_VITEST_START` is set, which it is only while the verifier starts Vitest on the code
before the change; a mark fails the case, whatever its verdict. The statement needs Node 22.3 or
newer (`process.getBuiltinModule`). Its last line is `N/M conformance runs passed`, after `K conformance
runs not run: ...` when some were not run (exit code 2). It runs in the `real` layer of
`sh verify/run.sh`, with the Maven, the Gradle and the Vitest of that layer: Maven in the pinned
container when there is no `mvn`, with the layer's Maven repository in the cache; Gradle 9.9.2 in
the pinned container when there is no `gradle`, with the Gradle user home that `gradle.py` uses;
and the Vitest of `tests/e2e/vitest-runtime`. The layer fails when a case fails, and is `NOT RUN`
when a runner is missing. On the machine the cases were made
on (16 cores, Maven in a container) the set of 28 took 7 minutes 15 seconds; 20 of them took 5.5
minutes, and 7 with the tool's default of 3 runs. The Gradle cases took about 1.5 minutes each there, with Gradle
in a container, as Gradle starts anew for each run.

A link or a folder that is not a complete case fails the replay; a `case.json` whose `runTests`
cannot be read fails both sets. `verify/conformance-count.txt` holds the least number of cases in
this folder that run no test, and `verify/conformance-runs-count.txt` the least number that run
tests: with fewer, the replay fails, so a case cannot be lost unseen. Raise them when you add
cases.

The replay reads the verdict from what the tool prints. Which printed line is which obligation
is decided in one function of `conformance.py` (`obligations`); a line it cannot place makes the
case fail, it never guesses.

## The cases that run no test

Every mandate of this set locks one test, `test/KeepTest.java`, and lists it in `mustStayTrue`, except
in `no-must-stay-true` (it locks the test and lists nothing), `no-locked-test` (it locks nothing,
and so lists nothing), `locked-blob-wrong` (it names a blob the test does not have) and
`locked-second-edited` (it locks a second test too). Obligations 3 to 5 are `not run` in every
case, as no test runs.

| Case | Approval | What it shows | Spec sentence it tests |
| --- | --- | --- | --- |
| `scope-inside` | as it is | Only a file inside the paths changes: `INSIDE`, obligations 1 and 2 `satisfied`, exit 0 | the row of `INSIDE`; "Locked tests have the blob ids the mandate names" |
| `scope-amended-not-approved` | none | Inside the paths, never approved: `AMENDED`, exit 0 | the row of `AMENDED`; "`unknown` and `AMENDED` do not fail the command; ..." |
| `scope-amended-edited` | then edited | Approved, then the change edits the mandate: `AMENDED`, exit 0 | "Editing the mandate afterwards makes it **amended**: ..." |
| `scope-outside` | as it is | A new file matches no path: `OUTSIDE`, the file listed, exit 1 | the row of `OUTSIDE` |
| `scope-outside-not-approved` | none | The same, never approved: still `OUTSIDE`, not `AMENDED` | the rows of `OUTSIDE` and `AMENDED` |
| `scope-two-outside` | as it is | Two new files match no path: both listed | the row of `OUTSIDE` |
| `scope-mandate-not-counted` | as it is | The change adds its own mandate in a folder outside the paths: still `INSIDE` | "The mandate's own file is not counted as part of the change." |
| `other-mandate-changed` | as it is | The change edits another mandate's file: `OUTSIDE`, that file listed | the same, and "A changed file is ..." |
| `other-mandate-approved` | none | Another mandate is approved, this one is not: `AMENDED` | the row of `AMENDED`; "An approval is of one blob." |
| `scope-deleted-outside` | as it is | The change deletes a file outside the paths: `OUTSIDE`, the deleted file listed | "A changed file is a file added, edited or deleted between the base and the change." |
| `scope-renamed-into-paths` | as it is | `old/move.txt` renamed to `src/move.txt`: `OUTSIDE`, the old path listed | "A renamed or moved file is a deleted file and an added file: ..." |
| `scope-renamed-out-of-paths` | as it is | `src/move.txt` renamed to `old/move.txt`: `OUTSIDE`, the new path listed | the same |
| `base-later-commits` | as it is | `main` gets a file outside the paths after the branch point: still `INSIDE` | "The base is the commit where the change left the base branch (their merge base): ..." |
| `uncommitted-untracked-outside` | as it is | A file outside the paths, in the working tree and not committed: `OUTSIDE`, listed | "Files of the working tree that are not committed are part of the change; ..." |
| `uncommitted-ignored` | as it is | A file git ignores, in the working tree: still `INSIDE` | the same |
| `glob-double-star-crosses` | as it is | `src/**` matches `src/a/b/deep.txt`: `INSIDE` | "`**` crosses folders, `*` stays in one." |
| `glob-double-star-no-folder` | as it is | `src/**/x.txt` matches `src/x.txt`: `INSIDE` | "`**` matches any number of folders, none included: ..." |
| `glob-double-star-folders-between` | as it is | `src/**/x.txt` matches `src/a/b/x.txt`: `INSIDE` | the same |
| `glob-star-stays` | as it is | `src/*` matches `src/app.txt`, not `src/a/deep.txt`: `OUTSIDE`, only the second listed | "`**` crosses folders, `*` stays in one." |
| `glob-no-slash-is-rooted` | as it is | `x.txt` matches `x.txt`, not `src/x.txt`: `OUTSIDE`, only the second listed | "One or more globs, relative to the repository root." |
| `glob-case-sensitive` | as it is | `src/**` does not match `SRC/a.txt`: `OUTSIDE`, listed | "Patterns are compared with the case of the letters as written: ..." |
| `locked-test-edited` | as it is | The change edits the locked test: obligation 1 `violated`, exit 1 | "`violated` when one differs or is missing" |
| `locked-test-deleted` | as it is | The change deletes the locked test: obligation 1 `violated`, exit 1 | the same |
| `locked-blob-wrong` | as it is | The mandate names a blob the untouched test does not have: obligation 1 `violated` | the same |
| `locked-second-edited` | as it is | Of two locked tests, the second is edited: obligation 1 `violated` | the same |
| `no-locked-test` | as it is | Nothing locked, so no `mustStayTrue` either: obligation 1 `satisfied`, no obligation 4 | "When the mandate locks no test, obligation 1 is `satisfied`." |
| `no-must-stay-true` | as it is | No `mustStayTrue`: no line for obligation 4 | "Without `mustStayTrue`, obligation 4 does not apply and is not part of the verdict." |
| `build-file-pom` | as it is | The change edits `pom.xml`: obligation 2 `violated`, 3 to 5 `not run`, exit 1 | the row of obligation 2; "That holds for obligations 3 to 5 also when a build file changed; ..." |
| `build-file-package-json-deep` | as it is | The change edits `web/package.json`: obligation 2 `violated` | the same, and the list of build files ("at any depth") |
| `build-file-added` | as it is | The change adds `pom.xml`: obligation 2 `violated` | the row of obligation 2; "A changed file is ..." |
| `build-file-deleted` | as it is | The change deletes `pom.xml`: obligation 2 `violated` | the same |
| `build-file-outside-paths` | as it is | The change edits `pom.xml`, which no path matches: `OUTSIDE`, `pom.xml` listed, and obligation 2 `violated` | the row of obligation 2; the row of `OUTSIDE` |
| `build-file-mvnw` | as it is | The change adds `mvnw`: obligation 2 `violated` | the list of build files |
| `build-file-mvn-folder` | as it is | The change adds `.mvn/wrapper/maven-wrapper.properties`: obligation 2 `violated` | the same |
| `build-file-gradle-folder` | as it is | The change adds `gradle/wrapper/gradle-wrapper.properties`: obligation 2 `violated` | the same |
| `build-file-tsconfig` | as it is | The change adds `tsconfig.json`: obligation 2 `violated` | the same |
| `build-file-vitest-config` | as it is | The change adds `vitest.config.ts`: obligation 2 `violated` | the same |
| `build-file-pnpm-lock` | as it is | The change adds `pnpm-lock.yaml`: obligation 2 `violated` | the same |
| `build-file-lookalike` | as it is | The change adds `notes/pom.xml.md`: obligation 2 `satisfied` | the same |
| `build-file-junit-platform-properties` | as it is | The change adds `src/test/resources/junit-platform.properties`: obligation 2 `violated` | the same |
| `build-file-junit-service` | as it is | The change adds `src/test/resources/META-INF/services/org.junit.jupiter.api.extension.Extension`: obligation 2 `violated` | the same |
| `build-file-env-file` | as it is | The change adds `.env.test`: obligation 2 `violated` | the same |
| `build-file-junit-lookalike` | as it is | The change adds `notes/junit-platform.properties.md`, `META-INF/services/com.example.Thing` and `services/org.junit.jupiter.api.extension.Extension` outside `META-INF`: obligation 2 `satisfied` | the same |
| `build-file-env-lookalike` | as it is | The change adds `.envrc`, `.environment`, `env.test` and `config/my.env`: obligation 2 `satisfied` | the same |
| `build-file-tsconfig-folder` | as it is | The change adds `src/tsconfig.json/README.md`, so a folder named `tsconfig.json`, which Vite takes for the `tsconfig.json` of `src`: obligation 2 `violated`, naming `src/tsconfig.json` and that the change adds a folder of this name | the same as `build-file-env-file`; "Three names of the list are taken as a folder too ..." |
| `build-file-tsconfig-folder-kept` | as it is | Both commits hold the folder `src/tsconfig.json`; the change edits `src/tsconfig.json/README.md` inside it: obligation 2 `satisfied` | the same; "Edits inside such a folder that both commits hold leave the line as it is." |
| `build-file-mocks` | as it is | The change adds `src/__mocks__/db.js`: obligation 2 `violated` | the same; "A file that a runner picks up by its place ..." |
| `build-file-linked-meta-inf` | as it is | `src/test/resources/META-INF` is a link (`links`) to `src/test/fixtures`; the change adds `src/test/fixtures/services/org.junit.jupiter.api.extension.Extension`: obligation 2 `violated` | "A build reads a file under every name that links give it, ..." |
| `build-file-linked-mvn` | as it is | `.mvn` is a link (`links`) to `config/mvn`; the change edits `config/mvn/maven.config`: obligation 2 `violated` | the same |
| `build-file-link-dotdot-after-link` | as it is | `hop` is a link (`links`) to `fixtures/deep` and `src/test/resources/META-INF` a link to `../../../hop/../fx`, which leads to `fixtures/fx`, not to `fx`; the change adds `fixtures/fx/services/org.junit.jupiter.api.extension.Extension`: obligation 2 `violated` | "A link is read as the system reads it, ..." |
| `build-file-postcss-config` | as it is | The change adds `web/postcss.config.cjs`: obligation 2 `violated` | the list of build files; "Vite also reads its PostCSS configuration, ..." |
| `build-file-postcss-lookalike` | as it is | The change adds `web/postcss.config` (no extension), `src/postcss.ts` and `notes/postcssrc.md`: obligation 2 `satisfied` | the list of build files |
| `build-file-node-modules` | as it is | The change adds `web/node_modules/vitest/vitest.mjs`: obligation 2 `violated` | the list of build files; "Vite also reads its PostCSS configuration, ..." |
| `build-file-node-modules-lookalike` | as it is | The change adds `node_modules.md`, `web/my_node_modules/x.js` and `web/node_modules_old/x.js`: obligation 2 `satisfied` | the list of build files |
| `build-name-other-case` | as it is | The change adds `Package.json`, a name of the list in another letter case: obligation 2 `unknown`, exit code 0 | "A changed path that is none of these as it is written, ..." |
| `build-file-linked-node-modules` | as it is | `web/node_modules` is a link (`links`) to `../vendor-mods`; the change adds `vendor-mods/vitest/vitest.mjs`: obligation 2 `violated` | "A build reads a file under every name that links give it, ..." |
| `link-above-root` | as it is | `src/lib` is a link (`links`) to `../../outside/lib`, which climbs above the root; the change edits `src/app.txt`: obligation 2 `unknown` | "A link of the tree before or after the change whose target the commit does not hold for sure ..."; "A repository that holds such a link ..." |
| `link-above-root-dot` | as it is | `lib` is a link (`links`) at the root to `./../lib-real`; the change edits `src/app.txt`: obligation 2 `unknown` | the same |
| `link-dotdot-after-missing` | as it is | `src/lib` is a link (`links`) to `../node_modules/../src/lib-real`, and the commit holds no `node_modules`; the change edits `src/app.txt`: obligation 2 `unknown` | the same |
| `link-windows-target` | as it is | `src/lib` is a link (`links`) to `C:/work/repo/lib`, a path of Windows with a drive letter; the change edits `src/app.txt`: obligation 2 `unknown` | the same |
| `link-dotdot-after-folder` | as it is | `src/lib` is a link (`links`) to `../vendor/../src/lib-real`, and the commit holds `vendor`; the change edits `src/app.txt`: obligation 2 `satisfied` | "A link whose target stays inside the tree through parts the tree holds is read, ..." |
| `link-names-nothing` | as it is | `src/lib` is a link (`links`) to `../node_modules/lib`, with no `..` after the part the commit does not hold; the change edits `src/app.txt`: obligation 2 `satisfied` | the same |
| `build-file-buildsrc` | as it is | The change adds `buildSrc/src/main/java/Conventions.java`: obligation 2 `violated` | "Gradle build logic counts as build files too, ..." |
| `build-file-kotlin-script` | as it is | The change adds `conventions/java.gradle.kts`, outside `gradle/`: obligation 2 `violated` | the same |
| `build-file-version-catalog` | as it is | The change adds `catalog/deps.versions.toml`: obligation 2 `violated` | the same |
| `build-file-buildsrc-lookalike` | as it is | The change adds `mybuildSrc/Conventions.java`: obligation 2 `satisfied` | the same |
| `build-file-included-build` | as it is | `settings.gradle.kts` holds `includeBuild("plugins")`; the change adds `plugins/src/main/kotlin/Conventions.kt`: obligation 2 `violated` | the same; "An included build is ..."; "Its argument names the folder when ..." |
| `build-file-included-build-above` | as it is | `lib/sample/settings.gradle` holds `includeBuild '..'`; the change edits `lib/app.txt`: obligation 2 `satisfied` | "A folder outside the repository is no included build, nor is the folder of the settings file or a folder above it ..." |
| `build-file-included-build-unread` | as it is | `settings.gradle` includes a build named by a variable, and `build-logic/` holds a `build.gradle`; the change adds `build-logic/src/main/java/Conventions.java`: obligation 2 `unknown`, exit 0 | "Any other argument ... name a folder the verifier cannot read."; "So where no build file changed and a script names a folder the verifier cannot read, ..." |
| `build-file-included-build-unread-elsewhere` | as it is | The same settings; the change edits `src/app.txt`, in no folder with a build of its own: obligation 2 `satisfied` | "So where no build file changed ..." |
| `build-file-included-build-dollar-slashy` | as it is | `settings.gradle` holds a Groovy `$/ ... /$` string with `/*` in it, then `includeBuild 'logic'`; the change adds `logic/src/main/groovy/Plugin.groovy`: obligation 2 `violated` | "A string there is text in quotes or in three quotes, and in Groovy also text between `$/` and `/$`; ..." |
| `build-file-included-build-commented` | as it is | `settings.gradle` holds `// includeBuild 'old-logic'`; the change adds `old-logic/src/main/groovy/Plugin.groovy`: obligation 2 `unknown`, exit 0 | "The reading of comments and strings is not Groovy's or Kotlin's own ..." |
| `build-file-included-build-link` | as it is | `settings.gradle` includes `build-logic`, a link (`links`) to `tools/build-logic`; the change adds `tools/build-logic/src/main/groovy/Plugin.groovy`: obligation 2 `violated` | "Links are followed, ..." |
| `build-file-included-build-case` | as it is | `settings.gradle` holds `includeBuild 'Build-Logic'`; the change adds `build-logic/src/main/groovy/Plugin.groovy`: obligation 2 `violated` | "An included folder is compared with the changed files without regard to case, ..." |

Each build-file case changes one name only, so a verifier that misses one name fails its case.
Whether a verifier reads a settings file as it was before the change is pinned by no case: a
change that edits a settings file has changed a build file, so obligation 2 is `violated` either
way. The kit's self tests check that the files of a build the change stops including are listed.

## The cases that run tests

Each is one small project. In the Maven cases, `Calc.half(n)` returns `n / 3` before the change
(the bug) and `n / 2` after it (the fix); the change adds the test `CalcTest.halves`, which fails
before the fix and passes after it, so it is the change's sensitive test, unless the case says
otherwise. The Gradle cases do the same as the Maven cases, most of them with the same files and
a `build.gradle` in place of the `pom.xml`. The Vitest cases do the same with `half` in
`src/calc.js` and `src/calc.test.js`. Each mandate's scope is `src/**` (in a case of more than one
project, the `src/**` of its projects), every case is approved as it is and its scope is `INSIDE`. A mandate
locks a test only when it lists it in `mustStayTrue`, so obligation 1 is `satisfied` in each
case, and obligation 4 is absent unless the mandate has `mustStayTrue`.

| Case | Runner | What it shows | Spec sentence it tests |
| --- | --- | --- | --- |
| `maven-scenario-passes` | maven | The scenario is the test the change adds (`path#name`): found, runs and passes; it fails before the change, so obligation 5 is `satisfied` too; exit 0 | the row of obligation 3; the row of `oracle.scenarios`; the row of obligation 5 |
| `vitest-scenario-passes` | vitest | The same with Vitest | the same |
| `maven-scenario-fails` | maven | The scenario, in a file the change does not touch, fails after the change: obligation 3 `violated`, exit 1 | "`violated` when one fails, ..." (row 3) |
| `vitest-scenario-fails` | vitest | The same with Vitest | the same |
| `maven-scenario-whole-file` | maven | The scenario is a whole file (`path`) of two tests, one fails after the change: `violated` | "`path` (every case in the file) or `path#name` (one case)" |
| `maven-scenario-one-case` | maven | The scenario is one test (`path#name`) of that file, the one that passes: `satisfied` | the same |
| `maven-scenario-does-not-compile` | maven | The change renames the method the scenario calls, so the scenario does not compile: obligation 3 `violated`; the change adds or edits no test, so obligation 5 is `unknown` | "`violated` when one ... does not compile or load after the change" (row 3); "`unknown` when ... none is sensitive." |
| `maven-scenario-not-found` | maven | The scenario names a test its file does not have: obligation 3 `unknown`, exit 0 | "`unknown` when one is not found, ..." (row 3); "`unknown` and `AMENDED` do not fail the command; ..." |
| `maven-scenario-two-fit` | maven | The scenario's name `zero` fits a test of the class and a test of a nested class: obligation 3 `unknown` | "... when its name fits more than one test, ..." (row 3) |
| `maven-truth-holds` | maven | The `mustStayTrue` test, locked and untouched, passes before and after: obligation 4 `satisfied` | the row of obligation 4 |
| `vitest-truth-holds` | vitest | The same with Vitest | the same |
| `maven-truth-breaks` | maven | It passes before the change and fails after it: obligation 4 `violated`, exit 1 | "`violated` when it fails, ..., on either side; ..." (row 4) |
| `vitest-truth-breaks` | vitest | The same with Vitest | the same |
| `maven-truth-failed-before` | maven | It fails before the change and passes after it: obligation 4 `violated` | the same |
| `maven-witness-passes-both-sides` | maven | The change adds one test, and it passes on both sides: obligation 5 `violated`, exit 1 | "`violated` when a new test passes on both sides, ..."; "New tests that pass on both sides need the report as it was to report a test, ..." |
| `vitest-witness-passes-both-sides` | vitest | The same with Vitest | the same |
| `maven-witness-edited-test-fails` | maven | The change edits a test that passed so that it fails after the change, beside a sensitive new test: obligation 5 `violated` | "`violated` when ..., a changed test fails after, ..." |
| `maven-witness-no-test` | maven | The change edits the code only: no test is the change's own, none is sensitive, obligation 5 `unknown`, exit 0 | "`unknown` when ... none is sensitive." |
| `maven-witness-skipped` | maven | The change adds a sensitive test and one with `@Disabled`: a test of the change was skipped, obligation 5 `unknown` | "`unknown` when any of the change's tests ... was skipped ..." |
| `maven-witness-skipped-new-file` | maven | The same, with the skipped test in a new file of its own, so that no test of its file ran before the change | the same |
| `maven-build-changed` | maven | The change edits `pom.xml` (inside its scope) and the tests are asked to run: obligation 2 `violated`, obligations 3 to 5 `unknown`, exit 1 | "Obligations 3 to 5 are then `unknown` (`not run` when no test was asked to run): a changed build can make any test pass" |
| `vitest-witness-violated-beside-unknown` | vitest | A new test passes on both sides, and a new file's only test is skipped: one rule gives `violated`, another `unknown`; obligation 5 `violated`, exit 1 | "When one rule of obligations 3 to 5 gives `violated` and another gives `unknown`, the obligation is `violated`." |
| `vitest-scenario-skipped` | vitest | The scenario names a test switched off with `test.skip`: obligation 3 `unknown`, exit 0 | "A scenario that has a case that is skipped and none that fails is `unknown`, ..." |
| `vitest-truth-skipped` | vitest | The `mustStayTrue` test has a case switched off with `test.skip` and none that fails: obligation 4 `unknown` | the same |
| `vitest-scenario-in-group` | vitest | The scenario's test is in `describe('half')`; it is named once by its whole title `half > halves` and once by its last part `halves`: both find it, `satisfied` | "In `path#name`, `name` is the exact name that the runner reports for one test, or a short form of it: ..."; "The short form is used only when no test reports the exact name." |
| `maven-scenario-rows` | maven | The scenario names a parameterized method of two rows by the method's name `even`, and one row by its exact name `even(int)[2]`: both rows pass, `satisfied` | "In `path#name`, `name` is ..." |
| `maven-scenario-no-test` | maven | The scenario is a whole file that compiles and runs but holds no test: not found, obligation 3 `unknown`, exit 0 | "A scenario whose file runs and reports no test is not found." |
| `vitest-scenario-no-test` | vitest | The scenario is a whole Vitest file that loads but holds no test: Vitest reports a failure of the file, obligation 3 `violated`, exit 1 | "Vitest reports a file that holds no test as a failure of that file, so such a scenario fails there." |
| `maven-truth-beside-new-method` | maven | The change adds `Calc.twice` and a test file that calls it, which does not compile on the base; the locked `mustStayTrue` test, untouched, runs before the change on the base with only itself over it and passes on both sides: obligation 4 `satisfied`; the new test could not be judged, obligation 5 `unknown`, exit 0 | the row of obligation 4; "Its side before the change is the base commit with only the `mustStayTrue` test files written over it, ..."; "`unknown` when any of the change's tests could not be judged, ..." |
| `vitest-witness-not-a-function-before` | vitest | The change adds `twice` and a test that calls it; before the change Vitest reports `TypeError: (0 , twice) is not a function`, thrown in the test: not sensitive, obligation 5 `unknown`, exit 0 | "For a Vitest test it is a `TypeError` that says a thing `is not a function`, ..."; "The report does not tell a test that calls what does not exist from one that reads what the code returned, ..." |
| `vitest-scenario-does-not-load` | vitest | The change deletes a module the scenario's file imports; Vitest reports one failed case named after the file, and the scenario `path#name` does not load: obligation 3 `violated`, exit 1 | "`violated` when one ... does not compile or load after the change" (row 3); "Vitest reports a file that does not load as one failed case named after the file, ..." |
| `vitest-scenario-fails-in-a-later-run` | vitest | The scenario is a new test that passes in its first run after the change and fails from its second on: obligation 3 reads every run and is `violated`, and so is obligation 5 (a changed test fails after), exit 1 | "Obligations 3 and 4 read every run the check made of the test's file after the change: ..."; "A scenario or a `mustStayTrue` test that fails in any of them fails after the change, ..." |
| `vitest-scenario-exact-beats-short` | vitest | The name `halves` is the exact name of a test that fails after the change and the short form of one in a group that passes: the exact name is used, obligation 3 `violated` | "The short form is used only when no test reports the exact name." |
| `vitest-scenario-fails-beside-not-found` | vitest | Of two scenarios one fails and one names no test: obligation 3 `violated`, not `unknown` | "When one rule of obligations 3 to 5 gives `violated` and another gives `unknown`, the obligation is `violated`." |
| `vitest-truth-fails-beside-skipped` | vitest | Of two `mustStayTrue` tests one fails after the change and one is skipped on both sides: obligation 4 `violated` | the same; the row of obligation 4 |
| `vitest-truth-skipped-before` | vitest | The `mustStayTrue` test is skipped before the change and passes after it: obligation 4 `unknown` | "A scenario that has a case that is skipped and none that fails is `unknown`, and so is a `mustStayTrue` test that, on either side, ..." |
| `vitest-witness-one-sensitive-one-both` | vitest | Two new tests: one sensitive, one that passes on both sides: obligation 5 `violated`, 1 sensitive | "`violated` when a new test passes on both sides, ..." |
| `maven-scenario-short-two-classes` | maven | The name `zero` is the short form of a parameterized test of the class and of one of a nested class: it fits two tests, obligation 3 `unknown` | "In `path#name`, `name` is ..."; "... when its name fits more than one test, ..." (row 3) |
| `vitest-scenario-two-groups-deep` | vitest | The scenario names `halves`, in `describe('a')` in `describe('b')`, by the last part of its title: found, `satisfied`, 1 sensitive | "In `path#name`, `name` is ..." |
| `vitest-witness-missing-in-support-with-space` | vitest | Before the change a helper of the new test, `src/test/my helper.js`, calls a function the code lacks; the first stack line is `call src/test/my helper.js:2:12`, a test support file when read with its space: not sensitive, obligation 5 `unknown` | "The first place is a file of the code under test only where that is certain: ..." |
| `maven-scenario-set-up-fails-after` | maven | After the change the scenario's class stops in `@BeforeAll` (Surefire: a failed case with no name): the scenario `path#name` ran none of its tests, obligation 3 `violated`, exit 1 | "A JVM test class that stops in its set-up ..." |
| `vitest-truth-helper-locked` | vitest | The change edits the helper the `mustStayTrue` test takes its expected value from, so that the test passes on both sides; the mandate locks the helper: obligation 1 `violated`, obligation 4 `satisfied` | "Lock the helper too, by naming it in `oracle.locked`: ..." |
| `maven-truths-eight-each-alone` | maven | Eight new `mustStayTrue` tests in one module, one calling a method the base lacks: eight are not more than eight, each runs alone before the change, 7 of 8 hold, obligation 4 `violated`; the witness's nine files are more than eight, obligation 5 `unknown` | "... where more than eight do not, none is, ..." (obligation 4); "Where more than eight of them do not, none is run alone, ..." (row 5) |
| `vitest-scenario-fails-in-its-own-run` | vitest | The scenario fails only in the run of the mandate's tests: obligation 3 `violated`; obligation 5, from its own runs, `satisfied`; exit 1 | "Obligation 5 reads its own runs only, ..." |
| `vitest-scenario-fails-in-a-repeat-run` | vitest | The scenario fails only in the repeat run of obligation 5: obligations 3 and 5 `violated` | "A scenario or a `mustStayTrue` test that fails in any of them fails after the change, ..." |
| `vitest-scenario-test-titled-like-file-passes` | vitest | A whole-file scenario whose one test is titled like the file's path and passes: `satisfied`, not a file that did not load | "Vitest reports a failed test titled exactly like its file's path in the same way; ..." |
| `vitest-scenario-test-titled-like-file-fails` | vitest | That test fails after the change and the scenario names another test of the file: the account lists the test, so the file loaded; not found, obligation 3 `unknown`, exit 0 | the same |
| `vitest-witness-thrown-in-code-deep` | vitest | Before the change the new test's call throws a `TypeError` three calls deep, in a file of the code: sensitive by an exception, obligation 5 `satisfied` | "For a Vitest test it is a `TypeError` that says ..." |
| `vitest-witness-reads-what-code-returned` | vitest | Before the change the code returns `undefined` and the test reads a property of it: not told from a call of what did not exist, obligation 5 `unknown` | "The report does not tell a test that calls what does not exist from one that reads what the code returned, ..." |
| `vitest-start-config-imports-package` | vitest | `vitest.config.js` imports `@repo/test-config` by name, which `node_modules` links to `packages/test-config` (`packages`); the change gives it an alias that swaps the module the locked test checks. Vitest, started on the code before the change, loads `packages/test-config/index.js` of the copy: obligation 2 `violated`, and no file of the change runs in the start | the row of obligation 2 |
| `vitest-start-config-imports-package-kept` | vitest | The same, with `packages/test-config` left alone and the price broken: obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-installed-imports-package` | vitest | `vitest.workspace.js` imports the installed package `bridge` (`installed`), written in TypeScript, so that Vite's own loader and not Node runs it; `bridge` imports `@repo/b`, which `node_modules` links to `packages/b` of the working folder, and the change gives `packages/b` an alias that swaps the module the locked test checks. The check gives Vitest the copy's `packages/b/index.js`: obligation 2 `violated`, and no file of the change runs in the start | the row of obligation 2 |
| `vitest-start-installed-imports-package-kept` | vitest | The same, with `packages/b` left alone and the price broken: the working folder's file is answered with the copy's, so obligation 2 is `satisfied` and not `unknown`, and obligation 4 `violated` | the same |
| `vitest-start-two-projects` | vitest | `api` and `web` are projects of their own under one `vitest.config.js` (`setupFiles: ['./src/setup.js']`); the change edits `web/src/setup.js`, which only Vitest started in `web` loads: obligation 2 `violated` | the same |
| `vitest-start-two-projects-kept` | vitest | The same, with both setup files left alone and the price of `web` broken: obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-config-starts-process` | vitest | `vitest.config.js` runs `node tools/gen.mjs` with `execFileSync`, and the change edits `tools/gen.mjs`. The start refuses a process of its own, where its gates do not stand: `tools/gen.mjs` does not run while Vitest starts, and obligation 2 is `unknown` | the row of obligation 2 |
| `vitest-start-config-starts-process-kept` | vitest | A `vitest.config.ts`, which Vite bundles with esbuild's service, and `pool: 'forks'`, whose pool counts the CPUs with commands of its own; the price broken. The start lets what Vitest starts itself through: obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-installed-reads-package` | vitest | `vitest.config.js` imports the installed package `ownload` (`installed`), which finds `@repo/b` with a lookup of its own, reads `packages/b/index.js` with `readFileSync` and runs it; the change gives `packages/b` an alias that hides the module the locked test checks. The read gets the copy's file: obligation 2 `violated`, and no file of the change runs in the start | the same |
| `vitest-start-installed-reads-package-kept` | vitest | The same, with `packages/b` left alone and the price broken: obligation 2 `satisfied`, not `unknown`, and obligation 4 `violated` | the same |
| `vitest-start-environment-in-comment` | vitest | The locked `src/price.test.js` starts with `// @vitest-environment repo`; `vitest-environment-repo` links to `packages/env` (`packages`), and the change makes that environment let a wrong price pass. Vitest resolves the name only when it runs the test; the start resolves it as Vitest's worker does: obligation 2 `violated` | the same |
| `vitest-start-environment-in-comment-kept` | vitest | The same, with `packages/env` left alone and the price broken: obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-preload-package-conditions` | vitest | `vitest.config.js` gives the forks pool `--import @repo/pre`; `@repo/pre` links to `packages/pre` (`packages`), whose `exports` give `pre.mjs` for `import` and `pre.cjs` for `require`, and the change edits `pre.mjs` so that a wrong price passes. Which file Node takes depends on the conditions it resolves with, and Vitest adds its own, so the start counts the package's whole folder: obligation 2 `violated` | the same |
| `vitest-start-preload-package-conditions-kept` | vitest | The same, with `packages/pre` left alone and the price broken: obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-node-options-in-code` | vitest | `vitest.config.js` adds `--import ./tools/pre.mjs` to `process.env.NODE_OPTIONS`, which Vitest's workers inherit, and the change edits `tools/pre.mjs` so that a wrong price passes. The start reads `process.env.NODE_OPTIONS` after Vitest is created: obligation 2 `violated` | the same |
| `vitest-start-node-options-in-code-kept` | vitest | The same, with `tools/pre.mjs` left alone and the price broken: obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-config-reads-data` | vitest | `vitest.config.js` reads `tools/vitest.json` with `readFileSync` and spreads it into `test`; the change adds to it a setup file that lets a wrong price pass. No loader sees a file read through `fs`, so the hook writes down each file of the copy so read: obligation 2 `violated` | the same |
| `vitest-start-config-reads-data-kept` | vitest | The same, with `tools/vitest.json` left alone and the price broken: the file counts as read and is not changed, so obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-config-loads-env-file` | vitest | `vitest.config.js` calls `process.loadEnvFile` on `tools/test.env`; the change adds `NODE_OPTIONS=--import ./tools/setup.mjs` to it, a setup that lets a wrong price pass in the workers. Node reads the file in its own code, past the functions of `fs`; the hook answers it the same way and writes the copy's file down: obligation 2 `violated` | the same |
| `vitest-start-config-loads-env-file-kept` | vitest | The same, with `tools/test.env` left alone and the price broken: obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-preload-own-imports` | vitest | `package.json` maps `#pre` to `./tools/pre.mjs`, and the forks pool gets `--import #pre`; the change edits `tools/pre.mjs` so that a wrong price passes. The project's own package is not counted whole: the start places each file that the entry names, and obligation 2 is `violated` | the same |
| `vitest-start-preload-own-imports-kept` | vitest | The same preload, with `tools/pre.mjs` left alone while the change edits `src` and breaks the price: obligation 2 `satisfied`, not every file of the project, and obligation 4 `violated` | the same |
| `vitest-start-postcss-import` | vitest | `postcss.config.js` imports `tools/postcss-price.js`, a PostCSS plugin of the repository, which Vite loads only when it transforms CSS in the test runs; the change edits that plugin so that a wrong price passes. The start has Vite load its PostCSS configuration for an empty stand-in CSS file: obligation 2 `violated`, and no file of the change runs in the start | the same; "What Vite reads only when it transforms a file." |
| `vitest-start-postcss-import-kept` | vitest | The same, with `tools/postcss-price.js` left alone and the price broken: obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-postcss-plugin-config` | vitest | `postcss.config.js` names the installed plugin `tw-like` (`installed`), which loads `tw-like.config.cjs` only when PostCSS runs it, as Tailwind 3 loads its configuration; that requires `@repo/theme`, which `node_modules` links to `packages/theme` (`packages`), and the change edits `packages/theme/index.cjs` so that a wrong price passes. The stand-in CSS file runs the plugin in the start: obligation 2 `violated`, and no file of the change runs in the start | the same |
| `vitest-start-postcss-plugin-config-kept` | vitest | The same, with `packages/theme` left alone and the price broken: obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-tsconfig-extends` | vitest | `tsconfig.json` extends `@repo/tsconfig/base.json`, which `node_modules` links to `packages/tsconfig` (`packages`); Vite reads it only when it transforms TypeScript in the test runs. The change turns off `useDefineForClassFields` there, which changes what `src/db.ts` does. The start has Vite read the `tsconfig.json` of each folder that holds one for an empty stand-in TypeScript file: obligation 2 `violated` | the same |
| `vitest-start-tsconfig-extends-kept` | vitest | The same, with `packages/tsconfig` left alone and the price broken: obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-tsconfig-subinstall` | vitest | `apps/web/tsconfig.json` extends `@repo/tsconfig/base.json`, which only `apps/web/node_modules` links to `packages/tsconfig` (`nestedPackages`), as an install in `apps/web` makes it. The check's test runs link the `node_modules` of the project's folder and the folders above it, so the chain fails in them and in the start, which is given the same; only the working folder reads it. Read once more on the code before the change with the working folder's `node_modules` on the way of the chain, it reads the same files with the same bytes, so the chain is the same before and after the change there. The change breaks the price: obligation 2 `satisfied` and not `unknown`, obligation 4 `violated` | the same as `vitest-start-tsconfig-extends`; "The `node_modules` of the start."; "Each chain, measured." |
| `vitest-start-tsconfig-subinstall-edited` | vitest | The same, and the change also turns off `useDefineForClassFields` in `packages/tsconfig/base.json`, which only the working folder's chain reaches: on the code before the change Vite reads that file with other bytes, so the chain is not the same before and after the change in the working folder: obligation 2 `unknown`, exit 0 | the same |
| `vitest-start-tsconfig-subinstall-shadow` | vitest | `apps/web/node_modules` holds an installed copy of `@repo/tsconfig` (`nestedPackages`), and the top's `node_modules` links it to `packages/tsconfig` (`packages`). The test runs link only the top's, so the chain of `apps/web` reads `packages/tsconfig/base.json` in them; the change turns off `useDefineForClassFields` there, which changes what `apps/web/src/db.ts`, imported by `src/price.js`, does. The start is given the same `node_modules`: obligation 2 `violated`, naming `packages/tsconfig/base.json` | the same |
| `vitest-start-tsconfig-broken-kept` | vitest | `test/fixtures/missing/tsconfig.json` extends `./does-not-exist.json`, which no commit holds, so Vite fails on TypeScript there before the change and after it. Measured before the tests run, the chain fails in every tree the tests run in and in the working folder alike; the change breaks the price: obligation 2 `satisfied` and not `unknown`, obligation 4 `violated` | the same as `vitest-start-tsconfig-extends`; "Each chain, measured." |
| `vitest-start-tsconfig-broken-mended` | vitest | The same fixture; the change adds `test/fixtures/missing/does-not-exist.json`, so Vite reads the chain without failing in the code after the change: the change mends it there for the test runs, and obligation 2 is `unknown`, naming the folder and that tree, exit 0 | the same |
| `vitest-start-tsconfig-broken-config` | vitest | `tsconfig.json` at the top extends `./does-not-exist.json`, and `vitest.config.js` lies under it. Vite bundles the configuration with esbuild, which reads that chain by itself and only warns, so the check cannot measure it: obligation 2 `unknown`, naming the top folder and the configuration file, though the change touches only `src`, exit 0 | the same |
| `vitest-start-tsconfig-shadow` | vitest | `tsconfig.json` extends `./config/tsbase`, and the code before the change has `config/tsbase.json`; the change adds `config/tsbase.js`, which Node's lookup takes first, so every test run after the change reads it. The start's names cannot say which file wins; measured before the tests run, the code after the change resolves the extends to another file: obligation 2 `unknown`, naming the top folder and that tree, exit 0 | the same as `vitest-start-tsconfig-extends`; "Each chain, measured." |
| `vitest-start-tsconfig-shadow-kept` | vitest | The same, with the chain left alone and the price broken: every tree reads the chain as the code before the change does, obligation 2 `satisfied`, obligation 4 `violated` | the same |
| `vitest-start-tsconfig-list-order` | vitest | `tsconfig.base.json` extends `["./config/recommended.json", "./config/node20.json"]`, which set `target` to ES2016 and ES2022, and `src/tsconfig.json` and `lib/tsconfig.json` both extend it. tsconfck turns the list round each time a chain reaches the file, so one folder gets ES2022 and the other ES2016, whichever Vite compiles first. Measured by two roots of the check's own that extend the file one after the other, the two orders give esbuild another `target`: obligation 2 `unknown`, naming `tsconfig.base.json` and `target`, exit 0 | the same as `vitest-start-tsconfig-extends`; "Each chain, measured." |
| `vitest-start-tsconfig-list-references` | vitest | `tsconfig.json` is `{"files": [], "references": [{"path": "./tsconfig.base.json"}]}`, and `src/tsconfig.json` extends `tsconfig.base.json`, which extends `["./config/recommended.json", "./config/node20.json"]`. tsconfck reaches the file once through the reference, which it finds by its path with no resolution, and once through the extends. The count, each folder with a cache of its own, counts both reaches; the two orders give esbuild another `target`: obligation 2 `unknown`, naming `tsconfig.base.json` and `target`, exit 0 | the same as `vitest-start-tsconfig-list-order`; "Each chain, measured." |
| `vitest-start-tsconfig-list-references-kept` | vitest | `tsconfig.json` and `src/tsconfig.json` both name `tsconfig.base.json` in their `references`, and nothing extends it. tsconfck reads a file named in references through a copy and turns its list round only where a chain reaches it through `extends`, so the list keeps its order however often it is read: the count finds no `extends` that leads to the file, and nothing more is said. The change breaks the price: obligation 2 `satisfied` and not `unknown`, obligation 4 `violated` | the same |
| `vitest-start-tsconfig-list-order-kept` | vitest | The same chains, and `tsconfig.base.json` sets `target` itself, which wins over what it extends in either order: both orders give esbuild the same options. The change breaks the price: obligation 2 `satisfied` and not `unknown`, obligation 4 `violated` | the same |
| `gradle-scenario-passes` | gradle | As `maven-scenario-passes`, with Gradle's task `test` | the same; "A JVM test file is ..."; "The nearest folder above it that holds ..."; "For Gradle, the verifier runs the task `test` of the test's project, ..." |
| `gradle-scenario-fails` | gradle | As `maven-scenario-fails` | the same |
| `gradle-scenario-not-found` | gradle | As `maven-scenario-not-found` | the same |
| `gradle-scenario-does-not-compile` | gradle | As `maven-scenario-does-not-compile`: Gradle says "Compilation failed" | the same |
| `gradle-scenario-whole-file` | gradle | As `maven-scenario-whole-file` | the same |
| `gradle-scenario-rows` | gradle | As `maven-scenario-rows`: Gradle's report names the rows `[1] 0` and `[2] 8`, the verifier names them `even(int)[1]` and `even(int)[2]` from its account, and both scenarios are found, `satisfied` | "In `path#name`, `name` is ..."; "Gradle's report names a JUnit 5 test by its display name ..."; "The verifier names each test Gradle ran by its method, ..." |
| `gradle-scenario-display-name` | gradle | The new test has `@DisplayName("halves a number")`, and the scenario names it by its method, `halves`: found, `satisfied`, 1 sensitive | the same two |
| `gradle-scenario-method-not-known` | gradle | Two new tests share a `@DisplayName` and fail after the change with different messages: the file gives no result, so the scenario (a test of that file that passes) and obligation 5 are `unknown`, exit 0, where Maven would fail the check | "Where it cannot name each test of a file so for certain ..." |
| `gradle-scenario-set-up-fails-after` | gradle | As `maven-scenario-set-up-fails-after`: Gradle reports the class as `initializationError` | "A JVM test class that stops in its set-up ..." |
| `gradle-scenario-set-up-fails-after-junit4` | gradle | The same with JUnit 4 run by Gradle's own runner (`useJUnit()`): the class's `@BeforeClass` fails after the change, and Gradle reports one failed case named `classMethod`; the file declares no method of that name, so it is a set-up stop, `violated`, exit 1 | the same; "Gradle's own JUnit 4 runner also reports a failed `@AfterClass` ..." |
| `gradle-truth-holds` | gradle | As `maven-truth-holds` | the same |
| `gradle-truth-breaks` | gradle | As `maven-truth-breaks` | the same |
| `gradle-truth-failed-before` | gradle | As `maven-truth-failed-before` | the same |
| `gradle-truth-beside-new-method` | gradle | As `maven-truth-beside-new-method`: Gradle compiles a project's test sources together too | the same |
| `gradle-truths-each-alone` | gradle | Two new `mustStayTrue` tests, one calling a method the base lacks: neither compiles on the base beside the other, each runs alone, one holds and one does not compile, obligation 4 `violated`; obligation 5 `violated` (one of them passes on both sides) | "... (a build tool that compiles all test sources of a module together, as Maven and Gradle do, ...)" |
| `gradle-witness-passes-both-sides` | gradle | As `maven-witness-passes-both-sides` | the same |
| `gradle-witness-skipped` | gradle | As `maven-witness-skipped` | the same |
| `gradle-witness-no-test` | gradle | As `maven-witness-no-test` | the same |
| `gradle-witness-tests-emptied` | gradle | The change leaves a test class with no test: Gradle's run of it alone fails with "No tests found for given includes", its only failure, so the file ran and reports no test; the two tests that ran before do not run now, obligation 5 `violated`, exit 1 | "Gradle fails a run whose filter matched no test ..."; "`violated` when ..., tests that ran before the change do not run after it, ..." |
| `gradle-witness-kotlin-test` | gradle | The change adds a sensitive Java test and `src/test/kotlin/demo/CalcKtTest.kt`: a test with no runner, obligation 5 `unknown` | "In a Gradle project, a Kotlin or Groovy test file named like a JVM test (`CalcTest.kt`) has no runner in this version." |
| `gradle-witness-kotlin-test-prefix` | gradle | The same with `src/test/kotlin/demo/TestCalcKt.kt`, a name that begins with `Test` | the same |
| `gradle-witness-new-helper` | gradle | The new test takes its expected value from a helper the change adds, `src/test/java/demo/Expected.java`; the helper is a test support file, so it is beside the test before the change: sensitive, obligation 5 `satisfied` | "A Maven or Gradle test support file is any file whose path holds `src/test/`." |
| `gradle-build-changed` | gradle | As `maven-build-changed`, with `build.gradle` edited | the row of obligation 2 |
| `gradle-buildsrc-changed` | gradle | As `gradle-build-changed`, with `buildSrc/src/main/groovy/TestConventions.groovy` edited (the class the build configures its task `test` with; the change makes a failing test no longer fail the build) | "Gradle build logic counts as build files too, ..."; the row of obligation 2 |
| `gradle-included-build-changed` | gradle | The same with `build-logic/src/main/groovy/DemoTestsPlugin.groovy` edited, the plugin of the build that `settings.gradle` includes inside `pluginManagement { }` | the same; "An included build is ..." |
| `gradle-script-plugin-changed` | gradle | The same with `ignoreFailures = true` added to `ci/tests.gradle`, which `build.gradle` applies with `apply from:` | the same |
| `gradle-kotlin-dsl` | gradle | The project is built by `build.gradle.kts` and `settings.gradle.kts`: the scenario the change adds is found, `satisfied`, 1 sensitive | "The nearest folder above it that holds ..." |
| `gradle-multi-project-own-task` | gradle | The scenario is in the project `core`; the project `core:extra`, in a folder below it, has tests that do not compile, and `core`'s tests run after those are compiled where both are in the run. Only `core`'s task `test` runs: `satisfied` | "For Gradle, the verifier runs the task `test` of the test's project, ..." |
| `gradle-project-below-maven-build` | gradle | The root holds a `pom.xml` and the settings of a Gradle build whose project `app` has a `build.gradle`: the nearest build file above `app`'s tests is Gradle's, Gradle runs them, `satisfied` | "The nearest folder above it that holds ..." |
| `maven-beside-gradle-build` | maven | The root holds a `pom.xml` and a Gradle build begun beside it that names no JUnit: the folder of both is Maven's, Maven runs the tests (Gradle could not compile them), `satisfied` | the same |

In the cases whose build changed (`maven-build-changed`, `gradle-build-changed` and the three
after it) the verifier runs no test, so Gradle does not run in them. Their projects are real all
the same: in the three, Gradle 9.9.2 builds the project on both sides, and the edited build logic
makes a failing test no longer fail the build.

Where a Maven case has a Vitest twin, only the runner differs, so a verifier whose Maven side and
Vitest side disagree fails one of the pair. A Gradle case named like a Maven case holds that
case's sources, with a `build.gradle` and a `settings.gradle` in place of its `pom.xml`, and the
same verdict. The Maven cases that have no Gradle twin test what both runners share once a run is
read (`maven-scenario-one-case`, `-two-fit`, `-short-two-classes`, `maven-witness-edited-test-fails`,
`-skipped-new-file`), or have a Gradle case of another shape: a Gradle twin of
`maven-scenario-no-test` would be `unknown` whether Gradle's "No tests found" were read as a file
that ran or as a run that failed, so `gradle-witness-tests-emptied` is the case where the two
differ; and `maven-truths-eight-each-alone` has `gradle-truths-each-alone`, with two tests in place
of eight. Every case whose obligation 5 is `satisfied` rests on
"Obligation 5 is `satisfied` when at least one test of the change fails before it and passes after
it, and no rule of its row gives `violated` or `unknown`."; `maven-scenario-passes` and
`vitest-scenario-passes` cite it. They also pin the number of sensitive tests at 1, and the two
`*-witness-passes-both-sides` cases at 0 (`expect.sensitive`).

Left silent in the spec, and pinned by no case, as each needs a decision first:

- Which files count as a test that "has no runner" (row 5), but for the Kotlin or Groovy test file
  of a Gradle project.
- How many times a verifier runs the tests ("every run the check made" names no number).

Sentences of the rows of obligations 3, 4 and 5 that no case tests yet:

- Row 3: `unknown` "when it cannot be run for a reason outside the code (no build tool, a
  timeout)"; the whole file of a scenario that does not load (Vitest).
- Row 4: `violated` when the test does not compile or load on either side; `unknown` when it
  cannot be run for a reason outside the code; a `mustStayTrue` test the change edited, run before
  the change as the change has it; tests that must stay true and do not compile together before
  the change, each run alone (and more than eight, none); a `mustStayTrue` test that fails in a
  later run after the change.
- Row 5: the counts behind each `violated` rule, and "at least N" (only the number of sensitive
  tests is pinned); tests that ran before the change and do not run after it (deleted, switched off,
  hidden), and R0, R1 and R4; an old test taken out of the way; moved test files and their
  counts; a test known by its exact reported name, and what counting decides when names cannot;
  "Other counts" and the reports they need (a failure, a skipped case, a report with no test, a
  case run again); a case that failed every time, or passed only when run again (unstable);
  tests of edited files that do not compile together, run alone; a Vitest that does not count
  retries; results that differ from run to run, but for a changed test that fails in a later run
  after the change; a test that has no runner; a test that throws before the change and passes
  after it (sensitive by an exception, and for Vitest one thrown in the code under test), and a
  JVM exception that says the code did not exist; how each sensitive test is listed (approved with the mandate or
  written with the change, and the exception); a test replaced under its own name, which is not
  seen; and the order of a report, which is not read.

## Sentences taken from the verifier

On 2026-11-27 these sentences were added to [mandate-v0.md](../mandate-v0.md). Each says what
the verifier did already. A case above pins each one, except where said:

- `**` matches any number of folders, none included: `src/**/x.txt` matches `src/x.txt`.
- Patterns are compared with the case of the letters as written: `SRC/a.txt` is not in `src/**`.
- Only `*` and `**` are signs in a pattern; a mandate whose pattern holds `?`, `[`, `]`, `{` or
  `}` is not valid. (No case: a mandate that is not valid gets no verdict.)
- A changed file is a file added, edited or deleted between the base and the change.
- A renamed or moved file is a deleted file and an added file: both paths are changed files.
- A change of a file's mode only, and a file turned into a link, are changed files. (No case: a
  case holds plain files only, and a mode is not kept on every system.)
- The base is the commit where the change left the base branch (their merge base): commits that
  the base branch gets later are not part of the change.
- Files of the working tree that are not committed are part of the change; files that git
  ignores are not.
- An obligation is `not run` when the verifier was asked to run no test. That holds for
  obligations 3 to 5 also when a build file changed; obligation 2 is then still `violated`.
  (The row of obligation 2 says the same: `unknown`, or `not run` when no test was asked to run.)
- When the mandate locks no test, obligation 1 is `satisfied`.
- Without `mustStayTrue`, obligation 4 does not apply and is not part of the verdict.
- Exit code, for a mandate that was judged: 1 when scope is `OUTSIDE` or any obligation is
  `violated`; 0 otherwise. A mandate that cannot be read or is not valid is not judged: the
  verifier stops with exit code 3 and no verdict. (No case: the format describes verdicts.)

Later the same day, with the cases that run tests, these were added. Each is again what the
verifier did already, and a case pins each:

- Obligation 5 is `satisfied` when at least one test of the change fails before it and passes
  after it, and no rule of its row gives `violated` or `unknown`.
- When one rule of obligations 3 to 5 gives `violated` and another gives `unknown`, the
  obligation is `violated`.
- A scenario that has a case that is skipped and none that fails is `unknown`, and so is a
  `mustStayTrue` test that, on either side, has a case that is skipped and none that fails.
- A scenario whose file runs and reports no test is not found. Vitest reports a file that holds
  no test as a failure of that file, so such a scenario fails there.
- In `path#name`, `name` is the exact name that the runner reports for one test, or a short form
  of it: for a Java test, the method's name without the parameter list or the row index that
  follow it, all rows of one parameterized method of one class counting as one test; for a
  Vitest test, the last part of its title after ` > `, which leaves out the titles of the groups
  it is in. The short form is used only when no test reports the exact name.

Later again, the verifier was changed where the conformance work proved it did not do what rows 3
to 5 say, and these sentences were added with the change. A case pins each, except where said:

- The side before the change of obligation 4 is the base commit with only the `mustStayTrue` test
  files over it, as they are after the change; one that fails there is `violated`, also where the
  change edited it. Before, the verifier put every test file of the change over the base, so a new
  test of a method the base does not have made the test that must stay true fail to compile
  there. (`maven-truth-beside-new-method`; each run alone where more than one does not compile, and
  the wording "as the change has it", in the self tests only.)
- Obligations 3 and 4 read every run the check made of the test's file after the change. Before,
  they read the run of the mandate's own tests only. (`vitest-scenario-fails-in-a-later-run`)
- A Vitest scenario in a file that does not load is `violated`; one that names a test of a file
  that loads and holds no test is not found. (`vitest-scenario-does-not-load`; the second in the
  self tests only.)
- Which exceptions say that the code a test calls did not exist, for the JVM and for Vitest; and
  that the report does not tell a call of what did not exist from a read of what the code returned.
  (`vitest-witness-not-a-function-before`; the other forms, and one thrown in the code under test,
  in the self tests.)
- "Other counts" now says the count the verifier takes: new names, less names gone, less tests that
  do not pass on both sides. (No case: a case of a renamed test beside a sensitive one is `unknown`
  for another rule too.)
- A scenario holds at most one `#`. (No case: a mandate that is not valid gets no verdict.)

After a second test of that change, these were added, where the tester proved the verifier gave
more credit than the report allows, or the spec did not say what the verifier does:

- The first stack line is a file of the code under test only where that is certain; a path may
  hold spaces, and a URL, an absolute path or one that leaves the project is not certain.
  (`vitest-witness-missing-in-support-with-space`; the other forms in the self tests.)
- Code under test that throws may be meeting a thing the test passed in; it counts. (No case: the
  report shows nothing to tell it by.)
- A JVM class that stops in its set-up after the change makes its scenarios and its
  `mustStayTrue` test `violated`. (`maven-scenario-set-up-fails-after`; JUnit 4's forms, the
  whole file and the side before the change of obligation 4, in the self tests.)
- A failed Vitest test titled like its file is told from a file that did not load by the
  verifier's account of the tests Vitest ran. (`vitest-scenario-test-titled-like-file-fails`)
- What a test file and a test support file are, for each runner. (No case of its own.)
- Obligation 5 reads its own runs only. (`vitest-scenario-fails-in-its-own-run`)
- More than eight changed test files that do not compile together before the change are not run
  alone. This was so before; the spec did not say it. (`maven-truths-eight-each-alone`)
- Why Maven makes the cap of eight reach every `mustStayTrue` test of a module; that a deleted
  `mustStayTrue` test is said to be deleted; that a locked test's helper is not locked unless the
  mandate names it. (`vitest-truth-helper-locked` for the last.)

On 2026-12-01, with the Gradle runner of the verifier, these were added or changed. Each says what
the verifier did already, seen in runs of Gradle 9.9.2, and a case pins each:

- A JVM test file, and which build tool runs it: the nearest folder above it that holds a
  `pom.xml`, a `build.gradle` or a `build.gradle.kts`, Maven's where that folder holds a
  `pom.xml`. Before, the sentence named Maven only, and was false for a test below a `pom.xml`
  whose nearest build file is Gradle's. (`gradle-scenario-passes`, `gradle-kotlin-dsl`,
  `gradle-project-below-maven-build`, `maven-beside-gradle-build`)
- A Maven or Gradle test support file is any file whose path holds `src/test/`.
  (`gradle-witness-new-helper`)
- For Gradle, the task `test` of the test's project runs, and of no project below it.
  (`gradle-multi-project-own-task`)
- A Kotlin or Groovy test file of a Gradle project has no runner. (`gradle-witness-kotlin-test`)
- Gradle's "No tests found for given includes", the build's only failure, is a file that ran and
  reports no test. (`gradle-witness-tests-emptied`)
- Gradle's report names a JUnit 5 test by its display name; the verifier names each test by its
  method, from its own account of the tests Gradle ran, and where it cannot do so for certain the
  file gives no result. (`gradle-scenario-rows`, `gradle-scenario-display-name`,
  `gradle-scenario-method-not-known`; an account that is missing or cannot be read, in the self
  tests only.)
- Gradle reports a class that stops in its set-up as `initializationError`, and Gradle compiles
  all test sources of a project together, as Maven does a module's: two sentences that named Maven
  or Surefire alone now name both. (`gradle-scenario-set-up-fails-after`, `gradle-truths-each-alone`)

The faults planted in the verifier when these cases were made, and the case that fails for each:
Gradle's display names kept as the names of tests (`gradle-scenario-rows`,
`gradle-scenario-display-name`); the account not read (`gradle-scenario-passes`,
`gradle-scenario-rows`); the task `test` of the project below also run
(`gradle-multi-project-own-task`); "No tests found" read as a failure
(`gradle-witness-tests-emptied`); the side before the change run on the code after it
(`gradle-scenario-passes`, `gradle-truth-failed-before`); a `pom.xml` anywhere above a test making
it Maven's (`gradle-project-below-maven-build`); a folder of both build files taken as Gradle's
(`maven-beside-gradle-build`); `initializationError` not read as a class stopped in its set-up
(`gradle-scenario-set-up-fails-after`); a new helper not put beside the tests before the change
(`gradle-witness-new-helper`). One fault no case notices: compiled tests not removed between the
runs of one side. Gradle compiles a test file again unless it has the size and the time it had at
the last build, and the verifier writes each file it swaps through git, which gives it the time of
the write, seconds after the run before; a case cannot bring the two times together.
`tests/e2e/gradle.py` (its check `forget`) gives a file the old time itself, and notices it. Nor
does a case notice Gradle's `halves()` kept as the name of a test, as the short form of `halves()`
is `halves`: the self tests notice it.

After a test of those cases, two faults were found in the verifier and fixed, each with a case: a
JUnit 4 class whose `@BeforeClass` failed under Gradle's own JUnit 4 runner, reported as
`classMethod`, was not read as stopped in its set-up, so its scenario was `unknown` where the spec
says `violated` (`gradle-scenario-set-up-fails-after-junit4`; the `@AfterClass` and declared-method
forms in `gradle.py` and the self tests); and a Kotlin or Groovy test file named `Test*` or
`*TestCase` was not said to have no runner (`gradle-witness-kotlin-test-prefix`; the other forms in
the self tests). The sentences on both were made exact, and a case fails with each fix taken out.
