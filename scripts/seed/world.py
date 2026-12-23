"""Shared state of one generation run: the RNG, the clock, the row store and the entities later steps refer to."""
import datetime as dt
import random
from dataclasses import dataclass, field

from media import MediaPlan
from sqlout import Store

SEED_EMAIL_DOMAIN = "seed.example.com"


@dataclass
class User:
    id: str
    email: str
    name: str
    first_name: str
    last_name: str
    gender: int  # Gender ordinal: MALE=0, FEMALE=1
    kind: str  # admin | staff | instructor | applicant | learner
    roles: list[str]
    created_at: dt.datetime
    avatar: object = None
    staff_role: str | None = None
    bio: str | None = None
    external: bool = False  # written by its own SQL, so an account that already exists is kept
    streak: int = 0
    application: str | None = None  # instructor application: PENDING or REJECTED


@dataclass
class Lesson:
    id: str
    stable_id: str
    title: str
    type: str  # VIDEO | ARTICLE | QUIZ | ASSIGNMENT
    duration: int  # minutes
    section_title: str
    video_seconds: int = 0
    questions: list = field(default_factory=list)  # quiz: [(question_id, type, [(option_id, text, correct)], explanation, text)]
    video_questions: list = field(default_factory=list)  # [(question_id, [option_ids], correct_option_id)]
    criteria: list = field(default_factory=list)  # assignment: [(criterion_id, max_points)]


@dataclass
class Course:
    id: str
    key: str
    title: str
    category_id: str
    category_key: str
    instructor: User
    price: float
    discounted: float | None
    access: str
    status: str
    publish_status: str | None
    created_at: dt.datetime
    published_at: dt.datetime | None
    lessons: list[Lesson] = field(default_factory=list)
    co_instructors: list[User] = field(default_factory=list)

    @property
    def effective_price(self) -> float:
        return self.discounted if self.discounted is not None else self.price

    @property
    def is_live(self) -> bool:
        return self.status == "PUBLISHED"


@dataclass
class Enrollment:
    user: User
    course: Course
    at: dt.datetime
    source: str  # PURCHASE | ADMIN
    order_id: str | None
    done_ratio: float = 0.0


class World:
    def __init__(self, seed: int, now: dt.datetime, media: MediaPlan, password: str):
        self.rng = random.Random(seed)
        self.now = now.replace(microsecond=0)
        self.media = media
        self.password = password
        self.store = Store()
        self.users: list[User] = []
        self.categories: dict[str, str] = {}
        self.courses: list[Course] = []
        self.enrollments: list[Enrollment] = []
        self.reviews: list[tuple] = []  # (review_id, user, course, rating, at)
        self.completed: list[tuple] = []  # (user, course, completed_at)
        self.passwords: dict[str, str] = {}  # per account; otherwise everyone gets `password`
        self.small = False  # few learners: each one gets a plan or a path

    def by_kind(self, *kinds) -> list[User]:
        return [u for u in self.users if u.kind in kinds]

    @property
    def live_courses(self) -> list[Course]:
        return [c for c in self.courses if c.is_live]

    def ago(self, max_days: float, min_days: float = 0.0) -> dt.datetime:
        seconds = self.rng.uniform(min_days * 86400, max_days * 86400)
        return self.now - dt.timedelta(seconds=int(seconds))

    def between(self, start: dt.datetime, end: dt.datetime) -> dt.datetime:
        end = min(end, self.now)
        if end <= start:
            return start
        return start + dt.timedelta(seconds=self.rng.randint(0, int((end - start).total_seconds())))
