# Reproducing the hard change study

There are three levels of evidence. Start with the published measurements. They take a few seconds to check and require no model or credentials. The executable controls need a local toolchain. Regrading original code also requires the separate submission archive. A fresh comparison needs new agent sessions and will produce different times and programs.

## Check the published numbers

Run from the repository root with Python 3.10 or newer and assertions enabled.

```sh
export CODEROOT="$PWD"
export STUDY="$CODEROOT/docs/experiments/hard-flows"
export PYTHONDONTWRITEBYTECODE=1
python3 "$STUDY/results.py"
```

This regenerates the assignment order, starter and workflow digests, checks every session and both fault panels, verifies the first block against [its frozen hashes](BLOCK1.json) and recomputes the tables. It rejects duplicate and missing assignments. It reads the CSVs and runs no submitted programs.

| Data | What one row means |
| --- | --- |
| [runs](runs.csv) | One delivery with seconds, recorded files, behavior counts and SHA-256 of the API and driver |
| [faults](faults.csv) | One driver and panel, including its reference control, API call count and disjoint outcomes. A blank score on an ineligible driver means unscored. `readonly` is a subset of errors |
| [adapter](adapter.csv) | Same two panels for **all** JS Dispatch drivers with the corrected type transport |
| [reviewer](reviewer.csv) | Faults the independent reviewer examples caught on each platform |
| [flows](flows.csv) | Local and simulated team replay on identical source and test bytes. `compile` and `linked_compile` are subsets of inconclusive trials. The team times in seconds are for the first successful verification, review record, QA record and pre-PR decision |
| [links](links.csv) | Original Jira scenario link and exit codes when the reference changes. `specific` marks a named test |
| [native](native.csv) | Original kit submission with its test driver wrapped in JUnit or Vitest |
| [boundaries](boundaries.csv) | One comparator change. A blank witness gives no proof of equivalence |
| [weak](weak.csv) and [strict](strict.csv) | Deliberate defects on copies of the first six programs, with and without a targeted test |
| [profiles](profiles.csv) | One simulated project configuration, including pre-start and post-start edit decisions |
| [retries](retries.csv) | Three consecutive attempts from one workspace. Counts are cumulative at each step |
| [clients](clients.csv) | Two workspaces sharing one simulated issue tracker. `final` counts matching children only |
| [limits](limits.csv) | Median method time in nanoseconds for a single delivery, scenario and repetition |
| [invariants](invariants.csv) | A delivery on 24 pairs of equivalent inputs. The first error index, if any, is zero-based with each base immediately before its transformed input |
| [exchange](exchange.csv) | One second-block implementation with a matching first-block regression suite. Each pair runs in a fresh directory |
| [costs](costs.csv) | One isolated run of a submitted, borrowed or selected test driver. Position records order and `ns` is elapsed nanoseconds |

`receipt` checks concrete artifacts. The pilot must run doctor, scan and check with linked review. The team route needs a link file and verification record. Spec Kit needs a tasks document, OpenSpec a change directory and validation call, BMAD its output folder, Rosetta a plan, specification or agent document, and the plain route a review note. These checks do not certify every planning step. `other_files` counts all changed or added non-ignored files except the API and its driver, including the review note. `test_calls` counts uses of the supplied runner, including calls from the kit. It excludes ad hoc test commands. Times for check, build and setup are measured separately from coding.

## Run public controls without submissions

Use Linux, Python 3.10+, a JDK 21 with javac and Node 22 on PATH. The reference bridge uses POSIX signals. These checks write temporary files. Use only trusted checkouts. The runner executes local programs with your permissions.

```sh
python3 "$STUDY/safeguards.py"
python3 "$STUDY/corpus.py"
python3 "$STUDY/crosscheck.py"
python3 "$STUDY/controls.py"
python3 "$STUDY/deeper.py" --verify
python3 "$STUDY/limits.py" --check
python3 "$STUDY/invariants.py"
python3 "$STUDY/replay.py"
```

The last command rebuilds the input to selection using only the original first-block eligibility and survival labels. It compares the resulting choices byte for byte, executes both reviewer packs against both panels and checks the recorded reviewer coverage.

## Run the Jira experiments offline

From the same shell, use a fresh scratch directory on each attempt. Run the installer from the research branch. It reads that checkout's kit template and creates new repositories only in `./arena/fixtures/java` and `./arena/fixtures/js`. The branch contains the same product as the measured revision. Git, sh, the JDK and Python must be available. The fixture uses local Git repositories, test hooks, sample identities and loopback HTTP on ephemeral ports. It requires no real Jira, Confluence or GitHub credentials.

