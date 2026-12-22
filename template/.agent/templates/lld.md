# {KEY} {Feature name} - LLD - {team}

- Jira: {KEY}   Team: {team}   Repository: {repo}
- Sources: one pager {link v}, HLD {link v}, test design {link v} (approved: yes/no), other LLDs {links}
- Status: Draft until a tech lead approves it in Jira. Design only: no implementation code.

## Overview for the approver

- Decided by a person: none <!-- or a line each: D-01 {the decision} - "{their words}" ({who}, {date}) -->
- Assumed by the agent: none <!-- or A-01 {choice}, {worked example}, {alternative and why} -->
- Still open: none <!-- only a question a person said to leave open, with its default -->

## 1. Context and scope

Quote the goal and define this team's scope and exclusions.

## 2. Requirements traceability

| Requirement (one pager / HLD) | Design element (section) | Test scenarios |
| --- | --- | --- |
| R-01 Refund a paid order within 30 days | 4.2 Refund endpoint, 4.4 refund table | TS-01, TS-02, TS-03 |
| R-02 Second approval above 1000 EUR | 4.4 Status, 4.5 approval | TS-04 |

## 3. Current state

Name affected modules, classes and data flows. Cite code and project rules.

## 4. Design

### 4.1 Components and responsibilities

Describe each changed component. Use a diagram if helpful.

```mermaid
flowchart LR
  API[RefundController] --> SVC[RefundService] --> REPO[(refund table)]
  SVC --> EVT[[refund-events topic]]
```

### 4.2 API contracts

For each endpoint: method, path, auth (roles/scopes), request schema, response schemas per
status code, error codes, idempotency, pagination, versioning, backward compatibility.

```yaml
# OpenAPI fragment
paths:
  /orders/{orderId}/refunds:
    post:
      security: [{oauth2: [refunds:write]}]
      parameters:
        - {name: Idempotency-Key, in: header, required: true, schema: {type: string, format: uuid}}
      requestBody:
        content:
          application/json:
            schema:
              type: object
              required: [amount, reason]
              properties:
                amount: {type: string, pattern: "^[0-9]+\\.[0-9]{2}$"}
                reason: {type: string, enum: [DAMAGED, NOT_RECEIVED, OTHER]}
      responses:
        "201": {description: created, content: {application/json: {schema: {$ref: "#/components/schemas/Refund"}}}}
        "404": {description: order not found or not the caller's}
        "409": {description: "REFUND_WINDOW_CLOSED | ALREADY_REFUNDED"}
```

### 4.3 Events and messages

Topic/queue, key, schema (with version), producer/consumer, ordering, retries, dead letter.

### 4.4 Data model and data points

Tables/collections, columns (type, null, default), indexes, constraints, migrations (forward
and rollback), data retention, PII classification, data points/metrics this feature records.

| Table | Column | Type | Null | Notes |
| --- | --- | --- | --- | --- |
| refund | id | uuid | no | PK |
| refund | order_id | uuid | no | FK orders.id, index |
| refund | status | enum | no | AWAITING_APPROVAL above 1000 EUR, otherwise PENDING |

### 4.5 Sequence

```mermaid
sequenceDiagram
  Client->>RefundController: POST /orders/{id}/refunds
  RefundController->>RefundService: refund(cmd)
  RefundService->>OrdersClient: getOrder(id)
  RefundService->>RefundRepository: save(refund)
  RefundService-->>RefundController: current status
  RefundController-->>Client: 201
  opt Above 1000 EUR
    Approver->>RefundService: second approval
    RefundService->>RefundRepository: set PENDING
  end
  RefundService-->>Kafka: RefundRequested
```

### 4.6 Integration with other teams

Contracts we consume and provide, with the other team's LLD/repo reference, version, and what
changes on their side (and who does it).

## 5. Cross-cutting concerns

- Security: authentication, authorization per endpoint, input validation, secrets, audit trail.
- Errors and resilience: timeouts, retries, circuit breakers, idempotency, transactions.
- Observability: logs (no PII), metrics (names), traces, alerts, dashboards.
- Performance: expected load and budget (verified in the perf environment, not here).
- Configuration and feature flags; rollout, migration order and rollback plan.
- Backward compatibility and deprecation.

## 6. Test strategy

Map scenarios to this project's test levels, data and owners. Flag external checks.

## 7. Alternatives considered

Compare up to three viable approaches by user impact and cost of change. Explain the choice.

## 8. Risks

## 9. Work breakdown

Assign each team TS once. Scope its tests and `trace.dir`/{KEY}.md. Substitute the actual
directory and key. One path per line, no comments. Keep `guard.minScopeDepth` literal
folders before the first wildcard (Java 4, Node 2).

Node examples include `src/refunds/**`, `test/refunds/**` and `src/db/migrations/2026*-refund*.ts`.

```yaml
# sdlc-tasks
lane: patch                    # patch | component (a task edits an API file) | cross-component (from a solution slice)
# solutionSlice: 3f2a9c1b7d04  # cross-component only: the hash from sources/solution-slice.md
tasks:
  - id: T1
    title: Refund persistence and migration
    scope:
      - src/main/java/com/acme/payments/refund/persistence/**
      - src/main/resources/db/migration/V42__refund.sql
      - src/test/java/com/acme/payments/refund/persistence/**
    scenarios: []
    acceptance:
      - Given the migration runs, when the app starts, then table refund exists with the columns of 4.4
  - id: T2
    title: POST /orders/{orderId}/refunds
    dependsOn: [T1]
    scope:
      - src/main/java/com/acme/payments/refund/**
      - src/test/java/com/acme/payments/refund/**
      - docs/test-links/{KEY}.md
    scenarios: [TS-01, TS-02, TS-03, TS-04]
    acceptance:
      - Refund the customer's 50 EUR order on day 3 with 201, PENDING and an event (TS-01)
      - Refuse day 31 with 409 REFUND_WINDOW_CLOSED and store nothing (TS-02)
      - For another customer's order return 404 and store nothing (TS-03)
      - Return 201 with PENDING at 1000 EUR. At 1000.01 EUR return 201 with AWAITING_APPROVAL and hold payment until a second approval (TS-04)
```
