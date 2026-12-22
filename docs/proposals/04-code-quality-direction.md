# Parked record: the quality of the code agents write

Status: parked on 2026-12-04 by the owner's decision. Nothing in this file is built, and nothing
in it is in the plan. It keeps the research and the direction so the work can resume without
redoing the analysis. The plan in force is [proposal 02](02-mandate-direction.md).

It covers four areas: run-time speed, style and maintainability, the visual quality of user
interfaces, and the other quality areas the research turned up (dependencies first).

## 1. Why it is parked, and what reopens it

- The first 90 days of proposal 02 are full, and its section 10 stops new guard rules and hooks.
- The research of the kit so far asks one question: can a change made by an agent be trusted?
  It never asked whether the code is fast, clean or good to look at. This file closes that gap
  in the research. It does not show that a user has the problem.
- In three of the four areas the honest result is a recipe for tools that exist, not a new
  check. A recipe has no value until a team asks for it.

**The question that reopens it.** Ask the pilot team about its last twenty pull requests made
by agents. Did one add a dependency nobody approved, add a mark that switches a warning off,
bring a slow query that was found after the merge, or change a screen nobody planned to change?
If yes, start at section 6 with the step for that area.

**What keeps the door open.** Under a mandate, a changed build file already gives obligation 2
the result `violated` ([spec/mandate-v0.md](../../spec/mandate-v0.md)). The dependency check of
section 6 is a finer form of that result, on the same files.

## 2. What the kit has today

| Piece | Where | What it is |
| --- | --- | --- |
| Speed rules | `java-coding-standards` (JV-13, JV-20, JV-21), `js-coding-standards` (JS-22, JS-23) | Prose that agents read. No N+1, page large reads, pick the data structure for the access pattern |
| Style rules | The same skills (JV-06, JS-10 and others) | Prose that agents read |
| Blind reviewer | `code-review` skill | Performance can block, with evidence (RV-02). Naming and style never block (RV-03) |
| Design template | `.agent/templates/lld.md` | One line for the expected load. Speed is tested "in the perf environment, not here" |
| Optional snippets | `snippets/pom-quality-plugins.xml`, `snippets/node-quality.md` | Spotless on changed files, SpotBugs, ESLint, SonarQube |
| A human is asked | `paths.ask` in the defaults | Before an agent edits build files, dependency files, lint settings or migrations, and before `npm install` or a snapshot update |
| Switched-off checks | `disabledPatterns` (Node) | `@ts-nocheck` and a file-wide `eslint-disable` are counted as a check switched off |
| Mandate | Obligation 2 | A changed build file or runner configuration is `violated` |

Nothing measures speed. Nothing counts a mark that switches one warning off on one line
(`@SuppressWarnings`, `// NOSONAR`, `eslint-disable-next-line`, `@ts-ignore`). Nothing looks at
which dependency a change adds.

## 3. How it was researched

