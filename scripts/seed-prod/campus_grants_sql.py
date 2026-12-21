#!/usr/bin/env python3
"""Writes the SQL that moves a few sample accounts onto the plans Campus needs, and the SQL that undoes it.

    python scripts/seed-prod/campus_grants_sql.py --base-url https://api.example.com

Campus reads `campus.zone.host` and `campus.club.create` from the account's current plan, and a verified instructor
is bound to no plan with them (`plan_system_binding` maps everyone to LEARNER_FREE). The grant ends the account's
free subscription and points its BASE slot at a new `MANUAL_GRANT` row; the entitlement endpoint reads the pointer
on every call, so Campus sees it at once. Output: `.cache/campus-grants.sql` and `.cache/campus-grants-undo.sql`.
"""
import argparse
import pathlib
import sys

import seed_prod as sp
from seed_activity import user_id

GRANTS = {"minh-tuan": "INSTRUCTOR_FREE", "thu-ha": "INSTRUCTOR_FREE", "quynh-anh": "INSTRUCTOR_FREE",
          "lan-pham": "LEARNER_PLUS", "yen-ly": "LEARNER_PLUS"}
DAYS = 120

ONE = """-- {handle}: {plan}
SET @sid = (SELECT id FROM subscription_subject WHERE subject_type='USER' AND subject_reference='{uid}');
SET @old = (SELECT subscription_id FROM current_subject_subscription WHERE subject_id=@sid AND subscription_slot_code='BASE');
SET @new = UUID();
SET @ver = (SELECT v.id FROM subscription_plan_version v JOIN subscription_plan p ON p.id=v.plan_id WHERE p.code='{plan}' AND v.version_number=1);
UPDATE commerce_subscription SET billing_status='ENDED', access_status='ENDED', ended_at=@now, aggregate_version=aggregate_version+1, updated_at=@now WHERE id=@old AND origin='INTERNAL_FREE';
INSERT INTO commerce_subscription (id, subject_id, plan_version_id, price_id, origin, billing_status, access_status, current_period_start, current_period_end, cancel_at_period_end, aggregate_version, optimistic_version, created_at, updated_at, provider_object_version)
  SELECT @new, @sid, @ver, NULL, 'MANUAL_GRANT', 'ACTIVE', 'ACTIVE', @now, DATE_ADD(@now, INTERVAL {days} DAY), 0, aggregate_version, 0, @now, @now, 0 FROM commerce_subscription WHERE id=@old AND ended_at IS NOT NULL;
UPDATE current_subject_subscription SET subscription_id=@new, active_command_started_at=@now, optimistic_version=optimistic_version+1 WHERE subject_id=@sid AND subscription_slot_code='BASE' AND subscription_id=@old AND EXISTS (SELECT 1 FROM commerce_subscription WHERE id=@new);
"""

UNDO = """-- {handle}
SET @sid = (SELECT id FROM subscription_subject WHERE subject_type='USER' AND subject_reference='{uid}');
SET @cur = (SELECT subscription_id FROM current_subject_subscription WHERE subject_id=@sid AND subscription_slot_code='BASE');
SET @prev = (SELECT id FROM commerce_subscription WHERE subject_id=@sid AND origin='INTERNAL_FREE' AND ended_at IS NOT NULL ORDER BY ended_at DESC LIMIT 1);
UPDATE commerce_subscription SET billing_status='ACTIVE', access_status='ACTIVE', ended_at=NULL, aggregate_version=aggregate_version+1, updated_at=@now WHERE id=@prev AND EXISTS (SELECT 1 FROM commerce_subscription WHERE id=@cur AND origin='MANUAL_GRANT');
UPDATE current_subject_subscription SET subscription_id=@prev, active_command_started_at=@now, optimistic_version=optimistic_version+1 WHERE subject_id=@sid AND subscription_slot_code='BASE' AND subscription_id=@cur AND EXISTS (SELECT 1 FROM commerce_subscription WHERE id=@cur AND origin='MANUAL_GRANT');
DELETE FROM commerce_subscription WHERE id=@cur AND origin='MANUAL_GRANT' AND @prev IS NOT NULL;
"""


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--base-url", required=True)
    args = ap.parse_args()
    people = sp.yaml.safe_load((sp.CONTENT / "people.yaml").read_text(encoding="utf-8"))
    secrets, domain = sp.accounts(), people["email_domain"]
    api = sp.Api(args.base_url)
    grants, undo = ["START TRANSACTION;", "SET @now = UTC_TIMESTAMP(6);"], ["START TRANSACTION;", "SET @now = UTC_TIMESTAMP(6);"]
    for handle, plan in GRANTS.items():
        api.login(f"{handle}@{domain}", secrets[f"{handle}@{domain}"], "WEB")
        uid = user_id(api)
        grants.append(ONE.format(handle=handle, plan=plan, uid=uid, days=DAYS))
        undo.append(UNDO.format(handle=handle, uid=uid))
    out = sp.HERE / ".cache"
    for name, parts in (("campus-grants.sql", grants), ("campus-grants-undo.sql", undo)):
        (out / name).write_text("\n".join(parts + ["COMMIT;", ""]), encoding="utf-8")
        print(f"wrote {out / name}")


if __name__ == "__main__":
    sys.exit(main())
