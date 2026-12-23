# CINX Interaction Map

This document is the human-readable companion to
[`service-catalog.yaml`](./service-catalog.yaml). The YAML catalog is the
machine-readable inventory; runtime code and contracts remain authoritative
when the two disagree.

## Request topology

```mermaid
flowchart LR
    Client[Web / mobile client] --> Gateway[Gateway :9090]
    Gateway -->|Eureka lb://, /api/v1/auth and JWKS| Auth[Auth :8888]
    Gateway -->|Eureka lb://| User[User :8089]
    Gateway -->|Eureka lb://| Commerce[Commerce :8087]
    Gateway -->|Eureka lb://| Learning[Learning :8084]
    Gateway -->|Eureka lb://| Notification[Notification :8086]
    Gateway -->|Eureka lb://| Reporting[Reporting :8091]
    Gateway -->|configured URL| Recommendation[Recommendation :8090]
    Gateway -->|configured URL| Assistant[Assistant :8092]
    Gateway -->|configured URL, HTTP + WebSocket| Campus[Campus :2567]
    Gateway -.->|rate-limit counters, freshness keys| Redis[(Redis :6379)]
    Auth -.->|authorization-change keys| Redis
    Client -->|WebRTC, direct| LiveKit[LiveKit :7880]

    Auth -->|AuthMailCodeRequested| Notification
    Notification -->|sign-in codes by SMTP| Mailpit[Mailpit :1025]
    Learning -->|service token request| Auth
    Learning -->|OpenFeign /internal/users| User
    Learning -->|OpenFeign /internal/lesson-drafts| Assistant
    Notification -->|OpenFeign profile details| User
    Notification -->|OpenFeign active role recipients| Auth
    Notification -->|OpenFeign /internal| Learning
    Recommendation -->|/v1/embeddings| Embeddings[Embeddings server]
    Assistant -->|/v1/embeddings| Embeddings
    Assistant -->|token exchange| Learning
    Assistant -->|token exchange| Recommendation
    Assistant -->|token exchange| User
    Assistant -->|service token /internal| Commerce
    Assistant -->|service token /internal| Learning
    Assistant -->|service token /internal| Reporting
    Campus -->|service token /internal| Commerce
    Campus -->|service token /internal| Learning
    Campus -->|service token /internal| User
    Campus -.->|signs room tokens| LiveKit
    Runner -->|service token /internal| Learning
    Runner -.->|Docker socket| Sandbox[Sandbox containers]

    Auth -. register .-> Eureka[Eureka :8761]
    User -. register .-> Eureka
    Commerce -. register .-> Eureka
    Learning -. register .-> Eureka
    Notification -. register .-> Eureka
    Reporting -. register .-> Eureka
    Gateway -. discover .-> Eureka
```

Assistant, Campus and Recommendation do not register with Eureka; the gateway
reaches them through `assistant.base-url`, `campus.base-url` and
`recommendation.base-url`. Runner is neither registered nor routed: it has no
public API (only `GET /health`), consumes a queue and calls Learning's
`/internal/labs/**` with a `cinx-runner-service` token. Campus has two gateway routes: `/api/v1/campus/**`
(REST) and `/campus/**` (Colyseus matchmaking over HTTP and room sockets over
WebSocket upgrade, rewritten to `/<segment>`). The runner has one more gateway route, `/lab-sessions/**` (the terminal
and file socket of an ENVIRONMENT lab, forwarded unchanged to `runner.base-url`, `permitAll`: the ticket in its URL is
the auth). The room verifies the access token
itself when a seat is reserved. Browsers connect to LiveKit directly for
campus voice; the gateway is not on that path.

Every service that calls another asks auth for its token at `POST /oauth/token` (internal only: the gateway denies `/oauth/**`).
The gateway rejects `/internal/**`. Each Java service's `/internal/**` chain
(`SecurityConfig` › `internalSecurity`) accepts only a service token whose
audience is that service's `cinx-<service>-internal` client, and Assistant,
Campus and Runner send the same kind of token. Do not add an internal route to the gateway.

## Data ownership

| Owner | Database | Primary responsibility |
|---|---|---|
| Auth | `authdb` | Accounts, credentials, sessions, TOTP, roles and the role → permission matrix, service clients, account status, audit |
| User | `userdb` | Profiles, instructor onboarding, policy documents |
| Commerce | `commercedb` | Cart, wishlist, order, voucher, payment, catalog, subscriptions, entitlement authority |
| Learning | `learningdb` | Catalog, access policy/grants, entitlement projection, progress, assessment, community, certificates |
| Notification | `notificationdb` | Notifications, delivery state, device tokens, non-authoritative entitlement projection |
| Reporting | `reportingdb` | Event-fed account, order, enrollment and entitlement projections |
| Recommendation | `recommendationdb` | Recommendation projections, entitlement/quota projection, interactions, knowledge, policy RAG index |
| Assistant | `assistantdb` (Postgres) | Assistant sessions and turns, pending actions and their audit, capability switches and usage, DBOS workflow state |
| Campus | `campusdb` | Zones, clubs, scheduled events and reminders, community boards, reports, plan quota usage |
| Gateway | none | Redis holds only short-lived counters (course search, sign-in rate limit) and auth's authorization-change keys, nothing persisted |
| LiveKit | none | Voice media only; no state is persisted |
| Subtitle AI | none | No database; files live in object storage, and a job journal on disk lets a redelivered job resume |
| Runner | none | Stateless LAB grader; learning owns the attempts, the runner only turns a job into a result |

