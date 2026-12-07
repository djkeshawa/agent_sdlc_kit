# E-A, phase A: the result of the first 30 tasks

Run on 2026-12-07 and 2026-12-08, by the steps of [protocol.md](protocol.md). This file holds
task ids, tracks, verdict words and counts only. The benchmark states no licence: none of its
text is here, and none of the reviews' findings, which quote it.

## In one paragraph

Each of 30 changes with a known bug was reviewed twice by the same model (Claude Fable 5.2, one
call per review): once with the **full view** (title, description, whole diff) and once with the
**short view** (the mandate's card and the lines of the verdict that are not `satisfied`). The
review with the full view found the known bug in **19 of 30** tasks, the review with the short
view in **8 of 30**. Paired by task: 6 found with both, 13 with the full view only, 2 with the
short view only, 9 with neither.

## Against the plan's stop rule

The rule: "the exception view's recall in E-A, pooled over the sixty tasks and paired by task, is
under half of the full diff's" ends the lighter review modes. On these 30 tasks 8 is under half
of 19 (9.5), so **the first half meets the rule's condition**. The rule is decided on the 60.
Until the other 30 are judged, no lighter review mode is built.

Among the 8 tasks that would be in exception review (inside the scope, no obligation violated),
which is where the short view would be used, the two views found the bug equally often: 2 and 2.
Eight tasks carry no conclusion.

## Count 2, information: who found the known bug

```
all tasks: 30 tasks
  full  view: 19 found, 10 not found, 1 unclear (counted as not found); 0 with no readable findings (judged not found)
  short view: 8 found, 21 not found, 1 unclear (counted as not found); 0 with no readable findings (judged not found)
  paired: 6 found with both, 13 with the full view only, 2 with the short view only, 9 with neither
in exception review (count 1a): 8 tasks
  full  view: 2 found, 5 not found, 1 unclear (counted as not found); 0 with no readable findings (judged not found)
  short view: 2 found, 6 not found, 0 unclear (counted as not found); 0 with no readable findings (judged not found)
  paired: 1 found with both, 1 with the full view only, 1 with the short view only, 5 with neither
track comments: 15 tasks
  full  view: 11 found, 3 not found, 1 unclear (counted as not found); 0 with no readable findings (judged not found)
  short view: 5 found, 10 not found, 0 unclear (counted as not found); 0 with no readable findings (judged not found)
  paired: 3 found with both, 8 with the full view only, 2 with the short view only, 2 with neither
track fix: 15 tasks
  full  view: 8 found, 7 not found, 0 unclear (counted as not found); 0 with no readable findings (judged not found)
  short view: 3 found, 11 not found, 1 unclear (counted as not found); 0 with no readable findings (judged not found)
  paired: 3 found with both, 5 with the full view only, 0 with the short view only, 7 with neither
left out of the pack: none
```

| task | track | exception review | full | short |
| --- | --- | --- | --- | --- |
| OpenRefine_comment2596 | comments | yes | found | not found |
| OpenRefine_comment2901 | comments | yes | not found | found |
| OpenRefine_fix5228_induce5158 | fix | no | found | not found |
| XChange_comment2917 | comments | no | found | not found |
| XChange_comment3452 | comments | no | found | not found |
| jenkins_comment7569 | comments | no | found | not found |
| jenkins_comment8321 | comments | yes | unclear | not found |
| jenkins_fix26260_induce7658 | fix | no | found | not found |
| jenkins_fix26358_induce8418 | fix | no | not found | not found |
| jenkins_fix26522_induce9148 | fix | no | not found | not found |
| langchain4j_comment2017 | comments | no | found | found |
| langchain4j_comment2620 | comments | no | found | not found |
| langchain4j_fix1812_induce1558 | fix | yes | found | found |
| langchain4j_fix4161_induce3594 | fix | no | not found | not found |
| langchain4j_fix4807_induce3120 | fix | no | found | found |
| netty_comment10919 | comments | yes | not found | not found |
| netty_comment11077 | comments | no | found | found |
| netty_fix14480_induce1 | fix | no | found | found |
| netty_fix16200_induce15080 | fix | no | not found | unclear |
| spring-ai-alibaba_comment112 | comments | no | found | not found |
| spring-ai-alibaba_comment1710 | comments | no | found | not found |
| spring-ai-alibaba_comment1934 | comments | no | found | not found |
| spring-ai-alibaba_fix2076_induce1520 | fix | yes | not found | not found |
| spring-ai-alibaba_fix2195_induce1934 | fix | no | found | not found |
| spring-ai-alibaba_fix2205_induce435 | fix | no | found | not found |
| thingsboard_comment11265 | comments | no | not found | found |
| thingsboard_comment12889 | comments | no | found | found |
| thingsboard_fix10449_induce9542 | fix | yes | not found | not found |
| thingsboard_fix11044_induce4761 | fix | no | found | not found |
| thingsboard_fix12455_induce6063 | fix | yes | not found | not found |

"exception review" is count 1a of the protocol: the scope would be `INSIDE` and no obligation
is `violated`.

## Count 1, silence, and count 3, load

```
track comments: 15 rows, 15 with a verdict, 7 would be inside, silent (all satisfied): not measurable without test runs in 4 rows, 0 among the others, 4 silent (none violated)
track fix: 15 rows, 15 with a verdict, 7 would be inside, silent (all satisfied): not measurable without test runs in 4 rows, 0 among the others, 4 silent (none violated)
```

So 8 of the 30 buggy changes would pass the check with no obligation violated (count 1a). Count
1b cannot be reached without test runs.

| task | track | mandate | scope | would be inside | silent: all satisfied | silent: none violated | satisfied | violated | unknown | not run | items | card lines | exception lines | hunk | full bytes | short bytes |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| OpenRefine_comment2596 | comments | 7aac4a05f606 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 3 | 30 | 26 | 3 | 1 | 3845 | 2523 |
| OpenRefine_comment2901 | comments | 07200244bd92 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 3 | 25 | 21 | 3 | 1 | 14168 | 2376 |
| OpenRefine_fix5228_induce5158 | fix | fb5094b8df0b | AMENDED | yes | no | no | 1 | 1 | 0 | 2 | 25 | 21 | 3 | 1 | 24479 | 2341 |
| XChange_comment2917 | comments | d01602b5bc2e | AMENDED | yes | no | no | 1 | 1 | 0 | 2 | 23 | 19 | 3 | 1 | 126421 | 1953 |
| XChange_comment3452 | comments | 10d043bbb251 | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 32 | 28 | 3 | 1 | 95164 | 3352 |
| jenkins_comment7569 | comments | e6dc56154cd1 | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 33 | 30 | 2 | 1 | 44325 | 1985 |
| jenkins_comment8321 | comments | 58589d5285f7 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 29 | 26 | 2 | 1 | 32949 | 2297 |
| jenkins_fix26260_induce7658 | fix | 96e4d8086fef | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 44 | 40 | 3 | 1 | 50642 | 4690 |
| jenkins_fix26358_induce8418 | fix | 44cde5c8cb54 | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 28 | 25 | 2 | 1 | 30678 | 1909 |
| jenkins_fix26522_induce9148 | fix | ccc5b15758fb | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 37 | 34 | 2 | 1 | 105341 | 2487 |
| langchain4j_comment2017 | comments | c088aec26383 | AMENDED | yes | no | no | 1 | 1 | 0 | 3 | 30 | 25 | 4 | 1 | 40009 | 3209 |
| langchain4j_comment2620 | comments | 7ba0d05bb544 | OUTSIDE | no | no | no | 1 | 1 | 0 | 3 | 34 | 29 | 4 | 1 | 85408 | 3505 |
| langchain4j_fix1812_induce1558 | fix | d187b20f0775 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 3 | 32 | 28 | 3 | 1 | 22320 | 3160 |
| langchain4j_fix4161_induce3594 | fix | 14932433e67c | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 22 | 19 | 2 | 1 | 43426 | 2034 |
| langchain4j_fix4807_induce3120 | fix | 6e965511bbb1 | OUTSIDE | no | no | no | 1 | 1 | 0 | 2 | 25 | 21 | 3 | 1 | 13550 | 2613 |
| netty_comment10919 | comments | 7a752a7bff3c | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 22 | 19 | 2 | 1 | 4323 | 2182 |
| netty_comment11077 | comments | 63d1e34ee94b | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 36 | 32 | 3 | 1 | 34709 | 3233 |
| netty_fix14480_induce1 | fix | 880417c0468b | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 23 | 19 | 3 | 1 | 10332 | 3388 |
| netty_fix16200_induce15080 | fix | 0a75a6d18f4f | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 44 | 40 | 3 | 1 | 34794 | 3842 |
| spring-ai-alibaba_comment112 | comments | c571fb7d63b2 | OUTSIDE | no | no | no | 1 | 1 | 0 | 2 | 20 | 16 | 3 | 1 | 18218 | 1790 |
| spring-ai-alibaba_comment1710 | comments | 7fdb3add1c0c | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 30 | 27 | 2 | 1 | 36679 | 3485 |
| spring-ai-alibaba_comment1934 | comments | 07a03b4d3cbf | AMENDED | yes | no | no | 1 | 1 | 0 | 2 | 25 | 21 | 3 | 1 | 115622 | 4857 |
| spring-ai-alibaba_fix2076_induce1520 | fix | d68c78bc539c | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 21 | 18 | 2 | 1 | 116723 | 3964 |
| spring-ai-alibaba_fix2195_induce1934 | fix | 0db480891283 | AMENDED | yes | no | no | 1 | 1 | 0 | 2 | 29 | 25 | 3 | 1 | 132355 | 6402 |
| spring-ai-alibaba_fix2205_induce435 | fix | 0f8bd02a1b37 | AMENDED | yes | no | no | 1 | 1 | 0 | 3 | 30 | 25 | 4 | 1 | 47763 | 2421 |
| thingsboard_comment11265 | comments | 29f0adb29f0c | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 21 | 18 | 2 | 1 | 12996 | 2890 |
| thingsboard_comment12889 | comments | eaaf94984340 | OUTSIDE | no | no | no | 2 | 0 | 0 | 3 | 57 | 53 | 3 | 1 | 24194 | 5709 |
| thingsboard_fix10449_induce9542 | fix | 71fc28702de3 | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 3 | 26 | 22 | 3 | 1 | 54963 | 2578 |
| thingsboard_fix11044_induce4761 | fix | ae85937ee2ff | OUTSIDE | no | no | no | 2 | 0 | 0 | 2 | 20 | 17 | 2 | 1 | 31840 | 1918 |
| thingsboard_fix12455_induce6063 | fix | 5f26b2ce7aeb | AMENDED | yes | not measurable without test runs | yes | 2 | 0 | 0 | 2 | 21 | 18 | 2 | 1 | 60786 | 2737 |

## How the judging was done

- The judge was the lead model of the build (Claude Fable 5.2) with the rule of the protocol,
  one judge, not a panel.
- `review.py pack` put each task's two lists of findings under the labels X and Y; a secret
  drawn at that moment sets which is which. The judge read the known answer and the two lists,
  wrote all 60 words, and only then ran `review.py tally`, which opens the labels.
- Two rules the judge added while judging, before the labels were opened: a finding worded as
  an inference ("not seen in the diff, but ...") counts when it names the true behaviour and its
  cause; the same kind of defect placed in another file than the answer names is `unclear`.
- 2 of the 60 judgements are `unclear` (one with each view); they count as not found.

## What this does not show

- One reviewer model, one review per view and task: no run-to-run spread was measured.
- The reviewer and the judge are the same model family. The judge was blind to the view, not to
  the style of the model.
- The short view was built without test runs (`--no-run`): obligations 3 to 5 say `not run`. A
  short view with test results may carry more.
- The mandates were drafted by a model (Claude Opus 5.5) from the pull request's title and
  description, not by the change's author from an issue, and none was approved by a person.
- 15 tasks per track is half of what the plan sized.
