"""Catalog: categories, courses with drafts, curriculum, lesson content, quizzes, subtitles and access policies."""
import datetime as dt
import json
import math

import content_vi as vi
from ids import sid
from quiz_bank_vi import QUIZ_BY_COURSE
from world import Course, Lesson, World

LESSON_TYPE_ORDINAL = {"VIDEO": 0, "ARTICLE": 1, "QUIZ": 2, "ASSIGNMENT": 3}
WAITING = {"swift", "korean", "accounting"}
REJECTED = {"kotlin", "email-mkt"}
DRAFT = {"design-system", "leadership", "critical"}
SUBSCRIPTION_FEATURE = "learning.subscription-catalog.access"


def _audit(at, by):
    return dict(created_at=at, updated_at=at, created_by=by, updated_by=by)


def _discount_rate(price, discounted):
    if not price or discounted is None:
        return 0
    return int((price - discounted) * 100 // price)


def build(w: World):
    s = w.store
    admin = w.by_kind("admin")[0]
    for i, (key, name) in enumerate(vi.CATEGORIES):
        cid = sid("category", key)
        w.categories[key] = cid
        s.add("learningdb", "category", id=cid, version=0, **_audit(w.now - dt.timedelta(days=200), admin.id), name=name)

    instructors = w.by_kind("instructor")
    for i, spec in enumerate(vi.COURSES):
        owner = instructors[i % len(instructors)]
        key = spec["key"]
        if key in WAITING:
            status, publish_status = "DRAFT", "WAITING_APPROVAL"
        elif key in REJECTED:
            status, publish_status = "DRAFT", "REJECTED"
        elif key in DRAFT:
            status, publish_status = "DRAFT", None
        else:
            status, publish_status = "PUBLISHED", "PUBLISHED"
        created = w.between(owner.created_at + dt.timedelta(days=7), w.now - dt.timedelta(days=150)) if status == "PUBLISHED" \
            else w.ago(40, 5)
        published = created + dt.timedelta(days=w.rng.randint(3, 12)) if status == "PUBLISHED" else None
        course = Course(id=sid("course", key), key=key, title=spec["title"], category_id=w.categories[spec["cat"]],
                        category_key=spec["cat"], instructor=owner, price=float(spec["price"]),
                        discounted=float(spec["discounted"]) if spec["discounted"] else None, access=spec["access"],
                        status=status, publish_status=publish_status, created_at=created, published_at=published)
        w.courses.append(course)
        _course_rows(w, course, spec)


def _course_rows(w: World, c: Course, spec: dict):
    s = w.store
    owner = c.instructor.id
    updated = c.published_at or c.created_at
    promo = w.media.video(len(w.courses))
    curriculum = _curriculum(w, c, spec)
    total_minutes = sum(lesson.duration for lesson in c.lessons)
    s.add("learningdb", "course", id=c.id, version=0, **_audit(c.created_at, owner) | {"updated_at": updated},
          title=c.title, description=spec["desc"], duration=total_minutes, price=c.price, discounted_price=c.discounted,
          discount_rate=_discount_rate(c.price, c.discounted), rating=None, enrollment_count=0, is_in_subscription=False,
          instructor_id=owner, has_certificate=c.status == "PUBLISHED" and c.price > 0,
          certificate_title=f"Chứng nhận hoàn thành: {c.title}" if c.price > 0 else None, status=c.status,
          publish_status=c.publish_status, category_id=c.category_id, access_model=c.access, subscription_feature_key=None,
          rating_count=0, published_at=c.published_at,
          submitted_at=w.ago(4, 1) if c.publish_status == "WAITING_APPROVAL" else None, archived_at=None,
          promo_video_key=promo.key, promo_video_url=promo.url, promo_video_file_name=promo.file_name,
          promo_video_file_size=promo.size, promo_video_duration=promo.duration, ai_assisted=False)
    for i, outcome in enumerate(spec["outcomes"][:5]):
        s.add("learningdb", "course_outcome", course_id=c.id, sort_order=i, outcome=outcome)
    for i in range(2):
        img = w.media.image(len(w.courses) * 2 + i, c.category_key)
        s.add("learningdb", "course_image", id=sid("course-image", c.id, i), version=0, image_url=img.url,
              public_id=img.key, course_id=c.id, sort_order=i)
    s.add("learningdb", "course_access_policy", course_id=c.id, access_model=c.access, subscription_feature_key=None,
          effective_from=c.created_at, effective_until=None, changed_by=owner, reason="Thiết lập khi tạo khoá học", version=0)
    s.add("learningdb", "course_instructor_membership", id=sid("membership", c.id, owner), version=0,
          **_audit(c.created_at, owner), course_id=c.id, instructor_id=owner, role="OWNER", status="ACTIVE",
          invited_by=owner, invited_at=c.created_at, accepted_at=c.created_at, revoked_at=None)
    if c.is_live and w.rng.random() < 0.25:
        co = w.rng.choice([u for u in w.by_kind("instructor") if u.id != owner])
        c.co_instructors.append(co)
        joined = c.created_at + dt.timedelta(days=2)
        s.add("learningdb", "course_instructor_membership", id=sid("membership", c.id, co.id), version=0,
              **_audit(joined, owner), course_id=c.id, instructor_id=co.id, role=w.rng.choice(["MANAGER", "EDITOR"]),
              status="ACTIVE", invited_by=owner, invited_at=joined, accepted_at=joined + dt.timedelta(hours=5), revoked_at=None)
    if c.is_live and c.price > 0:
        s.add("learningdb", "course_certificate_conditions", id=sid("cert-conditions", c.id), version=0,
              **_audit(c.created_at, owner), course_id=c.id, min_completion_percent=w.rng.choice([80, 90, 100]),
              min_quiz_score=5.0, min_assignment_score=5.0, auto_approve=w.rng.random() < 0.3)

    draft_id = None
    if not c.is_live:
        draft_id = sid("draft", c.id)
        s.add("learningdb", "course_draft", id=draft_id, version=0, **_audit(c.created_at, owner), course_id=c.id,
              title=c.title, description=spec["desc"], duration=total_minutes, price=c.price, discounted_price=c.discounted,
              discount_rate=_discount_rate(c.price, c.discounted), is_in_subscription=False,
              has_certificate=c.price > 0, certificate_title=f"Chứng nhận hoàn thành: {c.title}" if c.price > 0 else None,
              category_id=c.category_id, ai_assisted=False)
        for i, outcome in enumerate(spec["outcomes"][:5]):
            s.add("learningdb", "course_draft_outcome", course_draft_id=draft_id, sort_order=i, outcome=outcome)
    if c.publish_status == "REJECTED":
        at = w.ago(6, 2)
        reviewer = w.by_kind("admin")[0]
        s.add("learningdb", "reject_course_reason", id=sid("reject", c.id), version=0, **_audit(at, reviewer.id),
              course_id=c.id, reason=w.rng.choice(vi.REJECT_REASONS))
        s.add("learningdb", "course_review_note", id=sid("review-note", c.id), version=0, **_audit(at, reviewer.id),
              course_id=c.id, target="DESCRIPTION", lesson_id=None, video_second=None,
              content="Bổ sung phần 'Ai nên học khoá này' và yêu cầu đầu vào.", status="SENT", sent_at=at)

    _curriculum_rows(w, c, curriculum, draft_id)


def _curriculum(w: World, c: Course, spec: dict) -> list[tuple[str, str, list[Lesson]]]:
    sections = spec["sections"]
    if c.publish_status is None and not c.is_live:
        sections = sections[:3]  # a draft still being written
    out = []
    for si, title in enumerate(sections):
        section_stable = sid("section", c.id, si)
        lessons = []
        patterns = vi.LESSON_PATTERNS[:3] if si == 0 else vi.LESSON_PATTERNS
        if si == len(sections) - 1:
            patterns = patterns[:2] + [("ASSIGNMENT", "Bài tập: {s}")]
        for li, (ltype, pattern) in enumerate(patterns):
            if ltype == "VIDEO" and li == 3 and w.rng.random() < 0.5:
                continue
            lesson = Lesson(id=sid("lesson-row", c.id, si, li), stable_id=sid("lesson", c.id, si, li),
                            title=pattern.format(s=title, s_lower=title[0].lower() + title[1:]), type=ltype, duration=0,
                            section_title=title)
            lessons.append(lesson)
            c.lessons.append(lesson)
        out.append((section_stable, title, lessons))
    # content first: it fixes each lesson's duration, which the course and section rows sum
    for lesson in c.lessons:
        _lesson_content(w, c, lesson)
    return out


def _curriculum_rows(w: World, c: Course, curriculum, draft_id):
    s = w.store
    owner = c.instructor.id
    for si, (section_stable, title, lessons) in enumerate(curriculum):
        section_row = sid("section-row", c.id, si)
        s.add("learningdb", "section", id=section_row, version=0, **_audit(c.created_at, owner), stable_id=section_stable,
              title=title, description=f"Chương {si + 1}: {title}", duration=sum(l.duration for l in lessons),
              order_index=si, course_id=None if draft_id else c.id, draft_id=draft_id)
        for li, lesson in enumerate(lessons):
            s.add("learningdb", "lesson", id=lesson.id, version=0, **_audit(c.created_at, owner), stable_id=lesson.stable_id,
                  title=lesson.title, duration=lesson.duration, order_index=li, lesson_type=LESSON_TYPE_ORDINAL[lesson.type],
                  is_preview=si == 0 and li == 0, section_id=section_row)
    quizzes = [l for l in c.lessons if l.type == "QUIZ"]
    assignment = next((l for l in c.lessons if l.type == "ASSIGNMENT"), None)
    if assignment and quizzes:
        lesson_row = next(l.id for l in c.lessons if l is assignment)
        s.add("learningdb", "lesson_prerequisite_ids", lesson_id=lesson_row, prerequisite_id=quizzes[-1].stable_id)


def _lesson_content(w: World, c: Course, lesson: Lesson):
    s = w.store
    owner = c.instructor.id
    n = len(c.lessons) + w.courses.index(c) * 7
    if lesson.type == "VIDEO":
        video = w.media.video(n + c.lessons.index(lesson))
        lesson.video_seconds = video.duration
        lesson.duration = max(1, round(video.duration / 60))
        s.add("learningdb", "video_lesson", lesson_id=lesson.stable_id, video_url=video.url, file_key=video.key,
              file_name=video.file_name, file_type=video.mime, file_size=video.size, duration=video.duration, status="READY")
        _subtitle(w, c, lesson)
        if w.rng.random() < 0.3:
            qid = sid("video-question", lesson.stable_id)
            s.add("learningdb", "video_question", id=qid, version=0,
                  question_text=f"Ý chính của đoạn vừa xem về {lesson.section_title.lower()} là gì?",
                  question_type="SINGLE_CHOICE", timestamp_seconds=max(5, video.duration // 2), lesson_id=lesson.stable_id)
            options = []
            texts = ["Chia nhỏ vấn đề và làm từng bước", "Bỏ qua phần lý thuyết", "Chỉ cần ghi nhớ đáp án"]
            for oi, text in enumerate(texts):
                oid = sid("video-option", qid, oi)
                options.append(oid)
                s.add("learningdb", "video_option", id=oid, version=0, option_text=text, is_correct=oi == 0, question_id=qid)
            lesson.video_questions.append((qid, options, options[0]))
    elif lesson.type == "ARTICLE":
        lesson.duration = w.rng.choice([5, 8, 10, 12])
        doc = w.media.pdf(lesson.stable_id, _article_text(c, lesson))
        s.add("learningdb", "article_lesson", lesson_id=lesson.stable_id, article_url=doc.url, file_key=doc.key,
              file_name=f"{lesson.title}.pdf"[:200], file_type="application/pdf", file_size=doc.size)
    elif lesson.type == "QUIZ":
        lesson.duration = 10
        s.add("learningdb", "quiz_lesson", lesson_id=lesson.stable_id, duration=10, number_of_question_per_quiz_session=4,
              max_attempt=3, is_review_allowed=True, is_show_answers_on_review=True, shuffle_questions=True,
              shuffle_options=False, scoring_mode="HIGHEST", has_pending_sync=False)
        bank = QUIZ_BY_COURSE[c.key]
        start = c.lessons.index(lesson) % len(bank)
        for qi in range(4):
            text, options, correct, explanation = bank[(start + qi) % len(bank)]
            qid = sid("quiz-question", lesson.stable_id, qi)
            qtype = "MULTI_CHOICE" if len(correct) > 1 else "SINGLE_CHOICE"
            s.add("learningdb", "quiz_question", id=qid, version=0, question_text=text, question_type=qtype,
                  scoring_method="ALL_OR_NOTHING", need_sync=False, quiz_lesson_id=lesson.stable_id, reference_answer=None,
                  explanation=explanation, ai_assisted=False)
            opts = []
            for oi, opt in enumerate(options):
                oid = sid("quiz-option", qid, oi)
                opts.append((oid, opt, oi in correct))
                s.add("learningdb", "quiz_option", id=oid, version=0, option_text=opt, is_correct=oi in correct,
                      option_order=oi, match_text=None, quiz_question_id=qid)
            lesson.questions.append((qid, qtype, opts, explanation, text))
    else:
        lesson.duration = 60
        template = w.rng.choice(vi.ASSIGNMENT_TEMPLATES)
        s.add("learningdb", "assignment_lesson", lesson_id=lesson.stable_id,
              description=template.format(s_lower=lesson.section_title.lower())[:255])
        brief = w.media.pdf(f"{lesson.stable_id}-de-bai", f"ĐỀ BÀI: {lesson.title}\n\nKhoá học: {c.title}\n\n"
                            + template.format(s_lower=lesson.section_title.lower()) + "\n\nThời hạn gợi ý: 7 ngày.")
        s.add("learningdb", "assignment_attachment", id=sid("assignment-attachment", lesson.stable_id), version=0,
              attachment_url=brief.url, file_key=brief.key, file_name="de-bai.pdf", file_type="application/pdf",
              file_size=brief.size, assignment_lesson_id=lesson.stable_id)
        for ci, (title, points) in enumerate(w.rng.choice(vi.ASSIGNMENT_CRITERIA)):
            cid = sid("criterion", lesson.stable_id, ci)
            lesson.criteria.append((cid, points))
            s.add("learningdb", "assignment_criterion", id=cid, version=0, **_audit(c.created_at, owner),
                  assignment_id=lesson.stable_id, title=title, description=None, max_points=points, order_index=ci)


def _subtitle(w: World, c: Course, lesson: Lesson):
    if w.rng.random() > 0.6:
        return
    secs = lesson.video_seconds
    cues = ["Xin chào các bạn, chào mừng đến với bài học hôm nay.", f"Trong bài này chúng ta tìm hiểu về {lesson.section_title.lower()}.",
            "Hãy cùng xem ví dụ trên màn hình.", "Các bạn chú ý từng bước thực hiện.", "Hẹn gặp lại ở bài tiếp theo."]
    step = max(4, secs // len(cues))
    lines = ["WEBVTT", ""]
    for i, cue in enumerate(cues):
        start, end = i * step, min(secs, (i + 1) * step)
        lines += [f"{i + 1}", f"00:{start // 60:02d}:{start % 60:02d}.000 --> 00:{end // 60:02d}:{end % 60:02d}.000", cue, ""]
    vtt = w.media.vtt(lesson.stable_id + "-vi", "\n".join(lines))
    ai = w.rng.random() < 0.4
    at = c.created_at + dt.timedelta(days=1)
    w.store.add("learningdb", "subtitle_track", id=sid("subtitle", lesson.stable_id, "vi"), version=0,
                **_audit(at, c.instructor.id), language_code="vi", display_name="Tiếng Việt", file_url=vtt.url,
                file_key=vtt.key, original_file_key=None, word_confidence_file_key=None, word_confidence_file_url=None,
                file_name="tieng-viet.vtt", file_type="text/vtt", file_size=vtt.size, format="VTT",
                source="AI_GENERATED" if ai else "MANUAL", status="READY", is_default=True, video_lesson_id=lesson.stable_id,
                quality_report=None, ai_original_file_key=vtt.key if ai else None,
                reviewed_by=c.instructor.id if ai else None, reviewed_at=at if ai else None, edited_cue_share=None)


def _article_text(c: Course, lesson: Lesson) -> str:
    return (f"{lesson.title.upper()}\n\nKhoá học: {c.title}\nGiảng viên: {c.instructor.name}\n\n"
            f"1. Mục tiêu\nSau bài đọc này, bạn nắm được các ý chính của phần \"{lesson.section_title}\" và biết cách áp dụng vào bài tập.\n\n"
            f"2. Nội dung chính\n- Khái niệm cốt lõi và vì sao nó quan trọng.\n- Các bước thực hiện theo thứ tự.\n"
            f"- Ví dụ minh hoạ từ tình huống thực tế.\n\n3. Lưu ý\nHãy thực hành ngay sau khi đọc và ghi chú lại câu hỏi để hỏi trong phần Hỏi đáp.\n\n"
            f"4. Tóm tắt\nHọc từng phần nhỏ, luyện tập đều đặn và xem lại bài khi cần.\n")


def featured(w: World):
    """Home page curation; needs reviews, so it runs last."""
    s = w.store
    admin = w.by_kind("admin")[0].id
    at = w.ago(30, 10)
    by_key = {c.key: c for c in w.live_courses}
    ranked = sorted(w.live_courses, key=lambda c: -len([e for e in w.enrollments if e.course is c]))
    for i, c in enumerate(ranked[:8]):
        s.add("learningdb", "featured_course", id=sid("featured-course", c.id), version=0, **_audit(at, admin),
              course_id=c.id, sort_order=i, active=True)
    good = [r for r in w.reviews if r[3] >= 5][:6]
    for i, (review_id, *_rest) in enumerate(good):
        s.add("learningdb", "featured_review", id=sid("featured-review", review_id), version=0, **_audit(at, admin),
              review_id=review_id, sort_order=i, active=True)
    for i, path in enumerate(vi.FEATURED_PATHS):
        pid = sid("featured-path", path["name"])
        # the web app shows months × hours per week × 4.35 as the path's hours, so derive months from the real lessons
        total_hours = sum(l.duration for key in path["courses"] if key in by_key for l in by_key[key].lessons) / 60
        months = max(1, math.ceil(total_hours / (path["hours"] * 4.35)))
        s.add("learningdb", "featured_learning_path", id=pid, version=0, **_audit(at, admin), name=path["name"],
              role_title=path["role"], estimated_months=months, hours_per_week=path["hours"], sort_order=i,
              active=True, description=path["desc"])
        for ci, key in enumerate(k for k in path["courses"] if k in by_key):
            s.add("learningdb", "featured_learning_path_course", path_id=pid, sort_order=ci, course_id=by_key[key].id)
        for oi, outcome in enumerate(path["outcomes"]):
            s.add("learningdb", "featured_learning_path_outcome", path_id=pid, sort_order=oi, outcome=outcome)
    for i, (topic, prompt, code, options, answer, explanation) in enumerate(vi.DAILY_QUIZ):
        qid = sid("daily-quiz", i)
        s.add("learningdb", "daily_quiz_question", id=qid, version=0, **_audit(at, admin), topic=topic, prompt=prompt,
              code_snippet=code, explanation=explanation, answer_key=answer, sort_order=i, active=True)
        for oi, text in enumerate(options):
            s.add("learningdb", "daily_quiz_option", question_id=qid, sort_order=oi, option_key="ABCD"[oi], option_text=text)


def sellable(w: World):
    """Commerce's copy of every course; only published ones are sellable."""
    for c in w.courses:
        w.store.add("commercedb", "sellable_course", course_id=c.id, title=c.title, price=c.effective_price, sellable=c.is_live,
                    updated_at=c.published_at or c.created_at, category_id=c.category_id, instructor_id=c.instructor.id)


def json_compact(value) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))
