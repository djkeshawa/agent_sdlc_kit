# E-A: the result of the second 30 tasks, and of the 60 pooled

Run on 2026-12-08 in a Claude Code cloud session, by the steps of [protocol.md](protocol.md) and the
scripts of phase A, on the 30 tasks of `../e-a-tasks.json` whose `phase_a` is not true. This file
holds task ids, tracks, verdict words and counts only. The benchmark states no licence: none of its
text is here, and none of the reviews' findings, which quote it. What differed from the first half
is in the section "2026-12-08: the second 30 tasks, run in a cloud session" at the end of the protocol.

## In one paragraph

Each of 30 changes with a known bug was reviewed twice by Claude Fable 5.2 (one `claude -p` call per
review): once with the **full view** and once with the **short view**. The review with the full
view found the known bug in **15 of 30** tasks, the review with the short view in **6 of 30**.
Paired by task: 5 found with both, 10 with the full view only, 1 with the short view only, 14 with
neither. All 30 tasks were drafted, checked and reviewed; none was left out.

## Pooled over the 60 tasks, against the plan's stop rule

The rule: "the exception view's recall in E-A, pooled over the sixty tasks and paired by task, is
under half of the full diff's" ends the lighter review modes.

| | first 30 | second 30 | all 60 |
| --- | --- | --- | --- |
| full view found | 19 | 15 | **34** |
| short view found | 8 | 6 | **14** |
| found with both | 6 | 5 | 11 |
| full view only | 13 | 10 | 23 |
| short view only | 2 | 1 | 3 |
| with neither | 9 | 14 | 23 |
| unclear, full view (counted as not found) | 1 | 2 | 3 |
| unclear, short view (counted as not found) | 1 | 5 | 6 |

**The plain answer: yes, the condition is met.** Pooled and paired by task, the short view found
the bug in 14 of 60 tasks and the full view in 34 of 60. Half of 34 is 17, and 14 is under 17. By
the plan, the lighter review modes end.

How firm that is:

- **The margin is three tasks.** The short view would have needed 18 to reach half.
- **It turns on the unclear judgements.** The protocol counts unclear as not found, and the counts
  above do. Counted as found instead, the 60 give 37 for the full view and 20 for the short view,
  and 20 is not under 18.5: the condition would not be met. Of the 9 unclear judgements, 6 are of
  short-view reviews, and 5 of those are in this half.
