# Deployment improvements

The repository runs locally with Docker Compose. This page lists the configuration both services read and what to
change before deploying them to a shared or production environment.

## Configuration

### Delivery Order

| Variable | Local Maven run | Docker Compose | Deployed environment |
| --- | --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `local` (default) | `local` (default) | `prod` (ECS JSON logs, INFO) or `dev` |
| `DELIVERY_DB_URL` | `jdbc:postgresql://localhost:5432/delivery` | `jdbc:postgresql://postgres:5432/delivery` | Per environment |
| `DELIVERY_DB_USER` | `delivery` | `delivery` | Runtime user with data access only (see below) |
| `DELIVERY_DB_PASSWORD` | Required | Defaults to `delivery-dev` | Required, from a secret manager |
| `PRICING_BASE_URL` | `http://localhost:8081` | `http://pricing-eligibility-api:8081` | Internal Pricing address |

The Pricing client settings in `application.yml` (`delivery.pricing.*`: timeouts, retry attempts, circuit breaker) can
be overridden per environment through Spring's environment variables, for example
`DELIVERY_PRICING_READ_TIMEOUT=2s`.

### Pricing & Eligibility

Pricing needs no database or secrets. It reads `SPRING_PROFILES_ACTIVE` and its tariff from `application.yml`
(`pricing.tariff.*`).

## Before deploying

### Secrets

- Remove the hardcoded `delivery-dev` fallback from Compose for anything beyond a developer machine.
- Inject `DELIVERY_DB_PASSWORD` from the platform's secret manager and rotate it independently of releases. Never put
  secrets in `application*.yml`, images or the repository.

## Path to production

A proposal for deploying both services to Azure: images in **Azure Container Registry (ACR)**, running on **Azure
Kubernetes Service (AKS)**, with the database on **Azure Database for PostgreSQL**. Nothing here is implemented in the
repository yet.

### Principles

- **Build once, deploy many:** each commit to `main` produces one image per service, tagged with the Git commit SHA. The
  same image is promoted unchanged from test to production; only configuration differs per environment.
- **One pipeline per service:** a pipeline runs only when its service's folder or contract in `docs/openapi/` changes,
  so the services stay independently deployable.
- **Trunk-based:** short-lived branches, a reviewed pull request with green checks, then merge to `main`.

### Pipeline

```mermaid
flowchart LR
    PR["Pull request"] --> CI["Build, unit and integration tests, scans"]
    CI --> M["Merge to main"]
    M --> IMG["Build image, tag with Git SHA"]
    IMG --> ACR[("Azure Container Registry")]
    ACR --> T["AKS test: deploy, smoke tests"]
    T --> A["AKS acceptance: end-to-end tests"]
    A --> G{"Manual approval"}
    G --> P["AKS production: rolling update"]
    P --> V["Health and metrics checks, roll back on failure"]
```

| Stage | What runs |
| --- | --- |
| Pull request | `mvn verify`: unit tests and integration tests (Testcontainers PostgreSQL, WireMock), JaCoCo coverage. Code generation from `docs/openapi/` fails the build when the services' contracts no longer match (ADR-0006). Dependency scan. |
| Merge to `main` | Build the image with the existing Dockerfile, scan it, and push it to ACR as `<service>:<git-sha>`. |
| Test | Deploy to the test AKS namespace and smoke-test: create an order, then read it. |
| Acceptance | End-to-end tests against both services and a real database. |
| Production | After a manual approval: rolling update, then automatic checks of health and error rates. |

The pipeline (for example Azure DevOps or GitHub Actions) signs in to Azure with workload identity federation, so no
Azure password or key is stored in the pipeline.

### On AKS

Each service gets a Deployment with at least two replicas and a ClusterIP Service. Only Delivery Order is exposed through
an Ingress; Pricing is reachable only from inside the cluster, and a NetworkPolicy allows calls from Delivery Order only.

- **Images:** AKS pulls from ACR with its managed identity (the `AcrPull` role), so no registry password is needed.
- **Configuration:** the variables in [Configuration](#configuration) come from a ConfigMap per environment.
- **Secrets:** `DELIVERY_DB_PASSWORD` comes from Azure Key Vault through the Secrets Store CSI driver, never from Git.
- **Probes:** Spring Boot enables `/actuator/health/liveness` and `/actuator/health/readiness` when it runs on
  Kubernetes. A pod receives traffic only once it is ready.
- **Shutdown:** graceful shutdown (the Spring Boot default since 3.4) lets a stopping pod finish its in-flight
  requests, including Pricing calls, during a rollout.
- **Scaling:** a HorizontalPodAutoscaler adds replicas under load. Its maximum is limited by the database: 10
  connections per Delivery Order instance (`maximum-pool-size`) times the maximum replicas must stay below
  PostgreSQL's `max_connections`. Idempotency works across replicas because all state is in PostgreSQL (ADR-0001).

### Database migrations

- Flyway runs as a Kubernetes Job **before** the new version is rolled out, with a database user that may change the
  schema. The application itself then runs with a user that can only read and write data, and with
  `SPRING_FLYWAY_ENABLED=false` (today Flyway runs when the application starts).
- Migrations are backward compatible (expand, then contract): old and new versions run side by side during a rolling
  update. For example, a new column is added in one release and an old one is removed only in a later release.

### Rollback

- Roll back by deploying the previous image tag. This works because migrations are backward compatible.
- Delivery Order and Pricing can be released in either order, because their contracts only change in additive ways.

### Deployment options

- **GitOps:** the pipeline updates the image tag in a Git repository with the Kubernetes manifests, and Argo CD or Flux
  applies it to AKS. Every deployment is then a reviewed Git change, and the cluster can be rebuilt from Git.
- **Push deployment:** the pipeline applies the manifests to AKS itself. Simpler to start with, but the cluster state is
  no longer described by Git alone.

Delivery performance can be tracked with the DORA metrics: deployment frequency, lead time for changes, change failure
rate and time to restore service.
