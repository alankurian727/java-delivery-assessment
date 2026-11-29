# ADR-0004: HTTP and error model

**Date:** 2026-11-28

## Context

- A business rejection must not be returned as HTTP 500, and the chosen HTTP and response-model strategy must be
  documented.
- Errors should use a consistent structure, preferably RFC 9457 Problem Details, without stack traces, database
  details, hostnames or class names.
- Both APIs are contract-first (ADR-0006): models are generated from the OpenAPI contracts.

## Decision

**Business rejections are answers, not server errors:**

| API | Eligible | Not eligible |
| --- | --- | --- |
| Pricing | 200 with `eligible: true`, price and components | **200** with `eligible: false`, `rejectionCode` and message: the evaluation succeeded, its answer is "no" |
| Delivery Order | 201 with the order | **422** Problem with the rejection code and `orderStatus: REJECTED`: the order request could not be fulfilled |

**Every error is RFC 9457 Problem Details** (`application/problem+json`): `type`, `title`, `status`, optional
`detail`, plus `code` (required, stable), `correlationId` and `violations` (`field`, `message`). The body is the
`Problem` class generated from each contract, not Spring's `ProblemDetail`.

| Status | `code` | When |
| --- | --- | --- |
| 400 | `VALIDATION_FAILED` | Invalid body fields, headers or path values; malformed JSON |
| 404 | `ORDER_NOT_FOUND` | Unknown order ID |
| 409 | `IDEMPOTENCY_CONFLICT` | Same key, different request |
| 422 | rejection code | Delivery not eligible |
| 503 | `PRICING_UNAVAILABLE` | Pricing failed; with `Retry-After` |
| 405, 406, 415, 404 | `REQUEST_NOT_SUPPORTED` | Wrong method, Accept, Content-Type or path; Spring's status and headers (such as `Allow`) kept |
| 500 | `INTERNAL_ERROR` | Anything else; generic text |

**One handler per service** (`ApiExceptionHandler`): one handler for all invalid input, one per business outcome, and
one fallback. Responses never contain exception messages, rejected values or stack traces. Each 400 logs one event
with a reason; each 500 logs the stack trace; database errors are configured to leave out row values.

## Alternatives considered

| Option | How it would work | Why not chosen |
| --- | --- | --- |
| **Pricing returns 4xx for a rejection** | Pricing answers an ineligible delivery with, for example, 422 instead of 200. | A rejection is a correct answer to a valid request. A 4xx would make Delivery Order treat it as its own bug. |
| **Delivery Order returns 201 with status `REJECTED`** | Every evaluated request is stored as an order, and a rejected one is returned with 201, `Location` and `status: REJECTED`. | Contradicts "create an order only when eligible" (ADR-0003). |
| **Spring's `ProblemDetail` with extension properties** | Build errors with Spring's `ProblemDetail` and add `code` and `correlationId` as extra properties. | The extra fields are untyped and not tied to the contract's `Problem` schema, so `code` cannot be made mandatory. |
| **Spring's automatic Problem Details** | Switch on Spring's built-in error handling (`spring.mvc.problemdetails.enabled`) instead of our own handler. | Its responses lack `code`, `correlationId` and `violations`, so clients would see two error shapes. |

## Consequences

- Clients get one error shape for every status and can branch on `code`.
- New error cases are added to the handler and their `code` to the contract's list of known codes.
- The two services share the format, not the code.
