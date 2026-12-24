# {KEY} {Story title} - LLD - {team}

- Jira: {KEY} (a small story: one page, one task, no test design)   Repository: {repo}
- Status: Draft until a tech lead approves it in Jira. This page is the ticket's only approval.

## Overview for the approver

- Decided by a person: none <!-- or a line each: D-01 {the decision} - "{their words}" ({who}, {date}) -->
- Assumed by the agent: none <!-- or A-01 {choice}, {worked example}, {alternative and why} -->
- Still open: none <!-- only a question a person said to leave open, with its default -->

## Goal

"{the story's own words}" (Jira {KEY})

## What it does

<!-- exact values: the normal case, both sides of each edge, and one input it refuses -->

| Given | When | Then |
| --- | --- | --- |
| an order of 120.00 EUR | the fee is asked | 0.00 EUR |
| an order of 100.00 EUR, the limit | the fee is asked | 0.00 EUR |
| an order of 99.99 EUR, just below it | the fee is asked | 4.90 EUR, as today |
| an order of -1.00 EUR | the fee is asked | refused: "order total must not be negative" |

## Must stay true

- {behaviour next to the change that must not change}, e.g. {one example}

## Work breakdown

```yaml
# sdlc-tasks
lane: patch
tasks:
  - id: T1
    title: Orders of 100 EUR or more ship free
    scope:
      - src/main/java/com/acme/shipping/ShippingFee.java
      - src/test/java/com/acme/shipping/ShippingFeeTest.java
    acceptance:
      - Given an order of 100.00 EUR, when the fee is asked, then 0.00 EUR (a test that fails without the change)
      - Given an order of 99.99 EUR, when the fee is asked, then 4.90 EUR, as before
      - Given an order of -1.00 EUR, when the fee is asked, then it is refused and names the total
```
