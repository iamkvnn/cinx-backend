# Auth review backlog

Findings from a read-through of `auth`, the gateway security config, `common/security`,
`common-security`, the `user` service security config, the two Python verifiers
(`recommendation/app/agent/auth.py`, `assistant/app/security/auth.py`), the auth
layer of `cinx-web` and `cinx-fe-admin`. Nothing here was run; each item cites the symbol
to look at. Items are removed when fixed.

## Recorded so they are not rediscovered

### Correctness

- **Audit rows do not say who acted.** `IdentityService.persistChange` writes
  `actorType="SYSTEM"`, `actorId="auth"` for every change, operator-initiated ones included.
  `UpdateRolesRequest.reason` is validated and dropped (`IdentityAccountMapper.toCommand`).
  `before_json` and `trace_id` are never written.
- **Same-second window.** `TokenFreshness.issuedAfterChange` floors `changedAt` to the second,
  so a token minted earlier in the second of a revocation stays valid until it expires. Documented
  in `docs/security/authentication-authorization.md` § 18 as accepted.
- **No hierarchy guard on suspend.** `IdentityService.ban` lets an operator suspend themselves or
  an account holding `PLATFORM_ADMIN` / `BREAK_GLASS_ADMIN`.
- **`findUserIdsByPermission`** throws `IllegalArgumentException` for a permission outside the
  allowlist; no handler for it was found in `common/exception`, so the caller likely gets a 500.
- **The notification WebSocket does not check freshness.** The gateway cannot see a token inside a
  STOMP frame, and `JwtChannelInterceptor` verifies the JWT only, so a banned user can connect with a
  token that is still unexpired, and an open socket stays open.
- **Streamed calls skip the 401 recovery.** The assistant stream in both frontends reads the token
  directly, so the first stream after a role change fails instead of renewing.

### Performance and resilience

- **A revocation can be lost silently.** Auth writes the Redis key after the commit
  (`RedisAuthorizationChangeSignal`), with no retry and no reconcile job. A Redis outage at that
  moment, a stop between the commit and the write, or a Redis restart within six minutes leaves the
  stale token usable until it expires (at most 15 minutes). A chosen trade-off; the fix is a
  periodic rewrite of recent `changed_at` rows.
- **Redis is unauthenticated** in Compose and publishes port 6379 to the host. Anyone who can write
  to it can delete a revocation key or lock a user out with a future `changedAt`. Needs a password
  or ACL (`authz:` prefix: auth writes, gateway reads) before any shared deployment.
- **No timeout on `CinxServiceTokenRequestInterceptor`'s HTTP client** (`common/security`).
- **`assistant` opens a new `httpx.AsyncClient` per service-token request** (`service_token.py`).

### Duplication

- **Client-credentials token caching exists in several places:** `CinxServiceTokenRequestInterceptor`,
  `assistant` `service_token.py`, and the Node services' token clients. Expiry margins differ.
- **The role list exists in several places:** `AuthorizationRole`, `CinxJwtAuthenticationConverter.DEFAULT_CINX_ROLES`,
  `V8__role_permissions.sql`, `OPERATOR_ROLES` (cinx-fe-admin), `Role` (cinx-web).
- **Service allowlists are literals** in `SecurityConfig.internalDecoder` (auth) and
  `SecurityConfig.internalJwtDecoder` (user); a new service edits both.

### Leftovers (reported, not removed)

- auth: the `user` table from `V1__baseline_schema.sql` (password and OTP columns) is still there;
  `application.yaml` still carries mail, Google, AWS, multipart and `gateway.url`; `Gender`;
  the `WebClient` bean in `GlobalConfig`. `SecurityConfig.internalDecoder` still allows eight service
  clients, though only `cinx-notification-service` has an endpoint left to call.
- `V9__service_clients.sql`: the `auth.internal.authorization-state.read` permission and the
  `cinx-gateway-service` client have no remaining use; the service clients of user, commerce, learning,
  reporting, recommendation and assistant still hold that permission.
- Config: `cinx.security.authorization-freshness.token-uri`, `client-id` and `client-secret` now only
  feed Feign service tokens (learning, notification) but keep the old name; user, commerce and
  reporting still declare them with no reader found. `recommendation` drops its service-client
  settings, so `CINX_RECOMMENDATION_SERVICE_CLIENT_SECRET` in `env/local.env.example` is unused.
  `assistant` `service_access_token` still defaults to the `cinx-auth-internal` audience.
- gateway: `RelayTokenFilter` re-sets the header it just read; `/api/v1/courses/mine` is listed twice
  in `SecurityConfig`; `/actuator/**` is `permitAll` at the public edge.
- user: `PasswordEncoder` bean; `InternalUserController` has endpoints the internal filter chain
  denies (`POST /internal/users`, `last-access`, the two `metrics`).
- common-security: the `CinxJwtAuthenticationConverter` Javadoc says the principal is `uid`; the code uses `sub`.
- cinx-fe-admin: `lib/axios.ts` falls back to a production URL when `VITE_API_URL` is missing and
  sets no timeout.
- Both frontends keep tokens in `localStorage` (a recorded decision in `cinx-web` `oidc.ts`).
