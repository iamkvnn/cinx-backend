"""Learning activity: enrollments, progress, quizzes, assignments, reviews, Q&A, certificates and engagement.

Aggregates (progress, rating, enrollment and upvote counts) are computed from the rows written here, as the services do.
"""
import datetime as dt
from collections import defaultdict

import content_vi as vi
from catalog import json_compact
from ids import sid
from world import Course, Enrollment, Lesson, User, World

PASS_SCORE = 5.0


def _audit(at, by):
    return dict(created_at=at, updated_at=at, created_by=by, updated_by=by)


class Activity:
    """What each user did, collected for the engagement, notification and analytics steps."""

    def __init__(self):
        self.seconds = defaultdict(int)  # (user_id, course_id, date) -> active seconds
        self.last = {}  # (user_id, course_id, date) -> (at, item_id)
        self.xp = defaultdict(int)
        self.events = []  # (kind, user, at, data)

    def touch(self, user: User, course: Course, at: dt.datetime, seconds: int, item_id: str | None):
        key = (user.id, course.id, at.date())
        self.seconds[key] += seconds
        if key not in self.last or self.last[key][0] < at:
            self.last[key] = (at, item_id)


def build(w: World) -> Activity:
    act = Activity()
    course_rows = {r["id"]: r for r in w.store.rows("learningdb", "course")}
    for e in w.enrollments:
        _enrollment_rows(w, e)
        course_rows[e.course.id]["enrollment_count"] += 1
        _progress(w, e, act)
    _reviews(w, act, course_rows)
    _qna(w, act)
    _streaks_and_goals(w, act)
    _review_items(w)
    _learner_rows(w)
    _notes_paths_plans(w, act)
    _instructor_tools(w)
    return act


def _enrollment_rows(w: World, e: Enrollment):
    s = w.store
    u, c = e.user.id, e.course.id
    ent_id = f"{e.order_id}:{c}" if e.order_id else f"{u}:{c}"
    ref = e.order_id or ent_id
    s.add("learningdb", "course_entitlement", id=ent_id, user_id=u, course_id=c, granted_at=e.at, source_order_id=e.order_id)
    s.add("learningdb", "course_access_grant", id=f"grant:{e.source.lower()}:{ref}:{c}", user_id=u, course_id=c,
          source=e.source, source_reference=ref, valid_from=e.at, valid_until=None, status="ACTIVE")
    s.add("learningdb", "course_enrollment", id=f"enrollment:{u}:{c}", user_id=u, course_id=c, enrolled_at=e.at,
          access_source_at_enrollment=e.source, status="ACTIVE")
    s.add("learningdb", "course_enrollment_event", id=f"{u}:{c}", user_id=u, course_id=c)
    s.add("reportingdb", "enrollment_projection", id=f"{u}:{c}", user_id=u, course_id=c, granted_at=e.at)


