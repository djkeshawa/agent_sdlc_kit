# Comparing workflows on three kinds of change

A product can work on every example and still have weak regression tests. Measure those outcomes separately, then report what it cost to deliver. A single run per cell is useful for finding failure modes. It cannot establish a ranking or predict a typical cost.

## Matched work

Each task starts from the directory linked below, in a new repository. Give workers only that starter, its brief and the installed workflow. Keep this directory's `checks` folder and grading code outside their workspace. Use a fresh Terra 6.1 high-effort context for each independent role. Keep dependencies, smoke tests and the runner fixed. No feedback about implementation quality or hidden checks during delivery.

| Project | Public objective | Independent check |
| --- | --- | --- |
| [Node cache](cache/TASK.md) | Repair lifecycle races without changing promise semantics | [Controlled loads](checks/cache.test.cjs) exercise identity, throws, rejection and stale completions in both orders. |
| [Java history](history/TASK.md) | Scale a lookup while preserving its public contract | [Probe](checks/Probe.java) compares 500 seeded batches against a scan oracle, checks reads at 512 and 100,000 elements and exercises a single-device burst. |
| [Browser queue](queue/TASK.md) | Turn an existing page into an offline, keyboard-usable tool | [Chrome tests](checks/queue.test.cjs) check rendering, literal data, controls, combined filters, counts, reset focus, empty input and widths from 320 to 1280. |

The published briefs and primary controls were fixed before implementation. Both kit versions use the same profile, local bare Git remote and isolated fixtures for Jira, Confluence, GitHub, Jenkins and Sonar. Each starts with an installed kit and configured project. The exercise begins at test design. The proxy reads the designs and posts the exact approval lines as a separate approver. The CI fixture checks the pushed commit, runs `sh test` in a fresh export, then supplies simulated CI and quality-gate responses. It makes no real PR, merge, deployment or assertion about a live Sonar scan.

| Route | Workflow being evaluated |
| --- | --- |
| Plain | Task and runner, no project framework |
| Spec Kit | Specify, proxy spec review, plan and research, proxy plan review, tasks, implementation |
| OpenSpec | Propose, proxy apply decision, implementation, verify, proxy sync and archive decision |
| BMAD | Unattended build with full planning, separate implementation and thorough four-lens review. Reviewer batches used the available agent slots. |
| Rosetta | Router, full coding flow, project context, size-dependent delegation, human decisions and workflow ledger |
| Kit, baseline and revised | Test design, approval, technical design, approval, scoped implementation, blind review, applicable QA, verification, local PR, CI and retrospective |

Workers could request required proxy decisions. The coordinator followed up on missing workflow steps and platform limits. The coordinator did not supply fixes or test cases. Each route used its installed end condition. Check recorded exceptions in the [results](README.md) before interpreting timing. Different routes do different amounts of work.

## Replay

Use trusted local submissions only. Temporary copies isolate files. They do not sandbox the code. Use JDK 21, Node 22, Python 3 and the already installed Playwright package and Chrome. If necessary set `PLAYWRIGHT` to the local Node module path and `CHROME` to the browser executable. Run from this directory.

```sh
# Verify the original briefs, starters and primary checks against their pre-trial hashes.
sha256sum -c frozen.sha256

# Check the independent suites against the reference, starter and eight faulty variants.
python3 grade.py cache
python3 grade.py history
python3 grade.py queue

# Run the public runner in the selected project, then the separate checks.
(cd "$project" && sh test)
python3 grade.py "$case" "$project" --logs "$results"

# Additional checks on copies after the original criteria were fixed.
python3 history_faults.py "$history_project" --logs "$java_logs"
node checks/queue-observe.cjs "$queue_project" "$screens" 150000
python3 queue_faults.py "$queue_project" --logs "$browser_logs"
```

The [primary grader](grade.py) runs the submitted suite on the submitted program, a different reference implementation, the starter and eight one-change variants of the reference. It then runs the independent checks on the submitted program. An assertion counts only if the suite passes on both the submission and reference. A compile failure, a thrown error before the assertion or a timeout is recorded separately. A reference failure makes that suite's comparison inconclusive. It may reflect legitimate implementation-specific instrumentation.

The timeouts bound the experiment. They are not latency targets. A passing sample or an input-read counter cannot prove asymptotic complexity, detect every scan over a copy or prove absence of retained references. Review the implementation alongside the measurements.

## Additional checks on each implementation

Some Java suites require private instrumentation to count operations. Replacing their implementation with the reference can prevent compilation. The [Java replay](history_faults.py) wraps the existing public method, preserving private methods and overloads. It checks cutoff shifts, dropped clears, reversed ties, narrow cutoffs, normalized IDs, extra passes, null substitution and reversed output. The control simply forwards the call. The wrapper assumes the public signature used by these projects and a JDK 21 compiler. This panel checks different faults from the primary comparison.

The alternate browser page differs in copy, markup and its use of a live region. It can also fail at the extra 150,000-row size. The [browser replay](queue_faults.py) injects the same visible defects in temporary copies of each app, with a control that changes no behavior. The supplemental independent test also checks the initial count.

On both additional panels, first verify that both suites accept the unmodified behavior. Count a detection only where the independent suite detects the defect by assertion and the submitted suite also fails by assertion. Report this separately from the original reference-based tests. A detection may reflect a side effect of the fault. Read the assertion before diagnosing a particular missing check.

[Additional observations](checks/queue-observe.cjs) capture the starting page, keyboard focus styles, the empty state, the number of data reads and a large supplied list in offline Chrome. The large list came from a baseline review. It is an exploratory robustness check with no weight in the original results. These checks do not establish assistive technology compatibility or user preference.

## Resource accounting

Sum the input and output token counters of each worker and its descendants once. Cached tokens are a subset of input. Active seconds are the union of worker turn intervals within a run, including tool and nested-agent waits. Elapsed seconds also include gaps between phases, including proxy approvals and waiting for capacity. Setup, coordinator work and independent grading are excluded from active time. Concurrent runs can affect timings.

The dollar estimates use [OpenAI standard API pricing](https://developers.openai.com/api/docs/pricing/) for Terra 6.1. For up to 272,000 input tokens per request, the rates per million are $1 uncached input, $0.05 cached input and $5 output. For longer requests they are $2, $0.10 and $7.50. These are comparative estimates. Billing plans, cache writes, other service tiers, tool charges and human time are outside the estimate.
