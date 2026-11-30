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

- This is a fixed, known value on purpose, for local development only. It is not a secret: PostgreSQL is published
  only on `127.0.0.1:5432`, so database tools on your own machine (such as DBeaver) can connect, but other machines
  cannot. If PostgreSQL already runs on your machine, port 5432 is taken and Compose fails to start; stop it or change
  the host port in `docker-compose.yaml`.
- The value is listed in [`.env.example`](.env.example). Compose falls back to the same value, so
  `docker compose up` works without a `.env` file.
- To use another password, copy `.env.example` to `.env` (git-ignored) and change it before the first startup. An
  existing database keeps its password until you remove its volume with `docker compose down -v`.
- The application itself has no default password: outside Compose, set `DELIVERY_DB_PASSWORD` (see
  [Build and run with Maven](#build-and-run-with-maven)). Production reads it from a secret manager (see
  [deployment improvements](docs/improvements/deployment.md)).


## Build and run with Maven

The two services are separate Maven projects: each has its own POM and Maven wrapper, produces its own executable JAR
and has its own Dockerfile. There is no parent or aggregator POM, so each service is built, versioned and deployed on
its own. A local Maven installation is optional; JDK 21 or newer is needed.

Build and test one service from its folder:

```sh
cd delivery-order-api && ./mvnw clean verify
```

```sh
cd pricing-eligibility-api && ./mvnw clean verify
```

To build and test both in one go, run [`build.sh`](build.sh) from the repository root. It runs the same command in
each service folder, one after the other, and stops at the first failure. Other Maven goals can be passed, for
example `./build.sh spotless:apply`:

```sh
./build.sh
```

`verify` also checks the formatting with Spotless ([Google Java Format](https://github.com/google/google-java-format))
and fails on unformatted code. Fix it in a service folder with `./mvnw spotless:apply`, or in both with
`./build.sh spotless:apply`.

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

In each service folder, `./mvnw clean verify` (or `./build.sh` for both) runs the unit tests (`*Test`) and integration
tests (`*IT`), and writes a coverage report to `target/site/jacoco/index.html`.

- **Pricing & Eligibility:** every pricing and eligibility rule, the boundary weights, postcode normalisation, money
  rounding, and the API over real HTTP.
- **Delivery Order:** the idempotency decisions and order flow (unit), the Pricing client against a WireMock Pricing
  (timeouts, retry, circuit breaker, invalid responses), the full API against PostgreSQL and WireMock (including 10
  concurrent requests with one key), and the database constraints.

Delivery Order's database tests start PostgreSQL with Testcontainers, so **Docker must be running**. With Colima or
another Docker runtime that does not use `/var/run/docker.sock`, set `DOCKER_HOST` as described in the
[Testcontainers documentation](https://java.testcontainers.org/supported_docker_environment/).

## Example requests

Each service's `sample-requests/` folder has `curl` commands for every scenario, each with its expected result, and a
`.http` file with the same main scenarios for IntelliJ IDEA, VS Code or any other `.http` client.

### Delivery Order

[`delivery-order-api/sample-requests/`](delivery-order-api/sample-requests/)

### Pricing & Eligibility

[`pricing-eligibility-api/sample-requests/`](pricing-eligibility-api/sample-requests/)


## Privacy and GDPR

Delivery Order processes personal data (sender and recipient names and postal codes), so the GDPR applies. 
Items marked *proposal* are not implemented in this assessment.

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
- Clients submit parcel weight as a positive integer in grams, because the tariff bands are defined in whole grams and no
  rounding rule is specified.
- Only confirmed deliveries are stored as orders and can be retrieved with `GET`. A rejected request, or one made while
  Pricing is unavailable, gets its status in the response to the `POST`, but is not stored as an order.
- An `Idempotency-Key` can be any value of 1 to 128 printable ASCII characters without spaces. It is case-sensitive and
  does not have to be a UUID.

## Known limitations

- **No authentication yet.** In production, both services would accept OAuth 2.0 JWT access tokens from an identity
  provider, checking scopes per endpoint, and Delivery Order would call Pricing with its own client-credentials
  token. Idempotency keys, global today, would then be scoped per client. See
  [production authentication and authorisation](docs/improvements/authentication.md).
- **Not implemented:** the idempotency record clean-up job [idempotency-record-retention.md](docs/improvements/idempotency-record-retention.md)
- **Database changes:** the schema is a single Flyway migration. If you ran an earlier version locally, recreate the
  database with `docker compose down -v`.