def _progress(w: World, e: Enrollment, act: Activity):
    s = w.store
    user, course = e.user, e.course
    lessons = course.lessons
    roll = w.rng.random()
    target = 0 if roll < 0.15 else len(lessons) if roll > 0.78 else w.rng.randint(1, len(lessons) - 1)
    progress_id = sid("course-progress", user.id, course.id)
    at = e.at + dt.timedelta(minutes=w.rng.randint(5, 600))
    span = max(1.0, (w.now - at).total_seconds() / max(1, target))
    results = []
    stopped = False
    for i, lesson in enumerate(lessons):
        done, passed, score, completed_at = False, False, None, None
        if i < target and not stopped and at < w.now - dt.timedelta(hours=1):
            completed_at = at
            done, passed, score = _complete(w, e, lesson, at, act)
            if lesson.type == "QUIZ" and not passed and w.rng.random() < 0.5:
                stopped = True  # stuck after failing a quiz
            at = at + dt.timedelta(seconds=int(w.rng.uniform(0.2, 1.0) * span))
        elif i == target and lesson.type == "VIDEO" and at < w.now:
            _watch(w, user, lesson, at, partial=True)
        results.append((lesson, done, passed, score, completed_at))
        s.add("learningdb", "learning_item_progress", id=sid("item-progress", progress_id, lesson.stable_id), version=0,
              item_id=lesson.stable_id, is_completed=done, is_passed=passed, score=score,
              course_progress_id=progress_id, completed_at=completed_at)
    completed = [r for r in results if r[1]]
    total = len(lessons)
    is_completed = total > 0 and len(completed) == total
    is_passed = is_completed and all(r[2] for r in results)
    avg = sum((r[3] or 0.0) for r in completed) / len(completed) if completed else None
    completion_time = max(r[4] for r in completed) if is_completed else None
    s.add("learningdb", "course_progress", id=progress_id, version=0, user_id=user.id, course_id=course.id,
          is_completed=is_completed, is_passed=is_passed, avg_score=round(avg, 2) if avg is not None else None,
          total_items=total, completed_items=len(completed), completion_time=completion_time)
    e.done_ratio = len(completed) / total if total else 0
    if is_completed:
        w.completed.append((user, course, completion_time))
        act.events.append(("course_completed", user, completion_time, course))
        if course.price > 0 and w.rng.random() < 0.75:
            _certificate(w, user, course, completion_time, act)


def _complete(w: World, e: Enrollment, lesson: Lesson, at: dt.datetime, act: Activity):
    user, course = e.user, e.course
    if lesson.type == "LAB":
        return False, False, None  # only the lab runner can pass a lab
    act.events.append(("lesson_completed", user, at, (course, lesson)))
    if lesson.type == "VIDEO":
        _watch(w, user, lesson, at, partial=False)
        act.touch(user, course, at, lesson.video_seconds + w.rng.randint(10, 120), lesson.stable_id)
        act.xp[user.id] += 10
        return True, True, 10.0
    if lesson.type == "ARTICLE":
        act.touch(user, course, at, lesson.duration * 60, lesson.stable_id)
        act.xp[user.id] += 10
        return True, True, 10.0
    if lesson.type == "QUIZ":
        best = 0.0
        for attempt in range(3):
            start = at + dt.timedelta(minutes=attempt * 20)
            if attempt and start > w.now - dt.timedelta(minutes=20):
                break
            score = _quiz_session(w, user, course, lesson, start, act)
            best = max(best, score)
            if best >= PASS_SCORE or w.rng.random() < 0.5:
                break
        act.touch(user, course, at, 600, lesson.stable_id)
        act.xp[user.id] += 20 if best >= PASS_SCORE else 5
        return True, best >= PASS_SCORE, best
    score = _assignment(w, user, course, lesson, at, act)
    act.touch(user, course, at, 1800, lesson.stable_id)
    act.xp[user.id] += 30
    return True, score is not None and score >= PASS_SCORE, score


def _watch(w: World, user: User, lesson: Lesson, at: dt.datetime, partial: bool):
    s = w.store
    secs = lesson.video_seconds
    end = secs if not partial else w.rng.randint(1, max(2, secs - 1))
    s.add("learningdb", "video_lesson_tracking_history", id=sid("video-tracking", user.id, lesson.stable_id), version=0,
          user_id=user.id, video_lesson_id=lesson.stable_id, current_position=end, watched_ranges=json_compact([[0, end]]),
          last_tracking_time=at)
    if not partial:
        for qid, options, correct in lesson.video_questions:
            answer = correct if w.rng.random() < 0.8 else w.rng.choice(options)
            s.add("learningdb", "in_video_assessment_submission", id=sid("video-answer", user.id, qid), version=0,
                  user_id=user.id, submission_time=at, video_lesson_id=lesson.stable_id, video_assessment_id=qid,
                  user_answer=json_compact([answer]))


