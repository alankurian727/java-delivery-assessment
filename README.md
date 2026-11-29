# Java Delivery Assessment

Two independently deployable Java 21 and Spring Boot services for a Dutch parcel company. Delivery Order accepts
delivery orders, asks Pricing & Eligibility whether a delivery is allowed and what it costs, and creates an order only
when it is eligible.

| Service | Port | Responsibility |
| --- | --- | --- |
| `delivery-order-api` | 8080 | Delivery order HTTP API, PostgreSQL persistence, and pricing client |
| `pricing-eligibility-api` | 8081 | Stateless pricing and eligibility evaluation |

- [Architecture](docs/architecture.md): request flow, business scenarios, retries and circuit breaker, concurrency and
  the data model, with diagrams.
- [Decision records](docs/decisions/): the main design decisions (ADR-0001 to ADR-0006), with the alternatives
  considered.
- [API contracts](docs/openapi/): OpenAPI definitions both services generate their code from.
- [Improvements](docs/improvements/): [deployment](docs/improvements/deployment.md),
  [production authentication and authorisation](docs/improvements/authentication.md), and
  [idempotency record retention](docs/improvements/idempotency-record-retention.md).

## How Delivery Order behaves

| Situation | Response |
| --- | --- |
| Eligible delivery | `201 Created` with the order and a `Location` header; the confirmed price is stored |
| Same request again with the same `Idempotency-Key` | `201` with the same order; Pricing is not called again |
| Same key with a different request | `409 IDEMPOTENCY_CONFLICT` |
| Not eligible (weight above 20 kg, same-day between postcode areas, country other than NL) | `422` with the rejection code; no order is created; repeating the request returns the same `422` |
| Invalid input or missing `Idempotency-Key` | `400 VALIDATION_FAILED` |
| Pricing slow, failing or returning an invalid answer | `503 PRICING_UNAVAILABLE` with `Retry-After: 5`; no order is created and the key stays bound to this request, so retry the same request with the same key |
| `GET` an order | The stored order and price, without calling Pricing; unknown ID gives `404 ORDER_NOT_FOUND` |

Errors are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) Problem Details with a `code` and a `correlationId`.
Concurrent requests with the same key create exactly one order. Calls to Pricing use a 500 ms connect and 2 s read
timeout, at most one retry for connection failures and 502/503/504, and a circuit breaker.

## Run with Docker Compose

With Docker running, start the stack from the repository root and check both APIs.

```sh
docker compose up --build --wait
curl -fsS http://localhost:8080/actuator/health
curl -fsS http://localhost:8081/actuator/health
```

With the standalone Compose tool, use `docker-compose` instead of `docker compose`.
Both health endpoints should return `{"status":"UP"}`. Compose builds both
services with their Maven wrappers and starts PostgreSQL on the Compose network.

Use `docker compose logs -f` to view logs and `docker compose down` to stop the
stack. PostgreSQL data persists in the named volume.

### Local database credentials

Compose creates PostgreSQL with the database `delivery`, the user `delivery` and the password `delivery-dev`.

- This is a fixed, known value on purpose, for local development only. It is not a secret: PostgreSQL has no
  published port, so only Delivery Order can reach it on the Compose network.
- The value is listed in [`.env.example`](.env.example). Compose falls back to the same value, so
  `docker compose up` works without a `.env` file.
- To use another password, copy `.env.example` to `.env` (git-ignored) and change it before the first startup. An
  existing database keeps its password until you remove its volume with `docker compose down -v`.
