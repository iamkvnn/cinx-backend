# CINX authentication and authorization specification

Status: **implemented and run on a live stack (2026-11-24)**, except two-person
approval for granting `PLATFORM_ADMIN` and `BREAK_GLASS_ADMIN` (section 16).

Applies to: gateway, auth, common, common-security, all Java resource servers,
the Python and Node services, recommendation HTTP/SSE and notification WebSocket.

This document is normative. Where the code has not caught up, the section says
so; the code wins. How to run and rotate what auth needs:
[`guides/auth.md`](../guides/auth.md). Public API: `contracts/openapi/cinx-auth.yaml`.
Product rules: `docs/2-product/features/auth-onboarding.md` in the workspace.

## 1. Goals and non-goals

### Goals

- One authentication contract for browser, Java APIs, Python APIs and
  WebSocket.
- Additive multi-role assignments with stable fine-grained permissions.
- Permission checks at application boundaries plus ownership/resource-state
  checks in the owning service.
- Explicit service identity for every `/internal/**` operation.
- A clear separation between security permission, subscription feature access
  and quota.
- Auditable role/status changes, with auth as the single owner of accounts, roles and sessions.
- Consistent `401`, `403`, `404`, `409` and `429` behavior.

### Non-goals

- This design does not implement a generic policy-language engine.
- Runtime user-created custom roles are not supported in v1.
- Plan tiers are not security roles.
- The gateway is not the final authorization boundary.
- Network location, RabbitMQ access or an `X-User-Id` header is not proof of
  identity.

## 2. Terminology

| Term | Meaning |
|---|---|
| Authentication | Proves who the caller is and which client issued the request. |
| Role | Human-manageable bundle such as `INSTRUCTOR` or `COMMUNITY_MODERATOR`. |
| Permission | Stable application capability such as `learning.course.update.own`. |
| OAuth scope | Protocol/client consent scope such as `openid`; not a business permission. |
| Relationship | Link between subject and object, for example course owner or session owner. |
| Attribute | Subject, object or environment state used by a policy, for example course status. |
| Entitlement | Feature access granted by a commercial subscription. |
| Quota | Consumable limit attached to a feature entitlement. |
| User token | Access token representing a human user: it carries `sid`, the session id. |
| Service token | Client-credentials token representing a backend: `sub` equals `client_id` and there is no `sid`. |

`ROLE_*`, `PERM_*` and `SCOPE_*` are Spring runtime authority namespaces.
Their prefixes MUST NOT be stored in business tables:

```text
stored role:       INSTRUCTOR
JWT role:          INSTRUCTOR
runtime authority: ROLE_INSTRUCTOR

stored permission:       learning.course.update.own
JWT entitlement:         learning.course.update.own
runtime authority:       PERM_learning.course.update.own
```

## 3. Source of truth and single-writer rules

| State | Source of truth | Projection/consumer |
|---|---|---|
| Credentials (argon2id hash), email codes, TOTP, sessions and refresh tokens | Auth DB (`account`, `email_code`, `totp_credential`, `recovery_code`, `auth_session`, `refresh_token`) | None |
| Account status (`PENDING_VERIFICATION`, `ACTIVE`, `SUSPENDED`, `BANNED`) and ban fields | Auth DB (`account`) | Redis key read by the gateway's freshness check (section 18) |
| User-to-role assignment | Auth DB (`account_role`) | Token `roles`/`entitlements` claims; auth announces changes |
| Time of the last authorization change | Auth DB (`account.changed_at`) | Redis key, event ordering |
| CINX user id | Auth: a UUID generated at registration, the token's `sub` | Every service; there is no separate id |
| Role → permission matrix and role composites | Auth DB (`role_permission`, `role_composite`, seeded by `V8__role_permissions.sql`) | `entitlements` claim |
| Service clients, their audiences and permissions | Auth DB (`service_client*`, seeded by `V9__service_clients.sql`; secrets from environment variables) | Service tokens |
| Signing key | A PEM file outside the repository (`AUTH_SIGNING_KEY_PATH`) | JWKS at `/.well-known/jwks.json` |
| Resource ownership and state | Owning service DB | None |
| Plan/subscription/feature grants | Commerce DB | Local feature projections |
| Quota usage/reservations | Feature-consuming service DB | Reporting metrics only |

