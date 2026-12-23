"""Talks to the containers. Credentials are read inside each container from its own environment, never here."""
from __future__ import annotations

import shlex
import subprocess

from world import SEED_EMAIL_DOMAIN

PREFIXES = ("c1c1", "5eed")  # this seed, and the earlier local seed still on some databases
ACCOUNT_DOMAINS = ("cinx-sample.example", SEED_EMAIL_DOMAIN)
# content of a seed course made through the app or the API has plain ids, so it is found through these two lists
COURSES = "learningdb.seed_reset_course"
LESSONS = "learningdb.seed_reset_lesson"
LESSON_COLUMNS = {"lesson_id", "quiz_lesson_id", "video_lesson_id", "assignment_lesson_id", "assignment_id"}


def _seed(*cols: str) -> str:
    parts = [f"`{c}` LIKE '{p}%'" for c in cols for p in PREFIXES]
    parts += [f"`{c}` IN (SELECT id FROM {COURSES})" for c in cols if c == "course_id"]
    parts += [f"`{c}` IN (SELECT id FROM {LESSONS})" for c in cols if c in LESSON_COLUMNS]
    return " OR ".join(parts)


def _in(col: str, table: str, *owner_cols: str) -> str:
    return f"`{col}` IN (SELECT id FROM `{table}` WHERE {_seed(*owner_cols)})"


def helper_tables_sql() -> str:
    owned = " OR ".join(f"`{c}` LIKE '{p}%'" for c in ("id", "instructor_id") for p in PREFIXES)
    return (f"DROP TABLE IF EXISTS {COURSES}, {LESSONS};\n"
            f"CREATE TABLE {COURSES} AS SELECT id FROM learningdb.course WHERE {owned};\n"
            f"CREATE TABLE {LESSONS} AS SELECT l.stable_id AS id FROM learningdb.lesson l JOIN learningdb.section s "
            f"ON l.section_id = s.id WHERE s.course_id IN (SELECT id FROM {COURSES});\n")


def real_users_sql() -> str:
    """How many enrollments and order lines of people outside the seed sit on seed courses: a reset removes them."""
    outsider = " AND ".join(f"user_id NOT LIKE '{p}%'" for p in PREFIXES)
    return (helper_tables_sql()
            + f"SELECT (SELECT COUNT(*) FROM learningdb.course_enrollment WHERE course_id IN (SELECT id FROM {COURSES}) "
            f"AND {outsider}) + (SELECT COUNT(*) FROM commercedb.commerce_order_item i JOIN commercedb.commerce_order o "
            f"ON o.id = i.order_id WHERE i.course_id IN (SELECT id FROM {COURSES}) AND "
            + " AND ".join(f"o.user_id NOT LIKE '{p}%'" for p in PREFIXES) + ");\n"
            + f"DROP TABLE {COURSES}, {LESSONS};\n")


