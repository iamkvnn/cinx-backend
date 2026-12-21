#!/usr/bin/env python3
"""Adds sample activity to production through the public API, as the sample accounts would do it.

    python scripts/seed-prod/seed_activity.py --base-url https://api.example.com --phase learner [--dry-run]

Phases: learner (study time, notes, daily goal, study plan, learning path, quiz attempts, assignment submissions).
Run `seed_prod.py` and `accounts_sql.py` first: the accounts and the enrolled courses must exist.
Safe to re-run: every step looks for what is already there and skips it. Each created record is appended to
`.cache/activity-log.json` so a cleanup can find it. A refused step is logged and skipped, never forced.
"""
import argparse
import datetime as dt
import json
import pathlib
import random
import sys
import uuid

import assets
import seed_prod as sp

LOG = sp.HERE / ".cache" / "activity-log.json"
NOTES = ["Ý chính của bài này: đọc kỹ ví dụ rồi tự gõ lại.", "Nhớ xem lại phần này trước buổi ôn cuối tuần.",
         "Chỗ này dễ nhầm, thử thêm một ví dụ nữa."]
# how often each sample learner answers a question right
SKILL = {"lan-pham": 0.8, "hung-vo": 0.9, "mai-dang": 0.6, "nam-bui": 0.7, "yen-ly": 0.5}
SUBMISSION = ("Em đã làm theo đề bài. Phần đầu em liệt kê các bước, phần sau em giải thích vì sao chọn cách này "
              "và kiểm tra lại kết quả với hai ví dụ nhỏ.")


def right_answers():
    """Question text -> text of its right option, from the course content the quizzes were built from."""
    out = {}
    for course in sp.load_courses(None):
        for section in course["sections"]:
            for lesson in section["lessons"]:
                for q in lesson.get("questions", []) if lesson["type"] == "quiz" else []:
                    out[q["q"]] = q["options"][q["answer"]]
    return out


class Run:
    def __init__(self, api: sp.Api, dry: bool):
        self.api, self.dry, self.made = api, dry, []
        old = json.loads(LOG.read_text(encoding="utf-8")) if LOG.exists() else []
        self.keys = {x["key"] for x in old if x.get("key")}

    def say(self, who: str, msg: str):
        print(f"  {who}: {msg}")

    def write(self, who: str, kind: str, method: str, path: str, body=None, params=None, headers=None, key=None):
        """One write; in a dry run it only says what it would do. A `key` seen in an earlier run skips it."""
        if key and key in self.keys:
            return None
        if self.dry:
            self.say(who, f"would {kind}")
            return {}
        try:
            out = self.api.call(method, path, body, params, headers, ok=(200, 201, 202, 204))
        except RuntimeError as e:
            self.say(who, f"{kind}: refused ({str(e)[:150]})")
            return None
        ident = out.get("id") if isinstance(out, dict) else None
        self.made.append({"who": who, "kind": kind, "id": ident, "key": key, "at": dt.datetime.now().isoformat(timespec="seconds")})
        self.say(who, f"{kind}: ok")
        return out if out is not None else {}

    def read(self, method: str, path: str, params=None):
        try:
            return self.api.call(method, path, None, params)
        except RuntimeError:
            return None

    def save(self):
        if self.dry or not self.made:
            return
        old = json.loads(LOG.read_text(encoding="utf-8")) if LOG.exists() else []
        LOG.write_text(json.dumps(old + self.made, ensure_ascii=False, indent=1), encoding="utf-8")


def lessons_of(run: Run, course_id: str):
    data = run.read("GET", f"/api/v1/courses/{course_id}/curriculum") or {}
    return [lesson for section in data.get("sections", []) for lesson in section.get("lessons", [])]


