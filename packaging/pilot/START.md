# Try the SDLC check on one change

Does a new test catch the bug you fixed? Use this local trial to find out before review.
If you need a copy, download
[sdlc-pilot.zip](https://github.com/djkeshawa/agent_sdlc_kit/releases/latest/download/sdlc-pilot.zip).
Extract it **outside your repository**. The portable ZIP needs Java 21+ and Git 2.30+.
A platform pilot ZIP with `runtime/` supplies Java. No agent, account, hooks or kit
installation are required.

**Already have a patch?** Start at step 2. Run one `check` for each version you review.
`check HEAD --isolate` includes the ordinary replay. Choose all options before starting it.
Run the full project suite separately. If a later change touches the code or tests, check it again.

## 1. Run the offline example

Open a terminal in the folder containing this file. With the portable ZIP, run:

```sh
java -jar sdlc-pilot.jar demo
```

If your pilot includes `runtime/`, use `./sdlc-pilot demo` on Linux or macOS, or
`.\sdlc-pilot.cmd demo` on Windows.

The example disables a test in a temporary Git repository, finds the problem, restores the
test and scans again. Expect **REVIEW**, then **No blocking integrity findings**.
The demo exercises the text scan only. It removes its temporary repository afterwards.

## 2. Pick one small bug fix

Start in a **trusted** project with a passing build. Pick a bug fix and its regression
test. Use the same base for all three commands.

| Where is the fix? | Base | What gets checked |
| --- | --- | --- |
| Still in your working tree | `HEAD` | Staged edits, unstaged edits and untracked files Git sees |
| Committed on a feature branch | Your target branch, for example `origin/main` | Changes since the common ancestor, including any local edits |

From the project root, replace the quoted JAR path with the location you extracted.
Start with doctor and scan. Choose one check command when ready to execute project tests.
For independent, warmed Maven or Jest builds choose `--parallel`. Flat Java or CommonJS
projects can combine `--standalone --isolate --parallel`. Keep shared resources sequential.

```sh
java -jar "/path/to/SDLC Pilot/sdlc-pilot.jar" doctor HEAD
java -jar "/path/to/SDLC Pilot/sdlc-pilot.jar" scan HEAD
java -jar "/path/to/SDLC Pilot/sdlc-pilot.jar" check HEAD
```

In PowerShell, use the same syntax with a path such as
`"C:\Tools\SDLC Pilot\sdlc-pilot.jar"`. For a pilot with a runtime, use
`"/path/to/sdlc-pilot" doctor HEAD` on Linux or macOS, or
`& "C:\Tools\pilot\sdlc-pilot.cmd" doctor HEAD` in PowerShell. Use that launcher
for scan and check as well. The full platform bundles provide the full `sdlc` CLI
and are a separate download.

**Start with doctor.** Omit the base to use `HEAD`. This local setup check reads Git
history and looks for build files from your current folder up to the repository root.
For a workspace with several modules, run it from the module you want to check. It does
not install dependencies, run tests or contact team services. Exit 0 means the prerequisites it
detected look available. Exit 2 means review the setup hints. Exit 3 means check the
command, checkout or Git history. A passing setup check cannot guarantee a working build.

**Seeing NO CHANGE after committing?** Run `git branch -a` and use the branch you intend
to merge into in place of `HEAD`. If that branch is missing locally, fetch it through your
usual process. For a shallow checkout, ensure both branches have enough local history
to locate their common ancestor with `git merge-base origin/main HEAD`.

- **scan** inspects the diff for changes such as a deleted test or a disabled check.
  It skips the build. Git can still run filters configured on your machine.
- **check** adds test runs on temporary copies of both versions. Have the project's build
  tools and dependencies ready. It supports Maven Surefire, Gradle's standard Java test task,
  Jest, Vitest, Mocha and `node:test`. Builds can run project code, access your environment, download dependencies
  and update caches. Use the same precautions as a local build. Allow several minutes.
- This JAR has no reporting service. Keep terminal output local. Filenames, test names and
  error details can identify work. Share only the anonymous counts in the feedback sheet.

During **check**, the pilot reports setup, replay and any reviewer test phase on standard error.
It looks for runners for added or modified tests, flags missing or tracked `node_modules` and
checks for the Surefire plugin directory in the default Maven cache. These hints are advisory.
A custom cache may be in use and a populated cache may still lack required versions.

### JavaScript and TypeScript

Use the project's Node version and install its dependencies as usual. The pilot calls
the local Jest, Vitest or Mocha CLI directly, or `node --test`. It needs a runner declared in `package.json`
(`node:test` needs none), an installed `node_modules` tree and permission to create directory symlinks. For TypeScript
and JSX, keep your normal runner transforms in the project configuration. If the package
names both runners, a simple test script like "jest --ci" or "vitest run" selects one.
An ambiguous choice gives INCOMPLETE. The pilot never runs that script or its extra flags.

Try one `.test.js` or `.spec.ts` file first. Jest also supports files in `__tests__`.
The pilot uses the current dependencies for both versions. Run type checks, lint,
browser tests and the full suite separately. For Mocha and `node:test` the pilot takes the setup options of your
test script, such as `--require` and `--import`.

### Choose an independent assertion

You can try this without a project: `java -jar sdlc-pilot.jar cases minimum 50`. It prints
three inputs around the limit and what a rule of at least 50 expects: `49 | reject`,
`50 | accept`, `51 | accept`. Example: the requirement says orders of 50 or more ship free.
Write one test per input and take each expected result from the requirement's words, not
from the code: 49 pays shipping, 50 and 51 ship free. Check the table against the requirement
first: for "more than 50", 50 is rejected, so use `cases minimum 51`. The command only
suggests inputs. It does not read the project or run tests.

For a trusted flat project without a build manifest, try `check HEAD --standalone`.
This adds root-level `*Test.java` main programs (project JDK with javac) and
`*.test.cjs` files using Node assert (local node). It runs project code directly.
One result covers the entire file. A compile error or missing tool is inconclusive.
Doctor can suggest this option when it finds no supported build. Its hints are advisory.

For exact amounts, `cases money 25000 0.125` gives half-up rounding examples in cents.
Use your own maximum and rate. Where the rule leaves room for interpretation, take one
worked example to the owner with the unresolved choices together. Record the agreed
base, rounding step and whether each amount adds or subtracts. Reuse confirmed answers.

For functions that preserve input arrays, `cases arrays` prints a standalone test from
**your** arguments and expected output. Review it before saving it as `ArrayExamplesTest.java`
or `arrays.test.cjs`. For example, prefix these lines with the pilot command.

```text
cases arrays java Numbers.sorted "[[4,1]]" "[1,4]" "[[]]" IllegalArgumentException
cases arrays js numbers.cjs:sorted "[[4,1]]" "[1,4]" "[[]]" RangeError
```

These examples assume an empty input must be rejected. Replace that expectation if
your contract differs. Reuse the printed `checked` function for every call, including
rejections and a second call to check fresh storage. It snapshots each array and
compares it in `finally`. Calling twice before checking the inputs can hide a write
or make the second call throw. In JS the export assertion checks availability only.

For computed scores, use unequal inputs that tie and try both orders. Check that
an alternative tie rule would actually choose a different winner. For large values,
look for two unequal exact scores that round to the same floating-point number.
For iterative limits, exercise a second pass that hits a new limit.
For a length boundary, use `{"length":1000,"fill":7}` in place of an input or expected
array of 1000 sevens. Choose the size from the actual contract (up to 65,536).

### Check individual edits

In a trusted local checkout, run `java -jar sdlc-pilot.jar check HEAD --isolate`.
Add `--standalone` for flat Java or Node projects. This option runs extra builds.
It restores one edit at a time in fresh copies, sampling up to four edits from the
first eight eligible modified Java or JS/TS sources. A block of two to four lines
can split when each line keeps a distinct assignment target or function header
in place. Ambiguous blocks stay together. New files, deleted files and
permission-only changes take no slots.

- **DETECTED** names an assertion that failed when the edit was undone.
- **SURVIVED** means the changed tests still passed. Check the rule at the printed
  line and add a missing regression test if the behavior matters.
- **INCONCLUSIVE** means the tests could not be compared reliably. For example,
  undoing an API change can prevent compilation.

When a helper and a call change together, try `check HEAD --isolate --linked`.
It keeps the individual results and can try up to four same-file pairs in extra copies.
A `LINKED` result describes the pair together. Use the named assertion to check why it
failed. A compiler problem or a mixture of assertions and other errors stays inconclusive.

The pilot tries each edit twice unless the comparison is inconclusive.
Add `--parallel` only for independent Maven, Jest or standalone builds. It can
overlap before/after runs and pairs of edits in separate copies. With a
passing `--acceptance` suite and any plan passing, it also tries surviving edits
against the reviewer tests separately. These observations leave exit codes unchanged.
A green pilot can still have surviving edits. Keep normal review and the full suite.

### Optional reviewer tests

To check a separate rule, put new tests outside your repository. For example, the patch checks
the shipping threshold and a reviewer checks the express exception. Use a path such as
`../review-tests/src/test/java/ExpressTest.java` or `../review-tests/express.test.js`.
Use the same package and imports as a normal test in that position. Then run

```sh
"/path/to/sdlc-pilot" check HEAD --acceptance ../review-tests
```

The pilot loads those files before replay. It runs them once on a fresh copy of the candidate.
Look for `ACCEPTANCE` on each file. A failed or incomplete result prompts REVIEW. A passing
reviewer test cannot supply a missing regression test. Use a trusted project and trusted tests.
The project controls the runner and can read the tests. Keep secrets out of them.

To track the rule as a requirement, save `../review.json` beside the reviewer directory.
For a Java reviewer file with a method named `expressStillCostsExtra`, use

```json
{
  "version": 1,
  "requirements": {
    "SHIP-402": {
      "file": "src/test/java/ExpressTest.java",
      "case": "expressStillCostsExtra"
    }
  }
}
```

```sh
"/path/to/sdlc-pilot" check HEAD --acceptance ../review-tests --review-plan ../review.json
```

Read the `REQUIREMENT` lines alongside every `ACCEPTANCE` line. Omit `case` to use the
whole file. With `--standalone`, files owned by the standalone runner require
that whole-file form. The runner rejects named case selections. Optional `knownFault` has `file`, `find` and `replace` fields for one exact
substitution in a disposable project source copy. The named case must fail by assertion on
that fault. A surviving or inconclusive control requires review. Optional `medianBudgetMs`
compares three fresh single-file runs with a wall-time cap. The initial acceptance run can
count if it ran only that file. The time includes runner and
build startup. Scratch checkout and cleanup are outside the measured time. Use trusted inputs
and a generous budget for your machine. Known faults and budgets together are limited to four.

Use `--strict-review` with both reviewer inputs to require a mapping for every acceptance
file and a detected known fault for each requirement. A skipped, missing or inconclusive
result cannot clear this mode. The existing limit of four faults and timing budgets
combined still applies.

Try `java -jar sdlc-pilot.jar review help` for the local planning commands.

```text
cases rank price:min rating:max id:lex-asc
review complexity src/shipping.js
review faults src/shipping.js
review plan-diff ../before.json ../after.json
review budget SHIP-402 express.test.js baseline 25 7500 8000 9000
```

Prefix each line with the pilot command. Rank contrasts one rule at a time, with exact ties
and boundary examples. For an ordinal ASCII contract, try `Z` vs `a` and `A` vs `a`
with earlier fields tied and both input orders. Assert the winner using the public API.
Avoid locale comparison and case folding only when the contract calls for case-sensitive
ASCII ordering. Teams can put these assertions in [a separate reviewer suite](#optional-reviewer-tests). Source hints are bounded, read-only lexical checks. Fault proposals
contain only unique operator substitutions. Confirm any proposal before adding it to a
plan. Plan diff requests review on any mapping or control change, and matching paths say
nothing about test contents. The budget command emits a V1 plan with a 10,000 ms median
budget for these inputs. For an explicit limit, use `target 10000` in place of the
`baseline` arguments. Use the same runner and environment to collect comparable timing samples.

A new Java API can make the original version fail to compile with the changed test. A
candidate-only line reports the clean execution and the missing baseline result. It leaves
that test's before/after evidence incomplete.

For Maven and Jest projects where two builds can safely share installed dependencies and
run concurrently, try `check HEAD --parallel`. First warm the build cache with the normal
suite. Keep the default sequential mode for tests using shared ports, databases or files.
The same three replay rounds still apply to sensitive tests.

## 3. Read the last line of scan or check

| Result | Exit | What to do |
| --- | --- | --- |
| SCAN ONLY | 0 or 1 | No tests ran. Exit 1 means review an integrity finding. |
| EVIDENCE | 0 | At least one test failed before and passed after. Read the assertions and any notes. |
| REVIEW | 1 | Investigate the named file. Keep meaningful tests even if they pass on both versions. |
| INCOMPLETE or NO CHANGE | 2 | Check the base and the runner. An unsupported test, unstable result or exception may need manual review. |
| Cannot complete or usage | 3 | Check the command, Git history and project configuration. |

For example, a shipping fix changes `total > 50` to `total >= 50`. A new test at 50 catches
the fix. A separate test at 49 protects an existing rule. The pilot reports the latter as
a **NOTE** when an assertion in that file catches the change. In a file with no such evidence
it asks for **REVIEW**. A test that only throws before the fix needs investigation.
The full kit keeps its stricter rule. This pilot does not measure coverage or approve a merge.

For a handoff, add one short paragraph to the review note. Name the approved rule, one
behavior to preserve, its test and the exact command, base and result. Include unresolved
decisions or incomplete evidence. The next developer should confirm the base and rerun
that test before changing the rule.

Run your normal full suite and request review. Fill one row of `feedback.csv` for the change,
including an incomplete or failed attempt. Record active human minutes separately from tool
wait time. Use whole minutes, 0 for none and a blank for unknown. Use yes or no for the
last three fields. A false alarm means you investigated a finding and kept the code unchanged.
Remove the extracted folder when finished. There is no uninstall step in the repository.
