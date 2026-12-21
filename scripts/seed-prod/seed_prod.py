#!/usr/bin/env python3
"""Loads the prod seed through the public API, the way a real instructor and a real admin would.

    python scripts/seed-prod/seed_prod.py --base-url https://api.example.com [--only html-css] [--dry-run]

Needs the sample accounts to exist first (accounts_sql.py) and an admin who can sign in (email and password in
SEED_ADMIN_EMAIL / SEED_ADMIN_PASSWORD or typed in, plus the current TOTP code). Safe to re-run: a course whose title
already exists for its instructor is left alone, and a category or voucher that exists is reused.
"""
import argparse
import base64
import csv
import datetime as dt
import getpass
import hashlib
import hmac
import os
import pathlib
import shutil
import struct
import subprocess
import sys
import time
import urllib.parse
import uuid

import requests
import yaml

import assets

HERE = pathlib.Path(__file__).resolve().parent
CONTENT = HERE / "content"
MEDIA = HERE / ".cache" / "media"
ACCOUNTS = HERE / ".cache" / "accounts.local.csv"
VOUCHER = "CINX-HOC-THU"  # 100% voucher that enrols the sample learners without a payment gateway
LEARNER_PLAN = {"lan-pham": ["html-css", "javascript", "work-email"], "hung-vo": ["python", "sql", "excel", "python-lab"],
                "mai-dang": ["productivity", "english-office"], "nam-bui": ["javascript", "sql"],
                "yen-ly": ["english-office", "work-email", "productivity"]}


class Api:
    def __init__(self, base: str):
        self.base, self.token = base.rstrip("/"), None
        self.http = requests.Session()
        self.tokens = {}  # email -> (token, time): the gateway rate-limits sign-ins, so a token is reused for 10 minutes

    def call(self, method: str, path: str, json=None, params=None, headers=None, ok=(200, 201, 202)):
        h = dict(headers or {})
        if self.token:
            h["Authorization"] = f"Bearer {self.token}"
        r = self.http.request(method, self.base + path, json=json, params=params, headers=h, timeout=60)
        if r.status_code not in ok:
            raise RuntimeError(f"{method} {path} -> {r.status_code}: {r.text[:400]}")
        body = r.json() if r.content else {}
        return body.get("data", body) if isinstance(body, dict) else body

    def login(self, email: str, password: str, client: str, totp=None):
        cached = self.tokens.get(email)
        if cached and time.time() - cached[1] < 600:
            self.token = cached[0]
            return
        self.token = None
        out = self.call("POST", "/api/v1/auth/login", {"email": email, "password": password, "client": client,
                                                       "deviceName": "seed-prod"})
        if out.get("status") == "MFA_REQUIRED":
            code = totp() if totp else None
            if not code:
                raise RuntimeError(f"{email} needs a TOTP code")
            out = self.call("POST", "/api/v1/auth/login/mfa", {"challengeToken": out["challengeToken"], "code": code})
        if out.get("status") != "AUTHENTICATED":
            raise RuntimeError(f"{email}: sign-in ended in {out.get('status')} (staff without TOTP must enrol in the admin console first)")
        self.token = out["accessToken"]
        self.tokens[email] = (self.token, time.time())

    def upload(self, name: str, content_type: str, data: bytes, area="courses") -> str:
        slot = self.call("GET", f"/api/v1/{area}/upload/presigned-url", params={"fileName": name, "contentType": content_type})
        # the URL is signed with this ACL header, the same one cinx-web sends
        headers = {"Content-Type": content_type, "x-amz-acl": "public-read"}
        url, connect_to = slot["presignedUrl"], os.environ.get("SEED_UPLOAD_CONNECT_TO")
        if connect_to:  # local stack: the signed host is only known inside docker; connect elsewhere, keep it as the Host header
            parts = urllib.parse.urlsplit(url)
            headers["Host"] = parts.netloc
            url = urllib.parse.urlunsplit(parts._replace(netloc=connect_to))
        r = requests.put(url, data=data, timeout=120, headers=headers)
        if r.status_code not in (200, 201, 204):
            raise RuntimeError(f"upload of {name} -> {r.status_code}")
        return slot["fileKey"]


def rows_of(data):
    if isinstance(data, list):
        return data
    for key in ("content", "items", "data"):
        if isinstance(data, dict) and isinstance(data.get(key), list):
            return data[key]
    return []