def learner_phase(run: Run, secrets: dict, domain: str, only=None):
    today = dt.date.today().isoformat()
    for handle in (h for h in sp.LEARNER_PLAN if not only or h in only):
        email = f"{handle}@{domain}"
        run.api.login(email, secrets[email], "WEB")
        rng = random.Random(handle)
        course_ids = [e["courseId"] for e in sp.rows_of(run.read("GET", "/api/v1/enrollments") or [])]
        print(f"{handle}: {len(course_ids)} enrolled courses")
        plans = {cid: lessons_of(run, cid) for cid in course_ids}
        if not run.read("GET", "/api/v1/learning/activity/last"):
            for cid, lessons in plans.items():
                for lesson in lessons[:3]:
                    run.write(handle, "study time", "POST", "/api/v1/learning/activity",
                              {"courseId": cid, "itemId": lesson["id"], "activeSeconds": rng.choice([240, 420, 600, 900])})
        for cid, lessons in plans.items():
            articles = [x for x in lessons if x["lessonType"] == "ARTICLE"][:2]
            for lesson in articles:
                if (run.read("GET", f"/api/v1/learning/courses/{cid}/lessons/{lesson['id']}/notes") or []):
                    continue
                run.write(handle, "note", "POST", f"/api/v1/learning/courses/{cid}/lessons/{lesson['id']}/notes",
                          {"content": rng.choice(NOTES), "positionSeconds": None})
            for lesson in [x for x in lessons if x["lessonType"] == "QUIZ"][:2]:
                quiz_attempt(run, handle, cid, lesson, rng)
            for lesson in [x for x in lessons if x["lessonType"] == "ASSIGNMENT"][:1]:
                if run.read("GET", "/api/v1/assessments/assignment-submissions", {"assignmentId": lesson["id"]}):
                    continue
                attachment = upload_note(run, handle)
                if attachment:
                    run.write(handle, "assignment submission", "POST", "/api/v1/assessments/assignment-submissions",
                              {"content": SUBMISSION, "attachments": [attachment]}, {"assignmentId": lesson["id"]})
        if not sp.rows_of(run.read("GET", "/api/v1/learning/daily-goals", {"date": today}) or []):
            run.write(handle, "daily goal", "POST", "/api/v1/learning/daily-goals",
                      {"goalType": "LEARNING_ITEMS_COMPLETED", "targetValue": 3, "goalDate": today})
        if not run.read("GET", "/api/v1/learning/study-plan"):
            run.write(handle, "study plan", "PUT", "/api/v1/learning/study-plan",
                      {"source": "COURSES", "courseIds": course_ids[:2], "freeDays": [1, 3, 5, 6], "minutesPerDay": 45})
        if not sp.rows_of(run.read("GET", "/api/v1/learning/paths") or []) and course_ids:
            items = [{"courseId": cid, "lessonId": lessons[0]["id"], "orderIndex": i, "phase": f"Bước {i + 1}"}
                     for i, (cid, lessons) in enumerate(plans.items()) if lessons][:3]
            run.write(handle, "learning path", "POST", "/api/v1/learning/paths",
                      {"title": "Lộ trình của tôi", "description": "Học lần lượt các khóa đã mua.", "items": items},
                      headers={"Idempotency-Key": str(uuid.uuid5(uuid.NAMESPACE_URL, f"path:{handle}"))})


def upload_note(run: Run, who: str):
    """A one-page PDF as the assignment's attachment: a submission must carry at least one (learners may upload PDFs and images)."""
    name = "bai-nop.pdf"
    if run.dry:
        return {"fileKey": "dry", "fileName": name, "fileType": "application/pdf", "fileSize": 1}
    data = assets.article_pdf("Bài làm của tôi", "1. Đọc đề.\n2. Làm từng bước.\n3. Kiểm tra lại kết quả.")
    try:
        slot = run.api.call("GET", "/api/v1/learning/upload/presigned-url", params={"fileName": name, "contentType": "application/pdf"})
        r = sp.requests.put(slot["presignedUrl"], data=data, timeout=120,
                            headers={"Content-Type": "application/pdf", "x-amz-acl": "public-read"})
        if r.status_code not in (200, 201, 204):
            raise RuntimeError(f"PUT -> {r.status_code}")
    except RuntimeError as e:
        run.say(who, f"upload: refused ({str(e)[:120]})")
        return None
    return {"fileKey": slot["fileKey"], "fileName": name, "fileType": "application/pdf", "fileSize": len(data)}


