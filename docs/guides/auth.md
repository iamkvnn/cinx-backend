# The auth service: keys, secrets and local sign-in

**Last verified:** 2026-11-24 against `auth/src/main/resources/application.yaml`, `scripts/auth-keys.sh` and `docker-compose.yml`

`auth` (port 8888) is the identity provider and the only token issuer, for user tokens and service tokens
alike. The design is [`security/authentication-authorization.md`](../security/authentication-authorization.md);
the public API is `contracts/openapi/cinx-auth.yaml`; the product rules are
`~/Src/docs/2-product/features/auth-onboarding.md`. This guide is what an operator or a developer
has to set up and change.

## Keys

Access tokens are signed RS256. The private key is a PKCS#8 PEM file, outside the repository's tracked files.

- `scripts/auth-keys.sh` creates `env/dev/keys/auth-signing.pem` (3072-bit) when it is missing and adds
  `AUTH_SIGNING_KEY_PATH` to `env/local.env` (host runs) and `env/dev/auth.env` (compose mounts the file at
  `/run/secrets/auth-signing.pem`). It never overwrites a value and prints names, never values. Run it once on a
  fresh clone, before the first start.
- Outside the `local` and `test` profiles an empty `AUTH_SIGNING_KEY_PATH` stops auth at startup. Under them auth
  falls back to a throwaway in-memory key, so tokens stop verifying on every restart (`FileSigningKeys` › `load`).
- `AUTH_SIGNING_KEY_ID` is the `kid`; blank derives the RFC 7638 thumbprint.
- The JWKS at `/.well-known/jwks.json` publishes the current key and, during a rotation, the previous public key.

**Rotating the key**

1. Keep the old public key: `openssl pkey -in <old>.pem -pubout -out <old>.pub.pem`.
2. Create the new private key and point `AUTH_SIGNING_KEY_PATH` at it.
3. Set `AUTH_PREVIOUS_PUBLIC_KEY_PATH` to the old public key. Set `AUTH_PREVIOUS_KEY_ID` to the old `kid`, or leave
   it blank when the old key had no explicit id (both derive the same thumbprint).
4. Restart auth. Tokens signed by the old key still verify until they expire (an access token lives 15 minutes;
   `auth.token.access-ttl`). Refresh tokens are opaque and do not depend on the key.
5. After that, remove the two `AUTH_PREVIOUS_*` variables.

## `AUTH_TOTP_KEY`

Base64 of 32 random bytes. It encrypts every TOTP secret at rest (AES-GCM, `AesGcmSecretVault`). `scripts/auth-keys.sh`
creates it and writes the same value to both env files, so a host run and a compose run read each other's rows.
It must stay stable: changing it makes every stored secret undecryptable, and each user has to enrol again.

## Service clients and their secrets

A service gets a token by authenticating as a client. The clients, the audiences each may ask for, and the
permissions put on each token are rows seeded by `V9__service_clients.sql` (`service_client`,
`service_client_permission`, `service_client_exchange_audience`). A client is named like its Java or Python service
(`cinx-learning-service`), plus `cinx-assistant`, which may only exchange a user token for the `cinx-api` audience.

- No secret is stored in the migration. At startup auth hashes each client's secret from an environment variable
  (`auth.service-clients.secrets` in `application.yaml` › `ServiceClientSecrets` › `sync`) and keeps only the hash.
  A client with no secret configured is disabled.
- The variable is the one the service already uses for its own client secret, for example
  `CINX_LEARNING_SERVICE_CLIENT_SECRET`. `auth.env`, `env/local.env` and the service's own env file must hold the same value.
  `scripts/auth-keys.sh` generates a missing value once and writes it to all of them.
- Adding a client or a permission is a new Flyway migration; the secret variable is a new line in
  `application.yaml`. Never edit `V9`.

## `POST /oauth/token` (internal only)

Services call it to get a token (`CinxServiceTokenRequestInterceptor` in `common/security`; `AUTH_TOKEN_URI`, local
`http://localhost:8888/oauth/token`, in Docker `http://auth:8888/oauth/token`).

- The gateway denies `/oauth/**`, so it is reachable only inside the network. Auth leaves the path open to the
  network and authenticates the client by its secret (form fields or HTTP Basic).
- `grant_type=client_credentials` with `audience=cinx-<service>-internal` returns a 5-minute service token
  (`sub == client_id`, no `sid`, `entitlements` from `service_client_permission`).
- `grant_type=urn:ietf:params:oauth:grant-type:token-exchange` with a user's `subject_token` and `audience=cinx-api`
  returns a token for the same user, for the assistant. It is refused when the user's session has ended or the
  account is not `ACTIVE`.
- Errors are bare RFC 6749 JSON (`invalid_client`, `invalid_target`, `invalid_grant`, ...).

## The role → permission matrix

`V8__role_permissions.sql` holds `role_composite` (which role includes which) and `role_permission` (the permissions
of each role). Auth loads it at startup (`JdbcRoleCatalogLoader`) and puts the effective permissions of a user's
roles in the `entitlements` claim. The matrix is data now: change it with a new migration, never by editing `V8`.
A permission missing from the matrix is a silent 403, so after a change decode a token of each affected role and
compare it with `security/authorization-matrix.yaml`.

## Google sign-in

`AUTH_GOOGLE_CLIENT_IDS` is a comma-separated list of the OAuth client ids (web, iOS, Android) whose ID tokens auth
accepts (`GoogleIdTokenVerifier` checks the signature against Google's JWKS, `aud` and `email_verified`). Empty turns
Google sign-in off. The ids come from the Google Cloud console; the Android client also needs the app's SHA-1.
The web reads its id from `VITE_GOOGLE_CLIENT_ID`, the app from `EXPO_PUBLIC_GOOGLE_WEB_CLIENT_ID` and
`EXPO_PUBLIC_GOOGLE_IOS_CLIENT_ID`.

## Local mail

Auth never sends mail itself: it publishes `AuthMailCodeRequested` and notification's email channel delivers the
6-digit code.

- **In compose,** `mailpit` catches every mail the stack sends; nothing leaves the machine. SMTP on `localhost:1025`,
  web UI on `http://localhost:8025`. Notification's compose service points `SPRING_MAIL_HOST` at it.
- **On the host,** notification's `local` profile already sends to `localhost:1025` without authentication
  (`notification/src/main/resources/application-local.yaml` › `spring.mail`). Start Mailpit
  (`docker compose up -d mailpit`) or any SMTP catcher on port 1025.
- Without a catcher on 1025 a registration stays `PENDING_VERIFICATION`: no code arrives.

## Seed accounts

`scripts/seed/seed.py` writes accounts straight into auth's database with the same ids as `userdb`, an argon2id hash
and `ACTIVE` status (`scripts/seed/README.md`). Every service, auth included, must have run its migrations first.
