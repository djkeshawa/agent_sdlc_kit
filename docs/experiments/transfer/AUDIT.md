# Where the kit loses quality

The kit already has enough decision points. The failure pattern in these trials was a loss of information between them. A designer could narrow the request, an automated test could exercise a control without checking its effect, and a second review could skip the original weak point. The changes below use the existing roles and commands.

This pass begins at `b4aca971`, after the [previous audit](../outcomes/AUDIT.md). It includes fresh deliveries, direct inspection of the artifacts, controlled changes to copies, and an isolated comparison of reviewers. A single delivery is a diagnostic. Only a change tested with the same inputs on both sides supports a narrow causal claim.

## Findings and improvement plan

| Priority | Finding | Action taken | Evidence to keep checking |
| --- | --- | --- | --- |
| 1 | A later review could carry forward an unresolved point as unchanged. A framing fix and an unconfirmed quality requirement occurred together in a real submission. | [Blind review](../../../template/.github/agents/reviewer.agent.md) revisits every partial or missing item, including items outside the latest diff. Keep credit for unaffected completed work. | Repeat the review on the same commits with and without an outstanding issue. Count specific observations and unsupported rejections. |
| 2 | A passing test could mean only that a button toggled or a sample happened to round to the expected answer. In one run the only pre-edit failure was the browser sandbox. | [Implementation](../../../template/.github/agents/implementer.agent.md) distinguishes a setup problem from a failing requirement. [QA](../../../template/.github/agents/qa-verifier.agent.md) checks the part of the expected result a test leaves open. | Run tests against the starter and independent defects. Check when the worker actually observed the first failure. A later starter run cannot establish test-first work. |
| 3 | The example LLD omitted an approved scenario. Some worked examples were impossible to execute as written. | The kit self-test reads the paired [test design](../../../template/.agent/templates/test-design.md) and [LLD](../../../template/.agent/templates/lld.md) with the actual parsers. Each visible scenario gets exactly one task. [QE design](../../../template/.github/agents/qe-designer.agent.md) walks a sequence from its initial state and isolates each cause. | Replay the expected results, including transitions after two rules initially give the same answer. An example can have the right count of states and still be wrong. |
| 4 | An early solution could become a requirement. Different workflows converged on the same presentation even after considering alternatives. | Preserve the goal verbatim on handoff. The technical designer compares technical choices, leaving delegated artistic decisions to the author. The author tries the draft in use, revises a weak point and inspects the result again. | Look for a real before and after, a visible or observable change and a reason linked to the audience. Ask independent readers to judge the work without the maker's explanation. |
| 5 | Several design pages asked for human aesthetic review even when the requester delegated the choice. | [Shared instructions](../../../template/AGENTS.md) assign manual checks to the blind reviewer by default. The [orchestrator](../../../template/.github/agents/orchestrator.agent.md) credits the role that actually inspected the work. | Preserve explicit human requirements. Report a missing device or unobservable result as a limitation. A preference alone cannot block. |
| 6 | A failed large comparison could spend more effort rendering the difference than checking the answer. Frozen inputs also concealed some attempts to modify inputs. | The [Java](../../../template/.github/skills/java-testing/SKILL.md) and [JavaScript](../../../template/.github/skills/js-testing/SKILL.md) guides call for writable inputs and bounded error reporting on exact comparisons. | Exercise both successes and failures, a late mismatch and input mutation. Check that the test still compares every value. |
| 7 | Repeated work in verification grew with the checkout, the number of proving tests and the order of linked scenarios. | Reuse one build observation per status invocation. Read the proving files together. Skip known absent sparse paths while preserving their place. Check a suite once per trace invocation. | Compare output, order of failure, exact fingerprints, process counts, time and allocation. Keep dense, tiny and all-distinct inputs in the comparison. |

## Decision rights

The reviewer can inspect the result, exercise qualitative criteria, give specific evidence and issue the existing review verdict. Where the brief asks for a particular experience, the reviewer should identify what produces it and what prevents it. Independent checks matter most where satisfying an easy proxy leaves the actual outcome uncertain.

Design approvals, ambiguous intent, acceptance of unresolved blocking findings and merge stay with authorized people. The existing change-request path applies to feedback received during implementation. There is no additional product sign-off by default. The local experiments used a user-authorized proxy for required human decisions only. They did not give an entrant design suggestions, new tests or the hidden results during delivery.

## What the controls tell us

- In the fixed review replay, all eight reviewers returned to the portrait framing problem. On the submission with another unresolved issue, one of two earlier reviewers and both revised reviewers rechecked the additional issue. All four reviewers approved the comparison with no additional outstanding issue. The change is promising, with two observations per condition.
- An allocator test called an exactness test can still pass when the arithmetic comparison is wrong. Cross-running the nine test suites against all nine implementations showed which tests actually distinguished the two incorrect large-capacity results. The large capacities are outside the primary workload envelope, so those results stay separate.
- In a new art brief, the same kind of generic publication heading, palette and layout appeared independently in several workflows. The model's default choices are a plausible contributor. Neither the use of a framework nor more planning by itself guarantees originality.
- Scenario coverage, exact visual repeatability, creative preference, speed, tokens and price answer different questions. A count of approvals is evidence about the workflow. A reviewer vote is a judgment about an artifact. Neither can substitute for the other.

## Limits and follow-up

The runtime reads test links, without claiming a test ran. The same trace inputs produced identical before and after output on each tested Java version. The baseline treats an unquoted Greek method name differently on Java 17 and 21. The optimization preserves that behavior. Any rule change needs an explicit compatibility decision.

A separately configured `build.mutation` command can edit tracked inputs and exit successfully. At the time of this audit the full-route `verify` message could then be stale. `verify` now checks the files again after that command and refuses.

The kit still spends substantial time on separate roles and approval evidence. Check instructions against installed copies and actual worker actions. Do not credit a prompt change just because its wording is present, or remove an independent check merely to improve a time measurement.