def _quiz_session(w: World, user, course, lesson, at, act) -> float:
    s = w.store
    session = sid("quiz-session", user.id, lesson.stable_id, at.isoformat())
    s.add("learningdb", "quiz_session", id=session, version=0, course_id=course.id, quiz_lesson_id=lesson.stable_id,
          user_id=user.id, start_time=at, end_time=at + dt.timedelta(minutes=10), status=1,  # SUBMITTED
          is_review_allowed=True, is_show_answers_on_review=True)
    skill = w.rng.uniform(0.45, 0.95)
    correct_count = 0
    for order, (qid, qtype, options, explanation, text) in enumerate(lesson.questions):
        right = sorted(o[0] for o in options if o[2])
        ok = w.rng.random() < skill
        answer = right if ok else [w.rng.choice([o[0] for o in options if not o[2]])]
        correct_count += ok
        s.add("learningdb", "quiz_session_question", id=sid("quiz-session-question", session, qid), version=0,
              quiz_session_id=session, question_id=qid, question_type=qtype, question_order=order, question_text=text,
              correct_answer=json_compact(right), user_answer=json_compact(sorted(answer)), scoring_method="ALL_OR_NOTHING",
              score=1.0 if ok else 0.0,
              options_snapshot=json_compact([{"id": o[0], "optionText": o[1], "side": None} for o in options]),
              explanation=explanation, ai_assisted=False)
    score = round(correct_count / max(1, len(lesson.questions)) * 10.0, 2)
    submitted = at + dt.timedelta(minutes=w.rng.randint(3, 9))
    s.add("learningdb", "quiz_session_submission", id=sid("quiz-submission", session), version=0, user_id=user.id,
          submission_time=submitted, quiz_session_id=session, total_correct_answers=correct_count, score=score)
    act.events.append(("quiz_submitted", user, submitted, (course, lesson)))
    return score


def _assignment(w: World, user, course, lesson, at, act) -> float | None:
    s = w.store
    sub = sid("assignment-submission", user.id, lesson.stable_id)
    grader = course.instructor
    graded_at = at + dt.timedelta(hours=w.rng.randint(4, 72))
    graded = w.rng.random() < 0.7 and graded_at < w.now
    graded_at = graded_at if graded else None
    points = []
    for cid, max_points in lesson.criteria:
        p = round(max_points * w.rng.uniform(0.45, 1.0) * 2) / 2
        points.append((cid, p))
    score = round(sum(p for _, p in points), 2) if graded else None
    s.add("learningdb", "assignment_submission", id=sub, version=0, user_id=user.id, submission_time=at,
          assignment_id=lesson.stable_id, content=w.rng.choice(vi.SUBMISSION_TEXTS), score=score,
          feedback=w.rng.choice(vi.FEEDBACK_TEXTS) if graded else None, graded_at=graded_at,
          graded_by=grader.id if graded else None, ai_assisted=False)
    sample = w.rng.randint(0, 4)
    doc = w.media.pdf(f"bai-nop-mau-{sample}", f"BÀI NỘP MẪU SỐ {sample + 1}\n\nHọc viên trình bày lời giải, các bước thực hiện "
                                             "và kết quả đạt được.\n\n1. Phân tích yêu cầu\n2. Cách làm\n3. Kết quả\n4. Tự đánh giá\n")
    s.add("learningdb", "assignment_submission_attachment", id=sid("submission-attachment", sub), version=0,
          attachment_url=doc.url, file_key=doc.key, file_name="bai-lam.pdf", file_type="application/pdf", file_size=doc.size,
          assignment_submission_id=sub)
    if graded:
        for cid, p in points:
            s.add("learningdb", "submission_criterion_score", id=sid("criterion-score", sub, cid), version=0,
                  submission_id=sub, criterion_id=cid, points=p)
        act.events.append(("graded", grader, graded_at, (course, user)))
    return score


