# Run a small team pilot

**Decision to make** — Would the team use the check again on a real change, and which
findings justified the time spent investigating them? Start with the local verifier.
Adopting the agent workflow is a separate team decision.

## Prepare the handoff

From a clean kit checkout, with Git 2.30+, JDK 21+ and Python 3.10+, run

```sh
python3 packaging/pilot.py --bundle
```

This builds a ZIP for the builder's OS and JDK architecture, for example
**dist/sdlc-pilot-linux-x64.zip**, plus its SHA-256 file. It includes the runtime,
launcher, [instructions](../packaging/pilot/START.md), [feedback sheet](../packaging/pilot/feedback.csv)
and licenses. The build checks the package boundary and runs a disposable demo.
Build on each target platform. For colleagues with Java 21+, omit `--bundle` to make
the portable `dist/sdlc-pilot.zip`. They still need Git and their normal project tools.

Record the source revision and checksum. Use your internal distribution process to
share the matching ZIP and checksum. For the JavaScript trial, pick a repository
with local Jest, Vitest, Mocha or `node:test` and a small bug fix. The pilot and full local check share the Jest
adapter. Team workflow verification continues to use the configured build scripts.

### Suggested invitation

> Could you try this on one small bug fix you already plan to review? Unzip the folder
> outside the project, read START.md and run the demo. Then run `doctor` in your project.
> Try `scan` and `check` with the same base. Keep your usual build and review.
> Even if the tool stops early, please return
> one row of feedback and a sentence about what you would change. Leave out code,
> repository names, tickets, logs and customer data.

## Keep the comparison fair

1. Choose comparable fixes in an existing service. Include at least one change with a
   regression test and one where the new API did not exist on the base branch.
2. For a baseline, record normal review on similar changes in the same stack with
   `result=baseline`. For pilot rows use the final result from **check**. Use
   `error` for setup failures or `scan-only` if tests could not be attempted. Give
   each change a random ID. Record setup once per installation.
3. Count human minutes spent inspecting findings, resolving false alarms and reviewing
   code. Keep tool wait time separate. Record whether the check uncovered an issue
   that the author confirmed and corrected before review. Count incomplete runs in the
   denominator. A passing build alone gives no answer to this question.
4. After the normal release cycle, ask which changes required follow-up fixes. Track
   the count separately. Never infer a reduction in escaped defects from one small trial.

## Decide what to do next

| Observation | Team response |
| --- | --- |
| People can run the check independently and find useful defects | Repeat on another service and compare human minutes by change type. |
| Many trials end INCOMPLETE | Group by build tool and reason. Address the most common unsupported case first. |
| Reviewers keep the flagged tests unchanged | Collect minimal examples and revisit the policy before making any finding mandatory. |
| The main difficulty is agreeing on scope or preserving a specific rule | Pilot a [mandate](10-mandate.md) on one change. Review the diff as usual. |
| The team needs recorded design approvals and agent task boundaries | Assess [the delivery workflow](00-how-it-works.md) with the repository owners. |

Report the number attempted, number completed, confirmed issues, false alarms,
median human minutes, median wait time and how many would use it again. Keep the
baseline and trial separate and include missing responses. Choose whether to continue,
revise or stop. A pilot result is never a merge approval.