```sh
mkdir -p "$HOME/sdlc-work"
export RUN="$(mktemp -d "$HOME/sdlc-work/hard.XXXXXXXX")"
export ARENA="$RUN/arena"
cd "$RUN"
python3 "$STUDY/profile.py" java
python3 "$STUDY/profile.py" js
python3 "$STUDY/transitions.py"
python3 "$STUDY/retries.py"
python3 "$STUDY/writers.py"
```

For a quick check, run `writers.py --task dispatch --language js`. The three programs above create `transitions`, `retries` and `clients` directories. They skip completed JSON files. The simultaneous test coordinates the search responses so both callers see a snapshot before either write. The simulator serializes writes. The paged and ambiguous fixtures deliberately vary what a client sees. They are stress cases, with no estimate of their probability on a real site.

## Regrade a trusted archive

The public branch contains digests and measurements. No original agent workspaces, generated solutions, private logs, installed frameworks or service credentials are part of the branch. With an inspected archive of the API and test files under `archive/d01` through `archive/d84`, run the following from its parent.

```sh
python3 "$STUDY/replay.py" --archive archive --ids d01 d05 d29
python3 "$STUDY/replay.py" --archive archive
python3 "$STUDY/invariants.py" --archive archive --output paired.csv
diff -u "$STUDY/invariants.csv" paired.csv
(set -C && python3 "$STUDY/exchange.py" --execute > exchanged.csv)
diff -u "$STUDY/exchange.csv" exchanged.csv
```

Use a separate working directory with no credentials. The two replayers require a real `./archive` directory and the recorded session IDs. They reject symbolic links and stage only the two files whose bytes match the measured digests. The digests identify submissions. They do not make arbitrary code safe.

The replay runs the smoke and submitted tests, grades behavior, reruns the two fault panels and repeats the adapter sensitivity check. The paired comparison reruns the separate [invariance checks](INVARIANTS.md) and writes a new `./paired.csv`. An existing file stops that run.

[exchange.py](exchange.py) pairs each second-block implementation with all seven first-block drivers for the same language and task. It uses the same digest checks and runs the public smoke test before each donor suite. Only drivers that pass on that implementation can add their previously measured assertion detections. Each added detection must have passed the second-block suite silently. Multiple drivers catching the same fault count once. Running the script without `--execute` only calculates the gains from the recorded results.

### Time the extra checks

From the archive parent, `python3 "$STUDY/costs.py" --execute` creates a new `./costs.csv` and prints a summary. It runs the three drivers separately on each held-out implementation. The donor is the one first-block suite with the same workflow, task and language. The reviewer driver uses the cases saved before the second block. Run this when the host is otherwise idle. Use `python3 "$STUDY/costs.py"` to examine the recorded timings without running submissions.

The first round shuffles all 126 combinations with seed 71267. The second reverses the whole order. [The timer](costs.py) wraps the isolated `grade.submitted` call. It includes fresh temporary file setup, any Java compilation, process startup, smoke and driver execution. It excludes code generation, archive validation and driver selection. Average each pair of times for the same program and driver. Sum the two extra driver means per delivery before taking the median across the 21 deliveries per language. Timings vary by host.

### Replay the local and team workflows

To run the flow experiments on preserved submissions, start with the fresh scratch directory and fixtures above, then place the archive directory under `$RUN`, including each `receipt.json`. Set `JAVA_HOME` to a JDK 21 and put its `bin` on PATH.

```sh
cd "$RUN"
python3 "$CODEROOT/packaging/pilot.py" --out "$ARENA/pilot"
python3 -m zipfile -e "$ARENA/pilot/sdlc-pilot.zip" "$ARENA/pilot/kit"
python3 "$STUDY/ticket.py" staged
python3 "$STUDY/local.py"
python3 "$STUDY/gates.py" --stress
python3 "$STUDY/links.py"
python3 "$STUDY/weak.py"
python3 "$STUDY/strict.py"
```

The full CLI uses the compiled kit from each staged project. The strict check copies its classes outside `.agent` so the full CLI selects the disposable project as its root. A missed approval, a broken test link, a stale commit and contradictory QA records are deliberate negative controls. All positive reviews and QA statements belong to the fixture. No PR is sent. The commands that exercise ticket intake use loopback. The per-submission team replay starts from the same approved task and runs offline.

## Collect a fresh comparison

