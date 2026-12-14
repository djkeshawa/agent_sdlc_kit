# {KEY} {Bug title} - LLD - {team}

- Jira: {KEY} (a bug: one page, one task, no test design)   Repository: {repo}
- Status: Draft until a tech lead approves it in Jira. This page is the ticket's only approval.

## Overview for the approver

- Decided by a person: none <!-- or a line each: D-01 {the decision} - "{their words}" ({who}, {date}) -->
- Assumed by the agent: A-01 {the choice}, e.g. {one worked example}; not chosen: {the other option}
- Still open: none <!-- only a question a person said to leave open, with its default -->

## Cause

What goes wrong today and why, with the file and line: {path}:{line}.

## Fails today

Given {the state}, when {the action}, then {the expected result}; today it gives {the wrong result}.

## Must stay true

- {behaviour next to the fix that must not change}, e.g. {one example}

## Work breakdown

```yaml
# sdlc-tasks
lane: patch
tasks:
  - id: T1
    title: A meter that rolls over bills the units used
    scope:
      - src/main/java/com/acme/billing/Meter.java
      - src/test/java/com/acme/billing/MeterTest.java
    acceptance:
      - Given a meter read 9998 then 0001, when billed, then 3 units (a test that fails without the fix)
      - Given a meter read 10 then 15, when billed, then 5 units, as before
```