- The application itself has no default password: outside Compose, set `DELIVERY_DB_PASSWORD` (see
  [Build and run with Maven](#build-and-run-with-maven)). Production reads it from a secret manager (see
  [deployment improvements](docs/improvements/deployment.md)).

## Example requests

### Delivery Order

[`delivery-order-api/sample-requests/`](delivery-order-api/sample-requests/) has `curl` commands for every scenario,
each with its expected result.

With the stack running, create an order (expect HTTP 201 with `"status":"CONFIRMED"`, a price of 8.95 and a
`Location` header):

```sh
curl -si http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: 8fc11c85-630d-4044-a620-cc862b8e19d5' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}'
```

- Run the same command again: the same order is returned.
- Change `weightInGrams` but keep the key: HTTP 409 `IDEMPOTENCY_CONFLICT`.
- Use a new key and `"weightInGrams":25000`: HTTP 422 `WEIGHT_LIMIT_EXCEEDED`.
- Use a new key and `"countryCode":"BE"` for the recipient: HTTP 422 `UNSUPPORTED_COUNTRY`.
- Stop Pricing (`docker compose stop pricing-eligibility-api`) and use a new key: HTTP 503 `PRICING_UNAVAILABLE`.
  Start it again and repeat the same request: HTTP 201.

Retrieve the order with the ID from the `Location` header:

```sh
curl -s http://localhost:8080/api/v1/delivery-orders/<orderId>
```

### HTTP request files

Each service has a `.http` file in its `sample-requests/` folder:
[`delivery-order-api.http`](delivery-order-api/sample-requests/delivery-order-api.http) and
[`pricing-eligibility-api.http`](pricing-eligibility-api/sample-requests/pricing-eligibility-api.http). They cover
successful orders, idempotency, business rejections and invalid requests, each request with an `# Expected:` comment,
and run in IntelliJ IDEA, VS Code (REST Client or httpyac) or any other `.http` client.

- The base URL is set at the top of each file (`@baseUrl`).
- In the Delivery Order file, run "Create order" first, then paste its `orderId` into `@orderId` at the top to run
  "Get order".
- The `Idempotency-Key` values are fixed examples: sending a request again returns the same result. To create a new
  order, change the key.

### Pricing & Eligibility

These `curl` commands call the Pricing & Eligibility API directly.
[`pricing-eligibility-api/sample-requests/`](pricing-eligibility-api/sample-requests/) has
`curl` commands for every scenario, each with its expected result.

Eligible delivery, the assignment's example (expect HTTP 200 and a price of 8.95):

```sh
curl -s http://localhost:8081/api/v1/pricing/evaluations \
  -H 'Content-Type: application/json' \
  -H 'X-Correlation-ID: example-1' \
  -d '{"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869","originPostalCode":"1012 AB","destinationPostalCode":"5611EM","weightInGrams":2750,"deliveryType":"NEXT_DAY"}'
```

Business rejection (expect HTTP 200 with `"eligible":false` and `WEIGHT_LIMIT_EXCEEDED`):

```sh
curl -s http://localhost:8081/api/v1/pricing/evaluations \
  -H 'Content-Type: application/json' \
  -d '{"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869","originPostalCode":"5611EM","destinationPostalCode":"3011AB","weightInGrams":20001,"deliveryType":"STANDARD"}'
```

Same-day delivery between different areas (expect HTTP 200 with `SAME_DAY_NOT_SUPPORTED`):

```sh
curl -s http://localhost:8081/api/v1/pricing/evaluations \
  -H 'Content-Type: application/json' \
  -d '{"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869","originPostalCode":"5611EM","destinationPostalCode":"1012AB","weightInGrams":100,"deliveryType":"SAME_DAY"}'
```

Invalid request (expect HTTP 400 Problem Details with `VALIDATION_FAILED`):

```sh
curl -s http://localhost:8081/api/v1/pricing/evaluations \
  -H 'Content-Type: application/json' \
  -d '{"requestId":"7cb82db3-fe9a-49e1-a0f9-fdeae2455869","originPostalCode":"0123AB","destinationPostalCode":"5611EM","weightInGrams":0,"deliveryType":"NEXT_DAY"}'
```

## Build and run with Maven

Each service has its own Maven wrapper. A local Maven installation is optional.

From the repository root, build both services with JDK 21 using the root
aggregator POM and the root Maven wrapper:

```sh
./mvnw clean verify
```

`verify` also checks the formatting with Spotless ([Google Java Format](https://github.com/google/google-java-format))
and fails on unformatted code. Fix it with:

```sh
./mvnw -pl delivery-order-api,pricing-eligibility-api spotless:apply
```

**The root POM is only a convenience** for building and testing both services with one command during development and
review. It is not a parent POM and is never released. Each service owns its POM and Maven wrapper, produces its own
executable JAR and has its own Dockerfile. In production, each service is built with its own wrapper and POM, and
versioned and deployed separately; the root POM is not used. Configure PostgreSQL and the Pricing endpoint for
Delivery Order in the deployment environment.

To build either service independently, point its wrapper at its own POM:

```sh
./delivery-order-api/mvnw -f delivery-order-api/pom.xml clean verify
./pricing-eligibility-api/mvnw -f pricing-eligibility-api/pom.xml clean verify
```

Both services generate their API interfaces and models from the shared
OpenAPI contracts in [`docs/openapi/`](docs/openapi/), so a service build needs
that folder from the same checkout. To build a single service image, run
`docker build` from the repository root:

```sh
docker build -f delivery-order-api/Dockerfile -t delivery-order-api .
docker build -f pricing-eligibility-api/Dockerfile -t pricing-eligibility-api .
```

Run Pricing with `cd pricing-eligibility-api && ./mvnw spring-boot:run`.
Its health endpoint is `http://localhost:8081/actuator/health`.

Delivery Order requires a running PostgreSQL instance. It defaults to
`jdbc:postgresql://localhost:5432/delivery` with the user `delivery`. Set
`DELIVERY_DB_PASSWORD` and override `DELIVERY_DB_URL` or `DELIVERY_DB_USER`
as needed before running `cd delivery-order-api && ./mvnw spring-boot:run`.
Its health endpoint is `http://localhost:8080/actuator/health`.
Set `PRICING_BASE_URL` to override the default `http://localhost:8081`.

## Tests

`./mvnw clean verify` runs the unit tests (`*Test`) and integration tests (`*IT`) of both services, and writes a
coverage report per service to `target/site/jacoco/index.html`.

- **Pricing & Eligibility:** every pricing and eligibility rule, the boundary weights, postcode normalisation, money
  rounding, and the API over real HTTP.
- **Delivery Order:** the idempotency decisions and order flow (unit), the Pricing client against a WireMock Pricing
  (timeouts, retry, circuit breaker, invalid responses), the full API against PostgreSQL and WireMock (including 10
  concurrent requests with one key), and the database constraints.

Delivery Order's database tests start PostgreSQL with Testcontainers, so **Docker must be running**.

## Privacy and GDPR

Delivery Order processes personal data (sender and recipient names and postal codes), so the GDPR (AVG in the
Netherlands) applies. Items marked *proposal* are not implemented in this assessment.

**Data minimisation and purpose limitation**

- Delivery Order stores only what a delivery needs: sender and recipient name, postal code and country, parcel weight,
  delivery type, `customerReference` and the confirmed price. No street address, phone number, email or date of birth
  is collected.
- Pricing receives no names: only postal codes, weight and delivery type.
- The data is used to price, confirm and carry out the delivery, nothing else. Idempotency records keep a SHA-256
  fingerprint of the request, not the request itself.
- Error responses never echo submitted values.

**Retention**

- Orders are kept as long as the delivery and legal obligations require. The confirmed price is a financial record,
  which under Dutch tax law generally has to be kept for 7 years; confirm the exact period with legal advice.
- Names are not needed for that record, so they can be anonymised once the delivery period is over (*proposal*: a
  scheduled job).
- Idempotency records are only needed while a client may retry and get their own short retention period
  ([idempotency record retention](docs/improvements/idempotency-record-retention.md), *proposal*).

**Right to erasure**

- On request, the names on a customer's orders are removed or anonymised (*proposal*: an erasure process).
- Where a legal retention obligation applies (GDPR Article 17(3)(b)), the order and its price are kept without the
  names.
- The idempotency record references the order, so it is deleted before an order itself is deleted.

**Auditability without unnecessary personal data**

- Events are traced by technical identifiers only: `orderId`, `pricingRequestId`, `correlationId`, `traceId`, and in
  production the client ID from the access token
  ([production authentication](docs/improvements/authentication.md)).

**Observability without leaking personal data**

- Logs never contain names, postal codes, request bodies or the `Authorization` header; a test checks that names do
  not appear in the log output.
- Database errors leave out row values (`logServerErrorDetail=false`); a test checks that a constraint violation does
  not expose names or postal codes.
- Internal errors return a generic `500 INTERNAL_ERROR` without stack traces or internal details.
- All test data and examples are fictional.

## Assumptions

- The urban-area surcharge applies when the origin or the destination postal code is in 1000AA–1099ZZ, and it is
  charged once when both are.
- Prices are in whole euro cents, so an amount has at most two decimal places.
- Only confirmed deliveries are stored as orders and can be retrieved with `GET`. A rejected request, or one made while
  Pricing is unavailable, gets its status in the response to the `POST`, but is not stored as an order.
- An `Idempotency-Key` can be any value of 1 to 128 printable ASCII characters without spaces. It is case-sensitive and
  does not have to be a UUID.

## Known limitations

- **No authentication yet.** In production, both services would accept OAuth 2.0 JWT access tokens from an identity
  provider, checking scopes per endpoint, and Delivery Order would call Pricing with its own client-credentials
  token. Idempotency keys, global today, would then be scoped per client. See
  [production authentication and authorisation](docs/improvements/authentication.md).
- **Not implemented:** authentication (see above), the idempotency record clean-up job, and exporting traces to a
  tracing backend (trace and span IDs are logged and propagated, but spans are not sent anywhere).
- **Database changes:** the schema is a single Flyway migration. If you ran an earlier version locally, recreate the
  database with `docker compose down -v`.
