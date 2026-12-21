#!/usr/bin/env python3
"""Writes the SQL for the sample accounts (instructors and learners), to be run on the server by the operator.

Accounts cannot be registered through the API without reading the mailed code, so they are written the way the old
seed did, reusing its row layouts. Ids start with `c1c1`, never `5eed`, and emails never use @seed.example.com, so
`scripts/seed` reset leaves them alone. Passwords are random, hashed with argon2id like auth does, and kept in
.cache/accounts.local.csv (gitignored). Re-running is idempotent and refreshes seeded display names.

    python scripts/seed-prod/accounts_sql.py            # writes .cache/accounts.<db>.sql and accounts.local.csv
"""
import csv
import datetime as dt
import hashlib
import pathlib
import secrets
import sys

import yaml
from argon2 import PasswordHasher, Type

HERE = pathlib.Path(__file__).resolve().parent
OLD = HERE.parent / "seed"
CACHE = HERE / ".cache"
sys.path.insert(0, str(OLD))

import ids  # noqa: E402

ids.PREFIX = "c1c1"  # every id built by the old seed's sid() now carries the new marker

import commerce  # noqa: E402
import people  # noqa: E402
from sqlout import DATABASES, literal  # noqa: E402
from world import User, World  # noqa: E402

PASSWORD_FILE = CACHE / "accounts.local.csv"


def _load_passwords() -> dict[str, str]:
    if not PASSWORD_FILE.exists():
        return {}
    with PASSWORD_FILE.open(encoding="utf-8", newline="") as f:
        return {row["email"]: row["password"] for row in csv.DictReader(f)}


def build() -> tuple[World, dict[str, str]]:
    cfg = yaml.safe_load((HERE / "content" / "people.yaml").read_text(encoding="utf-8"))
    domain = cfg["email_domain"]
    now = dt.datetime.now(dt.timezone.utc).replace(tzinfo=None, microsecond=0)
    w = World(seed=1, now=now, media=None, password="unused")
    created = now - dt.timedelta(days=120)  # longest sample streak is 100 days
    for kind, key in (("instructor", "instructors"), ("learner", "learners")):
        for p in cfg[key]:
            last, _, first = p["name"].partition(" ")  # Vietnamese order: family name first
            roles = ["LEARNER", "INSTRUCTOR"] if kind == "instructor" else ["LEARNER"]
            w.users.append(User(id=ids.sid("user", p["handle"]), email=f"{p['handle']}@{domain}", name=p["name"],
                                first_name=first, last_name=last, gender=p["gender"], kind=kind, roles=roles,
                                created_at=created))
            w.users[-1].bio = p.get("bio")
    known = _load_passwords()
    passwords = {u.email: known.get(u.email) or secrets.token_urlsafe(12) + "Aa1!" for u in w.users}
    return w, passwords


def rows(w: World, passwords: dict[str, str]):
    s = w.store
    hasher = PasswordHasher(type=Type.ID, **people.ARGON2)
    for u in w.users:
        password_hash = hasher.hash(passwords[u.email])
        s.add("authdb", "account", id=u.id, email=u.email, email_normalized=u.email.lower(), display_name=u.name,
              password_hash=password_hash, status="ACTIVE", created_at=u.created_at, verified_at=u.created_at,
              updated_at=u.created_at)
    for u in w.users:
        for role in u.roles:
            s.add("authdb", "account_role", account_id=u.id, role_code=role, granted_at=u.created_at)
    for u in w.users:
        instructor = u.kind == "instructor"
        reviewed = u.created_at + dt.timedelta(hours=2) if instructor else None
        s.add("userdb", "user", id=ids.sid("profile", u.id), version=0, created_at=u.created_at, updated_at=u.created_at,
              created_by=u.id, updated_by=u.id, email=u.email, name=u.name, gender=u.gender,
              is_instructor_verified=instructor, avatar_file_key=None, avatar_url=None, phone_number=None,
              bio=getattr(u, "bio", None), last_access_at=u.created_at, instructor_verified_at=reviewed,
              partnership_terminated_at=None, partnership_termination_reason_type=None,
              partnership_termination_reason_detail=None, is_receive_push_notification=True,
              is_partnership_terminated=False, user_id=u.id, cv_file_key=None, cv_url=None,
              instructor_application_status="APPROVED" if instructor else "NONE",
              instructor_application_submitted_at=u.created_at + dt.timedelta(hours=1) if instructor else None,
              instructor_application_reviewed_at=reviewed, instructor_application_rejection_reason=None,
              onboarding_idempotency_key=ids.sid("onboarding", u.id),
              onboarding_request_fingerprint=hashlib.sha256(u.id.encode()).hexdigest())
        if not instructor:
            s.add("userdb", "learner_profile", user_id=u.id, goal=None, level=None, minutes_per_day=None,
                  content_language=None, personalization_consent=False, status="SKIPPED",
                  updated_at=u.created_at + dt.timedelta(minutes=3), usage_analytics_consent=False)
        s.add("reportingdb", "account_projection", user_id=u.id, status="ACTIVE",
              role="INSTRUCTOR" if instructor else "STUDENT", roles_json="[" + ", ".join(u.roles) + "]",
              changed_at=None, updated_at=reviewed or u.created_at)
        s.add("commercedb", "commerce_identity_eligibility", user_id=u.id, account_status="ACTIVE", roles_json=u.roles,
              changed_at=reviewed or u.created_at, updated_at=reviewed or u.created_at)
    commerce._subscriptions(w)


