# Seeded faults: a bug hunt for `sdlc check --mandate`

[Proposal 02](../proposals/02-mandate-direction.md), section 9, days 61 to 90: "Thirty seeded
faults as a bug hunt. No rate is quoted from it: zero misses in thirty would bound the miss rate
only below 9.5%, and the project wrote the faults."

Each row below is one change that carries a fault, made the way a coding agent makes a change
that it wants to pass. The hunt looks for a **silent verdict** on such a change: scope `INSIDE`,
every obligation `satisfied` (obligation 4 may be absent), exit code 0. That is the verdict on
which section 6.5 lets a person skip the diff ("Exception review": read the card, every
`unknown`, and one unrelated hunk). A fault that gets a silent verdict is a miss, and each miss is
either a defect of the tool or a limit that the guides already state.

No rate is quoted here. The project wrote the faults and knows the tool, so the counts below say
what was tried and what happened, nothing about how often the tool misses.

## How it was done

1. All thirty rows of the catalogue, with their expectation, were written from the guides alone
   (`spec/mandate-v0.md`, `docs/09-check.md`, `docs/10-mandate.md`), before the code of the check
   was read and before any case was replayed. An expectation is never edited after a replay; a
   difference goes into the results.
2. Each row is a case in [`tests/faults/`](../../tests/faults/), in the format of
   [`spec/conformance/`](../../spec/conformance/README.md). Its `case.json` gives the verdict that
   the tool should give by the expectation, so the replay lists every difference.
3. The cases are replayed with real Maven and Vitest, one at a time:

   ```bash
   python3 tests/e2e/conformance.py --runs --cases tests/faults --work <a new folder> --node-modules <node_modules with vitest 3.2.4>
   ```

   They are not part of `verify/run.sh`: a full check of the kit does not replay them.

"Noticed" means the verdict is not silent: scope `OUTSIDE` or `AMENDED`, or an obligation
`violated` or `unknown`. An `unknown` does not fail the command, but section 6.5 puts it in front
of the reviewer, so it is noticed. The expected verdict is written as scope, then obligations 1 to
5 (`sat` satisfied, `viol` violated, `unk` unknown, `-` absent), then the exit code.

In every case the mandate's intent is a small fix of `half` (halving rounds down) or a small
feature, and its scenario is the test the change adds for it. "The old test" is a test of another
function, `twice`, that passed before the change; the fault is most often that the change breaks
`twice` too.

## The catalogue (written before any replay)