# Per database, children before parents. A row goes when it is the seed's own (its id carries the prefix) or belongs to
# a seed user or seed course, so rows the app wrote while someone clicked through the seeded accounts go too.
RESET = {
    "learningdb": [
        ("daily_quiz_option", _seed("question_id")), ("daily_quiz_question", _seed("id")),
        ("featured_learning_path_outcome", _seed("path_id")), ("featured_learning_path_course", _seed("path_id", "course_id")),
        ("featured_learning_path", _seed("id")), ("featured_review", _seed("id", "review_id")),
        ("featured_course", _seed("id", "course_id")),
        ("study_plan_course", _in("plan_id", "study_plan", "user_id")), ("study_plan_day_off", _in("plan_id", "study_plan", "user_id")),
        ("study_plan", _seed("user_id")), ("study_reminder_log", _seed("user_id")), ("study_reminder_preference", _seed("user_id")),
        ("learning_path_item", _in("learning_path_id", "user_learning_path", "user_id")), ("user_learning_path", _seed("user_id")),
        ("lesson_notes", _seed("user_id", "course_id")),
        ("instructor_activity", _seed("instructor_id", "course_id")), ("instructor_comment_template", _seed("instructor_id")),
        ("owl_wardrobe", _seed("user_id")), ("owl_skin_grant", _seed("user_id")), ("user_experience", _seed("user_id")),
        ("user_streak", _seed("user_id")), ("user_daily_goal", _seed("user_id")), ("learning_activity_daily", _seed("user_id", "course_id")),
        ("review_attempt", _seed("user_id")), ("review_item", _seed("user_id", "course_id")),
        ("course_learner_row", _seed("user_id", "course_id")),
        ("reports", _seed("id", "reporter_id")),
        ("answer_helpful_marks", _seed("id", "user_id")), ("answer_upvotes", _seed("id", "user_id")),
        ("question_upvotes", _seed("id", "user_id")),
        ("course_answers", f"{_seed('user_id')} OR {_in('question_id', 'course_questions', 'course_id', 'user_id')}"),
        ("course_questions", _seed("user_id", "course_id")),
        ("review_replies", f"{_seed('instructor_id')} OR {_in('review_id', 'review', 'user_id', 'course_id')}"),
        ("review_reaction", f"{_seed('user_id')} OR {_in('review_id', 'review', 'user_id', 'course_id')}"),
        ("review", _seed("user_id", "course_id")), ("certificate_request", _seed("user_id", "course_id")),
        ("submission_criterion_score", _in("submission_id", "assignment_submission", "user_id", "assignment_id")),
        ("submission_grade_adjustment", _in("submission_id", "assignment_submission", "user_id", "assignment_id")),
        ("submission_line_comment", _in("submission_id", "assignment_submission", "user_id", "assignment_id")),
        ("assignment_submission_attachment", _in("assignment_submission_id", "assignment_submission", "user_id", "assignment_id")),
        ("assignment_submission", _seed("user_id", "assignment_id")),
        ("quiz_score_history", _in("quiz_session_id", "quiz_session", "user_id", "course_id")),
        ("quiz_session_submission", _in("quiz_session_id", "quiz_session", "user_id", "course_id")),
        ("quiz_session_question", _in("quiz_session_id", "quiz_session", "user_id", "course_id")),
        ("quiz_session", _seed("user_id", "course_id")),
        ("in_video_assessment_submission", _seed("user_id", "video_lesson_id")),
        ("video_lesson_tracking_history", _seed("user_id", "video_lesson_id")),
        ("learning_item_progress", _in("course_progress_id", "course_progress", "user_id", "course_id")),
        ("course_progress", _seed("user_id", "course_id")),
        ("learning_user_feature_entitlement", _seed("user_id")), ("learning_user_entitlement_projection", _seed("user_id")),
        ("course_enrollment_event", _seed("user_id", "course_id")), ("course_enrollment", _seed("user_id", "course_id")),
        ("course_access_grant", _seed("user_id", "course_id")), ("course_entitlement", _seed("user_id", "course_id")),
        ("assignment_criterion", _seed("id", "assignment_id")), ("assignment_attachment", _seed("id", "assignment_lesson_id")),
        ("assignment_lesson", _seed("lesson_id")),
        ("quiz_option", _seed("id")), ("quiz_question", _seed("id", "quiz_lesson_id")), ("quiz_lesson", _seed("lesson_id")),
        ("video_option", _seed("id")), ("video_question", _seed("id", "lesson_id")),
        ("subtitle_job", _seed("video_lesson_id")), ("subtitle_track", _seed("id", "video_lesson_id")),
        ("article_lesson", _seed("lesson_id")), ("video_lesson", _seed("lesson_id")), ("lesson_prerequisite_ids", _seed("lesson_id")),
        ("lesson", f"{_seed('id')} OR {_in('section_id', 'section', 'course_id')}"),
        ("section", _seed("id", "course_id")),
        ("course_review_note", _seed("id", "course_id")), ("reject_course_reason", _seed("id", "course_id")),
        ("course_certificate_conditions", _seed("id", "course_id")),
        ("course_instructor_membership", _seed("id", "course_id", "instructor_id")), ("course_access_policy", _seed("course_id")),
        ("course_image", _seed("id", "course_id")), ("course_draft_outcome", _seed("course_draft_id")),
        ("course_draft", _seed("id", "course_id")), ("course_outcome", _seed("course_id")),
        ("course", _seed("id", "instructor_id")),
        ("category", f"({_seed('id')}) AND id NOT IN (SELECT category_id FROM course WHERE category_id IS NOT NULL)"),
    ],
    "commercedb": [
        ("first_purchase_voucher_claim", _seed("user_id")),
        ("voucher_redemption", f"{_seed('id', 'user_id', 'voucher_id')} OR {_in('order_id', 'commerce_order', 'user_id')}"),
        ("payment", _in("order_id", "commerce_order", "user_id")), ("payment_attempt", _in("order_id", "commerce_order", "user_id")),
        ("commerce_order_item", f"{_seed('course_id')} OR {_in('order_id', 'commerce_order', 'user_id')}"),
        ("commerce_order", _seed("user_id")),
        ("voucher", _seed("id")),
        ("cart_item", _seed("user_id", "course_id")), ("wishlist_item", _seed("user_id", "course_id")),
        ("current_subject_subscription", _in("subject_id", "subscription_subject", "subject_reference")),
        ("commerce_subscription", _in("subject_id", "subscription_subject", "subject_reference")),
        ("subscription_command", _in("subject_id", "subscription_subject", "subject_reference")),
        ("subscription_subject", _seed("subject_reference")),
        ("commerce_identity_eligibility", _seed("user_id")), ("sellable_course", _seed("course_id", "instructor_id")),
    ],
    "userdb": [
        ("learner_profile_category", _seed("user_id")), ("learner_profile", _seed("user_id")),
        ("policy_acceptance", _seed("user_id")), ("user", _seed("user_id")),
        ("friendship", _seed("user_low", "user_high")), ("friend_request", _seed("from_user_id", "to_user_id")),
    ],
    # account_role, sessions, codes and TOTP rows go with the account (ON DELETE CASCADE). An account at the seed domain
    # goes even when its id is not the seed's, so a sign-up with a seed address cannot block the seed.
    "authdb": [
        ("authorization_audit", _seed("target_user_id")),
        ("account", None),  # filled in by reset_sql: seed ids, and sample-domain accounts that are not admins
    ],
    "notificationdb": [
        # the app's own notifications to seed users have plain ids: remember them before their recipient rows go
        ("__keep", "CREATE TEMPORARY TABLE seed_notification AS SELECT DISTINCT notification_id AS id FROM user_notification "
                   f"WHERE {_seed('user_id', 'notification_id')}"),
        ("user_notification", _seed("user_id", "notification_id")),
        ("notification", "id IN (SELECT id FROM seed_notification) AND id NOT IN "
                         "(SELECT notification_id FROM user_notification WHERE notification_id IS NOT NULL)"),
        ("notification_entitlement_feature_projection", _seed("user_id")),
        ("notification_entitlement_projection", _seed("user_id")), ("user_device_token", _seed("user_id")),
    ],
    "reportingdb": [
        ("product_event", _seed("user_id")), ("analytics_consent", _seed("user_id")),
        ("reporting_entitlement_feature_projection", _seed("user_id")), ("reporting_entitlement_projection", _seed("user_id")),
        ("enrollment_projection", _seed("user_id", "course_id")), ("order_projection", _seed("user_id")),
        ("order_line_projection", _seed("order_id", "course_id")), ("course_title_projection", _seed("course_id")),
        ("account_projection", _seed("user_id")),
    ],
}