def main():
    CACHE.mkdir(exist_ok=True)
    w, passwords = build()
    rows(w, passwords)
    with PASSWORD_FILE.open("w", encoding="utf-8", newline="") as f:
        out = csv.writer(f)
        out.writerow(["email", "password", "role"])
        for u in w.users:
            out.writerow([u.email, passwords[u.email], u.kind])
    for db in DATABASES:
        if not any(w.store.tables[db].values()):
            continue
        sql = w.store.render(db).replace("INSERT INTO", "INSERT IGNORE INTO")
        # Existing sample accounts are inserted idempotently, but names should
        # be repaired from the UTF-8 source if an older shell import mangled them.
        if db == "authdb":
            fixes = [f"UPDATE `account` SET `display_name` = {literal(u.name)} WHERE `email` = {literal(u.email)};"
                     for u in w.users]
        elif db == "userdb":
            fixes = [f"UPDATE `user` SET `name` = {literal(u.name)} WHERE `user_id` = {literal(u.id)};"
                     for u in w.users]
            # The local seed admin is created separately from the sample learner/instructor accounts.
            # Give that existing auth identity a user profile so the unchanged main admin shell can
            # read its own profile. INSERT IGNORE keeps this safe to rerun and does nothing in prod
            # when the local-only sample admin identity is absent.
            fixes.append("""INSERT IGNORE INTO `user` (`id`, `version`, `created_at`, `updated_at`, `created_by`, `updated_by`,
                    `email`, `name`, `gender`, `is_instructor_verified`, `avatar_file_key`, `avatar_url`, `phone_number`,
                    `bio`, `last_access_at`, `instructor_verified_at`, `partnership_terminated_at`,
                    `partnership_termination_reason_type`, `partnership_termination_reason_detail`,
                    `is_receive_push_notification`, `is_partnership_terminated`, `user_id`, `cv_file_key`, `cv_url`,
                    `instructor_application_status`, `instructor_application_submitted_at`,
                    `instructor_application_reviewed_at`, `instructor_application_rejection_reason`,
                    `onboarding_idempotency_key`, `onboarding_request_fingerprint`)
                SELECT CONCAT('local-admin-profile-', a.id), 0, CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6), a.id, a.id,
                    a.email, a.display_name, 0, 0, NULL, NULL, NULL, NULL, CURRENT_TIMESTAMP(6), NULL, NULL, NULL, NULL,
                    1, 0, a.id, NULL, NULL, 'NONE', NULL, NULL, NULL,
                    CONCAT('local-admin-profile-', a.id), SHA2(CONCAT('local-admin-profile-', a.id), 256)
                FROM authdb.account a
                WHERE a.email = 'seed-admin@cinx-sample.example'
                  AND NOT EXISTS (SELECT 1 FROM userdb.`user` p WHERE p.user_id = a.id);""")
        else:
            fixes = []
        if fixes:
            sql = sql.replace("COMMIT;", "\n".join(fixes) + "\nCOMMIT;")
        (CACHE / f"accounts.{db}.sql").write_text(sql, encoding="utf-8")
        print(f"{CACHE / f'accounts.{db}.sql'}")
    print(f"Passwords: {PASSWORD_FILE} (not committed). Run each file in its database on the server, authdb first.")


if __name__ == "__main__":
    main()
