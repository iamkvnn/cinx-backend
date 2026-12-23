"""Users: auth accounts (with their roles), userdb profiles and the projections of their roles."""
import datetime as dt
import hashlib
import pathlib
import uuid

import yaml

import content_vi as vi
from ids import sid
from media import avatar_svg
from sqlout import literal
from world import User, World

# the parameters of auth's Argon2PasswordHasher: argon2id, 19 MiB, 2 passes, 1 lane, 16-byte salt, 32-byte hash
ARGON2 = dict(time_cost=2, memory_cost=19 * 1024, parallelism=1, hash_len=32, salt_len=16)
PEOPLE = pathlib.Path(__file__).resolve().parent / "content" / "people.yaml"


def build(w: World, admin_email: str):
    """The sample instructors and learners of content/people.yaml, and one admin."""
    cfg = yaml.safe_load(PEOPLE.read_text(encoding="utf-8"))
    domain = cfg["email_domain"]
    # the admin's id has no seed prefix and its rows are inserted only when missing, so a reset never removes it
    admin_id = str(uuid.uuid5(uuid.NAMESPACE_URL, "cinx-seed-admin:" + admin_email.lower()))
    w.users.append(User(id=admin_id, email=admin_email, name="Quản trị viên", first_name="Quản trị", last_name="CINX",
                        gender=0, kind="admin", roles=["LEARNER", "PLATFORM_ADMIN"], staff_role="PLATFORM_ADMIN",
                        created_at=w.ago(220, 210), external=True))
    for kind, key, age in (("instructor", "instructors", (200, 180)), ("learner", "learners", (150, 110))):
        for p in cfg[key]:
            family, _, first = p["name"].partition(" ")
            roles = ["LEARNER", "INSTRUCTOR"] if kind == "instructor" else ["LEARNER"]
            w.users.append(User(id=sid("user", p["handle"]), email=f"{p['handle']}@{domain}", name=p["name"],
                                first_name=first, last_name=family, gender=p["gender"], kind=kind, roles=roles,
                                created_at=w.ago(*age), bio=p.get("bio"), streak=p.get("streak", 0),
                                application=p.get("application")))
    for u in w.users:
        if u.kind == "instructor":
            initials = "".join(part[0] for part in (u.first_name.split()[-1], u.last_name)).upper()
            u.avatar = w.media.svg(u.id, avatar_svg(initials, int(hashlib.md5(u.id.encode()).hexdigest()[:2], 16) * 360 // 256))


def friends(w: World):
    """Ten friendships and ten pending requests among the learners."""
    learners = w.by_kind("learner")
    s = w.store
    for i, sender in enumerate(learners):
        for step, status in ((1, "ACCEPTED"), (3, "PENDING")):
            receiver = learners[(i + step) % len(learners)]
            at = w.ago(60, 2)
            responded = at + dt.timedelta(hours=5) if status == "ACCEPTED" else None
            s.add("userdb", "friend_request", id=sid("friend-request", sender.id, receiver.id), version=0,
                  from_user_id=sender.id, to_user_id=receiver.id, status=status, created_at=at, responded_at=responded)
            if status == "ACCEPTED":
                low, high = sorted((sender.id, receiver.id))
                s.add("userdb", "friendship", user_low=low, user_high=high, created_at=responded)


def admin_sql(w: World, password: str) -> dict[str, list[str]]:
    """Creates the admin, or gives the role to the account that already has this email; its password is then kept."""
    admin = w.by_kind("admin")[0]
    email, name = literal(admin.email.lower()), literal(admin.name)
    owner = f"FROM authdb.account a WHERE a.email_normalized = {email}"
    at = literal(admin.created_at)
    return {
        "authdb": [
            "INSERT IGNORE INTO `account` (`id`, `email`, `email_normalized`, `display_name`, `password_hash`, `status`, "
            "`created_at`, `verified_at`, `updated_at`) VALUES "
            f"({literal(admin.id)}, {literal(admin.email)}, {email}, {name}, {literal(password_hashes(password, 1)[0])}, "
            f"'ACTIVE', {at}, {at}, {at});",
            *[f"INSERT IGNORE INTO `account_role` (`account_id`, `role_code`, `granted_at`) SELECT a.id, {literal(role)}, {at} {owner};"
              for role in admin.roles],
        ],
        "userdb": [
            "INSERT INTO `user` (`id`, `version`, `created_at`, `updated_at`, `created_by`, `updated_by`, `email`, `name`, "
            "`gender`, `is_instructor_verified`, `is_receive_push_notification`, `is_partnership_terminated`, `user_id`, "
            "`instructor_application_status`, `onboarding_idempotency_key`, `onboarding_request_fingerprint`) "
            f"SELECT CONCAT('admin-profile-', a.id), 0, {at}, {at}, a.id, a.id, a.email, a.display_name, 0, 0, 1, 0, a.id, "
            f"'NONE', CONCAT('admin-profile-', a.id), SHA2(a.id, 256) {owner} "
            "AND NOT EXISTS (SELECT 1 FROM userdb.`user` p WHERE p.user_id = a.id);",
        ],
    }


def password_hashes(password: str, count: int) -> list[str]:
    """PHC strings argon2id, each with its own salt, in the format Spring's Argon2PasswordEncoder checks."""
    try:
        from argon2 import PasswordHasher, Type
    except ImportError:
        raise SystemExit("argon2-cffi is missing: pip install argon2-cffi (the seed hashes passwords like auth does)")
    hasher = PasswordHasher(type=Type.ID, **ARGON2)
    return [hasher.hash(password) for _ in range(count)]


def accounts(w: World):
    """authdb rows: the CINX user id is the account id, the account is ACTIVE and verified, roles as granted today."""
    s = w.store
    users = [u for u in w.users if not u.external]
    if w.passwords:
        hashes = [password_hashes(w.passwords[u.email], 1)[0] for u in users]
    else:
        hashes = password_hashes(w.password, len(users))
    for u, password_hash in zip(users, hashes):
        s.add("authdb", "account", id=u.id, email=u.email, email_normalized=u.email.strip().lower(), display_name=u.name,
              password_hash=password_hash, status="ACTIVE", created_at=u.created_at, verified_at=u.created_at,
              updated_at=u.created_at)
    for u in users:
        for role in u.roles:
            s.add("authdb", "account_role", account_id=u.id, role_code=role, granted_at=u.created_at)


def rows(w: World):
    s = w.store
    for u in [u for u in w.users if not u.external]:
        verified = u.kind == "instructor"
        applied = u.kind in ("instructor", "applicant") or u.application is not None
        submitted = w.between(u.created_at, u.created_at + dt.timedelta(days=5)) if applied else None
        reviewed = submitted + dt.timedelta(days=w.rng.randint(1, 4)) if verified else None
        app_status = "APPROVED" if verified else ("PENDING" if u.kind == "applicant" and w.rng.random() < 0.6 else
                                                 "REJECTED" if u.kind == "applicant" else "NONE")
        if u.application:
            app_status = u.application
        if app_status == "REJECTED":
            reviewed = submitted + dt.timedelta(days=2)
            if reviewed > w.now:
                app_status, reviewed = "PENDING", None
        bio = None
        if verified:
            bio = w.rng.choice(vi.INSTRUCTOR_BIOS).format(years=w.rng.randint(4, 15), students=w.rng.choice([500, 1000, 2000, 5000]))
        bio = u.bio or bio
        cv = w.media.pdf(f"cv-{u.id}", f"HỒ SƠ XIN GIẢNG DẠY\n\n{u.name}\n{u.email}\n\nKinh nghiệm: trợ giảng câu lạc bộ, "
                         "hướng dẫn nhóm học tập.\nMong muốn: mở khóa học ngắn cho người mới.\n") if u.application else None
        s.add("userdb", "user", id=sid("profile", u.id), version=0, created_at=u.created_at, updated_at=u.created_at,
              created_by=u.id, updated_by=u.id, email=u.email, name=u.name, gender=u.gender,
              is_instructor_verified=verified, avatar_file_key=u.avatar.key if u.avatar else None,
              avatar_url=u.avatar.url if u.avatar else None,
              phone_number="09" + "".join(str(w.rng.randint(0, 9)) for _ in range(8)) if w.rng.random() < 0.6 else None,
              bio=bio, last_access_at=w.ago(20), instructor_verified_at=reviewed if verified else None,
              partnership_terminated_at=None, partnership_termination_reason_type=None,
              partnership_termination_reason_detail=None, is_receive_push_notification=w.rng.random() < 0.7,
              is_partnership_terminated=False, user_id=u.id,
              cv_file_key=cv.key if cv else None, cv_url=cv.url if cv else None, instructor_application_status=app_status,
              instructor_application_submitted_at=submitted, instructor_application_reviewed_at=reviewed,
              instructor_application_rejection_reason="Hồ sơ chưa có minh chứng kinh nghiệm giảng dạy." if app_status == "REJECTED" else None,
              onboarding_idempotency_key=sid("onboarding", u.id),
              onboarding_request_fingerprint=hashlib.sha256(u.id.encode()).hexdigest())

        s.add("reportingdb", "account_projection", user_id=u.id, status="ACTIVE",
              role="INSTRUCTOR" if verified else ("INSTRUCTOR_APPLICANT" if app_status == "PENDING" else "STUDENT"),
              roles_json="[" + ", ".join(u.roles) + "]", changed_at=None, updated_at=reviewed or u.created_at)
        s.add("commercedb", "commerce_identity_eligibility", user_id=u.id, account_status="ACTIVE", roles_json=u.roles,
              changed_at=reviewed or u.created_at, updated_at=reviewed or u.created_at)


def learner_profiles(w: World):
    """Onboarding answers; needs the categories, so it runs after the catalog."""
    s = w.store
    goals = ["CAREER_START", "SKILL_UP", "CERTIFICATE", "PERSONAL"]
    levels = ["BEGINNER", "BASIC", "ADVANCED"]
    for u in w.by_kind("learner", "applicant"):
        completed = w.rng.random() < 0.82
        usage = w.rng.random() < 0.92
        s.add("userdb", "learner_profile", user_id=u.id,
              goal=w.rng.choice(goals) if completed else None, level=w.rng.choice(levels) if completed else None,
              minutes_per_day=w.rng.choice([15, 30, 45, 60]) if completed else None,
              content_language=w.rng.choice(["VI", "VI", "VI", "BOTH"]) if completed else None,
              personalization_consent=completed, status="COMPLETED" if completed else "SKIPPED",
              updated_at=u.created_at + dt.timedelta(minutes=3), usage_analytics_consent=usage)
        if completed:
            for cat in w.rng.sample(sorted(w.categories), w.rng.randint(1, 3)):
                s.add("userdb", "learner_profile_category", user_id=u.id, category_id=w.categories[cat])
        s.add("reportingdb", "analytics_consent", user_id=u.id, enabled=usage, updated_at=u.created_at + dt.timedelta(minutes=3))
