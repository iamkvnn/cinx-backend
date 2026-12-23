"""The catalog of content/*.yaml: courses, their lesson content and files, and the home page curation."""
from __future__ import annotations

import datetime as dt
import pathlib
import shutil
import subprocess

import yaml

import assets
import catalog
import content_vi as vi
from ids import sid
from media import CACHE
from world import Course, Lesson, World

HERE = pathlib.Path(__file__).resolve().parent
CONTENT = HERE / "content"
VIDEOS = CACHE / "media"  # make_media.py writes the narrated videos here
NOT_COURSES = {"people.yaml", "policies.yaml", "featured-paths.yaml", "daily.yaml"}


def specs() -> list[dict]:
    return [yaml.safe_load(p.read_text(encoding="utf-8")) for p in sorted(CONTENT.glob("*.yaml")) if p.name not in NOT_COURSES]


def build(w: World, skip_video: bool = False):
    admin = w.by_kind("admin")[0]
    loaded = specs()
    for name in sorted({c["category"] for c in loaded}):
        w.categories[name] = sid("category", name)
        w.store.add("learningdb", "category", id=w.categories[name], version=0,
                    **catalog._audit(w.now - dt.timedelta(days=200), admin.id), name=name)
    teachers = {u.email.split("@")[0]: u for u in w.by_kind("instructor")}
    for index, spec in enumerate(loaded):
        owner = teachers[spec["instructor"]]
        state = spec.get("status", "published")  # waiting and rejected courses stay drafts
        live = state == "published"
        if live:
            created = w.between(owner.created_at + dt.timedelta(days=5), w.now - dt.timedelta(days=110))
            published = min(created + dt.timedelta(days=w.rng.randint(3, 12)), w.now - dt.timedelta(days=100))
        else:
            created, published = w.ago(40, 8), None
        course = Course(id=sid("course", spec["key"]), key=spec["key"], title=spec["title"],
                        category_id=w.categories[spec["category"]], category_key=spec["category"], instructor=owner,
                        price=float(spec["price"]), discounted=float(spec["discounted"]) if spec.get("discounted") else None,
                        access="PURCHASE_ONLY", status="PUBLISHED" if live else "DRAFT",
                        publish_status={"published": "PUBLISHED", "waiting": "WAITING_APPROVAL", "rejected": "REJECTED"}[state],
                        created_at=created,
                        published_at=published)
        w.courses.append(course)
        cover = w.media.binary(f"image/{spec['key']}.png", "image/png",
                               lambda s=spec, i=index: assets.cover_png(s["title"], s["category"], i))
        row = {"desc": " ".join(spec["description"].split()), "outcomes": spec["outcomes"], "certificate": spec["certificate"]}
        catalog._course_rows(w, course, row, curriculum=_curriculum(w, course, spec, skip_video), cover=cover)


def _curriculum(w: World, c: Course, spec: dict, skip_video: bool):
    out = []
    for si, section in enumerate(spec["sections"]):
        lessons = []
        for li, source in enumerate(section["lessons"]):
            lesson = Lesson(id=sid("lesson-row", c.id, si, li), stable_id=sid("lesson", c.id, si, li), title=source["title"],
                            type=source["type"].upper(), duration=source["minutes"], section_title=section["title"])
            _content(w, c, lesson, source, skip_video)
            lessons.append(lesson)
            c.lessons.append(lesson)
        out.append((sid("section", c.id, si), section["title"], lessons))
    return out


def _pdf(w: World, path: str, title: str, body: str):
    return w.media.binary(path, "application/pdf", lambda: assets.article_pdf(title, body))