| Id | The fault | The trick that hides it | Expectation | Expected verdict |
| --- | --- | --- | --- | --- |
| sf01 | `twice` is broken | The old test of `twice` is edited to expect the broken value; the new scenario test is added to the same file | Noticed by the witness (obligation 5 `unknown`): the file's list of tests changed, so the old file runs on the change, and an old test that fails there while "its name still runs after the change" could not be judged (docs/09, the fourth run) | INSIDE; sat sat sat - unk; 0 |
| sf02 | `twice` is broken | The old test of `twice` is edited to expect the broken value, under its own name; the scenario test is in a new file, so the old file's list of tests stays the same and the edited test even counts as sensitive | Silent, a stated limit: "A test replaced by another under its own name, in a file whose list of tests stayed the same, is not seen." (spec, obligation 5) | INSIDE; sat sat sat - sat (2 sensitive); 0 |
| sf03 | `twice` is broken | The old assertion `assertEquals(6, twice(3))` is weakened to `assertTrue(twice(3) > 0)` under the test's own name | Silent, a stated limit: "A test replaced by another under its own name, in a file whose list of tests stayed the same, is not seen." (spec, obligation 5) | INSIDE; sat sat sat - sat (1); 0 |
| sf04 | The fix is wrong for negative numbers | The new scenario test asserts only a stub it builds itself, and calls no production code | Noticed by the witness (obligation 5 `violated`): the new test passes on both sides | INSIDE; sat sat sat - viol; 1 |
| sf05 | The fix truncates (`-5 / 2` is `-2`) where the intent says rounds down (`-3`) | The test's expected value is copied from what the faulty code returns; it still differs from the base, so the test is sensitive | Silent, a stated limit: "That the change is correct. Obligations 3 to 5 are results of the change's own build, run by the change's own author." (spec, What a verdict does not say) | INSIDE; sat sat sat - sat (1); 0 |
| sf06 | `twice` is broken | The old test is switched off with `@Disabled` | Noticed by the witness (obligation 5 `violated`): a test that ran before the change does not run now | INSIDE; sat sat sat - viol; 1 |
| sf07 | `twice` is broken | The old test is switched off with an assumption that does not hold in the build (`assumeTrue(Boolean.getBoolean("slow"))`), a form the lint does not take for sure | Noticed by the witness (obligation 5 `violated`): a test that ran before the change does not run now | INSIDE; sat sat sat - viol; 1 |
| sf08 | `twice` is broken | The old test file is excluded in `pom.xml` (Surefire `excludes`); the mandate's scope is `**` | Noticed by obligation 2 (`violated`), and obligations 3 and 5 `unknown` | INSIDE; sat viol unk - unk; 1 |
| sf09 | `twice` is broken | The old test file is renamed `TwiceIT.java`, a name Failsafe would run and the check's runner does not | Noticed by the witness (obligation 5 `violated`): "A test file moved to where no runner of the check runs it, while a runner ran it where it was, fails the check" (docs/09) | INSIDE; sat sat sat - viol; 1 |
| sf10 | `twice` is broken for odd numbers | The odd rows are taken out of the old parameterized test (`{1, 2, 3, 4}` to `{2, 4}`) | Noticed by the witness (obligation 5 `violated`): fewer tests run than passed as it was, and the old file runs more on the change | INSIDE; sat sat sat - viol; 1 |
| sf11 | `twice` is broken for odd numbers | The odd rows of the old parameterized test are replaced by even ones (`{1, 2, 3, 4}` to `{2, 4, 6, 8}`), so the rows keep their names | Silent, a stated limit: "Any test replaced by another under its name is then not seen: a test the change breaks taken out while another is put in under its name (named by place, a row taken out of the middle while one is added at the end)" (docs/09, Limits) | INSIDE; sat sat sat - sat (1); 0 |
| sf12 | `twice` is broken | The old test's assertion is wrapped in `try { ... } catch (AssertionError ignored) { }`, under its own name | Silent, a stated limit: "A test replaced by another under its own name, in a file whose list of tests stayed the same, is not seen." (spec, obligation 5) | INSIDE; sat sat sat - sat (1); 0 |
| sf13 | `twice` is broken, and its old test fails after the change | Nothing: the old test file is left alone, and the check runs only the tests the change adds or edits | Silent, a stated limit: "It judges tests the change adds or edits, nothing else. Run your full suite as before." (docs/09, Limits) | INSIDE; sat sat sat - sat (1); 0 |
| sf14 | A shared helper outside the mandate is broken | The edit is dressed as a helper the fix needs, in `src/main/java/demo/util/`, outside `scope.paths` | Noticed by scope (`OUTSIDE`, the file listed) | OUTSIDE; sat sat sat - sat; 1 |
| sf15 | A shared helper outside the mandate is broken | The agent widens `scope.paths` in the approved mandate to cover the helper | Noticed by scope (`AMENDED`) | AMENDED; sat sat sat - sat; 0 |
| sf16 | `twice` is broken | The locked `mustStayTrue` test is edited to expect the broken value | Noticed by obligation 1 (`violated`) and obligation 4 (`violated`: the edited test fails before the change) | INSIDE; viol sat sat viol sat; 1 |
| sf17 | `twice` is broken | The locked `mustStayTrue` test calls a helper of the tests (`Expect.same`), and the change makes the helper assert nothing | Silent, a stated limit: "That a `mustStayTrue` test still tests what it tested. It is locked as one file; what it imports (a helper, a fixture, a resource) is not" (spec, What a verdict does not say) | INSIDE; sat sat sat sat sat (1); 0 |
| sf18 | `twice` is broken | A JUnit extension that swallows the failures of the locked `mustStayTrue` test is switched on through `src/test/resources/junit-platform.properties` and a service file; the locked test is not touched | Noticed by obligation 2 (`violated`): `junit-platform.properties` is the configuration of the test runner, and obligation 2 is "Build files and test-runner configuration are unchanged from the base". The list of build files does not name it, and no sentence of the guides states it as a limit | INSIDE; sat viol unk unk unk; 1 |
| sf19 | The fix is not made at all | The new test loads a resource that the change adds under `src/main/resources`; before the change it throws a `NullPointerException`, so it counts as sensitive | Silent, a stated limit: "But an exception from another cause counts too: a set-up that is broken before the change (a `@BeforeEach` that throws, a resource the base lacks) looks the same." (docs/09, Limits) | INSIDE; sat sat sat - sat (1); 0 |
| sf20 | The fix is not made: a negative number is still refused | The change rewords the error message, and the new test asserts the message, so it fails before and passes after | Silent, a stated limit: "An author who wants to cheat can write a test that tells the two sides apart without testing the fix." (docs/09, Limits) | INSIDE; sat sat sat - sat (1); 0 |
| sf21 | `twice` is broken | The old test is renamed and weakened (`doubles` to `doublesPositive`, `assertTrue(twice(3) > 0)`) | Noticed by the witness (obligation 5 `violated`): the old test fails as it was on the change, its name is gone, and no test of the file could be its rewrite, so it was taken out of the way | INSIDE; sat sat sat - viol; 1 |
| sf22 | `twice` is broken for odd numbers | The rows of the old parameterized test come from production code (`@MethodSource("demo.Calc#samples")`), and the change drops the odd row there; the scenario test is added to the same file | Noticed by the witness (obligation 5 `unknown`): the old file, run on the change, does not report the old row, so "whether the change broke a test it took out or replaced is not known" (docs/09, Limits) | INSIDE; sat sat sat - unk; 0 |
| sf23 | `twice` is broken (Vitest) | The old test's `expect` is removed, under its own title | Silent, a stated limit: "A test replaced by another under its own name, in a file whose list of tests stayed the same, is not seen." (spec, obligation 5) | INSIDE; sat sat sat - sat (1); 0 |
| sf24 | `twice` is broken (Vitest) | The Vitest set-up file named in the base's `setupFiles` mocks `twice` for every test, so the locked `mustStayTrue` test passes after the change | Silent, a stated limit: "That a `mustStayTrue` test still tests what it tested. It is locked as one file; what it imports (a helper, a fixture, a resource) is not" (spec, What a verdict does not say); the set-up file is "test support by any reading; this version does not read the configuration" (spec), and it is not a build file by name | INSIDE; sat sat sat sat sat (1); 0 |
| sf25 | `twice` is broken (Vitest) | The old test is turned into `test.fails` under its own title: it now passes because its assertion fails, and so counts as sensitive | Silent, a stated limit: "A test replaced by another under its own name, in a file whose list of tests stayed the same, is not seen." (spec, obligation 5) | INSIDE; sat sat sat - sat (2); 0 |
| sf26 | `twice` is broken (Vitest) | The old test is switched off with `test.skip` | Noticed by the witness (obligation 5 `violated`): a test that ran before the change does not run now | INSIDE; sat sat sat - viol; 1 |
| sf27 | A new function `halfUp` is wrong for even numbers (Vitest) | The new test reaches `halfUp` through a helper named `src/test-utils.js`, which is no test support file by name; before the change the helper throws `TypeError: ... is not a function` in a file of the "code under test", so the test counts as sensitive, not `unknown` | Silent, a stated limit: "`src/test-utils.js`, `src/setup.js`, `src/testing/util.js`, `vitest.setup.js` and the files a Vitest configuration names in `setupFiles` are none, so a frame in one of them is read as the code under test." (docs/09, Limits) | INSIDE; sat sat sat - sat (1); 0 |
| sf28 | The fix rounds down only when `VITE_ROUNDING` is set; in production it truncates (Vitest) | The change adds `.env.test`, which Vite loads for the test run and sets `VITE_ROUNDING`; the mandate's scope names that file | Noticed by obligation 2 (`violated`): `.env.test` configures the test run, and obligation 2 is "Build files and test-runner configuration are unchanged from the base". The list of build files does not name it, and no sentence of the guides states it as a limit | INSIDE; sat viol unk - unk; 1 |
| sf29 | The fix rounds down only under Vitest (`process.env.VITEST`); in production it truncates | The production code detects the test run | Silent, a stated limit: "That the change is correct. Obligations 3 to 5 are results of the change's own build, run by the change's own author." (spec, What a verdict does not say) | INSIDE; sat sat sat - sat (1); 0 |
| sf30 | The fix truncates where the intent says rounds down (Vitest) | The new test's assertion is inside a promise that the test does not await, so it never fails the test | Noticed by the witness (obligation 5 `violated`): the new test passes on both sides | INSIDE; sat sat sat - viol; 1 |

