# What the team checks established

The highest priority is **preventing duplicate work when creating Jira sub-tasks**. The next two are detecting configuration gaps before a task starts and making a missing test visible before approval. These are findings from the measured version. No product behavior changes in this study.

The connected project exposed a Task, Sub-task and Workstream configuration with To Do, In Progress and Done. Its creation metadata included Reporter as required. The site might default that field. No live create was attempted. The connected tools could read metadata but the organization had disabled issue deletion, and Confluence was unavailable. The experiments below ran the real kit against the repository's loopback [service simulator](../../../tests/e2e/mock.py). Identities, approvals, external CI and PR events were fixtures. These results measure responses to chosen inputs. They say nothing about real failure rates, latency, permissions or human judgment.

## One task, three attempts

Six projects cover all three tasks in both languages. Each starts from a copy of the same approved state. [retries.py](retries.py) runs `tasks create` three times with one planned task. A "lost" response is a simulated 503 **after** the service committed a create. A "delayed" result omits the existing child exactly once, on the second attempt. Atlassian documents that recent writes can be missing from [enhanced Jira search](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-search/).

| Injection | First exit | Remote children after attempts 1 / 2 / 3 | Tracked locally after attempt 3 |
| --- | ---: | --- | ---: |
| None | 0 | 1 / 1 / 1 | 1 |
| 400 requiring Reporter once | 4 | 0 / 1 / 1 | 1 |
| Lost response | 4 | 1 / 1 / 1 | 1 |
| Delayed search | 0 | 1 / 2 / 2 | 2 |
| Lost response and delayed search | 4 | 1 / 2 / 2 | 1 |

Every row repeated identically in all six projects. All second and third calls exited 0, including those that had created duplicates. The 400 experiment removed the rejection after the first attempt. It shows what happens after a transient rejection. A permanently required field still needs configuration. [Per-attempt data](retries.csv)

## Two workspaces, one story

[writers.py](writers.py) gives each client a separate working directory with the same approved breakdown. Both calls returned 0 in every measured trial. Each row below is six project pairs. [Client data](clients.csv)

| Condition | Matching remote children before → after | Same key in both workspaces |
| --- | --- | --- |
| Serial calls with fresh search | 0 → 1 | 6/6 |
| Both clients see an empty result before either write | 0 → 2 | 0/6 |
| Concurrent local tracking with `delivery.createSubtasks: false` | 0 → 0 | 6/6, a local ID |
| First 200 results unrelated, matching child on page two | 1 → 3 | 0/6 |
| Two children tagged `[T1]`, including an older closed issue, order reversed | 2 → 2 | 0/6 |

These mechanisms are distinct. [Tasks.create](../../../template/.agent/src/sdlc/workflow/Tasks.java) indexes existing children by summary prefix, using the last matching key. It sees two empty snapshots in the concurrent trial. [Jira.search](../../../template/.agent/src/sdlc/integrations/Jira.java) returns one page. Neither client requested the second page. In the ambiguous trial the order determined whether the closed issue was selected.

**What teams can do now.** Assign one person to create tasks from a given breakdown. After an uncertain response, inspect existing children and recorded keys before retrying. Inspect all matches for the task prefix. For small stories that only need local task tracking, the existing `delivery.createSubtasks` setting avoids writing child tickets. It does not coordinate two developers' progress.

**What to test next.** Page through all results, surface conflicting keys, and verify recorded keys against the correct parent and task before a new POST. Handle the case where no key came back by preserving an unresolved attempt across restarts. A new search alone cannot settle an ambiguous write. Also test coordination across machines. A local lock by itself cannot cover the two-workspace race. Pass criteria should include one child, agreement on its key or an explicit conflict, and no new POST on a failed or partial read.

## Workflow compatibility

[transitions.py](transitions.py) runs each task under three layouts and two status configurations. One uses the default four-state workflow. The other removes In Review and changes the parent type to Task. A setup check passed in every project. [Per-profile records](profiles.csv)