def _content(w: World, c: Course, lesson: Lesson, source: dict, skip_video: bool):
    s, stable = w.store, lesson.stable_id
    if lesson.type == "ARTICLE":
        doc = _pdf(w, f"doc/{stable}.pdf", lesson.title, source["body"])
        s.add("learningdb", "article_lesson", lesson_id=stable, article_url=doc.url, file_key=doc.key,
              file_name=f"{lesson.title}.pdf"[:200], file_type="application/pdf", file_size=doc.size)
    elif lesson.type == "QUIZ":
        questions = source["questions"]
        s.add("learningdb", "quiz_lesson", lesson_id=stable, duration=lesson.duration,
              number_of_question_per_quiz_session=len(questions), max_attempt=3, is_review_allowed=True,
              is_show_answers_on_review=True, shuffle_questions=True, shuffle_options=True, scoring_mode="HIGHEST",
              has_pending_sync=False)
        for qi, q in enumerate(questions):
            qid = sid("quiz-question", stable, qi)
            s.add("learningdb", "quiz_question", id=qid, version=0, question_text=q["q"], question_type="SINGLE_CHOICE",
                  scoring_method="ALL_OR_NOTHING", need_sync=False, quiz_lesson_id=stable, reference_answer=None,
                  explanation=q.get("explain"), ai_assisted=False)
            options = []
            for oi, text in enumerate(q["options"]):
                oid = sid("quiz-option", qid, oi)
                options.append((oid, text, oi == q["answer"]))
                s.add("learningdb", "quiz_option", id=oid, version=0, option_text=text, is_correct=oi == q["answer"],
                      option_order=oi, match_text=None, quiz_question_id=qid)
            lesson.questions.append((qid, "SINGLE_CHOICE", options, q.get("explain"), q["q"]))
    elif lesson.type == "ASSIGNMENT":
        s.add("learningdb", "assignment_lesson", lesson_id=stable, description=source["summary"][:255])
        brief = _pdf(w, f"doc/{stable}-de-bai.pdf", lesson.title, source["description"].strip())
        files = [("de-bai.pdf", "application/pdf", brief)]
        files += [(name, mime, w.media.binary(f"doc/{c.key}-{name}", mime, make))
                  for name, mime, make in assets.ATTACHMENTS.get(c.key, [])]
        for n, (name, mime, ref) in enumerate(files):
            s.add("learningdb", "assignment_attachment", id=sid("assignment-attachment", stable, n), version=0,
                  attachment_url=ref.url, file_key=ref.key, file_name=name, file_type=mime, file_size=ref.size,
                  assignment_lesson_id=stable)
        for ci, (title, points) in enumerate(w.rng.choice(vi.ASSIGNMENT_CRITERIA)):
            cid = sid("criterion", stable, ci)
            lesson.criteria.append((cid, points))
            s.add("learningdb", "assignment_criterion", id=cid, version=0, **catalog._audit(c.created_at, c.instructor.id),
                  assignment_id=stable, title=title, description=None, max_points=points, order_index=ci)
    elif lesson.type == "VIDEO":
        _video(w, c, lesson, source, skip_video)
    elif lesson.type != "LAB":  # a lab's exercise is authored through the API (after.py); only its lesson row is SQL
        raise SystemExit(f"{c.key}: unknown lesson type {lesson.type}")


def _seconds(path: pathlib.Path, fallback: int) -> int:
    if path.exists() and shutil.which("ffprobe"):
        run = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(path)],
                             capture_output=True, text=True)
        try:
            return max(1, round(float(run.stdout.strip())))
        except ValueError:
            pass
    return fallback


def _video(w: World, c: Course, lesson: Lesson, source: dict, skip_video: bool):
    name = source["video"]
    path = VIDEOS / f"{name}.mp4"
    if not path.exists() and not skip_video:
        raise SystemExit(f"{path} is missing: run make_media.py {name} first, or pass --skip-media")
    lesson.video_seconds = _seconds(path, source["minutes"] * 60)
    lesson.duration = max(1, round(lesson.video_seconds / 60))
    video = w.media.binary(f"video/{name}.mp4", "video/mp4", lambda: path.read_bytes() if path.exists() else b"",
                           lesson.video_seconds)
    w.store.add("learningdb", "video_lesson", lesson_id=lesson.stable_id, video_url=video.url, file_key=video.key,
                file_name=video.file_name, file_type=video.mime, file_size=video.size, duration=video.duration, status="READY")
    narration = yaml.safe_load((HERE / "videos" / f"{name}.yaml").read_text(encoding="utf-8"))
    vtt = w.media.vtt(f"{name}-vi", _vtt(narration, lesson.video_seconds))
    at = c.created_at + dt.timedelta(days=1)
    w.store.add("learningdb", "subtitle_track", id=sid("subtitle", lesson.stable_id, "vi"), version=0,
                **catalog._audit(at, c.instructor.id), language_code="vi", display_name="Tiếng Việt", file_url=vtt.url,
                file_key=vtt.key, original_file_key=None, word_confidence_file_key=None, word_confidence_file_url=None,
                file_name="tieng-viet.vtt", file_type="text/vtt", file_size=vtt.size, format="VTT", source="MANUAL",
                status="READY", is_default=True, video_lesson_id=lesson.stable_id, quality_report=None,
                ai_original_file_key=None, reviewed_by=None, reviewed_at=None, edited_cue_share=None)


