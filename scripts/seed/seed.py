#!/usr/bin/env python3
"""Fills the local docker stack with consistent Vietnamese demo data, or removes it again.

    python3 scripts/seed/seed.py run   [--seed 42] [--dry-run] [--skip-media]
    python3 scripts/seed/seed.py reset
    python3 scripts/seed/seed.py media

Only rows whose id starts with `5eed`, auth accounts at @seed.example.com and the bucket prefix `seed/` are touched.
"""
import argparse
import datetime as dt
import os
import pathlib
import sys
import time

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import catalog  # noqa: E402
import commerce  # noqa: E402
import learning  # noqa: E402
import media  # noqa: E402
import people  # noqa: E402
import projections  # noqa: E402
from infra import Docker, reset_sql  # noqa: E402
from sqlout import DATABASES  # noqa: E402
from world import World  # noqa: E402

SQL_DIR = media.CACHE / "sql"
DEFAULT_PASSWORD = "Cinx@seed2026"


def generate(args) -> World:
    plan = media.MediaPlan(args.public_base)
    w = World(seed=args.seed, now=dt.datetime.now(dt.timezone.utc).replace(tzinfo=None), media=plan,
              password=os.environ.get("SEED_USER_PASSWORD", DEFAULT_PASSWORD))
    people.build(w)
    people.rows(w)
    people.accounts(w)
    catalog.build(w)
    people.learner_profiles(w)
    catalog.sellable(w)
    commerce.build(w)
    act = learning.build(w)
    learning.instructor_activity(w, act)
    catalog.featured(w)
    projections.notifications(w, act)
    projections.analytics(w, act)
    return w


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


def write_sql(w: World):
    SQL_DIR.mkdir(parents=True, exist_ok=True)
    for db in DATABASES:
        (SQL_DIR / f"{db}.sql").write_text(w.store.render(db), encoding="utf-8")
    return SQL_DIR


def preflight(d: Docker, need_minio: bool):
    running = d.running()
    missing = [n for n in (d.mysql,) + ((d.minio,) if need_minio else ()) if n not in running]
    if missing:
        hint = "  docker compose up -d mysql" + (f"\n  docker start {d.minio}" if d.minio in missing else "")
        raise SystemExit(f"Containers not running: {', '.join(missing)}. Start them first:\n{hint}")


def cmd_run(args):
    started = time.time()
    d = Docker(minio=args.minio_container)
    print(f"Generating data (seed {args.seed}) ...")
    w = generate(args)
    if args.dry_run:
        out = write_sql(w)
        print(f"Dry run: SQL written to {out}, nothing applied.")
        _summary(w)
        return
    preflight(d, need_minio=not args.skip_media)
    check_schema(d, w)
    if not args.skip_media:
        print("Media: downloading CC0 sources and writing generated files ...")
        media.fetch_sources()
        media.write_generated(w.media)
        media.upload(d.minio, args.bucket)
    else:
        media.write_generated(w.media)  # sizes in the database still come from the files
    out = write_sql(w)
    print("MySQL: removing earlier seed rows and inserting ...")
    for db in DATABASES:
        d.sql(db, reset_sql(db))
        d.sql(db, (out / f"{db}.sql").read_text(encoding="utf-8"))
    d.sql("reportingdb", projections.ROLLUP_SQL)
    _summary(w)
    print(f"\nDone in {time.time() - started:.0f}s. Log in at the web app with any account below; the password is "
          f"{'$SEED_USER_PASSWORD' if 'SEED_USER_PASSWORD' in os.environ else 'DEFAULT_PASSWORD in scripts/seed/seed.py'}.")
    admin = w.by_kind("admin")[0]
    paid = {o["id"] for o in w.store.rows("commercedb", "commerce_order") if o["status"] == "PAID"}
    revenue: dict[str, float] = {}
    for item in w.store.rows("commercedb", "commerce_order_item"):
        if item["order_id"] in paid:
            revenue[item["instructor_id"]] = revenue.get(item["instructor_id"], 0) + float(item["allocated_amount"])
    instructor = max(w.by_kind("instructor"), key=lambda u: revenue.get(u.id, 0))
    learner = max(w.by_kind("learner"), key=lambda u: sum(1 for e in w.enrollments if e.user is u))
    print(f"  admin       {admin.email}\n  instructor  {instructor.email}\n  learner     {learner.email}")
    print("Restart learning, commerce and reporting (or flush their Redis keys) so no cached catalog hides the new rows.")


def cmd_reset(args):
    d = Docker(minio=args.minio_container)
    preflight(d, need_minio=False)
    for db in DATABASES:
        d.sql(db, reset_sql(db))
    d.sql("reportingdb", projections.ROLLUP_SQL)
    print("MySQL: seed rows removed.")
    if d.minio in d.running():
        media.remove(d.minio, args.bucket)
        print(f"MinIO: {args.bucket}/{media.PREFIX}/ removed.")
    else:
        print(f"MinIO: {d.minio} is not running, files left in place.")


def cmd_media(args):
    d = Docker(minio=args.minio_container)
    preflight(d, need_minio=True)
    w = generate(args)
    media.fetch_sources()
    media.write_generated(w.media)
    media.upload(d.minio, args.bucket)


def _summary(w: World):
    counts = w.store.counts()
    total = sum(counts.values())
    print(f"\n{total:,} rows across {len(counts)} tables; highlights:")
    for key in ("userdb.user", "learningdb.course", "learningdb.lesson", "commercedb.commerce_order", "learningdb.course_enrollment",
                "learningdb.review", "learningdb.course_questions", "notificationdb.user_notification", "reportingdb.product_event"):
        print(f"  {key:38} {counts.get(key, 0):>7,}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("run", "reset", "media"):
        p = sub.add_parser(name)
        p.add_argument("--seed", type=int, default=42, help="RNG seed; the same seed gives the same data")
        p.add_argument("--minio-container", default="cinx-minio")
        p.add_argument("--bucket", default="cinx-seed")
        p.add_argument("--public-base", default="http://localhost:9000/cinx-seed",
                       help="URL the browser uses to read the bucket")
        if name == "run":
            p.add_argument("--dry-run", action="store_true", help="only write the SQL files to .cache/sql")
            p.add_argument("--skip-media", action="store_true", help="do not download or upload media")
    args = parser.parse_args()
    {"run": cmd_run, "reset": cmd_reset, "media": cmd_media}[args.command](args)


if __name__ == "__main__":
    main()
