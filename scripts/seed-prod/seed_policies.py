#!/usr/bin/env python3
"""Publishes the public policies of `content/policies.yaml` through the admin API, as an admin would in the console.

    python scripts/seed-prod/seed_policies.py --base-url https://api.example.com [--dry-run]

Asks for the admin's email, password and TOTP code. A policy whose slug is already published is left alone; a draft
left by an earlier run is skipped for manual review. Publishing sends the policy-published event, which is
how the assistant learns the policy text. Each step is appended to `.cache/policies-log.json`.
"""
import argparse
import datetime as dt
import getpass
import json
import os
import pathlib
import re
import sys

import yaml

import seed_prod

HERE = pathlib.Path(__file__).resolve().parent
LOG = HERE / ".cache" / "policies-log.json"
TYPES = {"PRIVACY", "TERMS", "REFUND", "COOKIE", "GENERAL"}


def load() -> list:
    return yaml.safe_load((HERE / "content" / "policies.yaml").read_text(encoding="utf-8"))["policies"]


def validate(policies: list) -> None:
    """The limits of CreatePolicyRequest and PolicySectionRequest, so a refusal shows up before a single call."""
    slugs = set()
    for p in policies:
        assert p["policyType"] in TYPES, p["key"]
        assert re.fullmatch(r"[a-z0-9]+(-[a-z0-9]+)*", p["slug"]) and len(p["slug"]) <= 120, p["slug"]
        assert p["slug"] not in slugs, f"duplicate slug {p['slug']}"
        slugs.add(p["slug"])
        assert 0 < len(p["title"]) <= 255 and 0 < len(p["summary"]) <= 1000, p["key"]
        anchors = set()
        for s in p["sections"]:
            assert 0 < len(s["heading"]) <= 255 and s["body"].strip(), (p["key"], s["heading"])
            assert re.fullmatch(r"[a-z0-9]+(-[a-z0-9]+)*", s["anchor"]) and s["anchor"] not in anchors, (p["key"], s["anchor"])
            anchors.add(s["anchor"])


def payload(p: dict, effective_at: str) -> dict:
    return {"policyType": p["policyType"], "slug": p["slug"], "title": p["title"], "summary": p["summary"],
            "effectiveAt": effective_at, "displayOrder": p["displayOrder"],
            "sections": [{"heading": s["heading"], "anchor": s["anchor"], "bodyMarkdown": s["body"].strip(), "orderIndex": i + 1}
                         for i, s in enumerate(p["sections"])]}


def log(entry: dict) -> None:
    LOG.parent.mkdir(exist_ok=True)
    rows = json.loads(LOG.read_text(encoding="utf-8")) if LOG.exists() else []
    LOG.write_text(json.dumps(rows + [dict(entry, at=dt.datetime.now(dt.timezone.utc).isoformat())], indent=2), encoding="utf-8")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--base-url", default=os.environ.get("SEED_BASE_URL"))
    ap.add_argument("--only", choices=[p["key"] for p in load()])
    ap.add_argument("--draft-only", action="store_true")
    ap.add_argument("--dry-run", action="store_true", help="validate the content and print what would be sent, call nothing")
    args = ap.parse_args()
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

    policies = [p for p in load() if not args.only or p["key"] == args.only]
    validate(policies)
    effective_at = dt.date.today().strftime("%Y-%m-%dT00:00:00")
    if args.dry_run:
        for p in policies:
            body = sum(len(s["body"]) for s in p["sections"])
            print(f"{p['slug']:22} {p['policyType']:8} {len(p['sections'])} sections, {body} characters")
        print("Dry run ok: content valid, nothing called.")
        return
    if not args.base_url:
        raise SystemExit("--base-url (or SEED_BASE_URL) is required")

    api = seed_prod.Api(args.base_url)
    email = os.environ.get("SEED_ADMIN_EMAIL") or input("Admin email: ").strip()
    password = os.environ.get("SEED_ADMIN_PASSWORD") or getpass.getpass("Admin password: ")
    api.login(email, password, "ADMIN", seed_prod.totp_prompt)

    published = {row["slug"] for row in seed_prod.rows_of(api.call("GET", "/api/v1/policies"))}
    drafts = {}
    for row in seed_prod.rows_of(api.call("GET", "/api/v1/policies/versions", params={"status": "DRAFT", "size": 100})):
        drafts[row["slug"]] = row["id"]
    for p in policies:
        if p["slug"] in published:
            print(f"{p['slug']}: already published, left alone")
            continue
        doc_id = drafts.get(p["slug"])
        if doc_id:
            print(f"{p['slug']}: existing draft left for manual review")
            continue
        else:
            doc_id = api.call("POST", "/api/v1/policies", payload(p, effective_at))["id"]
            log({"step": "draft", "slug": p["slug"], "id": doc_id})
            print(f"{p['slug']}: draft created")
        if args.draft_only:
            continue
        api.call("POST", f"/api/v1/policies/{doc_id}/publish")
        log({"step": "publish", "slug": p["slug"], "id": doc_id})
        print(f"{p['slug']}: published")
    print("Done.")


if __name__ == "__main__":
    main()
