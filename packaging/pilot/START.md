# Try the SDLC check on one change

Does a new test catch the bug you fixed? Use this local trial to find out before review.
Extract the ZIP **outside your repository**. You need Git 2.30+ and your usual project tools.
No agent, account, hooks or kit installation are required.

## 1. Run the offline example

Open a terminal in the folder containing this file. Choose the command for your ZIP.

| ZIP contents | Command |
| --- | --- |
| Includes `runtime/` on Linux or macOS | `./sdlc-pilot demo` |
| Includes `runtime/` on Windows | `.\sdlc-pilot.cmd demo` |
| JAR only, with Java 21+ installed | `java -jar sdlc-pilot.jar demo` |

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

From the project directory, replace the launcher path with the one you extracted.

```sh
"/path/to/sdlc-pilot" doctor HEAD
"/path/to/sdlc-pilot" scan HEAD
"/path/to/sdlc-pilot" check HEAD
```

In PowerShell use `& "C:\Tools\pilot\sdlc-pilot.cmd" check HEAD`.
With the portable JAR use `java -jar "/path/to/sdlc-pilot.jar" check HEAD`.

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
  Jest and Vitest. Builds can run project code, access your environment, download dependencies
  and update caches. Use the same precautions as a local build. Allow several minutes.
- This JAR has no reporting service. Keep terminal output local. Filenames, test names and
  error details can identify work. Share only the anonymous counts in the feedback sheet.

During **check**, the pilot reports setup, replay and any reviewer test phase on standard error.
It looks for runners for added or modified tests, flags missing or tracked `node_modules` and
checks for the Surefire plugin directory in the default Maven cache. These hints are advisory.
A custom cache may be in use and a populated cache may still lack required versions.

### JavaScript and TypeScript

Use the project's Node version and install its dependencies as usual. The pilot calls
the local Jest or Vitest CLI directly. It needs a runner declared in `package.json`,
an installed `node_modules` tree and permission to create directory symlinks. For TypeScript
and JSX, keep your normal runner transforms in the project configuration. If the package
names both runners, a simple test script like "jest --ci" or "vitest run" selects one.
An ambiguous choice gives INCOMPLETE. The pilot never runs that script or its extra flags.

Try one `.test.js` or `.spec.ts` file first. Jest also supports files in `__tests__`.
The pilot uses the current dependencies for both versions. Run type checks, lint,
browser tests and the full suite separately.

### Choose an independent assertion

Before Git setup, try `java -jar sdlc-pilot.jar cases quota 7`. If the requirement
allows one refund per ID, write a separate test that charges 7, cancels, retries
and cancels again. Assert that the second cancellation fails and the balance
stays at 7. Check the example against the quoted rule before using it.
The command suggests inputs without reading the project or running tests.

For a trusted flat project without a build manifest, try `check HEAD --standalone`.
This adds root-level `*Test.java` main programs (project JDK with javac) and
`*.test.cjs` files using Node assert (local node). It runs project code directly.
One result covers the entire file. A compile error or missing tool is inconclusive.
Doctor checks the usual builds only.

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
cases rank time:min cost:min hops:min id:lex-asc
review complexity src/shipping.js
review faults src/shipping.js
review plan-diff ../before.json ../after.json
review budget SHIP-402 express.test.js baseline 25 7500 8000 9000
```

Prefix each line with the pilot command. Rank contrasts one rule at a time, with exact ties
and boundary examples. Source hints are bounded, read-only lexical checks. Fault proposals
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

Run your normal full suite and request review. Fill one row of `feedback.csv` for the change,
including an incomplete or failed attempt. Record active human minutes separately from tool
wait time. Use whole minutes, 0 for none and a blank for unknown. Use yes or no for the
last three fields. A false alarm means you investigated a finding and kept the code unchanged.
Remove the extracted folder when finished. There is no uninstall step in the repository.