def _certificate(w: World, user, course, completed_at, act):
    s = w.store
    rid = sid("certificate", user.id, course.id)
    requested = completed_at + dt.timedelta(hours=w.rng.randint(1, 48))
    roll = w.rng.random()
    status = "APPROVED" if roll < 0.7 else "PENDING" if roll < 0.9 else "REJECTED"
    if requested > w.now:
        return
    decided = requested + dt.timedelta(hours=w.rng.randint(2, 72))
    if decided > w.now:
        status = "PENDING"
    url = None
    if status == "APPROVED":
        url = w.media.pdf(f"chung-chi-{rid}", f"CHỨNG NHẬN HOÀN THÀNH\n\n{user.name}\n\nđã hoàn thành khoá học\n\n{course.title}\n\n"
                          f"Giảng viên: {course.instructor.name}\nNgày cấp: {decided:%d/%m/%Y}\nMã chứng chỉ: {rid[:13].upper()}\n").url
    s.add("learningdb", "certificate_request", id=rid, version=0, user_id=user.id, course_id=course.id, status=status,
          certificate_url=url, requested_at=requested, approved_at=decided if status == "APPROVED" else None,
          rejection_reason="Bài tập cuối khoá chưa đạt yêu cầu, bạn nộp lại nhé." if status == "REJECTED" else None,
          rejected_at=decided if status == "REJECTED" else None)
    act.events.append(("certificate_requested", user, requested, (course, rid)))
    if status == "APPROVED":
        act.events.append(("certificate_approved", user, decided, (course, rid, url)))
        act.events.append(("cert_decided", course.instructor, decided, (course, user)))


def _reviews(w: World, act: Activity, course_rows):
    s = w.store
    by_course = defaultdict(list)
    for e in w.enrollments:
        if e.done_ratio >= 0.3 and w.rng.random() < 0.45 and e.at + dt.timedelta(days=1) < w.now:
            rating = w.rng.choices([5, 4, 3, 2, 1], weights=[52, 30, 11, 5, 2])[0]
            at = w.between(e.at + dt.timedelta(days=1), w.now)
            rid = sid("review", e.user.id, e.course.id)
            s.add("learningdb", "review", id=rid, version=0, **_audit(at, e.user.id), user_id=e.user.id, course_id=e.course.id,
                  rating=float(rating), content=w.rng.choice(vi.REVIEW_TEXTS[rating]))
            w.reviews.append((rid, e.user, e.course, rating, at))
            by_course[e.course.id].append((rid, e.user, rating, at))
            act.events.append(("review", e.user, at, (e.course, rating)))
    for course in w.live_courses:
        reviews = by_course.get(course.id, [])
        row = course_rows[course.id]
        row["rating"] = round(sum(r[2] for r in reviews) / len(reviews), 2) if reviews else None
        row["rating_count"] = len(reviews)
        enrolled = [e.user for e in w.enrollments if e.course is course]
        for rid, author, rating, at in reviews:
            for liker in w.rng.sample(enrolled, min(len(enrolled), w.rng.randint(0, 4))):
                if liker.id != author.id:
                    s.add("learningdb", "review_reaction", id=sid("review-reaction", rid, liker.id), user_id=liker.id,
                          review_id=rid, liked=w.rng.random() < 0.9)
            reply_at = at + dt.timedelta(hours=w.rng.randint(2, 96))
            if w.rng.random() < 0.4 and reply_at < w.now:
                s.add("learningdb", "review_replies", id=sid("review-reply", rid), version=0,
                      **_audit(reply_at, course.instructor.id), review_id=rid, instructor_id=course.instructor.id,
                      content=w.rng.choice(vi.REVIEW_REPLIES["positive" if rating >= 4 else "critical"]))
                act.events.append(("review_replied", course.instructor, reply_at, (course, rid)))


