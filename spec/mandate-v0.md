# Mandate, version 0

A mandate says what one change is authorised to do. A person approves it without the diff in
view; a verifier then compares the change with it. This page is the format and the rules a
verifier applies. The reasons are in [proposal 02](../docs/proposals/02-mandate-direction.md).

Status: version 0, built in the tool as `sdlc mandate` and `sdlc check --mandate`. Local use
only so far: approval is by the person at the keyboard and is labelled as such.

## The file

One JSON file per change: `docs/mandates/<id>.json`.

```json
{
  "mandate": "v0",
  "id": "fix-search",
  "intent": "Searching with an empty query returns an empty list, not an error",
  "mustStayTrue": [
    { "is": "A query with text returns the same results as before",
      "test": "src/test/java/com/acme/search/SearchRegressionTest.java" }
  ],
  "failsIf": "an empty query reaches the database",
  "scope": { "paths": ["src/main/java/com/acme/search/**", "src/test/java/com/acme/search/**"] },
  "oracle": {
    "scenarios": ["src/test/java/com/acme/search/SearchServiceTest.java#emptyQueryReturnsEmptyList"],
    "locked": { "src/test/java/com/acme/search/SearchRegressionTest.java": "3b18e512dba79e4c8300dd08aeb37f8e728b8dad" }
  }
}
```

| Field | Required | Rule |
| --- | --- | --- |
| `mandate` | yes | The string `v0` |
| `id` | yes | 1 to 64 characters: letters, digits, `.`, `_`, `-`; starts with a letter or digit. Equals the file name without `.json` |
| `intent` | yes | One sentence, 1 to 300 characters, no line break |
| `scope.paths` | yes | One or more globs, relative to the repository root. `**` crosses folders, `*` stays in one. `**` matches any number of folders, none included: `src/**/x.txt` matches `src/x.txt`. Patterns are compared with the case of the letters as written: `SRC/a.txt` is not in `src/**`. Only `*` and `**` are signs in a pattern; a mandate whose pattern holds `?`, `[`, `]`, `{` or `}` is not valid. No leading `/`, no `..`, no backslash |
| `oracle.scenarios` | yes | One or more tests that must pass: `path` (every case in the file) or `path#name` (one case) |
| `mustStayTrue` | no | A list of `{ "is": sentence, "test": path }`. Each `test` must be a key of `oracle.locked` |
| `failsIf` | no | The approver's own sentence, 1 to 300 characters. Written by `sdlc mandate approve` |
| `oracle.locked` | no | A map from a test file's path to the git blob id it must have (`git hash-object <file>`) |
| `scope.apis` | no | Reserved. Accepted and reported as not checked in version 0 |
| `feature.key` | no | A string that groups mandates of one feature |

Rules of the format:

- The identity of a mandate is the **git blob id of the file's bytes**. There is no canonical
  form: change one byte and it is another mandate.
- Parsing is strict. A duplicate key, a key this table does not name, a wrong type, or a path
  that leaves the repository is an error, and the mandate is not used.
- A mandate holds no numbers and no control characters (no line break, tab or escape inside a
  text), and no character that is invisible or that turns the direction of text: what is shown
  must read as it is stored. Exactly, a text or key may hold no code point of the Unicode
  categories Cc (control), Cf (format), Zl and Zp (line and paragraph separators), Cs (half of
  a surrogate pair), Co (private use) or Cn (not assigned in the Unicode version of the Java
  that runs the tool). It is at most 256 KB, is UTF-8, and is a file of its own, not a link.
- The blob id is of the bytes on disk, with no line-ending or other git filter applied. Locked
  tests are compared as git stores them, which is what `git hash-object <file>` prints.