`LEARNER` is the role auth gives every new account at registration, so the
first token already has it. Production administrators change ordinary CINX role
assignments through auth (`PUT /api/v1/identity/accounts/{userId}/roles`), which
writes `account_role` and records the audit row and the event in one
transaction. `INSTRUCTOR` is added and removed by auth from the user-domain
`user.instructor.verified` / `user.instructor.terminated` events.
`BREAK_GLASS_ADMIN` needs MFA, alerting and post-use review, and has no expiry:
time-limited role grants do not exist, so the role is removed by an explicit
revoke. Editing `account_role` by hand bypasses the audit row and the
`changed_at` bump; nothing detects it, and it takes effect on the user's next token.

There is no `account_permission` table. Effective permissions are derived from
the role composites in `V8`. Direct per-user permission grants SHOULD NOT be
introduced until a real use case cannot be represented by a role.

## 4. Authorization decision model

CINX uses a hybrid model:

- RBAC manages role assignment.
- PBAC checks stable `PERM_*` capabilities.
- ReBAC checks ownership and relationships.
- ABAC checks resource and environment attributes.
- Commercial entitlement and quota are independent decision layers.

A role can be an input to commercial purchase eligibility without becoming a
commercial grant. For example, a creator plan requires a pre-existing verified
`INSTRUCTOR` role, but payment never creates that role. Conversely, losing a
plan never revokes `INSTRUCTOR`; only the user/auth partnership workflow can do
that. Every premium instructor operation still requires both its security
permission/relationship and any declared feature/quota.

The normative evaluation order is:

```text
1. Verify signature, issuer, audience, algorithm and exp/nbf.
2. Verify caller type: user, service or provider webhook.
3. Check required PERM_* capability.
4. Check ownership/relationship.
5. Check resource/business attributes.
6. Check active commercial feature entitlement when required.
7. Atomically reserve or consume quota when required.
8. Perform the use case and persist audit/outbox state.
```

Example:

```text
Can update course =
  PERM_learning.course.update.any
  OR (
    PERM_learning.course.update.own
    AND active course membership for principal.sub has role OWNER, MANAGER or EDITOR
    AND course.status in [DRAFT, REJECTED]
  )
```

Example with subscription:

```text
Can use advanced recommendation =
  PERM_recommendation.agent.use
  AND session.userId == principal.sub
  AND feature recommendation.agent.advanced is active
  AND assistant.credits quota can be reserved
```

## 5. Trust boundaries

```mermaid
flowchart LR
    Client[web / admin / mobile] -->|/api/v1/auth/**| Gateway
    Gateway -->|credentials, public| Auth
    Auth -->|user access token + refresh token| Client
    Client -->|Bearer token| Gateway
    Gateway -->|validated user token| Service[Owning resource service]
    Service --> Permission[Permission check]
    Permission --> Policy[Ownership and state policy]
    Policy --> Feature[Subscription feature check]
    Feature --> Quota[Atomic quota operation]
    Quota --> UseCase[Business use case]

    Caller[Caller service] -->|client_credentials, internal only| Auth
    Auth -->|target-audience service token| Caller
    Caller -->|Bearer service token| Internal[/internal endpoint/]

    Provider[Payment provider] -->|signed raw webhook| Commerce
```

Every resource service validates its token again. Gateway validation is
defense in depth and coarse route protection, not delegated authorization.

## 6. Client authentication

Web, admin and the app sign in with their own screens against
`/api/v1/auth/**`, through the gateway; no browser hop and no redirect. The
endpoints are in `contracts/openapi/cinx-auth.yaml`; the rules (password policy,
codes, lock, sessions) are in `docs/2-product/features/auth-onboarding.md`.

- A client sends `client_id` `web`, `mobile` or `admin` at sign-in. Auth issues a
  user token only for these (`Client`, `OAuthTokenService` › `USER_CLIENTS`).
- The access token lives 15 minutes (`auth.token.access-ttl`). The refresh token
  is opaque, single use and rotates on every refresh; presenting a used one
  revokes its whole session (`SessionService` › `refresh`). A session ends 30
  days after its last refresh (`AuthSession.IDLE_LIFETIME`).
- CINX APIs accept bearer access tokens, not an application session cookie.
  API CSRF protection may be disabled only for this stateless bearer-token
  chain; explicit CORS origins remain mandatory.
- Web keeps its tokens in `localStorage` (a product decision, see the spec's
  limits); the app keeps them in SecureStore. Refresh tokens are never sent to
  APIs other than `/api/v1/auth/refresh`, and never placed in URLs or logs.
- The gateway limits `/api/v1/auth/**` to 20 requests per 10 minutes per IP
  (`AuthRateLimitFilter`), and denies `/oauth/**`.
- Implicit and password grants do not exist: `/oauth/token` accepts only
  `client_credentials` and token exchange, for services.
- WebSocket authentication follows the STOMP CONNECT/reconnect contract below.