def _qna(w: World, act: Activity):
    s = w.store
    for course in w.live_courses:
        enrolled = [e.user for e in w.enrollments if e.course is course]
        if len(enrolled) < 3:
            continue
        staff = [course.instructor] + course.co_instructors
        for qi in range(w.rng.randint(1, 3) if w.small else w.rng.randint(2, 7)):
            asker = w.rng.choice(enrolled)
            lesson = w.rng.choice(course.lessons)
            title, body = w.rng.choice(vi.QUESTION_TEMPLATES)
            topic = lesson.section_title.lower()
            qid = sid("question", course.id, qi)
            joined = next(e.at for e in w.enrollments if e.course is course and e.user is asker)
            q_at = w.between(joined, w.now)
            voters = [u for u in w.rng.sample(enrolled, min(len(enrolled), w.rng.randint(0, 6))) if u.id != asker.id]
            s.add("learningdb", "course_questions", id=qid, version=0, **_audit(q_at, asker.id), course_id=course.id,
                  lesson_id=lesson.stable_id, user_id=asker.id, title=title.format(topic=topic)[:255],
                  content=body.format(topic=topic), upvote_count=len(voters))
            for v in voters:
                s.add("learningdb", "question_upvotes", id=sid("question-upvote", qid, v.id), version=0, **_audit(q_at, v.id),
                      question_id=qid, user_id=v.id)
            act.events.append(("question", asker, q_at, (course, qid, title.format(topic=topic))))
            answers = []
            for ai in range(w.rng.randint(0, 4)):
                by_staff = ai == 0 and w.rng.random() < 0.65
                author = w.rng.choice(staff) if by_staff else w.rng.choice(enrolled)
                parent = answers[0] if answers and not by_staff and w.rng.random() < 0.3 else None
                aid = sid("answer", qid, ai)
                a_at = q_at + dt.timedelta(hours=w.rng.randint(1, 72) * (ai + 1))
                if a_at > w.now:
                    break
                avoters = [u for u in w.rng.sample(enrolled, min(len(enrolled), w.rng.randint(0, 5))) if u.id != author.id]
                s.add("learningdb", "course_answers", id=aid, version=0, **_audit(a_at, author.id), question_id=qid,
                      parent_answer_id=parent, user_id=author.id,
                      content=w.rng.choice(vi.INSTRUCTOR_ANSWERS if by_staff else vi.ANSWER_TEXTS),
                      is_instructor_answer=by_staff, upvote_count=len(avoters), depth=1 if parent else 0, ai_assisted=False)
                for v in avoters:
                    s.add("learningdb", "answer_upvotes", id=sid("answer-upvote", aid, v.id), version=0, **_audit(a_at, v.id),
                          answer_id=aid, user_id=v.id)
                if by_staff and w.rng.random() < 0.6 and a_at + dt.timedelta(hours=3) < w.now:
                    s.add("learningdb", "answer_helpful_marks", id=sid("helpful", aid, asker.id), version=0,
                          **_audit(a_at + dt.timedelta(hours=3), asker.id), answer_id=aid, user_id=asker.id)
                if author.id != asker.id:
                    act.events.append(("answer", asker, a_at, (course, qid, aid, parent is not None)))
                if by_staff:
                    act.events.append(("answered", author, a_at, (course, qid)))
                answers.append(aid)
    moderators = w.by_kind("learner")
    for i, (ref_table, rtype) in enumerate([("review", "REVIEW"), ("course_questions", "QUESTION"), ("course_answers", "ANSWER")]):
        rows = w.store.rows("learningdb", ref_table)
        if rows:
            ref = w.rng.choice(rows)["id"]
            reporter = w.rng.choice(moderators)
            at = w.ago(20)
            s.add("learningdb", "reports", id=sid("report", i), version=0, **_audit(at, reporter.id), reporter_id=reporter.id,
                  ref_id=ref, type=rtype, reason=vi.REPORT_REASONS[i])


