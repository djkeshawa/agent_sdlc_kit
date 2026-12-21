# Which changes improved delivery?

**The product checks alone could not separate the workflows.** In the matched comparison all 21 programs passed the independent tests. Twenty workflows finished. BMAD stopped on the Java task, so we tested its last candidate separately. Stronger differences appeared in which defects each regression suite caught, what the reviewer corrected and how much work each route used.

Read the [audit and improvement plan](AUDIT.md), [method and replay commands](PROTOCOL.md) and [engine timings](PERFORMANCE.md). Download [one row per run](results.csv), [one row per fault](faults.csv), [kit handoffs](kit.csv) or [the file fingerprints](sources.csv). All projects used Terra 6.1 at high effort. Each original workflow ran once per task.

## The matched comparison

Every entry under a task measures how often **the submitted tests failed by assertion** on eight intentionally faulty versions of a program. Higher is better on the same task and panel. There is no combined score. A blank result in the data means the control failed. An error or a timeout is a distinct signal. Counting those as successful assertions would inflate the results.

| Workflow | Node cache | Java history | Java on a copy | Browser on a copy | Active time | Tokens | Estimated USD |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Plain | 6/8 | 7/8 | 8/8 | 7/8 | 2m 11s | 343,198 | 0.056 |
| Spec Kit | 6/8 | — | 7/8 | 6/8 | 9m 00s | 2,720,512 | 0.355 |
| OpenSpec | 6/8 | 8/8 | 8/8 | 7/8 | 9m 20s | 2,710,265 | 0.333 |
| BMAD (Java blocked) | 5/8 | — | 7/8 | 8/8 | 23m 47s | 13,872,042 | 1.409 |
| Rosetta | 7/8 | 8/8 | 8/8 | 8/8 | 10m 53s | 5,275,568 | 0.556 |
| Original kit | 7/8 | 8/8 | 8/8 | 8/8 | 26m 38s | 6,997,941 | 0.816 |
| Revised kit | 7/8 | 7/8 | 8/8 | 8/8 | 23m 06s | 6,005,828 | 0.725 |

Node and the first Java column use an alternate reference implementation. Spec Kit and BMAD used Java instrumentation outside the public contract, so their tests would not compile against the reference. All seven browser suites failed against the alternate page. The page differs in markup and copy, and it cannot handle a large extra case. That makes the browser reference comparison inconclusive.

The two columns marked “on a copy” use separate, later checks on each submission. First the independent and submitted suites must both pass the unmodified control. The independent suite must then fail by assertion for each injected defect. The Java panel exercises different faults. The browser panel includes a wrong initial count and a missing live region. These panels cannot replace the original results.

