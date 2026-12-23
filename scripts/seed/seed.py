#!/usr/bin/env python3
"""One data set for local and production: sample accounts, the courses of content/, paid orders and their activity.

    python scripts/seed/seed.py run   [--env local|prod]   # files, then SQL
    python scripts/seed/seed.py files                      # build the PDFs, covers and videos and upload them
    python scripts/seed/seed.py sql                        # remove earlier seed data and insert it again
    python scripts/seed/seed.py reset
    python scripts/seed/seed.py after labs replay ...      # the parts SQL cannot do (after.py)

A reset removes rows whose id starts with `c1c1` or `5eed`, the sample accounts, and whatever belongs to their courses.
The admin account is never removed.
"""
from __future__ import annotations

import argparse
import csv
import datetime as dt
import os
import pathlib
import secrets
import sys

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import ids  # noqa: E402
import media  # noqa: E402
from sqlout import DATABASES, literal  # noqa: E402
from infra import Docker, real_users_sql, reset_sql  # noqa: E402
from world import World  # noqa: E402

SQL_DIR = media.CACHE / "sql"
DEFAULT_PASSWORD = "Cinx@seed2026"  # the E2E set's shared password
PREFIX = "c1c1"
LOCAL_ADMIN = "admin@cinx-sample.example"
LOCAL_BASE = "http://localhost:9000/cinx-seed"


def password_file(env: str) -> pathlib.Path:
    return media.CACHE / f"accounts.{env}.csv"


def passwords_for(env: str, users) -> dict[str, str]:
    """One password per account, kept between runs; SEED_USER_PASSWORD makes them all the same on a local stack."""
    path, known = password_file(env), {}
    if path.exists():
        with path.open(encoding="utf-8", newline="") as f:
            known = {row["email"]: row["password"] for row in csv.DictReader(f)}
    shared = os.environ.get("SEED_USER_PASSWORD") if env == "local" else None
    out = {u.email: shared or known.get(u.email) or secrets.token_urlsafe(12) + "Aa1!" for u in users}
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["email", "password", "role"])
        writer.writerows([u.email, out[u.email], u.kind] for u in users)
    return out


def generate(args) -> World:
    import catalog
    import commerce
    import courses
    import learning
    import people
    import projections

    ids.PREFIX = PREFIX
    admin = os.environ.get("SEED_ADMIN_EMAIL") or (LOCAL_ADMIN if args.env == "local" else None)
    if not admin:
        raise SystemExit("Set SEED_ADMIN_EMAIL: the account that becomes the production admin")
    plan = media.MediaPlan(args.public_base)
    w = World(seed=args.seed, now=dt.datetime.now(dt.timezone.utc).replace(tzinfo=None), media=plan, password="")
    w.small = True
    people.build(w, admin)
    w.passwords = passwords_for(args.env, w.users)
    people.rows(w)
    people.accounts(w)
    courses.build(w, skip_video=args.skip_media)
    people.learner_profiles(w)
    people.friends(w)
    catalog.sellable(w)
    commerce.build(w)
    act = learning.build(w)
    learning.instructor_activity(w, act)
    courses.featured(w)
    projections.notifications(w, act)
    projections.analytics(w, act)
    _transcript_events(w)
    return w


def _transcript_events(w: World):
    """Learning's outbox relay publishes these, so the assistant indexes the subtitles of the seeded videos."""
    videos = {t["video_lesson_id"] for t in w.store.rows("learningdb", "subtitle_track")}
    for course in w.live_courses:
        if not any(lesson.stable_id in videos for lesson in course.lessons):
            continue
        event_id = f"seed:transcripts:{course.id}:{w.now:%Y%m%d%H%M%S}"
        payload = {"eventId": event_id, "courseId": course.id, "reason": "PUBLISHED", "occurredAt": w.now.isoformat() + "Z"}
        w.store.add("learningdb", "outbox_message", id=ids.sid("outbox", event_id), version=0, event_id=event_id,
                    aggregate_type="Course", aggregate_id=course.id, event_type="CourseTranscriptsChanged", event_version=1,
                    exchange_name="cinx.domain.events", routing_key="learning.course.transcripts.changed",
                    payload_json=payload, status="PENDING", attempts=0, next_attempt_at=w.now, created_at=w.now)


def check_schema(d: Docker, w: World):
    """Stops before writing anything when a column was added, renamed or dropped since the seed was written."""
    live = d.columns(DATABASES)
    problems = []
    for db, tables in w.store.tables.items():
        for table, rows in tables.items():
            if not rows:
                continue
            cols = live.get((db, table))
            if cols is None:
                problems.append(f"{db}.{table}: table missing (have the services run their migrations?)")
                continue
            given = set(rows[0])
            if unknown := given - set(cols):
                problems.append(f"{db}.{table}: unknown columns {sorted(unknown)}")
            if missing := {c for c, required in cols.items() if required} - given:
                problems.append(f"{db}.{table}: required columns not filled {sorted(missing)}")
    if problems:
        raise SystemExit("Schema drift, update the seed first:\n  " + "\n  ".join(problems))


def write_sql(w: World, extra: dict[str, list[str]] | None = None):
    SQL_DIR.mkdir(parents=True, exist_ok=True)
    for db in DATABASES:
        script = w.store.render(db)
        if statements := (extra or {}).get(db):
            script = script.replace("COMMIT;\n", "\n".join(statements) + "\nCOMMIT;\n")
        (SQL_DIR / f"{db}.sql").write_text(script, encoding="utf-8")
    return SQL_DIR


