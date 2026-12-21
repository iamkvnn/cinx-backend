"""Populate the published workshops and programming courses. Offline by default."""
import argparse
import datetime as dt
import getpass
import os
import sys
import time
import uuid

import yaml

import seed_prod as sp
import cohort
import timeline
from seed_activity import user_id

# First learner receives instructor responses, second stays in the work queue.
GROUPS = {
    "charts": ("hung-vo", "linh-do"),
    "git-team": ("nam-bui", "bao-tran"),
    "research": ("mai-dang", "duc-le"),
    "ux-writing": ("lan-pham", "khang-ho"),
    "travel-english": ("yen-ly", "thao-nguyen"),
}
PROGRESS = "/api/v1/learning/course-progress"
QUESTIONS = "/api/v1/community/qna/questions"
REVIEWS = "/api/v1/community/reviews"
CERTS = "/api/v1/certificates"
FEATURED = "/api/v1/learning/admin/featured/"
DAILY = "/api/v1/learning/admin/daily-quiz"


def daily_pool():
    rows = yaml.safe_load((sp.HERE / "daily.yaml").read_text(encoding="utf-8"))
    seen = set()
    for topic, prompt, options, answer, explanation in rows:
        if (prompt in seen or len(options) != 4 or len(set(options)) != 4 or answer not in list("ABCD")
                or not 0 < len(topic) <= 60 or not 0 < len(prompt) <= 500
                or not 0 < len(explanation) <= 1000 or any(not 0 < len(o) <= 200 for o in options)):
            raise ValueError(prompt)
        seen.add(prompt)
        yield dict(topic=topic, prompt=prompt, answerKey=answer, explanation=explanation, active=True,
                   options=[dict(key=k, text=v) for k, v in zip("ABCD", options)])


def plan():
    keys = list(GROUPS)
    for i, key in enumerate(keys):
        for j, handle in enumerate(GROUPS[key]):
            yield handle, key, keys[(i + 1 + j) % len(keys)], j == 0, timeline.TRACKS[handle][0]


def targets_for(handle, key, extra):
    return [key, extra, *timeline.TRACKS[handle][1:]] + ([cohort.SALES] if handle in cohort.WORK else [])


def checkout(api, cid, voucher):
    def enrolled():
        return next((e for e in api.call("GET", "/api/v1/enrollments") if e["courseId"] == cid), None)

    existing = enrolled()
    if existing:
        return existing["sourceOrderId"]
    cart = api.call("GET", "/api/v1/cart")
    if cart and [x["courseId"] for x in cart] != [cid]:
        raise RuntimeError("Other course in cart, refusing checkout")
    if not cart:
        api.call("POST", "/api/v1/cart", {"courseId": cid})
    preview = api.call("GET", f"/api/v1/vouchers/{voucher}/preview")
    if preview["finalAmount"] != 0:
        raise RuntimeError("Expected full voucher coverage. No order submitted.")
    key = uuid.uuid5(uuid.NAMESPACE_URL, f"workshop:{user_id(api)}:{cid}")
    order = api.call("POST", "/api/v1/orders", {"voucherCode": voucher}, headers={"Idempotency-Key": str(key)})
    if order["totalAmount"] != 0 or order["status"] != "PAID":
        raise RuntimeError(f"Check order {order['id']} before resuming")
    for _ in range(15):
        grant = enrolled()
        if grant:
            if grant["sourceOrderId"] != order["id"]:
                raise RuntimeError("Enrollment/order mismatch")
            return order["id"]
        time.sleep(2)
    raise RuntimeError(f"Enrollment still pending for {order['id']}")


def curriculum(api, cid, spec):
    sections = api.call("GET", f"/api/v1/courses/{cid}/curriculum")["sections"]
    lessons = [x for s in sections for x in s["lessons"]]
    expected = [(x["title"], x["type"].upper()) for s in spec["sections"] for x in s["lessons"]]
    if [(x["title"], x["lessonType"]) for x in lessons] != expected:
        raise RuntimeError(f"Unexpected curriculum for {cid}. Check published revision before enrolling.")
    return lessons