def quiz_attempt(run: Run, who: str, course_id: str, lesson: dict, rng: random.Random):
    past = sp.rows_of(run.read("GET", f"/api/v1/assessments/lessons/{lesson['id']}/quiz-sessions", {"size": 5}) or [])
    best = max([(x.get("quizSessionSubmission") or {}).get("score") or 0 for x in past], default=0)
    if len(past) >= 2 or best >= 5:  # one retake for a learner who failed the first time
        return
    session = run.write(who, "quiz session", "POST", f"/api/v1/assessments/courses/{course_id}/lessons/{lesson['id']}/quiz-sessions")
    if run.dry or not session or not session.get("id"):
        return
    questions = sp.rows_of(run.read("GET", f"/api/v1/assessments/quiz-sessions/{session['id']}/questions", {"size": 50}) or [])
    answers = []
    right = right_answers()
    skill = SKILL.get(who, 0.7) + (0.15 if past else 0)  # a retake goes better
    for q in questions:
        options = q.get("options") or []
        if q.get("questionType") != "SINGLE_CHOICE" or not options:
            continue
        good = [o for o in options if o.get("optionText") == right.get(q.get("questionText"))]
        pool = good if good and rng.random() < skill else [o for o in options if o not in good] or options
        answers.append({"questionId": q["questionId"], "userAnswer": json.dumps([rng.choice(pool)["id"]])})
    run.write(who, "quiz submit", "POST", f"/api/v1/assessments/quiz-sessions/{session['id']}/submit", {"answers": answers})


REVIEWS = {5: ["Nội dung rõ ràng, ví dụ sát thực tế. Học xong làm được ngay.", "Giảng viên giải thích dễ hiểu, bài tập vừa sức."],
           4: ["Khóa học tốt, mong có thêm bài tập nâng cao.", "Bố cục hợp lý, tiếc là phần cuối hơi nhanh."],
           3: ["Ổn, nhưng một số bài hơi dài so với nội dung."]}
QUESTIONS = ["Phần này em chưa rõ, thầy cô giải thích thêm giúp em được không ạ?", "Em làm theo ví dụ nhưng kết quả khác, em sai ở đâu ạ?"]
ANSWER = "Cảm ơn bạn đã hỏi. Bạn xem lại ví dụ trong bài, rồi thử từng bước một và so với kết quả mẫu nhé. Nếu vẫn lệch, gửi mình đoạn bạn làm."
REPLY = "Cảm ơn bạn đã đánh giá, mình sẽ bổ sung thêm bài tập nâng cao ở lần cập nhật tới."
FEEDBACK = ["Làm tốt, các bước rõ ràng. Lần sau nhớ kiểm tra lại kết quả cuối.", "Đúng hướng nhưng còn thiếu một bước giải thích.",
            "Bài làm gọn, có ví dụ minh họa. Cố gắng trình bày chi tiết hơn."]


def user_id(api: sp.Api):
    """The signed-in user's id: the `sub` of the access token."""
    import base64
    payload = api.token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))["sub"]