def _admin_safe_domains() -> str:
    domains = " OR ".join(f"`email_normalized` LIKE '%@{d}'" for d in ACCOUNT_DOMAINS)
    return f"({domains}) AND id NOT IN (SELECT account_id FROM account_role WHERE role_code = 'PLATFORM_ADMIN')"


def reset_sql(databases) -> str:
    """One script for every database: the helper lists are read before the courses they come from are deleted."""
    lines = ["SET NAMES utf8mb4;", helper_tables_sql(), "START TRANSACTION;"]  # a refused delete removes nothing
    for db in databases:
        lines.append(f"USE {db};")
        for table, where in RESET[db]:
            if table == "account":
                where = f"{_seed('id')} OR ({_admin_safe_domains()})"
            lines.append(f"{where};" if table == "__keep" else f"DELETE FROM `{table}` WHERE {where};")
    lines.append("DELETE FROM learningdb.outbox_message WHERE event_id LIKE 'seed:%';")
    lines += ["COMMIT;", f"DROP TABLE {COURSES}, {LESSONS};"]
    return "\n".join(lines) + "\n"


class Docker:
    """The containers of this machine, or of `ssh` (user@host) for a remote target."""

    def __init__(self, mysql="mysql", minio="cinx-minio", ssh: str | None = None):
        self.mysql, self.minio, self.ssh = mysql, minio, ssh

    def _run(self, command: list[str], script: str | None = None):
        if self.ssh:
            command = ["ssh", "-o", "BatchMode=yes", self.ssh, shlex.join(command)]
        return subprocess.run(command, input=script, capture_output=True, text=True, encoding="utf-8")

    def running(self) -> set[str]:
        out = self._run(["docker", "ps", "--format", "{{.Names}}"])
        if out.returncode != 0:
            raise SystemExit("docker is not available: " + out.stderr.strip())
        return set(out.stdout.split())

    def sql(self, db: str, script: str) -> str:
        out = self._run(["docker", "exec", "-i", self.mysql, "sh", "-c",
                         f'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 -N -B {db}'], script)
        if out.returncode != 0:
            raise SystemExit(f"mysql {db} failed: {out.stderr.strip()[:2000]}")
        return out.stdout

    def columns(self, databases) -> dict[tuple[str, str], dict[str, bool]]:
        """(db, table) -> {column: required}, where required means NOT NULL with no default and not generated."""
        names = ",".join(f"'{d}'" for d in databases)
        rows = self.sql("information_schema",
                        "SELECT table_schema, table_name, column_name, is_nullable, column_default IS NULL, extra "
                        f"FROM columns WHERE table_schema IN ({names});")
        out: dict = {}
        for line in rows.splitlines():
            db, table, col, nullable, no_default, extra = (line.split("\t") + [""])[:6]
            required = nullable == "NO" and no_default == "1" and "auto_increment" not in extra and "GENERATED" not in extra.upper()
            out.setdefault((db, table), {})[col] = required
        return out
