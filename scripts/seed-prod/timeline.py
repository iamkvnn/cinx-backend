"""Thirty local calendar days. Only exact sample identities and zero-total orders are eligible."""
import datetime as dt
import uuid

from reconciliation import quote

# Stable roster order, independent of YAML or API ordering.
TRACKS = {
    "hung-vo": (100, "java-stock", "dsa-window", "spring-books"),
    "linh-do": (30, "postgres", "fullstack-library"),
    "nam-bui": (99, "js-data", "react-state", "fullstack-library"),
    "bao-tran": (7, "java-stock", "spring-books"),
    "mai-dang": (3, "react-state", "js-data"),
    "duc-le": (29, "node-ops", "postgres", "spring-books"),
    "lan-pham": (14, "react-state", "fullstack-library", "js-data"),
    "khang-ho": (6, "dsa-window", "java-stock"),
    "yen-ly": (1, "js-data", "node-ops"),
    "thao-nguyen": (45, "postgres", "spring-books", "node-ops"),
}
PROGRAMMING = sorted({key for _, *keys in TRACKS.values() for key in keys})


def age(handle, position):
    """The first three orders of each learner jointly cover all 30 dates."""
    index = list(TRACKS).index(handle)
    if TRACKS[handle][0] >= 29:
        if position == 0:
            return 29
        if position == 3 and index:
            return 29 - index
    if position < 3:
        return 29 - index - position * 10
    return (index * 7 + position * 3) % 18 + 1


