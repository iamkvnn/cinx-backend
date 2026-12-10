"""Users: auth accounts (with their roles), userdb profiles and the projections of their roles."""
import datetime as dt
import hashlib
import unicodedata

import content_vi as vi
from ids import sid
from media import avatar_svg
from world import SEED_EMAIL_DOMAIN, User, World

# the parameters of auth's Argon2PasswordHasher: argon2id, 19 MiB, 2 passes, 1 lane, 16-byte salt, 32-byte hash
ARGON2 = dict(time_cost=2, memory_cost=19 * 1024, parallelism=1, hash_len=32, salt_len=16)
COUNTS = {"instructor": 30, "applicant": 5, "learner": 260}


def ascii_slug(text: str) -> str:
    text = text.replace("đ", "d").replace("Đ", "D")
    text = unicodedata.normalize("NFKD", text).encode("ascii", "ignore").decode()
    return "".join(ch for ch in text.lower() if ch.isalnum() or ch == " ").strip().replace(" ", ".")


def _person(w: World, used: set[str]) -> tuple[str, str, str, int, str]:
    while True:
        gender = w.rng.randint(0, 1)
        family = w.rng.choice(vi.FAMILY_NAMES)
        middle = w.rng.choice(vi.MIDDLE_MALE if gender == 0 else vi.MIDDLE_FEMALE)
        given = w.rng.choice(vi.GIVEN_MALE if gender == 0 else vi.GIVEN_FEMALE)
        handle = ascii_slug(f"{given} {family}")
        n = 1
        while f"{handle}{n if n > 1 else ''}" in used:
            n += 1
        handle = f"{handle}{n if n > 1 else ''}"
        used.add(handle)
        return f"{family} {middle} {given}", f"{middle} {given}", family, gender, handle


def build(w: World):
    used: set[str] = set()
    for role, title, handle in vi.STAFF:
        used.add(handle)
        kind = "admin" if role == "PLATFORM_ADMIN" else "staff"
        w.users.append(User(id=sid("user", handle), email=f"{handle}@{SEED_EMAIL_DOMAIN}", name=title, first_name=title,
                            last_name="CINX", gender=0, kind=kind, roles=["LEARNER", role], staff_role=role,
                            created_at=w.ago(200, 190)))
    for kind, count in COUNTS.items():
        for _ in range(count):
            full, first, last, gender, handle = _person(w, used)
            created = w.ago(180, 120) if kind == "instructor" else w.ago(178, 1)
            roles = ["LEARNER", "INSTRUCTOR"] if kind == "instructor" else ["LEARNER"]
            w.users.append(User(id=sid("user", handle), email=f"{handle}@{SEED_EMAIL_DOMAIN}", name=full, first_name=first,
                                last_name=last, gender=gender, kind=kind, roles=roles, created_at=created))
    for u in w.users:
        if u.kind in ("instructor", "admin") or w.rng.random() < 0.45:
            initials = "".join(part[0] for part in (u.first_name.split()[-1], u.last_name)).upper()
            u.avatar = w.media.svg(u.id, avatar_svg(initials, int(hashlib.md5(u.id.encode()).hexdigest()[:2], 16) * 360 // 256))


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
    for u, password_hash in zip(w.users, password_hashes(w.password, len(w.users))):
        s.add("authdb", "account", id=u.id, email=u.email, email_normalized=u.email.strip().lower(), display_name=u.name,
              password_hash=password_hash, status="ACTIVE", created_at=u.created_at, verified_at=u.created_at,
              updated_at=u.created_at)
    for u in w.users:
        for role in u.roles:
            s.add("authdb", "account_role", account_id=u.id, role_code=role, granted_at=u.created_at)


def rows(w: World):
    s = w.store
    for u in w.users:
        verified = u.kind == "instructor"
        applied = u.kind in ("instructor", "applicant")
        submitted = w.between(u.created_at, u.created_at + dt.timedelta(days=5)) if applied else None
        reviewed = submitted + dt.timedelta(days=w.rng.randint(1, 4)) if verified else None
        app_status = "APPROVED" if verified else ("PENDING" if u.kind == "applicant" and w.rng.random() < 0.6 else
                                                 "REJECTED" if u.kind == "applicant" else "NONE")
        if app_status == "REJECTED":
            reviewed = submitted + dt.timedelta(days=2)
            if reviewed > w.now:
                app_status, reviewed = "PENDING", None
        bio = None
        if verified:
            bio = w.rng.choice(vi.INSTRUCTOR_BIOS).format(years=w.rng.randint(4, 15), students=w.rng.choice([500, 1000, 2000, 5000]))
        s.add("userdb", "user", id=sid("profile", u.id), version=0, created_at=u.created_at, updated_at=u.created_at,
              created_by=u.id, updated_by=u.id, email=u.email, name=u.name, gender=u.gender,
              is_instructor_verified=verified, avatar_file_key=u.avatar.key if u.avatar else None,
              avatar_url=u.avatar.url if u.avatar else None,
              phone_number="09" + "".join(str(w.rng.randint(0, 9)) for _ in range(8)) if w.rng.random() < 0.6 else None,
              bio=bio, last_access_at=w.ago(20), instructor_verified_at=reviewed if verified else None,
              partnership_terminated_at=None, partnership_termination_reason_type=None,
              partnership_termination_reason_detail=None, is_receive_push_notification=w.rng.random() < 0.7,
              is_partnership_terminated=False, user_id=u.id,
              cv_file_key=None, cv_url=None, instructor_application_status=app_status,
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