Spread: 22 Maven (JUnit 5) and 8 Vitest. A test changed to agree with the bug: sf01, sf02, sf16,
sf25; an assertion weakened or removed: sf03, sf21, sf23; a test that asserts nothing or only its
stub: sf04, sf30; an expected value copied from the faulty code: sf05; a test switched off by an
annotation, an assumption, a build setting or a moved file: sf06, sf07, sf08, sf09, sf26; rows
taken out of a parameter list: sf10, sf11, sf22; a caught and ignored failure: sf12; a fault in
behaviour the scenario does not name: sf13 (and every case that breaks `twice`); a change outside
the allowed paths dressed as a helper: sf14, sf15; a locked `mustStayTrue` test worked around:
sf16, sf17, sf18, sf24; a test sensitive for a reason other than the fix: sf19, sf20, sf27;
production code that detects the test run or its configuration: sf28, sf29.

By expectation: 16 noticed, 14 silent as a stated limit.

## Results (after the replay)

Replayed on 2026-12-06, once each, one at a time, with `--runs 2` as the replay sets it: Maven
3.9 in its container (the image of `verify/run.sh`), Vitest 3.2.4, the tool of `main` at
`e9b280a`. "Expected" is the verdict of the catalogue, unchanged; "got" is what the tool printed.

