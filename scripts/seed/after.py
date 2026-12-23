"""What SQL cannot do, run after `seed.py sql` against a running stack: lab releases, the recommendation index,
policies and the Campus content.

    python scripts/seed/seed.py after labs replay policies campus --base-url https://api.example.com

The admin signs in with a TOTP code, so enrol the seeded admin in the admin console once before `replay`, `policies`
or a lab that needs a review.
"""
import base64
import csv
import datetime as dt
import getpass
import json
import os
import sys

import courses
import labs
import policies
from api import Api, rows_of, totp_prompt

CAMPUS_HOSTS = {"minh-tuan": "INSTRUCTOR_PLUS", "thu-ha": "INSTRUCTOR_PLUS", "quynh-anh": "INSTRUCTOR_PLUS"}
# the two learners who open a club: the free plan allows none
CLUB_OWNERS = {"lan-pham": "LEARNER_MAX", "yen-ly": "LEARNER_MAX"}
GRANT_DAYS = 120
# the plan a verified instructor is bound to has no Campus hosting, so the hosts get a manual grant
GRANT = """SET @now = UTC_TIMESTAMP(6);
SET @sid = (SELECT id FROM subscription_subject WHERE subject_type='USER' AND subject_reference='{uid}');
SET @old = (SELECT subscription_id FROM current_subject_subscription WHERE subject_id=@sid AND subscription_slot_code='BASE');
SET @new = UUID();
SET @ver = (SELECT v.id FROM subscription_plan_version v JOIN subscription_plan p ON p.id=v.plan_id WHERE p.code='{plan}' AND v.version_number=1);
UPDATE commerce_subscription SET billing_status='ENDED', access_status='ENDED', ended_at=@now, aggregate_version=aggregate_version+1, updated_at=@now WHERE id=@old AND origin='INTERNAL_FREE' AND @ver IS NOT NULL;
INSERT INTO commerce_subscription (id, subject_id, plan_version_id, price_id, origin, billing_status, access_status, current_period_start, current_period_end, cancel_at_period_end, aggregate_version, optimistic_version, created_at, updated_at, provider_object_version)
  SELECT @new, @sid, @ver, NULL, 'MANUAL_GRANT', 'ACTIVE', 'ACTIVE', @now, DATE_ADD(@now, INTERVAL {days} DAY), 0, aggregate_version, 0, @now, @now, 0 FROM commerce_subscription WHERE id=@old AND ended_at IS NOT NULL;
UPDATE current_subject_subscription SET subscription_id=@new, optimistic_version=optimistic_version+1 WHERE subject_id=@sid AND subscription_slot_code='BASE' AND subscription_id=@old AND EXISTS (SELECT 1 FROM commerce_subscription WHERE id=@new);
"""


class Session:
    def __init__(self, args, w, path):
        if not args.base_url:
            raise SystemExit("--base-url (or SEED_BASE_URL) is required")
        if not path.exists():
            raise SystemExit(f"{path} is missing: run `seed.py sql --env {args.env}` first")
        with path.open(encoding="utf-8", newline="") as f:
            self.passwords = {row["email"]: row["password"] for row in csv.DictReader(f)}
        self.args, self.w, self.api = args, w, Api(args.base_url)
        self.emails = {u.email.split("@")[0]: u.email for u in w.users if u.kind != "admin"}
        self.admin_email = w.by_kind("admin")[0].email
        self._admin_password = None

    def user(self, handle: str) -> Api:
        email = self.emails[handle]
        self.api.login(email, self.passwords[email], "WEB")
        return self.api

    def admin(self) -> Api:
        if not self._admin_password:  # the admin's own password when the account existed before the seed
            # asked only at a terminal: on Windows getpass reads the console, so an unattended run would wait forever
            typed = os.environ.get("SEED_ADMIN_PASSWORD") or (sys.stdin.isatty() and sys.stdout.isatty() and getpass.getpass(
                f"Password of {self.admin_email} (empty: the one in the password file): "))
            self._admin_password = typed or self.passwords[self.admin_email]
        self.api.login(self.admin_email, self._admin_password, "ADMIN", totp_prompt)
        return self.api