Read the [protocol](PROTOCOL.md) first. Use a separate run directory and prepare the pilot and six staged projects as above. Use existing installations. In this study `HILL` pointed at the previous offline framework cache. Provide these locations before creating any session.

* `$HILL/fw/speckit` contains `.specify` and `.agents` from Spec Kit 1.0.10.
* `$HILL/fw/openspec` contains `openspec` and `.agents` from OpenSpec 2.4.1. `OPEN_BIN` is the absolute path to its CLI.
* `$HILL/fw/bmad` contains the BMAD 7.2.1 scaffold with `_bmad`, `_bmad-output` and `.agents`. Use the local renderer with uv and cached Python 3.13. `$HILL/localwheels` holds the Jinja2 3.1.6 and MarkupSafe 3.0.3 wheels.
* `$HILL/fw/rosetta` contains the Grid Dynamics Rosetta 3.1.34 skills and Codex configuration.

The measured host used JDK 21.0.10 and Node 22.22.3. Rebuilding a JAR or framework scaffold can change hashes. Preserve any such differences with the new results. The assignment plan and public inputs for the recorded comparison are identified by [FREEZE.json](FREEZE.json).

```sh
python3 "$STUDY/prepare.py" > plan.json
python3 "$STUDY/prepare.py" --create
```

For each planned ID start a fresh session with the [same instruction](SESSION.md) and `PROJECT` set to `$ARENA/agent/dNN`. Match the block and order, keeping at most three active. The test runners record commands and the agent writes the start and finish receipts. Collect completed submissions with `python3 "$STUDY/collect.py"`. Inspect missing or invalid results before calculating a score. Save `choices.json` from `python3 "$STUDY/transfer.py"` after all first-block grades and **before** starting the second block or running the additional fault panel. Do not overwrite the original study.

Collect all 84 submissions and finish the local, team, link and strict experiments above before tabulating. The native checks require a warmed Maven 3.9.11 cache under `HARD_M2` and a Vitest 3.2.7 `node_modules` tree under `HARD_NODE`. [native.py](native.py) specifies the JUnit and plugin versions. No installation is attempted. The source replacements in [weak.py](weak.py) match the original six programs exactly. Choose new equivalent replacements for a fresh set of programs and validate them separately.

```sh
python3 "$STUDY/collect.py"
python3 "$STUDY/deeper.py"
python3 "$STUDY/adapter.py"
python3 "$STUDY/boundaries.py"
python3 "$STUDY/native.py"
python3 "$STUDY/limits.py"
python3 "$STUDY/tabulate.py" --output published
```

Run the load tests serially after other jobs. The tabulator expects the recorded experiment's file layout and passing controls. If a task is incomplete, diagnose and retain the failure before changing an assumption. The published report checker and replayers are pinned to the measured submissions. A fresh study needs its own registration, first-block hashes, choices and delivery digest in a separate copy. For that study, move its validated `paired.csv` to `published/invariants.csv` before calculating the report.

## Changes after registration

The [original registration](https://github.com/djkeshawa/agent_sdlc_kit/tree/a3865ebba7fba66cac4e98fc21776be60477b16b/docs/experiments/hard-flows) and [FREEZE.json](FREEZE.json) preserve the exact files used before the first delivery. After review, three registered programs changed. [integrity.py](integrity.py) checks the original registration digest, the three revised file digests and the original digests of every other registered file. It also pins all 84 records in `runs.csv`.

* The assignment oracle starts with the feasible solution that leaves every job unmatched. The generated corpus hashes and independent answer checks stayed identical.
* The grader takes filenames from the six known task and language pairs. The arbitrary command-line file arguments were removed. Use the replay and collection commands above.
* The fixture installer uses fixed locations and filters the child environment with explicit prefixes and suffixes. [safeguards.py](safeguards.py) tests path restrictions, file identity and protection against overwrites without executing a submission.

## Corrections during the study

* The original Dispatch test bridge converted boxed JS numbers into primitive numbers in transit. [adapter.py](adapter.py) reproduces the loss and separately reruns all JS Dispatch suites with types checked before serialization. [integrity.py](integrity.py) requires every originally eligible result to stay identical.
* An early strict-review dry run launched the full CLI from another project's `.agent` directory. That selected the wrong root. We discarded the trial, changed the launcher to match the standalone tests and repeated both CLIs in clean copies.
* In a dry run, the simulator held a lock while waiting for the second client. The barrier timed out. The measured fixture takes each snapshot under the lock and releases it while waiting for the other reader. Both clients see the same state before either can write. No timed-out trial enters the published client results.
