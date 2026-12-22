# The $50 shipping bug

Open [index.html](index.html) in a browser. It works offline. **Play** advances through 15 scenes in about four minutes. Use the arrow keys for a live talk, **N** for presenter notes, **Esc** to dismiss a dialog and **Home** to restart. External references need a connection.

## Give the demo

1. **Ask for a vote.** An agent says it fixed free standard shipping from $50. The build passes. Who would merge?
2. **Remove the fix.** The $60 test still passes. Show the same comparison at $50. Ask which other delivery rule matters. Open **Try a different order**, switch to express and compare $49, $50 and $51. The calculator illustrates the rules in JavaScript. The four recorded checks come from the Java pilot.
3. **Put a person in the loop.** For a single-task Jira Bug, show the approved page and the regression evidence the PR gate expects. Then change the brief to a new shipping tier across two components. Identify the QE lead, tech lead and human merger. The team scenes illustrate the [documented process](https://github.com/djkeshawa/agent_sdlc_kit/blob/cde126e553578db99ba94a8fb92fbf0da3fb9233/docs/04-daily-workflow.md).
4. **Show the trade-off.** Compare tools by job before looking at speed. The kit carried more rules into a new session in the small trial. The other workflows were faster. Neither kit run finished the new-build task.
5. **Run a decision exercise.** In Impact, set avoided rework to zero. Ask the team how often a finding would have to prevent real rework to justify setup and review. At the example 45 minutes saved and 5 minutes overhead, just over 11% of patches must avoid rework to free ongoing human time. Setup and machine costs are additional.
6. **Leave with an experiment.** Export the CSV. Compare similar changes in one service, one row per attempt. Use baseline, local and team as separate workflows. Record setup once, measure active review separately from waiting, and use blank cells for unknown results. Track confirmed catches, false alarms and follow-up fixes through a release cycle. Avoid customer data and source code.

## Run the four checks

The offline bundle includes the pilot under `pilot/`. To build it separately, use a clean checkout of [cde126e](https://github.com/djkeshawa/agent_sdlc_kit/tree/cde126e553578db99ba94a8fb92fbf0da3fb9233) and run `python3 packaging/pilot.py` at its root. Extract `dist/sdlc-pilot.zip` outside the target project. This revision contains [PR 67](https://github.com/djkeshawa/agent_sdlc_kit/pull/67) and [PR 68](https://github.com/djkeshawa/agent_sdlc_kit/pull/68).

Use Python 3.10+, Git 2.30+ and a full JDK 21+ with `java` and `javac` on PATH. From the extracted demo folder run

```sh
python3 replay.py pilot/sdlc-pilot.jar
```

The script makes a temporary Git repository with one local base commit and runs the pilot four times. It checks exit codes, test findings and reviewer results. It needs no Jira, AI agent, project dependencies or remote. The packaged `java -jar pilot/sdlc-pilot.jar demo` is a different, scan-only example.

| Changed test | Reviewer test on patch | Outcome | One local run |
| --- | --- | --- | --- |
| Standard at $60 passes on both versions | None | REVIEW | 0.83 s |
| Standard at $50 fails before, passes after | None | EVIDENCE | 2.09 s |
| Standard at $50 catches the change | Express incorrectly costs $0 | REVIEW | 2.45 s |
| Standard at $50 catches the change | Express correctly costs $12 | EVIDENCE | 2.41 s |

These times cover each pilot command on a tiny standalone Java example, including compilation. They exclude creating the example and writing the code. They do not estimate application build times. The timed run used Linux, Git 2.34.1 and OpenJDK 21.0.13.1 with a temporary launcher for the installed Java compiler module. The pilot JAR was built from unchanged source. Its SHA-256 is `c645580caa2a8a1324605827221ce958275666a720c01c35217e6a02fff335e2`.

The installer tests ran separately on Java 21 in a disposable directory. That test build omitted the Java 17 compiler target because the local runtime lacks its reference symbols. The tests covered preview, first installation, joining, resuming and conflicts. No live organization was configured. The bundle excludes this test installer.

## Comparison evidence

The comparison uses three internal experiments on earlier versions. The source notes are local research files, separate from the merged snapshot and the offline bundle. The slides include the reported results and methods. The new one-page route has no head-to-head timing here.

| Experiment | Original record | Reading the results |
| --- | --- | --- |
| Rules at review, 11 Dec 2026 | `docs/research/kit-trials/memory-trial.md`, stages 3–4 | Strict scores out of six for kit 6, 5, BMAD 3, 3, 5, 3, Spec Kit 3, 3 and Rosetta 3, 3. Time sums both tickets and excludes separate setup. Some runs had no commit to judge. Rosetta used different helper models. |
| Unclear timesheet, 10–11 Dec | `docs/research/kit-trials/comparison.md`, round 3 and PR 55 | Compares after owner feedback. Includes two completed kit reruns. The earlier 77-minute kit attempt stopped before QA. The lead intervened for plain and Spec Kit. |
| Pagoda day, 9 Dec | `docs/experiments/pagoda-report.md` | One attempt per setup. Times include estimates. The lead played the approver and ended the kit attempts early. The local contestant used a full agent workflow with approvals off. |

The official [BMAD Method](https://github.com/bmad-code-org/BMAD-METHOD), [GitHub Spec Kit](https://github.com/github/spec-kit), [OpenSpec](https://github.com/Fission-AI/OpenSpec) and [Grid Dynamics Rosetta](https://github.com/griddynamics/rosetta) descriptions inform the workflow comparison. OpenSpec has no result in these trials. The editable impact figures are hypothetical.
