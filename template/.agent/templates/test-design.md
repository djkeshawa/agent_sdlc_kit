# {KEY} {Feature name} - Test scenarios

- Jira: {KEY}
- Sources: one pager {link + version}, HLD {link + version}, repository at commit {sha}
- Author: QE (drafted by the qe-designer agent) - status: Draft until approved in Jira

## Overview for the approver

- Decided by a person: none <!-- or a line each: D-01 {the decision} - "{their words}" ({who}, {date}) -->
- Assumed by the agent: none <!-- or A-01 {choice}, {worked example}, {alternative and why} -->
- Still open: none <!-- only a question a person said to leave open, with its default -->

## Scope

Keep the user's goal and constraints intact. State how to observe success, including deterministic work limits.
List load and latency budgets under "Out of scope" with the performance test location.

## Requirements

| Id | Requirement (from the one pager / HLD, quoted) | Source |
| --- | --- | --- |
| R-01 | "Customers can refund a paid order within 30 days" | One pager §2 |
| R-02 | "Refunds over 1000 EUR need a second approval" | HLD §4.3 |

<!-- The mind map is generated from the "## area" and "### TS-.." headings below. -->

## Refund API

### TS-01 Paid order is refunded

- Requirements: R-01
- Level: integration          <!-- unit | integration | api | e2e | contract | manual | performance -->
- Components: payments-service <!-- cross-component features: the component(s) whose team owns it -->
- Hold-out: no                <!-- yes = QE keeps this test in its own repository and runs it in holdout.jenkinsJob; QE marks it on the page, an agent's draft never does -->
- Priority: P1                <!-- P1 must pass for release, P2 should, P3 nice to have -->
- Type: functional            <!-- functional | negative | boundary | security | regression | data -->
- Given an order paid 3 days ago
- When the customer requests a full refund
- Then the API returns 201, the refund is stored with status PENDING and an event is published
- Test data: order in state PAID, amount 50.00 EUR

### TS-02 Refund on day 31 is refused

- Requirements: R-01
- Level: unit
- Hold-out: no
- Priority: P1
- Type: boundary
- Given an order paid 31 days ago
- When a refund is requested
- Then 409 with error code REFUND_WINDOW_CLOSED and nothing is stored
- Test data: order in state PAID, amount 50.00 EUR

### TS-04 Refund over 1000 EUR waits for a second approval

- Requirements: R-02
- Level: integration
- Hold-out: no
- Priority: P1
- Type: boundary
- Given an order paid 3 days ago
- When the customer requests a full refund
- Then 201 with AWAITING_APPROVAL above the threshold and PENDING at it. No money moves on a held refund before a second approval.
- Test data: 1000.00 and 1000.01 EUR

## Security

### TS-03 Another customer's order cannot be refunded

- Requirements: R-01
- Level: integration
- Hold-out: no
- Priority: P1
- Type: security
- Given order O1 belongs to customer A
- When customer B requests a refund of O1
- Then 404 to avoid revealing the order and nothing is stored
- Test data: O1 paid 3 days ago, amount 50.00 EUR

## Traceability

| Requirement | Scenarios |
| --- | --- |
| R-01 | TS-01, TS-02, TS-03 |
| R-02 | TS-04 |

## Out of scope

- Load and latency tests (performance environment)
