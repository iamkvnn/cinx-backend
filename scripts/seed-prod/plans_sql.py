"""Builds the SQL that seeds the paid plan catalog into commercedb, from plans.yaml and the Stripe references.

    py -3.14 plans_sql.py --refs .cache/plan-refs.json > .cache/plans.sql      # real references from plans_stripe.py
    py -3.14 plans_sql.py --fake-refs > .cache/plans.local.sql                 # a local stack without Stripe
    py -3.14 plans_sql.py --refs .cache/plan-refs.json --undo > .cache/plans.undo.sql

No API writes a plan price, so the catalog goes in by SQL; every statement is INSERT IGNORE with ids derived from the
plan code, so a second run changes nothing. The grants follow the registry rules the publication check enforces.
"""
import argparse
import json
import sys
import uuid
from pathlib import Path

import yaml

HERE = Path(__file__).resolve().parent
NOW = "2026-12-17 00:00:00.000000"
POLICY_ID = "00000000-0000-0000-0000-000000000102"   # STANDARD_NO_TRIAL, from R__subscription_bootstrap.sql
FREE_VERSION_ID = "00000000-0000-0000-0000-000000000104"   # LEARNER_FREE v1
LINES = {"LEARNING": "00000000-0000-0000-0000-000000000101"}
CREATOR_LINE = ("CREATOR", "INSTRUCTOR", "VERIFIED_INSTRUCTOR", 1)
ACCOUNT = "default"   # the billing webhook route takes this when no X-Provider-Account header is sent

MONTH, DAY = "CALENDAR_MONTH", "CALENDAR_DAY"
# key -> (type, unit, reset) of the active features; saleable=False ones are listed in OFF_ONLY
REGISTRY = {
    "learning.subscription-catalog.access": ("BOOLEAN", None, None), "learning.subscription-catalog.extended": ("BOOLEAN", None, None),
    "learning.offline-download": ("BOOLEAN", None, None), "recommendation.agent.advanced": ("BOOLEAN", None, None),
    "learning.instructor.analytics.advanced": ("BOOLEAN", None, None), "learning.instructor.bulk-tools": ("BOOLEAN", None, None),
    "learning.instructor.ai-slides": ("BOOLEAN", None, None), "studio.lab.environment.root": ("BOOLEAN", None, None),
    "campus.zone.host": ("BOOLEAN", None, None), "campus.lecture-hall": ("BOOLEAN", None, None),
    "campus.leaderboard": ("BOOLEAN", None, None), "campus.club.lecture": ("BOOLEAN", None, None),
    "campus.club.private": ("BOOLEAN", None, None),
    "assistant.credits": ("QUOTA", "CREDIT", MONTH), "assistant.course-checks": ("QUOTA", "REQUEST", MONTH),
    "assistant.qna-drafts": ("QUOTA", "REQUEST", MONTH), "assistant.grading-suggestions": ("QUOTA", "REQUEST", MONTH),
    "learning.instructor.subtitle.minutes": ("QUOTA", "MINUTE", MONTH), "learning.instructor.ai-video.minutes": ("QUOTA", "MINUTE", MONTH),
    "learning.lab.runs": ("QUOTA", "REQUEST", MONTH), "learning.lab.environment-minutes": ("QUOTA", "MINUTE", MONTH),
    "studio.lab.test-machine-minutes": ("QUOTA", "MINUTE", MONTH),
    "recommendation.instructor.authoring.requests": ("QUOTA", "REQUEST", MONTH),
    "campus.quiz.sessions": ("QUOTA", "REQUEST", MONTH), "campus.events.scheduled": ("QUOTA", "REQUEST", MONTH),
    "campus.club.quiz": ("QUOTA", "REQUEST", DAY),
    "learning.instructor.subtitle.max-video-minutes": ("LIMIT", None, None), "learning.instructor.ai-video.max-minutes": ("LIMIT", None, None),
    "campus.zone.capacity": ("LIMIT", None, None), "campus.club.capacity": ("LIMIT", None, None), "campus.club.create": ("LIMIT", None, None),
}
OFF_ONLY = {"learning.subscription-catalog.extended", "learning.offline-download", "learning.instructor.analytics.advanced",
            "learning.instructor.bulk-tools", "recommendation.instructor.authoring.requests"}   # saleable = 0 in the registry