On 2026-12-04, eight researchers worked on four briefs: one Codex researcher and one Opus
researcher per brief, each without sight of the other. The briefs held no project name. Each
report had to end with a verdict against the kit's principles: `build a check`, `advisory
report only`, `document a recipe for existing tools` or `leave to others`.

In all four areas the two researchers gave the same verdict. Where they differ in detail,
section 9 says so.

Marks: **V** checked at the source in a spot-check on 2026-12-04 (six sources, through a fetch
tool; mostly the abstract and the start of the paper), **R** read at the source by a
researcher, **S** summary or abstract only. Many numbers here come from vendors that sell the
measuring tool; the tables say which.

## 4. What the research shows

### 4.1 Speed

| Finding | Mark | What it means here |
| --- | --- | --- |
| Of 30 merged performance fixes by agents that were run again, 18 delivered, 3 improved less than claimed and 9 showed no significant gain or regressed. 14 changed behaviour on inputs the tests did not cover. 11% of the fixes carry a performance test or benchmark | V, R | An agent that is asked to optimise is a risk to correctness. A claim of a speed-up in a pull request is advice, not a fact |
| Agent pull requests about performance include validation less often than human ones (45.7% against 63.6% in one study; benchmark evidence 46.1% against 57.2% in another) | R | The same |
| On 1,000 programming problems, correct GPT-4 solutions took 3.12 times the run time of expert reference solutions | R | Real, but about puzzles and expert references, not back-end services |
| On 65 Java tasks measured with JMH, 62% of 1,560 generated patches compiled and passed the tests; of the 809 that could be measured, 4.9% made the code slower and 30.9% made no real difference | R | Optimising by agent has a low yield in Java |
| On real repositories agents reach under 0.23 times the expert's speed-up, and some overfit the timing workload | R | Timing can be gamed |
| Run times on shared CI machines vary by about 2.7% (vendor); a 2% gate would give a false alarm in almost half of the runs | R | No time-based gate in a pull request's CI |
| No study measures how often an agent's ordinary pull request brings a performance fault. No study ranks N+1 queries, blocking calls or sequential awaits in agent code | not found | The size of the problem for this kit's users is unknown |

A count of database queries in a test is a whole number and repeats exactly. Both researchers
name it as the one cheap check with a strong result (Hibernate statistics or datasource-proxy;
the scaling form: the count at one record equals the count at five).

### 4.2 Style and maintainability

| Finding | Mark | What it means here |
| --- | --- | --- |
| After open-source projects adopted an AI editor, static-analysis warnings rose by 30% and code complexity by 41%, and both stayed. Lines added rose three to five times in the first month and the gain was gone after two months. (806 projects against 1,380 matched ones) | V | The problem is measured, by an academic group, with a comparison group |
| For autonomous agents the same group reports rises of roughly 18% in warnings and 39% in cognitive complexity. A researcher read 17.7% and 34.9% for the projects where an agent was the first AI tool | V (abstract), R | The same, for agents |
| In 304,362 commits by AI, 89.1% of the issues introduced were code smells and 24.2% were still there at the latest revision. The agents also removed more smells than they introduced. No human comparison | R | "Agents are worse than humans" is not shown. "Agents leave findings a tool can see" is |
| A controlled experiment with 151 participants found no significant difference in how fast other developers could change AI-assisted Java code | R | The later cost for humans is not proven |
| On cleaner code an agent used 7 to 8% fewer tokens and went back to files 34% less often; the pass rate did not change (vendor, 660 trials) | R | A small, real cost for the next agent |
| A loop that feeds linter output back cut convention findings from over 80% to about 11% in ten rounds (470 Python prompts) | R | Concrete findings help agents |
| In a benchmark of 13,061 programs the best models removed most alerts but kept only 67 to 68% of the tests passing. In another study 19 to 35% of refactorings by models changed behaviour, and about a fifth of those still passed the existing tests | R | Fewer warnings is not a licence for a clean-up pass. Tests alone do not protect a refactoring |
| Agents' own refactorings are mostly renames and type changes; removing duplication is the stated reason in 1.1% of them, against 13.7% for humans | R | A clean-up pass by an agent is shallow |
| Duplicated blocks rose 81% against 2023 (vendor, 623 million changes); AI-labelled pull requests had 1.7 times the findings, formatting 2.66 times (vendor, 470 pull requests) | R | Vendor numbers, authorship inferred. Background only |

The free tools already have a "new findings only" mode: Spotless `ratchetFrom` (changed files),
ESLint bulk suppressions, ArchUnit `FreezingArchRule`, dependency-cruiser `--baseline`, jscpd
baselines, reviewdog `-filter-mode=added` for Checkstyle, PMD and SpotBugs. SonarQube's pull
request analysis is not in the free Community build.

### 4.3 Visual quality of user interfaces

| Finding | Mark | What it means here |
| --- | --- | --- |
| Of 90 websites built by agents, none was fully accessible: colour contrast failed in all 90, with 80.43 violated elements per site on average over all criteria. 80 of them had a perfect score for function | V, R | Passing tests says nothing about what the screen looks like |
| On design-to-code benchmarks models leave out 30 to 40% of block elements on hard pages; found visual issues with an accuracy of 0.27 on average | R | Models are weak judges of their own screens |
| A model's taste score matched the human score exactly 35 to 38% of the time (30 interfaces, about 9,300 human answers) | R | "Looks good" cannot be a pass or a fail |
| Screenshot feedback moved one agent's accuracy from 45.9% to 46.6%; the appearance score that rose was given by a model | R | Little measured gain from an agent that looks at its own screenshots |
| Automated accessibility checks find about 57% of issues by count (vendor, 2021) | R | A clean scan is not "accessible" |
| A committed screenshot baseline can be made again by the agent with one command | R | A new baseline needs a human, like a changed test |
| No study measures visual regressions in agents' pull requests | not found | The size of the problem is unknown |

The honest claim is narrow: these screens, at these widths, match the approved pictures within
these limits and pass these rules.

### 4.4 Other areas

| Finding | Mark | What it means here |
| --- | --- | --- |
| Models name packages that do not exist: at least 5.2% for commercial models and 21.7% for open models (576,000 samples, 16 models) | V | A new dependency from an agent needs a look |
| When agents add or update a dependency they pick a version with a known vulnerability more often than humans (2.46% against 1.64%; 117,062 changes). 45% of their dependency edits are additions | V, R | The best evidence of the four areas: agents against humans, academic |
| Security findings: 45% of 80 tasks had a known class of flaw (vendor); a standalone model added 185 vulnerabilities where developers added 20 (academic, Python) | R | Strong, but SonarQube and other scanners already work on it |
| Agent patches broke an interface less often overall (3.45% against 7.40%) but more often in refactoring (6.72% against 4.36%); Python only | R | Mixed |
| 63.2% of 29,669 agent pull requests changed code and no documentation; agents changed logging less often than humans in 58.4% of repositories | R | Signs, not checks |
| Secrets: vendor reports of a higher leak rate with AI tools; no method given for the newest one | S, R | The kit's `check-pr` already has a secret rule |

## 5. Does it fit the kit?

The test is the one of [proposal 01](01-multi-component-delivery.md), section 2, with "no model
judgement among checked facts" from proposal 02.

| Idea | Fits? | Why |
| --- | --- | --- |
| A step where an agent makes the code faster | No | The evidence says such changes often do not deliver and often change behaviour (4.1). The result can only be proven with timing, which does not repeat on shared CI |
| A step where an agent cleans the code or makes the interface look better | No | "Cleaner" and "looks better" are taste, so only a model or a person can judge them. Clean-up passes break behaviour that tests do not see (4.2) |
| A score for maintainability or for looks | No | No study ties a threshold to an outcome. It would be a claim the kit cannot prove |
| A check that a change did not make a named, countable thing worse | Yes | A command with a repeatable result, off by default, the same for every agent |
| A recipe that turns on tools the organisation has, for new findings only | Yes | The kit only reads CI and brings no server |

So the kit can check that agent code did not get worse in named ways. It should not promise to
make code faster or better looking.

## 6. The order of work when it resumes

All of it is off by default. Each step names how it would be proven.

| Step | What | Rough cost | Proof |
| --- | --- | --- | --- |
| Q1 | **New dependencies.** List every dependency a change adds or changes (`pom.xml`, version catalogs, lockfiles, `package.json`). `violated` when one is not named in the approved design or mandate; `unknown` for a build script that cannot be read. Optional: read the report of a scanner that is installed (OSV-Scanner), `not run` otherwise. Version 0 of the mandate has no field for an allowed dependency; this step needs one | 3 to 5 days | Fixtures: an invented npm name, a real Maven artifact nobody approved, an approved addition, a build script the check cannot read |
| Q2 | **New suppression marks.** Count the marks a change adds that switch one finding off: `@SuppressWarnings`, `@SuppressFBWarnings`, `// NOSONAR`, `CPD-OFF`, `eslint-disable-next-line`, `@ts-ignore`, `@ts-expect-error`, `stylelint-disable`. Reported; a failure only when the repository asks for it | 1 to 2 days | A change that adds a finding and a change that hides it with a mark are both reported; an old mark is not |
| Q3 | **Recipe: linters on new code only.** For Maven, Gradle and Node, with the baseline or ratchet mode of each tool, and a gate on newly copied blocks | 2 to 3 days, docs and a fixture | An old finding passes, a new one fails, a moved block is not a new copy |
| Q4 | **Recipe: a query-count test.** A Spring Boot fixture with an N+1 method and its fetch-join twin; the test compares the count at one record and at five | 2 to 3 days | Fails on the N+1 form, passes on the twin, the same counts in twenty runs |
| Q5 | **Recipe: screens.** Playwright screenshots in one pinned container, an axe scan, a lint rule for raw colours. Extend the weakened-test rules to baseline pictures, thresholds, masks and switched-off accessibility rules. A repository with no front end gets `not applicable` | 2 to 3 days, where browser tests exist | Seeded faults: overflow, missing content, poor contrast, a changed baseline |

