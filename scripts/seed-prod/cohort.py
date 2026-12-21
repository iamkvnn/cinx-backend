"""Course-specific exercises and learner activity for the workshop cohort."""
import json

import assets
import seed_prod as sp

ASSESS = "/api/v1/assessments"
SUB = ASSESS + "/assignment-submissions"
SALES = "python-sales"
NOTES = {
    "charts": ("So với Nam thì chia cho 105, không chia cho 120.", "Vẽ hai đường cùng thang để thấy tuần đổi hạng."),
    "git-team": ("git diff --staged để kiểm tra trước khi commit.", "Tách hướng dẫn cài đặt và chạy thử thành hai commit."),
    "research": ("Ghi nguyên hành vi trước khi thêm suy luận.", "Hỏi lần tìm phòng gần nhất thay vì hỏi thích giao diện nào."),
    "travel-english": ("Quarter to là còn 15 phút nữa đến mốc giờ.", "Đặt phòng dùng under kèm tên trên phiếu."),
    "ux-writing": ("Đừng báo hết chỗ nếu chưa tải được lịch.", "Bước xem lại không đồng nghĩa đã giữ chỗ."),
}
# Three independent submissions. Only the exact sample texts are eligible for automatic grading.
WORK = {
    "hung-vo": ("Tổng hợp 6 hóa đơn, tính cả đơn tặng và kiểm tra ca rỗng.", """## Đối soát cuối ngày
```
def report(shifts):
    bills = [x for shift in shifts for x in shift]
    if any(x < 0 for x in bills):
        raise ValueError("negative")
    n = len(bills)
    return n, sum(bills), max(bills, default=None), sum(bills)/n if n else None

assert report([[], []]) == (0, 0, None, None)
assert report([[0]]) == (1, 0, 0, 0)
print(report([[35, 20, 0, 45], [], [50, 30]]))
```
Hai ca có đơn lần lượt thu 100 và 80 nghìn. Cả ngày 6 đơn, 180 nghìn, cao nhất 50 nghìn và trung bình 30 nghìn. Đơn tặng vẫn nằm trong mẫu số. Số âm bị từ chối vì thuộc sổ hoàn tiền.""",
                [4, 3, 2], "Kết quả đúng và phân biệt được ca trống với đơn tặng. Bổ sung kiểm thử bắt ValueError cho số âm và tách hàm xử lý từng ca."),
    "bao-tran": ("Em tính trung bình theo các ca có phát sinh giao dịch.", """## Kết quả theo ca
```
shifts = [[35, 20, 0, 45], [], [50, 30]]
means = [sum(s)/len(s) for s in shifts if s]
print(sum(means)/len(means))
```
Ca sáng trung bình 25 nghìn, tối 40 nghìn. Em bỏ qua ca chiều trống và lấy trung bình của hai ca là 32,5 nghìn.""",
                 [2, 1, 0], "Cần làm lại và nộp bổ sung. Hai ca có số đơn khác nhau. Hãy chia tổng 180 cho 6, báo cáo đơn lớn nhất và thêm kiểm thử ca trống, số âm."),
    "linh-do": ("Em gộp kết quả từng ca và thử thêm trường hợp chỉ có đơn tặng.", """## Sổ ba ca
```
def shift(row):
    if any(x < 0 for x in row):
        raise ValueError("refund")
    return len(row), sum(row), max(row, default=None)

assert shift([0, 0]) == (2, 0, 0)
assert shift([]) == (0, 0, None)
rows = [shift(s) for s in [[35,20,0,45], [], [50,30]]]
n = sum(r[0] for r in rows)
total = sum(r[1] for r in rows)
print(n, total, max(r[2] for r in rows if r[2] is not None), total/n)
```
Kết quả là 6 đơn, 180 nghìn, cao nhất 50 nghìn, trung bình 30 nghìn. Em giữ đơn 0 trong số lượt và tách khoản hoàn tiền ra khỏi doanh thu.""", None, None),
}


def optional(api, path, **params):
    try:
        return api.call("GET", path, params=params)
    except RuntimeError as exc:
        if " -> 404:" not in str(exc):
            raise
        return None


