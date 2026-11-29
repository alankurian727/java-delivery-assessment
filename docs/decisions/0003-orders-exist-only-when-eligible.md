# ADR-0003: Orders exist only when eligible

**Date:** 2026-11-28

## Context

The assignment contains two requirements that pull in different directions:

- "Create an order only when the delivery is eligible."
- For retrieving an order: "Minimum statuses: CONFIRMED, REJECTED, and PRICING_UNAVAILABLE."

Rejected and unavailable attempts still need to be answered consistently when a client repeats them (ADR-0001).

## Decision

- **An order exists only when Pricing returned an eligible, valid evaluation.** `delivery_order` holds confirmed orders
  only, with their confirmed price; the constraint `confirmed_status` enforces it.
- **Rejections are recorded as idempotency records, not orders** (`idempotency_record` with outcome `REJECTED` and the
  rejection code). A key whose request is not decided yet, for example after Pricing was unavailable, has a record
  without an outcome (ADR-0001).
- **All three statuses are part of the API, reported where they occur:**

| Status | Where the client sees it |
| --- | --- |
| `CONFIRMED` | 201 with the order and `Location`; retrievable with GET |
| `REJECTED` | 422 Problem with `orderStatus: REJECTED` and the rejection code; returned again for the same request and key |
| `PRICING_UNAVAILABLE` | 503 Problem with `orderStatus: PRICING_UNAVAILABLE` and `Retry-After`; no order is created and the key stays bound without an outcome, so the client retries the same request |

- **GET returns confirmed orders only**; any other ID gives 404. GET reads the stored price and never calls Pricing, so
  later tariff changes do not affect historical orders.

## Alternatives considered

| Option | How it would work | Why not chosen |
| --- | --- | --- |
| **Store every attempt as an order with a status** | Every evaluated request becomes a `delivery_order` row with `CONFIRMED`, `REJECTED` or `PRICING_UNAVAILABLE`; POST always returns 201 with `Location`, and GET returns all of them. | Contradicts "create an order only when eligible". Order rows without a price complicate the constraints, reports and integrations that expect an order to be a real delivery. |
| **Keep non-confirmed attempts only in memory or a cache** | Rejected and unavailable outcomes are kept in the instance's memory, or in a cache such as Redis, instead of the database. | Does not work across instances or restarts: a repeated request could reach another instance and get a different answer. |

## Consequences

- A reviewer may expect GET to return REJECTED orders; this interpretation is stated in the README.
- Business data (orders) and technical bookkeeping (idempotency records) stay separate, each with its own constraints
  and retention.
- If rejected attempts must become retrievable later, they can be exposed from the idempotency records (for example an
  `order-requests` resource) without changing the order model.