Reference: [OAuth 2.0 Security Best Current Practice, RFC 9700](https://www.rfc-editor.org/rfc/rfc9700.html).

## 7. Identity onboarding

The CINX user id is the account id auth generates, always:

```text
userId = account.id = token sub
```

There is no `uid` claim. The flow is:

1. User registers (email code) or signs in with Google. Auth creates the account
   with the `LEARNER` role; the first token already carries it and its
   permissions, so it works on every route.
2. `GET /api/v1/profiles/me` returns `404` until a profile exists; the clients
   then route to onboarding.
3. `POST /api/v1/profiles/me/onboarding` derives identity from the token and
   creates the user profile. The client keeps the same token; no re-sign-in.
4. Instructor application is a separate user-domain workflow. Only a verified
   application adds `INSTRUCTOR`; it does not replace `LEARNER`.

`INSTRUCTOR_APPLICANT` MUST NOT remain an authorization role.
Granting `INSTRUCTOR` only makes instructor-targeted plans eligible. It never
buys or upgrades one. Buying, renewing, canceling or adjusting a subscription
never calls an auth role-grant API and cannot create `INSTRUCTOR`.

## 8. Clients, roles and the permission matrix

### Clients

| Kind | Client ids | Token |
|---|---|---|
| User clients | `web`, `mobile`, `admin` | User token, `aud` = `cinx-api` (plus `cinx-assistant`), issued at sign-in |
| Service clients | `cinx-<service>-service` for each backend that calls another | Service token, `aud` = `cinx-<target>-internal`, from `POST /oauth/token` |
| Token-exchange client | `cinx-assistant` | A user token exchanged for the `cinx-api` audience, keeping the user's `sub` and `sid` |

The service clients, the audiences each may request and the permissions on each
token are the rows of `V9__service_clients.sql`
(`grep "INSERT INTO service_client_permission" auth/src/main/resources/db/migration/V9__service_clients.sql`).
Target-specific internal audiences are `cinx-<target>-internal`.

Only create a client/caller mapping when a real call exists. Never reuse one
shared client secret for all services: each client's secret is its own
environment variable (`guides/auth.md`). User clients have no access to an
internal audience.

### Roles and permissions

Human-facing application roles are additive composite roles:

| Role | Purpose |
|---|---|
| `LEARNER` | Default user persona |
| `INSTRUCTOR` | Manage own courses and learner submissions |
| `INSTRUCTOR_OPERATIONS` | Review instructor applications and partnerships |
| `CONTENT_REVIEWER` | Review and publish course content |
| `CATALOG_MANAGER` | Manage commercial plans and course subscription policy |
| `COMMUNITY_MODERATOR` | Moderate reports and community content |
| `POLICY_MANAGER` | Manage policy content |
| `PROMOTION_MANAGER` | Manage vouchers and promotions |
| `SUPPORT_AGENT` | Limited cross-user support reads/actions |
| `IDENTITY_ADMIN` | Account status and role administration |
| `FINANCE_OPERATOR` | Reconciliation/refund/finance operations |
| `REPORT_ANALYST` | Reporting reads |
| `NOTIFICATION_OPERATOR` | Send audited platform broadcasts |
| `AI_OPERATOR` | Restricted recommendation support/debug operations |
| `PLATFORM_ADMIN` | Exact composite defined in the authorization catalog |
| `BREAK_GLASS_ADMIN` | Emergency-only, MFA, removed by an explicit revoke |

Human roles are additive composites. User-facing permissions go on user tokens
through the roles; internal permissions go on service tokens through
`service_client_permission`, and a human role never includes one.

The matrix is data in auth's database, seeded by `V8__role_permissions.sql`:
`role_composite` says which role includes which, `role_permission` lists the
permissions of each role. Auth loads it at startup (`RoleCatalog`,
`JdbcRoleCatalogLoader`) to validate grants, calculate permission membership and
fill the `entitlements` claim. Do not keep a second role-to-permission map in
Java, and do not copy the matrix into docs: read the migration, and change it
with a new migration, never by editing an applied one. Two things to know about
it:

- `PLATFORM_ADMIN` includes the staff roles below, and `BREAK_GLASS_ADMIN`
  includes `PLATFORM_ADMIN` (`role_composite`).
- `BREAK_GLASS_ADMIN` adds `user.profile.update.any` and `learning.course.update.any`.

To list one role's permissions:
`grep "'<ROLE>'" auth/src/main/resources/db/migration/V8__role_permissions.sql`.

Role-assignment delegation is policy:

- `LEARNER` is given at registration; no command grants it.
- `INSTRUCTOR` is granted/revoked only from a verified user-domain
  partnership workflow.
- `IDENTITY_ADMIN` may grant ordinary staff bundles to another user with MFA,
  reason and audit, but cannot grant to self.
- `PLATFORM_ADMIN` requires two distinct approved actors, at least one current
  platform administrator, and last-admin protection.
- `BREAK_GLASS_ADMIN` requires two-person approval, incident reference,
  immediate alert and post-use review. The role has no automatic expiry.
- No human grant flow can grant a service/internal permission.

`auth.role.assign.any` authorizes entry into this policy; it does not mean the
caller may grant every role.

`LEARNER` and `INSTRUCTOR` remain additive; granting `INSTRUCTOR` does not
implicitly remove or replace `LEARNER`. `notification.test.send.any` has no
production human bundle because test endpoints are disabled in production.
Internal permissions have service-client grants in `V9` and can
never be included by a human role, `PLATFORM_ADMIN` or
`BREAK_GLASS_ADMIN`.

### MFA

- Email verification is required for normal accounts: only an `ACTIVE`
  account gets a token.
- A staff role MUST have TOTP: a staff account without one gets an
  `MFA_SETUP_REQUIRED` challenge at sign-in instead of a session
  (`AccountService` › `completeSignIn`).
- TOTP (RFC 6238) secrets are encrypted at rest with `AUTH_TOTP_KEY`; ten
  one-time recovery codes are issued at enrolment (`TotpService`, `RecoveryCodes`).
- `FINANCE_OPERATOR`, `IDENTITY_ADMIN`, `PLATFORM_ADMIN` and
  `BREAK_GLASS_ADMIN` SHOULD use phishing-resistant WebAuthn when operationally
  possible; auth has no WebAuthn yet.
- Break-glass access MUST have alerting and post-use review.

`mfaRequired: true` in the authorization matrix is a runtime step-up rule, not
documentation only:

```text
acr       = urn:cinx:loa:2
amr       contains an approved MFA method (otp)
auth_time is no older than 15 minutes
```

Auth emits `acr`, `amr` and `auth_time` in the access token: a session that
passed TOTP has level 2 and `amr` `["pwd","otp"]`. A shared authorization
component (`CinxMfaVerifier`) validates the configured ACR, allowed method and
freshness. If the token is valid but insufficient/stale, return
`403 MFA_STEP_UP_REQUIRED`; the client asks for a TOTP code and calls
`POST /api/v1/auth/step-up`, which returns a new token with a fresh
`auth_time`, then repeats the request. The 15-minute default is configuration
and must be identical across gateway documentation and resource services. A
staff role alone never proves recent MFA.

## 9. Permission catalog

Permission names use:

```text
<service>.<resource>.<action>[.<scope>]
```

The catalog is the set of permissions in `V8` (human roles) and `V9` (service
clients):

```bash
grep -ho "VALUES ('[A-Z_a-z-]*', '[a-z.-]*')" auth/src/main/resources/db/migration/V8__role_permissions.sql | sort -u
```

Internal permissions contain `.internal.` and are held only by service clients;
`auth.internal.authorization-state.read` has no endpoint that checks it.

The machine-readable operation mapping is in
[`authorization-matrix.yaml`](./authorization-matrix.yaml). Every new
operation MUST be added there before implementation is complete.

## 10. JWT contracts

Access tokens follow [RFC 9068](https://www.rfc-editor.org/rfc/rfc9068.html):
header `typ: at+jwt`, `alg: RS256`, `kid`. The issuer is `AccessTokenIssuer`; the
JWKS at `/.well-known/jwks.json` publishes the keys.

### User access token

```json
{
  "iss": "http://localhost:8888",
  "sub": "3f1c0c9e-6b0e-4a43-9d2e-2f7f5b0b8a11",
  "aud": ["cinx-api", "cinx-assistant"],
  "client_id": "web",
  "jti": "...",
  "sid": "session-id",
  "roles": ["LEARNER", "INSTRUCTOR"],
  "entitlements": [
    "learning.course.create",
    "learning.course.update.own"
  ],
  "email": "user@example.com",
  "name": "Display name",
  "acr": "urn:cinx:loa:2",
  "amr": ["pwd", "otp"],
  "auth_time": 1785479100,
  "iat": 1785479100,
  "exp": 1785480000
}
```

### Service token

```json
{
  "iss": "http://localhost:8888",
  "sub": "cinx-notification-service",
  "client_id": "cinx-notification-service",
  "aud": ["cinx-auth-internal"],
  "jti": "...",
  "entitlements": [
    "auth.internal.permission-members.read"
  ],
  "iat": 1785479700,
  "exp": 1785480000
}
```

### Claim rules

- `sub` is the CINX user id and `Authentication.name`. There is no `uid`
  claim. A user token has `sid`; a service token has `sub == client_id` and no
  `sid`. There is no `token_kind` claim.
- `client_id` is `web`, `mobile` or `admin` for user tokens, the service client
  id for service tokens.
- `roles` contains only CINX human/composite role names.
- `entitlements` contains effective application permission names without
  prefixes (the `PERM_*` authorities). The name is the RFC 9068 one; it is not
  the commercial entitlement of commerce.
- `iat` is compared with the user's last authorization change (section 18);
  no per-user version or deadline claim exists.
- `acr`, `amr` and `auth_time` support runtime step-up checks.
- A plan claim, if emitted for UI convenience, MUST NOT become an authority or
  the final entitlement decision.
- A service token lives 5 minutes (`auth.token.service-ttl`); a user token 15
  minutes (`auth.token.access-ttl`).

### Validation

All resource servers MUST validate (`CinxJwtDecoderFactory`, `CinxJwtValidators`):

- signature (RS256, the JWKS at `security.jwt.jwk-set-uri`) and the
  `typ: at+jwt` header;
- exact issuer (`security.jwt.issuer-uri`);
- required audience (`security.jwt.audience`);
- `exp` and `nbf`;
- user or service shape: `userToken()` needs `sid`; `serviceToken()` needs
  `client_id == sub` and no `sid`;
- for internal routes, the allowed caller client ids (`allowedClients`).

Public user chains accept user tokens with `aud=cinx-api`. Internal chains
accept only service tokens and their target internal audience. A service token
MUST NOT be accepted as a human user merely because it has a valid signature.

A user token needs only `sub` and `sid`; a new user's first token is valid on
every route.

## 11. `CinxJwtAuthenticationConverter`

`common-security` remains the single owner. Target mapping:

```text
roles[]        -> ROLE_*
entitlements[] -> PERM_*
scope          -> SCOPE_*
sub            -> principal
```

Implementation requirements:

1. Read direct roles only.
2. Only admit known CINX roles; do not create `ROLE_offline_access` or other
   infrastructure authorities.
3. Parse `entitlements` as a collection of nonblank strings matching the
   permission naming pattern.
4. Read no other claim for permissions: there is no `resource_access` or
   `permissions` fallback.
5. Deduplicate authorities.
6. Never map plan, subscription or feature keys to `GrantedAuthority`.
7. Keep the converter transport-neutral; service-specific policies do not
   belong in `common-security`.

Required tests:

- direct roles and `entitlements`;
- `sub` as the principal;
- malformed, blank and duplicate claims;
- scope never becomes a role/permission;
- infrastructure roles are excluded;
- plan/subscription claims are ignored;
- service token contains entitlements but no human role requirement.

## 12. Enforcement in Java and Python

### Gateway

- Deny `/internal/**`.
- Validate user tokens for protected public routes.
- Keep only truly public catalog/policy endpoints and the public part of
  `/api/v1/auth/**` (sign-in, registration, refresh, password reset) anonymous;
  `/oauth/**` is denied.
- Do not rely on gateway routing to authorize a domain operation.

### Java services

Use request-level catch-all authentication and method-level permission checks:

```java
@PreAuthorize("""
    hasAnyAuthority(
        'PERM_learning.course.update.own',
        'PERM_learning.course.update.any'
    )
    """)
public CourseResponse updateCourse(
        String currentUserId,
        String courseId,
        UpdateCourseRequest request
) {
    Course course = courseRepository.findByIdOrThrow(courseId);
    courseAuthorizationPolicy.ensureCanUpdate(currentUserId, course);
    // mutation
}
```

Keep nontrivial ownership/resource-state logic in a policy bean or application
service within the owning service transaction. Avoid long, repository-calling
SpEL expressions. Spring method security supports fine-grained
`hasAuthority` and programmatic policies:
[Spring Method Security](https://docs.spring.io/spring-security/reference/servlet/authorization/method-security.html).

`hasRole('ADMIN')` MUST NOT remain a universal bypass. Staff-any behavior uses
an explicit `.any` permission.

### Recommendation

- JWT is mandatory for protected routes and SSE handshake.
- Validate signature, issuer, audience, time and the user shape (`sid`).
- Principal is `sub`. The token freshness check of section 18 runs at the
  gateway, not here (`recommendation/app/agent/auth.py`).
- Session/proposal queries use `(session_id, user_id)`.
- `/users/me` is the normal user API; arbitrary user reads require
  `recommendation.user.read.any`.
- Subscription and quota checks use local projections, not unverified token
  claims.
- Authentication, session ownership, entitlement and quota reservation finish
  before creating the `StreamingResponse`/sending SSE headers. Denials are
  normal HTTP ProblemDetail responses; only failures after dispatch become SSE
  error events and follow quota settlement policy.

## 13. Internal HTTP security

Each service with internal routes needs a higher-priority filter chain:

```text
/internal/**
  require service JWT
  require target internal audience
  require the service shape (sub == client_id, no sid)
  require endpoint-specific PERM_*
  deny all unmatched operations
```

The ordinary public chain MUST reject service tokens for user-owned commands.
The internal chain MUST reject browser/user tokens.

Outbound Feign/RestClient calls use client credentials against auth's
`POST /oauth/token` (`CinxServiceTokenRequestInterceptor`) and cache/renew
tokens by client registration. `X-User-Id`, when needed for actor context, is
accepted only after caller service authentication and is never authorization
proof.

User-context calls have a different contract:

- Forward the verified user token only when the target operation is a public
  user operation and the token audience permits it.
- Do not silently replace a user call with an all-powerful service token.
- When both user and service identity are required, use token exchange
  (`POST /oauth/token`, the assistant's `cinx-assistant` client): auth returns a
  short-lived token for the same user and the target audience. Never trust a header.

Example capability lookup:

```text
GET /internal/identity/permissions/{permission}/user-ids

audience:   cinx-auth-internal
token:      service token
permission: auth.internal.permission-members.read
```

## 14. WebSocket authentication and authorization

Notification WebSocket MUST:

- use configured allowed origins, never `"*"`;
- require a bearer token in STOMP `CONNECT`;
- reject missing, invalid or expired tokens (the token freshness check of
  section 18 is the gateway's and does not see a token inside a STOMP frame);
- use `CinxJwtAuthenticationConverter` so principal equals `sub`;
- permit subscription only to `/user/queue/notifications`;
- deny direct subscription to broker `/queue/**` and `/topic/**`;
- deny arbitrary client `SEND` to broker destinations;
- end with a deny-all message authorization rule.

Do not place access tokens in query strings. If a supported browser client
cannot send secure STOMP CONNECT headers, add an authenticated endpoint that
exchanges a user access token for a short-lived, one-time,
notification-audience WebSocket ticket.

The client reconnects with a fresh credential when the access token expires.
HTTP authentication alone is insufficient because WebSocket messages require
destination-level authorization.

## 15. Provider webhook authentication

Payment/billing callbacks are not user operations:

- They remain anonymous at the user-JWT layer.
- Provider name is allowlisted.
- A provider-specific adapter receives raw bytes and headers.
- Signature, timestamp and replay window are verified before parsing.
- Normalized provider event ID is durably deduplicated.
- Provider object version/timestamp prevents stale out-of-order transitions.
- A browser success redirect never activates an order/subscription.
- Webhook mutation, inbox record and outbox event commit atomically.

Never protect a webhook with `ROLE_ADMIN` or treat knowledge of order ID and
amount as authentication.

## 16. Auth persistence and admin commands

Auth owns accounts, sessions and the admin commands over them.

```text
account                      id PK (the token's sub), email, email_normalized, display_name,
                             password_hash nullable, status, ban fields, failed-login count and
                             locked_until, changed_at, timestamps
account_role                 account_id, role_code
external_identity            provider (google), subject, account_id
auth_session                 one sign-in on one device; idle expiry, revoked_at
refresh_token                family per session, single use, hashed
email_code                   hashed 6-digit code, purpose, attempts, expiry
mfa_challenge                a pending second factor or enrolment
totp_credential, recovery_code
authorization_audit          actor, target, action, role_code, before/after json,
                             request/trace id, occurred_at
```

Accounts are created at registration or first Google sign-in, never lazily. The
authoritative column list is the migrations (`V5`–`V7`, `V10`).

A role/status command (`IdentityService`):

1. Locks the account row.
2. Changes `account_role` or the status. A change that blocks sign-in (suspend,
   ban) also revokes every session of the account.
3. In the same DB transaction sets `account.changed_at`, writes the
   `authorization_audit` row and enqueues the `auth.authorization.changed`
   outbox event.

After the commit, auth writes the change to Redis for the gateway (section 18).
A suspended or banned account cannot sign in or refresh. A role change reaches a
user's next token through the freshness check in section 18.

A ban's reason sets how long it may last (`BanReasonType.maxDurationDays`). A
reason with a maximum needs a duration of 1 to that many days; only a reason
without one (`POLICY_ABUSE`) may be indefinite, with the duration left empty.
`IdentityService.ban` answers `400` otherwise, and the admin `BanUserDialog`
mirrors the same ranges and starts at the reason's maximum. `BanExpiryJob`
lifts ended bans (`app.ban-expiry.delay-ms`): under the row lock it re-checks
that the ban is still in force and has ended, then reactivates the user like
`unban`, with the audit action `BAN_EXPIRED`.

`INSTRUCTOR` is added and removed from `user.instructor.verified` and
`user.instructor.terminated`. Auth does not consume `user.profile.onboarded`
and has no link endpoint. `PUT /api/v1/identity/accounts/{userId}/roles` takes
`{roles, reason}` with no expiry, and rejects `LEARNER`, `INSTRUCTOR`,
`PLATFORM_ADMIN` and `BREAK_GLASS_ADMIN`: those need a dedicated workflow. The
two-person approval described in section 8 for the last two is not built yet.

`GET /api/v1/identity/accounts/{userId}` returns
`{userId, email, status, roles, banExpiresAt, changedAt}`.

Unverified accounts older than 7 days are deleted (`UnverifiedAccountCleanupJob`).

## 17. Authorization event

Routing key:

```text
auth.authorization.changed
```

Header:

```text
eventType: AuthAuthorizationChanged
eventVersion: 3
aggregateType: IdentityAccount
aggregateId: <userId>
```

Payload:

```json
{
  "userId": "user-123",
  "status": "ACTIVE",
  "roles": ["LEARNER", "INSTRUCTOR"],
  "permissions": [
    "learning.course.create",
    "learning.course.update.own"
  ],
  "changedAt": "2026-07-31T10:00:00Z"
}
```

Auth announces only changes, so a consumer treats a user it never heard of as
`ACTIVE`. Consumers use durable inbox processing and apply only a snapshot
whose `changedAt` is newer than the stored one (commerce
`SubscriptionLifecycleListener`, reporting `ReportingEventListener`).
Notification recipient lookup uses capability-based membership, for example
`learning.course.review.any`; notification preference remains a separate
notification-owned filter. `/internal/identity/permissions/{permission}/user-ids`
resolves the permission to the roles that include it (`V8`), then to the
`ACTIVE` accounts holding each role directly.

Commerce is also an authorized consumer of the status/roles snapshot for plan
eligibility. It checks that projection before creating provider state and
again before activating an instructor-targeted plan. The projection is
read-only commercial input: commerce never publishes a role command or treats
payment as identity verification.

A matrix change (a new migration) alters effective permissions at the next
token. No campaign recalculates users; each user picks the change up on the
next refresh, and a permission removal is visible to the user at the next
refresh at the latest (token lifetime in section 6).

## 18. Token freshness

Token freshness covers account suspension/ban and role changes, including a
role being granted. Auth records the time of each change in
`account.changed_at`. After the transaction commits, it writes the change to
Redis (`RedisAuthorizationChangeSignal`):

```text
key:   authz:changed:{userId}
value: <STATUS> <changedAt in epoch milliseconds>     e.g. BANNED 1763114400700
TTL:   16 minutes (`AuthorizationChangeKey.TTL`), longer than the 15-minute access token
```

The format is defined once, in `common-security` `AuthorizationChangeKey`. The
write keeps the newer of two changes when two commits for one user reach Redis
out of order.

Only the gateway checks freshness (`AuthorizationFreshnessWebFilter`). It runs right
after authentication and takes the token from the reactive security context
(`ReactiveSecurityContextHolder`), because the exchange exposes no principal yet at
that point. For each request with a user token it reads the key of the token's `sub`:

```text
no key                       -> allow
key, status == ACTIVE AND iat >= floor_to_second(changedAt)  -> allow
key, otherwise               -> 401 TOKEN_AUTHORIZATION_STALE
```

`changedAt` is floored to the second because `iat` has whole seconds and the
web retries a 401 only once after a refresh (`TokenFreshness`). The client
refreshes on that 401 and obtains a token with the new roles. A suspended or
banned user cannot refresh, because auth revoked the sessions.

The resource services, the Python services and the notification WebSocket
verify the JWT only; they trust the gateway for freshness. A request that
reaches a service without passing the gateway can use a stale token until it
expires.

The check fails open. When Redis cannot answer within 50 ms, or holds a value
it cannot read, the gateway lets the request through and logs a warning at
most once a minute. A revocation is also lost when Redis is down at the moment
auth writes, when auth stops between the commit and the write, or when Redis
restarts within 16 minutes of a change. In each case the stale token stays
usable until it expires, at most 15 minutes; the change itself is stored, and
auth refuses the next refresh of a suspended or banned user.

A fresh token that no longer has the operation permission receives the normal
`403 PERMISSION_DENIED`.

## 19. HTTP failure semantics

All HTTP failures use `application/problem+json`.

| Situation | Status | Example code |
|---|---:|---|
| Missing, invalid or expired credential | 401 | `UNAUTHORIZED` |
| Token predates the last authorization change, or account is inactive | 401 | `TOKEN_AUTHORIZATION_STALE` |
| Authenticated but missing permission | 403 | `PERMISSION_DENIED` |
| Valid token but MFA level/freshness is insufficient | 403 | `MFA_STEP_UP_REQUIRED` |
| Missing commercial feature | 403 | `FEATURE_NOT_ENTITLED` |
| Wrong owner where existence may be concealed | 404 | `RESOURCE_NOT_FOUND` |
| Invalid state transition or idempotency fingerprint conflict | 409 | `STATE_CONFLICT` |
| Quota exhausted | 429 | `QUOTA_EXCEEDED` |
| Invalid request | 400 | `VALIDATION_FAILED` |

An OpenAPI annotation never replaces runtime enforcement.

## 20. Audit and observability

High-risk audit fields:

```text
occurredAt
action
decision
reasonCode
actorType
actorId
clientId
targetType
targetId
permission
relationshipResult
featureKey
subscriptionId
quotaOperationId
requestId
traceId
before/after summary
```

Do not store tokens, client secrets, raw webhook bodies or unnecessary PII.
Audit is mandatory for role/status changes, course review/publish/moderation,
plan publication, subscription override/refund, entitlement override, quota
adjustment, reconciliation and break-glass use.

Metrics use bounded labels and MUST NOT use `userId` as a label:

```text
security_authentication_failures_total{service,reason}
security_authorization_denials_total{service,permission,reason}
service_token_rejections_total{service,caller,reason}
websocket_authentication_failures_total{reason}
webhook_signature_failures_total{provider,reason}
```

Alert on repeated wrong-audience service tokens, repeated `invalid_client`
answers from `/oauth/token`, break-glass access and audit persistence failures.

## 21. Change checklist

When an operation, role or permission is added:

1. Add the operation to `authorization-matrix.yaml`.
2. Add the permission and its roles in a new auth migration (`role_permission`,
   and `service_client_permission` for an internal call); never edit `V8` or `V9`.
3. Check `entitlements` on a token of each affected role against the matrix.
4. Use permissions and policy checks in the service, not `hasRole('ADMIN')`.
5. Update OpenAPI, AsyncAPI, producer, consumer and tests together when a
   contract changes.

Migration files already applied MUST remain unchanged.

## 22. Required verification

These behaviors are verified with unit tests, test fixtures and fake adapters.
Live-stack and Testcontainers verification runs when the operator asks.

### Token and converter

- Valid user token yields expected `ROLE_*`, `PERM_*`, `SCOPE_*` and principal.
- Wrong issuer/audience/algorithm/`typ`, expired and not-yet-valid tokens fail.
- User token fails internal chain; service token fails user chain.
- Infrastructure roles and plan claims do not become authorities.

### Endpoint matrix

For every protected operation:

```text
no token                     -> 401
valid token, no permission   -> 403
own permission, wrong owner  -> 403 or concealed 404
own permission, owner        -> success
any permission               -> success
wrong resource state         -> documented denial
```

### Auth behavior

- Refresh rotates the token; a used refresh token revokes its session.
- Five wrong passwords lock the account with a growing wait; a correct one resets it.
- A staff account without TOTP gets `MFA_SETUP_REQUIRED`; step-up returns a level-2 token.
- Suspend and ban revoke every session; reactivate allows sign-in again.
- A token issued before `changed_at` (to the second) gets
  `401 TOKEN_AUTHORIZATION_STALE`; a renewed token passes (see the known gap in section 18).
- `/oauth/token`: a wrong secret is `invalid_client`; a client may not ask for an audience
  it was not seeded with; the gateway answers 401 for `/oauth/**`.

### Internal and WebSocket

- Human token cannot call `/internal/**`.
- Wrong caller, audience or service permission fails.
- Missing/invalid WebSocket CONNECT fails.
- Foreign origin and unauthorized SEND/SUBSCRIBE fail.
- Only the authenticated user's notification queue is visible.

## 23. Confirmed decisions

- clients are first-party screens that call `/api/v1/auth/**` and send bearer
  access tokens;
- privilege reduction uses the status/`changedAt` token freshness check at the
  gateway, fed by Redis, which lets requests through when Redis cannot answer;
- learner/instructor plan segmentation is purchase eligibility only and cannot
  grant an authorization role.