def community_phase(run: Run, secrets: dict, domain: str, only=None):
    ids = {}
    for handle in sp.LEARNER_PLAN:
        run.api.login(f"{handle}@{domain}", secrets[f"{handle}@{domain}"], "WEB")
        ids[handle] = user_id(run.api)
    for n, handle in enumerate(h for h in sp.LEARNER_PLAN if not only or h in only):
        run.api.login(f"{handle}@{domain}", secrets[f"{handle}@{domain}"], "WEB")
        rng = random.Random(f"c-{handle}")
        skill = SKILL.get(handle, 0.7)
        for cid in [e["courseId"] for e in sp.rows_of(run.read("GET", "/api/v1/enrollments") or [])]:
            rating = 5 if rng.random() < skill else rng.choice([3, 4])
            run.write(handle, "review", "POST", "/api/v1/community/reviews",
                      {"courseId": cid, "content": rng.choice(REVIEWS[rating]), "rating": rating}, key=f"review:{handle}:{cid}")
            lessons = [x for x in lessons_of(run, cid) if x["lessonType"] == "ARTICLE"]
            if lessons and n % 2 == 0:
                run.write(handle, "question", "POST", "/api/v1/community/qna/questions",
                          {"courseId": cid, "lessonId": lessons[0]["id"], "title": f"Hỏi về bài: {lessons[0]['title']}"[:100],
                           "content": rng.choice(QUESTIONS)}, key=f"question:{handle}:{cid}")
    handles = list(sp.LEARNER_PLAN)
    pairs = [(handles[i], handles[(i + 1) % len(handles)]) for i in range(len(handles))]
    for i, (a, b) in enumerate(pairs):
        run.api.login(f"{a}@{domain}", secrets[f"{a}@{domain}"], "WEB")
        sent = run.write(a, f"friend request to {b}", "POST", "/api/v1/users/me/friend-requests", {"userId": ids[b]}, key=f"friend:{a}:{b}")
        if sent and sent.get("id") and i < 3:  # three become friends, two stay pending
            run.api.login(f"{b}@{domain}", secrets[f"{b}@{domain}"], "WEB")
            run.write(b, f"accept {a}", "POST", f"/api/v1/users/me/friend-requests/{sent['id']}/accept", key=f"accept:{a}:{b}")


def instructor_phase(run: Run, secrets: dict, domain: str):
    teachers = sorted({c["instructor"] for c in sp.load_courses(None)})
    for handle in teachers:
        email = f"{handle}@{domain}"
        run.api.login(email, secrets[email], "WEB")
        rng = random.Random(f"i-{handle}")
        courses = sp.rows_of(run.read("GET", "/api/v1/courses/mine", {"size": 100}) or [])
        print(f"{handle}: {len(courses)} courses")
        for course in courses:
            cid = course["id"]
            for lesson in [x for x in lessons_of(run, cid) if x["lessonType"] == "ASSIGNMENT"]:
                grade_assignment(run, handle, lesson["id"], rng)
            for review in sp.rows_of(run.read("GET", "/api/v1/community/reviews", {"courseId": cid, "size": 20, "unreplied": True}) or [])[:3]:
                run.write(handle, "review reply", "POST", f"/api/v1/community/reviews/{review['id']}/replies", {"content": REPLY},
                          key=f"reply:{review['id']}")
            for q in sp.rows_of(run.read("GET", "/api/v1/community/qna/questions", {"courseId": cid, "size": 20}) or [])[:3]:
                run.write(handle, "answer", "POST", "/api/v1/community/qna/answers", {"questionId": q["id"], "content": ANSWER},
                          key=f"answer:{q['id']}")


def grade_assignment(run: Run, who: str, lesson_id: str, rng: random.Random):
    view = run.read("GET", f"/api/v1/assessments/assignments/{lesson_id}/grading")
    if not view:
        return
    criteria = view.get("criteria") or []
    if not criteria:
        saved = run.write(who, "criteria", "PUT", f"/api/v1/assessments/assignments/{lesson_id}/criteria", {"criteria": [
            {"title": "Đúng yêu cầu", "description": "Làm đủ các ý của đề", "maxPoints": 4},
            {"title": "Trình bày", "description": "Rõ ràng, có ví dụ", "maxPoints": 3},
            {"title": "Kiểm tra lại", "description": "Có đối chiếu kết quả", "maxPoints": 3}]})
        if saved is None or run.dry:
            return
        view = run.read("GET", f"/api/v1/assessments/assignments/{lesson_id}/grading") or view
        criteria = view.get("criteria") or []
    todo = [x for x in view.get("submissions", []) if x.get("score") is None]
    for sub in todo[:-1] if len(todo) > 1 else []:  # leave the last one ungraded: the inbox keeps a task
        scores = [{"criterionId": c["id"], "points": max(0, c["maxPoints"] - rng.choice([0, 0, 1]))} for c in criteria]
        run.write(who, "grade", "PUT", f"/api/v1/assessments/assignment-submissions/{sub['id']}/grade",
                  {"criterionScores": scores, "adjustments": [], "total": sum(x["points"] for x in scores),
                   "feedback": rng.choice(FEEDBACK), "expectedVersion": sub["version"]}, key=f"grade:{sub['id']}")