def load_courses(only):
    courses = [yaml.safe_load(p.read_text(encoding="utf-8")) for p in sorted(CONTENT.glob("*.yaml"))
               if p.name not in {"people.yaml", "policies.yaml", "featured-paths.yaml"}]
    return sorted((c for c in courses if not only or c["key"] in only), key=lambda c: c["instructor"])


def accounts():
    if not ACCOUNTS.exists():
        raise SystemExit("Run accounts_sql.py first and load its SQL on the server: there are no sample accounts yet.")
    with ACCOUNTS.open(encoding="utf-8", newline="") as f:
        return {row["email"]: row["password"] for row in csv.DictReader(f)}


def totp_prompt():
    """The admin's current code: computed from SEED_TOTP_SECRET on a throwaway local stack, asked for otherwise."""
    secret = os.environ.get("SEED_TOTP_SECRET")
    if not secret:
        return input("Admin TOTP code: ").strip()
    pad = "=" * (-len(secret) % 8)
    digest = hmac.new(base64.b32decode(secret.replace(" ", "").upper() + pad), struct.pack(">Q", int(time.time()) // 30),
                      hashlib.sha1).digest()
    offset = digest[-1] & 15
    return f"{(struct.unpack('>I', digest[offset:offset + 4])[0] & 0x7FFFFFFF) % 10 ** 6:06d}"


def build_course(api: Api, spec: dict, category_id: str, index: int):
    price = spec["price"]
    minutes = sum(lesson["minutes"] for s in spec["sections"] for lesson in s["lessons"])
    payload = {
        "title": spec["title"], "description": " ".join(spec["description"].split()), "categoryId": category_id,
        "price": price, "discountedPrice": spec.get("discounted"), "isInSubscription": False, "duration": minutes,
        "hasCertificate": bool(spec["certificate"]),
        "certificateTitle": f"Chứng nhận hoàn thành: {spec['title']}" if spec["certificate"] else None}
    course = api.call("POST", "/api/v1/courses", payload)
    cid = course["id"]
    try:
        if spec.get("outcomes"):
            api.call("PUT", f"/api/v1/courses/{cid}", {**payload, "outcomes": spec["outcomes"],
                                                      "aiAssisted": bool(spec.get("requires_lab") or "discussion" in spec or spec["key"] == "python-sales")})
        _fill_course(api, cid, spec, index)
    except RuntimeError:
        api.call("DELETE", f"/api/v1/courses/{cid}", ok=(200, 204))  # no half-built draft is left to trip a re-run
        raise
    return cid


def _fill_course(api: Api, cid: str, spec: dict, index: int):
    cover = assets.cover_png(spec["title"], spec["category"], index)
    key = api.upload(f"cover-{spec['key']}.png", "image/png", cover)
    api.call("POST", f"/api/v1/courses/{cid}/images", {"images": [{"fileKey": key}]})
    for section in spec["sections"]:
        s = api.call("POST", f"/api/v1/courses/{cid}/sections", {"title": section["title"], "description": None,
                                                               "duration": sum(x["minutes"] for x in section["lessons"]), "aiAssisted": False})
        for lesson in section["lessons"]:
            kind = lesson["type"].upper()
            made = api.call("POST", f"/api/v1/courses/{cid}/sections/{s['id']}/lessons", {
                "title": lesson["title"], "duration": lesson["minutes"], "lessonType": kind,
                "isPreview": bool(lesson.get("preview")), "prerequisiteIds": [], "aiAssisted": False})
            _fill(api, cid, made["id"], lesson, spec["key"])
        print(f"    section ok: {section['title']}")
    api.call("POST", f"/api/v1/courses/{cid}/submit")


def _seconds(path: pathlib.Path, fallback_minutes: int) -> int:
    """The video's real length, so progress tracking matches the file; the stated minutes when ffprobe is absent."""
    if shutil.which("ffprobe"):
        run = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(path)],
                             capture_output=True, text=True)
        try:
            return max(1, round(float(run.stdout.strip())))
        except ValueError:
            pass
    return fallback_minutes * 60


def package_path(template):
    local = HERE / "labs" / f"{template}.lab.yaml"
    if local.is_file():
        return local
    return HERE.parents[1] / "learning/src/main/resources/lab-templates" / local.name


