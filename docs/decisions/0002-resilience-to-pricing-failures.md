# ADR-0002: Resilience to Pricing failures

**Date:** 2026-11-28

## Context

- Delivery Order calls Pricing synchronously for every new order. If Pricing is unavailable, Delivery Order must
  **never produce a false confirmation**.
- Performance assumptions: 25 requests/s normally, 150 at peak; Pricing answers in 50–150 ms normally and 2–5 s when
  degraded; several Delivery Order instances run at once.
- The assignment asks for timeouts, bounded retries (never for validation failures or business rejections), and an
  explanation of threads, back-pressure and scaling.

## Decision

**Timeouts** (`RestClient` with the JDK `HttpClient`): connect 500 ms, read 2 s, per attempt. Slower than 2 s counts
as unavailable.

**Retry** (Resilience4j): at most one extra attempt, after a random 100–200 ms wait, only when retrying is safe and
useful:

| Failure | Retried? | Why |
| --- | --- | --- |
| Connection refused, connect timeout | Yes | The request never reached Pricing |
| 502, 503, 504 | Yes | Usually brief: restart, overload, gateway |
| Read timeout | No | Pricing may still be working; retrying doubles load on a slow service |
| 500, invalid response | No | Not temporary |
| 4xx | No | Delivery Order's own bug; answered with 500 |
| Business rejection | No | A normal answer, not an error |

**Circuit breaker** (Resilience4j), around the retry: opens when at least 50% of the last 20 calls failed (after at
least 10 calls), fails fast for 10 s, then lets trial calls through. Business rejections and 4xx do not count as
failures. One call counts once, however many attempts it made.

**Response check:** the answer is trusted only if `requestId` matches, `eligible` is a boolean, and the total is EUR,
non-negative and in whole cents. Anything else is an invalid response.

**No false confirmation:** every failure (timeout, connection failure, server error, invalid response, open circuit)
becomes 503 `PRICING_UNAVAILABLE` with `Retry-After: 5`, and **no order is created**. The key stays bound to the
request without an outcome (ADR-0001), so the client retries the same request with the same key.

**Threads and back-pressure:**

- Requests run on virtual threads, so requests waiting for Pricing do not exhaust request threads.
- No transaction or database connection is held during the Pricing call; the HikariCP pool of 10 per instance only
  serves short transactions.
- No client-side bulkhead: the timeouts bound each wait and the circuit breaker sheds load during an outage. Protecting
  Pricing's capacity is Pricing's own job (Tomcat limits or a gateway).
- Instances are stateless; state lives in PostgreSQL, so Delivery Order scales horizontally.

## Alternatives considered

| Option | How it would work | Why not chosen |
| --- | --- | --- |
| **Deferred processing** | When Pricing is down, store the request as `PRICING_UNAVAILABLE`, answer 202 Accepted, and let a background job retry Pricing later; the client polls for the result. | Needs a stored pending state, a scheduler, retry limits and a polling or callback API. The client gets no answer until later. A 503 with `Retry-After` gives the same safety, and the client simply retries. |
| **More retries** | Retry every failure (including read timeouts and 500), or up to 3–5 attempts with backoff. | A slow or failing Pricing gets two to five times the load exactly when it struggles, and the client waits up to 10 s or more instead of getting a fast 503. One retry for failures that never reached Pricing is enough. |
| **Timeouts and retry only, no circuit breaker** | Every request still calls Pricing during an outage and waits for its timeout. | During an outage each request waits up to 2 s for nothing, and Pricing never gets room to recover. The breaker turns that into an immediate 503 after a few failures. |
| **A bulkhead** | Allow at most, say, 50 concurrent Pricing calls per instance; further calls fail at once. | Its main job, protecting Pricing from overload, belongs to Pricing (Tomcat limits, a gateway). With virtual threads and a 2 s timeout, what it adds to Delivery Order is small. |
| **A fixed pool of platform threads** | Tomcat's default thread pool (200 threads), tuned to the expected number of requests waiting for Pricing. | At 150 requests/s with Pricing degraded, each request waits up to the 2 s timeout, so about 300 wait at once (more with the retry) and the 200 threads run out. Virtual threads remove that limit with one setting. |
| **A reactive stack** | WebFlux and R2DBC: non-blocking calls instead of blocked threads. | Solves the same waiting-threads problem as virtual threads, but rewrites the controller, service and persistence layers and makes the code harder to read. |

## Consequences

- Worst case before a 503 is about 2 s for a read timeout; about 4.2 s only if Pricing answers 502/503/504 after nearly
  2 s twice.
- During a sustained outage, the circuit makes clients get 503 immediately instead of waiting.
- A sudden burst against a slow Pricing is not capped until the circuit opens.
- Events are logged without personal data: `pricing.call_failed` (with the reason), `pricing.call_retry`,
  `pricing.circuit_state_changed`.
