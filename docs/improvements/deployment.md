# Deployment improvements

What to change before deploying beyond a developer machine, and a proposed path to production.

## Before deploying

### Secrets

- Remove the hardcoded `delivery-dev` fallback from Compose for anything beyond a developer machine.
- Inject `DELIVERY_DB_PASSWORD` from the platform's secret manager and rotate it independently of releases. Never put
  secrets in `application*.yml`, images or the repository.

### API documentation

The `prod` profile turns off Swagger UI and springdoc's generated `/v3/api-docs`, so production does not publish an
interactive API console. The contract file itself is still served at `/openapi/<contract>.yaml`, so API consumers can
read it.

## Path to production

A proposal for deploying both services to Azure: images in **Azure Container Registry (ACR)**, running on **Azure
Kubernetes Service (AKS)**, with the database on **Azure Database for PostgreSQL**. Nothing here is implemented in the
repository yet.

### Principles

- **Build once, deploy many:** each commit to `main` produces one image per service, tagged with the Git commit SHA. The
  same image is promoted unchanged from test to production; only configuration differs per environment.
- **One pipeline per service:** a pipeline runs only when its service's folder or contract in `docs/openapi/` changes,
  and builds that service with its own Maven wrapper and POM, never the root POM, so the services stay independently
  deployable. The checkout still includes `docs/openapi/`, because each service generates its code from it.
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


### Deployment options

- **GitOps:** the pipeline updates the image tag in a Git repository with the Kubernetes manifests, and Argo CD or Flux
  applies it to AKS. Every deployment is then a reviewed Git change, and the cluster can be rebuilt from Git.