def campus_phase(run: Run, secrets: dict, domain: str):
    teachers = sorted({c["instructor"] for c in sp.load_courses(None)})
    people = sp.yaml.safe_load((sp.CONTENT / "people.yaml").read_text(encoding="utf-8"))
    names = {x.get("handle"): x.get("name") for x in (people.get("instructors") or [])}
    start = dt.datetime.now(dt.timezone.utc).replace(microsecond=0, second=0, minute=0) + dt.timedelta(days=2, hours=2)
    kinds = ["lecture", "quiz", "meetup"]
    for i, handle in enumerate(teachers):
        email = f"{handle}@{domain}"
        run.api.login(email, secrets[email], "WEB")
        who = names.get(handle) or handle
        run.write(handle, "zone", "PUT", "/api/v1/campus/zones/mine",
                  {"title": f"Phòng của {who}", "subtitle": "Gặp giảng viên, hỏi bài và xem lịch học trực tiếp."}, key=f"zone:{handle}")
        course = (sp.rows_of(run.read("GET", "/api/v1/courses/mine", {"size": 1}) or []) or [{}])[0].get("id")
        for n in range(2):
            run.write(handle, "event", "POST", "/api/v1/campus/events",
                      {"title": ["Buổi hỏi đáp trực tiếp", "Làm bài kiểm tra cùng nhau"][n], "kind": kinds[(i + n) % 3],
                       "startsAt": (start + dt.timedelta(days=n * 3 + i)).isoformat().replace("+00:00", "Z"),
                       "durationMinutes": 45, **({"courseId": course} if course and n == 0 else {})}, key=f"event:{handle}:{n}")
    clubs = {"lan-pham": ("Nhóm ôn JavaScript", "Cùng luyện bài tập mỗi tối.", "study"),
             "yen-ly": ("Góc trò chuyện", "Nói chuyện, chia sẻ mẹo học.", "lounge")}
    for handle, (title, subtitle, template) in clubs.items():
        email = f"{handle}@{domain}"
        run.api.login(email, secrets[email], "WEB")
        run.write(handle, "club", "POST", "/api/v1/campus/clubs",
                  {"title": title, "subtitle": subtitle, "template": template, "privacy": "public"}, key=f"club:{handle}")
    email = f"hung-vo@{domain}"
    run.api.login(email, secrets[email], "WEB")
    zones = sp.rows_of(run.read("GET", "/api/v1/campus/zones") or [])
    if zones:
        run.write("hung-vo", "board thread", "POST", f"/api/v1/campus/places/zone/{zones[0]['id']}/threads",
                  {"title": "Cách học đều mỗi ngày?", "body": "Mọi người thường dành bao nhiêu phút mỗi ngày cho khóa học? Mình đang thử 45 phút."},
                  key="thread:hung-vo:zone")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--base-url", default=None)
    ap.add_argument("--phase", choices=["learner", "community", "instructor", "campus"], required=True)
    ap.add_argument("--handles", nargs="*", help="sample learners to act as (default: all)")
    ap.add_argument("--dry-run", action="store_true", help="read what exists, write nothing")
    args = ap.parse_args()
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    base = args.base_url or sp.os.environ.get("SEED_BASE_URL")
    if not base:
        raise SystemExit("--base-url (or SEED_BASE_URL) is required")
    people = sp.yaml.safe_load((sp.CONTENT / "people.yaml").read_text(encoding="utf-8"))
    run = Run(sp.Api(base), args.dry_run)
    try:
        secrets, domain = sp.accounts(), people["email_domain"]
        if args.phase == "learner":
            learner_phase(run, secrets, domain, args.handles)
        elif args.phase == "campus":
            campus_phase(run, secrets, domain)
        elif args.phase == "community":
            community_phase(run, secrets, domain, args.handles)
        else:
            instructor_phase(run, secrets, domain)
    finally:
        run.save()
    print(f"Done: {len(run.made)} records created." if not args.dry_run else "Dry run: nothing was written.")


if __name__ == "__main__":
    sys.exit(main())