- A locked test is a regular file, executable or not (git's modes `100644` and `100755`). A link
  or a submodule entry at its path is not that file, even when git gives it the same id: a link
  whose target text is the test's bytes has the test's blob id, and a submodule entry can be
  named by any id.
- No YAML, no Markdown front matter, no comments.

## Drafting

`sdlc mandate draft <id>` finishes a draft in place: it adds `mandate` and `id` when they are
missing, and writes into `oracle.locked` the blob id of each `mustStayTrue` test and of each
test already locked, as the file is now in the working tree. It refuses a draft that holds
`failsIf`, writes only a valid mandate, and never approves.

## The card

The readable view of a mandate: intent, what must stay true, the "this fails if" line, the
limits, the tests. `sdlc mandate show <id>` prints it. It is rendered, never stored, so there
is no second text that looks approved.

## Approval

Version 0 has one kind: **self**. `sdlc mandate approve <id>`, run by a person in a terminal:

1. asks for the "this fails if…" sentence **before** showing anything of the draft, the intent
   included;
2. shows the card beside that sentence and asks which scenario covers it. With none, the
   sentence is kept and reported as unresolved;
3. writes the sentence into `failsIf`, and records the approval of the resulting blob id.

The record is kept outside the working tree (in the repository's git folder), so it is not part
of any commit and cannot be confused with an approval by someone else. It holds the mandate id,
the blob id, the git user name and the time.

An agent never approves. The kit's guard refuses `mandate approve` from an agent's shell.

An approval is of one blob. Editing the mandate afterwards makes it **amended**: the verdict
says so, and the edit needs approving again.

## The verdict

`sdlc check --mandate <id>` compares the change with the mandate and prints two results that
are kept apart.

**Scope** (was the change inside the mandate?)

| Value | Meaning |
| --- | --- |
| `INSIDE` | The mandate is approved in the form it has now, and every changed file matches `scope.paths` |
| `AMENDED` | Every changed file matches, and the mandate is not approved in the form it has now |
| `OUTSIDE` | At least one changed file matches no path. The files are listed |

A changed file is a file added, edited or deleted between the base and the change. The mandate's
own file is not counted as part of the change. A renamed or moved file is a deleted file and an
added file: both paths are changed files. A change of a file's mode only, and a file turned into
a link, are changed files. The base is the commit where the change left the base branch (their
merge base): commits that the base branch gets later are not part of the change. Files of the
working tree that are not committed are part of the change; files that git ignores are not.

**Evidence** (what is known about each obligation?). Each line is `satisfied`, `violated`,
`unknown` or `not run`, and says where the fact comes from: *independent* (read from git
alone) or *candidate-influenced* (the result of running the change's own build). Where the verifier
runs tests with Vitest, obligation 2 is read from git and from Vitest itself, started on the code
before the change (the start, below); no file that git tracks and the change touches is loaded in
it, so it is still independent, and its line says that it comes from both. An obligation
is `not run` when the verifier was asked to run no test. That holds for obligations 3 to 5 also
when a build file changed; obligation 2 is then still `violated`.

| # | Obligation | Source | Result |
| --- | --- | --- | --- |
| 1 | Locked tests have the blob ids the mandate names | independent | `violated` when one differs or is missing |
| 2 | Build files and test-runner configuration are unchanged from the base | independent: read from git, and where tests run with Vitest also from Vitest, started on the code before the change | `violated` when one changed. Obligations 3 to 5 are then `unknown` (`not run` when no test was asked to run): a changed build can make any test pass |
| 3 | Each scenario was found, ran and passed after the change | candidate-influenced | `violated` when one fails, or does not compile or load after the change; `unknown` when one is not found, when its name fits more than one test, or when it cannot be run for a reason outside the code (no build tool, a timeout) |
| 4 | Each `mustStayTrue` test passes before the change and after it | candidate-influenced | `violated` when it fails, or does not compile or load, on either side; `unknown` when it cannot be run for a reason outside the code |
| 5 | The witness: tests the change adds or edits fail before it and pass after it | candidate-influenced | Reported with its counts. `violated` when a new test passes on both sides, a changed test fails after, tests that ran before the change do not run after it, or an old test that passed before the change fails as it was on the code after it, in every run, and was taken out of the way in every run after the change that the check made; the line gives the number of tests behind each, "at least N" where a file's counts prove only a least number. Whether a test is new or ran before is read from a run of the edited file as it was, on the base commit; a test file the change only moved (by the text check's rule: the same lines, or for a JVM source the same but for its package and import lines) is run as it was at the path it had, and it is compared with its run as it was by counts only, as its reported names change with its path or package: by the count of tests that ran and do not run now, and by the count of new tests that pass on both sides with the number of tests it reported as it was and after the change in place of the names gone and new (its lines are the lines it had, but a source of rows can give it more; where it reports as many tests as it had, none of them is new); a test is known by its exact reported name and nothing else, and what names cannot tell is decided by counting each file's tests, said of the file, as a count does not say which tests. Tests that ran and do not run now: the cases that passed at the first try as the file was (R0), less the cases not skipped after the change (R1), at least R0 - R1 in every run, whatever became of them (deleted, skipped, hidden in a skipped case or an empty report); the count does not say whether the change of the tests or of the code took them. It is `violated` where the file as it was, run on the code after the change, runs more cases there than the file runs now in every run of it there that gave a usable report (R4 > R1, R4 counting the cases there that are not skipped, less those that passed only when the build ran them again: on the same code the change of the tests runs fewer), or where no run of it there gives a usable report (with the reason); `unknown` where R4 <= R1 in any usable run of it there, whatever another gave (the change of the code may have taken them), where only cases that passed when the build ran them again make the count, and where the report as it was holds a failure. Other counts: a file's new names, less its names gone and less its tests that do not pass on both sides, are that many new tests that pass on both sides, where more than none are left (a test renamed beside a new sensitive test leaves none); more broken old tests taken away than tests that could be their rewrites is taken out of the way. Those counts are taken only from reports that list every test they rest on: a test that failed or threw may stand for a fault outside the tests (in their place, or as a case of its own), a skipped case for any number of tests (an ignored class, a disabled factory or template), a report with no test for a class stopped in its set-up, and a case the build ran again (Surefire's `rerunFailingTestsCount`; Vitest's `retry`, as Vitest itself counts it beside its JUnit report) for a set-up run again. New tests that pass on both sides need the report as it was to report a test, hold no failure and no case run again, and skip each case as often under its name as the other; old tests taken out of the way need that no report after the change holds a failure. What only such a report would prove is `unknown`, with the reason. A case that failed every time the build ran it failed; one that passed only when run again is unstable. An old test taken out of the way is not counted again among the tests that ran and do not run now. Whether the change broke an old test it took away is read from a run of the edited file as it was, on the code after the change, made for each edited file whose list of tests changed; where that run does not compile, load or report an old test as passed or failed, the line is `unknown`, and so it is for an old test that fails there only beside the other edited test files as they were (its file alone put back on the code after the change does not fail). Where the changed test files do not compile together before the change, each is run alone on both sides; a test that passes after the change only beside the other changed test files is `unknown`. Where more than eight of them do not, none is run alone, and their tests could not be judged before the change, so they are `unknown`. A run that does not say which tests passed at the first try (a version of Vitest that does not count retries) leaves its file judged by its failures alone, every other verdict of it `unknown`. Every verdict is made from every run the check made: each run as it was with each run before and after the change; a changed test that fails in any run after the change fails, and so does a changed test file that does not compile or load in any run after the change (a run that gives no result for a reason outside the code is unstable, not a failure); another verdict of a test stands only where every such combination agrees, and new tests are counted again in each. Every difference among a file's reports (a test gone, new, switched off or on, or with another result, between the file as it was and after the change, or from one run of a way to another) is answered by a line of the check; one no rule answered for is printed as `unknown` or unstable. A line that is not `violated` answers only for the tests it names or whose counts it speaks of. The order in which a report lists its tests is not read: runs are compared by counts and names. A test replaced by another under its own name, in a file whose list of tests stayed the same, is not seen. `unknown` when any of the change's tests could not be judged, gave different results from run to run, was skipped or has no runner, or when none is sensitive. A test that throws before the change, the same exception type in every run, and passes after it counts as sensitive, and the line says how many of the sensitive tests did so; an exception that says the code it calls did not exist or did not link, or one from outside the test (an error of the virtual machine, a class's set-up, a time limit), leaves it `unknown`. For a JVM test that is a linkage error of `java.lang` (`NoSuchMethodError`, `NoClassDefFoundError` and the like), or a `ClassNotFoundException`, `NoSuchMethodException` or `NoSuchFieldException`. For a Vitest test it is a `TypeError` that says a thing `is not a function`, `is not a constructor`, or `Cannot read properties of undefined` or `of null`, or a `ReferenceError` that says a thing `is not defined`, unless the first place of its stack in the report is a file of the code under test (a file that is not a test file, not a test support file and not in `node_modules`): thrown there, it is a fault of that code and counts. The report does not tell a test that calls what does not exist from one that reads what the code returned, so both are `unknown`, and so is such an error where the report gives no place. The first place is a file of the code under test only where that is certain: the text before its line and column is a path, or a function's name and a path, and a path may hold spaces, so the whole text and each part of it after a space are read as the path; where any of them is a test file, a test support file, in `node_modules`, a URL, an absolute path or a path that leaves the project (`../`), or none of them can be a path, it is not. Thrown in the code under test, such an error may still come from a thing the test passed in that did not exist (a callback, an option); the report cannot tell, and it counts. Each sensitive test is listed as approved with the mandate (its file is in `oracle.locked`) or written with the change, and one that threw with the exception |

When the mandate locks no test, obligation 1 is `satisfied`. Without `mustStayTrue`, obligation 4
does not apply and is not part of the verdict.

Obligation 5 is `satisfied` when at least one test of the change fails before it and passes after
it, and no rule of its row gives `violated` or `unknown`. When one rule of obligations 3 to 5
gives `violated` and another gives `unknown`, the obligation is `violated`. A scenario that has a
case that is skipped and none that fails is `unknown`, and so is a `mustStayTrue` test that, on
either side, has a case that is skipped and none that fails. A scenario whose file runs and
reports no test is not found. Vitest reports a file that holds no test as a failure of that file,
so such a scenario fails there. That is so of a scenario that is the whole file; one that names a
test of it (`path#name`) is not found. Vitest reports a file that does not load as one failed case
named after the file, and a scenario in a file that does not load after the change, the whole
file or `path#name`, does not load: it is `violated`. Vitest reports a failed test titled exactly
like its file's path in the same way; the verifier's own account of the tests Vitest ran tells the
two apart, and where a run gives no such account, neither is said, so a `path#name` that names
another test of that file is not found. A JVM test class that stops in its set-up (JUnit 5's
`@BeforeAll`, JUnit 4's `@BeforeClass`, a class JUnit 4 cannot run), which Surefire reports as a
failed case of the class with no name, or as `initializationError`, and Gradle as
`initializationError`, or, where Gradle runs JUnit 4 itself (`useJUnit()`), a failed
`@BeforeClass` as a failed case named `classMethod`, in place of its tests, runs none of its tests:
a scenario in it after the change, the whole file or `path#name`, is `violated`, and so is a
`mustStayTrue` test on the side where it happens, while a class skipped whole (`@Disabled`,
`@Ignore`) is skipped, not stopped; obligation 5 still reads such a class as one whose tests were
not found. Gradle's own JUnit 4 runner also reports a failed `@AfterClass` as a failed case named
`classMethod`, beside the tests that ran, and a test method may have that name: a failed
`classMethod` is read as a class stopped in its set-up only where every case of its class is a
failed `classMethod` and the test file declares no method of that name, and a test method of that
name that the class inherits is not told apart.

Obligations 3 and 4 read every run the check made of the test's file after the change: the run of
the mandate's own tests, and each run of the file that obligation 5 made, where the change adds or
edits it. A scenario or a `mustStayTrue` test that fails in any of them fails after the change,
and the line says in how many of the runs; it passes only where it passes in every one of them.
Obligation 5 reads its own runs only, not the run of the mandate's tests, so a test of the change
that fails only in that run makes obligation 3 `violated` while the line of obligation 5 can say
that it passes after the change; the command fails all the same. Obligation 4 is read from one run
before the change. Its side before the change is the base commit
with only the `mustStayTrue` test files written over it, each as it is after the change (a locked
test may be new, written with the mandate before the work); the other test files of the change are
not there. A `mustStayTrue` test that fails there, or does not compile or load there, does not
describe what was true and is `violated`, also where the change edited it; the line then says that
it ran as the change has it. Where more than one of them does not compile or load there, each is
run alone there, the others as the base has them; where more than eight do not, none is, and they
are `unknown` (a build tool that compiles all test sources of a module together, as Maven and
Gradle do, reports every one of them in that module as not compiling when one does not). A
`mustStayTrue` test the change deletes is `unknown`, and the line says the change deleted it
(obligation 1 is `violated`).

A JVM test file is a file under `src/test/java/` whose name is `Test*.java`, `*Test.java`,
`*Tests.java` or `*TestCase.java`. The nearest folder above it that holds a `pom.xml`, a
`build.gradle` or a `build.gradle.kts` decides which build tool runs it: it is a test file for
Maven where that folder holds a `pom.xml`, also beside a Gradle build file, and a test file for
Gradle where that folder holds a Gradle build file and no `pom.xml`. A Maven or Gradle test support
file is any file whose path holds `src/test/`. For Vitest, a test file is a file whose name ends in
`.test.` or `.spec.` and then `js`, `ts`, `jsx` or `tsx`, each also with `m` or `c` before it
(`.mjs`, `.cts`), below a `package.json` that names `vitest`; a Vitest test support file is a test
file or a file in a folder named `__tests__`, `__mocks__`, `__fixtures__`, `__snapshots__`,
`fixtures`, `test` or `tests`, at any depth. Nothing else is one, though a person may take it for
one: not `src/test-utils.js`, `src/setup.js`, `src/testing/util.js` or `vitest.setup.js`, and not
a file the Vitest configuration names in `setupFiles`, which is test support by any reading; for
test support files this version does not read the configuration (for obligation 2 it does).

In `path#name`, `name` is the exact name that the runner reports for one test, or a short form of
it: for a Java test, the method's name without the parameter list or the row index that follow
it, all rows of one parameterized method of one class counting as one test; for a Vitest test,
the last part of its title after ` > `, which leaves out the titles of the groups it is in. The
short form is used only when no test reports the exact name. A scenario holds at most one `#`, so
a test whose name holds `#` cannot be named in it: a mandate that tries is not valid.

For Gradle, the verifier runs the task `test` of the test's project, the project in the folder
that holds its `src/test/java/`, and of no other project: not the task `test` of a project below
it, which the task's name alone would also run. In a Gradle project, a Kotlin or Groovy test file
whose name has a form of a JVM test file (`TestCalc.kt`, `CalcTest.kt`, `CalcTests.groovy`,
`CalcTestCase.kt`) has no runner in this version. Gradle fails a run whose
filter matched no test ("No tests found for given includes"); where that is the build's only
failure, the file ran and reports no test. Gradle's report names a JUnit 5 test by its display
name (`halves()`, the text of a `@DisplayName`, `[1] 4` for a row of a parameterized test), which
need not hold its method. The verifier names each test Gradle ran by its method, as Surefire names
it (`halves`, `even(int)[1]`), from its own account of the tests Gradle ran, and that is the name
the runner reports, for `path#name` and for obligation 5. Where it cannot name each test of a
file so for certain (its account is missing, cannot be read or does not list each test of the
report, or tests of more than one method share a display name, ended alike and said different
things), the file gives no result: a scenario or a `mustStayTrue` test in it is `unknown`, and its
tests could not be judged.

Build files and runner configuration, for obligation 2: `pom.xml`, `.mvn/**`, `mvnw`, `mvnw.cmd`,
`build.gradle*`, `settings.gradle*`, `gradle.properties`, `gradle/**`, `gradlew*`, `package.json`,
`package-lock.json`, `npm-shrinkwrap.json`, `yarn.lock`, `pnpm-lock.yaml`, `pnpm-workspace.yaml`,
`bun.lock`, `bun.lockb`, `.npmrc`, `.yarnrc*`, `vite.config.*`, `vitest.config.*`,
`vitest.workspace.*`, `vitest.projects.*`, `jest.config.*`, `babel.config.*`, `.babelrc*`, `postcss.config.*`,
`.postcssrc*`, `.browserslistrc`, `browserslist`, `tsconfig*.json`, `junit-platform.properties`, `META-INF/services/org.junit.*`,
`META-INF/services/javax.annotation.processing.Processor`, `.env`, `.env.*`, `__mocks__/**`,
`node_modules` and `node_modules/**`, at any depth. Some of them change how the tests run with no
other build file changed: JUnit reads `junit-platform.properties` and the services named in a
`META-INF/services` folder from the test classpath (an extension it detects, a listener of its
launcher, an engine); the Java compiler runs each annotation processor that a
`META-INF/services/javax.annotation.processing.Processor` file on its class path names, while it
compiles the tests, and such a processor can write or change the classes the tests run; Vite, and so Vitest, reads the `.env` files into
the code under test; and Vitest and Jest take a file in a `__mocks__` folder, found by its place,
for a module that a test mocks. Vite also reads its PostCSS configuration, which can run code of its
own; and a test run loads its packages from `node_modules`, so a committed one, or a link in its
place, replaces what an install would put there. A PostCSS plugin such as autoprefixer reads the
browsers to build for from `.browserslistrc` or `browserslist` through `fs` only, where the start
(below) does not count what is read. They are matched by their names alone, so a `.env`
file that no tool of the test run reads counts too. A file that a runner picks up by its place
changes what a locked test tests with no other file of the list changed, and a file that does not
exist yet cannot be locked, so a change that adds or edits a mock in a `__mocks__` folder is
reported, even where no test mocks that module.
Three names of the list are taken as a folder too: tsconfck, which Vite bundles, takes a folder
`src/tsconfig.json` for the `tsconfig.json` of `src` and fails on each TypeScript file there, and
Vitest takes a folder `vitest.workspace.*` or `vitest.projects.*` for its workspace file and cannot
load it. A change that adds or removes a folder of one of these names, or puts one where a file of
that name was, or a file where one was, is `violated`. The line names the folder and says what
the change made of it: `src/tsconfig.json (the change adds a folder of this name, where Vite and
Vitest look for a file of the list)`. Edits inside such a folder that both commits hold leave the line
as it is. For the other names of the list, runs showed no such effect (`src/package.json`,
`vitest.config.ts`, `vite.config.ts`, `tsconfig.app.json`, `.env`, `postcss.config.js`, `.babelrc`
and others as folders), so a folder of one of them is not a build file by its name.
A changed file whose path holds the package folder of a test library (`org/junit/`,
`junit/framework/`, `org/opentest4j/`, `org/hamcrest/`, `org/assertj/`, `org/mockito/`,
`org/testng/`) right below a source root (`src/<set>/java`, `kotlin`, `groovy`, `scala` or
`resources`, at any depth) counts as a build file too, test or not, and its line says why: a class
in the package of a test library, which stands before the library's own class in the test run. Only
the path is read, not the file's `package` line.
A changed path that is none of these as it is written, but is one when the case of its letters
is ignored (`Package.json`, `Node_Modules/pkg/index.js`, `POM.XML`,
`src/main/java/Org/JUnit/A.java`), makes obligation 2 `unknown`, with the path.
A file system that ignores letter case, as macOS and Windows have by default, reads such a name
as the build file, and the check cannot tell which machine runs the tests. The same holds for a
changed file that a link gives such a name, and for a folder named as one of the three names
above in another letter case that the change adds or removes. Beside a changed build file that is
written as the list has it, the obligation is `violated` as before. Letters are compared by their
upper and lower case in Unicode, so a long s counts as `s`; a name that differs from a name of
the list in any other way is not read as it. The names of Gradle build logic are compared without
regard to case already (below), so they are `violated` in any letter case.
A build reads a file under every name that links give it, so, as the trees before and after the
change hold them, a changed file counts under every name a link gives it (a link `L` that leads to
`D` gives `D/x` the name `L/x`), also through links that lead to links and links inside linked
folders; a link that the change adds, edits or deletes, or turns into or out of a file, counts for
every file it puts at a name of the list, changed or not, and, in the place of the folder `.mvn`,
`META-INF`, `META-INF/services`, `__mocks__` or `node_modules`, wherever it leads, also out of the
repository or to nothing. A link is read as the system reads it, part by part: a `..` after a part
that is a link goes up from where that link leads. A link whose own entry the change leaves as it
is, but whose place, read to the end, is not the same in the trees before and after the change, is a
link the change changes too, and the line names the changed paths on its way. Any other link that
the change changes makes obligation 2 `unknown`, not `satisfied`, with the links: a test run follows
a link to its real path and through folders that the run itself puts in place (`node_modules`),
which the verifier does not read. A link of the tree before or after the change whose target the
commit does not hold for sure makes obligation 2 `unknown` whatever the change, with the link: an
absolute target, however it is written; a target written as a path of Windows, with a drive letter
or a `\`; a relative target that climbs above the repository's root at any step; a target with a
`..` after a part that the tree does not hold; and a name or target that is not UTF-8, as two such
names can read the same once git's bytes are read as text. A repository
that holds such a link always gets `unknown` for obligation 2. A link whose target stays inside the
tree through parts the tree holds is read, and so is one that names nothing (a missing part with no
`..` after it, or a `..` after a file). Where links give a changed file more names than the verifier
follows (8 links deep, 256 names, or 10,000 entries below a changed link), obligation 2 is `unknown`
for that file, not `satisfied`.
Gradle build logic counts as build files too, at any depth:
everything in a folder named `buildSrc`; a file whose name ends in `.gradle`, `.gradle.kts` or
`.gradle.dcl` (a script plugin, a precompiled script plugin, an init script); a file whose name
ends in `.versions.toml` (a version catalog); and everything in the folder of an included build.
An included build is a folder that a settings file (`settings.gradle`, `settings.gradle.kts` or
`settings.gradle.dcl`, at any depth) names with a call of `includeBuild` outside a comment or a
string, also inside `pluginManagement { }`, as the settings file is before the change and as it is
after it. A string there is text in quotes or in three quotes, and in Groovy also text between
`$/` and `/$`; a comment runs from `//` to the end of its line, or from `/*` to `*/`, and in
a Kotlin settings file (`.kts`) such comments nest. Its argument names the folder when it is a relative path in quotes, with no `\` and no
`$` but, in double quotes, a leading `$rootDir/` or `$settingsDir/` (also written with braces),
or `file()` of one: the path is taken from the settings file's folder. A folder outside the repository is no included
build, nor is the folder of the settings file or a folder above it (a sample that includes the
build it shows): the files there are the code that build runs, and a build file among them counts
by its name. Any other argument (a variable, another call, an absolute path), and an
`includeBuild` in a Gradle script that is not a settings file (a script a settings file applies),
name a folder the verifier cannot read. Gradle includes a folder that holds no settings file, and
one with neither a `build.gradle*` nor a `settings.gradle*` file adds no plugin and no task to the
build that includes it. So where no build file changed and a script names a folder the verifier
cannot read, obligation 2 is `unknown` when a changed file is in a folder that holds a
`build.gradle*` or `settings.gradle*` file, before the change or after it, other than the
repository's root and, for a settings file, its own folder and the folders above it; obligations
3 to 5 are then `unknown` as well (`not run` when no test was asked to run). The reading of
comments and strings is not Groovy's or Kotlin's own (a slashy string such as `/[^']+/` is not
known as one), so every `includeBuild` that it takes for part of a comment or a string, and that
is followed by `(`, `'` or `"` as a call is, is read as well: an argument that names a folder by
the rule above names a folder that may be an included build, and where no build file changed,
obligation 2 is `unknown` when a changed file is in it, with obligations 3 to 5 as above; any
other argument names a folder the verifier cannot read. The word `includeBuild` followed by
anything else (in prose) is not read. Links are followed, as the trees before and after the
change hold them: where a part of an included folder's path is a link, the folder the link
leads to is included as well (and so for a folder that may be an included build); a link that is the path of an included folder is in it; where a
link inside an included build or inside `buildSrc` leads, and where a link that has the name of
a Gradle build file leads, is build logic too; a link in the place of a folder named `buildSrc`
or `gradle` is build logic, and so is where it leads; and a settings file reached by a link named
`settings.gradle*`, also through other links, is read from the link's folder too. A link is read part by part, as the system reads it,
and one whose target the commit does not hold for sure makes obligation 2 `unknown` as above.
Links are followed from build logic to 1,000 folders; where more are left to follow, obligation 2
is `unknown`, not `satisfied`. A link that is build logic by these rules and whose place, read to the end, is not the
same before and after the change, while its own entry is, makes the paths on its way that the
change changes build logic. An included folder is compared with the changed files without
regard to case, and so are these names of Gradle build logic: `buildSrc`, the endings `.gradle`,
`.gradle.kts`, `.gradle.dcl` and `.versions.toml`, `gradle.properties`, `gradle/**` and
`gradlew*`.

Files that a build file names count as build files too, as the trees before and after the change
hold them: a file named on either side counts. A Vitest configuration is a file of the list
(`vitest.config.*`, `vite.config.*`, `vitest.workspace.*` or `vitest.projects.*`) and the files
that it reads, in turn, 16 files deep: a file that it imports by a relative path
(`import x from './x'`, `import './x'`, `export { x } from './x'`, and `require` or `import( )`
given one string), a file that it names with `extends`, and a file of any name that an entry of
its `projects` or `workspace`, or of the list that a `vitest.workspace.*` or `vitest.projects.*`
file exports, names. A path that a file imports is read from its own folder, with the endings
Vite tries (below) and a `.ts` file for a `.js` path, and it names each of these files that the
tree holds, as the verifier does not know which one Vite takes; the name of a package is not
followed. An entry is read from the folder of the configuration that names it; a folder names the
configurations of the list in it, a glob is read with the signs `*`, `**` and `{a,b}` against the
files of the tree outside `node_modules`, an entry that starts with `!` names no file, and a
project written in place (an object, a call given one, a function) is read as part of its file.
Each file reached so is a build file itself, and the line says which file reaches it:
`vitest.unit.config.js (a configuration that vitest.config.js names with projects)`,
`vitest.shared.js (a file that vitest.config.js imports)`. A JSON file reached so is read for its
keys as a script is; as JSON cannot name its own folder, its paths are read from the folders of
the configurations that reach it. Past 16 files, obligation 2 is `unknown` for every changed file
that it does not find violated otherwise, as a file it did not read may name it. An `import( )` or
a `require` given anything but one string, an import whose path holds a `\`, and an `extends` or
a list of projects that the verifier cannot read (a name, a glob with another sign, a list that
an operator goes on with) are values that it cannot read, as below.

A Vitest setup file is a build file too: a file that such a configuration names with the key
`setupFiles` or `globalSetup`. Vitest runs it before the tests, so a mock or a global set there
changes what a locked test tests with no other file of the list changed. The configuration is read
as text, outside its comments, strings and regular expressions; it is not run. The value given
to the key with `:` or `=` names files when it is one string, or an array of strings, in quotes
or in a template with no `${`; a call with strings in it, such as `resolve(__dirname, 'test',
'setup.js')` or `new URL('./setup.js', import.meta.url)`, names each of its strings and its
strings joined as a path. Each is a path from the folder of its project, and a leading `/` is
read from that same folder, as Vite reads it. For a file of the list, and for a configuration
that a project names, that folder is its own, or, where it gives `root`, the folder that `root`
names; as the verifier is not certain that a key named `root` is Vitest's (`const paths = {
root: './dist' }`), a path from the file's own folder then may name a setup file too. A file that
a configuration imports or extends may read a path from its own folder (`__dirname`) or from
the folder of each configuration that reaches it; where these give one path, it is certain. A path
that the verifier is not certain of makes obligation 2 `unknown` for a change to a file it may
name, with the folder: `src/setup.js (a setup file that vitest.config.js names with setupFiles if
it reads it from the repository's top folder, one of the folders it may read it from)`. So does a
configuration that a project may name so. A path also names what Vite would read for it: the path
with one of the endings `.mjs`, `.js`, `.mts`, `.ts`, `.jsx`, `.tsx` and `.json`, and the file
`index` with one of them in the folder of that path.

A value the verifier cannot read so (a name, a spread, a call with no string in it, a template
with `${`, an expression with an operator, an array or a string that goes on past its end, as
`['./a.js'].concat(more)` or `as const` do), a key used in code with no value given, and a `root`
it cannot read make obligation 2 `unknown` for every changed file, wherever it is, as such a value
may name a file anywhere in the repository. Where every reason that obligation 2 is `unknown` is
such a value, the tests run as they would otherwise: obligations 3 to 5 give their own results, and
each of them says that it rests on a Vitest configuration the verifier cannot read; any other
reason (a link, a Gradle build, a path whose folder is not certain, a bound) and a `violated`
obligation 2 leave obligations 3 to 5 `unknown`, as above. The line names the configuration and what it cannot
read, once: `vitest.config.js (this check cannot read its setupFiles, which may name any file of
the change)`. The words `setupFiles` and `globalSetup` are a net: each place in a file Vitest reads
as configuration where one of them stands, and that the verifier does not read as a key given a
value it can read, is a value it cannot read. That holds for a key in a comment, in a string or a
template, in what the verifier takes for a regular expression, a computed key such as
`['setupFiles']`, a key set with brackets, and a key held in a name. A `\` in code, outside
strings, templates, regular expressions and comments, is one too, as it may write a name. The
price of the net is that a key left in a comment (`// setupFiles: ['./old.js']`) makes
obligation 2 `unknown` for every change. A configuration with no such key names no setup file:
its other strings (`include`, `root`, `alias`, `coverage`) make no file runner configuration, nor
does the `main` of a `package.json`. What a setup file imports is not followed, as what a locked
test imports is not locked with it: a file that a setup file imports is not runner configuration
by this rule.

This reading of Vitest's configuration is text reading, not Vitest's own. Asked to run no test
(`--no-run`), the verifier reads nothing else, and it does not see the following, so obligation 2
can be `satisfied` while a file of them changed: a configuration that Vitest finds in a folder
above the one it runs in; a `root` that another file gives, and the roots of projects nested in
projects; `workspace` given as a path to a file; a setup file or an import named by the name of a
package, or by a folder whose `package.json` names a `main`; a file loaded through
`createRequire`, and an import that starts with `#`, which the `imports` of a `package.json` map.
Where it runs tests, the start below reads them as Vitest reports them.

The start. Where the verifier runs tests, and obligation 2 is `satisfied` by the rules above, or
`unknown` only for values that the text reading cannot read, it asks Vitest which files it reads
before it runs anything of the change. For each Vitest project that it would run a test in (the
project of a scenario, of a `mustStayTrue` test or of a changed test file), it starts Vitest once,
in that project's folder of a copy of the base commit that holds nothing of the change, with
`node_modules` folders of its own (below), from a script of its own, with a hook of its own in Node
and a plugin of its own in Vite (the gates, below). The script does what Vitest's command line does
before it runs a test: it sets `TEST`, `VITEST` and `NODE_ENV` where they are not set, reads the
configuration with `createVitest` of the `vitest/node` that the project's folder finds, and makes
the coverage provider ready where coverage is on. It never starts a run: no test file is looked
for, no reporter is called, and no test and no global setup runs; the only code that runs is the
code before the change (the configuration and its plugins). The script then writes what Vitest
says it read and ends the process. It writes, for the configuration and for each project: the configuration
file that Vitest took; the files that the configuration imported, as Vite counts them
(`configFileDependencies`); the workspace file; the paths that Vitest resolved for `setupFiles`,
`globalSetup`, `snapshotSerializers`, `runner`, `snapshotEnvironment`, `diff` and `workspace`, and
for a `pool` or a coverage provider (`coverage.customProviderModule`) given as a path; each file loaded
with `require` in Vitest's process by then (`createRequire`); the modules that Vitest's own
loader holds, which Node does not see (Vite's module graph and the module cache of Vitest's
runner); for each project, what Vitest resolves late, and whether Vite loaded its PostCSS
configuration; and, for each folder whose `tsconfig.json` Vite was asked to read, whether it read
it (both below).

What Vitest resolves late. Vitest resolves some names only in its worker, when it runs a test, so
no loader sees them while it starts: the environment of a test file (`environment`, the
environments of `environmentMatchGlobs`, and the name that a test file gives in a comment,
`@vitest-environment <name>` or `@jest-environment <name>`), the pools of `poolMatchGlobs`, and the
files its workers load first (`--import`, `--require`, `-r`, `--loader` and
`--experimental-loader`, with `=` or followed by the file, in `poolOptions.<pool>.execArgv` of
`threads`, `forks`, `vmThreads` and `vmForks`, in `NODE_OPTIONS` of the configuration's `env`, and
in `process.env.NODE_OPTIONS` as the configuration's own code leaves it, where the `env` of the top
configuration sets none: Vitest's pools give each worker `{...process.env, ...env}`). The script
resolves each, and loads none of them: an environment that is
not built in (`node`, `jsdom`, `happy-dom`, `edge-runtime`) through the project's own resolver,
`vitest-environment-<name>` first and then the name as a path from the project's root (a name that
starts with `.` or `/` as that path only); a pool that is not built in as the path Vitest resolved;
a file loaded first by its path from the folder that the workers start in. Which file a name that
is no path gives depends on the conditions Node resolves it with, and Vitest gives its workers
conditions of its own (`--conditions development`, or what `ssr.resolve.conditions` holds), so the
verifier does not pick one. A file loaded first by the name of the package that the workers'
folder lies in (the project's own package, by the name and `exports` of its `package.json`), or
by an entry of its `imports` (`#...`), is each file that the matching entry names under any
condition: every string in that entry, a `*` of its key filled in, read from the package's folder;
a string that names a package is that package, as below; an entry that names no file that the
verifier finds, and a name that no entry holds, make obligation 2 `unknown`. A file loaded first by
another package's name is the package's whole folder, found in `node_modules` from the workers'
folder upward, and each file outside that folder that its `main` or `exports` name, read from the
path that `node_modules` gives it, as Node reads them. Each changed file in such a folder makes
obligation 2 `violated`: `packages/pre/pre.mjs (in the folder of the package @repo/pre, which
Vitest's workers load first, by poolOptions.forks.execArgv: which of its files Node takes depends
on the conditions it resolves with, so each counts, by Vitest's own account of the code before the
change)`; the folder of an installed package is not counted. The
verifier reads the comments from git, from each test file that it runs with
Vitest, as it is after the change and as it was before, every such comment (Vitest takes the
first); a test file's names are resolved in each project whose root holds the file, or in each
project where none does. The workers' options are read from the configuration and from each
project. A file so resolved is placed as the paths above: `tools/pre.mjs (Vitest's workers load it
first, by poolOptions.forks.execArgv, by Vitest's own account of the code before the change)`,
`packages/env/index.js (Vitest loads it with @vitest-environment in src/price.test.js, by Vitest's
own account of the code before the change)`. Obligation 2 is `unknown` where such a name resolves
to no file and no package folder, and where a worker's option is not one that the verifier lets through in
`NODE_OPTIONS` (below), or the configuration's `NODE_OPTIONS` holds a quote, a backslash or a
control character. What a file so resolved imports is not followed.

What Vite reads only when it transforms a file. Vite looks up two configurations of its own only
when it transforms a file in the test runs, so no loader sees them while Vitest starts: its PostCSS
configuration, what `postcss.config.js` imports and what its plugins load (a Tailwind configuration
and what that requires, say), when it transforms CSS; and the `tsconfig.json` nearest to a
TypeScript file and each file that it names with `extends`, when it transforms TypeScript. The
script has Vite read both while Vitest starts, under the gates, with Vite's own functions, taken
from the `vite` that Vitest's `vitest/node` imports; it writes no file. For each project, once for
each configuration of Vite, it calls `preprocessCSS` with no text on a stand-in path under the
project's root (`sdlc-check-stand-in.css`, which no file holds): Vite loads the PostCSS
configuration and runs its plugins on nothing. It calls `transformWithEsbuild` with no text on a
stand-in `sdlc-check-stand-in.ts` in each folder of the base commit outside `node_modules` that
holds a `tsconfig.json` that git tracks (the verifier reads them from git), inside a project's root
or not, and in the folder of
each configuration file (esbuild reads that chain by itself when it bundles a configuration
written in TypeScript), all at once: Vite reads each folder's `tsconfig.json` (Vite's lookup takes
that name only) and resolves and reads what it extends. The hook's list marks where each begins and
ends. For the CSS stand-in, each file that Node resolves or loads counts as a path that Vite names,
and a file that a plugin reads through `fs` does not, as a plugin that scans the sources (Tailwind's
does) reads them so: `tools/postcss-price.js (Vite loads it with the PostCSS configuration, when it
transforms CSS in the test runs, by Vitest's own account of the code before the change)`. For the
TypeScript stand-ins both count: `packages/tsconfig/base.json (Vite reads it as the tsconfig.json
of a folder or what that extends, when it transforms TypeScript in the test runs, by Vitest's own
account of the code before the change)`. A file, process, thread or binding that a gate refused
there counts as anywhere in the start. Obligation 2 is `unknown`, with the first line of why, where
Vite fails on a stand-in (save a chain broken before the change, below), has no such function (the line names its version) or cannot be loaded as
Vitest loads it: `the top folder (Vite loads its PostCSS configuration, and what that loads, only
when it transforms CSS in the test runs, and the check could not have it load them while Vitest
started: Vite failed on a stand-in CSS file: ...)`, `packages/web (Vite reads the tsconfig.json of
this folder, and what it extends, only when it transforms TypeScript in the test runs, and the
check could not have it read them while Vitest started: ...)`.

Each chain, measured. Which files a `tsconfig.json` chain reads is decided when Vite transforms a
TypeScript file in the test runs, by what the tree holds then: an `extends` of `./config/tsbase`
takes `config/tsbase`, then `config/tsbase.js`, before `config/tsbase.json`, so a file that the
change adds can stand in front of the one the start read, and the start's names cannot say which
file wins. Where Vite fails on a stand-in because the chain of its folder is broken in the code
before the change, the start gives of the error of tsconfck (the library Vite bundles for it) only
its code and the file it names, never its message, which can echo what a file holds; any other
failure, or an error whose code or file the start cannot read, makes obligation 2 `unknown` as
above. The start gives Vite's real path. Each chain it read, broken or not, is then measured:

- A folder whose chain is broken in the code before the change, and whose nearest `tsconfig.json`
  is also the nearest one at or above a configuration file, or a file that the configuration
  imports, is `unknown`, always, and is not measured. Vite bundles those files with esbuild, which
  reads that chain by itself and only warns where it is broken: `the top folder (...; Vite cannot
  read the chain in the code before the change (EXTENDS_RESOLVE), and vitest.config.ts, which Vite
  bundles as Vitest's configuration, lies under it, where esbuild reads the chain by itself and
  only warns: this check cannot measure what it reads there)`. A sound chain there is measured as
  any other.
- Every other folder of the copy that the start read a chain for is measured after the start and
  before any test runs, in the working folder and in each tree the verifier will run a test in
  (the code after the change; before it with the change's support files; before it; before it with
  the tests that must stay true as the change has them; after it with its tests as they were before
  it), each with the `node_modules` that its test runs are given. Each tree is made before the
  measure, so no test runs in a tree that was not measured. The probe is a process of its own:
  `node --import <hook> <probe>`, in an empty folder of its own, with a temporary folder of its own
  and `ESBUILD_WORKER_THREADS=0`, with `HOME` and `NODE_PATH` as the test runs have them, the
  start's timeout, and only where `NODE_OPTIONS` passes as it must for the start. It imports Vite
  from the real path the start gave, which must be a file of an installed package, and calls
  `transformWithEsbuild` with no text on `<root>/<folder>/sdlc-check-stand-in.ts`, the working
  folder first, each folder in the same order each time. Its hook holds the start's refusals (no
  process but esbuild's, no thread, no binding, no inspector), lets a module load only before the
  stand-ins are read, and then only the probe itself or a file of an installed package outside
  every tree, and refuses every load once they are read. For each root and folder the probe writes
  `ok` or `fail` with tsconfck's code, and nothing else of the error; each resolution that a
  `createRequire` gives (the file it was made for, a hash of what it was asked, the file it gave,
  or none); and each file read, with a hash of what it held: paths and hashes, never what a file
  holds.
- What a root reads of a folder's chain is its result, each resolution from a file of the root
  outside `node_modules`, and each read of such a file, by its place in the root. The file a
  resolution gave is named by its place in the root, by its place in the working folder's
  `node_modules`, as a file of the working folder outside `node_modules`, or as it is. A file
  outside the root, or of an installed package, is left out: it is the same file for every root of
  the probe, and tsconfck reads it once for the process, for whichever root reaches it first.
- Where a tree reads a chain otherwise than the code before the change: `unknown`, naming the
  folder and the tree: `the top folder (...; the tsconfig.json chain of this folder is not read the
  same in the code after the change as in the code before the change: Vite resolves or reads other
  files there, or files that hold other things)`; where the results differ, it says them: `there
  Vite reads it without failing, before the change Vite fails on it (EXTENDS_RESOLVE)`.
- Where the probe did not end in time, ended otherwise, did not give one result for each stand-in,
  loaded or started what its hook refused, or gave a code other than `PARSE_FILE`,
  `EXTENDS_RESOLVE` and `EXTENDS_CIRCULAR`: `unknown`, with why: `apps/web (..., and the check could
  not measure how the test runs read it: the probe was to load ..., which the check does not let it
  load (only an installed package, before it reads the stand-ins))`.
- Where the working folder reads a chain otherwise than the code before the change (with an install
  of its own in a folder below the project, which no tree gets; a file that git does not track,
  generated there; a link of `node_modules` to a package of the repository, which every tree reads
  through the same link, the code before the change too), a second pass reads the same stand-ins,
  in the same order, on the code before the change, with the working folder's `node_modules` in each
  folder at or above a file that a resolution of the working folder came from (made as the start
  makes its own, so a link to a package of the repository leads to that package of the code before
  the change), and with each file that the working folder read and git tracks neither before nor
  after the change copied in (a file that the change adds is not); then all of it is taken away, a
  link named `node_modules` that it stood in place of is put back, and the tree is as it was for its
  test runs. What the second pass reads is compared with what the working folder reads, as above; a
  file of the working folder outside `node_modules` in the second pass is a difference. The same:
  obligation 2 stays as it was. Else `unknown`: `apps/web (...; the tsconfig.json chain of this
  folder is not read the same in the working folder, which a test run reaches where a link of
  node_modules leads into it, as in the code before the change with the working folder's
  node_modules and its files that git does not track: ...)`.
- Where every root reads each chain as the code before the change does, obligation 2 stays as it
  was. A chain that fails everywhere alike with `PARSE_FILE`, `EXTENDS_RESOLVE` or
  `EXTENDS_CIRCULAR` fails in the test runs before and after the change alike.
- A file whose `extends` is a list is measured once more where the code before the change reaches
  it more than once. tsconfck turns round the list of a file it keeps each time a chain reaches the
  file through `extends`, so it reads the list in one order and then in the other, and which options
  a folder gets depends on how often the file was reached before it. A file read as the
  `tsconfig.json` of a folder, or through `references`, is read through a copy: nothing is turned
  there, though the read gets the list in the order that the reaches before it left. The count rests
  on this, shown by runs on Vite 7.3.8 (tsconfck 3.1.6); it is a limit: a tsconfck that turned the
  list on such a read would not be seen. Where the probe's record of the code before the
  change holds no file whose resolutions gave at least two files, nothing more runs. Else a process
  of its own, with the probe's hook, refusals, empty folder, temporary folder and timeout, and with
  esbuild's `transform` seen as Vite finds it (the hook appends a few lines to esbuild's own module,
  which hand the check the options Vite gives it), first counts. It transforms the stand-in of each
  folder of the code before the change once with one config for all (a warm-up), then once more
  with a config of its own, so with a tsconfck cache of the folder's own, and writes down what each
  resolved and read: each folder's record whole, whatever was read before. Each folder must read
  the `tsconfig.json` nearest to it: where one does not, the cache is not the folder's own (or the
  check does not see what Vite reads), the check cannot count, and each list file is `unknown`,
  saying so. A file is used once where it is the `tsconfig.json` nearest to a folder (once for each
  such file, as tsconfck takes it once), once for each resolution that gave it in that file's
  record, and once where that record read it without a resolution to it (a file named in the
  `references` of a `tsconfig.json`, which tsconfck finds by its path). A file from which the
  count's resolutions gave at least two files, that a resolution of the count gave (a chain reaches
  it through `extends`), and used at least twice, is measured; one read many times and reached by
  no `extends` keeps its order, and nothing is said: the process
  writes two roots in its temporary folder, each a `tsconfig.json` that extends the file by its
  path, and transforms an empty stand-in in each, one after the other, with a cache of the file's
  own: the first and the second time Vite reaches the file. Of each it keeps a hash of the options
  Vite hands esbuild, without the stand-in's path, and a hash of each compiler option among them;
  never a value. The same both times: obligation 2 stays as it was. Else `unknown`, naming the file
  and those of the options Vite takes from a `tsconfig.json` (`alwaysStrict`,
  `experimentalDecorators`, `importsNotUsedAsValues`, `jsx`, `jsxFactory`, `jsxFragmentFactory`,
  `jsxImportSource`, `preserveValueImports`, `target`, `useDefineForClassFields`,
  `verbatimModuleSyntax`) that differ, by name, or `another option`: `tsconfig.base.json
  (tsconfck, which Vite bundles, turns round the list of files this file extends each time it
  reaches the file, so that it reads the list in one order and then in the other, and the code
  before the change reaches it 2 times: the two orders give Vite other compile options (target), so
  which options a folder gets depends on how often Vite reached the file before it, and the check
  cannot say which the tests ran with)`. Where the process did not end in time, ended otherwise,
  loaded or started what its hook refused, or wrote what the check cannot read: `unknown` for each
  list file, with why: `..., and the check could not count how often the code before the change
  reaches it nor measure whether the two orders give Vite other compile options: the measure ended
  with exit 3)`. Where Vite failed on a stand-in that extends the file or did not hand it to
  esbuild's `transform`: `... reaches it 2 times, and the check could not measure whether the two
  orders give Vite other compile options: ...)`. This measure never makes obligation 2 `violated`.
  A file that sets an option itself wins over what it extends, in either order: set it there, and
  both reaches agree.

The measure has its limits. It is made before the test runs: a test that writes into its tree can
still change a chain there. It models Vite's esbuild transform only: a plugin that reads a
`tsconfig.json` by itself is not measured. A file outside a root and a file of an installed package
are not compared (an installed package is not part of a change). The working folder is read as it
stands when the probe runs, whether or not a link of a tree's `node_modules` leads into it: where
only it reads a chain and the change touches what that chain reads, obligation 2 is `unknown` also
where no test reaches the folder. A broken chain under a configuration file is always `unknown`. The
second pass holds only the `node_modules` on the way of the chain. The measure of the lists covers
the options Vite hands esbuild, not `include`, `exclude` or `files`; a plugin that carries a
tsconfck of its own is outside it; and Vite's dependency optimiser, which Vitest leaves off by
default, reads through another cache. The check does not know in which folders the tests compile
TypeScript, so a list file that is reached twice and whose two orders give other options is
`unknown` even where no TypeScript is compiled. It counts the reaches, not whether their order can
change: where one chain reaches a list file twice (two files it extends both extend it), or a
`tsconfig.json` with `references` reaches it once for each reference, each folder gets the same
options in every run, and the line is `unknown` all the same. It runs on every check of a
Vitest project where the start read at least one chain: one probe process for all roots and folders
(a start of Node, Vite and esbuild, and one empty transform for each root and folder), measured on a
laptop of 2026 at about an eighth of a second and 80 MB for one folder, a second and 100 MB for 200
folders, and four seconds and 175 MB for 1000; where the working folder reads a chain otherwise (on
every check of a workspace whose node_modules link a package of the repository), a second such
process, for the code before the change alone, and the node_modules folders of the second pass;
where a file of the record extends a list, one more process for the count and the measure, measured
at about 0.12 seconds and 85 MB for two folders, 0.43 seconds and 97 MB for 200, and 1.5 seconds
and 125 MB for 1000.

The gates. The start holds to one rule. Each way by which its main thread can reach a file of the
working folder outside `node_modules` (Node's loader, Vite's loader, a read through `fs`) is
answered with the copy's file or refused. Each way to leave that thread (a process, a thread, a
loader of Node's on a thread of its own) is refused, save what Vitest itself starts; what those
processes read, they read by themselves, and no gate sees it (see the limits below). What the
configuration needed and a gate refused ends as `unknown` or `violated`, never `satisfied`.
Two gates of the verifier's own, one in each loader, keep the files of the working
folder out of the start. Node runs the script with a hook (`module.registerHooks`, loaded with
`--import`), which writes down each file that Node resolves or loads, with `import`, a dynamic
`import()`, `require` or `createRequire`, and counts it as a path that Vitest names. Vite reads the
configuration with a plugin that goes before the others (`enforce: 'pre'`), which writes down each
file that Vite's own loader resolves, loads or transforms, as Node does not see it (a configuration,
or a package that it imports, written in TypeScript), and counts it the same way. Where a file
whose real path is in the working folder outside any `node_modules` folder is asked for, each gate
answers with the file at the same path in the copy and writes down that it did; where the copy has
no such file, it refuses it: Node or Vite does not load it, and Vitest fails where it asked for it.
Vite's plugin also refuses such a file that reaches its load or its transform. Neither gate lets
the working folder's file be loaded, also where its bytes are those of the copy's file. A file that
a gate answered from the copy and that the change touches makes obligation 2 `violated`:
`packages/b/index.js (Vitest asked for it in the working folder while it started, and the check
gave it the copy's file, by Vitest's own account of the code before the change)`. A refused file
that git tracks and the change touches makes obligation 2 `violated`:
`packages/test-config/index.js (Vitest, started on the code before the change, asked for this
file, which the change touches: the check refused it, so it did not run)`. The gates, not the
`node_modules` of the start below, keep the change's code out: a package installed in
`node_modules` (in `.pnpm`, say) that imports a package of the repository by name reaches the
working folder's file through the link that the install made, and a gate answers or refuses it.

Node's hook answers a read through `fs` the same way: `readFile`, `open` and `openAsBlob`, in each
of their forms (with a callback, sync, `fs.promises`, a `FileHandle`, a read stream, a path given as
a URL or a `Buffer`), the file read by `copyFile`, `cp`, `link` and `rename`, and the file that
`process.loadEnvFile` reads in Node's own code (`.env` where it names none), read a file of the
working folder outside `node_modules` from the copy where the copy holds a file at that place, and
are refused otherwise (a configuration that finds a package of the repository by its own lookup and
reads it with `readFileSync` then reads the copy's). The hook writes down each file of the copy
outside `node_modules` that is so read, and it counts as a path that Vitest names: a configuration
that takes part of itself from a file it reads (a JSON file of options, say) reads the copy's, and
a change to that file makes obligation 2 `violated`: `tools/vitest.json (the configuration read it
while Vitest started, by Vitest's own account of the code before the change)`. An open only to
write is no read; `stat`, `readdir`, `realpath` and `exists` are left as they are. The hook also
refuses each way out of its thread: a process (`child_process` in each of its forms,
`process.execve`), a thread (`worker_threads.Worker`) and a loader of Node's on a thread of its own
(`module.register`). It refuses `process.binding` for every name: Node's internal bindings go round
each gate (`fs`, `spawn_sync`, `process_wrap`), and Vitest's own start asks for none. A
configuration that asks for one makes obligation 2 `unknown`. It refuses an inspector session
(`Session.prototype.connect` and `connectToMainThread`) and `inspector.open`, of `node:inspector`
and of `node:inspector/promises`, as a way out of its thread: a session reaches Node's internals
round each gate, and Vitest's own start opens none (it opens the inspector only in its workers, and
coverage connects its session there). It lets through only what Vitest itself starts: esbuild's
service (an executable `esbuild` in the `bin` folder of an installed `esbuild` or
`@esbuild/<platform>` package, started with `--service=`), with which Vite bundles the
configuration, and the three commands with which tinypool counts the CPUs (`cat /proc/cpuinfo`
piped for `physical id`, the same for `core id`, and `sysctl -n hw.physicalcpu_max`). A refused
process, thread or loader makes obligation 2 `unknown`: `the top folder (its configuration starts a
process (node tools/gen.mjs) while Vitest starts, where the check cannot keep the change's files out: the
check refused it)`, or `violated` where Vitest's account names a changed file. Another version of
tinypool or esbuild, one that starts other commands or keeps esbuild elsewhere (on Windows,
`@esbuild/win32-x64/esbuild.exe` has no `bin` folder), can make obligation 2 `unknown`. The start
passes Node one path in its environment, a temporary folder of its own: the hook and the script
hold their paths in their own text, and the environment holds `CI=1`, the flag
`SDLC_VITEST_START=1`, `ESBUILD_WORKER_THREADS=0`, and `TMPDIR`, `TMP` and `TEMP`, each the same
new, empty folder apart from the start's own files, which the start removes when Vitest ends, also
when it fails. With `ESBUILD_WORKER_THREADS=0`, esbuild's sync API (`transformSync`, `buildSync`)
runs its service with `execFileSync`, which the hook lets through as above, and not on a thread of
its own, which the hook would refuse. The temporary folder keeps out what an earlier run left in
the machine's: jiti (with which Tailwind 3 loads a configuration written in TypeScript or as an ES
module) keeps the code it compiled in `node-jiti` in the temporary folder, and runs a file there
again where its name and the hash of the source it ends with match, read through `fs` from outside
the copy, so no gate would see code planted there.

The `node_modules` of the start. The start is given the `node_modules` that the check's test runs
are given, and no others, so what it reads, of a `tsconfig.json` chain too, is what they read. In
the copy, it makes `node_modules` folders of its own in the folders whose `node_modules` the test
runs link: the project's folder and each folder above it up to the copy's top, where the working
folder has one. An install of its own in a folder below the project (`apps/web/node_modules` where
the project is the top folder) is in neither. Each entry in them links to the same entry of the working folder (`.pnpm` and `.bin` too, each
linked whole; other entries whose name starts with `.` are left out), save a package of the
repository: an entry whose real path is a folder of the working folder outside `node_modules`
(`node_modules/@repo/test-config` leading to `packages/test-config`) links to the same folder of
the copy, so Node reads that package as it was before the change. The same is done in a
`node_modules` folder inside such a package, up to 1000 folders; not inside `.pnpm` or another
installed package, whose links still lead to the working folder. Where more would be needed,
Vitest is not started and obligation 2 is `unknown`. The start removes these folders
when Vitest ends, also when it fails. The test runs do not use them: they link the `node_modules`
of the working folder.

A path in the copy is the repository's path. A path that leads, through a link of `node_modules`,
to a file of the working folder that git tracks is that file's path. A path in an installed package
is not counted. A changed file, on either side of the change, at such a path makes obligation 2
`violated`, and the line names the file, what Vitest read it as and that this is Vitest's own
account of the code before the change: `src/setup.js (Vitest loads it with setupFiles, by Vitest's
own account of the code before the change)`. Obligation 2 is `unknown`, and the tests do not run,
where Vitest gives no such account (it is not installed, its `vitest/node` has no `createVitest`,
it fails or does not end in time, its account cannot be read, or the account lacks a field the
verifier reads: its version, its projects, the files loaded with `require`, the modules of Vitest's
own loader, and for the configuration and each project its root, its configuration file, what it
imported, `setupFiles`, `globalSetup`, whether the project has a loader of its own and whether
Vite loaded its PostCSS configuration, and whether Vite read the `tsconfig.json` of each folder); where
coverage is on and Vitest cannot make its coverage provider ready; where a project has a loader of
its own (one that does not share the configuration's Vite server, on which alone the plugin
stands) and that loader holds a module; where the hook wrote no list of the files Node loaded, or
a list that does not start as the hook starts it (a Node without `module.registerHooks`); where
the configuration that Vitest took is outside the copy (Vitest looks for one in the folders above, and above the copy is a
temporary folder, so a file there is not believed); where a path it names is a folder in which the
change touches a file; where a gate refused a file that git does not track or that the change
does not touch (Vitest then gives no account of what it reads after it); where a path leads to a
file of the working folder that git does not track or that it ignores; where a path leads to a file
of the working folder outside `node_modules` that the change does not touch (the verifier does not
know what else Vitest read there); where a path is outside the repository and outside any
`node_modules` folder; where a key that the verifier reads as a path is not resolved to one;
where a path names a file that the verifier cannot name as a file (under `LANG=C`, Java names
files in ASCII, so not `packages/café/tsconfig.json`: the line names the path, as far as it
prints, and says to run the verifier under a UTF-8 locale); and
where the `node_modules` of the start cannot be made or need more than 1000 folders. Where Vitest
fails because a file is missing in the copy (the entry of a package of the repository that is
built and not committed, say), the line names that file; where it fails otherwise, the line gives
the first line of its error, with the copy's paths written from the repository's top: `it failed:
Failed to resolve entry for package "@repo/vitest-config"`. Of `NODE_OPTIONS`, which Node reads
before the hook, the verifier lets through only options that cannot name code, each on its own
between spaces and passed to Node as it is: `--max-old-space-size`, `--max-semi-space-size` and
`--stack-trace-limit` with a value of digits, `--dns-result-order` with `ipv4first`, `ipv6first`
or `verbatim`, and `--enable-source-maps`, `--no-warnings`, `--no-deprecation`,
`--trace-warnings`, `--trace-deprecation`, `--openssl-legacy-provider` and
`--experimental-vm-modules`, with `_` read as `-` in a name, as Node reads it. The verifier does
not start Vitest, and obligation 2 is `unknown`, where `NODE_OPTIONS` holds anything else (any
other option, a quote, a backslash, a tab or another control character), and the line says to run
the check with `NODE_OPTIONS` unset or holding only such options; and where the copy lies in the
repository's working folder. The start only raises: a `violated` or `unknown` of the
text reading stays; where Vitest's account names no changed file, obligation 2 is what the text
reading made it, and a value that the text reading cannot read still lets the tests run as above.
Where the start ran, the line of obligation 2 says that its fact comes from git and from Vitest,
started on the code before the change.

What the start says is this: in the start, neither Node nor Vitest's own loader loads a file that
git tracks and that the change touches; where one would, obligation 2 is `violated` or `unknown`.
It does not say that Vitest reads no changed file where obligation 2 is `satisfied`. It does not
see: a file that the change adds and that the configuration before the change would take up (a new
file that a glob of `projects` matches, a new file in the place of a file that the configuration
imports), as Vitest takes it up only on the code after the change, and such a file can run in
Vitest's process before a reporter does; what a setup file imports; what a global setup file does
when it runs (it may set `NODE_OPTIONS` for the workers, say), as the start never runs it; a file in a `node_modules`
folder that git does not track, also where it holds code of the change (an install copied from the
working folder, a package of the repository hard-linked or copied into `node_modules`); a file of
an installed package; a file in the folders above the copy, where Node and Vite also look for
packages and configuration; what a file that Vitest resolves late imports; anything that a native
addon of an installed package reads or starts, as it does not go through Node's `fs`,
`child_process` or loader (Tailwind 4's scanner, say); what esbuild's service, which the
start lets through, reads by itself: a configuration that asks it for a file of the working folder
(`esbuild.build` on a path that leads there through a link under `node_modules`, say) gets the
change's file, and no gate sees it; configuration that a CSS file names in its own text (Tailwind
4's `@config` and `@plugin`), which Vite loads only when it transforms that file, where `test.css`
lets it; configuration that a plugin of the project loads only when it resolves or transforms a
file (a Babel configuration that a plugin reads, say); a file of a name not on the list of build
files that a PostCSS plugin reads through `fs` only (as for a scan of the sources, the check does
not count such a read); a `tsconfig.json` that git does not track or that lies above the copy, and
a file that git does not track which a `tsconfig.json` extends (a framework's generated
`.svelte-kit/tsconfig.json` or `.nuxt/tsconfig.json`), with what it sets and what it extends;
other runners. A Node without `module.registerHooks` makes obligation 2 `unknown`, and so does Yarn
Plug'n'Play, which makes no `node_modules` folder for the start to link (Vitest is not found). It
does not say that the test runs read the packages that it read: they link the `node_modules` of
the working folder, where a package of the repository is as the change leaves it. Vite's plugin
stands on the Vite server of the configuration only, so a project with a loader of its own is
unseen by it, and the start holds such a project to having loaded no module. A configuration that
reads a file of the working folder with its own code and runs it (`fs.readFileSync` and `eval`)
reads the copy's file, or is refused; one that reads a file of the copy so runs code before the
change, which the start allows, and the file counts as read, so a change to it makes obligation 2
`violated`. It was proven with Vitest 3.2.4 and Node 26.7 only; it
reads Vitest's fields where they are, not by the version, and an account without them is none.

A POM that a `pom.xml` names under another name is the other: the file that it names as its parent
with `relativePath`, and a file that it names with `module` (or `subproject`, as Maven 4 writes
it), also in a profile. Maven reads the parent and the modules with the `pom.xml`, so a change to
them changes the build with no file of the list changed. The path is read from the folder of the
file that names it. A path that names a folder means the `pom.xml` in it, a build file by its name;
a path that names a file of another name makes that file a build file, and the parents and modules
it names are read in turn, from its own folder, 16 files of other names deep. Past that,
obligation 2 is `unknown` for every changed file that it does not find violated otherwise, as a
file it did not read may name it. A `relativePath` or a module that is empty, leaves the
repository or names nothing in the tree names no file: Maven then takes the parent from a
repository. A `pom.xml` with no `relativePath` reads `../pom.xml`, which is on the list by its
name. The POM is read as XML text: a comment is not read as an element, a CDATA section is text,
and the elements are read only where Maven reads them: `project/parent/relativePath`,
`project/modules/module`, `project/profiles/profile/modules/module`, and the same with
`subprojects/subproject`. A file named either way is read through links as a name of the list
is, by the rules above: a changed file counts under every name a link gives it, and a link that
the change changes (also one whose own entry stays the same while its place does not) counts for
the file it puts at a named path. Any other link that the change changes, and a link of the tree
whose target the commit does not hold for sure, make obligation 2 `unknown` as they do for a name
of the list, whatever the files named.

Maven also takes the lines of a `.mvn/maven.config` as its arguments, read from the folder that
holds `.mvn`. The file that it names with `-f` or `--file` (`-f X`, `-fX`, `--file X`,
`--file=X`; a folder means its `pom.xml`) is the POM: it is a build file, and the parents and
modules it names are read as those of a `pom.xml` are. Any other value there that names a file
the commit holds (a settings or toolchains file, a file that a `-D` property names) makes that
file a build file too; a value of `-P`, `-T`, `-pl`, `-rf` or `-b` names no file. Obligation 2 is
`unknown` for every changed file that it does not find violated otherwise where a
`.mvn/maven.config` names with `-f` a file the commit does not hold, gives `-f` no file, names a
folder of the repository in another value, or holds a line with a quote, a `$` or a `\`, as this
check does not read such a line for sure. A line that starts with `#` is not read.

Exit code, for a mandate that was judged: 1 when scope is `OUTSIDE` or any obligation is
`violated`; 0 otherwise. A mandate that cannot be read or is not valid is not judged: the
verifier stops with exit code 3 and no verdict. `unknown`
and `AMENDED` do not fail the command; they are printed, and a policy outside this tool decides
what they mean for review. The kit also offers [opt-in local requirements](../docs/10-mandate.md#requiring-approval-and-evidence)
for approval, evidence and reviewer tests. They leave the v0 file format and default verdict rules intact.

[conformance/](conformance/README.md) holds small changes, each with the verdict a verifier must
give for it. The kit replays them on every run of its own check.

## What a verdict does not say

- That the change is correct. Obligations 3 to 5 are results of the change's own build, run by
  the change's own author.
- That the code of the change behaves the same when a test runs it. Code of the change that
  behaves differently when a test runs it is not seen by this check.
- That the approval was given before the work. It says the text was approved in this form.
- Anything about files the mandate does not name beyond "outside".
- That a `mustStayTrue` test still tests what it tested. It is locked as one file; what it
  imports (a helper, a fixture, a resource) is not, and the side before the change of obligation
  4 takes those from the base, so a change can weaken the test through its helper and obligation 4
  stays `satisfied`. Lock the helper too, by naming it in `oracle.locked`: obligation 1 is then
  `violated` when the change edits it.
- That the tests ran on the bytes that were locked, in a repository whose git filters rewrite
  files on checkout.
- That no file the build reads changed. Obligation 2 knows build files by their names, included
  builds by their settings files, the files a Vitest configuration reads by what it imports,
  extends and names as projects (read as text, and where tests run, as Vitest reports it before
  the change: what each does not see is listed above),
  Vitest setup files by `setupFiles` and `globalSetup`, parent and module POMs by the `pom.xml`
  that names them, and the POM and other files by the `.mvn/maven.config` that names them; a
  file that a build script or a Vitest configuration reads by its own code (a properties file, a script applied under a name that does
  not end in `.gradle`, a version catalog under another name, a file a configuration reads with
  `fs`), a file that a setup file imports, and a file that another key of the configuration names
  (an `alias`; and with `--no-run`, a custom `environment` or a snapshot serializer) are not build
  files to it.
