"""Read-only post-seed diagnostics. Each query returns only missing or inconsistent records."""
import re
import cohort


def quote(value):
    if not isinstance(value, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,255}", value):
        raise ValueError(f"Missing or invalid identifier: {value!r}")
    return "'" + value + "'"


def expected(rows):
    if not rows:
        raise ValueError("Empty expected set")
    return "WITH expected AS (\n" + "\nUNION ALL\n".join("SELECT " + row for row in rows) + "\n)\n"


def write_checks(directory, ids, catalog, specs, orders, users, roster, day):
    def save(database, sql):
        (directory / f"check-{database}.sql").write_text(sql.strip() + "\n", encoding="utf-8")

    if len({oid for oid, _, _ in orders}) != len(orders):
        raise ValueError("Expected one separate order per enrollment")
    prices = {cid: specs[k].get("discounted") or specs[k]["price"] for k, cid in ids.items()}
    rows = expected([f"{quote(oid)} oid, {quote(uid)} uid, {quote(cid)} cid, {int(prices[cid])} amount"
                     for oid, uid, cid in orders])
    save("commercedb", rows + """
SELECT e.* FROM expected e
LEFT JOIN commerce_order o ON o.id=e.oid AND o.user_id=e.uid AND o.status='PAID'
 AND o.original_amount=e.amount AND o.discount_amount=e.amount AND o.total_amount=0 AND o.paid_at IS NOT NULL
LEFT JOIN commerce_order_item i ON i.order_id=o.id AND i.course_id=e.cid
WHERE i.id IS NULL;""")
    save("reportingdb", rows + """
SELECT e.* FROM expected e
LEFT JOIN order_projection p ON p.order_id=e.oid AND p.user_id=e.uid AND p.status='PAID'
 AND p.total_price=e.amount AND p.discounted=e.amount AND p.order_date IS NOT NULL
LEFT JOIN enrollment_projection n ON n.user_id=e.uid AND n.course_id=e.cid
LEFT JOIN order_line_projection l ON l.order_id=e.oid AND l.course_id=e.cid AND l.title IS NOT NULL
LEFT JOIN course_title_projection t ON t.course_id=e.cid AND t.title IS NOT NULL
WHERE p.order_id IS NULL OR n.id IS NULL OR l.id IS NULL OR t.course_id IS NULL;""")
    members = list(users.values())
    pairs = expected([f"{quote(uid)} sender_id, {quote(members[(i+d) % len(members)])} receiver_id, {int(d==1)} accepted"
                      for i, uid in enumerate(members) for d in (1, 3)])
    save("userdb", pairs + """
SELECT e.* FROM expected e
LEFT JOIN friendship f ON f.user_low=LEAST(sender_id,receiver_id) AND f.user_high=GREATEST(sender_id,receiver_id)
LEFT JOIN friend_request r ON r.from_user_id=sender_id AND r.to_user_id=receiver_id AND r.status='PENDING'
WHERE (accepted=1 AND f.user_low IS NULL) OR (accepted=0 AND r.id IS NULL);""")
    queue = expected([f"{quote(users[h])} uid, {quote(ids[k])} cid, {int(done)} handled, {days} streak"
                      for h, k, _, done, days in roster])
    submissions = expected([f"{quote(users[h])} uid, {sum(points) if points else 'NULL'} grade"
                            for h, (_, _, points, _) in cohort.WORK.items()])
    assignment = quote(catalog[cohort.SALES][-1]["id"])
    labs = expected([f"{quote(x['id'])} lid" for items in catalog.values() for x in items if x["lessonType"] == "LAB"])
    save("learningdb", rows + """
SELECT e.* FROM expected e
LEFT JOIN course_entitlement t ON t.source_order_id=e.oid AND t.course_id=e.cid AND t.user_id=e.uid
LEFT JOIN course_enrollment n ON n.course_id=e.cid AND n.user_id=e.uid AND n.status='ACTIVE'
LEFT JOIN course_progress p ON p.course_id=e.cid AND p.user_id=e.uid AND p.completed_items>0
WHERE t.id IS NULL OR n.id IS NULL OR p.id IS NULL;
""" + queue + f"""
SELECT e.*,c.status,s.current_streak FROM expected e
LEFT JOIN certificate_request c ON c.user_id=e.uid AND c.course_id=e.cid
LEFT JOIN user_streak s ON s.user_id=e.uid
LEFT JOIN review r ON r.user_id=e.uid AND r.course_id=e.cid
LEFT JOIN review_replies rr ON rr.review_id=r.id
WHERE c.id IS NULL OR c.status<>IF(e.handled=1,'APPROVED','PENDING')
 OR s.id IS NULL OR s.current_streak<>e.streak OR s.last_activity_date<>'{day.isoformat()}'
 OR r.id IS NULL OR (rr.id IS NOT NULL)<>e.handled
 OR NOT EXISTS (SELECT 1 FROM course_questions q WHERE q.user_id=e.uid AND q.course_id=e.cid
    AND EXISTS (SELECT 1 FROM course_answers a WHERE a.question_id=q.id)=e.handled)
 OR NOT EXISTS (SELECT 1 FROM course_progress p WHERE p.user_id=e.uid AND p.course_id=e.cid AND p.is_passed=1)
 OR NOT EXISTS (SELECT 1 FROM lesson_notes l WHERE l.user_id=e.uid AND l.course_id=e.cid)
 OR NOT EXISTS (SELECT 1 FROM study_plan p WHERE p.user_id=e.uid)
 OR NOT EXISTS (SELECT 1 FROM user_daily_goal g WHERE g.user_id=e.uid AND g.goal_date='{day.isoformat()}'
    AND g.goal_type='LEARNING_ITEMS_COMPLETED');
""" + submissions + f"""
SELECT e.*,a.score FROM expected e
LEFT JOIN assignment_submission a ON a.user_id=e.uid AND a.assignment_id={assignment}
WHERE a.id IS NULL OR NOT (a.score <=> e.grade);
""" + labs + """
SELECT e.* FROM expected e LEFT JOIN lab_release l ON l.lesson_id=e.lid AND l.status='PUBLISHED'
WHERE l.id IS NULL;""")
    courses = expected([f"{quote(cid)} cid, {len(specs[k]['sections'])+1} chunks"
                        for k, cid in ids.items()])
    lessons = expected([f"{quote(ids[k])} cid, {quote(x['id'])} lid"
                        for k, items in catalog.items() for x in items])
    save("recommendation", courses + """
SELECT e.cid,e.chunks,COUNT(c.id) actual FROM expected e
LEFT JOIN courses p ON p.id=e.cid AND p.status='PUBLISHED'
LEFT JOIN course_chunks c ON c.course_id=p.id
GROUP BY e.cid,e.chunks
HAVING COUNT(c.id)<>e.chunks OR MIN(JSON_LENGTH(c.embedding))<1
 OR MIN(JSON_LENGTH(c.embedding))<>MAX(JSON_LENGTH(c.embedding))
 OR SUM(JSON_TYPE(c.embedding)='ARRAY')<>e.chunks;
""" + lessons + """
SELECT e.* FROM expected e WHERE NOT EXISTS
 (SELECT 1 FROM course_chunks c WHERE c.course_id=e.cid AND JSON_CONTAINS(c.lesson_ids,JSON_QUOTE(e.lid)));""")
    videos = expected([f"{quote(ids[k])} cid, {quote(x['id'])} lid"
                       for k, items in catalog.items() for x in items if x["lessonType"] == "VIDEO"])
    save("assistant", videos + """
SELECT e.* FROM expected e WHERE NOT EXISTS (
 SELECT 1 FROM knowledge_document d JOIN knowledge_chunk c ON c.document_id=d.id
 WHERE d.namespace=e.cid AND d.source_type='TRANSCRIPT' AND split_part(d.id, ':', 3)=e.lid
 AND vector_dims(c.embedding)>0 AND length(trim(c.content))>0);""")