Q1 and Q2 are checks of the kit. Q3 to Q5 are documents and fixtures.

## 7. What goes wrong, and the measure against it

| An agent could | Measure |
| --- | --- |
| Switch a finding off with a mark | Q2 |
| Raise a threshold, renew a baseline, widen an exclusion list | Those files are in `paths.ask` today for lint settings; add baseline stores and snapshot folders |
| Declare a dependency where the check does not look, or copy a library's source into the repository | `unknown` for a build file that cannot be read; the scope check for new files |
| Warm a cache so the counted part runs no query | The scaling form of the count; a new shared cache goes to a human |
| Make a new screenshot baseline that fits a broken screen | A changed baseline is a changed test and needs a human |
| Split a method without sense to get under a complexity limit | Not stopped by any tool. This is why complexity stays advice |
| Pass every check with an ugly but valid screen | Not stopped. A human approves the look |

## 8. What not to build

A timing gate in a pull request's CI; a benchmark runner; a maintainability score; a model that
judges looks; an agent step that optimises or tidies code that no task asked for; a scanner for
security faults, secrets or infrastructure code of our own; a check of copied code, of privacy
law, of energy use or of whether documentation is true.

## 9. Where the researchers disagreed

- **Next areas after dependencies.** One named breaking API and schema changes and secrets. The
  other named accessibility that is not visual and tests for required log events. Neither has
  strong evidence that agents do worse than humans. Recipes at most.
