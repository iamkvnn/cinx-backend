# Prod seed

A small, clean data set for the production site: 8 paid courses with real lessons, 3 sample instructors and 5 sample
learners. Everything goes through the services' own APIs except the accounts, so events and projections run as they
do for real users. The old demo seed in `../seed` is for local use only and is not touched.

| Part | What | How it gets in |
|---|---|---|
| Accounts | 3 instructors, 5 learners, each with a random password | `accounts_sql.py` writes SQL; you run it on the server (registering through the API needs the mailed code) |
| Categories, courses | 8 courses in 4 categories, PDF articles, quizzes, assignments with sample files, a cover each | `seed_prod.py`, API |
| Approval | each course is submitted by its instructor, approved by your admin | `seed_prod.py`, API |
| Enrollments | sample learners hold a few courses through voucher `CINX-HOC-THU` (100%, 30 days) | `seed_prod.py`, API; orders show 0 đ |

Video lessons use two narrated sample videos built by `make_media.py` (slides drawn with Pillow, Vietnamese speech from
the VieNeu server on the worker over ssh, joined with ffmpeg; set `SEED_TTS_HOST` and `SEED_SSH_KEY`). They land in
`.cache/media/` and the loader uploads them. Creating a video lesson makes the learning service request AI subtitles, so
on production the subtitle-ai worker transcribes each one. A lab lesson (`type: lab`, a shipped template) is added only
with `--with-lab`, because its check needs the lab runner that the learning service reaches on production.

On a throwaway local stack, `SEED_TOTP_SECRET` makes the loader compute the admin's code, and `SEED_UPLOAD_CONNECT_TO`
(for example `localhost:9000`) reaches an object store whose signed host exists only inside docker.

## Run

Python 3.10+ with `pip install argon2-cffi pyyaml fpdf2 pillow requests`. A TTF with Vietnamese support is needed
(Arial on Windows and macOS, DejaVu on Linux; `SEED_FONT_DIR` points elsewhere).

```bash
python scripts/seed-prod/seed_prod.py --dry-run            # checks content, renders every PDF and cover, calls nothing
python scripts/seed-prod/accounts_sql.py                   # SQL in .cache/, passwords in .cache/accounts.local.csv
```

1. Run the `.cache/accounts.<db>.sql` files in their databases on the server (`authdb` first). They use `INSERT IGNORE`,
   so a second run changes nothing.
2. Load the courses, with an admin who has TOTP set up:

```bash
SEED_ADMIN_EMAIL=... python scripts/seed-prod/seed_prod.py --base-url https://api.example.com
```

It asks for the admin password and the current TOTP code (twice: before and after the instructors' work). `--only html-css`
loads one course; `--no-enrol` skips the learners. A course whose title already exists is left alone.

## Verified locally (2026-12-17)

Run against a local stack (auth, user, learning, commerce, gateway): 8 courses built, submitted and approved; 68 lessons
(40 article PDFs, 20 quizzes, 8 assignments with 22 attachments); 13 voucher orders paid and 13 enrollments. Things the
API taught us, already handled in the loader:

- Creating a category answers without its id; the loader reads the list again.
- The upload URL is signed with `x-amz-acl: public-read`, so the PUT must send that header.
- `assignment_lesson.description` holds 255 characters; the full brief is an attached PDF.
- Creating an assignment with attachments returns 500 (the attachments are saved before the assignment row exists), so
  the loader creates it empty and adds the files with PUT. That is a backend bug worth fixing.
- A PERCENT voucher needs `maxDiscountAmount`.
- Commerce learns of an approved course through an event, so the first cart call may say "unavailable"; the loader retries.
- The gateway rate-limits sign-ins (429 after a handful), so tokens are reused for 10 minutes.

Not verified: the account SQL for `notificationdb` and `reportingdb` (those services were not running, so the tables did
not exist), cover images displaying, and any run against prod.

## Files

`content/*.yaml` one course each, `content/people.yaml` the accounts, `assets.py` PDFs, covers and the assignments'
sample data, `CLEANUP.md` how to remove the old demo seed from prod.

## Plans

`plans.yaml` holds the paid plan catalog; no API writes a plan price, so it goes in by SQL. `plans_stripe.py` prints a script that
creates the Stripe test-mode products and prices (run it where the commerce env file is; it prints only ids), and `plans_sql.py`
turns the catalog plus those ids into idempotent SQL for `commercedb` (`--fake-refs` for a local stack, `--undo` to remove it).
Billing stays off until the commerce env flags are set; see `claude-dev/2026-12-09-product-commitment/followups.md`.

`SEED_NO_ADMIN=1` lets the loader build and submit courses as the instructors only; an admin then approves them in the admin
console (the approval needs a fresh TOTP step-up) and the loader is run again to enrol the sample learners.