def _lab(api: Api, cid: str, lid: str, template: str):
    """Publish only the exact revision validated by the runner."""
    base = f"/api/v1/courses/{cid}/lessons/{lid}/lab"
    path = package_path(template)
    if path.parent == HERE / "labs" or template in {"project-react-counter", "env-nginx-proxy"}:
        package = yaml.safe_load(path.read_text(encoding="utf-8"))
        draft = dict(package["lab"], kind=package["kind"])
        api.call("POST", base, {k: draft[k] for k in ("kind", "mode", "stackId", "imageId") if k in draft})
        if draft["kind"] == "ENVIRONMENT":
            # The environment service starts validation only after saving its imported draft.
            draft = api.call("PUT", base, params={"check": "false"}, json=draft)["draft"]
    else:
        draft = api.call("POST", f"{base}/from-template/{template}")["draft"]
    if draft["kind"] == "ENVIRONMENT":
        digest = draft["draftHash"]
        api.call("POST", base + "/checks", {"contentHash": digest})
    else:
        saved = api.call("PUT", base, params={"check": "true"}, json=draft)["draft"]
        digest = saved["draftHash" if draft["kind"] == "PROJECT" else "contentHash"]
    for tick in range(int(os.environ.get("SEED_LAB_WAIT", "600")) // 5):
        check = api.call("GET", base + "/validation")
        if check and check["contentHash"] == digest:
            if check["status"] == "PASSED":
                release = api.call("POST", base + "/releases", {"contentHash": digest})
                if release["status"] != "PUBLISHED" or release["contentHash"] != digest:
                    raise RuntimeError(f"{template} not published: {release['status']}")
                return
            if check["status"] == "FAILED":
                raise RuntimeError(f"{template} check failed: {check.get('issues')}")
        if tick % 6 == 0:
            print(f"    lab check: {check and check.get('status')}")
        time.sleep(5)
    raise RuntimeError("the lab check did not finish in time (is the lab runner reachable?)")


def _approve_lab_reviews(api: Api, course_ids: set):
    """A ROOT lab release waits for an admin; a CODE lab publishes at once and leaves nothing to approve here."""
    try:
        pending = rows_of(api.call("GET", "/api/v1/admin/lab-reviews", params={"status": "PENDING_REVIEW", "size": 100}))
        for review in pending:
            if review.get("courseId") in course_ids:
                api.call("POST", f"/api/v1/admin/lab-reviews/{review['releaseId']}/approve")
                print(f"  lab release approved: {review.get('lessonTitle')}")
    except RuntimeError as e:
        print(f"  lab review step failed: {e}")


def _fill(api: Api, cid: str, lid: str, lesson: dict, course_key: str):
    base = f"/api/v1/courses/{cid}/lessons/{lid}"
    if lesson["type"] == "article":
        pdf = assets.article_pdf(lesson["title"], lesson["body"])
        name = f"{lid}.pdf"
        key = api.upload(name, "application/pdf", pdf)
        api.call("POST", f"{base}/articles", {"fileKey": key, "fileName": name, "fileType": "application/pdf", "fileSize": len(pdf)})
    elif lesson["type"] == "quiz":
        questions = [{"questionText": q["q"], "questionType": "SINGLE_CHOICE", "scoringMethod": "ALL_OR_NOTHING",
                      "options": [{"optionText": t, "isCorrect": i == q["answer"], "optionOrder": i, "matchText": None}
                                  for i, t in enumerate(q["options"])],
                      "referenceAnswer": None, "explanation": q.get("explain"), "aiAssisted": False}
                     for q in lesson["questions"]]
        api.call("POST", f"{base}/quizzes", {"numberOfQuestionPerQuizSession": len(questions), "maxAttempt": None,
                                              "duration": lesson["minutes"], "isReviewAllowed": True,
                                              "isShowAnswersOnReview": True, "shuffleQuestions": True,
                                              "shuffleOptions": True, "scoringMode": "HIGHEST", "questions": questions})
    elif lesson["type"] == "assignment":
        # the description column holds 255 characters, so the full brief travels as an attached PDF
        brief = assets.article_pdf(lesson["title"], lesson["description"].strip())
        files = []
        for name, ctype, data in [(f"de-bai-{course_key}.pdf", "application/pdf", brief)] + [
                (n, c, make()) for n, c, make in assets.ATTACHMENTS.get(course_key, [])]:
            files.append({"fileKey": api.upload(name, ctype, data), "fileName": name, "fileType": ctype, "fileSize": len(data)})
        # creating with attachments fails server-side (they are saved before the assignment row exists), so add them after
        api.call("POST", f"{base}/assignments", {"description": lesson["summary"], "attachments": []})
        api.call("PUT", f"{base}/assignments", {"description": lesson["summary"], "attachments": files})
    elif lesson["type"] == "video":
        path = MEDIA / f"{lesson['video']}.mp4"
        if not path.exists():
            raise RuntimeError(f"{path.name} is missing: run make_media.py first")
        data = path.read_bytes()
        name = f"{lid}.mp4"
        key = api.upload(name, "video/mp4", data)
        api.call("POST", f"{base}/videos", {"fileKey": key, "fileName": name, "fileType": "video/mp4", "fileSize": len(data),
                                            "duration": _seconds(path, lesson["minutes"])})
    elif lesson["type"] == "lab":
        _lab(api, cid, lid, lesson["template"])
    else:
        raise RuntimeError(f"unknown lesson type {lesson['type']}")


def enrol_learners(api: Api, secrets: dict, domain: str, published: dict, admin_login):
    if admin_login:
        _create_voucher(api)
    for handle, keys in LEARNER_PLAN.items():
        _enrol(api, secrets, domain, published, handle, keys)


def _create_voucher(api: Api):
    now = dt.datetime.now(dt.timezone.utc).replace(tzinfo=None, microsecond=0)
    try:
        api.call("POST", "/api/v1/vouchers", {
            "code": VOUCHER, "discountType": "PERCENT", "discountValue": 100, "maxDiscountAmount": 10000000,
            "minimumEligibleAmount": 0, "minimumEligibleItems": 0, "totalUsageLimit": 100, "perUserLimit": 20,
            "firstPurchaseOnly": False, "validFrom": (now - dt.timedelta(days=1)).isoformat(),
            "validTo": (now + dt.timedelta(days=30)).isoformat()})
        print(f"voucher {VOUCHER} created (100%, valid 30 days)")
    except RuntimeError as e:
        print(f"voucher {VOUCHER}: {str(e)[:400]}")


def _enrol(api: Api, secrets: dict, domain: str, published: dict, handle: str, keys: list):
    email = f"{handle}@{domain}"
    api.login(email, secrets[email], "WEB")
    for key in keys:
        course_id = published.get(key)
        if not course_id:
            continue
        try:
            for attempt in range(8):  # commerce learns of an approved course through an event, a moment later
                try:
                    api.call("POST", "/api/v1/cart", {"courseId": course_id})
                    break
                except RuntimeError as e:
                    if "unavailable-for-purchase" not in str(e) or attempt == 7:
                        raise
                    time.sleep(3)
            api.call("POST", "/api/v1/orders", {"voucherCode": VOUCHER},
                     headers={"Idempotency-Key": str(uuid.uuid5(uuid.NAMESPACE_URL, f"{handle}:{key}"))})
            print(f"  {handle} enrolled in {key}")
        except RuntimeError as e:
            print(f"  {handle} / {key}: {str(e)[:140]}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--base-url", default=os.environ.get("SEED_BASE_URL"))
    ap.add_argument("--only", nargs="*", help="course keys")
    ap.add_argument("--dry-run", action="store_true", help="validate the content and render the files, call nothing")
    ap.add_argument("--no-enrol", action="store_true", help="skip the sample learners' enrollments")
    ap.add_argument("--with-lab", action="store_true", help="add the lab lessons (the learning service must reach the lab runner)")
    args = ap.parse_args()
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")  # Vietnamese titles on a Windows console

    courses = load_courses(args.only)
    unknown = set(args.only or []) - {c["key"] for c in courses}
    if unknown:
        ap.error(f"Unknown course keys: {sorted(unknown)}")
    required = {c["key"] for c in courses if c.get("requires_lab") or c["key"] == "python-sales"}
    if not args.with_lab and args.only and required and not args.dry_run:
        ap.error(f"Use --with-lab for {sorted(required)}")
    if not args.with_lab:
        for c in courses:
            if c["key"] in required:
                continue
            for sec in c["sections"]:
                sec["lessons"] = [x for x in sec["lessons"] if x["type"] != "lab"]
    people = yaml.safe_load((CONTENT / "people.yaml").read_text(encoding="utf-8"))
    domain = people["email_domain"]
    if args.dry_run:
        for i, c in enumerate(courses):
            assert 1 <= len(c["outcomes"]) <= 5 and all(0 < len(x) <= 120 for x in c["outcomes"]), c["key"]
            lessons = [x for s in c["sections"] for x in s["lessons"]]
            for x in lessons:
                if x["type"] == "article":
                    assets.article_pdf(x["title"], x["body"])
                if x["type"] == "assignment":
                    assert len(x["summary"]) <= 255, x["title"]  # assignment_lesson.description is varchar(255)
                if x["type"] == "video":
                    assert x["video"] + ".yaml" in {f.name for f in (HERE / "media").glob("*.yaml")}, x["title"]
                if x["type"] == "lab":
                    package = yaml.safe_load(package_path(x["template"]).read_text(encoding="utf-8"))
                    assert package["format"] == "cinx-lab-package" and package["version"] == 1, x["title"]
                    assert package["lab"]["estimatedMinutes"] == x["minutes"], x["title"]
                if x["type"] == "quiz":
                    assert all(0 <= q["answer"] < len(q["options"]) for q in x["questions"]), x["title"]
            assets.cover_png(c["title"], c["category"], i)
            kinds = {t: sum(1 for x in lessons if x["type"] == t) for t in ("article", "quiz", "assignment", "video", "lab")}
            print(f"{c['key']:16} {c['price']:>8} đ  {len(c['sections'])} sections, {kinds}")
        print("Dry run ok: content valid, PDFs and covers render.")
        return
    if not args.base_url:
        raise SystemExit("--base-url (or SEED_BASE_URL) is required")
    if not args.with_lab:
        courses = [c for c in courses if c["key"] not in required]

    secrets = accounts()
    api = Api(args.base_url)
    # SEED_NO_ADMIN=1: build and submit as the instructors only; an admin approves the courses elsewhere (the admin console)
    no_admin = os.environ.get("SEED_NO_ADMIN") == "1"
    if no_admin:
        admin_login = None
    else:
        admin_email = os.environ.get("SEED_ADMIN_EMAIL") or input("Admin email: ").strip()
        admin_password = os.environ.get("SEED_ADMIN_PASSWORD") or getpass.getpass("Admin password: ")
        admin_login = lambda: api.login(admin_email, admin_password, "ADMIN", totp_prompt)  # noqa: E731
        admin_login()
    existing = {c["name"]: c["id"] for c in rows_of(api.call("GET", "/api/v1/courses/categories"))}
    for name in sorted({c["category"] for c in courses}):
        if name not in existing and no_admin:
            raise SystemExit(f"category {name!r} does not exist: run once with an admin")
        if name not in existing:
            api.call("POST", "/api/v1/courses/categories", {"name": name})  # answers without the new id
            existing = {c["name"]: c["id"] for c in rows_of(api.call("GET", "/api/v1/courses/categories"))}
            print(f"category created: {name}")

    waiting, published, failed = [], {}, []
    for i, spec in enumerate(courses):
        email = f"{spec['instructor']}@{domain}"
        api.login(email, secrets[email], "WEB")
        mine = {c["title"]: c for c in rows_of(api.call("GET", "/api/v1/courses/mine", params={"size": 100}))}
        found = mine.get(spec["title"])
        if found and found.get("publishStatus") in ("WAITING_APPROVAL", "PUBLISHED"):
            print(f"{spec['key']}: exists ({found['publishStatus']}), left alone")
            (waiting if found["publishStatus"] == "WAITING_APPROVAL" else []).append((spec["key"], found["id"]))
            if found["publishStatus"] == "PUBLISHED":
                published[spec["key"]] = found["id"]
            continue
        if found:
            raise SystemExit(f"{spec['key']}: existing draft or rejected course left for manual review")
        print(f"{spec['key']}: building")
        try:
            waiting.append((spec["key"], build_course(api, spec, existing[spec["category"]], i)))
        except RuntimeError as e:
            failed.append(spec["key"])
            print(f"  FAILED: {e}")

    if waiting and no_admin:
        for key, cid in waiting:
            print(f"{key}: waiting for an admin to approve course {cid}")
    elif waiting:
        admin_login()
        for key, cid in waiting:
            try:
                api.call("POST", f"/api/v1/admin/courses/{cid}/approve")
                published[key] = cid
                print(f"{key}: approved")
            except RuntimeError as e:
                failed.append(key)
                print(f"{key}: approve failed: {e}")
        if args.with_lab:
            _approve_lab_reviews(api, {cid for _, cid in waiting})
    if failed:
        raise SystemExit(f"Courses not ready: {', '.join(failed)}. Resolve these before enrollment.")
    if not args.no_enrol and published:
        enrol_learners(api, secrets, domain, published, admin_login)
    print("Done. Restart learning and commerce (or flush their caches) so no cached catalog hides the new courses.")


if __name__ == "__main__":
    sys.exit(main())