def _streaks_and_goals(w: World, act: Activity):
    s = w.store
    learners = w.by_kind("learner", "applicant")
    owned = defaultdict(list)
    for e in w.enrollments:
        owned[e.user.id].append(e.course)
    today = w.now.date()
    for u in learners:
        # regular learners study a little every day on top of their lessons
        if owned[u.id] and (u.streak or w.rng.random() < 0.18):
            days = u.streak or w.rng.choice([3, 5, 8, 12, 21, 35, 60, 110])
            course = w.rng.choice(owned[u.id])
            if u.streak:  # the streak row keeps the whole run; daily logs start at the first enrolment
                first = min(e.at for e in w.enrollments if e.user is u)
                days = max(1, min(days, (today - first.date()).days + 1))
                course = min((e for e in w.enrollments if e.user is u), key=lambda e: e.at).course
            gap = 0 if u.streak or w.rng.random() < 0.7 else 1
            for d in range(days):
                at = dt.datetime.combine(today - dt.timedelta(days=d + gap), dt.time(w.rng.randint(1, 15), w.rng.randint(0, 59)))
                if at > w.now:
                    at = w.now - dt.timedelta(minutes=30)
                act.touch(u, course, at, w.rng.randint(300, 1500), course.lessons[0].stable_id)
                act.xp[u.id] += 5
    by_user_days = defaultdict(set)
    for (uid, cid, day), seconds in act.seconds.items():
        last_at, item = act.last[(uid, cid, day)]
        s.add("learningdb", "learning_activity_daily", id=sid("activity", uid, cid, day.isoformat()), version=0, user_id=uid,
              course_id=cid, activity_date=day, active_seconds=seconds, last_activity_at=last_at, last_item_id=item)
        by_user_days[uid].add(day)
    for u in learners:
        days = sorted(by_user_days.get(u.id, set()))
        if not days:
            continue
        highest = run = 1
        for a, b in zip(days, days[1:]):
            run = run + 1 if (b - a).days == 1 else 1
            highest = max(highest, run)
        current = 0
        if (today - days[-1]).days <= 1:
            current, d = 1, days[-1]
            while d - dt.timedelta(days=1) in by_user_days[u.id]:
                current += 1
                d -= dt.timedelta(days=1)
        s.add("learningdb", "user_streak", id=sid("streak", u.id), version=0, user_id=u.id, current_streak=max(current, u.streak),
              highest_streak=max(highest, u.streak), last_activity_date=days[-1])
        if (today - days[-1]).days <= 1:
            done_xp = w.rng.randint(0, 60)
            s.add("learningdb", "user_daily_goal", id=sid("goal", u.id, today.isoformat(), "XP"), version=0, user_id=u.id,
                  goal_type="XP", goal_key="XP", target_value=50, current_value=done_xp, target_item_id=None, goal_date=today,
                  is_completed=done_xp >= 50)
        if w.rng.random() < 0.4:
            palette = "snow" if highest >= 7 and w.rng.random() < 0.6 else "brown"
            head = "crown" if highest >= 100 else ("grad-cap" if w.rng.random() < 0.6 else None)
            face = "round-glasses" if highest >= 3 and w.rng.random() < 0.7 else None
            effect = "sparkle-trail" if highest >= 30 and w.rng.random() < 0.7 else None
            hold = "book" if w.rng.random() < 0.3 else None
            at = w.ago(30)
            s.add("learningdb", "owl_wardrobe", id=sid("wardrobe", u.id), version=0, **_audit(at, u.id), user_id=u.id,
                  palette=palette, head=head, face=face, effect=effect, hold=hold)
    for uid, xp in act.xp.items():
        s.add("learningdb", "user_experience", user_id=uid, xp=xp, updated_at=w.now - dt.timedelta(hours=w.rng.randint(1, 200)),
              version=0)


def _review_items(w: World):
    """A question a seeded quiz missed is due the next day, as ReviewService records it on submit."""
    s = w.store
    sessions = {r["id"]: r for r in s.rows("learningdb", "quiz_session")}
    missed = defaultdict(list)  # (user_id, question_id) -> the sessions that missed it
    for r in s.rows("learningdb", "quiz_session_question"):
        if r["score"] < 1.0:
            session = sessions[r["quiz_session_id"]]
            missed[(session["user_id"], r["question_id"])].append(session)
    for (uid, qid), found in missed.items():
        first = min(found, key=lambda x: x["end_time"])
        last = max(found, key=lambda x: x["end_time"])
        s.add("learningdb", "review_item", id=sid("review-item", uid, qid), version=0, user_id=uid, course_id=last["course_id"],
              lesson_id=last["quiz_lesson_id"], question_id=qid, box=1, due_on=last["end_time"].date() + dt.timedelta(days=1),
              status="ACTIVE", algorithm="LEITNER_V1", reason="QUIZ_MISSED", last_reviewed_at=None,
              created_at=first["end_time"], updated_at=last["end_time"])