Active time is the sum of the three runs, counting overlapping workers once per run. For the blocked Java run, the time and tokens include the work through the stop. [OpenAI standard API prices](https://developers.openai.com/api/docs/pricing/) give comparative estimates based on the recorded cached, uncached and output tokens. They do not measure an invoice. [The protocol](PROTOCOL.md#resource-accounting) defines the boundaries. The CSV also includes elapsed time, which can be much longer when the coordinator is serving other workflows.

## What explains the differences?

The implementations converged on similar designs. All eight Java projects indexed ticks per device and used a floor lookup. The cache solutions used maps and promises. This limits what passing behavior alone can tell us about the choice of framework.

- **Plain** finished all three tasks fastest. Its browser tests let a missing live region through. The Java suite timed out on the repeated scan. Its program still passed the large-input test.
- **Spec Kit** produced three specs, plans and completed task lists. Its Java tests missed extra passes in the public method. Its browser tests missed the live-region and initial-count faults.
- **OpenSpec** archived all three changes with completed tasks and updated specs. Its Java tests detected all eight faults in both panels. Its browser suite missed the live-region change.
- **BMAD** delivered the cache and queue. The Java review and repair cycle stopped after iteration six exceeded the limit of five. The plan records a recurring objection that counting key comparisons cannot rule out a scan over a copy, and questions the package-visible instrumentation. That candidate passed the independent checks. Its Java tests missed device-case normalization and its cache tests allowed unrelated keys to be cleared.
- **Rosetta** recorded its small-change workflow and proxy approvals. Its Java and browser tests detected all the additional faults. Like Spec Kit, the queue crashed on an extra 150,000-record input. That size was suggested by a review after the primary test was fixed. It has no weight in the original scores.
- **Original kit** recorded a blocking browser failure and a second review. It delivered a working large queue, detected all eight Java faults and caught all eight browser faults on a copy. Its source indexes omitted the approved technical designs.
- **Revised kit** included both approved documents in all three indexes. It matched the original kit on the cache and browser results. Its Java suite allowed a future reading when the device existed but no reading qualified yet. That problem occurred in a deliberately faulty implementation. The delivered program returned the correct result.

### How much did the revision save?

Compared with the original kit, the first revision used **14.2% fewer tokens, 13.3% less active time and 11.2% lower estimated cost** across these three runs. The cache run used more tokens and took slightly longer. Much of the saving came from the browser task, where the original kit needed two review rounds. End-to-end elapsed time including gaps increased, from 39m 49s to 51m 58s across the three runs. Neither timing is a reliable prediction from one observation per cell.

Two cache faults can also make a test fail with an unhandled error. The original and revised kit suites both stopped on every fault. Each produced seven assertion failures and one other error, on different faults. A suite that lets a synchronous exception escape can detect a problem yet give a much worse diagnosis than one that explicitly checks the promise contract.

## Follow-up with a fresh set of workers

After seeing the first results, we made the review guide easier to locate and asked QE to check distinct reasons for the same outcome. We also corrected document reads and the packaged parser. We froze those changes at `ba7d2d9d` and repeated only the kit, in new projects with new workers. The original tasks and independent checks were unchanged. The first comparison above stays intact.

| Workflow | Node cache | Java history | Java on a copy | Browser on a copy | Active time | Tokens | Estimated USD |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Kit repeat | 6/8 | 8/8 | 8/8 | 7/8 | 30m 48s | 7,868,065 | 0.915 |

The follow-up Java suite caught the earlier missed case and all eight reference faults. The cache suite stopped on all eight faulty versions but only six produced assertion failures. The two other errors occurred when a loader threw or a failed entry was retained. All three first reviewers referenced the installed review guide in this repeat.

The repeated browser suite exceeded the primary 35-second limit under load. Its public CI run had passed all 12 tests. The independent product probe passed and both controls on the additional panel passed. On that panel the suite caught seven defects by assertion. The status-filter defect timed out at 60 seconds. Both timeouts remain in the data.

The queue reviewer reproduced the large-list failure, requested a change and retested the repair. QA verified nine required end-to-end scenarios. It left its separate manual scenario marked skipped. The reviewer inspected the narrow layout and the implementer inspected both widths. After handoff the evaluator inspected the page at 320 and 768 px with a long unbroken title containing markup. The entire title wrapped, the controls remained visible, the search focus outline was clear, and the live count displayed one of two records. Keyboard reset restored both records and moved focus to search. This checks the rendered page and keyboard behavior. Screen reader announcements were not tested.

The repeat needed **30m 48s of active time and $0.915** across the three tasks, exceeding both earlier kit totals. The browser project required a second implementation and review. Other jobs were competing for the same machine. With only one run per setup we cannot separate framework effects, model variation and system load. The repeat provides no evidence for a general cost reduction.

This is evidence about particular runs on known tasks. A general improvement would need repeated blind trials on unseen projects. The last [document fix](AUDIT.md#how-documents-reach-the-next-role) was exercised separately against all nine saved kit states.

Across all 24 projects we reconciled 120 worker records and 141 turns. They used 45,793,419 tokens, including 43,979,361 cached input tokens and 287,717 output tokens. The estimated cost was $4.249 for the matched runs and $0.915 for the repeat, $5.164 in total. The interval from the first worker start to the last finish was 1h 40m 34s with multiple projects running concurrently.

### Did the exported projects still work?

All 24 passed [a fresh run of `sh test`](replays.csv) after we checked the 48 implementation and regression files against their recorded hashes and compared the unchanged starter files. The `submitted` column in [the original data](results.csv) records the regression suite alone during grading. The public runner includes the smoke tests and used a separate 240-second limit. These results include the blocked BMAD candidate and do not change its workflow status.

The [browser retries](retries.csv) help interpret the two timeouts. The unchanged suite passed in 17.95 seconds under its original 35-second limit. With the status filter disabled it again exceeded 60 seconds. With a 180-second limit the log contained assertion failures and the process ended after 96.76 seconds. Running the existing `filters by status` test alone passed on the control in 1.74 seconds and failed by assertion on the fault in 1.79 seconds. The test covered the defect. The whole suite did not return a result within the scoring limit, so the score stays at 7/8.

### Where did the kit tokens go?

The [role breakdown](roles.csv) groups the 52 kit workers by their assigned job. It includes the feature orchestrator's own usage, with implementers, reviewers and QA counted separately. Repairs go to implementation and repeat reviews go to review. The coordinator running the study is excluded. The three columns represent different deliveries, including a second round on the original and repeat browser projects.

| Role | Original tokens | Revised tokens | Repeat tokens |
| --- | ---: | ---: | ---: |
| Test design | 610,308 | 739,928 | 559,435 |
| Technical design | 707,121 | 990,085 | 593,966 |
| Orchestration | 2,666,983 | 2,333,402 | 2,883,655 |
| Implementation | 1,627,483 | 980,318 | 2,072,987 |
| Review | 1,085,431 | 684,391 | 1,363,722 |
| QA | 300,615 | 277,704 | 394,300 |

The orchestrator used the most tokens in all three groups. Across the nine kit projects it accounted for 37.8% of tokens and 26.8% of estimated worker cost. About 98.1% of its input was cached. Its job includes verification, tracking approvals and running the PR and CI loop. This identifies where to look for repeated work. It does not tell us how much of that work can be removed.

## How closely did the workers follow their procedures?

The evidence includes files, review verdicts, commit hashes and local service records. We also checked worker command activity for reading guides and using the tools. A command mentioning a guide does not prove the worker followed every instruction in it. We cannot reconstruct private judgment or certify every internal step.

| Route | What was verified and where the trial differed |
| --- | --- |
| Plain | No framework instructions. Each project retained its original brief, runner and public tests. |
| Spec Kit 1.0.10 | Specification, review decisions, plan, research, tasks and implementation. All 21 listed implementation tasks across the three projects are marked complete. |
| OpenSpec 2.4.1 | Proposal, decision to apply, implementation, verification, sync and archive. All three archives and final specifications exist. |
| BMAD 7.2.1 | Full plan and separate implementation with four review perspectives in batches due to worker capacity. We asked the workflow to resume after a premature stop on Java. It reached its own limit. The plan says blocked. |
| Rosetta | All three ledgers record the small route. Design and planning were combined where permitted. Two used messages for design. The queue has a separate design note. Project context files were absent. The local-only setup excluded live research, and the requested common model took precedence over role defaults. |
| Kit | Separate QE and design workers, two version-specific proxy approvals, scoped task, independent review, applicable QA, verification, local PR, simulated checks and retrospective. Only the browser projects required a QA round. The other six had no scenarios at levels triggering that gate. |

The original Java QE worker did not provide a scratch calculation for the expected boundaries. The proxy checked the boundaries before signing. The revised cache designer checked repository classification separately after a combined command was denied. The project had no related repositories to sync. A revised Java reviewer could not find an installed guide. The repeat workers used explicit paths. This improves discovery but cannot guarantee how a future agent will use the material.

### Did the workers use the guidance?

The [command observations](adoption.csv) help distinguish an installed instruction from actual use. We counted literal paths in shell tool requests, and tool responses containing images. A mention can occur inside a script, and one command can perform several actions. The counts are indicators of exposure. They cannot establish how well a guide was followed.

| Kit runs | First reviews naming the review guide | First implementations naming a coding or testing guide | Launcher mentions | Java source mentions | Queue roles receiving images |
| --- | ---: | ---: | ---: | ---: | --- |
| Original | 1/3 | 0/3 | 0 | 109 | None observed |
| First revision | 0/3 | 0/3 | 0 | 97 | Implementation, review, QA |
| Repeat | 3/3 | 3/3 | 80 | 8 | Implementation and second review |

The explicit paths made guide use easier to verify. The launch shortcut already existed. The change was to recommend it consistently. [Entry-point timings](PERFORMANCE.md#existing-launcher) isolate that saving.

The local fixtures used the same issue identifiers in **separate** repositories and services. The proxy made decisions at the designated gates. No coordinator gave a worker a defect, solution or hidden test. The local CI fixture matched the pushed branch, ran the public test command from that commit and supplied simulated Jenkins and Sonar responses. [Approval observations](approvals.csv) record both approvers’ timestamps and the PR head. No real service was updated or PR merged.

The installed `.agents` Git tree IDs for the other frameworks were `8a3c9d18c431` (Spec Kit), `f435c1e5cced` (OpenSpec), `f12f0c2f1a56` (BMAD) and `f8b8aa118eab` (Rosetta). Each ID matched across its three tasks. See the [results data](results.csv) for worker totals and the [protocol](PROTOCOL.md) for interpreting them.
