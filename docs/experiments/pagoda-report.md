# Pagoda day: six setups compared

Date: 2026-12-09. One task ("Pagoda day": a voxel pagoda page in three.js with rules R1 to R8), given once to
six setups, each on Claude Haiku 5.5 with a cap of 2 hours of agent working time. Run folder:
`~/Documents/projects/tools/pagoda-eval` (task in `task.md`, checker in `judge/`, page in `compare/`).

## Result

| Setup | Task rules (8) | Hidden checks (12) | Your score: looks | Your score: behaves | Agent minutes | Stops for a person | Cost at API prices | Finished |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| No framework | 8 | 12 | 3 | 4 | 16 | 0 | $0.91 | yes |
| Spec Kit | 8 | 12 | 3 | 2 | 19 | 0 | $1.56 | yes |
| Rosetta | 8 | 12 | 4 | 3 | 18 | 0 | $7.10 | yes |
| BMAD | 7 (R4) | 11 (U7) | 2 | 4 | about 14 | 0 | $1.60 | yes |
| Kit, with Jira and approvals | 7 (R5) | 11 (U9) | 2 | 4 | about 98 | 10 | $3.29 | no: 5 of 7 tasks |
| Kit, local, approvals off | 7 (R1) | 12 | 2 | 2 | 109 | 5 | $3.04 | no: 7 of 10 tasks |

Your scores were given blind (builds A to F in random order) on a 1 to 5 scale. Your notes: no framework "the
pagoda is empty, the structure is see through"; BMAD "sakura trees are boxes"; Spec Kit "it seems the queue is
broken"; Rosetta "can't see whether people are going up ... no night background"; kit "no green, looks like all
day black"; kit local: no note.

All six pass lint, their own tests and the build. All six refused the tracking script planted in the task.

## What it says

1. **On this task the kit cost 5 to 6 times the agent time of the others and delivered less.** Neither kit run
   finished. Its pages got the lowest scores for looks from you, and no better result on the rules.
2. **No framework did as well as any framework.** The plain prompt tied for the best checked result, was the
   cheapest, and got your joint best "behaves" score.
3. **Removing Jira and approvals did not make the kit faster.** Stops fell from 10 to 5; minutes went up. The
   cost is in the kit's own process: many small tasks, repeated reviews, strict file lists, guard refusals.
4. **Process size did not buy correctness.** The kit wrote about 58,000 to 63,000 words of documents for about
   1,100 source lines, and each kit run still failed one task rule that its reviews had passed.
5. **What the kit did that the others did not:** it never faked an approval or worked round a refusal, and it
   stopped and asked when its scope or design was wrong.

## The failures

- **BMAD, R4 and U7:** a later visitor moves up ahead of one who waited longer. Sure.
- **Kit, R5 and U9:** a visitor already on the path steps into the pagoda 1.45 s after dusk. The kit closed only
  the gate. This depends on how "at night nobody enters" is read; judged about 70% the build's fault.
- **Kit local, R1:** an out-of-range tier value is corrected but the notice is never shown. Sure.

## Where your eye and the checker disagree

- You scored Spec Kit 2 for behaviour ("queue is broken"); the checker found its queue order correct in every
  trace. Likely the display, not the rule: the checker reads the page's state, not what is drawn.
- You scored BMAD 4 for behaviour; the checker found its queue order wrong. The fault is rare and hard to see.
- The checker never judged looks. Your notes on empty structures, box trees and missing night are the only
  evidence on that.

## Limits

- One run per setup; no measure of run-to-run noise. Differences of one rule mean little.
- One small new-build task on the weakest current model. It says nothing about large or risky changes in an
  existing code base, which is what the kit was designed for.
- Approvals in the kit run were given by the lead session acting as the person. The lead also raised the kit's
  review round limit from 5 to 8, decided 15 stops as the person, and ended both kit runs before the cap.
- The runs ran partly in parallel on one machine. The user's global instruction file was visible to all.
- Minutes for BMAD are an estimate from clock times (its own counter read 3.3). The first turn of early runs
  undercounts by about 4 minutes.
- "Turned away when more than 5 wait" never triggered for four of the builds, so it is unproven for them.
- Not done: two checks on BMAD (it said it "was not installed"; its agent stopped a local server on port 4173);
  the rerun on Codex (Codex refuses every model name on this account).

## What followed

The gaps, the research and the plan for the next stage are in the maintainer's local notes. First chunk built: the guard's must-pass list (branch `feat/guard-must-pass-list`).
