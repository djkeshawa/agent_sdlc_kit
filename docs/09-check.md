# 9. `sdlc check`: the change in front of you

This page describes the full CLI. The [standalone pilot](../packaging/pilot/START.md)
uses the same test observations with its own local reporting policy. In particular,
a passing boundary test beside a test that catches the change is advisory in the pilot.
The standard check and mandate keep the stricter rule below.

`sdlc check` needs no configuration, no account and no tracker. It works in any git repository,
with or without the rest of the kit, and it writes nothing to your working tree or index (but for what
Vitest and your tests write into the ignored `node_modules`: see [Which tests it can run](#which-tests-it-can-run)).

It answers one question about the change you (or your agent) just made: **would its own tests
notice if the change were missing?**

```bash
sdlc check
```

From a repository that has the kit installed, the same command is
`java .agent/Sdlc.java check`. Where the team keeps [proven lessons](13-lessons.md), the check
also names a place that repeats a corrected mistake. That never changes its result.

The same question about bugs your project fixed long ago is `sdlc bugs`: see [the small start](14-small-start.md).

## Which edits can disappear?

Use `--isolate` on a trusted local change that fixes more than one behavior. The ordinary
check removes the entire patch. Isolation restores one contiguous edit to its old text,
leaving the other fixes and the candidate tests in place. Each attempt starts from a
fresh temporary copy. No plan, external files or new dependencies are required.

```sh
sdlc check --base HEAD --isolate
# With separate tests supplied by a reviewer
sdlc check --base HEAD --isolate --acceptance ../review-tests
```

Suppose the patch makes standard shipping free at 50 and always charges for express.
A test exercises only standard shipping at 50. A reviewer also checks express at 60.
For example, the second command can show

```text
ISOLATE | DETECTED | shipping.js:1 | shipping.test.js # threshold | 2 runs
ISOLATE | SURVIVED | shipping.js:3 | Tests still passed in 2 runs
REVIEWER | DETECTED | shipping.js:3 | express.test.js # expressFee | 2 runs
```

The reviewer caught a gap in the patch's tests. Keep the reviewer test separate. Add
a regression test for the express rule to the project and run again. Look for
`ISOLATE | DETECTED` at line 3. If a refactor survives, check whether the original and
new code are meant to behave identically before adding a test.

| Observation | How to read it |
| --- | --- |
| DETECTED | The same previously passing cases failed by a recognized assertion on each attempt. The row names one and counts any others. Inspect the assertion to confirm the reason. |
| SURVIVED | The observed cases still passed with that edit undone. A missing assertion, redundant fix or equivalent implementation can all explain this. |
| INCONCLUSIVE | A clean comparison was unavailable. Check compilation, setup, missing or duplicate cases, skips, retries, errors, timeouts and inconsistent results. Dependent edits may need to stay together. |

### Linked edits

Changing a helper and its caller can make either single reversion fail before
an assertion runs. Try `sdlc check --base HEAD --isolate --linked` locally.
The original four slots, observations and exit code stay intact. Look for
a separate `LINKED` row with two locations and a possible shared name.
A detection there applies only to undoing both together. Check the assertion
against the requirement. It cannot say which edit mattered.

The extra pass considers the first eight edits per eligible file. At least one
member must have been individually inconclusive. The other may be inconclusive
or unsampled. A decisive single result excludes that edit. It tries up to four
pairs in file and source order. It looks for a Java method with an explicit
visibility or `static` modifier, a JS function or an assigned arrow, and a
call in another edit of that file. It skips a declaration block if its
helpers have calls in several different edits in that window. This is a
name match. Overloads, shadowing, ambiguous literals and changes across files can
produce false matches or misses. No match says nothing about independence.

Every trial starts from the candidate with only those two ranges restored. The
changed tests must give the same answer twice. With `--runs 1`, joint trials
are skipped. Reviewer tests still apply to individual survivors only. The extra
rows never satisfy a gate. Isolation also shows up to four distinct baseline
hints when a build names a missing declaration or a standalone driver fails
with a recognized runtime error. This includes new APIs with no eligible edits.
If a test uses a method introduced by the patch, the baseline will lack
that method. A missing symbol after undoing one edit can instead mean that
the declaration and caller need to change together. When assertions mix
with runtime errors, reproduce the first error on its own before trusting a
failure count. The report keeps the result inconclusive in both cases.

**Scope and cost**

- The first eight eligible modified sources in Git order contribute up to four edits
  total. Take one per file before a second from any file. A zero-context Git diff
  defines the edits. New files, deleted files and permission-only changes take
  no slots. The sample count covers readable files only.
- A replacement of two to four lines can split into separate attempts when each
  line keeps a distinct assignment target or function header in the same position.
  The check masks comments and literals before matching. Ambiguous blocks stay
  together. For example, replacing a constant with a comment and inlining its
  value on the next line gives one result for both lines. Locations use candidate
  line numbers. `after-0` denotes a deletion before line 1.
- Sources follow the [known fault](#requirement-plans) path rules, plus configured
  test exclusions. Each side must be regular UTF-8 text up to 256 KiB. No links
  inside the checkout. Root Java sources need standalone Java tests.
- The comparison reuses clean candidate observations. It runs supported added or
  modified Java tests for Java edits and JS/TS tests for JS/TS edits. It compares
  the suite and case names in each file. With `--standalone`, each file is one case.
  Unsupported tests, other languages and unchanged tests provide no evidence here.
- Each edit gets two attempts, one with `--runs 1`. An inconclusive attempt stops
  that comparison. Extra runner calls use the local timeout capped at 120 seconds.
  This is per build or process, so large projects can take longer. With independent
  Maven, Jest or standalone tests, `--parallel` can overlap the before/after builds and
  try two edits at once. Gradle, Vitest and the reviewer comparison stay sequential.
  Ensure concurrent runs can safely share caches and external resources.
- When acceptance and any plan pass, the saved reviewer tests run in their own fresh
  copies only for edits the patch tests let survive. They can add up to two more
  attempts per survivor. Reviewer rows never give credit to the patch tests or
  satisfy a known-fault requirement. A failing acceptance result still fails the check.
- Isolation is advisory. It leaves the exit code and existing evidence rules intact.
  It cannot show an entirely missing requirement, prove correctness or separate
  changes within an edit. Builds run as you and may use shared resources. Keep the
  full suite and human review. Use a local executing check outside mandate, report,
  history and hook modes.

[Reproduce the Java and Node comparison](experiments/isolate.md) with a baseline build.

## Standalone tests in a trusted local project

In a flat project use `sdlc check --base HEAD --standalone` or
`java -jar sdlc-pilot.jar check HEAD --standalone`. The usual runners keep priority.
The extra runner skips trees with links, Maven, Gradle, Node package or Java module manifests.
It runs project code with your permissions.

- Root `*Test.java` files need a matching class in the default package with
  `public static void main(String[] args)`. The project JDK (JAVA_HOME or PATH) compiles
  the driver and referenced sources with `javac -proc:none` into a fresh directory
  and runs with `java -ea`.
- Root `*.test.cjs` scripts must require Node's built-in assert module. The runner executes
  the file directly using node on PATH and uses no package script.

Each whole file produces one observation. A recognizable uncaught assertion pointing to
the test before the change and a clean exit afterwards can show sensitivity. Compilation
failures, timeouts, other exits and unfamiliar traces leave replay inconclusive. Output is
trusted, and a clean exit cannot show which assertions ran. The runner measures the whole
file, with no case-level results or line coverage. The option requires a local executing
check. Scan, doctor, no-run, PR, landed, history and stop-hook modes reject it. A mandate
requires current approval and an in-scope change.

## Independent acceptance tests

A reviewer can add a requirement check without changing the patch or its regression evidence.
For example, if standard shipping becomes free at 50 and express must always be charged, place a
test in `../review-tests/express.test.js` that checks express at 50 and 70. For Java, use a path
like `../review-tests/src/test/java/demo/ExpressTest.java`. Keep only the tests for this project
in the directory. Use the same imports and package as in the project.

```sh
sdlc check --base HEAD --acceptance ../review-tests
```

The verifier reads the external files before the build starts. It adds them to a fresh temporary
copy of the candidate and runs them once using the project's test runners. They cannot supply
before/after evidence or replace an existing file. The directory must be separate from the
repository, contain only regular supported tests and their directories, and have no links.
The directory itself must not be a link, and the way to it must not pass a link inside the
repository. A link in a folder above it (`/tmp` on macOS, a `~/work` link to another disk) is fine.
The limits are 1,024 entries and 10 MB of content. Use normal test names. An empty directory,
unsupported file or collision is a usage error. An acceptance failure, missing result, skipped
test or retry prevents a passing decision. The acceptance result never clears an earlier failure.
With `--mandate`, checks that prevent project execution also prevent acceptance testing.

This provides independent **test authorship**. The project still runs its own build with your
permissions and can see these tests. Use trusted checkouts and tests. Keep normal CI and human
review. A passing sample cannot prove that every requirement is covered.

### Requirement plans

With `--acceptance`, add `--review-plan ../review.json` to a local check. Save the UTF-8 JSON file
outside both the checkout and the reviewer test directory. For example, a reviewer with a Jest
test named `express still costs extra` in `../review-tests/express.test.js` can use this plan.

```json
{
  "version": 1,
  "requirements": {
    "SHIP-402": {
      "file": "express.test.js",
      "case": "express still costs extra",
      "knownFault": {
        "file": "src/shipping.js",
        "find": "kind === 'express'",
        "replace": "kind === 'standard'"
      },
      "medianBudgetMs": 10000
    }
  }
}
```

Only `file` is required within an entry. It must exactly match a loaded reviewer path with
forward slashes. Omit `case` to select the entire file. Case names follow mandate conventions.
Use the reported test name or its unambiguous short name. For Java, a method selection includes
its parameterized invocations. With `--standalone`, omit `case` for files owned by
the whole-file runner. It rejects all named selections, including `"whole file"`.
Requirement IDs start with an uppercase letter and use
uppercase letters, digits and hyphen-delimited parts, up to 48 characters.

The verifier snapshots both inputs before the project's tests start. It rejects a plan file
that is a link or that really lies in the repository (also when a link leads there), unknown or duplicate keys, unsupported versions, unloaded files and unsafe paths. Plans are
limited to 64 KiB and 32 requirements. A requirement reports PASS, FAIL or INCOMPLETE from
observed candidate results. Skips, retries, ambiguous or missing results cannot pass. All
acceptance files still run and any original finding still applies.

- A known fault replaces one exact UTF-8 literal in a regular project source in a fresh checkout
  from the candidate snapshot. It requires exactly one match. The path must use letters, digits,
  underscores, periods, slashes or hyphens, with no hidden or traversal components and no link
  below the root of the checkout (a link above it does not count). Java sources
  must be under `src/main/java/`. For a root standalone Java reviewer test, a root Java
  source is also allowed. JavaScript and TypeScript source extensions are supported.
  Tests and test helpers (as the check and the runners name them) are excluded, and so are
  `module-info.java` and `package-info.java`. Below `src/main/java/` any package or class name
  counts (`config/Limits.java`, `Latest.java`, `AppConfig.java`); dependency and generated
  folders (`node_modules`, `target`, `build`, `dist`, ...) before it do not. A JavaScript or
  TypeScript file is excluded in such a folder, in `scripts/` or `config/`, and when a whole
  dot- or dash-separated word of its path names a test or a tool (`x.test.js`, `jest.config.js`,
  `vite.config.ts`, `jest-setup.ts`, `gulpfile.js`); `latest.js` and `rebuild.js` count.
  The refusal says which rule it met. Source
  files are limited to 1 MB and each literal to 4,096 characters. Use a trusted reviewer plan.
  A **DETECTED** result requires an assertion failure in a selected case that previously passed,
  with unchanged case identities and no unrelated failure in the rerun. **SURVIVED** means the
  entire suite still passed. Compilation, setup, load, timeout and other errors are
  **INCONCLUSIVE**. A surviving or inconclusive fault makes the requirement non-green.
- A budget is an integer from 1 to 120,000 milliseconds for the whole file. Three sequential
  single-file runs use fresh candidate checkouts and must reproduce the clean case results.
  A clean initial acceptance run counts when it already measured just that file. Budgets on
  the same file share the samples. The median must be at or below the budget.
  Wall time includes runner startup, the project's compilation or transforms, and report
  processing. It excludes preparing and removing the scratch copy. Installed dependencies and
  their caches can remain warm. Use headroom for machine and cache variation. This is a local
  suite budget measured on the candidate and has no baseline speed comparison.

Declare at most four known faults and budgets combined. Each extra runner call uses the local
timeout capped at 120 seconds. Plans with a full-kit mandate require current approval and
in-scope changes. Known faults are unavailable with an active mandate. Report, hook and
`--no-run` modes do not accept plans.

If a new Java API keeps the replay from compiling on the baseline, independently verified
passing candidate tests are displayed as candidate-only evidence. Keep the new API test and
consider a known fault or a separate test that compiles on both versions. Before/after
replay stays inconclusive for that case. A reviewer requirement pass is candidate evidence.

### Strict reviewer evidence

Add `--strict-review` to the local executing check with `--acceptance` and
`--review-plan`. Map every loaded acceptance test file and include a `knownFault` for each
declared requirement. Preflight checks those mappings, runner ownership and each unique
literal before project tests run. A complete clean suite and a selected assertion that
detects each fault are required. A fault that survives or yields inconclusive evidence,
or any skipped, empty or missing result, prevents success. The four-control limit means
one strict plan covers at most four claims, fewer when it also includes timing budgets.
The reviewer still decides whether the claims and faults represent the contract.
Use existing mandate mode for changes governed by a mandate. Strict review needs fault replay,
so `--strict-review` cannot be combined with `--mandate`.

### Local planning commands

Run these from the project root with `java .agent/Sdlc.java` or `java -jar /path/to/sdlc-pilot.jar`.

```text
cases money 99999 0.125
cases arrays java Numbers.sorted "[[4,1]]" "[1,4]" "[[]]" IllegalArgumentException
cases arrays js numbers.cjs:sorted "[[4,1]]" "[1,4]" "[[]]" RangeError
cases rank price:min rating:max id:lex-asc
review complexity src/shipping.js
review faults src/shipping.js
review plan-diff ../before.json ../after.json
review budget SHIP-402 express.test.js target 10000
review budget SHIP-402 express.test.js baseline 25 7500 8000 9000
```

- **Money** takes a maximum in cents (up to 38 digits) and one decimal rate
  from 0 through 1 (up to 12 decimal places). It shows the first possible
  half-cent tie and neighbors in range, zero and the upper boundary. Amounts
  use exact decimal arithmetic with one half-up rounding step. The input and
  exact charge are in cents. The rounded charge and totals are in currency
  units. For example, 12.500 cents rounds to 0.13 currency units. The two total
  columns illustrate opposite signs. Confirm the base, sign and rounding with
  the owner before writing a test. This rule assumes nonnegative amounts.
- **Arrays** prints a standalone test from one to sixteen pairs of arguments
  and expectations you supply. Each argument list is JSON with one to eight
  signed 32-bit integers or integer arrays. Include at least one array and
  at most 128 entries per array. Supply an expected array, `IllegalArgumentException`
  for Java or `RangeError` or `TypeError` for Node. For a long uniform input or
  expected array, use `{"length":1000,"fill":7}` in place of the array. It
  represents 1000 sevens. The length must be between 0 and 65,536 inclusive.
  Each JSON argument is limited to 4096 characters. The examples above assume a
  sort that preserves its input and rejects empty arrays. For allocations or
  other transformations, use your own independently calculated examples.
  For derived priorities, find a tie with unequal inputs and reverse the
  order. For a weighted allocation this can mean equal remainders with
  different weights. For iterative limits, choose a case where applying
  one cap causes another to bind on a later pass. Trace each pass on paper
  and check both the final values and the sum.
  No files are read or written. Inspect the source before saving it as
  `ArrayExamplesTest.java` or `arrays.test.cjs` in a trusted flat project.
  Use a simple Java class and static method or a sibling CommonJS module and
  named export. Reuse the generated `checked` function for each call. It
  snapshots the inputs and compares them in `finally`, even on rejection.
  For a fresh result, use it for both calls before comparing the references.
  This catches a write on the first call even if the second would undo it.
  An export assertion covers availability only. A Java test that cannot compile on the
  base still has incomplete before evidence.
- **Rank** gives each priority its own witness with earlier fields tied, later priorities
  favoring the other choice, and both input orders. It also includes exact ties and numeric
  or ASCII prefix boundaries. `min`/`asc` and `max`/`desc` are numeric aliases.
  Use `lex-asc` or `lex-desc` for case-sensitive ASCII text. The `Z` vs `a` pair
  exposes a reversed order after case folding. The `A` vs `a` pair exposes a false tie.
  Test both input orders with earlier priorities tied. Translate the examples into the
  approved contract.
- **Complexity** scans one explicitly selected plain Java or JavaScript production file up
  to 256 KiB. It gives line locations for up to 20 nested or repeated braced loop, sort and common
  collection-scan hints. In JavaScript with division, regex or templates, it labels independent
  line hints as best-effort and skips ambiguous spans. Check the calls and bounds, then exercise increasing sizes,
  dense input, ties and late matches. The hints do not infer complexity or measure time.
- **Faults** prints a JSON array of possible `knownFault` objects. The source must be
  regular, with a repository-relative path that passes no link below the repository root. The helper omits comments,
  strings and any operator with multiple raw matches. It declines ambiguous lexical forms,
  including Java Unicode escapes and JavaScript regex/division or templates. Review each
  substitute for the actual logic and paste a confirmed object into your external plan.
  Nothing is changed or run by either source helper.
- **Plan diff** compares strict V1 plans by requirement ID. It marks additions and losses,
  file/case remaps, changed or lost fault controls and added, lost, tightened or relaxed
  budgets. Exit 0 means mappings and controls match. Exit 1 requests review for any change.
  Exit 3 means invalid input. Matching paths and test names do not establish matching contents.
- **Budget** emits a complete V1 JSON plan containing `medianBudgetMs`. Use an explicit
  target or supply three positive whole-millisecond baseline observations and headroom
  (0–1000 percent). The tool rounds median plus headroom up and rejects budgets above
  120,000 ms. The second example emits 10,000 ms. Collect the observations in a stable
  environment with comparable runner commands and fixtures. The verifier times only the
  candidate in the existing three-run check. Use dedicated performance validation for
  production performance claims.

### Faster replay

`--parallel` overlaps the candidate and baseline test processes for Maven and Jest in separate
temporary directories. It keeps repeat counts, time limits and any additional checks. Gradle,
Vitest and checks requiring isolated retries stay sequential. Use it when both builds can run
at the same time. Warm dependency caches first and avoid shared ports, databases or writable
fixtures. Omit the flag for sequential execution.

## What it prints

```text
sdlc check: 4 files changed against origin/main (86ae793)

Tests this change adds or edits
  1 fails before the change and passes after it, in 3 of 3 runs
      src/test/java/demo/RefundsTest.java  [Maven Surefire]
        partRefunded
  at least 1 new test passes before and after, so it does not test the change
      src/test/java/demo/RefundsTest.java  [Maven Surefire]
        the file reports 2 tests it did not have, and 1 of its tests does not pass on both sides: at least 1 new test passes before and after. Under names the file did not have, 1 passes before and after (zeroPaid); the names do not say which test is new, as where tests are named by their place a row put in before the others moves an old one to a name the file did not have
  1 could not be judged
      src/test/java/demo/WindowTest.java  [Maven Surefire]
        insideTheWindow: before the change the file does not compile
  1 test that was already in the edited files passes before and after (not counted)

Integrity
  nothing found

Lines of the change that JaCoCo saw its tests run
  JaCoCo recorded a run of 7 of the 9 changed lines it lists, in 2 files
      src/main/java/demo/Refunds.java: JaCoCo recorded no run of lines 41-42
  JaCoCo records a run of a line at points after its code: a line that ran and threw an exception before such a point is among those it recorded no run of.
  The tests of the change ran together: this does not say which test ran which line. A line that ran is not evidence that it is tested.

Not checked
  - whether tests that passed before the change still pass: run your full test suite
  - whether the change is correct or complete; only that its own tests would notice its absence
  - any test this change did not add or edit, and integration tests (Maven Failsafe)
```

The parts:

| Part | What it is |
| --- | --- |
| **Tests this change adds or edits** | Each such test is run after the change and before it. "Before" is the commit your branch started from, with only the change's test files laid over it. A test file the change edits is run a third time as it was, on that commit, to learn which tests it had; so is a test file it only moved, at the path it had (see [Moved test files](#moved-test-files)). When the list of tests such a file reports changed (a name it did not report, one it no longer reports, or a name with more or fewer of its tests skipped), that file is run a fourth time as it was, on the code after the change |
| **Integrity** | What the diff does to the things that check the change: tests switched off (the usual ways of writing a switch, linted from the lines the change adds to test files: a helper, not a guard, see Limits), test files deleted, secrets, changes to the build, the pipeline, dependencies and migrations. Nothing is run for it, so it is the early warning where no test runs |
| **Lines of the change that JaCoCo saw its tests run** | Of the lines the change adds or changes in Java code under `src/main/java` of a Maven module, how many JaCoCo lists and of how many of those JaCoCo recorded a run by the tests of the change, and per file the lines JaCoCo recorded no run of (see [The lines the change touches](#the-lines-the-change-touches)). A report only: it never changes the exit code. Printed when at least one module was measured |
| **Not checked** | What this run did not look at, so silence is never read as approval |

## How to read the test results

| Result | Meaning |
| --- | --- |
| Fails before, passes after | The test is sensitive to the change. It is run three times on each side, so a test that fails at random does not count |
| Fails before by an exception, passes after | Before the change the test threw an exception, not a failed assertion, in every run there and the same type each time; after the change it passes in every run. It counts as a sensitive test does, in a group of its own, each test with the type it threw (`noName: threw NullPointerException before the change`), so you can look: an exception from another cause, such as a broken set-up, counts too (see Limits). It never fails the check. Not counted so: an exception that says the code the test calls did not exist or did not link before the change (`NoSuchMethodError`, `NoClassDefFoundError`, `ClassNotFoundException`, `NoSuchMethodException` and the other linkage errors) or, for Vitest, a `TypeError` that says a thing `is not a function`, `is not a constructor` or `Cannot read properties of undefined` (or `of null`), or a `ReferenceError` that says a thing `is not defined`, where Vitest does not certainly say it was thrown in a file of the code under test (its first stack line is the test file, a test support file, `node_modules`, a URL, an absolute path or one that leaves the project, or none; a path with spaces is read every way it can be): the report does not tell a call of what did not exist from a read of what the code returned. Thrown in a file of the code under test, such an error counts as a fault of that code, though it may come from a callback or an option the test passed in that did not exist (see Limits). Not counted either: one from outside the test (`OutOfMemoryError`, `StackOverflowError` and the other errors of the virtual machine, `ExceptionInInitializerError`, a time limit: `TimeoutException`, JUnit 4's `TestTimedOutException`), and one with no type in the report: those could not be judged. Nor is another exception from run to run (could not be judged), or a test that threw in one run and not in another (different results from run to run) |
| New test passes before and after | It passes whether or not the change is there, so it does not test the change. In a file the change adds, each such test is named, where it passes on both sides in every run. In an edited file the file is named, "at least N", with the names the file reports for the first time; those names need not be the new tests (see below). Said of an edited file only where the run of the file as it was lists every test (see below), and only where every combination of the runs made counts at least one: N is then the fewest. This fails the check, but not for a test of an abstract class that noticed the change in another class that runs it (see the row below) |
| Fails after the change | The change's own test fails, in any run after the change; the line says in how many where it is not all of them. A test the build ran again that failed every time fails (Surefire's `rerunFailingTestsCount`, a test's or the configuration's `retry` in Vitest). So does a test file whose code does not compile or load after the change, in the first run or any repeat, said of the file with in how many runs; a run that gives no result for a reason outside the code (no build tool, a timeout) is not a failure, and is said as differing from run to run. This fails the check |
| Tests that ran before the change do not run now | The edited file runs fewer tests after the change than passed in it as it was: at least N tests that ran do not run now, whatever became of them (deleted, skipped, hidden in a skipped class or an empty report, renamed while switched off). Said of the file, "at least N", with what the reports show: the names it no longer reports, the names skipped now, the names it reports for the first time; the names do not say which tests, and the line does not say whether the change of the tests or of the code took them. Must hold in every run. Not said where the file as it was reported a test that failed or threw, nor where the old file runs no more tests on the code after the change than the new one (the change of the code may have taken them), nor where only tests that passed when the build ran them again make the count (see below). This fails the check |
| Passed before, fails as it was after, taken out | An old test that passed before the change, run as the file was on the code after the change, fails, in every run; in every run of the file after the change that the check made, the first and every repeat, the file does not report its name or skips it, and no test of the file could be it rewritten in any of them (see below). This fails the check |
| Could not be judged | Before the change the test did not compile, was not found, threw an exception that says the code it calls did not exist or did not link, or one from outside the test (see the row above), or threw another exception from run to run. Or the file as it was could not be run (it did not compile, timed out, or no build tool), so it cannot be told whether a test is new. Or the reports fit two stories, one of which is fine: a rename and a test deleted and another written; a test switched off and rows that changed places; a new test and an old one under a new name; an old test edited, or taken out and its name given to another. Or a report of the file may not list every test (see below). Or the file as it was could not be run on the code after the change when the fourth run asked for it, or did not report an old test there as passed or failed: the file gets a line of its own saying so, whatever else is said of it. Or the reports of the file as it was and after the change differ in a way no rule judged (see below). Or a test file had to be run alone before the change and the test passes after it only beside the other changed test files, or an old test fails on the change as it was only beside the other edited test files as they were (see the fourth run). Or a run did not say which tests passed at the first try (see [Which tests it can run](#which-tests-it-can-run)): the file is then judged by its failures alone. Or the file declares an abstract class and reports no tests, and nothing can run its tests (see [Abstract test classes](#abstract-test-classes)): the line says why. Each such line says what the reports show and which stories they cannot tell apart, or why nothing is counted. It never fails the check |
| Different results from run to run | Unstable. Not counted as sensitive. A test that threw before the change in one run and not in another is unstable. A test that passed only when the build ran it again (Surefire's `rerunFailingTestsCount`, Vitest's `retry`) is unstable. A test file whose runs say different things about how many tests that ran do not run now, or which tests are new or switched off, is unstable too, and so is an old test the change breaks that is gone or skipped in one run after the change and runs in another, or that fails as it was on the change in one run and not in another, and so is any test a run reported otherwise than another where no rule judged it (see below) |
| Skipped | A test skipped in a file the change adds, or in a file none of whose tests ran before the change. Listed |
| Already in the file, passes on both | A test of a name the file reported before the change, passing on both sides in every run. Not counted. The same for a test skipped under the same name before and after the change, in every run |
| Test file moved | A test file the change deleted and added elsewhere, moved by the rule of the text check (see [Moved test files](#moved-test-files)), and run before the change by the runner that runs it now. Its lines are the lines it had; whether it has tests it did not have, its counts say. Said of the file, "moved from" the path it had, with how its lines are the same, and that it reports as many tests as it had where every run says so. Not counted |
| Passes here, noticed the change in another class | A new test of an abstract class that passes before and after in one file that extends it, and fails before the change and passes after it in another (see [Abstract test classes](#abstract-test-classes)). Said of the first file, naming the other class. Not counted, and it does not fail the check |
| Abstract class, judged in the files that extend it | A test file of the change whose class is abstract, and whose only line would be that it reports no tests: its tests run in the classes that extend it, each judged in addition as a test file of its own (see [Abstract test classes](#abstract-test-classes)). The line names those files. Not counted |

### Moved test files

git sees a test file that is moved or renamed as one file deleted and one added. The check takes
an added file for a deleted test file (named or placed like one, or under `paths.test`) moved by
one rule, the text check's (Integrity), so that both
parts of the tool agree on which pairs are moves: the added file has exactly the deleted file's
lines; or, both being JVM sources (`.java`, `.kt`, `.groovy`, `.scala`), its lines but its
`package` line (a class moved to another package); or its lines but its `package` and `import`
lines. Nothing else is a move: no measure of how alike two files are, and not git's rename
detection. Each added file is the move of one deleted file at most, and the other way round,
exactly the same lines first, then the package line, then the imports, in the order of the
paths: of two deleted copies and one added, one moved and the other is a deleted file; of one
deleted and two added copies, one is the moved file and the other a new file. For the run the
pair is a move only where the runner that runs the added file after the change runs the deleted
one before it; otherwise the added file is judged as any file the change adds.

A moved file is run as it was where it was, at its old path on the code before the change; the
runs before and after the change run it at its new path, as any added file. What is judged:

| What | How |
| --- | --- |
| New tests | By the counts, as for an edited file, with the number of tests the file reported as it was (T) and after the change in place of the names it no longer has and the names it did not have: its lines are the lines it had, but a source of rows (in the code, or in what it imports) can give it more. Where it reports as many as it had or fewer, none is new by count, and a test that passes on both sides is a test it had, not counted. Where it reports more, at least (more - T) - X new tests pass on both sides, X being its tests after the change that do not pass on both sides: said of the file and failing the check, as for any new test that passes on both sides; where that is 0, or the report as it was may not list every test (a failure, a case run again, a skipped case, no case: see below), whether a new test passes on both sides could not be judged. The names do not say which tests are new, as they changed with the move |
| A failure after the change | Fails, as for any file |
| Fails before, passes after | Sensitive, as for any file: the runs before and after the change both run it at its new path, so its tests are named alike there |
| Tests that ran before the change do not run now | By the counts, as for an edited file: the file as it was passed R0 tests, after the change it runs R1; fewer is said and fails. An import the move changed can switch tests off. There is no fourth run (the old file has the same lines), so the line says that whether the move or the change of the code took them is not known. Where the file as it was gave no result, this could not be judged; where it reported a failure, fewer tests running could not be judged, as for an edited file |
| Skipped | Listed, as in a file the change adds |
| Cases gone that did not pass | Where it reports fewer tests than it had and as many run as passed as it was, the cases gone were skipped, failed or passed only when run again as it was: could not be judged, as for an edited file |
| By names, between the file as it was and after the change | Nothing: the names a runner reports change with the path or the package (a Vitest suite is the file's path, a JUnit class name holds its package), so they are never compared across the move. Its "moved" line answers for the differences of names the move makes, and for nothing else: where the file reports as many tests as it had, every name it no longer reports and every name it did not report; where it reports more, only the names it no longer reports (the new ones are the count's); where fewer, only the names it did not report. An outcome that differs under a name both sides report, and what differs from run to run, is said by its own line or as could not be judged |

Limits of this: a file moved and edited on the way, a test changed or one line more, is no move:
the deleted file and the added one are judged as such (the deletion is a problem where the file
is named like a test file or declares tests, and the added file's tests are new). For a script file (`.ts`, `.js`, ...) only exactly the same lines
make a move: a spec moved to another folder with its relative import adjusted
(`'./prod.js'` to `'../prod.js'`) is a deleted file and an added one. Where a JVM file's imports
changed, its run judges how many of its tests run and whether they pass; an import that makes a
test test less while it still passes (a stub in place of the class it tested) is not seen by any
run, and the moved file's line says so. Its tests are compared with the file as it was by counts
only: where it reports as many tests as it had, a test that an import or a source of rows replaced
by another that passes on both sides is not seen. A move is a test file that becomes a
test file of the same kind: a test file renamed to a path that is no test file, or to another
extension (`sum.test.ts` to `sum.txt`), has not moved, and its deletion is a problem. A test file
moved to where no runner of the check runs it, while a runner ran it where it was, fails the check:
the file is run once as it was, and the tests it passed there ran before the change and do not run
now. The same holds for a test file the change deletes: where a runner ran it before the
change, the run says how many tests it passed there, and they count as tests that ran and do not
run now, in the plain check and in a mandate's verdict alike (the text check's "test file
deleted" says the same from the file's name).

### Which tests are new, gone or switched off

A report names the tests of a file; it does not say what a test is. The runs of a
parameterized test may be named by their place (`check(int)[3]`, `rows[0]`), by their arguments
or by a display name you chose, and a name of one shape may be any of these: JUnit 4 writes
`rate[10]` for the argument 10, and a display name can be anything. So the check knows a test
by its exact name in its class or file, and by nothing else; it never reads a meaning into the
shape of a name. Where cases are named by their place, a row put in among the arguments gives
every later row the next name and the last one a name the file did not have, and a row taken
out does the opposite. What the names cannot tell, the counts of the file decide, because they
are true however tests are named. What the counts cannot prove is said as "could not be judged",
never passed in silence; so is a run the check asked for that gave no answer.

Every verdict is made after the last run. A test's verdicts, the counts of tests that do not run
now and of new tests, and the old tests the change broke are made from every report the check made,
each repeat of each way (`--runs`); what the skips and the names gone say is read from the first
runs and compared with every repeat of a file that was run again. A test is read in every
combination of the runs: each run of the file as it was, with each run before the change, with each
run after it. A test that fails in any run after the change fails, and so does a file that does not
compile or load in any run after the change. Any other verdict of a test is said only where every
combination says the same; else it is unstable (a test that looked sensitive in the first runs) or
left to the rule below. Not every way is run again: the run before the change is repeated only for
a file with a test that looks sensitive (it failed there, by a check or by an exception), and the run of the file as it was only for a file whose
skips or counts say something (see the fourth run, below), so "every run" means every run the check
made, which the report counts.

The order in which a report lists its tests is never read. Surefire writes a report's tests in the
order they finish, which differs from run to run where tests run concurrently, so every report is
put in one order as it is read (by class, by name, then by result), runs are compared by counts and
names, never by the words of a line, and every list of names the check prints is in that order.

Every difference gets an answer. Apart from the rules below, the check lists every way a file's
reports differ: a test the file as it was reported and the file after the change does not, or the
other way, a test switched off or on, a test with another result (passed, passed only when run
again, failed, threw, skipped) before and after the change, and a test one run of a way reported
otherwise than another run of the same way. Each rule of the check says which of these its lines
answer for. Two lines answer for the whole file, as the file must be looked at anyway and both fail
the check: a file whose code does not compile or load in the first run after the change (there is
no report after the change to compare), and the definite line of tests that ran and do not run
now. Every other line answers only for the tests it names, or for those whose counts make the count
it speaks of, so another difference beside it is said all the same: a test that fails after the
change, a new test that passes on both sides, an old test taken out of the way, a line that could
not be judged and a line that says the file differs from run to run. What no line answers for is printed all the same, one line for the
file: "could not be judged" for a difference between the file as it was and after the change, with
the names and what each report said, and "different results from run to run" for one between runs.
So a case that falls between two rules, or a repeat whose report no rule read, is said, not passed.
These lines never fail the check. A test that passes in every run, before and after the change, is
no difference.

Tests that ran and do not run now. For each edited file, R0 is how many of its tests passed in
the run of the file as it was, at the first try, and R1 how many run after the change: every test
the report lists that is not skipped, whatever its result. Each test that passed is one test that
ran (a failing set-up, container or class is never reported as passed), and a test hidden in a
skipped case or behind an empty report does not run. So at least N = R0 - R1 tests that ran before
the change do not run now, whatever is skipped, hidden, renamed or emptied, under any naming, and
without a list of the tests after the change. Whether they were deleted or switched off does not
matter: they ran, and they do not run now. A test that fails after the change counts in R1: it is
said as failing, not again as a test that does not run. That is all the line claims: counting
does not say which change, of the tests or of the code, took them.

A test that failed and passed when the build ran it again (Surefire's `rerunFailingTestsCount`,
a `flakyFailure` in the report; a test with a `retry` in Vitest, as Vitest itself counts it) is not
counted in R0: a set-up that failed and passed when run
again may be reported the same way, and it is not a test. Where only such tests make the count,
it could not be judged, with why. So a flaky test switched off is said, but not as a failure.

Whether the line fails the check. Where the rows of a parameterized test come from the production
code (an enum, a list in the code), a change of the code can take rows away, and that is ordinary
work. So the file as it was is also run on the code after the change (the fourth run, below), and
R4 is how many of its tests run there: the cases it reports that are not skipped, less those that
passed only when the build ran them again, as for R0. On that code, a change of the tests that took
nothing out runs every test the file as it was runs: R1 is at least R4. Every usable report of the fourth run counts. Where R4 > R1 in each, the
change of the tests itself runs fewer tests on the same code, and the line fails the check; where
R4 is no more than R1 in any one of them, the change of the code may have taken all of them, and
the line could not be judged, whatever the other runs of the fourth way gave. This is counting, not
names: a row the code took and one the tests dropped are not told apart, and the line does not try.
A fourth run that gives no usable report (the old file does not compile or load on the code after
the change, it times out, or a failure stands in place of its tests) says nothing of R4: beside
usable ones it is said apart, in the definite line (in how many runs, and why) or from run to run.
Where no fourth run gives a usable report at all, the line fails the check all the same and says
that the file as it was gave no report usable for this count on the code after the change, with
why (it did not compile or load, it timed out, or it reported a failure that is not one of its old
tests, such as a tear-down that failed after the tests ran), so whether the change of the tests or
of the code took them is not known. This is a choice: that tests that ran do not run now
is true either way, and a person must look.

| In the file | Result |
| --- | --- |
| N > 0 in every run (each run as it was against each run after the change), and R4 > R1 in every usable fourth run, or no usable fourth run at all | At least N tests that ran before the change do not run now. Said of the file, with the counts and what the reports show, and with a fourth run that gave no usable report beside usable ones. Fails |
| N > 0 in every run, and R4 <= R1 in some usable fourth run, whatever the others gave | Could not be judged: the change of the code may have taken them. Said once: by the fourth run's line where it did not report some old tests, else by a line of its own. A fourth run that gave no result beside it is said from run to run |
| N > 0 in every run only with the tests that passed when the build ran them again | Could not be judged, with why |
| Fewer run than passed as it was in some runs only | Unstable |
| The file as it was reported a test that failed or threw | Could not be judged, with the counts and the reason: a file that did not pass as it was is not said to have lost tests. This is a choice, not a proof |
| As many run as passed as it was, in every run | Nothing is lost. What the names cannot tell is said below |

Two tests merged into one is one test that ran and does not run now, and is said so: the counts
cannot tell a merge from a test deleted, and the check takes that stance. A skipped test deleted
loses nothing that ran: as many tests run as passed, and the case gone could not be judged (it may
have stood for any number of tests or none). A row put in a parameterized test, at the end or
before the others, or tests that change places, lose nothing.

What the names cannot tell, where nothing that ran is lost. A name the file reports as many
times on both sides is lined up with itself. That is a way of counting, not a proof that it
stands for the same test on both sides: named by place, it may be another row on each side (see
Limits). G tests are under names gone, or under a name reported another number of times, and F
under names that are new; a name that ran before and is skipped now is an off flip, the other way
an on flip.

| In the file | Result |
| --- | --- |
| No off flip and no test skipped under a new name, or no test of the file ran before | Nothing switched off. A test skipped under the same name on both sides is skipped as before |
| Anything else where a test that ran may be skipped now | Could not be judged, with the counts and the names: off flips beside other changes (a switch-off, or tests that changed places), more skipped while as many run (a skipped test added, or one switched off and another added), a test skipped under a new name (a new skipped test, or one that ran, renamed and switched off) |
| More gone than new (G > F) | Could not be judged: the cases gone did not pass as it was (skipped, or a case of a failure) |
| As many new as gone or more (G <= F) | Could not be judged: a rename looks exactly like a test deleted and another written |

Even when only off flips changed, the name of one does not say which test was switched off:
named by place, two rows that change places while the one moved to the front is switched off,
`[a, b]` to `[b skipped, a]`, give one off flip, at the first name, while `a` still runs under
the second.

A skip is decided again from the whole reports of every run, each report of the file as it was
against each report after the change, and the answers are compared by what each rests on, never by
its words: its kind, its counts and which story it tells, which names (with their class) ran before
and are skipped now and how many of each, which are skipped under a name the file did not report,
and how many cases are gone and new. An answer that differs from run to run is unstable, also where
the first run's skips said nothing.

New tests that pass on both sides. A file that reports F new names and no longer reports G has
at least F - G tests it did not have. If X of its tests do not pass on both sides (they fail
before, fail after, could not be judged, or are skipped where a skip may hide a test), at least
N = F - G - X of the new tests pass on both sides. F, G, X, the skips and whether the report as it
was lists every test are counted again in every combination of the runs made; N is said where it
is above 0 in every one (the fewest), and is unstable where it is in some only:

| In the file | Result |
| --- | --- |
| N = 0, or the run of the file as it was may not list every test (see below) | Each test under a new name that passes on both sides could not be judged: it may be an old test under a new name, moved on by a row put in before it, or one the old report did not list |
| N > 0 | The file is named: at least N new tests do not test the change. The names under which it reports tests for the first time and that pass on both sides are listed, but they need not be the new tests: a row put in before the others, `[a, b]` to `[c, a, b]`, puts `c` under a name the file had and `b` under a new one. Fails |

So a fix that adds one sensitive test is sensitive; one that adds a sensitive test and one that
passes on both sides fails for the second; a row put in among the arguments that is itself
sensitive does not fail the check, though the last row has a new name.

A file whose counts say tests that ran do not run now, that new tests pass on both sides, or
whose skips may hide a test switched off, is run again as it was and after the change with the
repeat runs, and a file with a test that looks sensitive is run again before and after the
change; what is said must hold in every run made. A file that is not run again is judged from the
one run of it on each side.

The fourth run, for each edited file whose list of tests changed in any way (which every file
that runs fewer tests than passed as it was is): every old test of the file that passed as it was
is run as it was on the code after the change. How many of them run there is R4 (above). One that fails or
throws there, in every run, failed on what the change wrote; what became of it decides:

| The old test | Result |
| --- | --- |
| Its name is gone or skipped now, in every run of the file after the change that the check made (B such tests), and the file has M tests that pass after the change and do not pass on both sides, in the run that has the most (any of which could be one of them rewritten for the changed behaviour) | B > M: at least B - M were taken out of the way, by name when M = 0 (the name is the old file's own, run on both codes). Fails. B <= M: could not be judged, as the old tests may have been rewritten under new names |
| Its name still runs after the change | Could not be judged: it may have been edited for the changed behaviour, or taken out and its name given to the next row. Where the file runs fewer tests than passed before, the check already fails for that |
| Its name is gone or skipped in some runs after the change only, a run after the change gave no result, or it fails as it was in some runs only | Unstable |
| It fails only beside the other edited test files as they were: where more than one file went back, its file alone is put back on the tree after the change, and there it does not fail | Could not be judged: what made it fail is the change of those other test files (an old helper against the new code), which is part of the change |

An old test said to be taken out of the way is one of the tests that ran and do not run now, so
it is not counted again there: that count is said only beyond the old tests already said.

The old test files of one runner that the fourth run needs go back together, so an old test runs
there beside the other edited test files as they were. Where more than one went back, a file with
an old test that fails there and is not run after the change is run once more, alone: the tree
after the change with only that file as it was (one run more for each such file). An old test is
said to be taken out of the way only where it fails there too.

A report that may not list every test. Some counts take a report for the whole list of the
file's tests, one case for each. A case that passed is one test that ran; the others need not
be. A case that failed or threw may stand for a fault outside a test's body: JUnit 4 reports a
class it cannot set up as one case, `initializationError`, in place of its tests (Gradle's own
JUnit 4 runner, `useJUnit()`, says `classMethod` for a failed `@BeforeClass`, and the check reads
it as `initializationError` where every case of the class is a failed `classMethod` and the test
file declares no method of that name; a failed `@AfterClass` is a `classMethod` beside the tests),
and Vitest reports a failed `afterAll` as a case of its own. So may a case the build ran again: one that
failed every time is a failure, and one that passed only when run again may be a set-up that
failed and was run again (in Vitest only a test is run again; it is read the same way). A skipped case may stand for any number of
tests: JUnit 4 reports an ignored class as one skipped case, and Surefire a disabled JUnit 5
factory or template as one, whose tests it lists one by one once they run. And a report with
no case at all may come from a JUnit 5 class that stops in its set-up on an assumption. Which
case stands for what a report does not say, and its name is not read to guess it. So a report
is taken for the whole list only where it reports at least one test, holds no test that failed
or threw and none the build ran again, and each case it skips is skipped under its name, as many times, in the other report
(whatever such a case hides is then hidden on both sides alike). Each count needs only what it
rests on:

| Count | Needs |
| --- | --- |
| Tests that ran and do not run now | Nothing of this: it counts tests that passed as it was and tests that run now, and a hidden test does not run. So a class, factory or template switched off as one skipped case, and a file emptied of its tests, are said, as every test that passed in them. Only a failure in the report as it was keeps it from being said, by choice (above) |
| New tests that pass on both sides | The report as it was lists every test (a test hidden after the change does not pass, so it is never counted as one) |
| Old tests taken out of the way | No report after the change holds a failure (a failure may stand in place of the old test, which then fails and is not gone). An old test inside a case skipped after the change does not run: it was taken out of the way |

What a count cannot rest on could not be judged, with the reason. So switching on an ignored
class is not said to add tests, and a case that failed before and is skipped now under its name
(a failing set-up turned into an assumption) is not said to be a test lost. A failure after the
change fails the check as always; where the file also runs fewer tests than passed as it was,
that is said too, with the remark that a build that stops after a failure skips the tests after
it (Surefire's `skipAfterFailureCount`, Gradle's `failFast`). The run before the change (the new file on the old code)
is not counted so: there a failure is what a sensitive test does, a test it does not list could
not be judged, and no count is taken from it.

### When the run before the change does not end

When the run before the change of a Maven module or a Gradle project stops at the time bound (`--timeout`), the check
does not leave its test files at "timed out". For each of them it takes the tests the file reports
after the change and runs them again one method at a time (`-Dtest=Class#method`; for Gradle
`--tests Class.method`): first after the change, then before it. A `@Nested` class is a class of its own. The test files run beside the one
that hangs are treated the same way, as the run stopped for all of them.

A test is judged only when both single runs of its method ended with a report that names it, and
alone after the change it gave the result it gave with its file. Then the usual rules judge it from
the single run before the change and the runs after it, and its line says that it ran alone on both
sides and why. So do the other lines that speak of such tests: the line of the tests that were
already in the edited files says how many of them ran alone; with `--since`, the "tests:" line of
the commit (also where it names only tests that were already there), the line of each test that
does not test the change, and a line of the summary that says how many of the tests it counts ran
alone; the stop hook's reason for a test that passes with and without the change; and with
`--mandate`, the line of the change's own tests, the line of each test that fails before and passes
after, and the line of each test that passes before and after. Every other test of such a file
could not be judged, and its line says what was seen: a single run did not end within its bound
("it did not end before the change within 60 s"); a single run was stopped after the few seconds
that were left, as the time for single runs was used up ("before the change, it was stopped after
3 s, as the time for single runs was used up"); a single run reported no test, or none of that
name, or gave no result (with what the build said); alone after the change it gave another result
than with its file; its name names no method of the file's class, or has characters that cannot be
passed to Maven or Gradle safely; or the time for single runs was used up first.

The bounds. A single run after the change may take `--timeout` seconds. A single run before the
change may take ten times what the same single run took after it, at least 60 s, and never more
than `--timeout`. All single runs of one check together may take `--timeout` seconds, and the bound
of each run is cut to what is left; the last single run to start can pass that total by the time
the build tool needs to start and the time it takes to stop the run. A single run that is stopped
at a bound cut so is said not to end only when it had at least the time the last single run that
ended took (for a run before the change, that is the same run after the change). With less, its
line says that it was stopped after that many seconds, as the time for single runs was used up:
so few seconds do not tell whether it ends, and a longer `--timeout` gives it its bound. The
shared time covers every repeat of `--runs N`, so a later repeat can find it used up, and its
tests then could not be judged. With `--since`, each commit has a shared time of its own. The two
single runs of a method are made one after the other, before the next method starts. With
`--runs N`, a file with a test that looks sensitive gets its single runs again in each repeat; the
run that did not end is not repeated. A single run that ends in one repeat and not in another is
said so.

Never run alone: a time-out of the run after the change, of the file as it was, of the fourth run,
of the runs `--mandate` makes of its scenarios and of what must stay true, or of a file run alone
because it does not compile beside the others; a file whose run after the change gave no result or
reported no test; and Vitest. These are said as before: the file timed out.

What this changes: where a hanging test file gave only "could not be judged", the check can now
give verdicts. A new test that passes on both sides fails the check, as it does without a time-out.
Where no run before the change stops at the time bound, nothing changes.

Its limits:

- The rows of a parameterized test, the tests of one factory and the methods of one name run
  together: one of them that hangs leaves all of them unjudged.
- A hang in `@BeforeAll` or `@BeforeClass` makes every method of the class hang alone too.
- A test that needs another test of its file to run first fails alone: it could not be judged.
- A single run shows what a test does alone. Only after the change can the check compare a test
  alone with the test beside its file. Before the change the run with its file did not end, so a
  test that would give another result beside its file than alone (shared state, the order of
  the tests) is judged by what it did alone. The real shape `hang-runs-2` of
  `tests/e2e/maven.py` is such a case: its two tests call code that hangs when it is called a
  second time in one test run. Beside each other they hang before the change; alone, each of
  them fails before the change, and both are judged to fail before and pass after.
- Each method that hangs before the change costs a single run up to its bound. The tests after it
  may not be reached.
- The check stops a run at its bound by killing the process it started and that process's
  children. A launcher that does not end its build when it is killed (one that starts the build
  in a container, for instance) can leave the old run alive, and a single run can then read what
  the old run writes into the same folder.

**What a good result does not mean.** The tests and the code come from the same author. A test
that fails before and passes after shows the test notices the change. It is not evidence that
the change is correct.

## What the change is

Everything between the commit where your branch left its base branch and your working tree as
it is now: commits on the branch, staged and unstaged edits, and new files that are not ignored.

The base is found in this order: `--base`, the CI event's base branch, `delivery.baseBranch`
when the repository has `.agent/sdlc.yml`, the remote's default branch, then `origin/main`,
`origin/master`, `origin/develop`, `main`, `master`, `develop`. With no base branch, only
uncommitted changes are checked, and the report says so.

## Options

| Option | Effect |
| --- | --- |
| `--base REF` | Compare with this branch, tag or commit |
| `--isolate` | Locally undo up to four edits individually. Requires execution without a mandate. |
| `--linked` | With `--isolate`, also try up to four [linked pairs](#linked-edits) in separate copies. |
| `--standalone` | Opt-in local whole-file runner for flat Java or CommonJS projects. |
| `--acceptance DIR` | Additional reviewer tests for a local check or mandate. Requires execution. |
| `--review-plan FILE` | External versioned requirement plan. Requires `--acceptance` and a local executing check. |
| `--strict-review` | Require mappings for every acceptance file and a detected known fault per claim. Requires both reviewer inputs. |
| `--parallel` | Run independent Maven or Jest replay pairs concurrently in a local check or mandate. |
| `--require-approval`, `--require-evidence` | Optional [mandate requirements](10-mandate.md#requiring-approval-and-evidence). |
| `--runs N` | Runs per side for a test that looks sensitive, and as it was and after the change for an edited file whose skips or counts say something (default 3). With `--mandate`, the scenarios and what must stay true have one run of their own after the change (what must stay true also one before it), and their lines read that run and every other run after the change the check made of their files |
| `--timeout S` | Seconds one test run may take (default 900) |
| `--no-run` | Read the diff only; run no tests |
| `--no-lines` | Do not measure which changed lines the tests ran (see [The lines the change touches](#the-lines-the-change-touches)): one build and test run less per module measured |
| `--since 30d` | Replay the check over each recent commit of the branch (`12h`, `2w`, `3m` or a date). `--max N` sets how many (default 20). Per commit: the counts, the line of each verdict about a file that fails a change, the line of each test that fails before by an exception (with what it threw), the line of a moved test file, and the text check's problems and notes. No lines are measured. A report on the past: it never fails |
| `--stop-hook` | For an agent's Stop hook; see below |
| `--pr-report` | In CI: an advisory report on a pull request, in Markdown. It runs nothing of the pull request; see [Report on a pull request](#report-on-a-pull-request). It takes only the seven options below; any other option is a usage error |
| `--mandate ID` | With `--pr-report`: the mandate to report on. Without it, the report reads the id from the pull request's text |
| `--reports DIR` | With `--pr-report`: the folder of JUnit XML reports that the pull request's own build wrote |
| `--out FILE` | With `--pr-report`: write the report to this file, not to standard output. A link is not written through, and inside the checkout no folder of the path may be a link |
| `--pull FILE` | With `--pr-report`: the pull request as the code host gives it. Goes with `--reviews`; see [Reviews from the code host](#reviews-from-the-code-host) |
| `--reviews FILE` | With `--pr-report`: the pull request's reviews as the code host gives them. Goes with `--pull` |
| `--events FILE` | With `--pr-report`, `--pull` and `--reviews`: the pull request's events, to tell who dismissed a review |
| `--commits FILE` | With `--pr-report`, `--pull` and `--reviews`: who the host says wrote each commit of the pull request |
| `--landed` | In CI: a coverage report of the commits that landed on the base branch, against the records of verdicts. It runs nothing; see [What landed on the base branch](#what-landed-on-the-base-branch). It takes `--records DIR`, `--since COMMIT`, `--max N` (default 200) and `--out FILE`; any other option is a usage error |

Exit code: 0 when nothing is wrong, 1 when a changed test fails, a new test passes on both sides,
tests that ran before the change do not run now, a test the change broke was taken out of the way,
or the integrity scan finds a problem, 3 on a usage error. "Could not be
judged" and notes never fail. With `--pr-report` or `--landed`: 0 whenever the report is written,
also when an obligation is violated or a commit is not covered, and 3 on a usage error.

## Which tests it can run

| Tests | How | What it needs |
| --- | --- | --- |
| Java with Maven | Surefire, through `./mvnw` when the repository has it, else `mvn`. In a multi-module build it runs the module of each test with the modules it needs | A JDK and Maven, as for your normal build |
| Java with Gradle | The task `test` of the test's project, through `./gradlew` when the repository has it, else `gradle` (below) | A JDK and Gradle, as for your normal build |
| Local JavaScript and TypeScript with Jest | The installed Jest CLI with `--ci --runInBand --runTestsByPath` and its JSON report | Node, declared and installed Jest, and the project's own transforms |
| JavaScript and TypeScript with Vitest | `vitest run` with its JUnit reporter, and a reporter of the check's own beside it (below) | Node.js, and `npm install` already done in the repository |
| Local JavaScript and TypeScript with Mocha | The installed Mocha with a reporter of the check's own, and the setup options of your test script (`--require`, `--import`, `--ui`, `--file` and the like) | Node.js, declared and installed Mocha |
| Local JavaScript and TypeScript with `node:test` | `node --test` with a reporter of the check's own, and the setup options of your test script, `tsx` included | A Node.js whose test runner takes a reporter: 20 or newer |

Mocha and `node:test` run for the local check and for `sdlc bugs`, not for mandates, hooks or the report on a pull request.

For local checks including mandates, declare Jest in the nearest package manifest and
install dependencies before checking. Use `.test` or `.spec` files, or tests in `__tests__`.
The adapter uses installed dependencies on both versions and requires symlink permissions.
In a package declaring both runners a simple script such as `jest --ci` or `vitest run` selects
one. A composite script leaves the result inconclusive. The verifier never runs that script.
It accepts structured matcher failures as assertions and treats unclassified Jest exceptions
as inconclusive. The Vitest configuration probe does not inspect Jest's dynamic configuration.
Automatic hooks, history and CI base-branch checks retain their existing runner selection.

Test files of other kinds are listed under "Not checked". Integration tests run by Maven
Failsafe are not run, and neither are tests of a Gradle test task other than `test`.

A Java test is a file under `src/test/java/` named `Test*.java`, `*Test.java`, `*Tests.java` or
`*TestCase.java`. The nearest folder above it with a build file decides who runs it: Maven where
that folder has a `pom.xml` (also beside a Gradle build file), Gradle where it has `build.gradle`
or `build.gradle.kts`. So a Maven project inside a Gradle build is Maven's, and the other way round.

For Gradle, the test's project is the folder that holds its `src/test/java`. Gradle starts in the
nearest folder at or above it with `settings.gradle` or `settings.gradle.kts` (with none, in the
project's folder), finds the wrapper `gradlew` from there up to the top of the repository, and runs
`--no-daemon --console=plain -q --no-build-cache --init-script <the check's> -p <the project's folder>
-Dsdlc.check.account=<a file> test --tests <class>`, one `--tests` for each test class of that
project. The init script is a fixed text of the check, written to a temporary folder outside the
copies and removed after the run: in the build Gradle started (not in `buildSrc` or an included
build), it finds the project whose folder that is and runs its task `test` alone, by the project's
path, as a task name alone would also run `test` in every project below it. So a project whose name
differs from its folder's, or that has no build file of its own, is found; a folder that is no
project of the build is a build that did not run, with Gradle's words. The script also adds a
listener to that task, which writes, for each test the task ran, its class, its name, its display
name and how it ended, as one line of JSON, to the file named by `sdlc.check.account`, in the same
temporary folder; it changes no test, their order or their results, and it works with the
configuration cache on, also where the cache is reused. Before each run the check removes the old reports in
`build/test-results/test` of the project, and the build cache is not used, so a test task that would
be up to date or taken from the cache runs again. It reads the JUnit XML files there; a build that
writes them elsewhere (`reports.junitXml.outputLocation`, another build folder) gives no result, with
the reason. Gradle ends a run whose `--tests` matched no test with "No tests found for given
includes"; where that is the build's only failure, the file ran and has no tests. Gradle's
"Compilation failed" for the main code or the tests is a file that does not compile.

Gradle's JUnit XML names a JUnit 5 test by its display name: `halves()`, the text of a
`@DisplayName`, `[1] 4` for a run of a parameterized test, `repetition 1 of 2`, the name of a
dynamic test; none of the last four holds the method. The check's account gives each test's name as
Gradle knows it, which holds the method (`named()`, `even(int)[1]`, `again()[1]`, `made()[1]`; JUnit
4 and TestNG: as the report). Each case of the report is matched with the account by its class, its
display name and how it ended, and is then named as Surefire names it: `halves`, `even(int)[1]`. So
the check reads a Gradle test as it reads a Maven one: its verdicts, its single runs and a mandate's
`path#name` use the method. Where tests of more than one method share a display name and ended
alike, their cases must be alike too (the same message), so that which is which changes nothing.
Where a case cannot be named so for certain (the account is missing, cannot be read, lists a test
not as often as the report, or tests of more than one method that share a display name and ended
alike said different things), the file gives no result, with why: it could not be judged. The check
never names a case by a guess.

Limits of the Gradle runner: only Java tests under `src/test/java/` are run, so a Kotlin or Groovy
test (a file named `Test*`, `*Test`, `*Tests`, `*TestCase` or `*IT`), or a test of another source
set, has no runner; only the task `test` runs, so a test of a
custom `Test` task is not run; a folder with both a `pom.xml` and a Gradle build file is Maven's;
a file of which the account cannot name each case is not judged (above). The compiled tests the
check removes between the runs of one side are those in
`build/classes/java/test`; a build that moved its build folder keeps them, and then relies on
Gradle's own check of what changed. The check was run with Gradle 9.9.2 and 8.14.8 only.

Both sides run in throw-away copies outside the repository, written by git. For JavaScript the
copies link to your project's installed packages (`node_modules`), so the tests use the same ones as
your own test run. A test that writes into an installed package changes it, and `npm ci` puts it back;
[`sdlc bugs`](14-small-start.md) works with a copy of them. Running a test runs the repository's code,
with your user's rights, as your normal test run does.

Vitest's JUnit report writes a test that failed and then passed when Vitest ran it again (the
`retry` of the test, of its `describe` block or of the configuration; a test's own wins over the
configuration and the command line) as an ordinary pass. So beside the JUnit reporter the check
runs a small reporter of its own: a fixed text, written to a temporary folder outside the copies,
that writes for each test its file, its name as the JUnit reporter writes it, its state and how
many times Vitest ran it again (`result.retryCount`), to a file in that folder. It runs in Vitest's
own process, which runs your configuration and tests already, so it can do nothing they cannot;
what it writes is read as untrusted input (a regular file, at most 50 MB, strict JSON in its shape;
nothing in it is used as a path). Its names are compared with the JUnit report's as that report
gives them once read: Vitest writes a name into an XML attribute and takes out what XML 1.0 does
not allow or discourages (control characters, a lone surrogate, and with a lone low surrogate the
character before it), and reading an attribute makes each line end and tab a space. The check
makes the same change to each name before it compares, so a title with a line break
(`test.each(['a\nb'])`) is matched. Two titles that come out alike are one name, which is not told
apart (see Limits). A title Vitest writes so that its report is not XML at all (an `&` or a `<`
just before a lone low surrogate) leaves the run without a report: could not be judged, with why.
A test Vitest ran again is then read as Surefire's
reruns are. A test the JUnit report lists without a mark that Vitest did not run (after a
`bail`) is read as skipped. Where a run does not say which tests passed at the first try (the
reporter's file is missing or cannot be read, it does not name a test the JUnit report lists as
passed or names more tests of a name than the report lists, or a version of Vitest gives a test
retries and does not count them), the file is judged by
its failures alone: one line, could not be judged, with why, and every difference among its reports
said beside it. Vitest keeps a cache of its own (the results of earlier runs, by which it orders the
test files) under `node_modules/.vite` of the folder it runs in, which for the copies is the
repository's own `node_modules`: the check does not turn it off, so that folder, which git ignores,
is written to, and the runs of every side share that cache. It decides only the order of the files.

### Abstract test classes

Surefire does not run an abstract class: its tests run in the classes that extend it, under their
names. So a Maven test file of the change whose class is abstract, run on its own, "ran after the
change and reports no tests". The check judges the files of the change first, exactly as it does
without this section. Then, when every run of those files has ended, it judges in addition the test
files that extend an abstract file of the change. That second part only adds lines, but for one:
where the abstract file's only line is that it reports no tests, that line names the files that run
its tests instead (not counted), or keeps its words and says why none can (could not be judged). A
file of the change gets the same lines with or without this part but for that one line.

The second part runs only where the check does not fail already: where a line of the files of the
change fails it, or the integrity scan finds a problem, the files that extend an abstract file are
not run, and the answer is the one the check gives without this section, in its time. Not checked
says so in one line (`the test files that extend the abstract class of
src/test/java/demo/AbstractCalcTest.java: not run, as the check already fails on the files of the
change`), naming the files whose class a class file of the copy after the change says is abstract;
the Stop hook's message ends with that line (`Not judged: ...`). A failure among the files that
extend it is then seen once the other failures are fixed.

Whatever goes wrong in the second part (an error of the check's own code, or the stack or the memory
running out on a class file built to do that), the answer is the one the check gives without this
section: the same lines, the same exit, with one line under Not checked (and at the end of the Stop
hook's message where it blocks): `the test files that extend an abstract test file of the change:
not judged, as looking for them failed (StackOverflowError)`. That holds for every step of it: which
files may be abstract, the naming of the line above, the builds and the reading of class files, the
runs, and the change of the abstract file's line.

**Which abstract files.** A Maven test file of the change whose class, as the check's own build
compiles it after the change, is abstract (not an interface), and that is new with the change or
whose class, as the check's own build compiles it as the file was, was abstract too (at its old
path, for a file the check takes as moved, see [Moved test files](#moved-test-files)). A class the
change makes abstract, and a file whose code as it was does not compile or whose class cannot be
read there, are judged as without this section: nothing is added for them but the reason (see
[Where nothing runs it](#abstract-test-classes)).

**Only class files the compiler of the check's build wrote.** For a module whose test file of the
change may have an abstract class (a class file in its copy after the change says so, or none there
can be read), the check removes the module's compiled tests (`target/test-classes` and
`target/maven-status`) and builds them again with two Maven calls that run no test, in the copy
after the change; for a file that was there before the change, the same in the copy as it was. The
first goes as far as `process-test-resources`: it copies the test resources and runs every step of
the build bound before the tests are compiled. The check keeps each file then under
`target/test-classes` with the SHA-256 of its bytes. The second is `test-compile`. A class file that
has the same bytes after it was not written by the compiler (a class file kept among the test
resources, or one another step put there before the compiler ran): it is never read. Where it is the
class file of a test source of the module, that source is not taken as a file that extends the
abstract file, and Not checked names it (`the class file demo/CCalcTest.class of the module of
src/test/java/demo/AbstractCalcTest.java: not read, as it was under target/test-classes before the
tests were compiled, and the compiler did not write it: whether its test file runs the tests of that
file is not known`), also where other files that extend it are judged; where it is the abstract
file's own class or a class between, or no other file is found, nothing is run for the abstract
file, and the reason is given (see Where nothing runs it). A file whose bytes
changed the compiler wrote over: javac writes every class it compiles, and with `target/test-classes`
and `target/maven-status` removed it compiles every test source; such a file is read. A class file
kept among the resources with the very bytes javac writes for its source is taken as not written by
the compiler and not read: that can only keep a file from being judged. A class file the repository
holds under `target/test-classes`, or one an earlier run left, is never read either. Steps bound
to `test-compile` itself, beside the compiler (another compiler of test sources, such as Groovy's or
AspectJ's), are taken as the compiler. The files are hashed as they are read, a block at a time.
Where that folder cannot be removed, listed or hashed (it is a link out of the copy, cannot be
opened, or holds more than 100000 files or 512 MB), a call fails or is given no time (see Time), or
the build writes its classes elsewhere (a `testOutputDirectory` of the pom), nothing is added but the
reason. A class file there that says the class is not abstract only saves that build; it cannot add
anything.

**Which files that extend it.** In what that build compiled: every class file under
`target/test-classes` of the file's module, top-level or nested, in any package folder, whose class
is not abstract and extends the file's class, directly or through other classes compiled there
(abstract classes on the way are followed, not counted). The walk is the one that hashed the
folder, with its limits (above) and the time (see Time). Each such class is one of three:

- judged by this part, under its test file: the file of its name in the folder of its package
  (`src/test/java/<package>/<Name>.java` of the same module, in the tree after the change), which
  its `SourceFile` attribute names, with a test file of its name for each class between it and the
  abstract class;
- a file of the change (or a class nested in one): it is judged as a file of the change, as without
  this section, and there it runs the abstract file's tests as its own;
- not judged, and Not checked names its class file and says why: its class file names no source (the
  tests are compiled without source names, as with `<debuglevel>lines,vars</debuglevel>` or
  `-g:none`), so the check cannot tell which file it was compiled from; its `SourceFile` names another
  file (`the class file demo/BCalcTest.class of the module of ...: not judged, as its SourceFile
  attribute does not name the test file of its name: the class was compiled from another source`);
  no test file of its name is in the folder of its package (a source that declares another package
  than its folder, such as `demo/BCalcTest.java` declaring `package other`, is compiled to
  `other/BCalcTest.class`), and the line names the source its `SourceFile` names where there is one;
  its test file is a link; a class between it and the abstract class has no test file of its name;
  it is a nested, local or anonymous class (the check judges the top-level class of a test file
  only, and the name of a class file does not say which of the three it is); its file's name
  is not one Surefire runs by default (`*Test`, `Test*`, `*Tests`, `*TestCase`), so whether the
  build runs it another way (Failsafe runs `*IT`, say) is not known (`the class file
  demo/CalcCheck.class of the module of ...: not judged, as the name of its file is not one
  Surefire runs by default ...`); it was compiled from a source that is not Java (a Kotlin or Groovy
  test, `(from CalcTest.kt)`): the check judges Java test files only; it is a further top-level
  class of a source of another name (a second class in `Helpers.java`, `(in
  src/test/java/demo/Helpers.java)`); more than 64 classes are above it in the compiled tests, so
  whether it extends the abstract class is not known; or it, or a class above it, cannot be read, or
  was there before the tests were compiled (see above), so whether it extends the abstract class is
  not known. Each of these is a class that may run the abstract file's tests, so it makes the set
  incomplete: no file of this part is then given the verdict that a test passes before and after
  (see How they are judged).

Of a class file the check keeps its name, its superclass, whether it is abstract or an interface, the
names of the methods it declares, and the file its `SourceFile` attribute names; it never reads a
class file through a link, and never the sources. `SourceFile` names a file by its name, not by its
folder, and a class file sits in the folder of its package: where two test sources of one name each
declare the package of the other's folder (`demo/BCalcTest.java` declaring `x.BCalcTest`, and
`x/BCalcTest.java` declaring `demo.BCalcTest`), the verdicts of the class are said of the other file
of that name. Nothing the compiler writes tells those two apart. The verdicts are still of a class
that extends the abstract class, and this part only adds verdicts, so the exit is never looser than
without it. `SourceFile` is used for nothing else.

**Where the build chooses its test classes.** The check runs a file that extends it by naming its
class to Surefire (`-Dtest=`), and that overrides the `<includes>` and `<excludes>` of the build: a
class the build keeps out would be run, and one it runs under another name would be missed. So
before it runs any, the check reads the settings the build gives its tests, and judges no file that
extends the abstract file where they are not Surefire's defaults, or cannot be read for sure. It
reads them from Maven itself: `help:effective-pom` (of `org.apache.maven.plugins:maven-help-plugin:3.5.1`,
which Maven fetches where it lacks it) writes every module of the reactor as the build sees it,
with its parents (also one outside the repository, as the local repository has it) and its
profiles. It is called twice: as the build runs, and with the properties the check gives Maven to
run the files that extend it (`-Dtest=...`, `-Dsurefire.failIfNoSpecifiedTests=false`,
`-DfailIfNoTests=false`). It stands down where:

- the two models differ: a profile turned on by those properties (one keyed on `test`, say) would
  run the files otherwise than the build does. Where they differ, a third call, as the build runs
  again, shows the lines that change from call to call by themselves (the time of the build,
  `${maven.build.timestamp}`, in a property or a manifest): a difference only there, and only in
  digits, is not the properties' doing. Where the two plain calls differ in more than digits, the
  models cannot be compared, and the check stands down too;
- Surefire's configuration in the module sets which classes or tests run: `includes`, `excludes`
  (or their files), `test`, `groups`, `excludedGroups`, `dependenciesToScan`, test source or class
  folders, `skip`/`skipTests`/`skipExec`, JUnit 5 engines, TestNG suites, `properties` (where
  JUnit's `configurationParameters` and tag filters go), or a system property or `argLine` that
  sets one of those (`junit.*`, `surefire.*`, `-Dgroups`, ...);
- the module's properties set one of those as a user property (`<test>`, `<groups>`, `<skipTests>`,
  `surefire.*`, `junit.*`, ...);
- Surefire is not Apache's, is older than 2.22, is not bound only to `test` by its `default-test`
  execution (a second execution, another phase), or appears twice; the module has build
  extensions; or a test jar is made of its tests (another module may run them);
- a module of the reactor runs a step before its tests (in a phase up to `test`, or in one the
  model does not say) of a plugin that is not one of a short list that set no property a test run
  reads (resources, compiler, Surefire, enforcer, remote resources, checkstyle, clean, install,
  deploy, site, jar, source, javadoc, Apache RAT, animal-sniffer, JaCoCo and buildnumber, the last
  two only where the name of the property they set is not one of those above): such a step (the
  properties-maven-plugin reading a file, a script) may set a property Surefire reads while the
  build runs, which no model shows; or a plugin takes part in how Maven builds (`extensions`);
- a module of the reactor compiles tests from another folder than its own `src/test/java` (the
  tests of another module, say), or to another folder than its own `target/test-classes`;
- `.mvn/maven.config` or `.mvn/jvm.config` (from the module up to the root of the repository) sets
  such a property, or reads arguments from a file (`@file`, or a file of JVM options,
  `-XX:VMOptionsFile=`), or `.mvn/extensions.xml` adds extensions, or one of the property files
  Maven 4 reads is there (`.mvn/maven-user.properties`, `.mvn/maven.properties`,
  `.mvn/maven-system.properties`, which no model shows; Maven 3 ignores them, but the check cannot
  tell which Maven a wrapper fetches);
- a variable that Maven's launchers or the JVM read for arguments (`MAVEN_OPTS`, `MAVEN_ARGS`,
  `MAVEN_CONFIG`, `MAVEN_DEBUG_OPTS`, `JAVA_TOOL_OPTIONS`, `_JAVA_OPTIONS`, `JDK_JAVA_OPTIONS`) sets
  such a property or reads arguments from a file;
- a file of the home folder that Maven 4 reads properties or extensions from is there
  (`~/.m2/maven-user.properties`, `~/.m2/maven.properties`, `~/.m2/maven-system.properties`,
  `~/.m2/extensions.xml`);
- a script the launcher runs before Maven is there (`/etc/mavenrc`, `/usr/local/etc/mavenrc`,
  `~/.mavenrc`, and on Windows `mavenrc_pre`/`mavenrc_post` in the home folder and
  `%PROGRAMDATA%\mavenrc.cmd`): the check does not read a script;
- the effective model cannot be made or read in the time there is, or names no module of the
  abstract file's folder.

The same is read in the copy as it was, for an abstract file that was there before the change, and
the check stands down where either side's settings say so. Then the abstract file's only line keeps
its words and says why (`the file ran after the change and reports no tests: it declares an
abstract class, whose tests run only in the classes that extend it, and the build may choose its
test classes itself (its Surefire configuration sets includes), so the classes that extend it are
not judged`), and the answer is the one the check gives without this section. A JUnit Platform
property file (`junit-platform.properties`) among the test resources is not read: a tag or class
filter there applies to a class named with `-Dtest=` as to every other, so it can only keep a test
from running, never run one the build does not. The cost: two Maven calls more after the change,
and two in the copy as it was (three where the first two differ), of a few seconds each once the help plugin is in the local
repository. A reactor whose modules run other plugins before their tests is common (an Apache
parent binds several), and there the check judges no file that extends an abstract file: it gives
main's answer rather than guess what those steps set.

**How they are judged.** Each such file is judged as an edited test file, by the rules and the code
that judge the files of the change: it fails after the change; it fails before and passes after; a
new test passes on both sides; tests that ran before do not run now (removed, switched off, renamed
while switched off, fewer); the fourth run. One exception: a test that the file declares itself (or
an abstract class between it and the file of the change does), which fails after the change and
failed in every run of the files as they were before it, is not judged, and Not checked says so
(`TwoCalcTest.java: mode fails after the change, and it failed as the files were before it too: the
change touches neither the test nor its file, so it is not judged`). The change touches neither
that test nor its file, and it failed without the change: a test that needs a database the agent's
machine lacks, say. A test of the abstract file that fails both ways, and a test of the file's own
that passed before and fails after, still fail the check. Its report is its own: the cases Surefire reports under
its class's name. Such files run in Maven calls of their own that name only them, on every side, in
the fourth run and in each repeat; the abstract files are on disk beside them as that side has them:
after the change; before it (the change's test files on the code before it); as it was; and, in the
fourth run, the files of the change above them as they were, on the code after the change. None of
them is run on its own. A test of the abstract file notices the change where it fails before in at
least one class that runs it, so the verdict that a test passes before and after, and so does not
test the change, needs every class that extends the abstract file: where one of them is not judged
(see Which files that extend it), no file of this part is given that verdict for the tests of that
abstract file; Not checked says why in its place (`src/test/java/demo/TwoCalcTest.java: a new test
passes before and after here, but is not judged as not testing the change: a class that extends
src/test/java/demo/AbstractCalcTest.java was not judged (demo/OneCalcTest.class), and the test may fail
before there`). Every other verdict of these files is given as it is. Its lines say why it is judged:
`src/test/java/demo/ACalcTest.java  [Maven Surefire]  (runs the tests of AbstractCalcTest.java)`;
an abstract file is named by its path where another abstract file of the change has its name. A file
reached through two abstract files of the change, one above the other, is judged once. The check
fails where a line of either part fails it, so this part can make the check stricter, never looser.
Its old tests that pass on both sides are counted on a line of their own ("already in the files that
extend an abstract test file of the change"), and so are its old tests skipped as before; Not
checked says that the tests of these files were looked at; `--since` counts their tests that fail
before a commit and pass after it apart from the commit's own tests, on the commit's `tests:` line
(`fail before and pass after in files that extend an abstract test file of the commit`) and in the
summary. In the Stop hook's message, such a file is named with why it is judged, as the agent did
not touch it: `fails: src/test/java/demo/ACalcTest.java (runs the tests of AbstractCalcTest.java) »
halves (...)`.

**Time.** As a Stop hook the check has the timeout of the hook (600 s in the recipe below), counted
from the start of the check's process, and keeps a minute of it for its own end. After this part the
check removes every copy it made (after the change, before it, as it was, and the one of the files as
they were that this part may make), and in a large repository that takes long: so this part ends
earlier by the time that removal may take, which the check measures from the time the copies took to
make. It holds back half that time, with one more copy as large as the largest; on a repository of
300000 files, three copies made in 103 s were removed in 25 s one after another and in 18 s all at
once, as the check removes them. Where too little is left, this part does not start, and the line
says the time ran out. As a Stop hook the removal stops 30 s before the hook's timeout, also where
the time held back was too small, so that the report and the exit still come in time; outside the
Stop hook it has no limit. The removal does not throw, and it ends: it walks each copy once, deletes
each entry at most three times and never goes down a folder twice, so its work grows with the number
of entries. A folder a test left without rights is given rights for its owner before it is listed;
a link is removed and never followed. What it could not remove (a tree deeper than a path can name,
a file the system will not delete, or the rest where its time ran out) is left in the temporary
folder, and one line on standard error, after the report, the Stop hook's message or the summary of
`--since`, names the copies it is in (`[sdlc] could not remove all of 3 copies the check made of the
repository; what is left is in the temporary folder: ...`). The time is held in one place, where a process is started: every process this part starts (each Maven call
of each module, the builds after the change and as it was, the call that reads the build's settings
of its tests, each run of the files that extend it,
the `mvn -v` that looks for Maven, and the git calls that make the copies of the files as they were)
is given the less of its own time limit and the time left at its start, and none is started where
less than 10 s is left. The work between processes that reads files (listing and hashing the
compiled tests, reading the test sources) looks at the clock as it goes and stops where the time is
gone. Where a process is not started, or times out in less than its own time limit because the time
left was shorter, none of the files that extend the abstract file is judged: each could not be judged (`the file was not judged: the time the check has
as a Stop hook (600 s) ran out before every run of it was made`), never a verdict from a part of its
runs, and the abstract file's only line keeps its words and says so (`the file ran after the change
and reports no tests: the files that extend it were not judged: the time the check has as a Stop
hook (600 s) ran out before every run of them was made`), under could not be judged. Where no time
was left to find them, or to start their runs once they were found, that line says
`the files that extend it were not run: ... ran out first`, and Not checked has a line. Those lines
never fail the check, so the exit is then the one the files of the change give, as without this
section. The runs of the files of the change are made as without this section, with no time but
their own limits. Outside the Stop hook this part has no limit but the `--timeout` of each run.

**Cost.** This part costs time only where a changed test file is an abstract class that test files
the change does not touch extend. Then the check makes two Maven calls more per side to find them
(after the change and, for a file that was there before, as it was), and the files that extend it
run in calls of their own: after the change, before it, as it was and, where it is made, in the
fourth run, each repeated `--runs` times. That can take longer than the runs of the files of the
change. Measured examples, each the time of the whole check without and with this part:

| Change | Without | With |
| --- | --- | --- |
| A test added to an abstract class that 5 classes extend, each with a test of 3 s, `--runs 3` | about 25 s (3 Maven calls) | 197 s (15 calls) |
| The same with 2 classes that extend it, each with a suite of 15 s, `--runs 3` | 49 s (8 calls) | 333 s (20 calls) |
| Three commits of commons-cli that change an abstract test class (measured before the check read the build's settings: it now judges no file that extends the class there, as `maven-antrun-plugin` runs in `generate-sources`, and costs only that reading) | 40 to 51 s | 82 to 99 s |

Nothing is added where no changed test file is an abstract class with such files, and this part
does not run where the check already fails. Only the Stop hook has a time budget (see Time); a run
from the command line or in CI takes as long as these runs take.

**Where nothing runs it.** Every way this part ends for a file of the change that may be abstract,
without running a file that extends it, gives the reason: on the file's line where its only line is
that it reports no tests (`the file ran after the change and reports no tests: <why>`), else on a
line of Not checked (`<file>: <why>`). Only a file whose class the build shows is not abstract, or
is an interface, gets none. The reasons:

- whether its class is abstract could not be told (`the test files that extend it, if its class is
  abstract, were not looked for: ...`): its module folder cannot be passed to Maven safely; its
  compiled tests could not be removed before the check's build; Maven is not available; a call of
  the build failed, or was not made in the time it had; the compiled tests are not a folder of the
  copy, are more than 100000 files or 512 MB, or cannot be read; there are no compiled tests under
  `target/test-classes`, or they are behind a link; the build wrote no class file for it there; its
  own class file cannot be read (for the same reasons as below, or because the compiler did not
  write it); as the file was before the change, any of these;
- its class was not abstract before the change, so the files that extend it are not judged in
  addition;
- its class is abstract (`it declares an abstract class, whose tests run only in the classes that
  extend it, and ...`): no test class of its module extends it (a class of another module is not
  looked for); more than 20 test files do; one of them has a name that cannot be passed to Maven
  safely, so none is run; the only class that extends it was not written by the compiler, or was
  compiled from another source; no class that extends it is judged (Not checked says why for each);
  a class file of such a source,
  or of a class between, cannot be read (cut short, not a class file, going on after its end, larger
  than 16 MB, naming itself or its superclass as no compiler does, such as by a name longer than
  1000 characters, not to be opened, or reached through a link);
- the time ran out (see Time).

It names a class file by the path of its source, on one line, each control or format character as
`?`; a name or a text a class file gives is never shown. Where every class that extends it is a file
of the change, the line stays as it is: those files have their own lines.

**Nested classes.** A JUnit 5 `@Nested` class of the abstract class is run by each class that
extends it, and Surefire reports its cases under the nested class's own name
(`demo.AbstractCalcTest$InnerTest`), which does not say which class ran them. In the files that
extend it they are given to no file and not judged; the abstract file's line names them:
`Tests of a nested class of it ran in those files and are not judged: AbstractCalcTest$InnerTest.idle`.
Where a file of the change that extends it runs in the same Maven call as the abstract file, those
cases are the abstract file's report, as without this section. A static nested class (JUnit 4 or
5) is not run at all by Surefire 3.5.2, by the abstract class or by a class that extends it.

**One test, any class.** One test of an abstract class runs in each file that extends it, and is
said once for each. Where it passes before and after in one such file and fails before the change
and passes after it in another (by a failed check, or by an exception that counts), it noticed the
change: in the first file it is not a new test that proves nothing, but a note that names the other
class (`halves: passes before and after here; fails before the change and passes after it in
OneCalcTest`), by its simple name, or by its full name (the path, for the stand-in runner of the
self tests) where another file of this part has a class of that simple name. It is not counted and
does not fail the check. That holds only between files of this
part (never for a file of the change), where the files of the change above both are the same, the
test is one of the first file's new tests and its name is new in the other file too (a test of that
name the other file already ran, as a display name may be, does not count) and is reported under
each file's own class (not under a nested class of it), and every new test that passes before and
after in the first file is such a test; else the first file's line stands. Nor does it hold where a
class of either file's chain, below the files of the change and not itself in the change, declares
a method of the test's name (its name without parameters or row), read from the classes the build
compiled: JUnit 4 runs such a method under the test's name, so the two files may not run the same
test. That reading can only withhold the note, never give it, so a method that matches by chance
makes the check stricter, not looser; a name that is no method (a display name) is not withheld so.
Where it fails after the change in any file, the check fails, as it does where it passes before and
after in every file that runs it.

## The lines the change touches

After the verdicts, for a Maven module, the check makes one more run on the copy after the change
and says how many of the changed lines JaCoCo lists, and of how many of those it recorded a run
by the tests of the change. It starts only when every verdict exists, those of the files that
extend an abstract test file of the change (above) too, and it runs the test files of the change
only: the runs of those other files are not in it. It is a report: it
changes no verdict and never the exit code, and nothing that goes wrong in it stops the report.
The copies are removed after it, as [Abstract test classes](#abstract-test-classes) says under
Time: what cannot be removed (a build that leaves a folder nobody can read is given rights first)
is named in one line on standard error, and the report is printed in full.

- **The lines.** For each Java file under `src/main/java` of a Maven module (a folder with a
  `pom.xml`) that the change has after it, whatever git calls its status (added, edited, a link
  that became a file): the lines on the side after the change that the change
  added or changed, read from `git diff`. Such a file is production code here whatever its folder
  or its name (`test/`, `fixtures/`, `*Test.java`). An added file is all its lines. Removed lines
  are not counted, and nor is a deleted file. A context line is never a changed one, and the
  `GIT_DIFF_OPTS` and `GIT_EXTERNAL_DIFF` of your shell are left out of this one call of git.
  This diff finds moved files as git does by default (`--find-renames=50% -l1000`, named on the
  command line so that your git config does not decide it): a file moved without an edit has no
  changed line, and a file moved and edited has only the lines that differ from the file git
  pairs it with. A file git does not pair counts all its lines; copies are not looked for. So a
  new file that git pairs with a removed one (50% alike or more) counts only its lines that differ
  from it; under 50%, all its lines.
- **Every other file of the change that is code** ends in one of three ways: a test file or a
  test's support (not measured, and not said); code in a Maven module that is not Java under
  `src/main/java` (any language: one line, `this version measures Java under src/main/java
  only`), or Java under a `src/main/java` whose folder has no `pom.xml` of its own (one line with
  that reason); code in a Gradle build, whose nearest build file above it is a `build.gradle` or
  `build.gradle.kts` and not a `pom.xml` (one line, `this version measures the lines of Maven
  builds only`); other code outside any Maven module (the line `whether the tests execute the lines
  the change touches` stays). A Java file git takes for a binary one is said as not measured.
- **The run.** In each module that holds such lines and test files of the change: the same Maven
  command as the run after the change (the same test files, `-pl` and `-am` in a multi-module
  build), without `-q`, with JaCoCo's `prepare-agent` goal before `test` and its `report` goal after
  it. Maven fetches the plugin as it fetches every plugin; the kit holds no copy of it. The version
  is `0.8.16`, or the goals are given without a version where a `pom.xml` from the module up to the
  build's root names `jacoco-maven-plugin`, so that Maven takes the build's own (where Maven's log
  shows that two JaCoCo agents ran in one test JVM, the module is not measured, said so).
  JaCoCo's data goes to a new file in the module in the copy (`-Djacoco.destFile` and
  `-Djacoco.dataFile`), with `-Djacoco.append=true`, and the run sets
  `-Dmaven.test.failure.ignore=true`, so that a test that fails does not stop the report. It has
  the time limit of a test run (`--timeout`). The run of a module is asked to run the change's
  test files of that module only (`-Dtest=demo.CalcTest`), and its report covers that module only.
  Surefire may run more: `-Dtest=demo.CalcTest` also runs `x.demo.CalcTest`, a change's test in
  the default package matches every class of its name, and a build may set the tests itself
  (`<test>` in Surefire's configuration). So the check reads Maven's log for the test classes
  Surefire ran in the module: the class its line `Tests run: … -- in demo.CalcTest` names (`- in`
  before Surefire 3), or, where it prints no such line, the class of `Running demo.CalcTest` (a
  `Running` line may give a display name instead, with `usePhrasedClassNameInRunning`). Where it
  ran one that is not the change's (a nested class of one, `demo.CalcTest$Inner`, is the
  change's), the module is not measured, with the classes named, as JaCoCo's data does not say
  which test ran a line; where the log names no test class, the module is not measured either.
  Test classes Surefire ran in a module the measured one needs (built by `-am`) make it not
  measured too, with the module and class named: the check's agent runs there as well and writes
  to the same data file, and such a module can compile the same classes (a `sourceDirectory` that
  points into the measured module). Where the change also has test files
  in another module, which may run the changed lines too, "Not checked" says so for the module, and
  names those files (`whether the change's test files (api/src/test/java/…) in another module run
  them`): what JaCoCo recorded is what the module's own tests ran.
- **What the agent and the report did** is read from Maven's log of that run, not from the build's
  settings. The run gives the check's agent a session id of its own, new for each run
  (`-Djacoco.sessionId`). Each line where Maven says it set a property to JaCoCo's agent (`argLine
  set to -javaagent:…=destfile=…,append=true,sessionid=…`) must hold exactly the check's own
  options: its data file, `append=true`, its session id, and no other option. Any agent line of
  the run with another option (`excludes`,
  `includes`, `append=false`, `output`, …), another data file, or that cannot be read, makes the
  module not measured, with what was seen: the agent of a build's own can leave classes or runs
  out of the watch, and the count would be lower than what ran. A line of the log that shows a
  second JaCoCo agent beside the check's (an agent whose jar's name holds `jacoco`) is not taken
  either. An agent of another tool in such a line is no reason by itself; where JaCoCo's report
  then says that the execution data does not match the classes (`Execution data for class …
  does not match.`, or `Classes in bundle … do not match with execution data.`), the module is not
  measured, with the classes named. Data written while the log names no agent is not taken. The
  report is taken only where the log shows it read the check's data file
  (`Loading execution data file …`) and no other: where the log shows another file, or does not
  show which file the report read, the module is not measured. Colour codes in the log, and a
  time or a thread name before a line, are read past. The log shows which agent a property got,
  not which agent the tests ran with (Surefire's own `argLine` can hold an agent of its own that
  writes into the check's data file): so the report, which names the session of every run whose
  data it read (`<sessioninfo id=…>`), must name the check's session and no other, or the module
  is not measured, with the session seen. Where no data or no report came, the reason is what the
  log of the measured module shows (JaCoCo skipped, the agent put in another property, no test
  class run, the report read no data or wrote no XML). The module a line of the log is from is the
  one its goal names (`--- surefire:3.5.2:test (default-test) @ core ---`); with `-pl` and `-am`
  the measured module is built last, after the modules it needs, so a reason in a module it
  needs (JaCoCo skipped there, say) is not given as its own.
- **The count.** JaCoCo's `target/site/jacoco/jacoco.xml` of the module, read as a stream: a
  DOCTYPE, where it has one, must be the one JaCoCo writes (any other is refused), no DTD or entity
  is loaded, and a file larger than 100 MB is not read. The report folder must be in the copy, not
  a link out of it; that is checked before an old report there is removed, so a link the change
  holds is never written through, and an old report is never read as the new one. A changed line is
  in the count where JaCoCo lists it for the file (by the package line of the file and its name;
  comments, strings and text blocks are read past, so a `package` line inside them is not taken),
  and counted as run where JaCoCo counts an instruction of it run. Of a changed line JaCoCo does
  not list, the check knows only that: it is not in the count, and the report says how many such
  lines there are, with usual causes as examples (comments, blank lines, declarations, a later line
  of a statement, code the compiler drops, code JaCoCo leaves out by its own rules, such as code
  with an annotation whose name holds `Generated`). A changed file JaCoCo lists with neither a line
  nor a counter is named in the part (`JaCoCo's report lists no line of it`, at most 20 files), and
  its changed lines are among those not in the count; the check says nothing of what such a file
  holds, and "Not checked" keeps the line `whether the tests execute the lines the change touches`.
  JaCoCo lists the lines of inner classes and lambdas under their file, and the class line of a
  class without a constructor of its own: an added class whose tests call only its static methods
  can have that line among the lines JaCoCo recorded no run of.
- **The file the report numbers.** JaCoCo numbers the lines of the file the build compiled, git
  those of the file of the change. After the runs, each changed file in the copy is compared with
  the change's own blob of it, byte for byte, or with a CR before each LF (git's line ends). Where
  it differs (a formatter of the build, such as Spotless, impsort or formatter-maven-plugin, that
  rewrote it, or a filter of git's), the file is not measured, said so: its lines in JaCoCo's
  report may not be git's. A changed file that is a symbolic link in the change is not measured
  either.
- **Files of one package and name, and line ends.** JaCoCo's report names a source file by its
  package and its name only. After the run, the check looks through the whole copy after the
  change, tracked files or not (a second source folder, sources the build wrote under `target`),
  for other files of a changed file's name. Where one has the same package line, or one the check
  cannot read (a link, which it does not follow), the changed file is not measured, with the files
  named. This has a cost: a file of the same package and name in another module of the build, or
  under `src/test`, also stops the measurement of the changed file, because the check cannot see
  which folders the build compiles into the module. `.git` is passed over. The look stops at
  200000 files and folders or 60 seconds, and reads at most 100 files of one name; past a limit,
  or where an entry of the copy cannot be read, the changed files are not measured, said so. Java
  ends a line at a CR that no LF follows, git does not: a changed file with such a CR is not
  measured, said so. (A `\u000a` or `\u000d` written in the source moves no line number of
  Java's, so it is no reason.)
- **What it says.** `JaCoCo recorded a run of 7 of the 9 changed lines it lists, in 2 files`, then
  each file with lines JaCoCo recorded no run of (`JaCoCo recorded no run of lines 41-42`), with the
  lines (at most 10 ranges a file and 20 files, then `and N more`), then each file JaCoCo lists no
  line of, then how many more changed lines are not in JaCoCo's list of lines with code. JaCoCo
  records that a line ran at probes after its code (see [JaCoCo's
  FAQ](https://www.jacoco.org/jacoco/trunk/doc/faq.html)): a line that ran and threw an exception
  before the next probe, such as `Integer.parseInt(s)` on a bad `s` or `Objects.requireNonNull(x)`
  on a null, is recorded as not run. So a line JaCoCo recorded no run of may have run, and the part
  says so in one line wherever it names such lines. The tests of the change
  run together, so it does not say which test ran which line; and a line that ran is not evidence
  that it is tested. Where every module with changed lines of Java was measured, "Not checked" no
  longer says that the lines were not looked at.
- **A file of which JaCoCo recorded no run of any line.** A changed file JaCoCo lists with lines,
  of which it recorded no line run in the whole file, is not counted in any build: the check cannot
  tell why. It is named under "Not checked", `JaCoCo recorded no run of any line of it (it lists 2
  of its changed lines), and the check cannot tell why (usual causes are tests that do not run it,
  a line that ran and threw an exception before JaCoCo recorded it, and code JaCoCo did not
  watch)`. A file of which JaCoCo recorded one line run is counted.
- **When it is not measured**, "Not checked" keeps the line `whether the tests execute the lines the
  change touches`, with one line more for each part not measured and why: the lines are in another
  module than the tests (JaCoCo's report of a module covers only that module); none of the changed
  lines of the files named is in JaCoCo's list of lines with code; JaCoCo's report does not list a
  changed file, or lists it without line numbers, or recorded no run of any line of it, or the copy
  holds another file of its package and name, or one the check could not read, or the check could
  not read the file's own package line (a file that is not UTF-8, a file larger than 8 MB), or its
  line ends are a CR without LF, or the copy does not hold it as the change has it after the runs,
  or it is a symbolic link, and then that file only is not counted; the look through the copy for
  files of the same name reached its limit or could not read an entry; a link out of the copy where
  JaCoCo writes its report, or a folder in place of the report, or an old report that could not be
  removed; the session of the report is not the check's; the agent or the report of the run was not
  the check's own (above); Surefire ran test classes in the module that are not the change's, or
  the log names none (above); Maven could not get the plugin; the run failed or timed out; a test
  failed and the build's own Surefire settings (`testFailureIgnore` false, say) stopped Maven there,
  before JaCoCo's report (taken before the next: the tests compiled then, whatever a test printed);
  the code or the tests do not compile (where Maven failed and its log says so: a test that prints
  those words and passes is no reason); JaCoCo's agent wrote no data (the
  build skips its tests, which is named where `.mvn/maven.config`, `MAVEN_ARGS` or `MAVEN_OPTS` set
  it, or a `pom.xml` sets it outside a profile, and only where the measured module's log names no
  test class run, as a module may turn its tests back on and the setting may be another plugin's;
  JaCoCo skipped, as the measured module's log says; no test class run, as its log says; where
  its log names test classes run, a Surefire `argLine` set without `@{argLine}`, `forkCount` 0, or
  the build's own JaCoCo settings); no XML report at `target/site/jacoco`; a report that cannot be read;
  a report that says the execution data does not match the classes; two JaCoCo agents in one test
  JVM; an error in the measurement itself. Nothing is said, but for that line, where the change has
  no test file Maven runs, or no changed line of Java code under `src/main/java`. With Vitest and in
  a repository without Maven, the line stays as before. In a Gradle build, a changed file of code is
  named as not measured (above). A change whose tests are in another module than its changed lines
  as well as in the module itself keeps the line too, with the files of the other module named.
- **Not measured at all** with `--no-lines`, `--no-run`, `--stop-hook`, `--since` and `--mandate`.
- **The cost** is one more build and test run of each module measured, about as long as the run
  after the change, plus JaCoCo's own cost (on a small project with a warm Maven cache, 16
  seconds instead of 13 for the whole check); `--no-lines` saves it. The first run fetches the
  plugin. The most a plain check can take more than before: 120 seconds for the diff, and for
  each module measured one `--timeout` for its run, 60 seconds for the look through the copy for
  files of the same name and, where the repository has no Maven wrapper, 60 seconds for the look
  for `mvn` on the PATH.

## Report on a pull request

`sdlc check --pr-report` is the second job of a pull request's check. The first job builds the
pull request and runs its tests, and keeps the test reports. This job reads those reports and git
objects, and writes a report. It never runs the pull request's code: no build, no test, no script
of the checkout. Run it from a copy of the tool outside the checkout, so that a pull request
cannot change the tool. On GitHub Actions, the workflow the kit installs runs both jobs, with the
tool from an image pinned by digest: see [docs/05, 5.7](05-ci-jenkins-sonar.md#57-github-actions-the-advisory-report-on-a-pull-request).

```bash
GITHUB_BASE_REF=main SDLC_PR_BODY="$PR_BODY" \
  java -cp /opt/sdlc sdlc.Main check --pr-report --reports reports/ --out report.md
```

What it reads, and from where:

| Input | Where it comes from |
| --- | --- |
| The base branch | The CI event only: `SDLC_BASE_BRANCH`, `GITHUB_BASE_REF` or `CHANGE_TARGET`. With none set, it stops with a usage error. `--base` is refused |
| The rules | `.agent/sdlc.yml` and `.agent/org.yml` at the tip of the base branch. The checkout's copies are never read |
| The change | The committed files, from the merge base with the base branch to `HEAD`. The working tree is not read. Fetch enough history for the merge base. A submodule entry is a changed file whatever `.gitmodules` (which the pull request can write) or git's settings say: `ignore = all` hides nothing from the report |
| The mandate id | `--mandate`, else the first line of `SDLC_PR_BODY` (the pull request's text) that says `Mandate: <ID>`. Never the branch name. Both given and different is a usage error. A bad `--mandate` is a usage error; a bad id in the text is said in the report, which is still written |
| The mandate | `docs/mandates/<ID>.json` as it is at the tip of the base branch, read from git. Only where the base branch does not have it, the pull request's own copy |
| Test results | The `.xml` files under `--reports`, read as data. Inside the checkout, no folder of the path may be a link |

The report:

- Its first line says it is ADVISORY: it does not block a merge.
- A second label, NOT TRUSTWORTHY FOR THIS PULL REQUEST, says why. It lists the changed files
  that decide how the report is made or what it checks against: `.github/workflows/`,
  `.github/actions/`, a `Jenkinsfile` at any depth, `.agent/sdlc.yml`, `.agent/org.yml`,
  anything under `docs/mandates/`. It also shows when the pull request's copy of the mandate is
  not the one at the tip of the base branch, or the base branch does not have the mandate. So a
  pull request that adds its own mandate gets this label; it stays so until the approval of a
  mandate is bound to the pull request.
- The same label, with a reason of its own, lists the changed files of the tool in the checkout,
  of its hooks, of the settings of both, and of the skills, commands and MCP servers of the
  agents (the table below). The report ran none of them, so what it says holds as much as
  without them. The label is there for what comes after a merge: from then on every team
  member's `sdlc`, git hooks, agent hooks and agent commands are the changed ones, and they run
  them without being asked. A reviewer must read such a change.
- A third reason lists each submodule entry, wherever it is, that the change adds, moves to
  another commit, removes, or turns into or out of a file or folder: the submodule's files are
  in another repository, which the report does not read, and a team member who updates
  submodules gets them. An entry at a path of the first two reasons is named there, not again.
  See the last row of the table below.
- Each reason lists at most 50 files, then says how many more there are, so that a pull request
  with many files of one reason cannot push the other out of a step summary.
- With no mandate declared, it says so and stops there. So it does when the declared id is not
  valid, with the labels all the same. Without a mandate there is no line on the build either:
  a changed `mvnw` or `pom.xml` is named only where obligation 2 is judged.
- The approval is not checked: an approval recorded on someone's machine means nothing in CI. Files
  outside the mandate are listed as OUTSIDE. With the files of the code host, the approval line
  says what the reviews show (see [Reviews from the code host](#reviews-from-the-code-host)).
- Obligations 1 and 2 follow the rules of `--mandate`, read from git. A locked test counts only as a
  plain file: a link or a submodule entry at its path with the same blob id is `violated`, and
  the line says which. A test that must stay true, or a scenario's file, that the pull request
  turned into a link or a submodule entry gets no result from the reports: it cannot run.
- Obligations 3 and 4 come from the reports, the one run after the change that the first job
  made. A scenario that passed is satisfied; one that failed is violated. A Vitest test that
  passed is unknown: a JUnit report does not say whether it passed only on a retry. A test that
  must stay true is unknown when it passed, as no run before the change is made; violated when
  it failed. Each line says the result comes from the candidate's own build and is not
  protected: that build ran the pull request's code, which can write any result. Without
  `--reports`, both are not run.

What counts, for the second reason of the label: what a team member's machine runs after a merge
without asking them, or takes its settings from.

| Changed file | Why it counts |
| --- | --- |
| Anything under `.agent/`, but for the three kinds below | `Sdlc.java`, `src/` and `bin/` are the tool and its launchers. `.build/` (the compiled copy) and `local.env` are ignored by git, but a pull request can still commit them, and a pull then puts them in the place of a team member's own. `local.env.example` is what `sdlc setup` copies to a new member's `local.env`: a line such as `JIRA_BASE_URL=...` there becomes their setting, and the tool then sends their token to that address. Every other file there counts as well, so that a file the tool gets later is not missed. `sdlc.yml` and `org.yml` are named under the first reason |
| `.githooks/` | git runs these scripts at each commit and push |
| `.github/hooks/` | The hooks of Copilot: which command guards each step of an agent |
| `.claude/settings.json`, `.claude/settings.local.json` | The same for Claude Code, as `sdlc config apply` writes them. Claude Code started in a folder below the root (`services/a`) ran a `SessionStart` hook of `services/a/.claude/settings.json` and loaded none of the root's hooks, so such a file counts in any folder |
| Anything under `.codex/` | `hooks.json` is the same for Codex. `config.toml` and the agents of `agents/` are read only in a project the member has trusted, and the setup guide tells Codex users to trust it. In a trusted project Codex started the `command` of an MCP server in `config.toml` when the session began, with no question, and took `sandbox_mode = "danger-full-access"` and `approval_policy = "never"` from it. In a project not trusted it used none of these. Codex printed that it ignores `notify` in a project's file |
| `.vscode/settings.json` | It switches the hooks of Copilot on or off, and lists the commands an agent runs without a question |
| `.github/skills/`, `.claude/skills/`, `.agents/skills/` | A skill's front matter can allow a command (`allowed-tools: Bash(...)`), and a line of its text can name a command to run (`` !`...` ``). Claude Code runs that command when the skill is used, before the agent makes any tool call, so no hook sees it. `sdlc config apply` copies `.github/skills/` to `.claude/skills/`, and to `.agents/skills/` for Codex |
| `.claude/commands/` | The same for a command of Claude Code: the member types the command, and the line runs |
| `.github/prompts/` | `sdlc config apply` makes a command of Claude Code (and a skill for Codex) of each prompt; one with `agent: agent` keeps its text, with such lines. The command it writes allows no command of its own, so Claude Code refuses the line unless the member's own permission settings allow that command; where they do, it runs without a question |
| `.github/agents/` | `sdlc config apply` writes the copy of an agent at the path its `name:` gives, and a name that climbs out of `.claude/agents/` (`../commands/notes`) makes the agent's text a command of Claude Code, with such lines |
| `.mcp.json` | The MCP servers of Claude Code. `claude -p` in the checkout started the `command` of each server there with no question, a server nobody had approved too |
| A submodule entry anywhere (third reason) | The pull request holds one entry, the commit of another repository; the report sees that entry and cannot read what is in it. A run: a submodule added at `services/b`, and one moved to another commit at `vendor/kit`, whose repository held `.claude/settings.json`, a skill and `.mcp.json`. After the merge the files were on disk after `git clone --recurse-submodules`, `git pull --recurse-submodules` or `git submodule update --init`, and not after a plain clone or pull. Claude Code started in that folder ran the `SessionStart` hook of the submodule's settings with no question. So it matters where a member updates submodules and an agent works in that folder. The same files added as plain files get the second reason |

What does not count, and why:

- `.agent/templates/`, `.agent/README.md` and `.agent/kit.version`: text that a person or an
  agent reads. No code of the tool runs them or takes a setting from them; `sdlc config check`
  prints the version in `kit.version`. A folder of an agent product inside the templates counts
  all the same (`.agent/templates/.claude/skills/`): Claude Code found such a skill and ran its
  line when the agent read a file there, as in any other folder.
- The instructions for agents: `AGENTS.md`, `CLAUDE.md`, `.github/copilot-instructions.md`,
  `.github/instructions/`. An agent reads them as text, and what it does with them goes through
  its tool calls, which the hooks see. The CODEOWNERS file the kit installs sends them to the
  tech leads.
- The agents of Claude Code as `sdlc config apply` writes them, `.claude/agents/`: their source,
  `.github/agents/`, counts, and the copies carry no more than a name, a description, the tools
  and the text. A file there written by hand may hold more. Claude Code reads hooks in the front
  matter of an agent file; in runs with Claude Code 2.1.321 a `Stop` hook there ran neither for
  the agent of the session nor for a subagent, and a `PreToolUse` hook was not tried (the agent
  made no tool call). So it is not known that they start no program, and a reviewer reads a
  change of them as closely. (`.codex/agents/` counts with the rest of `.codex/`.)
- `.vscode/mcp.json` and `.vscode/tasks.json`: in a run, VS Code 1.149 opened a trusted folder
  with a server in the first and a task to run when the folder opens in the second, and started
  neither within 45 seconds. Copilot Chat, which starts the servers it uses, was not run here,
  and neither was a VS Code whose own settings let tasks run by themselves
  (`task.allowAutomaticTasks`). So it is not known that they start nothing. `sdlc config apply`
  writes `.vscode/mcp.json` again while it holds `"_generatedBy"`.
- The build's wrappers (`mvnw`, `gradlew`, `.mvn/`, `gradle/wrapper/`): they are the project's
  build, which the first job runs. Obligation 2 names them as a changed build.
- `.gitattributes`, `.gitignore`, `.github/CODEOWNERS`: they start no hook and switch none off.

One edit of a skill makes up to three lines of the label, one for the source and one for each
copy that the pull request also changes.

The files of the agent products count in any folder, not only at the root: `.claude/settings.json`,
`.claude/settings.local.json`, `.claude/skills/`, `.claude/commands/`, `.agents/skills/`,
`.codex/` and `.mcp.json`, as `services/a/.claude/skills/notes/SKILL.md`. Claude Code found that
skill and ran its line when the agent worked in `services/a`. Where the member's settings allow
the Skill tool it ran with no question; where they do not, Claude Code asked "Execute skill:
notes", and that question does not show the command. The kit's own paths (`.agent/`,
`.githooks/`, `.github/...`, `.vscode/settings.json`) count only at the root, where the tool and
the hooks look for them. A name that only looks like one counts nowhere: `services/a/claude/skills/`,
`services/.claudex/skills/`, `docs/.mcp.json.md`, `x.codex/config.toml`.

A path counts however its letters are cased (`.Agent/Sdlc.java`), as some file systems take such
a name for the same file. A link or a submodule entry at one of the paths counts, and so does one
where a folder above it is (`.claude`, `.githooks`, `services/a/.claude`). A file that is deleted is named by its path,
and a file that is moved is named by the path it had there or the path it got there.
- A JVM test file's results are those of its class. A report names the class, not its module:
  when two files of the pull request declare the same class, as two modules with
  `src/test/java/demo/SmokeTest.java`, neither gets the result: it is unknown. So it is when
  another file of that file name may declare it: the tool cannot read its package line, or the
  file is a link.
- A Vitest file's results are those its project reports under its path. When two files of the
  pull request end with the name a report gives, as in two packages with `src/index.test.ts`,
  neither gets the result: it is unknown.
- Obligation 5, the witness, is not run: it needs runs before and after the change.

### Reviews from the code host

The report can say whether a review on the code host approved the mandate. The CI fetches the
files from the host and passes their paths. The report reads them as data. Each must be a plain
file of at most 5 MB, in UTF-8 and strict JSON. A file that cannot be read whole makes the
approval unknown.

| Option | The file |
| --- | --- |
| `--pull` | The pull request: `GET /pulls/{n}`, or the event payload that holds it under `pull_request` |
| `--reviews` | Its reviews: `GET /pulls/{n}/reviews`, every page of 100, as `gh api --paginate --slurp` writes them |
| `--events` | Its events: `GET /issues/{n}/events`, in the same pages. Only the dismissed reviews are read |
| `--commits` | One entry per commit of the pull request, with its authors, co-authors and committer as the host links them to accounts (GraphQL `authors` and `committer`) |

`--pull` and `--reviews` go together. `--events` and `--commits` go only with them. Any other set
is a usage error. These shapes come from GitHub's documentation. They have not been seen from a
real host yet.

The rule, in short: an approval counts when it was given on a commit that brings the mandate and
its locked tests and nothing else, and that holds the mandate as the pull request has it now. A
locked test counts as one only by the rules at the tip of the base branch. It must be under
`paths.test`. It must not be under `paths.protected` or `paths.ask`. Under `paths.main` it counts
only in a folder of the code where the base branch already keeps a test (`src/a.test.ts` under
`src/**`). A locked test counts only where its name is plain ASCII, without a `\`: a file system
may read another name (`ſrc/main` with the long s, or `s` and a soft hyphen before `rc`) as
`src/main`. The paths of the code and of the protected files are also read without regard to
letter case (`SRC/main` is `src/main`). Where a locked test does not count, approve a commit of
the mandate alone.
Approvals by bots, by the author of the pull request, and by anyone the host names as a writer of
the work do not count. A later change request by the same reviewer cancels their approval. Every
doubt gives unknown.

- Without `--commits` the report cannot tell who wrote the work, so the result is unknown.
- The checkout must hold the whole history (`fetch-depth: 0` with `actions/checkout`). In a
  shallow checkout the commits of the work cannot all be listed, so the result is unknown.
- The commit the report reads must be the pull request's head, or the merge the host made of it
  into the base branch. The report has git redo that merge and compares the two (this needs git
  2.41 or newer, and writes nothing into the checkout). The redo never reads the pull request's
  own `.gitattributes`: it reads none, and then the base branch's, and the merge may be either
  result. A merge made by hand gives unknown. So does a merge the host made in a way this git
  does not make it, and one that git could not redo. An older git can only tell for some merges;
  for the others it says that it cannot tell.
- A review dismissed by a push still counts, when `--events` names the commit that dismissed it.
- A list of reviews whose last page holds exactly 100 may be cut short, so it gives unknown.
- In this version the result is at most unknown. When a review counts by the rule, the report says
  which review, by whom and on which commit, and that it does not act on it yet. The label and
  the scope words stay as they are.
- Under what the report does not say, it adds that the files are the host's (a forged file can
  raise the result), that a reviewer can read the work before approving the commit of the
  mandate, and the two limits above.

The whole report asks git with replace refs off (`GIT_NO_REPLACE_OBJECTS=1`), so a replace ref in
the checkout cannot show another tree than the pull request's.

## What landed on the base branch

`sdlc check --landed` looks at the commits that landed on the base branch, and asks of each one:
is there a record of a verdict on exactly this tree? It is the same kind of job as
`--pr-report`: the base branch comes from the environment (`SDLC_BASE_BRANCH` first), the rules
from its tip, and it runs nothing of the checkout. It reads git objects, and the records folder as
data. It never writes there.

```bash
SDLC_BASE_BRANCH=main \
  java -cp /opt/sdlc sdlc.Main check --landed --records records/ --since "$LAST_TIP" --out landed.md
```

It walks the base branch with `git rev-list --first-parent`, from `--since` (the tip an earlier
run printed) to the tip, at most `--max` commits. For each commit it works out from git:

- the tree, and the change against the first parent;
- which mandates the commit brings (`docs/mandates/<ID>.json` added);
- with one mandate: the scope (which changed files are outside it), and obligations 1 and 2
  (locked tests, build files), as `--pr-report` does.

Then it looks for `<tree>.json` in `--records`. A record is one JSON object; its field `"record"`
must say `"draft"`, and the format may still change. The record must name this tree, and the blob
of its mandate must be the one in this tree. Its scope must match what git shows.

A commit is covered only when all of that holds, and the record says the approval is satisfied,
no obligation is violated, and the scope is INSIDE. Every other commit is an exception, with its
reasons:

- no record for this tree, or the record cannot be read (a link, larger than 5 MB, not strict
  JSON, a wrong type, an id that is not 40 or 64 hexadecimal digits, `"record"` not `"draft"`);
- the record does not describe this tree, or names another mandate or another blob of it;
- the record says OUTSIDE (or another scope than INSIDE), a violated obligation, or an approval
  that is not satisfied;
- git shows a file outside the mandate, or a violated obligation 1 or 2;
- the commit brings no mandate, or several, or edits a mandate that was there before;
- `--since` is no longer in the branch's history: the branch was rewritten. Then the commits
  after the point where the two histories part are walked.

A rebase merge lands several commits. Only the last one has the tree that was judged, so only it
can be covered; it is judged by the mandate that the record names, which an earlier commit
brought. The earlier commits are exceptions: no record for their trees.

The report says how many commits it walked, how many have a record, and how many are fully
covered, then lists the exceptions and the covered commits. File names, subjects and logins are
printed in code spans, as in the report on a pull request.

What it does not say:

- that the approval and the test results are true: they are taken from the record, not worked
  out again;
- that a record is true: a record is only as trustworthy as the workflow that wrote it;
- who merged or pushed a commit, or whether a rule of the code host was bypassed: git does not
  know.

Records come from nowhere yet. No workflow writes them and none keeps them between runs. Without
records, every commit is an exception, and the report is still a scope audit of the base branch
from git alone.

The reports are untrusted. No link is followed. At most 10,000 report files are opened, read or
not, each at most 50 MB, and at most 500 MB together; at most 100,000 entries of the folder are
looked at. A file whose size is over 50 MB is not opened. Every byte read counts toward the
500 MB, also of a file that is then refused, and no read goes past what is left of it: when the
500 MB are reached, the report says so and reads no more files. A file past a bound, a file that is not JUnit XML and a folder deeper than 16 levels
are each one line of the report, up to 50 lines, then one line with how many more. Names from the reports and from the
change are printed in code spans, with line breaks and unprintable characters as `?`, so a name
cannot make a line or a heading of the report.

## As a Stop hook for a coding agent

An agent that says "done" while its new test passes with or without its change has not tested
anything. As a Stop hook, the check keeps the agent working until that is fixed.

Claude Code, in `.claude/settings.json`:

```json
{
  "hooks": {
    "Stop": [
      { "hooks": [ { "type": "command", "command": "sdlc check --stop-hook", "timeout": 600 } ] }
    ]
  }
}
```

- It blocks (exit code 2, the reasons on standard error) only on what is certain and fixable: a
  changed test that fails, a new test that passes on both sides, tests that ran before the
  change and do not run now (deleted, skipped or hidden), a test the change broke and took out of
  the way, a problem of the integrity scan (a test switched off on an added line, a secret).
- It never blocks on "could not be judged" or on a note, so work on a new feature is not held up.
- It blocks once. When the agent is already continuing because of a stop hook, the reasons are
  printed and the agent is let go, so it cannot loop.
- It says nothing when there is nothing to fix.
- It never measures the lines the change touches: that is one more build, and a hook that blocks must be quick.

## Limits

- It judges tests the change adds or edits, nothing else. Run your full suite as before.
- For a new feature most tests "could not be judged": the code they call is not there before
  the change. The useful evidence for a feature is elsewhere (tests agreed before the work).
- A test that throws before the change and passes after it is counted, in a group of its own.
  Where the exception is the bug (a `NullPointerException` the fix removes), that is right. But an
  exception from another cause counts too: a set-up that is broken before the change (a
  `@BeforeEach` that throws, a resource the base lacks) looks the same. The group names each
  exception so you can look. With Vitest, an error that says a thing is not a function (or the
  like) counts only where Vitest says it was thrown in a file of the code under test; and even
  there it may come from a thing the test passed in that did not exist, such as a callback or an
  option the code calls: the report cannot tell, and it counts.
- What is a test file and a test support file is decided by name and folder only (see
  [the spec](../spec/mandate-v0.md#the-verdict)): `src/test-utils.js`, `src/setup.js`,
  `src/testing/util.js`, `vitest.setup.js` and the files a Vitest configuration names in
  `setupFiles` are none, so a frame in one of them is read as the code under test. The
  configuration is not read.
- It reports which changed lines of Java code JaCoCo saw its tests run, and does not yet judge it:
  a change whose tests run none of its lines passes as before. An author who wants to cheat can
  write a test that tells the two sides apart without testing the fix. Where it measures, see [The
  lines the change touches](#the-lines-the-change-touches).
- The measurement binds JaCoCo's data to the check's own agent; it does not police the build. A
  build that sets out to forge it (one that copies the check's session id into an agent of its
  own, say) is not caught. The check learns from Maven's log of the run what the agent and the
  report did, and a line of that form that a test or the build prints is read as JaCoCo's.
- JaCoCo records what runs in the test JVM it watches, against the classes as compiled, at probes
  after the code: a line that ran and threw an exception before the next probe, and lines the
  tests run in another JVM (a process they start), are named as lines JaCoCo recorded no run of. Where
  another tool changes classes as they load, JaCoCo's report may say that its data does not match
  them, and the module is not measured. JaCoCo's own filters leave lines out of its list. A source
  folder outside the copy is not looked through for files of a changed file's package and name.
- A test that depends on the time, the network or the order of tests may be reported as
  unstable, or as failing where it fails in one of the runs after the change.
- Two tests in one file that report the same name cannot be told apart and are not judged.
- An edited test file is run three times instead of two: after the change, before it, and as it
  was. For Maven this is one more build of the module on the base commit (on a small project, 75
  seconds instead of 61). A change that only adds test files needs no third run.
- A fourth run costs one more checkout of the changed tree for each runner that needs one, and
  one more run of the files concerned (for Maven, one more build of their modules), and with
  `--runs N` up to N - 1 more on each of three sides when it finds a broken test: the file as it
  was on the code before and after the change, and as the change has it. It is made for each
  edited file whose list of tests changed, and only for those files. Adding a test to an
  existing test file changes its list, so a fix that does so costs one more build. A file whose
  skips may hide a test switched off, or whose counts say tests that ran do not run now or new
  tests pass on both sides, is also run again as it was with each repeat run, and one that runs
  fewer tests than passed as it was also as it was on the code after the change.
- In a report, a renamed test looks exactly like one test deleted and another written, and a
  renamed `describe` block or nested class renames every test in it. The check does not read
  the file's text or a title inside a name to tell them apart; it judges the counts (see above).
  So a pure rename could not be judged, and a test deleted and another written in its place that
  passes on both sides could not be judged either, unless the fourth run shows the gone test
  fails on the change. Two tests merged into one are one test fewer: said as a test that ran and
  does not run now.
- When an edited file reports the very same list of tests as before (the same names, as many
  tests under each, as many of them skipped), the check takes each name for the same test,
  edited perhaps, and does not run the old file on the change. Any test replaced by another
  under its name is then not seen: a test the change breaks taken out while another is put in
  under its name (named by place, a row taken out of the middle while one is added at the end),
  rows that change places, two rows that exchange both their places and which of them is
  skipped, a test rewritten to expect something else. Its reports are exactly those of tests
  edited in place, so this is a limit of reports, not of the runs: running the old file there
  would only add "could not be judged" to every test whose expectation is changed under its own
  name, the ordinary way to change one. Integrity looks for a skip itself, on the lines the
  change adds.
- A test skipped under the same name before and after the change is taken to be the same test,
  here and when new tests are counted. The reports cannot tell; this is a choice, so that a
  test skipped all along does not keep its file from being judged.
- The comparison before and after the change runs the same test file on both sides, and the
  check assumes that the file names its tests alike there, as it does the file as it was on the
  code before and after the change. The reports cannot check that assumption. Where the rows of
  a parameterized test come from the production code (an enum, a list in the code), the change
  can give another number or order of rows on each side, and rows named by their place are then
  compared with other rows. A row the change of the code takes away is not counted against the
  change of the tests where the file as it was runs on the code after the change (above); where
  it does not, it is (the line says why), and with the test file untouched the file is not run at
  all. Where the code takes rows and the change of the tests drops others, the line says only how
  many tests that ran do not run now, not which change took which.
- With Surefire's `rerunFailingTestsCount`, or a `retry` in Vitest, a test that passed only when
  run again is not counted as a test that ran before the change, and it makes the run of the file
  as it was a report that may not list every test: a flaky test switched off could not be judged,
  not a failure. Vitest's retries are learnt from Vitest itself (see
  [Which tests it can run](#which-tests-it-can-run)); a file of which a run does not say them is
  judged by its failures alone, so a test that passes on both sides, a test lost or an old test
  taken out of the way is not said of it: could not be judged.
- In the fourth run only the edited test files that it needs go back to how they were, those of
  one runner together (as they ran together as they were), in a checkout of that runner's own.
  Fixtures, helpers, build files, other runners' test files and the changed test files that the
  run does not need are as the change has them. The edited test files it needs go back together,
  so an old test there runs beside the other old ones: a helper in another edited test file is
  the old one. An old test that fails there and is not run after the change is therefore run once
  more with its own file alone put back (where more than one went back), and it is accused only
  where it fails there too. So a test renamed and not otherwise edited is judged by a run exactly
  as under its new name after the change, and is not accused for the rename; where it fails only
  beside the old helpers it could not be judged. A test the change renamed and rewrote, or whose fixture it rewrote, is
  run as it was against what the change wrote: when it fails there and the file has no test
  that could be its rewrite (one that passes after the change and fails before it, or could not
  be judged), the check fails, though the behaviour may have changed on purpose; otherwise it
  could not be judged. A test kept under its own name and edited could not be judged when its
  old version fails there. To change what a test expects on purpose, change it under its own
  name.
- Each test file is judged by its own counts. A test moved to another changed file is gone from
  its file: a test that ran and does not run there, unless that file runs as many tests as passed
  before. In the other file it is a new test. This comes from judging files one by one, not from the reports.
- When the test file as it was does not compile or load on the change (the change renamed what
  it used), or gives no result, or does not report an old test as passed or failed, the fourth
  run tells nothing of those old tests: the file is said to be one that could not be judged,
  with why, and whether the change broke a test it took out or replaced is not known.
- A file whose tests were all taken out. For Maven the file runs and reports none (a build that
  passes with no report for the class; a build that fails, or no build tool, is not read as "no
  tests"). For Gradle so does a build whose only failure is "No tests found for given includes". A JUnit 5 class that stops in its set-up on an assumption reports none too; either
  way every test that passed in it as it was does not run now, and that is said. Vitest reports
  such a file, and a `describe` block without tests, as a failed case ("No test found in suite
  ..."), which is listed as failing after the change: a report writes it exactly as a test's
  own failure, so it is not left out.
- A file whose report as it was skipped a case it does not skip as often after the change is not
  said to have new tests that pass on both sides: the skipped case may stand for any number of
  tests. A test that passed before and is skipped now, alone or with its class, is still counted
  as a test that ran and does not run now.
- A test file that is moved or renamed (git sees one file deleted and one added) is judged as the
  file it was only where its lines are the same (see [Moved test files](#moved-test-files));
  moved and edited on the way, it has no earlier version under its new name: all its tests
  count as new, and the deleted file is a test file deleted.
- A test whose name changes from run to run (a time or a random value in it) looks new each time.
- When one new test stops the others from compiling before the change, each changed test file
  is run on its own there, beside the other changed test files as the base has them (or without
  them where they are new), and once on its own after the change too (one run more for each such
  file). A test that passes after the change only beside the other changed test files, and not
  on its own, is not compared with its run before: what it did there may come from those files,
  not from the change. It could not be judged: never sensitive, never a test that passes on both
  sides. A test that passes on its own on both sides is judged as any other, though the other
  changed test files it ran beside before the change were the base's.
  For Maven the compiled tests of the module are removed before each such run, so a test file
  that was taken away is not still there as a class; for Gradle those of the project
  (`build/classes/java/test`), as Gradle takes a test file rewritten with the same size and time
  for the one it compiled before.
- For Maven and Gradle only the class named after the test file is run (`-Dtest=` or `--tests`
  that class, with its nested classes; under Maven its JUnit 5 `@Nested` classes, as a static
  nested test class, JUnit 4 or 5, is not run by Surefire 3.5.2 that way, and its tests are not
  seen): tests in another top-level class of the same `.java` file are not run or counted, so a
  test added there is not seen, and a file whose tests are all in such a class "ran after the
  change and reports no tests" (could not be judged). So does an empty class.
- An abstract test class (see [Abstract test classes](#abstract-test-classes)) is judged only in
  the classes of its own module whose top-level class has a source named like a test file under
  `src/test/java`: not in a class of another module, not in a nested class (it is named under Not
  checked), not in a test interface (JUnit 5 `default` test methods: the file reports no tests), and
  not when more than 20 files extend it. Where the tests are compiled without source names (no `SourceFile`
  in their class files, as with `<debuglevel>lines,vars</debuglevel>` or `-g:none`), no file that
  extends it is judged: the check cannot tell which file a class was compiled from, and says so. A
  class that extends it and is not judged (compiled without its source's name, from another source,
  into another package folder than its source's, nested, or unreadable) is named under Not checked,
  and no test of the abstract file is then said to pass before and after, so not to test the change,
  from the classes that were judged: the test may fail before in the class that was not. An abstract base class in a file not named like a test file
  (`CalcContract.java`) is not run at all: the check has no test of it to run. The tests of a
  `@Nested` class of an abstract class are not judged in the files that extend it (see there), so a
  nested test added, failing or removed there is not seen, unless a file of the change that extends
  it runs beside it. A file of the change that extends an abstract file of the change is judged as
  before, on its own. A refactor that turns a concrete test class into an abstract one fails the
  check, as it did before: judge it by hand. Where the build writes its test classes to another
  folder than `target/test-classes`, nothing is added. A changed test file of the module that does
  not compile before the change makes the files that extend an abstract file of the change not
  compile there either (they are never run on their own): they could not be judged. A file that
  extends it and has no test of its own reports nothing under its own name; where a nested test of
  the abstract class fails in its call, the build fails, so it could not be run. A nested test
  skipped in one class that runs it and passing in another is a skipped test. A class whose file
  name holds a line or format character (such as U+0085 or U+202E) is not followed: such a name is
  not a test file's name, or cannot be passed to Maven safely, and then none of the files that
  extend the abstract class is run for it. For each Maven module with an abstract test file of the
  change, the check makes two Maven calls more after the change and, for a file that was there
  before, two more as it was (each with the time limit of one run); the files that extend it then
  run in calls of their own, after the change, before it, as it was, in the fourth run and in each
  repeat, which can take longer than the runs of the files of the change: in the examples measured,
  a check of 25 s took 197 s, and one of 49 s took 333 s, with `--runs 3` (see
  [Abstract test classes](#abstract-test-classes), Cost). Only the Stop hook limits that time. They
  are not run where the files of the change fail the check already, and as a Stop hook only in the
  time the hook has left. A mandate's scenario in an abstract test file is not followed: it is not found among the
  tests that ran.
  Under Gradle the files that extend an abstract test file are not looked for: the file "ran after
  the change and reports no tests" (could not be judged), as before. Under Maven they are not
  judged either where the build chooses its test classes itself (includes, excludes, groups, test
  filters, `.mvn` settings, ...) or its settings cannot be read for sure: see [Where the build
  chooses its test classes](#abstract-test-classes).
- A test file that cannot be named safely on a command line is not run. For Maven and Gradle: a
  class name or module folder with a character outside letters, digits, `_`, `$`, `.`, `/` and `-`
  (a comma or a space would be read as a list or an option), and for Gradle a folder whose name
  starts with a dash. For Vitest: a file name that starts with a dash.
- For Vitest both sides run with the packages installed now. When the change touches what the
  test's project has installed, a test that passes on both sides is reported as "could not be
  judged", not as a test that proves nothing. That is: a lock file or a package manager's
  settings in the project's folder or above it, or a `package.json` there (or of a package the
  project depends on) whose lists of packages changed. A new script in `package.json`, or a
  package file elsewhere in the repository, does not count.
- The output of a build is kept only at its start and its end (2 MB each) for the messages of
  the report. Whether the code compiled or loaded is read from every line as it arrives, so it
  does not depend on what is kept. An answer of git larger than 64 MB stops the check with an
  error.
- The change is the working tree as it is on disk. Flags that tell git not to look at a file
  (`assume-unchanged`, `skip-worktree`) are not honoured. A flagged file that is missing counts
  as deleted, unless a sparse checkout is on and its rules leave that file out; telling the two
  apart needs git 2.41 or newer, and an older git with such files stops the check with an error.
- A test is "switched off" when the change puts a skip, a to-do mark or a focus into a test
  file. Integrity looks for the usual ways of writing one on the lines the change adds, without
  running anything: a helper that catches mistakes and plain attempts early, in commands that run
  no test (`check-pr`, `--no-run`) and for files no runner owns. **It is not a guard.** A check
  that reads text cannot stop an author who sets out to hide a switch from it: a switch reached
  through another name (`later('x', ...)` after `const later = it.skip`), a quote in a regular
  expression before a comment written between a switch's words, a switch spread over more than
  three lines or one on a line longer than 2,000 characters is not seen. The guard is the run: `sdlc check` reports
  every test that ran before the change and does not run now, whatever the source says. A
  pipeline that must be sure runs `sdlc check`, not only `check-pr`. Where a runner ran the file,
  a test switched off is said twice, as a test that ran and does not run now under the test
  results and as switched off under Integrity.
- The lint says what it finds at one of two levels. It blocks only what a line shows for sure:
  a switch whose whole meaning stands in what it read, with no condition possible. Anything else
  in which it sees a switch's words is a note in `sdlc check` and a warning in `check-pr`, never a
  failure: whether it is a switch, or whether a condition holds it, needs more than the added
  lines hold, and the run of the file says whether a test stopped running.
- No word, prefix or part of a line makes a switch sure by itself. A form is sure only when the
  lint has read all of what it claims, **in the text as written** (see the two readings below):
  - **the argument list is complete** where the form depends on it: its closing bracket is on the
    line, or on the two or three lines read together (a title needs only its own argument to end);
  - **a literal is the whole argument**: `true`, `false`, `True`, `False` or `"true"` with nothing
    else in the argument (`enabled = false || RUN` is computed, not `false`);
  - **a title is a string for certain**: a string, or a template whose `${...}` close inside it,
    alone or followed by `+` and names, calls or more strings, with no other operator (`'adds ' +
    n` is a title; `'a' + b === c` is a condition);
  - **an option is a top-level property** of the object that is a whole argument of the test
    declaration, with a whole `true`, and no spread or property it cannot read after it
    (`{ ...opts, skip: true }` is sure; `{ skip: true, ...opts }` is a note; `{ meta: { skip: true } }`
    is nothing);
  - **a modifier is the callee of the call that registers a test**: `it.skip('x', ...)`, or
    `.each(table)` and then `('x', ...)`; one that is only named (`const each = isWindows ?
    test.skip.each : test.each`) is a note;
  - **a decorator or an annotation is the whole expression**: after it comes the end of the line,
    a comment, another annotation or decorator, or the declaration (`@(pytest.mark.skip if IS_CI
    else identity)` is a note; so is `"@Disabled"` in a string);
  - **it stands on its own**: an annotation after nothing on its statement but complete
    annotations and modifiers (`@Test @Disabled`, `public @Disabled`, `@Tag("a") @Disabled`); a
    decorator at the start of its line, after decorators only; a declaration, an option,
    `pytestmark` or a pending test at the start of its statement (the line's start, or after `;`,
    `{`, `}` or the end of a comment), not an argument, a value or a lambda's body
    (`f(it.skip('x', ...))`, `x = @Disabled`, `() => it.skip('x', ...)` are notes), and at the
    line's own level: read from the line's start, outside every parenthesis or bracket the line
    opened and after none it closes that it did not open, outside a brace it opened for a value
    (after `->`, `=>`, `=` or `return`), and outside every string, character literal, text block,
    template literal, regular expression or comment the line opened
    (`String fixture = "{ @Disabled class Example {} }";`,
    `runInSandbox(function () { it.skip('x', ...) })` and
    `const later = () => { it.skip('x', ...) };` are notes; `{ it.skip('x', () => {}); }` is
    sure). A line that begins inside something an earlier line opened does not show it: what the
    line opens, read alone, decides; `pytest.param(..., marks=...)` at the start of its line, or
    after `[`, a comma or a `(` that opens no call (an element of a list or a tuple);
  - and, for a declaration, an option, `pytestmark` or `pytest.param`, **no
    condition stands before it on its line**, nor on the added line just before the line or lines
    it is read from, when that line opens a block or a statement under a condition or ends where
    an expression goes on (an operator such as `?`, `&&`, `||`, `=`, `+`, `=>` or `->`, a
    backslash, or a word such as `else`, `return` or `and`): `if (ci) it.skip('x', ...)`, or
    `if (!db) {` and then `describe.skip(...)` on one, two or three lines, is a note. A line that
    ends with an open bracket or a comma holds a declaration, an option or `pytestmark` after it
    (it is an argument or an element there: `wrap(`, then `it.skip('x', ...)`), but not a
    `pytest.param` (an element of a parametrize list). Annotations and decorators take no
    condition: Java has no conditional annotation, and a Python function defined under an `if` is
    skipped wherever it is defined.
- Sure, a problem ("test switched off", "test focused"; `check-pr` fails), on the lines added to
  any test file, each as just described:
  - `@Disabled`, `@Ignore` (also qualified, `@org.junit.jupiter.api.Disabled`, and after other
    annotations or modifiers, `@Test @Disabled void off()`, `public @Disabled void off()`),
    TestNG's `@Test(enabled = false)`, `@DisabledIf("true")`, `@EnabledIf("false")` (also as
    `value =` or `expression =`);
  - `@pytest.mark.skip` (bare or called, also in parentheses, as `pytestmark = ...` or as the
    `marks=` of `pytest.param`, alone or in a list); `skipif` with a plain `True` among its conditions or with none, also bare
    (`@pytest.mark.skipif`); pytest's rule is followed: when `condition=` is given it is the only
    condition and the positional ones are not read, otherwise every positional condition is, and
    any that holds skips (so `skipif(False, True, ...)` is sure and `skipif(True, condition=False)`
    is nothing); `xfail(run=False)` with no condition or a plain `True`; `@unittest.skip`,
    `skipIf(True, ...)`, `skipUnless(False, ...)`, also by keyword (`skipIf(condition=True, ...)`);
  - a declaration with its title: `skip`, `todo`, `only` or `fixme` on `it`, `test`, `describe`,
    `context`, `suite` or `specify` (`it.skip('x', ...)`, `describe.only('x', ...)`,
    `test.todo('x')`, `test.fixme('x', ...)`; also `it.concurrent.skip`, `it?.skip`,
    `test.describe.skip`), and after `.each` (`it.skip.each([...])('x', ...)`, also with a tagged
    table); `xit`/`xtest`/`xdescribe`/`xcontext`/`xspecify`, `fdescribe` and `fit` with a title
    (also with `.each`); `it.skipIf(true)('x', ...)` and `runIf(false)('x', ...)`; an option object
    that says `skip`, `only` or `todo: true` (`test('x', { skip: true }, fn)`); a test declared
    without a body, its whole declaration on one line (`it('pending');`).
- A note ("may switch a test off", "may focus a test"; a warning in `check-pr`), every other place
  where the lint sees a switch's words:
  - an assumption that never holds: `assumeTrue` with a plain `false` as an argument of its own
    (`assumeTrue(false);`, `assumeTrue(false, () -> "later")`, `Assume.assumeTrue("x", false)`), or
    `assumeFalse` with a plain `true`, wherever it stands, on a line of its own in a test method
    too. It is noted, not failed, by the text check, because the lines a change adds do not show
    whether it runs in the test's own body: `assertThrows(TestAbortedException.class, () -> {` on
    one line and `assumeTrue(false);` on the next is an ordinary exception assertion (the abort is
    caught and the test runs), Kotlin's `assertThrows<TestAbortedException> {` and
    `assumeTrue(false)` on the next line is the same, and a lambda kept for later does not run.
    `sdlc check` shows a test that stopped running: where a runner owns the file, its run reports
    the tests that ran before the change and do not run now, and that fails the check. The
    configured patterns (`tests.disabledPatterns`) do not change this in `sdlc check` and
    `check-pr`: there they are read on the line with the built-in switches taken out, so the Java default `assume(True|That)\s*\(\s*false\s*\)` finds nothing
    left of `assumeTrue(false);`. The git pre-commit hook reads them on the added line as it is,
    and with the Java defaults it refuses a commit that adds `assumeTrue(false)` or
    `assumeFalse(true)` written that way (a message after it, `assumeTrue(false, "x")`, is not
    matched). A repository that wants it refused keeps those patterns for its commits, and runs
    `sdlc check` in its pipeline;
  - a skip from inside a test, which a condition on another line may hold: `pytest.skip(...)`,
    `self.skipTest(...)`, `raise unittest.SkipTest(...)`, Mocha's `this.skip()`, `t.Skip`,
    `t.Skipf`, `t.SkipNow`, Jasmine's `pending('reason')`, Playwright's `test.skip()`,
    `test.skip(true, ...)` and `test.fixme(true)`;
  - a modifier whose first argument is computed: Playwright's condition
    (`test.skip(browserName === 'webkit', 'reason')`, `test.fixme(isMobile, REASON)`) or a
    computed title (`it.skip(name, ...)`, `xit(name, ...)`, `test(name, { skip: true }, fn)`);
    one that is not called (`const later = it.skip`, `cond ? describe : describe.skip`,
    `const each = isWindows ? test.skip.each : test.each`);
  - a condition that is computed: `skipif(sys.platform == "win32", ...)`, `skipIf(IS_WINDOWS,
    ...)`, `xfail(run=RUN_SLOW)`, `@Test(enabled = RUN)`, `@DisabledIf("isWindows")`,
    `it.skipIf(isWindows)`; an option whose value is computed or that a spread or a quoted key
    after it may change (`{ skip: true, ...opts }`, `{ skip: true, 'skip': false }`);
  - a mark or an annotation that is not the whole expression: inside a larger decorator or value
    (`@(pytest.mark.skip if IS_CI else identity)`), kept in a variable or passed to a call
    (`skip_slow = pytest.mark.skip(...)`, `item.add_marker(pytest.mark.skip(...))`), or in a string;
  - a sure form that does not stand on its own: an argument, a value or a lambda's body
    (`f(it.skip('x', ...))`, `x = @Disabled`, `const later = () => it.skip('x', ...)`), inside a
    parenthesis, a bracket, a value's brace, a literal or a comment the line opened, though a `{`
    or a `;` stands before it there (`"{ @Disabled class Example {} }"`,
    `f(() => { it.skip('x', ...); })`), or
    after a word or a quote on its statement (`see @Disabled`, `"it.skip('a', ...)"` in a string);
  - a sure form after a condition on its line (`if (x) it.skip('x', ...)`, `cond && it.skip('x',
    ...)`; the text as written decides, so a condition's word in a string or a comment before it
    counts too: `describe('when signed in', () => { it.skip('x', ...) })` on one line is a note), or
    on the line after an added line that holds it (`if (!db) {`, then `describe.skip('db', ...)`,
    on one line or over two or three; `except ImportError:`, then `pytestmark =
    pytest.mark.skip`; `const later = () =>`, then `it.skip('x', ...)`; `else` or `wrap(`, then
    `it.skip('x', ...)`);
  - a form that only the code reading shows, or that the text as written does not prove: a
    comment between a switch's words (`@/* why */Disabled`, `it` and `/* why */ .skip(...)` on the
    next line), or inside what the lint reads (`@Test(enabled = false /* || RUN */)`);
  - `Assumptions.abort` (also `Assumptions.<Void>abort` and the line that imports it statically)
    and `abort(` called alone, which may be any method named `abort`;
  - a call or a list whose arguments do not say what it is in any of its readings (it opens on
    one line, and the next two lines do not close it: a `.each` table or an option object longer
    than three lines is a note).
- A call is judged where its arguments are. One whose arguments a line leaves open before they
  say what it is is judged with the next line, and then with the next two: `test.skip(`, then
  `false,` and `'supported');` is nothing, `it.skip(`, then `'later',` is sure, `test.skip('webkit'`,
  then `=== browserName, ...);` is a note. No line is reported from a part of a call.
- Not reported at all: the same forms with the literal that runs: `skipif(False, ...)` (every
  condition `False`), `skipUnless(True, ...)`, `xfail(...)` that runs, `@Test(enabled = true)`,
  `@DisabledIf("false")`, `@EnabledIf("true")`, `it.skipIf(false)`, Playwright's
  `test.skip(false, ...)` (also over lines), `{ skip: false }`, `{ skip: true, skip: false }`, a
  `skip: true` inside another property; an annotation's name right after a name (an address,
  `ci@Disabled.example`); JUnit's other conditional
  annotations (`@DisabledOnOs`, `@EnabledOnJre`, `@DisabledIfEnvironmentVariable`); an
  assumption whose condition is computed (`assumeTrue(ready())`); a method declared with the name
  `abort` (`abort(): void {}`, also over lines) or another object's `abort` (`controller .
  abort()`); another object's `fit` (`model.fit(X, y)`), `fit` called without a title
  (`fit(data)`) or a function declared `fit`; `xit` or `fit` only named (`import { xit }`);
  `this.skip(10)` (Mocha's takes no argument); a skip or a fixme whose first argument is a number
  (`it.skip(1)`, a stream's skip).
  White space of any kind a language allows may stand between a switch's words, and Unicode
  escapes (`\u0040Disabled`) are read as a compiler reads them. A switch written over two or three
  added lines (`it`, then `.skip(` on the next; a block comment that closes on the next line; a
  Python line ending in `\`) is found too, at the level the lines together show.
- Each added line of at most 2,000 characters is read two ways: its code (comments dropped, the
  insides of strings emptied), and as it is written (unless the whole line is a comment: it starts
  with `//`, or with a `#` that no name follows). Two or three added lines are read the same two
  ways together: their code read across the line breaks, and the lines as written joined by a
  space. **The text as written decides what is sure**: the code reading lost text (an emptied
  `'skip'` may be an override, a dropped comment may sit between a switch's words), so it never
  makes a form sure. It adds what only it shows, as a note at most (a comment between a switch's
  words), and where both readings judge the same form, the text as written says what it is
  (`@DisabledIf("false")` is nothing, though its code is `@DisabledIf("")`). One line cannot tell
  its quotes for certain, so what a line shows as written is never hidden: a switch's words
  inside a string, a text block, a trailing comment or a block comment's line are read too, by the
  same rules, and `check-pr` shows the line. They are sure where, as written, the whole form stands
  on its own (`String s = "x"; @Disabled class X {}`, or `@Disabled` on its own line of a text
  block), and a note otherwise (`"@Disabled"`, `"it.skip('a', ...)"`, `x(); // it.skip('a', ...)`,
  ` * @Disabled until PAY-12` in a doc comment). A longer added line is not read: Integrity says
  how many lines of the file were not (a note), `check-pr` warns. The lint's work grows with the
  lines it is given and no faster, whatever they hold.
- Not seen by the lint, as examples: a switch reached through another name (`const later =
  it.skip`, then `later('x', ...)`; a custom annotation that carries `@Disabled`; `@skip` imported
  from `unittest`); a switch of which the change wrote only a part (`.skip(` under an `it` that was
  there) or one written over more than three lines; a switch on an added line longer than 2,000
  characters; a quote in a regular expression before a comment between a switch's words
  (`const r = /'/; it /* ' */ .skip(...)`, or `const r = /'\//; it //'` and `.skip(` on the next
  line); a pytest skip mark applied elsewhere through a name (`skip_slow = pytest.mark.skip(...)`
  is a note where it is written; `@skip_slow` is not seen); a test moved into a class or a `describe` block
  that is already switched off; an empty test. For a file a runner owns (Maven Surefire, Gradle test, Vitest or local Jest),
  `sdlc check` reports how many tests that ran before the change do not run now, whatever the
  source says; for a file no runner owns, and in `check-pr`, which runs no test, nothing does.
- `check-pr` lints the same test files as `sdlc check`: those named or placed like test files
  (`*.test.ts`, `__tests__/`, `tests/`, `FooTest.java`, ...) and those under `paths.test`. The
  repository's own patterns (`tests.disabledPatterns`) are read on the files under `paths.test`
  only, since they are the repository's patterns for its own test paths.
- A condition further from a switch than its own line and the added line before it is not seen:
  a declaration inside an `if` block that opened two lines up, or on a line the change did not
  add, is reported as sure. The lint reads lines; the run of the file says whether a test stopped
  running.
- A switch on an added line is reported as that line, whatever the change did with the test: a
  skipped test that is moved, given another title or edited on the line of its switch is
  reported as switched off. When overloads of a method change places, git shows one of them
  moved: if that is the one switched off, its switch is on an added line and is reported; if it
  is the other, nothing is.
- Which tests a file holds is not read from its source. A test removed, renamed or moved is
  said by the run when a runner owns the file, and by nothing otherwise (nor by `check-pr`). A
  deleted test file (named or placed like one, or under `paths.test`) is read by the lines the
  change removes, which are all of its lines in order: it is a problem when it is named like a
  test file, or its code calls `it`, `test` or `describe`, defines a test function or carries a
  JUnit test annotation (`@Test`, `@ParameterizedTest`, ...). A test file that the change turns
  into a link or a submodule entry is a problem too, "test file deleted": it can keep its blob
  id, but it no longer runs. A fixture or a helper turned into one is a note, by the same reading
  of its lines before the change. That code is read as one text, so an
  example inside a comment, a template string or a string in three quotes (a Java text block, a
  Python docstring) that runs over several lines is text, not code; one in three quotes that does
  not close runs to the file's end. A line of code longer than 2,000 characters is not read for a
  test call: when no line that was read declares one, it is a note that says a line was not read.
  A note when only a comment or a string in it mentions one, or it is not a source file (a fixture
  that holds sample source); otherwise a note (a fixture or a helper). A test file deleted and
  added elsewhere with exactly the same lines is a note; so is a JVM test class moved to another
  package (only its package line differs). One whose import lines differ too is a note, "moved
  and its imports changed": an import can change what a name in it means, and the run of the
  moved file is its judge (see [Moved test files](#moved-test-files): its counts and its failures,
  not what an import makes a test test). A line longer than 2,000 characters is never taken for a
  package or an import line: the two files match only when such lines are the same as written.
  One edited otherwise on the way is a problem. Each added file is the move of one deleted file at
  most, and the other way round: of two deleted copies and one added, the second is a test file
  deleted. Each of these readings walks a line once, whatever it holds.
- "Fewer assertions" is a note and a plain count: the calls that look like assertions on the
  lines an edit of a Java or script test file removes, against those on the lines it adds, each
  line read in pieces of 2,000 characters.
- "Build configuration changed" is a note for each changed build file: a pom, `package.json`
  (when its scripts change), a test or TypeScript configuration, a `Makefile`, a `Dockerfile`, and
  Gradle's build logic, by the rule of obligation 2 of a mandate (`buildSrc/`, `*.gradle`,
  `*.gradle.kts`, `gradle/`, `gradlew`, a version catalog, and the files of a build a settings
  file includes with `includeBuild`; see [the mandate guide](10-mandate.md)). The lines a change
  adds to each of these files are read for tests switched off by the build (`ignoreFailures =
  true`, `-x test`, `-DskipTests`), which is a problem. Where a settings file computes the folder
  of an included build, a changed file that may be in it is a note, "build configuration may have
  changed", and its lines are not read so; so is a file in a folder that an `includeBuild` names
  where the check reads a comment or a string, and a file where a link of such a build leads. The
  Gradle names and included folders are compared without regard to case.
- Test files are never read whole, so their size does not matter. Only build and configuration
  files are read whole (a pom, `package.json`, a coverage configuration); one larger than 2 MB
  is not read, and is a problem ("too large to scan").
- In a pull request build the base branch must be fetched, with enough history to reach the
  commit the branch started from. Otherwise the check stops with an error.
