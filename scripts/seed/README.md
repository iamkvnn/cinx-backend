# Seed data

One data set for local and production: sample accounts, 37 courses, 50 paid orders over 90 days and the activity
around them. It is written straight into the service databases; a short step through the API does the rest.

```bash
python scripts/seed/seed.py run                 # build and upload the files, then load the SQL
python scripts/seed/seed.py sql --dry-run       # only write the SQL to scripts/seed/.cache/sql
python scripts/seed/seed.py reset               # remove the seed data again
```

Python 3.10+ with `pip install argon2-cffi pyyaml fpdf2 pillow requests`, a TTF with Vietnamese support (Arial or
DejaVu; `SEED_FONT_DIR` points elsewhere) and `ffprobe`. Every service must have run its Flyway migrations once: the
seed fills tables and stops with a list of differences when the schema does not match.

## What it creates

| Area | Content |
|---|---|
| People | 3 instructors and 10 learners (`content/people.yaml`), 3 of them with a pending instructor application and 1 rejected; 1 admin, no staff |
| Catalog | 37 courses of `content/*.yaml`: 32 published, 3 waiting for approval, 2 rejected; articles, quizzes, assignments, labs, 2 narrated videos |
| Commerce | 50 paid orders (MoMo, VNPay, Stripe references) plus a few cancelled and pending, vouchers, carts, wishlists, the free plan |
| Learning | enrollments, progress, quiz attempts and the missed questions due for review, submissions and grades, certificates, reviews, Q&A, streaks, paths, study plans, notes, friends, the instructor's learner list |
| Home page | featured courses, reviews and learning paths, the daily quiz pool |
| Projections | notifications, reporting rows, analytics events, entitlement copies |

## Accounts

Each account gets a random password, kept between runs in `.cache/accounts.<env>.csv`. Locally,
`SEED_USER_PASSWORD` gives every sample account the same one. The admin is `SEED_ADMIN_EMAIL` (required for prod,
`admin@cinx-sample.example` locally). An account that already has that email only gets the admin role and keeps its
password. A reset never removes the admin.

## Files

`files` builds the PDFs, covers, attachments, videos and subtitles in `.cache/seed/`, and `sql` reads their sizes from
there. The two narrated videos come from `make_media.py` (needs `ffmpeg` and the VieNeu server: `SEED_TTS_HOST`,
`SEED_SSH_KEY`); put them in `.cache/media/`, or pass `--skip-media`.

Locally the files go to the `cinx-minio` container, bucket `cinx-seed` (`MINIO` must be running). For another bucket,
`--s3 s3://<bucket> --s3-endpoint <url>` syncs them with the aws CLI and its configured credentials.

## Production

Take a database backup first. Run from a machine that can `ssh` to the server:

```bash
SEED_ADMIN_EMAIL=you@example.com python scripts/seed/seed.py run --env prod --ssh user@host --yes \
  --public-base https://cdn.example.com --s3 s3://bucket --s3-endpoint https://region.example.com
```

The run first removes what an earlier seed left, including courses the sample instructors made through the API and
everything on them. It stops when people outside the seed have enrollments or orders there; `--force` removes those
too. The orders are sample data and count in the revenue reports like real ones.

Then restart learning, commerce and reporting, or flush their Redis keys.

## After the SQL

```bash
python scripts/seed/seed.py after labs replay policies campus --base-url http://localhost:8080
```

| Step | What | Needs |
|---|---|---|
| `labs` | authors and publishes the lab exercises, which the runner has to check | the lab runner |
| `replay` | refills the recommendation index from the published courses | admin with TOTP |
| `policies` | publishes `content/policies.yaml`, so the assistant learns it | admin with TOTP |
| `campus` | gives the instructors a hosting plan, then creates zones, events, clubs and a thread | campus running |

On production add `--env prod --ssh user@host`. Enrol the admin's TOTP in the admin console first. The assistant
indexes the video subtitles by itself: the seed queues the event in learning's outbox. A reset does not remove old
courses from the recommendation or assistant indexes.

## How it stays consistent

- **One id everywhere.** A user's account id, `user_id` and every `user_id` column carry the same value.
- **Same rules as the services.** Order totals and the 30% fee follow `OrderService`, voucher limits
  `VoucherPolicy`, progress `CourseProgressCalculator`. Change the seed with the rule.
- **Marked rows.** Generated ids start with `c1c1`. A reset also removes the `5eed` ids of the earlier local seed.
- **E2E.** `scripts/e2e` builds its own small set from these modules; `content_vi.py` courses and `quiz_bank_vi.py`
  feed only that set.

## Paid plans

`plans.yaml` holds the paid plan catalog. `plans_stripe.py` prints a script that creates the Stripe test-mode products
and prices, and `plans_sql.py` turns the catalog and those ids into idempotent SQL for `commercedb` (`--fake-refs` for
a local stack, `--undo` to remove it). `seed.py` does not run them.
