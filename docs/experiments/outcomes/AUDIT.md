# What the kit needs to prove

**A green workflow can hide an untested outcome.** The largest gaps are in handing the right inputs to each role, testing the user's actual result independently, and stating exactly what the recorded evidence establishes. A requirement for more creative output would address none of those gaps.

This audit covers the installed delivery workflow from test design through the PR, the CLI's report and approval handling, the shell parser, and the verification and packaging paths. The baseline is `3d837e3e`. The [matched experiment](README.md) uses `20adf388` as the first revision. A separate repeat uses `ba7d2d9d` after the audit exposed further problems. Keep that repeat separate because we had seen the first results. The last change, `13dcc72c`, fixes two additional document problems found in service replays. It leaves the role instructions unchanged.

## Evidence and plan

| Priority | Finding | Change and way to check it |
| --- | --- | --- |
| 1 | An empty QA detail could consume the next failing case. An invalid report could write a finding before being refused. An incomplete pass could close previously open findings. | Parse one line at a time in [Loops.java](../../../template/.agent/src/sdlc/workflow/Loops.java). Require the existing contradiction check to run before recording a failure. Compare unique, nonempty passing results with required IDs. Recheck the [QA controls](#qa-controls). |
| 2 | All three baseline source indexes lacked the approved technical design. A wiki page could change between checking approval and building tasks, recording the QA list or authorizing a component change. | Refresh the source index in the existing discovery step. Keep the checked page for that operation, then read afresh on the next command. [WorkflowTests](../../../template/.agent/src/sdlc/selftest/WorkflowTests.java) changes the second read. [MultiRepoTests](../../../template/.agent/src/sdlc/selftest/MultiRepoTests.java) checks the solution, approval, slice and allowance. |
| 3 | A correct entry in a trace table can point to a test that proves nothing about the requirement. A reviewer can restate the plan and still miss a plausible error. | [QE](../../../template/.github/agents/qe-designer.agent.md) separates conditions producing the same outcome. The [implementer](../../../template/.github/agents/implementer.agent.md) checks the public interface. The [reviewer](../../../template/.github/agents/reviewer.agent.md) derives a check before seeing the diff and records the expected and observed results. Inspect the reports and measure how many deliberately wrong programs each submitted suite rejects. |
| 4 | A reviewer reported its guide missing even though both installed copies existed. A skill name alone depends on the client's catalog. | Give delivery roles the paths of the applicable guides. [PromptTests](../../../template/.agent/src/sdlc/selftest/PromptTests.java) verifies both generated clients can locate the same review instructions. Check actual tool use separately. |
| 5 | The packaged JVM overflowed its stack on a long array of file names. This also reproduced on the original engine. | Use one non-backtracking match for simple array elements in [ShellWords.java](../../../template/.agent/src/sdlc/util/ShellWords.java). Exercise mixed quoted lists in [QuotedNameTests](../../../template/.agent/src/sdlc/selftest/QuotedNameTests.java) and run the packaged suite at the normal stack size. |
| 6 | Link checking reread an entire suite and compiled a new pattern per name. Repeated Java source launches also paid bootstrap costs. | Keep only the most recent suite within [one trace invocation](../../../template/.agent/src/sdlc/workflow/Trace.java). Search for literal names and check quotes or token boundaries at each occurrence. Use the existing launcher. Compare [timings](PERFORMANCE.md) with the baseline, including unrelated files and interleaving. |

The sequence matters. Confirm the failure with a negative control, fix it in the existing path, replay both positive and negative controls, then run the full delivery on fresh projects. Reuse the existing roles, report format, approval rules and commands. No additional reviewer, model, service, configuration switch, runtime dependency or mandatory human acceptance step was added.

### Who decides

The reviewer should exercise the deliverable and make the judgment the brief allows. For a measurable requirement, report the measurement, units and operating conditions. For a qualitative requirement, inspect the result in its intended environment and state what supports the judgment. For a missing capability, say which observation is unavailable. A preference can be advisory. Blocking still requires a cited, reproduced defect.

Keep the existing human decisions for approval of designs, unresolved intent, exceptions and merge. A person's feedback can reopen implementation under the existing scope and review rules. A lack of feedback does not create a new pause. Our proxy approvals in this study were confined to isolated fixtures.

## QA controls

Each trial starts with a reviewed, clean, verified commit, two required cases and one open QA finding. The top verdict says PASS. Run `qa record`, inspect `status`, then compare the event log. Reset the fixture between trials. The [22 observations](qa.csv) show the exit status, warnings, readiness and change in the number of log entries. [RoundTests](../../../template/.agent/src/sdlc/selftest/RoundTests.java) contains the regression tests, including stale full commit IDs with an identical short prefix.

| Report | Baseline | Revised |
| --- | --- | --- |
| Empty, table only, partial, unrelated replacement ID, duplicate, blank detail, skipped, or an extra verdict | All eight could report ready and close the old finding | All eight warn on record and status. The finding remains open. |
| Blank pass detail followed by a failing second case | Failure swallowed, ready | Refused, no round or log change |
| Ordinary failing case | Refused but added a finding | Refused without recording a finding |
| Complete results in reverse order with CRLF | Accepted, finding closed | Accepted, finding closed |

**Compatibility limit.** A warning still permits the existing PR readiness decision. The orchestrator returns missing evidence to QA. Enforcing a new CLI refusal would change the public workflow. A nonempty line reports an observation. It cannot establish that someone ran the check. The full commit ID is checked when available. Earlier records retain short-ID compatibility.

## How documents reach the next role

Refreshing the source index at feature start addressed a real omission. The three baseline indexes listed the test design and omitted the technical design. All three refreshed indexes listed both. The observation concerns the local index. An agent could still locate a design another way.

We then simulated two service conditions with unchanged document content, comment, version and approver. When search returned nothing immediately after publication, both new designs disappeared. When the page moved between discovery and the read, the approval still counted. The first two regression checks failed on `ba7d2d9d`. They now pass. Two more checks cover the solution copy and preservation of the withheld test filter.

The [source pull](../../../template/.agent/src/sdlc/workflow/Docs.java) uses exact titles when a local publication record exists and the search omitted the page. It reads the live page and never substitutes a local draft. The solution lookup shares the copy path. [Approval checking](../../../template/.agent/src/sdlc/workflow/Approvals.java) matches the page ID, title and space before considering the comment. The existing configured gate modes remain in force.

The fallback for a test or technical design depends on a local publication record. A new clone without that record still depends on search for its source index. Task creation uses the separate lookup by title.

### What the service replays measured

Each of the nine kit projects supplied its own local Jira and Confluence state. We copied that state to a separate loopback service that allowed only reads and issue searches. In a fresh project, we ran `docs pull PAY-100` and `tasks create PAY-100` with the task already present in Jira. We reset local task state between versions. The resulting task key, LLD hash, route and required QA IDs matched in every pair.

| Command | Baseline requests | Final requests | Design page reads before → after |
| --- | ---: | ---: | ---: |
| `docs pull` | 44 | 23 | 4 → 2 |
| `tasks create` | 29 | 16 | 4 → 2 |
| Both | 73 | 39 | 8 → 4 |

The [request counts](requests.csv) compare `3d837e3e` with `13dcc72c`. The counts include all calls handled by the fixture, including space and parent lookups. This is a 46.6% reduction for these two commands on these projects. A real service can have different latency, pagination, caching and permissions.

The [failure replays](handoff.csv) isolate just the last change, `ba7d2d9d` to `13dcc72c`. All nine went from zero visible approved designs to two when search returned no hits. A page whose space changed between lookup and read was accepted in all nine earlier replays and refused in all nine fixed ones. Both versions made 23 requests for an ordinary source refresh. The extra exact-title queries run only when a known publication is missing.

## What the experiment revealed

The first revision's history tests covered an absent key and an empty collection. They missed a third path to the same output when a key exists but none of its values qualifies. The product was correct on that input. Replacing it with an intentionally faulty implementation exposed the missing test. This is why the follow-up asks for distinct causes of a result across domains. No example, expected answer, implementation choice or scoring threshold from the experiment goes into the installed prompts.

The [older 84-delivery comparison](../hard-flows/README.md) also found all submitted programs passed its behavioral checks while assertion quality differed. Its [team controls](../hard-flows/TEAM.md) show why a method name or smoke test alone is insufficient. Those samples used different tasks, versions and timing boundaries. We do not pool their scores with this study.

## Checking the kit itself

The [kit checks](../../11-verification.md) run separately from the worker comparison. We tested clean copies of the template from `13dcc72c` on Linux. The JDK 21 process was interrupted during the end-to-end layer. We restarted that layer and the remaining ones on the same snapshot.

| Check | Result |
| --- | --- |
| JDK 17 and 21 | Strict compile, lint and SpotBugs passed. Each JDK passed 5,771 self-tests, 263 end-to-end checks, 107 conformance cases without a build runner and the example check. |
| Conformance with build runners | The final template passed the other 119 cases on JDK 21, covering 29 Gradle, 23 Maven and 67 Vitest cases. All 226 conformance cases passed. |
| Regression comparison | The original and final engines produced byte-identical results within each JDK for [scenario links and shell arrays](PERFORMANCE.md#link-verification). |
| JDK 21 packaging | The bundle and container passed 14 smoke checks. All 153 checks of the container's pull request report passed. |
| Build tools and pilot | On `ba7d2d9d`, all eight Maven groups passed, totalling 205 checks. Gradle passed 33, Vitest passed 14 and the standalone pilot passed 18. The subsequent change touched document discovery, approvals and their tests. The build runners stayed the same. |

The trials used local service fixtures throughout. We did not run the optional live layer, which writes to Jira and Confluence. The local outcomes cannot establish performance or compatibility on a particular team's live services.

## What remains

- **Policy.** Decide separately whether incomplete evidence should stop a PR. Preserve manual-only workflows, explicitly external checks and legacy reports. Do not claim the advisory check enforces execution.
- **Project configuration.** The earlier team study found default path rules can miss unconventional source roots. The fixtures here configured the exact paths. Check real repository coverage and Jira transitions before expanding a rollout.
- **Independent verification.** Where a team needs stronger proof, use the existing independent acceptance and review mechanisms. Keep fault controls outside the implementation workspace. A reference that rejects an implementation-specific test cannot establish how strong that test is.
- **Cost.** The full workflow buys approvals, review history and an auditable handoff. It still costs more than direct implementation in these small projects. [Orchestration](README.md#where-did-the-kit-tokens-go) accounted for the most tokens in each kit group. Measure repeated reads of unchanged command output first. Preserve the checks that depend on current state, including the commit, approvals and CI result. High cache reuse means even a large token saving may have a small effect on price.

### How to evaluate the next change

Select unfamiliar work before writing any new guidance. Include an existing codebase with incomplete requirements, a change across two repositories and a user-facing task whose quality calls for judgment. Freeze the brief, independent checks and scoring rules before any worker starts. Reserve one project for confirmation after the change is fixed.

Compare the current kit with one small change at a time. Rotate the order across repeated runs on the same hardware and budget. Mask framework names in review copies. Evaluate whether the result meets the original need, which seeded defects escape, which review findings lead to verified repairs, how often work stops and what the work costs. Record unavailable evidence and human decisions separately. A smaller number of review rounds can indicate a better first delivery or a missed defect. Adopt a shortcut only if it preserves the existing approvals and the independent checks still hold on the reserved project.