def uid(*parts) -> str:
    return str(uuid.uuid5(uuid.NAMESPACE_URL, "cinx-plan:" + ":".join(parts)))


def q(value) -> str:
    if value is None:
        return "NULL"
    if isinstance(value, bool):
        return "1" if value else "0"
    if isinstance(value, (int, float)):
        return str(value)
    return "'" + str(value).replace("\\", "\\\\").replace("'", "''") + "'"


def insert(table: str, **cols) -> str:
    return f"INSERT IGNORE INTO {table} ({', '.join(cols)}) VALUES ({', '.join(q(v) for v in cols.values())});"


def entitlement_rows(code: str, version_id: str, grants: dict):
    unknown = set(grants) - set(REGISTRY)
    assert not unknown, f"{code}: not an active feature: {sorted(unknown)}"
    assert not (set(grants) & OFF_ONLY), f"{code}: a non-saleable feature cannot be granted: {sorted(set(grants) & OFF_ONLY)}"
    for key, (kind, unit, reset) in sorted(REGISTRY.items()):
        value = grants.get(key)
        base = dict(id=uid(code, "entitlement", key), plan_version_id=version_id, feature_key=key, grant_type=kind)
        if kind == "BOOLEAN":
            assert value in (None, True, False), f"{code}/{key}: a switch takes true or false"
            yield insert("plan_entitlement", **base, boolean_value=bool(value), quota_limit=None, quota_unlimited=None,
                         quota_unit=None, reset_policy=None, configuration_json=None)
        else:
            assert value is None or (isinstance(value, int) and not isinstance(value, bool) and value >= 0), f"{code}/{key}: a whole number"
            yield insert("plan_entitlement", **base, boolean_value=None, quota_limit=value or 0, quota_unlimited=False,
                         quota_unit=unit, reset_policy=reset, configuration_json=None)


