"""Publishes the public policies of `content/policies.yaml` through the admin API, as an admin would in the console.

Run by `seed.py after policies`. A policy whose slug is already published is left alone; a draft
left by an earlier run is skipped for manual review. Publishing sends the policy-published event, which is
how the assistant learns the policy text. Each step is appended to `.cache/policies-log.json`.
"""
import datetime as dt
import json
import pathlib
import re

import yaml

from api import rows_of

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
    LOG.parent.mkdir(parents=True, exist_ok=True)
    rows = json.loads(LOG.read_text(encoding="utf-8")) if LOG.exists() else []
    LOG.write_text(json.dumps(rows + [dict(entry, at=dt.datetime.now(dt.timezone.utc).isoformat())], indent=2), encoding="utf-8")


def publish(api):
    """`api` is signed in as the admin."""
    policies = load()
    validate(policies)
    effective_at = dt.date.today().strftime("%Y-%m-%dT00:00:00")
    published = {row["slug"] for row in rows_of(api.call("GET", "/api/v1/policies"))}
    drafts = {row["slug"] for row in rows_of(api.call("GET", "/api/v1/policies/versions", params={"status": "DRAFT", "size": 100}))}
    for p in policies:
        if p["slug"] in published or p["slug"] in drafts:
            print(f"{p['slug']}: already there, left alone")
            continue
        doc_id = api.call("POST", "/api/v1/policies", payload(p, effective_at))["id"]
        log({"step": "draft", "slug": p["slug"], "id": doc_id})
        api.call("POST", f"/api/v1/policies/{doc_id}/publish")
        log({"step": "publish", "slug": p["slug"], "id": doc_id})
        print(f"{p['slug']}: published")