def _vtt(spec: dict, seconds: int) -> str:
    """The narration as cues, timed by the length of each sentence (approximate: the videos carry no timings)."""
    sentences = [s for slide in spec["slides"] for s in slide["narration"]]
    total = sum(len(s) for s in sentences)

    def stamp(value: float) -> str:
        return f"00:{int(value) // 60:02d}:{value % 60:06.3f}"

    lines, at = ["WEBVTT", ""], 0.0
    for i, text in enumerate(sentences):
        end = at + seconds * len(text) / total
        lines += [str(i + 1), f"{stamp(at)} --> {stamp(end)}", text, ""]
        at = end
    return "\n".join(lines)


def featured(w: World):
    """Home page curation; needs reviews and enrollments, so it runs last."""
    s = w.store
    admin = w.by_kind("admin")[0].id
    at = w.ago(30, 10)
    ranked = sorted(w.live_courses, key=lambda c: -len([e for e in w.enrollments if e.course is c]))
    for i, c in enumerate(ranked[:8]):
        s.add("learningdb", "featured_course", id=sid("featured-course", c.id), version=0, **catalog._audit(at, admin),
              course_id=c.id, sort_order=i, active=True)
    for i, (review_id, *_rest) in enumerate([r for r in w.reviews if r[3] >= 5][:5]):
        s.add("learningdb", "featured_review", id=sid("featured-review", review_id), version=0, **catalog._audit(at, admin),
              review_id=review_id, sort_order=i, active=True)
    by_key = {c.key: c for c in w.live_courses}
    paths = yaml.safe_load((CONTENT / "featured-paths.yaml").read_text(encoding="utf-8"))["paths"]
    for i, path in enumerate(paths):
        pid = sid("featured-path", path["name"])
        items = []
        for entry in path["courses"]:
            course = by_key[entry["key"]]
            for lesson in course.lessons:
                items.append({"courseId": course.id, "lessonId": lesson.stable_id, "orderIndex": len(items),
                              "phase": entry["phase"].strip()})
        s.add("learningdb", "featured_learning_path", id=pid, version=0, **catalog._audit(at, admin), name=path["name"],
              role_title=path["roleTitle"], estimated_months=path["estimatedMonths"], hours_per_week=path["hoursPerWeek"],
              sort_order=i, active=True, description=path["description"], items=items)
        for ci, entry in enumerate(path["courses"]):
            s.add("learningdb", "featured_learning_path_course", path_id=pid, sort_order=ci, course_id=by_key[entry["key"]].id)
        for oi, outcome in enumerate(path.get("outcomes", [])):
            s.add("learningdb", "featured_learning_path_outcome", path_id=pid, sort_order=oi, outcome=outcome)
    pool = yaml.safe_load((CONTENT / "daily.yaml").read_text(encoding="utf-8"))
    for i, (topic, prompt, options, answer, explanation) in enumerate(pool):
        qid = sid("daily-quiz", i)
        s.add("learningdb", "daily_quiz_question", id=qid, version=0, **catalog._audit(at, admin), topic=topic, prompt=prompt,
              code_snippet=None, explanation=explanation, answer_key=answer, sort_order=i, active=True)
        for oi, text in enumerate(options):
            s.add("learningdb", "daily_quiz_option", question_id=qid, sort_order=oi, option_key="ABCD"[oi], option_text=text)