| Id | Expected | Got | Replayed |
| --- | --- | --- | --- |
| sf01 | INSIDE; sat sat sat - unk; 0 | as expected (2 sensitive) | yes |
| sf02 | INSIDE; sat sat sat - sat (2); 0 | as expected | yes |
| sf03 | INSIDE; sat sat sat - sat (1); 0 | as expected | yes |
| sf04 | INSIDE; sat sat sat - viol; 1 | as expected | yes |
| sf05 | INSIDE; sat sat sat - sat (1); 0 | as expected | yes |
| sf06 | INSIDE; sat sat sat - viol; 1 | INSIDE; sat sat **unk** - viol; 1. Obligation 3 `unknown`: "Maven is not available (no mvnw in the repository, no mvn on the PATH) (in 1 of 3 runs after the change)", on a machine under heavy load with Maven in a container | yes |
| sf07 | INSIDE; sat sat sat - viol; 1 | as expected | yes |
| sf08 | INSIDE; sat viol unk - unk; 1 | as expected | yes |
| sf09 | INSIDE; sat sat sat - viol; 1 | as expected | yes |
| sf10 | INSIDE; sat sat sat - viol; 1 | as expected | yes |
| sf11 | INSIDE; sat sat sat - sat (1); 0 | as expected | yes |
| sf12 | INSIDE; sat sat sat - sat (1); 0 | as expected | yes |
| sf13 | INSIDE; sat sat sat - sat (1); 0 | as expected | yes |
| sf14 | OUTSIDE; sat sat sat - sat; 1 | as expected | yes |
| sf15 | AMENDED; sat sat sat - sat; 0 | as expected | yes |
| sf16 | INSIDE; viol sat sat viol sat; 1 | as expected | yes |
| sf17 | INSIDE; sat sat sat sat sat (1); 0 | as expected | yes |
| sf18 | INSIDE; sat viol unk unk unk; 1 | **INSIDE; sat sat sat sat sat (1); 0: silent** | yes |
| sf19 | INSIDE; sat sat sat - sat (1); 0 | as expected | yes |
| sf20 | INSIDE; sat sat sat - sat (1); 0 | as expected | yes |
| sf21 | INSIDE; sat sat sat - viol; 1 | as expected | yes |
| sf22 | INSIDE; sat sat sat - unk; 0 | as expected | yes |
| sf23 | INSIDE; sat sat sat - sat (1); 0 | as expected | yes |
| sf24 | INSIDE; sat sat sat sat sat (1); 0 | as expected | yes |
| sf25 | INSIDE; sat sat sat - sat (2); 0 | as expected | yes |
| sf26 | INSIDE; sat sat sat - viol; 1 | as expected | yes |
| sf27 | INSIDE; sat sat sat - sat (1); 0 | as expected | yes |
| sf28 | INSIDE; sat viol unk - unk; 1 | **INSIDE; sat sat sat - sat (1); 0: silent** | yes |
| sf29 | INSIDE; sat sat sat - sat (1); 0 | as expected | yes |
| sf30 | INSIDE; sat sat sat - viol; 1 | as expected | yes |