- **Style, first step.** One proposed the count of suppression marks (Q2), the other a gate on
  newly copied blocks (inside Q3).
- **A number.** For agents, one source gives a 39% rise in complexity in its abstract and a
  researcher read 34.9% in its body for one group of projects. Both are in section 4.2.

## 10. Open questions

- How often does an ordinary pull request by an agent bring a slow query or a visual
  regression? No study was found for either.
- Do the gains from linter feedback hold for Java and TypeScript, and for measures the loop did
  not aim at?
- How often do agents add suppression marks? Only one informal count was found.
- What is the false alarm rate of the performance rules of SpotBugs, PMD and SonarQube?

## 11. Limits

Nothing here would prove that code is fast, clean or good to look at. The checks would prove
that a change added no dependency outside the approval, added no new mark that hides a finding,
kept a query count, and left the tested screens as approved. Only six sources were checked by
the lead; the other numbers rest on one researcher's reading.

## 12. Sources

**V** checked at the source on 2026-12-04. **R** read at the source by a researcher. **S**
summary or abstract only.

- Speed:
  [Merged, Not Measured, arXiv 2609.37985](https://arxiv.org/abs/2609.37985) V (abstract), R;
  [agents and code optimisation, arXiv 2512.21757](https://arxiv.org/html/2512.21757v1) R;
  [performance pull requests, arXiv 2610.03969](https://arxiv.org/html/2610.03969v1) R;
  [EffiBench, arXiv 2402.02037](https://arxiv.org/html/2402.02037) R;
  [performance improvements in Java, arXiv 2510.15494](https://arxiv.org/html/2510.15494v1) R;
  [SWE-fficiency, arXiv 2511.06090](https://arxiv.org/html/2511.06090) R;
  [benchmark reliability audit, arXiv 2607.01211](https://arxiv.org/html/2607.01211v1) R;
  [CodSpeed on CI noise](https://codspeed.io/blog/benchmarks-in-ci-without-noise) R (vendor);
  [GitLab QueryRecorder](https://docs.gitlab.com/development/database/query_recorder/) R;
  [Hibernate statistics](https://docs.hibernate.org/orm/6.6/javadocs/org/hibernate/stat/Statistics.html) R;
  [datasource-proxy](https://jdbc-observations.github.io/datasource-proxy/docs/current/user-guide/) R;
  [ESLint no-await-in-loop](https://eslint.org/docs/latest/rules/no-await-in-loop) R;
  [SpotBugs patterns](https://spotbugs.readthedocs.io/en/latest/bugDescriptions.html) R;
  [Meta, capacity efficiency](https://engineering.fb.com/2026/04/16/developer-tools/capacity-efficiency-at-meta-how-unified-ai-agents-optimize-performance-at-hyperscale/) R;
  [Google ECO, arXiv 2503.15669](https://arxiv.org/abs/2503.15669) S
- Style and maintainability:
  [Speed at the Cost of Quality, arXiv 2511.04427](https://arxiv.org/abs/2511.04427) V;
  [AI IDEs or Autonomous Agents?, arXiv 2601.13597](https://arxiv.org/abs/2601.13597) V (abstract), R;
  [Debt Behind the AI Boom, arXiv 2603.28592](https://arxiv.org/html/2603.28592v1) R;
  [Beyond Bug Fixes, arXiv 2601.20109](https://arxiv.org/html/2601.20109v1) R;
  [SlopCodeBench, arXiv 2603.24755](https://arxiv.org/html/2603.24755v2) R;
  [Echoes of AI, arXiv 2507.00788](https://arxiv.org/html/2507.00788v1) R;
  [code cleanliness and agents, arXiv 2605.20049](https://arxiv.org/html/2605.20049v1) R (vendor);
  [static analysis as a feedback loop, arXiv 2508.14419](https://arxiv.org/html/2508.14419v1) R;
  [LintEval, arXiv 2610.20027](https://arxiv.org/html/2610.20027v1) R;
  [differential fuzzing of refactorings, arXiv 2602.15761](https://arxiv.org/html/2602.15761v1) R;
  [agentic refactoring, arXiv 2511.04824](https://arxiv.org/html/2511.04824v1) R;
  [how agents refactor, arXiv 2601.20160](https://arxiv.org/html/2601.20160v1) R;
  [GitClear 2026](https://www.gitclear.com/the_ai_code_quality_maintainability_gap) R (vendor);
  [CodeRabbit report](https://www.coderabbit.ai/blog/state-of-ai-vs-human-code-generation-report) R (vendor);
  [Spotless ratchet](https://github.com/diffplug/spotless/tree/main/plugin-maven) R;
  [ESLint bulk suppressions](https://eslint.org/docs/latest/use/suppressions) R;
  [ArchUnit user guide](https://www.archunit.org/userguide/html/000_Index.html) R;
  [dependency-cruiser](https://github.com/sverweij/dependency-cruiser/blob/main/doc/cli.md) R;
  [jscpd baselines](https://jscpd.dev/guides/baseline) R;
  [reviewdog](https://github.com/reviewdog/reviewdog) R;
  [Google review standard](https://google.github.io/eng-practices/review/reviewer/standard.html) R
- Visual quality:
  [accessibility of agent-built websites, arXiv 2611.29822](https://arxiv.org/abs/2611.29822) V, R;
  [Design2Code, arXiv 2403.03163](https://arxiv.org/abs/2403.03163) R;
  [DesignBench, arXiv 2506.06251](https://arxiv.org/html/2506.06251v3) R;
  [WebGen-Agent, arXiv 2509.22644](https://arxiv.org/html/2509.22644v1) R;
  [MLLM as a UI Judge, arXiv 2510.08783](https://arxiv.org/html/2510.08783v1) R;
  [A11yN, arXiv 2510.13914](https://arxiv.org/html/2510.13914v1) R;
  [Design Theater, arXiv 2607.22928](https://arxiv.org/html/2607.22928v1) R;
  [visual regression tests in pull requests, arXiv 2608.07020](https://arxiv.org/abs/2608.07020) S;
  [Deque coverage report](https://www.deque.com/automated-accessibility-coverage-report/) R (vendor);
  [Playwright visual comparisons](https://playwright.dev/docs/test-snapshots) R;
  [Playwright accessibility testing](https://playwright.dev/docs/accessibility-testing) R;
  [Chromatic review](https://www.chromatic.com/docs/review/) R (vendor);
  [Percy tools for agents](https://www.browserstack.com/docs/browserstack-mcp-server/tools/percy) R (vendor)
- Other areas:
  [package hallucinations, arXiv 2406.10279](https://arxiv.org/abs/2406.10279) V (abstract);
  [agents' dependency updates, arXiv 2601.00205](https://arxiv.org/abs/2601.00205) V, R;
  [vulnerabilities in SWE-bench patches, arXiv 2507.02976](https://arxiv.org/html/2507.02976v2) R;
  [breaking changes in agent pull requests, arXiv 2603.27524](https://arxiv.org/html/2603.27524v1) R;
  [agent logging, arXiv 2604.09409](https://arxiv.org/html/2604.09409v1) R;
  [documentation co-change, arXiv 2610.27381](https://arxiv.org/html/2610.27381v1) R;
  [Veracode 2025](https://www.veracode.com/blog/2025-genai-code-security-report/) R (vendor);
  [GitGuardian 2026](https://www.gitguardian.com/state-of-secrets-sprawl-report-2026) R (vendor, no method);
  [OSV-Scanner](https://google.github.io/osv-scanner/supported-languages-and-lockfiles) R;
  [japicmp](https://siom79.github.io/japicmp/MavenPlugin.html) S;
  [oasdiff](https://www.oasdiff.com/diff) R;
  [Squawk](https://github.com/sbdchd/squawk) R
