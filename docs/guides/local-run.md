# Running cinx locally: what goes wrong

**Last verified:** 2026-11-24 against the working tree (`application-local.yaml` of each service)

The commands are in `CLAUDE.md` § Commands. This guide is the part they do not say: what
breaks a first bring-up, and how to know the stack is really up.

## Before the first start: one preflight, one list

Check everything first and fix the gaps together; starting services one at a time and fixing
each failure as it appears took over an hour once.

- **JDK 21** is the target (images and CI). Lombok 1.18.36 does not compile on a very new JDK (27 fails with
  `ExceptionInInitializerError: com.sun.tools.javac.code.TypeTag :: UNKNOWN`; 23 compiles). On such a failure
  point `JAVA_HOME` at a JDK 21.
- **Env names.** `scripts/check-env.sh` compares the `${VAR}` placeholders with the
  `*.env.example` templates. The `local` profile reads `../env/local.env`.
- **Ports.** gateway 9090, eureka 8761, auth 8888, user 8089, commerce 8087, learning 8084,
  notification 8086, reporting 8091, recommendation 8090, assistant 8092, campus 2567, runner 8094 (profile `runner`), LiveKit 7880
  (7881 TCP and 7882/udp for media), Mailpit SMTP 1025 and web UI 8025, `subtitle-ai` 8093, the gateway's actuator on 9190.
- **Auth keys.** Run `scripts/auth-keys.sh` once: it creates the token signing key, `AUTH_TOTP_KEY` and the
  service-client secrets, and writes them to the ignored env files. Without a signing key auth refuses to
  start outside the `local` profile, and under `local` it signs with a throwaway key. A service-client secret
  must be the same in `auth.env`, `env/local.env` and the service's own env file; a mismatch is a 401
  `invalid_client` when that service asks for a token ([`auth.md`](auth.md)).

## Running on the host

- Infrastructure runs in Docker, services on the host with the `local` profile, which points
  auth, Eureka and internal URLs at `localhost`. A value copied from `env/dev/*.env`
  carries Docker hostnames and breaks a host run.
- Business time is UTC. Each service's `*Application.main` sets the default zone to UTC; a new
  service must do the same, or rows and the outbox schedule shift by the host's offset.
- A secret with special characters can differ between a shell-sourced env file and the
  container. When a service cannot reach MySQL, compare against what the container was given.
- **Seeded media.** The `local` profile points learning's S3 at DigitalOcean Spaces
  (`learning/src/main/resources/application-local.yaml` › `aws.s3`), but `scripts/seed` puts its
  media in the local MinIO (`cinx-minio`, bucket `cinx-seed`). Videos still play from their public
  URLs, yet anything learning reads itself, such as subtitle content in the editor, fails with
  `NoSuchBucketException`. With seed data, start learning with `AWS_S3_ENDPOINT=http://localhost:9000`,
  `AWS_S3_BUCKET=cinx-seed`, `AWS_S3_CDN_URL=http://localhost:9000/cinx-seed`, and `AWS_ACCESS_KEY` /
  `AWS_SECRET_KEY` set to the MinIO container's `MINIO_ROOT_USER` / `MINIO_ROOT_PASSWORD`. Uploads
  made while testing then stay on the machine too.

- **Commerce.** `commerce/target/commerce-1.0.jar` is not an executable jar ("no main manifest attribute"); run
  it with `mvn spring-boot:run -Dspring-boot.run.profiles=local` from `commerce/`.
- **A paid plan for testing.** The seed puts every account on `LEARNER_FREE`. `LocalFakeBillingProvider`
  (`CINX_SUBSCRIPTION_PROVIDER=FAKE`, local and test only) never activates a subscription: it accepts no webhook.
  To try Plus or Max features, point the account's row in `commercedb.commerce_subscription` at the plan's
  published version (`subscription_plan_version`), note the old `plan_version_id` and put it back afterwards. This
  skips the billing flow: no entitlement event is published, so learning's projection does not change.
- **Assistant.** `docker compose --profile assistant up -d assistant` starts it with its Postgres (host port 5433)
  and runs `alembic upgrade head` first; it listens on 8092. It needs an OpenAI-compatible model endpoint
  (`LLM_BASE_URL`); the `gpu` profile adds a vLLM container for machines with an NVIDIA GPU.
- **Campus.** `npm run dev` in `campus/` reads `../env/local.env` and applies its Drizzle migrations on start.
  `CAMPUS_SEASON_OVERRIDE=<season code>` (outside production) makes a season current, to see its decor and unlock
  its accessories.
- **Campus voice.** `docker compose up -d livekit` (config `livekit/livekit.yaml`, key pair in `env/dev/livekit.env`,
  repeated as `LIVEKIT_API_KEY`/`LIVEKIT_API_SECRET` for campus). The browser dials `LIVEKIT_URL` directly, not through
  the gateway; the container advertises `127.0.0.1` (`--node-ip`), so voice works only from this machine. An empty
  `LIVEKIT_URL` turns voice off.

## When is it up

Not when the processes start: sign in once (`POST /api/v1/auth/login` through the gateway, or a seed account
on the web) and read one authenticated endpoint through the gateway. Only that proves the issuer, the audience
and the routes agree. A registration also needs a mail catcher on port 1025 (`docker compose up -d mailpit`)
to receive its code.
