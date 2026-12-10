# Seed data

Fills the **local** docker stack with consistent Vietnamese demo data: users you can log in as, a catalog with real
videos and documents, orders, enrollments, progress, reviews, Q&A, notifications and analytics. One command removes it
again without touching anything else.

```bash
python3 scripts/seed/seed.py run            # remove earlier seed data, then generate and load everything
python3 scripts/seed/seed.py run --dry-run  # only write the SQL to scripts/seed/.cache/sql
python3 scripts/seed/seed.py reset          # remove seed rows, auth accounts and bucket files
```

Python 3 and one dependency, `argon2-cffi` (`pip install argon2-cffi`): the seed hashes every password the way auth's
`Argon2PasswordHasher` does (argon2id, 19 MiB, 2 passes, 1 lane). `--seed N` changes the data (default 42). The same seed gives the same people and courses,
with dates relative to the day you run it.

## Before you run it

- `mysql` is running (`docker compose up -d mysql`).
- Every service, auth included, has run its Flyway migrations at least once, because the seed fills tables and does not create them. The
  run stops with a list of differences if a table or a required column does not match what the seed writes.
- A MinIO container named `cinx-minio` is running (`--minio-container` changes the name) and has its root credentials in
  its environment. MinIO no longer publishes community images, so the seed does not add one to compose. Use the image
  you already have. `--skip-media` runs without MinIO, and the media URLs then point at files that do not exist.
- macOS `cupsfilter` writes the PDFs with Vietnamese diacritics. Without it the PDFs are plain text.

## What it creates

| Area | Content |
|---|---|
| People | 1 platform admin, 6 staff (one per staff role), 30 verified instructors, 5 instructor applicants, ~260 learners |
| Catalog | 8 categories and 40 courses. 32 are published (all sold; there is no free access model), 3 are waiting for review, 2 were rejected and 3 are drafts. Lessons are video, PDF article, quiz and assignment, and some videos have subtitles |
| Commerce | ~1,300 orders (paid, cancelled, pending) with MoMo/VNPay/Stripe payments, 6 vouchers, carts, wishlists, and the LEARNER_FREE subscription for every user |
| Learning | ~2,000 enrollments with progress, quiz attempts, graded and ungraded assignments, certificates, reviews and replies, Q&A with upvotes, streaks, XP, owl wardrobe, learning paths, study plans, notes |
| Projections | Notifications built from the same templates the notification service uses, the reporting projections, 180 days of product events, and the entitlement copies |
| Media | 8 CC0 videos and 20 CC0 images from Wikimedia Commons (licence checked on download), plus generated PDFs, SVG avatars and VTT subtitles. Everything is uploaded to the bucket `cinx-seed` under `seed/` and served from `http://localhost:9000/cinx-seed/...` |

Every user's password is `Cinx@seed2026`, or `$SEED_USER_PASSWORD` when that variable is set. Emails look like
`<name>@seed.example.com`, and the run prints one admin, one instructor and one learner to start with. Staff accounts are
not seeded with TOTP: the admin console makes them enrol one at the first sign-in.

## How it stays consistent

- **One id everywhere.** A user's `authdb.account.id`, `userdb.user.user_id` and every `user_id` column carry the same
  value. The account is written `ACTIVE` and verified, with its `account_role` rows and an argon2id password hash.
- **Same rules as the services.** Order totals, discount allocation and the 30% fee follow `OrderService`. Voucher
  limits follow `VoucherPolicy`. Grant and enrollment ids follow `EntitlementService`. Progress aggregates follow
  `CourseProgressCalculator`. `rating`, `rating_count`, `enrollment_count`, `used_count` and upvote counts are counted
  from the rows the seed writes. If one of those rules changes, change the seed with it.
- **No events.** Nothing is published to RabbitMQ. Each service's projection is written directly, so no listener
  reprocesses the data.
- **Marked rows.** Every generated id starts with `5eed`. `reset` (which `run` also runs first) deletes only rows whose
  marker column starts with it (see `infra.RESET`), auth accounts at `@seed.example.com` (their roles, sessions and codes go with them), and `cinx-seed/seed/` in the bucket.

## Not seeded

- **recommendationdb and the assistant's Postgres.** They are filled from events, so recommendations and the AI
  assistant start empty.
- **Paid subscription plans.** No code path creates a paid subscription yet.
- **Experiments and spaced review.**

After a run, restart learning, commerce and reporting (or flush their Redis keys) so no cached catalog hides the new rows.