def study(api, cid, spec, lessons, count, missed=False):
    source = [x for s in spec["sections"] for x in s["lessons"]]
    done = {x["itemId"] for x in api.call("GET", f"{PROGRESS}/{cid}/items") if x["isCompleted"]}
    for i, lesson in enumerate(lessons[:count]):
        if lesson["id"] in done:
            continue
        if lesson["lessonType"] == "ARTICLE":
            api.call("POST", f"{PROGRESS}/items/{lesson['id']}/complete")
        elif lesson["lessonType"] == "QUIZ":
            cohort.quiz(api, cid, lesson["id"], source[i], missed)
    if count == len(lessons) and spec["key"] in GROUPS:
        progress = api.call("GET", f"{PROGRESS}/{cid}")
        if not (progress["isCompleted"] and progress["isPassed"]):
            raise RuntimeError(f"Completion not reflected yet for {cid}")
    return lessons


def discussion(api, cid, lessons, copy, handled):
    uid = user_id(api)
    title = copy["title" if handled else "openTitle"]
    content = "[Đánh giá mẫu] " + copy["review" if handled else "openReview"]
    params = dict(courseId=cid, size=100)

    def find(path, field, value):
        for page in range(1, 101):
            rows = sp.rows_of(api.call("GET", path, params=dict(params, page=page)))
            for row in rows:
                if row["userId"] == uid and row[field] == value:
                    return row
            if len(rows) < params["size"]:
                return None
        raise RuntimeError("Too many pages to check safely")

    question = find(QUESTIONS, "title", title)
    if question is None:
        question = api.call("POST", QUESTIONS, dict(courseId=cid, lessonId=lessons[1 if handled else 2]["id"],
                            title=title, content=copy["question" if handled else "openQuestion"]))
    review = find(REVIEWS, "content", content)
    if review is None:
        api.call("POST", REVIEWS, dict(courseId=cid, content=content, rating=5 if handled else 4))
        review = find(REVIEWS, "content", content)
        if review is None:
            raise RuntimeError("Review has not appeared yet")
    try:
        cert = api.call("GET", f"{CERTS}/my-certificate/{cid}")
    except RuntimeError as exc:
        if " -> 404:" not in str(exc):
            raise
        cert = api.call("POST", f"{CERTS}/apply/{cid}")
    return question, review, cert


def respond(api, copy, question, review, cert):
    if not question.get("answersCount"):
        api.call("POST", "/api/v1/community/qna/answers", dict(questionId=question["id"], content=copy["answer"]))
    if not review.get("reply"):
        api.call("POST", f"{REVIEWS}/{review['id']}/replies", dict(content=copy["reply"]))
    if cert["status"] == "PENDING":
        api.call("PUT", f"{CERTS}/requests/{cert['id']}/approve")


def curate(api, courses, reviews, pool):
    for kind, targets in [("courses", courses), ("reviews", reviews)]:
        path = FEATURED + kind
        rows = api.call("GET", path)
        existing = {(row.get("course") or {}).get("id") if kind == "courses" else row["reviewId"] for row in rows}
        for target in targets:
            if target not in existing:
                api.call("POST", path, dict(targetId=target))
    prompts = {q["prompt"] for q in api.call("GET", DAILY)}
    for q in pool:
        if q["prompt"] not in prompts:
            api.call("POST", DAILY, q)