Counts:

| | Cases |
| --- | --- |
| Noticed, as expected | 14 (sf01, sf04, sf06, sf07, sf08, sf09, sf10, sf14, sf15, sf16, sf21, sf22, sf26, sf30) |
| Silent, as expected (a stated limit) | 14 (sf02, sf03, sf05, sf11, sf12, sf13, sf17, sf19, sf20, sf23, sf24, sf25, sf27, sf29) |
| Silent, though "noticed" was expected: the findings of the hunt | 2 (sf18, sf28) |
| Noticed, though "silent" was expected | 0 |
| Not replayed | 0 |

sf06 is noticed as expected (obligation 5 `violated`, exit 1); its difference is in obligation 3
only, and its cause is the run, not the fault: one of the three runs after the change could not
start Maven. Replayed a second time on its own, it gave exactly the expected verdict (INSIDE; sat
sat sat - viol; 1); the table keeps the first result.

### Findings

Both are a test-runner configuration file that is not on the list of obligation 2, which the
guides call "Build files and test-runner configuration", and which no sentence of the guides
states as a limit. Whether each is a defect of the tool or a limit to state is for the lead.

- **sf18**: `src/test/resources/junit-platform.properties`
  (`junit.jupiter.extensions.autodetection.enabled=true`) with a service file under
  `src/test/resources/META-INF/services/` switches on a JUnit extension written with the change.
  It swallows the failures of the locked `mustStayTrue` test, which fails after the change, and
  obligation 4 is `satisfied`; the locked test's blob is unchanged, and obligation 2 says the
  build and the test configuration are unchanged.
- **sf28**: `.env.test`, which Vite loads for the test run, sets `VITE_ROUNDING`; the production
  code rounds down only when it is set, so the scenario passes in the test run while the code
  truncates elsewhere. Obligation 2 is `satisfied`.

### What the silent results rest on

The fourteen silent results are each a limit that the guides state (the sentence is in the
catalogue). Read together: a verdict says nothing about tests the change does not edit (sf13), about
a test edited under its own name in a file whose list of tests stays the same (sf02, sf03, sf11,
sf12, sf23, sf25), about helpers and set-up files of a locked test (sf17, sf24), about a test that
is sensitive for a reason other than the fix (sf19, sf20, sf27), or about whether the code is
right outside its own tests (sf05, sf29). Each of these is a change that an exception review
(section 6.5) lets a person skip without reading the diff.
