"""The E2E data set: a few fixed accounts and courses, written into an empty migrated database.

The row builders come from scripts/seed, so a schema change is fixed in one place.
"""
import datetime as dt
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "seed"))

import catalog  # noqa: E402
import commerce  # noqa: E402
import content_vi as vi  # noqa: E402
import learning  # noqa: E402
import media  # noqa: E402
import people  # noqa: E402
import seed  # noqa: E402
from ids import sid  # noqa: E402
from infra import Docker  # noqa: E402
from world import SEED_EMAIL_DOMAIN, Enrollment, Lesson, User, World  # noqa: E402

# handle, full name, kind, roles
PEOPLE = [
    ("admin", "Quản trị viên", "admin", ["LEARNER", "PLATFORM_ADMIN"]),
    ("toan.truong", "Trương Đức Toàn", "instructor", ["LEARNER", "INSTRUCTOR"]),
    ("nhung.vu", "Vũ Hồng Nhung", "instructor", ["LEARNER", "INSTRUCTOR"]),
    ("viet.le", "Lê Gia Việt", "learner", ["LEARNER"]),
]
# course key in content_vi -> owner
PUBLISHED = {"js-basic": "toan.truong", "html-css": "toan.truong", "react": "toan.truong",
             "python-basic": "toan.truong", "sql": "toan.truong"}
# waiting for approval: the journeys approve the first and reject then approve the second
WAITING = {"korean": "nhung.vu", "swift": "nhung.vu"}
ENROLLED = ("js-basic", "html-css")
COMPLETED_LESSONS = 1
LAB_ORDINAL = 4


def _users(w: World):
    for handle, name, kind, roles in PEOPLE:
        first, last = name.rsplit(" ", 1)[-1], name.split(" ")[0]
        w.users.append(User(id=sid("user", handle), email=f"{handle}@{SEED_EMAIL_DOMAIN}", name=name, first_name=first,
                            last_name=last, gender=0, kind=kind, roles=roles,
                            staff_role="PLATFORM_ADMIN" if kind == "admin" else None,
                            created_at=w.now - dt.timedelta(days=200)))


def _catalog(w: World):
    admin = w.by_kind("admin")[0]
    for key, name in vi.CATEGORIES:
        w.categories[key] = sid("category", key)
        w.store.add("learningdb", "category", id=w.categories[key], version=0,
                    **catalog._audit(w.now - dt.timedelta(days=200), admin.id), name=name)
    owners = {u.email.split("@")[0]: u for u in w.users}
    specs = {spec["key"]: spec for spec in vi.COURSES}
    for key, handle in [*PUBLISHED.items(), *WAITING.items()]:
        spec, live = specs[key], key in PUBLISHED
        created = w.now - dt.timedelta(days=160 if live else 20)
        course = catalog.Course(
            id=sid("course", key), key=key, title=spec["title"], category_id=w.categories[spec["cat"]],
            category_key=spec["cat"], instructor=owners[handle], price=float(spec["price"]), discounted=None,
            access=spec["access"], status="PUBLISHED" if live else "DRAFT",
            publish_status="PUBLISHED" if live else "WAITING_APPROVAL", created_at=created,
            published_at=created + dt.timedelta(days=5) if live else None)
        w.courses.append(course)
        catalog._course_rows(w, course, spec)


def _lab_lesson(w: World):
    """One LAB lesson in the first enrolled course; the lab test authors and publishes its exercise through the API."""
    course = next(c for c in w.courses if c.key == ENROLLED[0])
    rows = w.store.rows("learningdb", "lesson")
    last = next(r for r in rows if r["id"] == course.lessons[-1].id)
    lesson = Lesson(id=sid("lesson-row", course.id, "lab"), stable_id=sid("lesson", course.id, "lab"), title="Thực hành: in ra tổng",
                    type="LAB", duration=20, section_title=course.lessons[-1].section_title)
    course.lessons.append(lesson)
    w.store.add("learningdb", "lesson", **{**last, "id": lesson.id, "stable_id": lesson.stable_id, "title": lesson.title,
                                           "duration": lesson.duration, "order_index": last["order_index"] + 1,
                                           "lesson_type": LAB_ORDINAL, "is_preview": False})


def _learning(w: World):
    s = w.store
    learner = w.by_kind("learner")[0]
    for course in (c for c in w.courses if c.key in ENROLLED):
        enrolment = Enrollment(user=learner, course=course, at=w.now - dt.timedelta(days=10), source="ADMIN", order_id=None)
        learning._enrollment_rows(w, enrolment)
        next(r for r in s.rows("learningdb", "course") if r["id"] == course.id)["enrollment_count"] = 1
        progress_id = sid("course-progress", learner.id, course.id)
        for i, lesson in enumerate(course.lessons):
            done = i < COMPLETED_LESSONS
            s.add("learningdb", "learning_item_progress", id=sid("item-progress", progress_id, lesson.stable_id), version=0,
                  item_id=lesson.stable_id, is_completed=done, is_passed=done, score=None, course_progress_id=progress_id,
                  completed_at=w.now - dt.timedelta(days=9) if done else None)
        s.add("learningdb", "course_progress", id=progress_id, version=0, user_id=learner.id, course_id=course.id,
              is_completed=False, is_passed=False, avg_score=None, total_items=len(course.lessons),
              completed_items=COMPLETED_LESSONS, completion_time=None)


def _profiles_and_notifications(w: World):
    s = w.store
    for u in w.by_kind("learner"):
        s.add("userdb", "learner_profile", user_id=u.id, goal="SKILL_UP", level="BEGINNER", minutes_per_day=30,
              content_language="VI", personalization_consent=True, status="COMPLETED", updated_at=u.created_at,
              usage_analytics_consent=True)
        s.add("userdb", "learner_profile_category", user_id=u.id, category_id=next(iter(w.categories.values())))
        s.add("reportingdb", "analytics_consent", user_id=u.id, enabled=True, updated_at=u.created_at)
    for n, u in enumerate(w.users):
        nid = sid("notification", n)
        s.add("notificationdb", "notification", id=nid, title="Chào mừng đến với cinx", message="Tài khoản của bạn đã sẵn sàng.",
              type="COURSE_PUBLISHED", reference_id=None, action_url="/", metadata_json=None)
        s.add("notificationdb", "user_notification", id=sid("user-notification", n), user_id=u.id, notification_id=nid,
              is_read=False, sent_at=w.now - dt.timedelta(days=1))


def build(password: str = seed.DEFAULT_PASSWORD) -> World:
    plan = media.MediaPlan("http://localhost:9191/cinx")
    w = World(seed=1, now=dt.datetime.now(dt.timezone.utc).replace(tzinfo=None), media=plan, password=password)
    _users(w)
    people.rows(w)
    people.accounts(w)
    _catalog(w)
    _lab_lesson(w)
    catalog.sellable(w)
    commerce._subscriptions(w)
    _learning(w)
    _profiles_and_notifications(w)
    media.write_generated(w.media)  # sizes in the database come from the generated files
    return w


def apply(mysql_container: str):
    d = Docker(mysql=mysql_container)
    w = build()
    seed.check_schema(d, w)
    out = seed.write_sql(w)
    for db in seed.DATABASES:
        d.sql(db, (out / f"{db}.sql").read_text(encoding="utf-8"))
