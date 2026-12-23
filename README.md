# CINX Microservices

## Overview

CINX is a domain-oriented backend platform for an online learning ecosystem. The final deployable topology is:

- `auth`
- `user`
- `commerce`
- `learning`
- `reporting`
- `notification`
- `recommendation`
- `subtitle-ai`
- `gateway`
- `eureka`

The frontend talks to resource-based public APIs through `gateway`; it does not need to know the deployable boundaries.

## Tech Stack

- Java 21, Spring Boot 3.5.x, Spring Cloud 2025.0.1
- MySQL 8.0, database per deployable
- RabbitMQ 3 with transactional outbox/inbox patterns
- The `auth` service for authentication: accounts, Google sign-in, TOTP, sessions, roles and every access token (RFC 9068 JWTs)
- Netflix Eureka and Spring Cloud Gateway
- Docker and Docker Compose

## Public API Contract

- Commerce: `/api/v1/cart`, `/api/v1/wishlist`, `/api/v1/orders`, `/api/v1/vouchers`, `/api/v1/payments`
- Learning: `/api/v1/courses`, `/api/v1/enrollments`, `/api/v1/learning`, `/api/v1/assessments`, `/api/v1/community`, `/api/v1/certificates`
- Identity/profile/reporting: `/api/v1/identity`, `/api/v1/profiles`, `/api/v1/reporting`

All Java resource services verify auth's JWTs offline with the configured issuer (`AUTH_ISSUER_URI`), JWKS URL (`AUTH_JWK_SET_URI`) and required audience (`AUTH_AUDIENCE`, `cinx-api` for most services). The sign-in API is `/api/v1/auth/**` (`contracts/openapi/cinx-auth.yaml`).

Commerce checkout requires an `Idempotency-Key` header. Vouchers support fixed or capped-percentage discounts,
course/category/instructor targeting, total and per-user limits, first-purchase eligibility, and cart preview via
`GET /api/v1/vouchers/{code}/preview`. Voucher usage is consumed when the order is created and is not restored.

## Repository Layout

```text
cinx/
├── auth/            # Identity provider: accounts, sessions, TOTP, Google, token issuer, ban/audit/outbox
├── common/          # Shared MVC/JPA/messaging utilities
├── common-security/ # Servlet-neutral JWT authority conversion
├── commerce/        # Cart, wishlist, orders, vouchers and payments
├── eureka/          # Eureka service registry
├── gateway/         # Resource-based v2 API Gateway
├── learning/        # Catalog, entitlements, progress, assessments, community, certificates
├── notification/    # Device tokens, FCM, email and WebSockets
├── recommendation/  # Recommendation engine
├── reporting/       # Event-fed reporting projections
├── subtitle-ai/     # AI subtitle worker
├── user/            # Profiles, instructor onboarding and policy
├── mysql-init/      # Database initialization scripts
└── docker-compose.yml
```

## Run Locally

Each service's `application.yaml` reads every environment-specific value from a `${VAR}` placeholder, so one image runs anywhere. Only `local` and `test` have a profile file:

| Profile | Purpose | Configuration source |
|---|---|---|
| none | Containers started by Docker Compose | `application.yaml` with values from `env/dev/common.env` (shared) plus the service's own env file, if it has one |
| `local` | Services started from an IDE or Maven on a developer machine | `application-local.yaml` (localhost endpoints) plus `env/local.env` |
| `test` | Automated unit and integration tests | `src/test/resources/application-test.yaml` |

There are two ways to run the stack. Both use the same variable names.

### Daily development: infrastructure in Docker, services on the host

```bash
cp env/local.env.example env/local.env
for file in mysql rabbitmq auth; do cp env/dev/$file.env.example env/dev/$file.env; done
scripts/auth-keys.sh   # signing key, TOTP key and service-client secrets for auth
docker compose up -d mysql rabbitmq redis mailpit
mvn clean install -DskipTests
mvn spring-boot:run -pl eureka -Dspring-boot.run.profiles=local
mvn spring-boot:run -pl gateway -Dspring-boot.run.profiles=local
mvn spring-boot:run -pl learning -Dspring-boot.run.profiles=local
```

Replace the placeholders in the copied files. `MYSQL_ROOT_PASSWORD` and `RABBITMQ_*` in `env/local.env` must equal the values in `env/dev/mysql.env` and `env/dev/rabbitmq.env` (`RABBITMQ_DEFAULT_USER` / `RABBITMQ_DEFAULT_PASS`), and each `CINX_*_SERVICE_CLIENT_SECRET` must equal the one in `env/dev/auth.env` (`scripts/auth-keys.sh` fills a missing one the same everywhere). Registration codes arrive in Mailpit at `http://localhost:8025`; see [`docs/guides/auth.md`](docs/guides/auth.md).