def publish_labs(s: Session):
    specs = {c["key"]: c for c in courses.specs()}
    reviews, failed = set(), []
    for course in s.w.live_courses:
        sources = [x for section in specs[course.key]["sections"] for x in section["lessons"]]
        for lesson, source in zip(course.lessons, sources):
            if lesson.type != "LAB":
                continue
            api = s.user(course.instructor.email.split("@")[0])
            try:
                labs.publish(api, course.id, lesson.stable_id, source["template"])
                reviews.add(course.id)
                print(f"{course.key}: {lesson.title}")
            except RuntimeError as e:
                if "resource-already-exists" in str(e):  # an earlier run published it
                    reviews.add(course.id)
                    continue
                failed.append(course.key)
                print(f"{course.key}: {lesson.title}: {e}")
    if reviews:
        labs.approve_reviews(s.admin(), reviews)
    if failed:
        raise SystemExit(f"Labs not published in: {', '.join(sorted(set(failed)))}")


def replay(s: Session):
    s.admin().call("POST", "/api/v1/admin/courses/recommendation/replay")
    print("Recommendation replay enqueued.")


def publish_policies(s: Session):
    policies.publish(s.admin())


def _user_id(api: Api) -> str:
    payload = api.token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))["sub"]


def campus(s: Session):
    """Plan grants by SQL, then a zone and two events per instructor, two clubs and one board thread by API."""
    from infra import Docker

    hosts = {handle: _user_id(s.user(handle)) for handle in CAMPUS_HOSTS}
    script = "".join(GRANT.format(uid=uid, plan=CAMPUS_HOSTS[h], days=GRANT_DAYS) for h, uid in hosts.items())
    script += "".join(GRANT.format(uid=_user_id(s.user(h)), plan=plan, days=GRANT_DAYS) for h, plan in CLUB_OWNERS.items())
    Docker(mysql=s.args.mysql_container, ssh=s.args.ssh).sql("commercedb", "START TRANSACTION;\n" + script + "COMMIT;\n")

    def write(api, what, method, path, body):
        try:
            api.call(method, path, body, ok=(200, 201, 202, 204))
            print(f"  {what}: ok")
        except RuntimeError as e:
            print(f"  {what}: refused ({str(e)[:150]})")

    start = dt.datetime.now(dt.timezone.utc).replace(microsecond=0, second=0, minute=0) + dt.timedelta(days=2, hours=2)
    names = {u.email.split("@")[0]: u.name for u in s.w.users}
    for i, handle in enumerate(sorted(CAMPUS_HOSTS)):
        api = s.user(handle)
        write(api, f"zone {handle}", "PUT", "/api/v1/campus/zones/mine",
              {"title": f"Phòng của {names[handle]}", "subtitle": "Gặp giảng viên, hỏi bài và xem lịch học trực tiếp."})
        if rows_of(api.call("GET", "/api/v1/campus/events") or []):
            continue  # events have no natural key, so a second run adds none
        for n, title in enumerate(["Buổi hỏi đáp trực tiếp", "Làm bài kiểm tra cùng nhau"]):
            write(api, f"event {handle}", "POST", "/api/v1/campus/events",
                  {"title": title, "kind": ["lecture", "quiz", "meetup"][(i + n) % 3], "durationMinutes": 45,
                   "startsAt": (start + dt.timedelta(days=n * 3 + i)).isoformat().replace("+00:00", "Z")})
    for handle, title, subtitle, template in [("lan-pham", "Nhóm ôn JavaScript", "Cùng luyện bài tập mỗi tối.", "study"),
                                              ("yen-ly", "Góc trò chuyện", "Nói chuyện, chia sẻ mẹo học.", "lounge")]:
        write(s.user(handle), f"club {handle}", "POST", "/api/v1/campus/clubs",
              {"title": title, "subtitle": subtitle, "template": template, "privacy": "public"})
    api = s.user("hung-vo")
    host = _user_id(s.user("minh-tuan"))
    # the thread goes into a seeded host's zone: older zones on the database may be closed to this learner
    zones = [z for z in rows_of(api.call("GET", "/api/v1/campus/zones") or []) if z.get("ownerId") == host]
    if zones:
        write(api, "board thread", "POST", f"/api/v1/campus/places/zone/{zones[0]['id']}/threads",
              {"title": "Cách học đều mỗi ngày?",
               "body": "Mọi người thường dành bao nhiêu phút mỗi ngày cho khóa học? Mình đang thử 45 phút."})


STEPS = {"labs": publish_labs, "replay": replay, "policies": publish_policies, "campus": campus}


def run(args, w, password_file):
    session = Session(args, w, password_file)
    for step in args.steps:
        print(f"== {step}")
        STEPS[step](session)