def build(catalog: dict, refs: dict, undo: bool) -> list:
    out, undo_sql = [], []
    creator_id = uid("line", "CREATOR")
    lines = dict(LINES, CREATOR=creator_id)
    out.append(insert("plan_product_line", id=creator_id, code=CREATOR_LINE[0], customer_segment=CREATOR_LINE[1],
                      eligibility_policy_key=CREATOR_LINE[2], subscription_slot_code="CREATOR", display_order=CREATOR_LINE[3],
                      status="ACTIVE", created_at=NOW, updated_at=NOW))
    undo_sql.append(f"DELETE FROM plan_product_line WHERE id = {q(creator_id)};")
    for code, plan in catalog["plans"].items():
        plan_id, version_id = uid(code), uid(code, "v1")
        paid = "month" in plan
        out.append(insert("subscription_plan", id=plan_id, product_line_id=lines[plan["line"]], code=code,
                          lifecycle_status="ACTIVE", created_at=NOW, updated_at=NOW))
        out.append(insert("subscription_plan_version", id=version_id, plan_id=plan_id, billing_policy_version_id=POLICY_ID,
                          version_number=1, publication_status="PUBLISHED", default_locale="vi-VN", effective_from=NOW,
                          published_at=NOW, published_by="seed-plans"))
        for locale, key in (("vi-VN", "vi"), ("en-US", "en")):
            badge = (plan.get("badge") or {}).get(key)
            out.append(insert("plan_version_translation", plan_version_id=version_id, locale=locale,
                              display_name=plan["name"][key], description=plan["description"][key], badge=badge))
        out.extend(entitlement_rows(code, version_id, plan["grants"]))
        if paid:
            ref = refs[code]
            product_id = uid(code, "product")
            out.append(insert("plan_provider_product", id=product_id, plan_id=plan_id, provider="STRIPE", provider_account_key=ACCOUNT,
                              provider_product_ref=ref["product"], provider_lookup_key=f"cinx_{code.lower()}", status="RECONCILED"))
            for order, (interval, name) in enumerate((("MONTH", "month"), ("YEAR", "year"))):
                price_id = uid(code, "price", name)
                out.append(insert("plan_price", id=price_id, plan_id=plan_id, provider_product_id=product_id, market_code=catalog["market"],
                                  currency=catalog["currency"], billing_interval=interval, interval_count=1, amount=plan[name],
                                  provider="STRIPE", provider_account_key=ACCOUNT, provider_price_ref=ref[name],
                                  provider_lookup_key=f"cinx_{code.lower()}_{name}", tax_behavior="UNSPECIFIED", status="RECONCILED"))
                out.append(insert("plan_offer", id=uid(code, "offer", name), plan_version_id=version_id, plan_id=plan_id, price_id=price_id,
                                  market_code=catalog["market"], sales_start=NOW, sales_end=None, display_order=order, status="ACTIVE"))
        else:
            out.append(insert("plan_offer", id=uid(code, "offer", "free"), plan_version_id=version_id, plan_id=plan_id, price_id=None,
                              market_code=catalog["market"], sales_start=NOW, sales_end=None, display_order=0, status="ACTIVE"))
        undo_sql += [f"DELETE FROM plan_offer WHERE plan_id = {q(plan_id)};", f"DELETE FROM plan_price WHERE plan_id = {q(plan_id)};",
                     f"DELETE FROM plan_provider_product WHERE plan_id = {q(plan_id)};",
                     f"DELETE FROM plan_entitlement WHERE plan_version_id = {q(version_id)};",
                     f"DELETE FROM plan_version_translation WHERE plan_version_id = {q(version_id)};",
                     f"DELETE FROM subscription_plan_version WHERE id = {q(version_id)};",
                     f"DELETE FROM subscription_plan WHERE id = {q(plan_id)};"]
    binding = uid("binding", "CREATOR_ELIGIBILITY_LOSS_BASE")
    out.append(insert("plan_system_binding", id=binding, binding_key="CREATOR_ELIGIBILITY_LOSS_BASE", subject_type="USER",
                      source_product_line_id=creator_id, subscription_slot_code="BASE", market_code=catalog["market"],
                      target_plan_version_id=FREE_VERSION_ID, effective_from=NOW, effective_until=None, status="ACTIVE"))
    undo_sql.insert(0, f"DELETE FROM plan_system_binding WHERE id = {q(binding)};")
    return ["START TRANSACTION;"] + (undo_sql if undo else out) + ["COMMIT;"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--refs", help="JSON from plans_stripe.py: {planCode: {product, month, year}}")
    ap.add_argument("--fake-refs", action="store_true", help="placeholder Stripe ids, for a local stack")
    ap.add_argument("--undo", action="store_true", help="print the statements that remove what the seed adds")
    args = ap.parse_args()
    catalog = yaml.safe_load((HERE / "plans.yaml").read_text(encoding="utf-8"))
    paid = [c for c, p in catalog["plans"].items() if "month" in p]
    if args.fake_refs:
        refs = {c: {"product": f"prod_local_{c.lower()}", "month": f"price_local_{c.lower()}_month", "year": f"price_local_{c.lower()}_year"} for c in paid}
    elif args.refs:
        refs = json.loads(Path(args.refs).read_text(encoding="utf-8"))
        missing = [c for c in paid if c not in refs]
        if missing:
            raise SystemExit(f"no Stripe reference for {missing}")
    else:
        raise SystemExit("--refs or --fake-refs is required")
    sys.stdout.reconfigure(encoding="utf-8")
    print("\n".join(build(catalog, refs, args.undo)))


if __name__ == "__main__":
    main()