def quiz(api, cid, lid, source, missed=False):
    sessions = sp.rows_of(api.call("GET", f"{ASSESS}/lessons/{lid}/quiz-sessions"))
    if any((row.get("quizSessionSubmission") or {}).get("score", 0) >= 5 for row in sessions):
        return
    session = next((row for row in sessions if row["status"] == "IN_PROGRESS"), None)
    if not session:
        session = api.call("POST", f"{ASSESS}/courses/{cid}/lessons/{lid}/quiz-sessions")
    path = f"{ASSESS}/quiz-sessions/{session['id']}"
    questions = sp.rows_of(api.call("GET", path + "/questions", params={"size": 50}))
    lookup = {q["q"]: q for q in source["questions"]}
    if len(questions) != len(lookup):
        raise RuntimeError("Quiz bank changed")
    answers = []
    for i, item in enumerate(questions):
        q = lookup[item["questionText"]]
        answer = (q["answer"] + int(missed and i == 0)) % len(q["options"])
        option = next(o for o in item["options"] if o["optionText"] == q["options"][answer])
        answers.append(dict(questionId=item["questionId"], userAnswer=json.dumps([option["id"]])))
    api.call("POST", path + "/submit", {"answers": answers})


def schedule(api, courses, day, index):
    plan = "/api/v1/learning/study-plan"
    if not optional(api, plan):
        api.call("PUT", plan, dict(source="COURSES", courseIds=courses,
                 freeDays=sorted({1 + (index + d) % 7 for d in (0, 2, 4, 5)}),
                 minutesPerDay=[20, 30, 45, 60][index % 4]))
    goals = "/api/v1/learning/daily-goals"
    kind = "LEARNING_ITEMS_COMPLETED"
    if not any(x["goalType"] == kind for x in api.call("GET", goals, params={"date": str(day)})):
        api.call("POST", goals, dict(goalType=kind, targetValue=3 + index % 6, goalDate=str(day)))


def note(api, cid, lesson, content):
    path = f"/api/v1/learning/courses/{cid}/lessons/{lesson['id']}/notes"
    if not any(x["content"] == content for x in api.call("GET", path)):
        api.call("POST", path, dict(content=content))


def friends(api, login, users):
    base = "/api/v1/users/me/"
    handles = list(users)
    for i, sender in enumerate(handles):
        for offset in (1, 3):
            receiver = handles[(i + offset) % len(handles)]
            login(sender)
            uid = users[receiver]
            relations = api.call("GET", base + "friends/relations", params={"userIds": uid})
            rel = relations.get(uid, {"state": "none"})
            if rel["state"] == "none":
                req = api.call("POST", base + "friend-requests", {"userId": uid})
                rel = {"state": "outgoing", "requestId": req["id"]}
            if offset == 1 and rel["state"] == "outgoing":
                login(receiver)
                api.call("POST", base + f"friend-requests/{rel['requestId']}/accept", ok=(200, 204))


def submit(api, handle, lid):
    text, body, _, _ = WORK[handle]
    previous = optional(api, SUB, assignmentId=lid)
    if previous:
        if previous["content"] != text:
            raise RuntimeError("Existing submission left untouched")
        return
    data = assets.article_pdf("Báo cáo bán hàng cuối ngày", body)
    name = f"bao-cao-{handle}.pdf"
    key = api.upload(name, "application/pdf", data, area="learning")
    attachment = dict(fileName=name, fileKey=key, fileSize=len(data), fileType="application/pdf")
    api.call("POST", SUB, dict(content=text, attachments=[attachment]), params={"assignmentId": lid})


def grade(api, users, lid):
    path = f"{ASSESS}/assignments/{lid}"
    view = api.call("GET", path + "/grading")
    criteria = view["criteria"]
    rubric = [dict(title=t, maxPoints=p) for t, p in
              [("Đọc và tổng hợp", 4), ("Kết quả và mẫu số", 3), ("Kiểm thử ngoại lệ", 3)]]
    if not criteria:
        criteria = api.call("PUT", path + "/criteria", {"criteria": rubric})
    if [(c["title"], c["maxPoints"]) for c in criteria] != [(c["title"], c["maxPoints"]) for c in rubric]:
        raise RuntimeError("Existing rubric left untouched")
    for handle, (text, _, points, feedback) in WORK.items():
        row = next(x for x in view["submissions"] if x["userId"] == users[handle] and x["content"] == text)
        if points and row["score"] is None:
            scores = [dict(criterionId=c["id"], points=p) for c, p in zip(criteria, points)]
            api.call("PUT", f"{SUB}/{row['id']}/grade", dict(criterionScores=scores, adjustments=[],
                     total=sum(points), feedback=feedback, expectedVersion=row["version"]))