Services must not read another service's database. Use an existing internal API
for request-time data or an event-fed local projection for durable decoupling.

## Event topology

```mermaid
flowchart LR
    Auth --> AX[(auth.events.exchange)]
    User --> UX[(user.events.exchange)]
    Learning --> LX[(learning.events.exchange)]
    Learning --> DX[(cinx.domain.events)]
    Commerce --> DX
    Subtitle[Subtitle AI] --> SX[(ai.subtitle.events.exchange)]
    Campus --> DX
    Assistant --> DX
    Runner --> DX

    UX --> Auth
    AX --> Notification
    AX --> Reporting
    UX --> Notification
    UX --> Reporting
    UX --> Recommendation
    UX --> Assistant

    DX --> Commerce
    DX --> Learning
    DX --> Notification
    DX --> Reporting
    DX --> Recommendation
    DX --> Assistant

    LX --> Learning
    LX --> Notification
    LX --> Reporting
    LX --> Recommendation
    LX --> Subtitle
    LX --> Runner
    SX --> Learning
```

Auth, User, Commerce, and Learning persist domain changes and outbox records in
the same transaction, then relay them to RabbitMQ. Consumers that own inboxes
must record idempotency and mutate their projection in the same transaction.
Subtitle AI publishes directly with bounded retry because it has no database.
Campus and Assistant write an outbox row with the change and relay it with
publisher confirms. Campus publishes `campus.activity.completed` (consumed by
Learning) and `campus.event.*` and `campus.thread.replied` (consumed by
Notification); Assistant publishes `assistant.action.decided` (no consumer yet). Assistant
consumes the entitlement snapshot and the policy events.

Learning enqueues `learning.lab.run.requested` through its outbox; Runner consumes it
(`runner.lab-run.queue`), grades, and publishes `runner.lab.run.completed` on a confirm
channel before it acks. Learning consumes the result on `learning.lab-run.queue` with
inbox dedup on `eventId`. Both queues have a dead-letter queue (`*.lab-run.dlq`). A PROJECT lab's attempt carries the
same `LabRunRequested` on `learning.lab.project-run.requested` (`runner.lab-project.queue`, DLQ `runner.lab-project.dlq`),
so a long build never waits in front of a CODE run; the stacks are in `contracts/labs/cinx-lab-stacks.yaml`.

An ENVIRONMENT lab's machine is a session Learning owns. Learning enqueues `LabSessionRequested` (START when a slot under
`LAB_ENV_MAX_SESSIONS` is free, STOP when a session ends) on `learning.lab.session.requested`, and a submit or the
instructor's check as `LabRunRequested` on `learning.lab.session-run.requested`; both reach Runner on
`runner.lab-session.queue` (DLQ `runner.lab-session.dlq`), so a submit never overtakes its START. Runner answers with
`runner.lab.session.updated` (Learning's `learning.lab-session.queue`, inbox dedup, forward-only) and the usual
`runner.lab.run.completed`. The browser asks Learning for an HMAC ticket and opens the socket through the gateway
(`/lab-sessions/**`); the preview is served from the runner's own origin. The images and the egress allow-list are in
`contracts/labs/cinx-lab-environments.yaml`.

Commerce publishes the full `commerce.subscription.entitlements.changed`
snapshot through its transactional outbox. Learning and Recommendation use the
local projection for access/quota hot paths; Notification and Reporting retain
it only for communication/analytics and never as billing authority.

## Current verification gap

Recommendation and Subtitle AI have a CI workflow but are outside Docker
Compose. Campus and Runner run in Docker Compose (Runner under the `runner`
profile) but have no CI workflow. Their unit-test commands are in the service catalog; run them explicitly whenever an
event contract or worker behavior changes.

Treat these as defects, not alternative contracts. If a fix changes a routing
key or endpoint, update the producer/caller, every consumer/target, AsyncAPI (or
OpenAPI), tests, and `service-catalog.yaml` together.

## Change-impact checklist

Before changing a public endpoint, internal endpoint, event, or database model:

1. Find the owner in `service-catalog.yaml`.
2. Search the whole repository for the path, exchange, routing key, DTO, and
   event type.
3. Name all affected callers, producers, and consumers in the PR description.
4. Add a new Flyway migration; never edit an already-applied migration.
5. Run the module verification command and the affected consumer/caller tests.
6. Update this map only when the interaction topology changes.