def _learner_rows(w: World):
    """The instructor's learner list: the app fills it from events the seed never raises. Names are read on first view."""
    s = w.store
    progress = {(r["user_id"], r["course_id"]): r for r in s.rows("learningdb", "course_progress")}
    certificates = {(r["user_id"], r["course_id"]): r for r in s.rows("learningdb", "certificate_request")}
    seconds, last = defaultdict(int), {}
    for r in s.rows("learningdb", "learning_activity_daily"):
        key = (r["user_id"], r["course_id"])
        seconds[key] += r["active_seconds"]
        last[key] = max(last.get(key, r["last_activity_at"]), r["last_activity_at"])
    states = {"PENDING": "PENDING", "APPROVED": "ISSUED", "REJECTED": "REJECTED"}
    for e in w.enrollments:
        uid, cid = key = (e.user.id, e.course.id)
        done = progress[key]
        total = done["total_items"]
        certificate = certificates.get(key)
        s.add("learningdb", "course_learner_row", id=f"{cid}:{uid}", course_id=cid, user_id=uid, joined_at=e.at,
              progress_percent=int(done["completed_items"] * 100 / total + 0.5) if total else 0,
              completed_items=done["completed_items"], total_items=total, avg_score=done["avg_score"],
              last_activity_at=last.get(key), active_seconds=seconds.get(key, 0),
              certificate_state=states[certificate["status"]] if certificate else "NONE",
              certificate_request_id=certificate["id"] if certificate else None)


