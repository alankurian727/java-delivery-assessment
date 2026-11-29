# ADR-0006: Contract-first APIs without shared code

**Date:** 2026-11-28

## Context

- Both services live in one repository but must be independently buildable and deployable, and must not share a
  database.
- Delivery Order calls Pricing, so it needs Pricing's request and response models.
- The assignment warns that shared DTO modules create release coupling, and suggests contracts in `docs/openapi/`.

## Decision

- **Each contract exists once,** in `docs/openapi/` (`delivery-order.yaml`, `pricing-eligibility.yaml`), and is
  written before the code.
- **Each service generates its own code** with `openapi-generator-maven-plugin`:
  - Pricing: its server interface and models;
  - Delivery Order: its server interface and models, and its own copy of the Pricing client models, in its own
    package.
- **No shared module:** the services share contracts, not classes. Each maps the generated models to its own domain.
- Docker images build from the repository root, so they can read `docs/openapi/`. Generated code is not committed.

## Alternatives considered

| Option | How it would work | Why not chosen |
| --- | --- | --- |
| **A shared DTO module** | A Maven module, say `pricing-api-model`, with the request and response classes; both services depend on it. | Both services must upgrade together: a change for Pricing forces a new Delivery Order build and release, even when Delivery Order does not care. The assignment warns about exactly this release coupling. |
| **A copy of the Pricing contract in Delivery Order** | Delivery Order keeps its own `pricing-eligibility.yaml` and generates its client models from that copy. | Two copies of one contract that drift apart silently: Pricing changes its file, Delivery Order's copy stays old, and the mismatch is found only at runtime. |
| **Code-first with springdoc** | Write the controllers and models in Java; springdoc generates the OpenAPI document from the code. | The contract then follows the code instead of leading it, so an accidental code change silently changes the API. Delivery Order would still write Pricing's client models by hand. |
| **A versioned contract artifact** | Publish each contract as a versioned artifact (for example to a Maven repository or a schema registry); consumers pin a version. | The usual choice when services live in separate repositories, but it needs publishing, versioning and a registry. Too much setup for two services in one repository; it is the next step if they are split (see Consequences). |

## Consequences

- A Pricing contract change regenerates Delivery Order's client models in the same build, so a mismatch fails at
  compile time.
- Small duplication is accepted, for example the correlation-ID filter exists in both services.
- If the services move to separate repositories, the contracts become versioned artifacts, with breaking-change checks
  and consumer-driven contract tests.