def sessions(handle, ids, catalog, targets, today):
    days = TRACKS[handle][0]
    index = list(TRACKS).index(handle)
    for ago in reversed(range(30)):
        # An intentional gap immediately before the current streak. Older sessions are intermittent.
        if ago >= days and (ago == days or (index + ago * 3) % 7 >= 3):
            continue
        eligible = [key for i, key in enumerate(targets) if age(handle, i) >= ago]
        if not eligible:
            continue
        key = eligible[(ago + index) % len(eligible)]
        lessons = catalog[key]
        lesson = lessons[min(len(lessons) - 1, (29-ago) * len(lessons) // 30)]
        day = today - dt.timedelta(days=ago)
        seconds = 360 + (index * 701 + ago * 113 + ago ** 2 * 19) % 2000
        hour = 8 + (ago + 3 * index) % 14
        end = dt.datetime.combine(day, dt.time(hour, (ago * 13 + index) % 60))
        if not ago:
            end = dt.datetime.combine(day, dt.time.min)
        yield ids[key], lesson["id"], day, seconds, end


def activity(handle, uid, ids, catalog, targets, today):
    days = TRACKS[handle][0]
    if not uid.startswith("c1c1"):
        raise ValueError("Only sample learners can receive activity")
    user = quote(uid)
    for cid, item, day, seconds, end in sessions(handle, ids, catalog, targets, today):
        ident = uuid.uuid5(uuid.NAMESPACE_URL, f"workshop:{uid}:{cid}:{day}")
        yield ("INSERT INTO learning_activity_daily "
               "(id,version,user_id,course_id,activity_date,active_seconds,last_activity_at,last_item_id) "
               f"VALUES ('{ident}',0,{user},{quote(cid)},'{day}',{seconds},'{end}',{quote(item)}) "
               "ON DUPLICATE KEY UPDATE version=version;")
    # Carry the pre-window portion of long streaks in the aggregate only.
    ident = uuid.uuid5(uuid.NAMESPACE_URL, f"workshop-streak:{uid}")
    yield ("INSERT INTO user_streak (id,version,user_id,current_streak,highest_streak,last_activity_date) "
           f"VALUES ('{ident}',0,{user},{days},{days},'{today}') ON DUPLICATE KEY UPDATE "
           f"current_streak=IF(last_activity_date>'{today}',current_streak,{days}),"
           f"highest_streak=GREATEST(COALESCE(highest_streak,0),{days}),"
           f"last_activity_date=GREATEST(COALESCE(last_activity_date,'{today}'),'{today}'),version=version+1;")
    for key in targets:
        course = quote(ids[key])
        yield f"""UPDATE course_learner_row r JOIN (
 SELECT SUM(active_seconds) seconds_total, MAX(last_activity_at) last_seen FROM learning_activity_daily
 WHERE user_id={user} AND course_id={course}
) a ON a.last_seen IS NOT NULL SET r.active_seconds=a.seconds_total,r.last_activity_at=a.last_seen
WHERE r.user_id={user} AND r.course_id={course};"""


def write_dates(directory, orders, users, today):
    """Optional demo-only scripts. Never update payment records or change amounts."""
    positions = {user: 0 for user in users.values()}
    names = {user: handle for handle, user in users.items()}
    rows = []
    for oid, uid, cid in orders:
        if not uid.startswith("c1c1") or uid not in names:
            raise ValueError("Unknown sample learner")
        ago = age(names[uid], positions[uid])
        positions[uid] += 1
        day = today - dt.timedelta(days=ago)
        stamp = dt.datetime.combine(day, dt.time(7, len(rows) % 60)) if ago else dt.datetime.combine(day, dt.time.min)
        rows.append(f"({quote(oid)},{quote(uid)},{quote(cid)},'{stamp}')")
    prefix = """-- Optional demo dates. Use only on an isolated demonstration dataset.
DROP TEMPORARY TABLE IF EXISTS workshop_dates;
CREATE TEMPORARY TABLE workshop_dates (
 oid VARCHAR(255) PRIMARY KEY, uid VARCHAR(255), cid VARCHAR(255), stamp DATETIME
);
INSERT INTO workshop_dates VALUES
""" + ",\n".join(rows) + ";\nSTART TRANSACTION;\n"
    scripts = {
        "commercedb": """UPDATE commerce_order o JOIN workshop_dates d ON d.oid=o.id AND d.uid=o.user_id
 JOIN commerce_order_item i ON i.order_id=o.id AND i.course_id=d.cid
 JOIN voucher_redemption v ON v.order_id=o.id AND v.user_id=d.uid
 SET o.created_at=d.stamp,o.paid_at=d.stamp,v.consumed_at=d.stamp
 WHERE o.total_amount=0 AND o.original_amount=o.discount_amount AND o.status='PAID';""",
        "learningdb": """UPDATE course_entitlement t JOIN workshop_dates d
 ON d.oid=t.source_order_id AND d.uid=t.user_id AND d.cid=t.course_id
 JOIN course_access_grant g ON g.user_id=d.uid AND g.course_id=d.cid AND g.source='PURCHASE' AND g.source_reference=d.oid
 JOIN course_enrollment n ON n.user_id=d.uid AND n.course_id=d.cid AND n.access_source_at_enrollment='PURCHASE'
 LEFT JOIN course_learner_row r ON r.user_id=d.uid AND r.course_id=d.cid
 SET t.granted_at=d.stamp,g.valid_from=d.stamp,n.enrolled_at=d.stamp,r.joined_at=d.stamp;""",
        "reportingdb": """UPDATE order_projection o JOIN workshop_dates d ON d.oid=o.order_id AND d.uid=o.user_id
 JOIN enrollment_projection e ON e.user_id=d.uid AND e.course_id=d.cid
 SET o.order_date=d.stamp,e.granted_at=d.stamp
 WHERE o.status='PAID' AND o.total_price=o.discounted;
INSERT INTO course_title_projection (course_id,title,updated_at)
SELECT c.id,c.title,UTC_TIMESTAMP(6) FROM learningdb.course c
JOIN (SELECT DISTINCT cid FROM workshop_dates) d ON d.cid=c.id
WHERE c.status='PUBLISHED'
ON DUPLICATE KEY UPDATE title=VALUES(title),updated_at=VALUES(updated_at);
INSERT INTO order_line_projection (id,order_id,course_id,title,allocated_amount,platform_fee_percent)
SELECT CONCAT(i.order_id,':',i.course_id),i.order_id,i.course_id,i.title_snapshot,
       COALESCE(i.allocated_amount,i.price_snapshot),COALESCE(i.platform_fee_percent,0)
FROM commercedb.commerce_order_item i
JOIN commercedb.commerce_order c ON c.id=i.order_id AND c.status='PAID'
JOIN workshop_dates d ON d.oid=i.order_id AND d.uid=c.user_id AND d.cid=i.course_id
ON DUPLICATE KEY UPDATE title=VALUES(title),allocated_amount=VALUES(allocated_amount),
                        platform_fee_percent=VALUES(platform_fee_percent);
UPDATE order_projection o JOIN (
 SELECT order_id,SUM(ROUND(allocated_amount*platform_fee_percent/100,2)) AS fee
 FROM order_line_projection GROUP BY order_id
) l ON l.order_id=o.order_id
SET o.platform_fee=l.fee WHERE o.status='PAID';""",
    }
    for db, sql in scripts.items():
        (directory / f"demo-dates-{today}.{db}.sql").write_text(
            prefix + sql + "\nCOMMIT;\nDROP TEMPORARY TABLE workshop_dates;\n", encoding="utf-8")