def target(args) -> Docker:
    d = Docker(mysql=args.mysql_container, minio=args.minio_container, ssh=args.ssh)
    if args.env == "prod" and not args.yes:
        raise SystemExit("This changes production. Take a backup, then pass --yes.")
    if d.mysql not in d.running():
        raise SystemExit(f"Container {d.mysql} is not running")
    return d


def remove_seed(d: Docker, args, w: World | None = None):
    import courses

    if not args.force and int(d.sql("learningdb", real_users_sql()).split()[-1]):
        raise SystemExit("People outside the seed have enrollments or orders on seed courses; a reset would remove them. "
                         "Look first, then pass --force.")
    script = reset_sql(DATABASES)
    # categories and featured paths made through the API have plain ids; their names would collide or show twice
    names = ",".join(literal(name) for name in sorted({c["category"] for c in courses.specs()}))
    script += (f"DELETE FROM learningdb.category WHERE name IN ({names}) AND id NOT IN "
               "(SELECT category_id FROM learningdb.course WHERE category_id IS NOT NULL);\n")
    d.sql("learningdb", script)


def build_files(args, w: World):
    media.write_generated(w.media)
    if args.skip_media:
        return
    if args.s3:
        media.sync_s3(args.s3, args.s3_endpoint)
    elif args.env == "local" and args.minio_container in Docker(ssh=args.ssh).running():
        media.upload(args.minio_container, args.bucket)
    else:
        print(f"Files are in {media.CACHE / media.PREFIX}; upload them as '{media.PREFIX}/' in the bucket behind {args.public_base}")


def cmd_files(args):
    build_files(args, generate(args))


def cmd_sql(args):
    w = generate(args)
    media.write_generated(w.media)  # sizes in the database come from the files
    import people

    admin = w.by_kind("admin")[0]
    out = write_sql(w, people.admin_sql(w, w.passwords[admin.email]))
    if args.dry_run:
        print(f"Dry run: SQL written to {out}, nothing applied.")
        _summary(w)
        return
    d = target(args)
    check_schema(d, w)
    print("MySQL: removing earlier seed rows and inserting ...")
    remove_seed(d, args, w)
    for db in DATABASES:
        d.sql(db, (out / f"{db}.sql").read_text(encoding="utf-8"))
    import projections

    d.sql("reportingdb", projections.ROLLUP_SQL)
    _summary(w)
    print(f"\nAccounts and passwords: {password_file(args.env)} (not committed). The admin is {admin.email}; "
          "if it already existed, its password was not changed.")
    print("Restart learning, commerce and reporting (or flush their Redis keys) so no cached catalog hides the new rows.")


def cmd_run(args):
    if not args.dry_run:
        build_files(args, generate(args))
    cmd_sql(args)


def cmd_reset(args):
    import projections

    d = target(args)
    remove_seed(d, args)
    d.sql("reportingdb", projections.ROLLUP_SQL)
    print("MySQL: seed rows removed.")


def cmd_after(args):
    import after

    after.run(args, generate(args), password_file(args.env))


def _summary(w: World):
    counts = w.store.counts()
    print(f"\n{sum(counts.values()):,} rows across {len(counts)} tables; highlights:")
    for key in ("userdb.user", "learningdb.course", "learningdb.lesson", "commercedb.commerce_order",
                "learningdb.course_enrollment", "learningdb.review", "learningdb.course_questions",
                "notificationdb.user_notification", "reportingdb.product_event"):
        print(f"  {key:38} {counts.get(key, 0):>7,}")
    paid = [o for o in w.store.rows("commercedb", "commerce_order") if o["status"] == "PAID"]
    print(f"  paid orders {len(paid)}, {sum(o['total_amount'] for o in paid):,.0f} VND")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    shared = argparse.ArgumentParser(add_help=False)
    shared.add_argument("--env", choices=["local", "prod"], default="local")
    shared.add_argument("--seed", type=int, default=42, help="RNG seed; the same seed gives the same data")
    shared.add_argument("--ssh", help="user@host whose containers are the target")
    shared.add_argument("--mysql-container", default="mysql")
    shared.add_argument("--minio-container", default="cinx-minio")
    shared.add_argument("--bucket", default="cinx-seed", help="local MinIO bucket")
    shared.add_argument("--public-base", help="URL the browser reads the files from")
    shared.add_argument("--s3", help="s3://bucket to sync the files to with the aws CLI")
    shared.add_argument("--s3-endpoint", help="endpoint of an S3-compatible provider")
    shared.add_argument("--skip-media", action="store_true", help="upload nothing and do without the narrated videos")
    shared.add_argument("--dry-run", action="store_true", help="only write the SQL files to .cache/sql")
    shared.add_argument("--yes", action="store_true", help="really write to production")
    shared.add_argument("--force", action="store_true", help="remove seed courses even when real users are on them")
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("run", "files", "sql", "reset"):
        sub.add_parser(name, parents=[shared])
    steps = sub.add_parser("after", parents=[shared])
    steps.add_argument("steps", nargs="+", choices=["labs", "replay", "policies", "campus"])
    steps.add_argument("--base-url", default=os.environ.get("SEED_BASE_URL"), help="the gateway")
    args = parser.parse_args()
    if not args.public_base:
        if args.env == "prod" and args.command != "reset":
            parser.error("--public-base is required for prod")
        args.public_base = LOCAL_BASE
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    {"run": cmd_run, "files": cmd_files, "sql": cmd_sql, "reset": cmd_reset, "after": cmd_after}[args.command](args)


if __name__ == "__main__":
    main()