def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--demo-dates", action="store_true", help="Generate optional sample order date SQL for a demo database")
    parser.add_argument("--base-url", default=os.getenv("SEED_BASE_URL"))
    parser.add_argument("--feature-reviews", action="store_true", help="Feature the labelled sample reviews")
    args = parser.parse_args()
    sys.stdout.reconfigure(encoding="utf-8")
    keys = set(GROUPS) | {cohort.SALES, *timeline.PROGRAMMING}
    specs = {c["key"]: c for c in sp.load_courses(keys)}
    people = yaml.safe_load((sp.CONTENT / "people.yaml").read_text(encoding="utf-8"))
    pool = list(daily_pool())
    if specs.keys() != keys or sorted(x[0] for x in plan()) != sorted(p["handle"] for p in people["learners"]):
        raise ValueError("Workshop roster does not match the catalog")
    for handle, key, extra, handled, days in plan():
        print(f"{handle}: {key} complete, {extra} partial, handled={handled}, streak={days}")
    print(f"{len(pool)} daily questions")
    print(f"{len(keys)} courses, {sum(len(targets_for(*row[:3])) for row in plan())} orders in all")
    if not args.apply:
        return
    if not args.base_url:
        parser.error("--apply needs --base-url or SEED_BASE_URL")
    api = sp.Api(args.base_url)
    passwords = sp.accounts()
    admin = os.getenv("SEED_ADMIN_EMAIL") or input("Admin email: ").strip()
    password = os.getenv("SEED_ADMIN_PASSWORD") or getpass.getpass("Admin password: ")
    voucher = os.getenv("SEED_WORKSHOP_VOUCHER", sp.VOUCHER)

    def login(handle):
        email = f"{handle}@{people['email_domain']}"
        api.login(email, passwords[email], "WEB")
        if not user_id(api).startswith("c1c1"):
            raise RuntimeError("Unexpected account outside sample namespace")

    api.login(admin, password, "ADMIN", sp.totp_prompt)
    ids, catalog, users, orders = {}, {}, {}, []
    for key, spec in specs.items():
        login(spec["instructor"])
        mine = sp.rows_of(api.call("GET", "/api/v1/courses/mine", params={"size": 100}))
        matches = [x["id"] for x in mine if x["title"] == spec["title"] and x["publishStatus"] == "PUBLISHED"]
        if len(matches) != 1:
            raise RuntimeError(f"Expected one published workshop: {key}")
        ids[key] = matches[0]
        catalog[key] = curriculum(api, ids[key], spec)
    today = dt.datetime.now(dt.timezone(dt.timedelta(hours=7))).date()
    sql = ["START TRANSACTION;"]
    highlights = []
    for handle, key, extra, handled, days in plan():
        print(f"Processing {handle}")
        login(handle)
        cid = ids[key]
        users[handle] = user_id(api)
        targets = targets_for(handle, key, extra)
        for target in targets:
            oid = checkout(api, ids[target], voucher)
            orders.append((oid, users[handle], ids[target]))
        cohort.schedule(api, [ids[t] for t in targets[1:]], today, list(timeline.TRACKS).index(handle))
        study(api, ids[extra], specs[extra], catalog[extra], 1 if handled else 2)
        lessons = study(api, cid, specs[key], catalog[key], len(catalog[key]), not handled)
        cohort.note(api, cid, lessons[1], cohort.NOTES[key][int(handled)])
        if handle in cohort.WORK:
            sales = cohort.SALES
            study(api, ids[sales], specs[sales], catalog[sales], len(catalog[sales]), not handled)
            cohort.submit(api, handle, catalog[sales][-1]["id"])
        for index, course in enumerate(timeline.TRACKS[handle][1:]):
            items = catalog[course]
            # Leave hands-on exercises for the actual runner. Never fake passing labs.
            limit = 1 if index else next(i for i, item in enumerate(items) if item["lessonType"] == "QUIZ") + 1
            study(api, ids[course], specs[course], items, limit, not handled)
        sql.extend(timeline.activity(handle, users[handle], ids, catalog, targets, today))
        copy = specs[key]["discussion"]
        question, review, cert = discussion(api, cid, lessons, copy, handled)
        if handled:
            login(specs[key]["instructor"])
            respond(api, copy, question, review, cert)
            highlights.append(review["id"])
    from reconciliation import write_checks
    write_checks(sp.HERE / ".cache", ids, catalog, specs, orders, users, plan(), today)
    if args.demo_dates:
        timeline.write_dates(sp.HERE / ".cache", orders, users, today)
    login(specs[cohort.SALES]["instructor"])
    cohort.grade(api, users, catalog[cohort.SALES][-1]["id"])
    cohort.friends(api, login, users)
    output = sp.HERE / ".cache" / f"workshops-{today}.learningdb.sql"
    output.write_text("\n".join(sql + ["COMMIT;", ""]), encoding="utf-8")
    print(f"Review and import into learningdb: {output}")
    api.login(admin, password, "ADMIN", sp.totp_prompt)
    curate(api, [ids[k] for k in [*GROUPS, cohort.SALES, "fullstack-library", "dsa-window"]],
           highlights if args.feature_reviews else [], pool)
    print("After importing streaks and processing events, run .cache/check-*.sql in their respective databases.")


if __name__ == "__main__":
    main()
