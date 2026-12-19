# Follow-up study on missed regressions

Keep this diagnostic separate from the original 84-session comparison. Initial calibration showed that the public assignments might be close to the correctness ceiling. After reading results for the first 14 sessions we added six more fault models per task. The primary fault panel, prompts, product and graders stay frozen.

## Selection rule

Use **only block 1** and the original ten variants to select extra acceptance cases. Pool all routes and both languages with equal weight per session. Start with three hand-written owner cases per task in `reviewer.py`. The owner cases were written before reading the first delivery's grade. On each of two passes, add at most one case per task that kills the most still-undetected primary faults weighted by how many eligible block 1 suites let each pass. Break ties by shorter serialized input, then by generation order. Use only the shared valid domain and the published contract. A frozen-input exception is already a signal, so give it no weight. Consider each candidate in isolation, require the reference to pass, and re-run the selected pack as executable code on both platforms before using it. Stop when the best additional weighted gain is zero.

## Held-out evidence

Preserve selection before running block 2. Score the supplemental six variants for all sessions only after the acceptance cases have been selected. Never use those scores for selection. Report the change on block 2 for the primary panel and the new panel separately. Test strength belongs to each author's suite. Credit an independent reviewer only for an additional caught fault among survivors. Separate any failed control, invalid or unscored case and any non-assertion signal. The comparison is of *reusable extra tests*, with access to a correct reference, on other submissions to the same contracts. It cannot predict gains on a fresh task, and does not measure an autonomous product feature.

Also use the same submitted program and test without workflow-specific files in both CLI modes. The Jira replay uses a fixed link to the public regression file and fixture verdicts. That tells us when the mechanics stop a stale review or missing QA. Passing the simulated verdicts does not mean the reviewer detected a functional defect. Measure flat-project setup separately from native test projects. Re-run every kit delivery with the same production source and an adapter calling its test as a single JUnit test (Maven) or Vitest case. Keep timing descriptive, including failed setup.