def _notes_paths_plans(w: World, act: Activity):
    s = w.store
    progress = {(r["user_id"], r["course_id"]): r for r in s.rows("learningdb", "course_progress")}
    items = defaultdict(dict)
    for r in s.rows("learningdb", "learning_item_progress"):
        items[r["course_progress_id"]][r["item_id"]] = r["is_completed"]
    by_user = defaultdict(list)
    for e in w.enrollments:
        by_user[e.user.id].append(e)
    for e in w.enrollments:
        if e.done_ratio > 0 and w.rng.random() < 0.2:
            for n in range(w.rng.randint(1, 3)):
                lesson = w.rng.choice(e.course.lessons)
                at = w.between(e.at, w.now)
                s.add("learningdb", "lesson_notes", id=sid("note", e.user.id, e.course.id, n), version=0, **_audit(at, e.user.id),
                      user_id=e.user.id, course_id=e.course.id, lesson_id=lesson.stable_id, content=w.rng.choice(vi.NOTE_TEXTS),
                      position_seconds=w.rng.randint(0, lesson.video_seconds) if lesson.type == "VIDEO" else None)
    for n, (uid, enrollments) in enumerate(by_user.items()):
        user = enrollments[0].user
        if user.kind not in ("learner", "applicant"):
            continue
        roll = w.rng.random()
        if w.small:
            roll = 0.0 if n % 2 == 0 else 0.2
        if roll < 0.15:
            picked = w.rng.sample(enrollments, min(2, len(enrollments)))
            pid = sid("learning-path", uid)
            created = max(e.at for e in picked)
            path_items = []
            for e in picked:
                pr = progress[(uid, e.course.id)]
                for lesson in e.course.lessons[:5]:
                    path_items.append((e.course, lesson, items[pr["id"]].get(lesson.stable_id, False)))
            done = sum(1 for *_x, d in path_items if d)
            s.add("learningdb", "user_learning_path", id=pid, version=0, user_id=uid,
                  title=f"Lộ trình {picked[0].course.title}"[:255],
                  description="Lộ trình gợi ý từ trợ lý học tập dựa trên mục tiêu của bạn.", status="ACTIVE",
                  current_progress=round(done / len(path_items) * 100, 2), total_items=len(path_items), completed_items=done,
                  idempotency_key=None, request_fingerprint=None, created_at=created, completed_at=None, dropped_at=None)
            for i, (course, lesson, d) in enumerate(path_items):
                s.add("learningdb", "learning_path_item", id=sid("path-item", pid, i), version=0, learning_path_id=pid,
                      course_id=course.id, lesson_id=lesson.stable_id, order_index=i, is_suggested=i % 4 == 3, is_completed=d)
        elif roll < 0.27:
            plan = sid("study-plan", uid)
            start = (w.now - dt.timedelta(days=w.rng.randint(3, 40))).date()
            at = dt.datetime.combine(start, dt.time(20, 0))
            s.add("learningdb", "study_plan", id=plan, version=0, **_audit(at, uid), user_id=uid, source="COURSES", path_id=None,
                  minutes_per_day=w.rng.choice([15, 30, 45, 60]), free_days=w.rng.choice(["1111100", "1010101", "1111111", "0111110"]),
                  start_date=start, baseline_finish_date=start + dt.timedelta(days=w.rng.randint(30, 90)))
            for i, e in enumerate(enrollments[:3]):
                s.add("learningdb", "study_plan_course", plan_id=plan, sort_order=i, course_id=e.course.id)
            act.events.append(("study_plan_set", user, at, None))
        if w.rng.random() < 0.3:
            s.add("learningdb", "study_reminder_preference", user_id=uid, enabled=w.rng.random() < 0.85,
                  reminder_hour=w.rng.choice([7, 12, 19, 20, 21]), updated_at=w.ago(60))
        if w.rng.random() < 0.25:
            for d in range(1, w.rng.randint(2, 6)):
                day = (w.now - dt.timedelta(days=d)).date()
                reason = w.rng.choice(["STREAK_AT_RISK", "DAILY_GOAL_PENDING", "INACTIVE"])
                at = dt.datetime.combine(day, dt.time(12, 0))
                s.add("learningdb", "study_reminder_log", id=sid("reminder", uid, day.isoformat()), user_id=uid,
                      reminder_date=day, reason=reason, written_by="TEMPLATE", created_at=at)
                act.events.append(("reminder", user, at, reason))


def _instructor_tools(w: World):
    s = w.store
    for u in w.by_kind("instructor"):
        for i, (kind, text) in enumerate(w.rng.sample(vi.COMMENT_TEMPLATES, w.rng.randint(1, 4))):
            at = w.ago(90)
            s.add("learningdb", "instructor_comment_template", id=sid("comment-template", u.id, i), version=0, **_audit(at, u.id),
                  instructor_id=u.id, kind=kind, content=text)


def instructor_activity(w: World, act: Activity):
    """The instructor inbox's "Đã xử lý" log, from the grading, replies and approvals above."""
    kinds = {"graded": ("GRADING", "GRADED", "Đã chấm bài của {who}"),
             "review_replied": ("REVIEWS", "REVIEW_REPLIED", "Đã trả lời đánh giá"),
             "answered": ("QUESTIONS", "ANSWERED", "Đã trả lời câu hỏi"),
             "cert_decided": ("CERTIFICATES", "CERTIFICATE_APPROVED", "Đã duyệt chứng chỉ cho {who}")}
    for n, (kind, user, at, data) in enumerate(act.events):
        if kind not in kinds:
            continue
        course = data[0]
        inbox, action, summary = kinds[kind]
        who = data[1].name if isinstance(data[1], User) else ""
        w.store.add("learningdb", "instructor_activity", id=sid("instructor-activity", n), version=0, instructor_id=user.id,
                    course_id=course.id, kind=inbox, action=action, target_id=None, item_count=1,
                    summary=summary.format(who=who)[:255], created_at=at)