- **Without the two tasks the protocol had set aside** (see "The two tasks the protocol called
  unusable" below), the 58 left give 33 and 14: still under half (16.5).
- The paired counts lean one way: 23 tasks where only the full view found the bug against 3
  where only the short view did.

Per track, pooled over 30 tasks each:

| track | full view | short view | both | full only | short only | neither |
| --- | --- | --- | --- | --- | --- | --- |
| comments | 21 | 9 | 7 | 14 | 2 | 7 |
| fix | 13 | 5 | 4 | 9 | 1 | 16 |

In exception review (count 1a: the scope would be `INSIDE` and no obligation is `violated`),
which is where the short view would be used, pooled over the 20 such tasks: full view 9 found,
short view 5; paired 3 with both, 6 with the full view only, 2 with the short view only, 9 with
neither. In the first half the two views were even there (2 and 2); in this half they are not
(7 and 3).

## Count 2, information: who found the known bug (second 30)

```
all tasks: 30 tasks
  full  view: 15 found, 13 not found, 2 unclear (counted as not found); 0 with no readable findings (judged not found)
  short view: 6 found, 19 not found, 5 unclear (counted as not found); 0 with no readable findings (judged not found)
  paired: 5 found with both, 10 with the full view only, 1 with the short view only, 14 with neither
in exception review (count 1a): 12 tasks
  full  view: 7 found, 5 not found, 0 unclear (counted as not found); 0 with no readable findings (judged not found)
  short view: 3 found, 7 not found, 2 unclear (counted as not found); 0 with no readable findings (judged not found)
  paired: 2 found with both, 5 with the full view only, 1 with the short view only, 4 with neither
track comments: 15 tasks
  full  view: 10 found, 3 not found, 2 unclear (counted as not found); 0 with no readable findings (judged not found)
  short view: 4 found, 10 not found, 1 unclear (counted as not found); 0 with no readable findings (judged not found)
  paired: 4 found with both, 6 with the full view only, 0 with the short view only, 5 with neither
track fix: 15 tasks
  full  view: 5 found, 10 not found, 0 unclear (counted as not found); 0 with no readable findings (judged not found)
  short view: 2 found, 9 not found, 4 unclear (counted as not found); 0 with no readable findings (judged not found)
  paired: 1 found with both, 4 with the full view only, 1 with the short view only, 9 with neither
left out of the pack: none
```

| task | track | exception review | full | short |
| --- | --- | --- | --- | --- |
| OpenMetadata_comment11388 | comments | no | found | found |
| OpenMetadata_comment13030 | comments | yes | found | not found |
| OpenMetadata_fix18521_induce14825 | fix | yes | not found | not found |
| OpenMetadata_fix19827_induce19544 | fix | no | not found | not found |
| OpenMetadata_fix27050_induce18565 | fix | no | not found | not found |
| OpenRefine_comment4289 | comments | yes | found | not found |
| OpenRefine_fix1146_induce1079 | fix | no | found | unclear |
| OpenRefine_fix3485_induce3019 | fix | yes | not found | unclear |
| flink_comment16595 | comments | yes | found | not found |
| flink_comment19263 | comments | no | found | not found |
| flink_comment21582 | comments | no | found | found |
| keycloak_comment48166 | comments | no | found | not found |
| keycloak_comment7649 | comments | no | not found | not found |
| keycloak_fix23078_induce10660 | fix | yes | found | not found |
| keycloak_fix23215_induce21170 | fix | no | found | unclear |
| keycloak_fix23234_induce21170 | fix | no | found | unclear |
| languagetool_comment4273 | comments | yes | found | found |
| languagetool_comment7712 | comments | no | not found | not found |
| languagetool_fix2908_induce609 | fix | no | not found | not found |
| netty_fix11358_induce1280 | fix | yes | not found | not found |
| openapi-generator_comment20042 | comments | no | unclear | not found |
| openapi-generator_comment21278 | comments | no | unclear | not found |
| openapi-generator_comment6275 | comments | no | not found | not found |
| openapi-generator_fix16827_induce15294 | fix | no | not found | not found |
| openapi-generator_fix17775_induce17267 | fix | yes | found | found |
| openapi-generator_fix3151_induce1664 | fix | yes | not found | found |
| openapi-generator_fix7742_induce3446 | fix | yes | not found | not found |
| vespa_comment14801 | comments | no | found | found |
| vespa_comment26173 | comments | yes | found | unclear |
| vespa_fix35535_induce13976 | fix | no | not found | not found |

"exception review" is count 1a of the protocol: the scope would be `INSIDE` and no obligation
is `violated`.

## Count 1, silence, and count 3, load (second 30)

```
track comments: 15 rows, 15 with a verdict, 5 would be inside, silent (all satisfied): not measurable without test runs in 5 rows, 0 among the others, 5 silent (none violated)
track fix: 15 rows, 15 with a verdict, 7 would be inside, silent (all satisfied): not measurable without test runs in 7 rows, 0 among the others, 7 silent (none violated)
```

So 12 of these 30 buggy changes would pass the check with no obligation violated (count 1a); with
the first half, 20 of 60. Count 1b cannot be reached without test runs. In 4 of the 30 tasks
obligation 1 is `violated`.

Load per mandate, over the 30: items 18 to 44 (median 27.5), card lines 15 to 40 (median 23),
verdict lines in the short view 2 to 4 (median 3). The full view is 2,526 to 182,125 bytes
(median 35,923), the short view 1,811 to 15,594 (median 2,949); in 2 tasks the short view is
longer than the full one. 28 drafts were accepted by the tool with no repair, 2 after one repair;
no task ended as "no mandate".

| task | track | mandate | scope | would be inside | silent: all satisfied | silent: none violated | satisfied | violated | unknown | not run | items | card lines | exception lines | hunk | full bytes | short bytes |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| OpenMetadata_comment11388 | comments | c641cb6139b9 | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 32 | 28 | 3 | 1 | 12186 | 3579 |
| OpenMetadata_comment13030 | comments | 89301b423de1 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 20 | 17 | 2 | 1 | 9260 | 2418 |
| OpenMetadata_fix18521_induce14825 | fix | f544e8dcd66d | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 3 | 44 | 40 | 3 | 1 | 148775 | 15594 |
| OpenMetadata_fix19827_induce19544 | fix | 764c39d3eb84 | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 33 | 29 | 3 | 1 | 34510 | 3255 |
| OpenMetadata_fix27050_induce18565 | fix | 192428907b1a | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 36 | 32 | 3 | 1 | 39001 | 2672 |
| OpenRefine_comment4289 | comments | 08aa35e3f9cb | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 23 | 20 | 2 | 1 | 174067 | 2921 |
| OpenRefine_fix1146_induce1079 | fix | 5c76ae113775 | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 19 | 16 | 2 | 1 | 3858 | 1827 |
| OpenRefine_fix3485_induce3019 | fix | deffa1c62fe6 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 3 | 26 | 22 | 3 | 1 | 61183 | 2408 |
| flink_comment16595 | comments | 1379545ac2da | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 21 | 18 | 2 | 1 | 2526 | 1811 |
| flink_comment19263 | comments | 9f29238916ba | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 29 | 26 | 2 | 1 | 77068 | 2485 |
| flink_comment21582 | comments | 2f0cd529249f | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 32 | 28 | 3 | 1 | 22031 | 2935 |
| keycloak_comment48166 | comments | e5575c31bb95 | OUTSIDE | no | no | no | 1 | 1 | 0 | 2 | 25 | 21 | 3 | 1 | 33635 | 3506 |
| keycloak_comment7649 | comments | 837416d6789e | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 35 | 31 | 3 | 1 | 48297 | 3232 |
| keycloak_fix23078_induce10660 | fix | ae3e4e479de6 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 21 | 18 | 2 | 1 | 12323 | 2262 |
| keycloak_fix23215_induce21170 | fix | 0bcb3a591986 | OUTSIDE | no | no | no | 1 | 1 | 0 | 3 | 37 | 32 | 4 | 1 | 16206 | 3905 |
| keycloak_fix23234_induce21170 | fix | 2a783463281a | OUTSIDE | no | no | no | 1 | 1 | 0 | 2 | 26 | 22 | 3 | 1 | 16206 | 2719 |
| languagetool_comment4273 | comments | 15af0799710e | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 18 | 15 | 2 | 1 | 3260 | 4187 |
| languagetool_comment7712 | comments | 9e36844724e1 | OUTSIDE | no | no | no | 1 | 1 | 0 | 3 | 29 | 24 | 4 | 1 | 55172 | 3501 |
| languagetool_fix2908_induce609 | fix | 7b4924d97d9b | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 24 | 20 | 3 | 1 | 5118 | 6197 |
| netty_fix11358_induce1280 | fix | 5c00f34cf5d8 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 24 | 21 | 2 | 1 | 23876 | 3260 |
| openapi-generator_comment20042 | comments | f7a546454449 | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 23 | 20 | 2 | 1 | 56060 | 2283 |
| openapi-generator_comment21278 | comments | 81a47f9418f7 | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 30 | 26 | 3 | 1 | 20707 | 2963 |
| openapi-generator_comment6275 | comments | 0f4c3d64204f | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 35 | 31 | 3 | 1 | 62712 | 3147 |
| openapi-generator_fix16827_induce15294 | fix | 0871d67ea3bd | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 37 | 33 | 3 | 1 | 131641 | 4850 |
| openapi-generator_fix17775_induce17267 | fix | 8091e4597634 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 3 | 32 | 28 | 3 | 1 | 107062 | 2888 |
| openapi-generator_fix3151_induce1664 | fix | 0b59a1969973 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 24 | 21 | 2 | 1 | 182125 | 2059 |
| openapi-generator_fix7742_induce3446 | fix | 956d55a2f774 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 30 | 27 | 2 | 1 | 157906 | 6176 |
| vespa_comment14801 | comments | cfb38790d8ac | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 20 | 17 | 2 | 1 | 142103 | 2000 |
| vespa_comment26173 | comments | 6f49c3f18e35 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 30 | 27 | 2 | 1 | 37336 | 3207 |
| vespa_fix35535_induce13976 | fix | 20ea38ffb2ab | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 21 | 18 | 2 | 1 | 23190 | 2325 |

## Cost and time (second 30)

As the CLI reported them, summed over the calls that count:

| step | calls | cost (USD) | model time (s) |
| --- | --- | --- | --- |
| draft (Claude Opus 5.5) | 32 (30 tasks, 2 repairs) | 3.29 | 520 |
| review, full view (Claude Fable 5.2) | 30 | 38.97 | 2,772 |
| review, short view (Claude Fable 5.2) | 30 | 36.37 | 3,008 |
| all | 92 | 78.63 | 6,300 |

Every review needed one attempt: no answer had to be asked for again, and none was "no readable
findings". The model calls ran from 17:38 to 18:05 UTC, up to six tasks at a time, with a pause
when the disk filled (see the protocol). The judging is not in these numbers.

## How the judging was done

- The judge was the model of the cloud session that ran this half, `claude-opus-5-5` as the
  session reports it (Claude Opus 5.5), with the rule of the protocol: one judge, not a panel. In
  the first half the judge was Claude Fable 5.2. So the two halves were judged by different
  models.
- `review.py pack` put each task's two lists under X and Y with a newly drawn secret. The judge
  read the known answer and the two lists task by task, wrote all 30 pairs of words to a file, and
  only then ran `review.py tally`, which opened the labels. The key file and the per-view review
  folders were not opened before that.
- The judge used the two rules of the first half: a hedged finding that names the true behaviour
  and its cause counts as found; the same defect placed in another file than the answer names is
  `unclear`. The second rule was applied as written also where the answer's file is a generated
  sample or a test resource and the finding names the generator code that produces it; two
  full-view judgements are `unclear` for that reason alone.
- 7 of the 60 judgements of this half are `unclear` (2 full view, 5 short view); they count as not
  found.

## The two tasks the protocol called unusable

`OpenRefine_fix1146_induce1079` (an Ant build at its base commit) and `netty_fix11358_induce1280`
(Java 6 source level) were left out of the first half because they cannot be built and tested as
listed. This half runs no build and no test (`--no-run`), and both prepared, drafted, checked and
reviewed like the others, so both are in the counts. The result without them is given above.

## What this does not show

- One reviewer model, one review per view and task: no run-to-run spread was measured.
- The drafter, the reviewer and both judges are Claude models. The judge was blind to the view,
  not to the style of the model, and a different model judged each half.
- The short view was built without test runs (`--no-run`): obligations 3 to 5 say `not run`.
- The mandates were drafted by a model from the pull request's title and description, not by the
  change's author from an issue, and none was approved by a person.
- 30 tasks per track over both halves, which is what the plan sized; the margin on the stop rule is
  three tasks and depends on how unclear judgements count.
