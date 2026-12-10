"""Event-fed rows: in-app notifications (NotificationFormatter's templates) and product analytics events."""
import datetime as dt

from ids import sid
from learning import Activity
from world import World

ANALYTICS_DAYS = 180


def _price(amount) -> str:
    return f"{amount:,.2f} VND"


def notifications(w: World, act: Activity):
    s = w.store
    n = 0

    def notify(recipient, at, ntype, title, message, ref, url, meta):
        nonlocal n
        if at > w.now:
            return
        n += 1
        nid = sid("notification", n)
        s.add("notificationdb", "notification", id=nid, title=title[:255], message=message[:255], type=ntype, reference_id=ref,
              action_url=url, metadata_json={k: v for k, v in meta.items() if v is not None} or None)
        age_days = (w.now - at).days
        s.add("notificationdb", "user_notification", id=sid("user-notification", n), user_id=recipient.id, notification_id=nid,
              is_read=w.rng.random() < (0.85 if age_days > 3 else 0.35), sent_at=at)

    for c in w.courses:
        if c.published_at:
            notify(c.instructor, c.published_at, "COURSE_PUBLISHED", "Khóa học đã được xuất bản",
                   f'Khóa học "{c.title}" đã được duyệt và xuất bản.', c.id, f"/courses/{c.id}",
                   {"courseId": c.id, "courseTitle": c.title})
    for order in s.rows("commercedb", "commerce_order"):
        if order["status"] == "PAID" and order["total_amount"] > 0:
            user = _user(w, order["user_id"])
            notify(user, order["paid_at"] + dt.timedelta(seconds=30), "PAYMENT_SUCCEEDED", "Thanh toán thành công",
                   f"Thanh toán cho đơn hàng {order['id']} ({_price(order['total_amount'])}) đã được xử lý thành công.",
                   order["id"], f"/orders/{order['id']}", {"orderId": order["id"], "totalPrice": _price(order["total_amount"])})
    for kind, user, at, data in act.events:
        if kind == "course_completed":
            c = data
            notify(user, at, "COURSE_COMPLETED", "Bạn đã hoàn thành khóa học", f'Chúc mừng bạn đã hoàn thành khóa học "{c.title}".',
                   c.id, f"/courses/{c.id}", {"courseId": c.id, "courseTitle": c.title})
        elif kind == "certificate_requested":
            c, rid = data
            notify(c.instructor, at, "CERTIFICATE_REQUESTED", "Yêu cầu cấp chứng chỉ mới",
                   f'{user.name} đã yêu cầu cấp chứng chỉ cho khóa học "{c.title}".', rid,
                   f"/instructor/certificates/requests/{rid}", {"requestId": rid, "courseId": c.id, "courseTitle": c.title})
        elif kind == "certificate_approved":
            c, rid, url = data
            notify(user, at, "CERTIFICATE_APPROVED", "Chứng chỉ đã được duyệt",
                   f'Chứng chỉ của bạn cho khóa học "{c.title}" đã được duyệt.', rid, url,
                   {"requestId": rid, "courseId": c.id, "courseTitle": c.title})
        elif kind == "review":
            c, rating = data
            for instructor in [c.instructor] + c.co_instructors:
                notify(instructor, at, "COURSE_REVIEW_CREATED", "Đánh giá mới cho khóa học",
                       f'{user.name} đã để lại đánh giá {rating:.1f} sao cho khóa học "{c.title}".', c.id, f"/courses/{c.id}",
                       {"courseId": c.id, "courseTitle": c.title, "rating": float(rating)})
        elif kind == "question":
            c, qid, title = data
            for instructor in [c.instructor] + c.co_instructors:
                notify(instructor, at, "COURSE_QUESTION_CREATED", "Câu hỏi mới trong khóa học",
                       f'Có câu hỏi mới trong "{c.title}": {title}', qid, f"/courses/{c.id}/questions/{qid}",
                       {"courseId": c.id, "courseTitle": c.title, "questionId": qid})
        elif kind == "answer":
            c, qid, aid, is_reply = data
            text = ("Có người đã phản hồi câu trả lời của bạn trong Q&A khóa học." if is_reply
                    else "Có người đã trả lời câu hỏi của bạn trong Q&A khóa học.")
            notify(user, at, "COURSE_ANSWER_CREATED", "Phản hồi mới trong Q&A", text, aid, f"/courses/{c.id}/questions/{qid}",
                   {"courseId": c.id, "questionId": qid, "answerId": aid})
        elif kind == "reminder":
            titles = {"STREAK_AT_RISK": ("Giữ chuỗi học của bạn nhé", "Học vài phút hôm nay để không mất chuỗi ngày học.", "/learning"),
                      "DAILY_GOAL_PENDING": ("Mục tiêu hôm nay còn dang dở", "Bạn còn một chút nữa là đạt mục tiêu hôm nay.", "/week"),
                      "INACTIVE": ("Lâu rồi chưa gặp bạn", "Quay lại học tiếp bài đang dở nhé.", "/learning")}
            title, message, url = titles[data]
            notify(user, at, "STUDY_REMINDER", title, message, None, url, {"reason": data, "writtenBy": "TEMPLATE"})


_USERS: dict = {}


def _user(w: World, uid: str):
    if not _USERS:
        _USERS.update({u.id: u for u in w.users})
    return _USERS[uid]


def analytics(w: World, act: Activity):
    """Product events the web app would have sent, for consenting users, within the 180 days reporting keeps."""
    s = w.store
    consent = {r["user_id"]: r["enabled"] for r in s.rows("reportingdb", "analytics_consent")}
    cutoff = w.now - dt.timedelta(days=ANALYTICS_DAYS) + dt.timedelta(hours=1)
    n = 0

    def event(user, at, name, props):
        nonlocal n
        if at < cutoff or at > w.now or not consent.get(user.id, True):
            return
        n += 1
        s.add("reportingdb", "product_event", user_id=user.id, event_id=sid("product-event", n), name=name, occurred_at=at,
              received_at=at + dt.timedelta(seconds=w.rng.randint(1, 4)), props=props)

    for kind, user, at, data in act.events:
        if kind == "lesson_completed":
            course, lesson = data
            event(user, at, "learning_action_completed", {"action": "lesson_completed", "courseId": course.id, "lessonId": lesson.stable_id})
            if lesson.type == "VIDEO" and w.rng.random() < 0.3:
                event(user, at - dt.timedelta(minutes=2), "ai_feature_exposed", {"surface": "tutor", "placement": "lesson_player"})
        elif kind == "quiz_submitted":
            course, lesson = data
            event(user, at, "learning_action_completed", {"action": "quiz_submitted", "courseId": course.id, "lessonId": lesson.stable_id})
        elif kind == "study_plan_set":
            event(user, at, "learning_action_completed", {"action": "study_plan_set"})


# product_event_daily is recomputed in SQL after the insert, so the counts include events that were already there
ROLLUP_SQL = f"""
DELETE FROM product_event_daily WHERE day >= DATE(UTC_TIMESTAMP() + INTERVAL 7 HOUR) - INTERVAL {ANALYTICS_DAYS} DAY;
INSERT INTO product_event_daily (day, name, events, users)
SELECT DATE(occurred_at + INTERVAL 7 HOUR), name, COUNT(*), COUNT(DISTINCT user_id) FROM product_event
WHERE occurred_at >= UTC_TIMESTAMP() - INTERVAL {ANALYTICS_DAYS} DAY
GROUP BY DATE(occurred_at + INTERVAL 7 HOUR), name
ON DUPLICATE KEY UPDATE events = VALUES(events), users = VALUES(users);
"""