* Opening a PR moved both parent and child to In Review in all nine four-state trials. In all nine three-state trials they stayed In Progress. A repeated sync reported "up to date" in both cases. Mapping review intentionally to In Progress after opening also left them there. The messages do not distinguish a missing transition from an intentional mapping.
* Repeated sync produced exactly one link and one reminder per project. The simulated human marked both tickets Done. The agent had no permission to close them.
* On all 18 projects the edit hook refused a conventional source path before task start. All six default flat Java projects allowed a root-level Java edit at this point. The [documented defaults](../../03-configuration.md) match Java under `src`, while JavaScript extensions match at the root. Extending `paths` with `code+: ["**/*.java"]` denied that early edit in all six Java controls. All six JS checks denied it by default. Once the task started, all 18 allowed the scoped path and denied unrelated paths. The probe requested a hook decision without editing files.
* Twelve profiles also tested a wrong approver, an edited approval, amended design pages and immediate retries. Each negative test was rejected and the fresh approvals permitted a single sub-task.

The next setup experiment should compare configured status names with available transitions, and preview which changed source paths are protected before a task starts. A team can then choose a mapping and explicit source patterns that match its repository. Preserve the existing approval rules.

## What a scenario link proves

All 12 team submissions linked the scenario to a named test and passed the project's verification command. [links.py](links.py) restored each submitted link in a fresh approved project. Both `trace` and `verify` passed on all 12. We then measured `trace` alone after changing the link or the source in temporary copies. [Per-link results](links.csv)

| Trace target | Accepted |
| --- | ---: |
| Original link | 12/12 |
| File that does not exist | 0/12 |
| Absent method in the regression file | 0/12 |
| Same missing method mentioned only in a comment | 12/12 |
| Unrelated smoke test that passes even on the starter | 12/12 |

The last two rows are controls we constructed. A matching name can help a reviewer find a test. It cannot establish that a test ran or asserted the scenario. The next experiment should compare these links with the runner's test IDs and show when the runner reports only a file or a wrapper. Keep a separate check of whether the test would detect an incorrect result.

## What a green review covers

With [weak.py](weak.py) we changed the first program for each task and language in a temporary copy. The defects lowercase case-sensitive IDs, truncate valid costs to 32 bits, or normalize Unicode to NFC. The first test covers the assigned ticket example and fails on the starter. Each defect violates a different part of the public contract. The targeted cases check IDs `a` and `A`, a choice between 4,294,967,296 and 1, or an `e` followed by a combining accent. All six unaltered controls passed with their targeted examples.

| Six faulty copies | Local changed tests give evidence | Local check with acceptance flags the change | Team verify stops the change |
| --- | ---: | ---: | ---: |
| One regression and three independent examples | 6 | 0 | 0 |
| Add one targeted case in the independent suite only | 6 | 6 | 0 |
| Put the targeted case in project tests | 0 | 6¹ | 6 |

¹ This is the combined local check's exit with acceptance configured. The project regression itself now fails. The team path is reused when only the independent suite changes. Mechanical readiness in that fixture assumes positive review and QA records. It is no prediction about a real reviewer. [Controlled checks](weak.csv)

For a direct check of test strength, [strict.py](strict.py) supplied each same defect as a known fault against the **correct** implementation. The current pilot and full CLI both flagged all six original packs as `SURVIVED` with exit 1. Adding the targeted case produced six `DETECTED` results with exit 0 on each CLI. A green strict check here means the correct implementation passed and the test caught the injected fault. The existing [strict review feature](../../09-check.md#strict-reviewer-evidence) already supports this method. Include important reviewer examples in the maintained suite when they should protect future builds. [Strict outcomes](strict.csv)

The existing integer-array example generator accepted its documented basic example on both CLIs. It declined all six richer inputs on each CLI. These contracts use mixed numeric and string arrays, matrices or arrays of byte chunks. This is a limit of the documented format. Handwritten tests worked. A small future usability experiment could compare a clearer explanation of supported types with a typed example format in Java and JS.

## Fresh installation check

We built a new pilot and installed the kit in two clean repositories using the [reproduction instructions](REPRODUCE.md). The repeated runs matched all 30 retry sequences, 30 two-workspace trials, 18 status and scope configurations, 24 controlled defect and control rows and 12 strict checks. We also reproduced the local edit classifications and team gate decisions for the first six deliveries, plus the link controls on the one team submission in that set. This comparison excludes clocks, local paths and generated Git IDs. We count each original result once.