- The `local` profile imports `../env/local.env`, resolved against the JVM working directory. Maven runs in the module directory, so it works as shown. An IDE run configuration must set the working directory to the module; otherwise the optional import finds nothing and secrets stay empty.
- Spring reads the file as Java properties and the Python modules read it as dotenv, so write plain `KEY=value`: no quotes and no `export`. Operating-system environment variables override it.
- `recommendation` and `subtitle-ai` run manually and are excluded from the local Docker Compose. In production `subtitle-ai` runs on the worker machine (`docker-compose.worker.yml`). Each module has its own example settings file for local runs; the module's file overrides the shared local settings.

### Full stack in Docker

```bash
for file in env/dev/*.env.example; do cp "$file" "${file%.example}"; done
mvn clean package -DskipTests
docker compose up -d --build
```

Compose builds each image from the jar in `<module>/target`, so package first. No Spring profile is set; the values come from the env files below. The same images and variable names are what a future deployment runs with its own env files.

## Environment Files

Files matching `env/**/*.env` are ignored by Git; only the `*.env.example` templates are committed. Secrets are scoped by container, and the root `.env` is no longer used.

- `env/local.env`: host-side values for the `local` profile and the Python modules (see above).
- `env/dev/common.env`: every key two or more Java services use, once: URLs, RabbitMQ, Redis, the database user and password, object storage and the shared mail account.
- `env/dev/<service>.env`: only what that service alone needs: its database URL, its own `CINX_*_SERVICE_CLIENT_SECRET` (auth's file lists all of them, because auth checks every service's secret) and third-party keys.
- `env/prod/`: the same files for the VPS (`docker-compose.prod.yml`). Create them with `python scripts/gen-prod-env.py`, which generates each random secret once, shares it across files and leaves `FILL_ME` where only the operator knows the value. Never committed.
- Why three environments: `local` runs services on the host (`localhost` endpoints), the default `env/dev` runs the full stack in Docker (container hostnames), `env/prod` is the VPS stack (real domains and secrets). Only the hostnames and the secrets differ.
- `env/dev/mysql.env`, `rabbitmq.env`, `observability.env`: infrastructure credentials, injected only into their owning containers.

Review `AUTH_ISSUER_URI`, `GATEWAY_URL`, `CORS_ALLOWED_ORIGINS` and the Firebase credential path in the copied files. Observability is optional: `docker compose --profile observability up -d`.

`scripts/check-env.sh` fails when a template and the `${VAR}` placeholders in the service configs drift apart; run it by hand. CI (`.github/workflows/ci.yml`) tests and builds the changed services. A push to `main` runs `deploy.yml`, which publishes the images and rolls them out to the VPS and the worker; `e2e.yml` is run by hand on `main`. Do not reuse development credentials there.

### Migrating an existing setup

Move the values from the old root `.env` by hand into the new files, using these names:

- `SERVICE_CLIENT_SECRET` became `CINX_<SERVICE>_SERVICE_CLIENT_SECRET` (gateway, user, commerce, learning, notification, reporting, recommendation). `SERVICE_CLIENT_ID` is no longer set.
- `NOTIFICATION_SERVICE_CLIENT_ID` and `NOTIFICATION_SERVICE_CLIENT_SECRET` are gone; notification uses `CINX_NOTIFICATION_SERVICE_CLIENT_SECRET`.
- `SPRING_PROFILES_ACTIVE` is no longer set in `env/dev/common.env`.
- `RABBITMQ_USER` became `RABBITMQ_USERNAME` (the Python modules still accept the old name).
- `env/compose.env` is unused: Compose builds local images instead of pulling tagged ones, and every variable it interpolates has a default, so `docker compose config --quiet` needs no `--env-file`.
- Stripe keys (`STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`) now belong in `env/dev/commerce.env` and `env/local.env`.

## Verification

```bash
mvn test
scripts/check-env.sh
docker compose config --quiet
```

The current development gate is unit tests, compilation and static/config
validation only. Do not run the Maven integration profile, Testcontainers or
live database/broker/provider suites unless the task explicitly enters the
project-stabilization phase. The deferred command remains
`mvn -Pintegration verify` for that later phase.

Run Python unit tests manually from the corresponding service directory when needed.

The current setup assumes fresh development databases. Flyway creates the active schemas directly; no legacy-data cutover or backfill is maintained.
