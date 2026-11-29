# ADR-0001: Idempotency and race conditions

**Date:** 2026-11-28

## Context

- Every `POST /api/v1/delivery-orders` needs an `Idempotency-Key`. The assignment requires:
  1. A new key creates or evaluates the order.
  2. The same request with the same key returns the existing result.
  3. The same key with different content returns a conflict.
  4. Concurrent requests with the same key never create more than one order.
- It also asks to explain how database constraints and transactions prevent race conditions.
- Several Delivery Order instances run at once, so checks in Java memory cannot be relied on.
- Pricing is stateless and has no side effects: calling it twice for the same order changes nothing.
- Pricing can be unavailable (503), and the client then retries. If the key were stored only together with its
  outcome, a client could send a **2 kg** parcel with key K, get 503, then send a **10 kg** parcel with the same K and
  have it confirmed: the key would no longer identify one request. The IETF `Idempotency-Key` draft and common APIs
  (for example Stripe) bind a key to the request when it is **first received**, not only when it succeeds.

## Decision

**Bind each key to its first request, decide once, and never lock.**

1. **Bind the key, or find its outcome** (`IdempotencyService.bindOrFindOutcome`), in its own short transaction:
   `INSERT idempotency_record (key, fingerprint) ON CONFLICT DO NOTHING`, without an outcome, committed before Pricing
   is called.
   - Bound to a different fingerprint → 409 `IDEMPOTENCY_CONFLICT`, decided or not.
   - Already decided, same fingerprint → return the stored outcome (201 with the stored order, or 422 with the stored
     rejection code).
   - New, or bound but not decided → continue.
2. **Decide without a transaction:** unsupported country, or call Pricing. If Pricing is unavailable, return 503; the
   key stays bound without an outcome, so only the same request can retry it.
3. **Record the outcome in one short transaction:**
   - eligible: insert the `delivery_order`, then
     `UPDATE idempotency_record SET outcome = 'CONFIRMED', order_id = … WHERE key = K AND outcome IS NULL`;
   - rejected: `UPDATE … SET outcome = 'REJECTED', rejection_code = … WHERE key = K AND outcome IS NULL`.
4. If the update changes 0 rows, another request decided the key first: the transaction rolls back (including the
   order insert) and the request reads the stored outcome with `IdempotencyService.findOutcome`, without binding again.

**Fingerprint:** SHA-256 of the normalised request, so `1012 ab` and `1012AB` count as the same request.

**How races are prevented (no application locking):**

- The **primary key** on `idempotency_record.idempotency_key` binds each key to one request across all instances.
- The **conditional update** (`WHERE outcome IS NULL`) lets exactly one request decide a key. A second update of the
  same key waits until the first transaction ends; PostgreSQL then re-checks the condition and updates 0 rows.
- The order and its outcome are written in **one transaction**, so the loser of a race never commits an order.
- A decided record never changes again, so there are no lost updates and no need for `@Version` or
  `SELECT … FOR UPDATE`.
- Named CHECK and foreign-key constraints (`confirmed_has_order`, `rejected_has_reason_code`,
  `undecided_has_no_result`, `order_id REFERENCES delivery_order`) make inconsistent rows impossible.
- No transaction spans the Pricing call; each transaction holds one or two statements.

```text
Request A                                        Request B (same key and body)
bindOrFindOutcome → 1 row                        bindOrFindOutcome → 0 rows, same fingerprint, undecided
call Pricing → eligible                          call Pricing → eligible
BEGIN; INSERT order A; UPDATE record (1 row)     BEGIN; INSERT order B; UPDATE record → waits for A
COMMIT                                           → re-checked: decided, 0 rows → ROLLBACK (order B discarded)
                                                 findOutcome → order A
201 order A                                      201 order A
```

## Alternatives considered

| Option | How it would work | Why not chosen |
| --- | --- | --- |
| **Claim the key as `IN_PROGRESS`** | The first request inserts the key with status `IN_PROGRESS`; others with that key get 409 "in progress" until it finishes. A lease (expiry time) lets another request take over the key if the first one crashes. | Concurrent duplicates are blocked instead of answered, and you need a lease, a take-over rule and crash recovery. Our design gives the same guarantees without blocking anyone. |
| **The same, with Hibernate `@Version`** | Like the row above, but the take-over is an optimistic-locking update: the entity's version must still match, or the update fails. | The same logic, written differently. The version is read in one transaction and checked in another, which is harder to follow than one conditional `UPDATE`. |
| **Lock the key for the whole request** | `SELECT … FOR UPDATE` on the key row, then call Pricing, then save, then commit. The second request waits on the lock. | The transaction and its database connection stay open during the Pricing call (up to about 4 s with the retry). At 150 requests/s with Pricing slow, the connection pool runs out and every request stalls. |
| **Unique key on `delivery_order`** | Add `idempotency_key UNIQUE` to the order table, with no separate table. | Rejections and keys that got 503 create no order, so there is no row in which to store their key or outcome. |
| **Store the key only with its outcome** | Write the idempotency record only after the decision (confirmed or rejected); write nothing before Pricing is called. | After a 503 nothing is stored, so the same key can be reused for a different request (2 kg, then 10 kg) and is accepted. That breaks "same key, different content → conflict". |
| **Release the key after a 503** | Bind the key first, as now, but delete the record when Pricing is unavailable. | Brings back the same gap: after the delete, a different request can take the key. |

## Consequences

- A key identifies one request for its whole life, including retries after 503.
- An instance crash before deciding leaves a bound, undecided record; the same request can still retry, a different
  one gets 409.
- A record is written twice at most: bound, then decided once by a conditional update. A decided record never changes
  again.
- Simultaneous duplicates each call Pricing before one wins. Harmless, because Pricing is stateless; only the first
  outcome is stored.
- A rejection is final for its key; a corrected order uses a new key.
- Idempotency records need a retention clean-up (see
  [idempotency record retention](../improvements/idempotency-record-retention.md)).
- The fingerprint depends on the field order of `OrderRequest`; reordering its fields changes stored fingerprints.
- Idempotency reads must use the primary database, not a read replica.
