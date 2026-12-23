"""Commerce: vouchers, orders with their lines and payments, carts, wishlists and the free subscription of every user.

Every PAID order item becomes an enrollment, the same grant learning makes on CommerceOrderPaid.
"""
import datetime as dt
import hashlib
from decimal import ROUND_HALF_UP, Decimal

import content_vi as vi
from ids import sid
from world import Enrollment, World

PLATFORM_FEE = Decimal("30.00")
FREE_PLAN_VERSION = "00000000-0000-0000-0000-000000000104"
FREE_PLAN_ENTITLEMENTS = [
    # (feature_key, value_type, enabled, quota_limit, quota_unit, reset_policy) as R__subscription_bootstrap grants them
    ("learning.subscription-catalog.access", "BOOLEAN", False, None, None, None),
    ("learning.subscription-catalog.extended", "BOOLEAN", False, None, None, None),
    ("learning.offline-download", "BOOLEAN", False, None, None, None),
    ("learning.instructor.analytics.advanced", "BOOLEAN", False, None, None, None),
    ("learning.instructor.bulk-tools", "BOOLEAN", False, None, None, None),
    ("learning.instructor.subtitle.minutes", "QUOTA", None, 50, "MINUTE", "CALENDAR_MONTH"),
    ("learning.instructor.subtitle.max-video-minutes", "LIMIT", True, 15, None, None),
    ("recommendation.agent.advanced", "BOOLEAN", False, None, None, None),
    ("assistant.credits", "QUOTA", None, 300, "CREDIT", "CALENDAR_MONTH"),
    ("recommendation.instructor.authoring.requests", "QUOTA", None, 0, "REQUEST", "CALENDAR_MONTH"),
    ("assistant.course-checks", "QUOTA", None, 2, "REQUEST", "CALENDAR_MONTH"),
    ("assistant.qna-drafts", "QUOTA", None, 10, "REQUEST", "CALENDAR_MONTH"),
    ("assistant.grading-suggestions", "QUOTA", None, 0, "REQUEST", "CALENDAR_MONTH"),
    ("learning.lab.runs", "QUOTA", None, 300, "REQUEST", "CALENDAR_MONTH"),
    ("learning.lab.environment-minutes", "QUOTA", None, 120, "MINUTE", "CALENDAR_MONTH"),
]
CENT = Decimal("0.01")


def money(value) -> Decimal:
    return Decimal(str(value)).quantize(CENT, rounding=ROUND_HALF_UP)


PAID_ORDERS = 50
ORDER_DAYS = 90


def build(w: World):
    vouchers = _vouchers(w)
    _orders(w, vouchers)
    _carts_and_wishlists(w)
    _subscriptions(w)


def _vouchers(w: World) -> list[dict]:
    out = []
    for spec in vi.VOUCHERS:
        vid = sid("voucher", spec["code"])
        valid_from = w.now - dt.timedelta(days=175)
        valid_to = w.now - dt.timedelta(days=20) if spec.get("expired") else w.now + dt.timedelta(days=60)
        if spec["code"] == "TET2026":
            valid_from, valid_to = dt.datetime(2026, 1, 20), dt.datetime(2026, 2, 28)
        v = dict(spec, id=vid, valid_from=valid_from, valid_to=valid_to, used=0, per_user_used={}, row=None)
        v["row"] = w.store.add("commercedb", "voucher", id=vid, code=spec["code"], active=True, valid_from=valid_from,
                               valid_to=valid_to, discount_type=spec["type"], discount_value=money(spec["value"]),
                               max_discount_amount=money(spec["max"]) if spec["max"] is not None else None,
                               minimum_eligible_amount=money(spec["min_amount"]), minimum_eligible_items=spec.get("min_items", 0),
                               total_usage_limit=spec["limit"], used_count=0, per_user_limit=spec["per_user"],
                               first_purchase_only=spec["first"])
        out.append(v)
    return out


def _discount(v: dict, subtotal: Decimal) -> Decimal:
    if v["type"] == "FIXED":
        return min(money(v["value"]), subtotal)
    amount = (subtotal * Decimal(v["value"]) / Decimal(100)).quantize(CENT, rounding=ROUND_HALF_UP)
    return min(amount, money(v["max"])) if v["max"] is not None else amount


def _pick_voucher(w: World, vouchers, user, at, subtotal, items, has_paid) -> dict | None:
    candidates = [v for v in vouchers
                  if v["valid_from"] <= at <= v["valid_to"] and subtotal >= v["min_amount"]
                  and items >= v.get("min_items", 0) and v["used"] < v["limit"]
                  and v["per_user_used"].get(user.id, 0) < v["per_user"] and not (v["first"] and has_paid)]
    return w.rng.choice(candidates) if candidates else None


def _orders(w: World, vouchers):
    """PAID_ORDERS paid orders spread over ORDER_DAYS, then a few cancelled and pending ones."""
    learners = w.by_kind("learner")
    owned: dict[str, set[str]] = {u.id: set() for u in learners}
    paid: set[str] = set()

    def place(user, at, status):
        available = [c for c in w.live_courses if c.id not in owned[user.id] and c.published_at <= at]
        if not available:
            return False
        courses = w.rng.sample(available, min(len(available), w.rng.choices([1, 2], weights=[75, 25])[0]))
        _order(w, vouchers, user, courses, at, status, user.id in paid)
        if status == "PAID":
            paid.add(user.id)
            owned[user.id].update(c.id for c in courses)
        return True

    def moment(max_days, min_days):
        return w.now - dt.timedelta(minutes=w.rng.randint(int(min_days * 1440), int(max_days * 1440)))

    # everyone buys once at the start, so each learner has a history to show
    times = [moment(ORDER_DAYS, ORDER_DAYS - 12) for _ in learners]
    buyers = list(learners)
    for _ in range(PAID_ORDERS - len(learners)):
        times.append(moment(ORDER_DAYS - 12, 0.05))
        buyers.append(w.rng.choice(learners))
    for at, user in sorted(zip(times, buyers), key=lambda pair: pair[0]):
        place(user, at, "PAID")
    for status, count, days in (("CANCELLED", 5, ORDER_DAYS), ("PENDING", 3, 2)):
        for _ in range(count):
            place(w.rng.choice(learners), moment(days, 0.05), status)
    for c in w.live_courses:
        w.store.add("reportingdb", "course_title_projection", course_id=c.id, title=c.title, updated_at=c.published_at)
    for v in vouchers:
        v["row"]["used_count"] = v["used"]


def _order(w: World, vouchers, user, courses, at, status, has_paid):
    s = w.store
    order_id = sid("order", user.id, at.isoformat())
    subtotal = sum((money(c.effective_price) for c in courses), Decimal("0"))
    voucher = _pick_voucher(w, vouchers, user, at, subtotal, len(courses), has_paid) if w.rng.random() < 0.2 else None
    discount = _discount(voucher, subtotal) if voucher else Decimal("0.00")
    total = subtotal - discount
    paid_at = min(w.now, at + dt.timedelta(minutes=w.rng.randint(1, 9))) if status == "PAID" else None
    cancelled_at = min(w.now, at + dt.timedelta(hours=w.rng.randint(1, 30))) if status == "CANCELLED" else None
    s.add("commercedb", "commerce_order", id=order_id, user_id=user.id, total_amount=total, status=status,
          paid_at=paid_at, original_amount=subtotal, discount_amount=discount,
          voucher_code=voucher["code"] if voucher else None, voucher_discount_type=voucher["type"] if voucher else None,
          voucher_discount_value=money(voucher["value"]) if voucher else None,
          idempotency_key=sid("checkout", order_id),
          request_fingerprint=hashlib.sha256((voucher["code"].upper() if voucher else "NO_VOUCHER").encode()).hexdigest(),
          created_at=at, cancelled_at=cancelled_at)
    platform_fee = _lines(w, order_id, courses, subtotal, discount, status == "PAID")
    if voucher:
        _redeem(w, voucher, user, order_id, subtotal, discount, at)
    _payments(w, order_id, status, total, at, paid_at, cancelled_at)
    if status == "PAID":
        for c in courses:
            granted = min(w.now, paid_at + dt.timedelta(seconds=w.rng.randint(1, 20)))
            w.enrollments.append(Enrollment(user=user, course=c, at=granted, source="PURCHASE", order_id=order_id))
        s.add("reportingdb", "order_projection", order_id=order_id, user_id=user.id, total_price=subtotal,
              discounted=discount, status="PAID", order_date=paid_at, updated_at=paid_at,
              placed_at=at, paid_at=paid_at, platform_fee=platform_fee)
    else:
        # as reporting records a status change: the amount to pay, no discount, no fee
        s.add("reportingdb", "order_projection", order_id=order_id, user_id=user.id, total_price=total,
              discounted=Decimal("0.00"), status=status, order_date=at, updated_at=cancelled_at or at,
              placed_at=at, paid_at=None, platform_fee=None)


def _lines(w: World, order_id, courses, subtotal: Decimal, discount: Decimal, paid: bool) -> Decimal:
    """Writes the order's lines and returns the platform's share of them, rounded per line as reporting does."""
    shares, remaining, fee = [], discount, Decimal("0.00")
    for i, c in enumerate(courses):
        price = money(c.effective_price)
        if i == len(courses) - 1:
            share = remaining
        else:
            share = (discount * price / subtotal).quantize(CENT, rounding=ROUND_HALF_UP) if subtotal else Decimal("0.00")
            remaining -= share
        shares.append(share)
    for c, share in zip(courses, shares):
        price = money(c.effective_price)
        w.store.add("commercedb", "commerce_order_item", id=sid("order-item", order_id, c.id), order_id=order_id,
                    course_id=c.id, title_snapshot=c.title, price_snapshot=price, instructor_id=c.instructor.id,
                    allocated_amount=price - share, platform_fee_percent=PLATFORM_FEE)
        if paid:
            w.store.add("reportingdb", "order_line_projection", id=f"{order_id}:{c.id}", order_id=order_id, course_id=c.id,
                        title=c.title, allocated_amount=price - share, platform_fee_percent=PLATFORM_FEE)
        fee += ((price - share) * PLATFORM_FEE / Decimal(100)).quantize(CENT, rounding=ROUND_HALF_UP)
    return fee


def _redeem(w: World, v, user, order_id, subtotal, discount, at):
    v["used"] += 1
    v["per_user_used"][user.id] = v["per_user_used"].get(user.id, 0) + 1
    rid = sid("redemption", order_id)
    w.store.add("commercedb", "voucher_redemption", id=rid, voucher_id=v["id"], user_id=user.id, order_id=order_id,
                eligible_subtotal=subtotal, discount_amount=discount, consumed_at=at, first_purchase_claim=v["first"])
    if v["first"]:
        w.store.add("commercedb", "first_purchase_voucher_claim", user_id=user.id, redemption_id=rid, claimed_at=at)


def _payments(w: World, order_id, status, total, at, paid_at, cancelled_at):
    s = w.store
    if total <= 0:
        return  # a voucher covered everything: paid at once, no payment
    provider = w.rng.choices(["MOMO", "VNPAY", "STRIPE"], weights=[45, 35, 20])[0]
    ttl = dt.timedelta(minutes=31 if provider == "STRIPE" else 15)
    urls = {"MOMO": "https://test-payment.momo.vn/v2/gateway/pay?t=", "VNPAY": "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?vnp_TxnRef=",
            "STRIPE": "https://checkout.stripe.com/c/pay/cs_test_"}

    def attempt(n, state, created, updated):
        aid = sid("payment-attempt", order_id, n)
        ref = aid.replace("-", "")
        s.add("commercedb", "payment_attempt", id=aid, order_id=order_id, provider=provider, provider_reference=ref,
              status=state, amount=total, payment_url=urls[provider] + ref, expires_at=created + ttl, created_at=created,
              updated_at=updated)

    if status == "PAID":
        if w.rng.random() < 0.1:
            attempt(0, "FAILED", at, at + dt.timedelta(minutes=2))
        attempt(1, "PAID", at + dt.timedelta(minutes=1), paid_at)
        s.add("commercedb", "payment", id=sid("payment", order_id), order_id=order_id, provider=provider,
              provider_event_id=f"{provider.lower()}_evt_{sid('provider-event', order_id).replace('-', '')[:24]}",
              amount=total, paid_at=paid_at)
    elif status == "PENDING":
        if w.rng.random() < 0.7:
            attempt(0, "CREATED", at, at)
    elif w.rng.random() < 0.5:
        attempt(0, "FAILED", at, min(cancelled_at, at + dt.timedelta(minutes=10)))


def _free_enrollments(w: World):
    free = [c for c in w.live_courses if c.effective_price == 0]
    for user in w.by_kind("learner", "applicant"):
        for c in free:
            if w.rng.random() < 0.35:
                w.enrollments.append(Enrollment(user=user, course=c, at=w.between(max(user.created_at, c.published_at), w.now),
                                                source="ADMIN", order_id=None))


def _carts_and_wishlists(w: World):
    owned = {(e.user.id, e.course.id) for e in w.enrollments}
    paid = [c for c in w.live_courses if c.effective_price > 0]
    for user in w.by_kind("learner"):
        rest = [c for c in paid if (user.id, c.id) not in owned]
        if not rest:
            continue
        for c in w.rng.sample(rest, min(len(rest), w.rng.choice([0, 0, 1, 1, 2]))):
            w.store.add("commercedb", "cart_item", id=sid("cart", user.id, c.id), user_id=user.id, course_id=c.id,
                        added_at=w.ago(10))
        for c in w.rng.sample(rest, min(len(rest), w.rng.choice([0, 1, 2, 3]))):
            w.store.add("commercedb", "wishlist_item", id=sid("wishlist", user.id, c.id), user_id=user.id, course_id=c.id,
                        added_at=w.ago(60))


def first_of_next_month(at: dt.datetime) -> dt.datetime:
    return dt.datetime(at.year + (at.month == 12), at.month % 12 + 1, 1)


def _subscriptions(w: World):
    """Every user holds LEARNER_FREE, as SubscriptionProvisioningService assigns it, plus each service's copy of the snapshot."""
    s = w.store
    period_start = dt.datetime(w.now.year, w.now.month, 1)
    period_end = first_of_next_month(w.now)
    for u in [u for u in w.users if not u.external]:
        subject = sid("subject", u.id)
        sub = sid("subscription", u.id)
        created = u.created_at + dt.timedelta(seconds=5)
        # the free plan's current period covers today, so its entitlement lease (reconcileBy) is still open
        s.add("commercedb", "subscription_subject", id=subject, subject_type="USER", subject_reference=u.id, created_at=created)
        s.add("commercedb", "commerce_subscription", id=sub, subject_id=subject, plan_version_id=FREE_PLAN_VERSION, price_id=None,
              assignment_binding_id=None, origin="INTERNAL_FREE", provider=None,
              provider_account_key=None, provider_customer_ref=None, provider_subscription_ref=None, billing_status="ACTIVE",
              access_status="ACTIVE", current_period_start=max(created, period_start), current_period_end=period_end,
              trial_started_at=None, trial_ends_at=None, grace_started_at=None, grace_ends_at=None, cancel_at_period_end=False,
              canceled_at=None, ended_at=None, aggregate_version=1, optimistic_version=0, created_at=created, updated_at=created,
              provider_object_version=0)
        s.add("commercedb", "current_subject_subscription", subject_id=subject, subscription_slot_code="BASE",
              subscription_id=sub, active_command_id=None, active_command_started_at=created, optimistic_version=0)

        summary = [{"subscriptionId": sub, "subscriptionAggregateVersion": 1, "subscriptionSlot": "BASE",
                    "productLine": "LEARNING", "planCode": "LEARNER_FREE", "planVersion": 1}]
        snapshot = hashlib.sha256(f"{u.id}:{sub}:1".encode()).hexdigest()
        s.add("learningdb", "learning_user_entitlement_projection", user_id=u.id, subject_id=subject,
              source_summary_json=summary, entitlement_version=1, access_status="ACTIVE", effective_from=created,
              effective_until=None, reconcile_by=None, snapshot_hash=snapshot, optimistic_version=0, updated_at=created)
        s.add("notificationdb", "notification_entitlement_projection", user_id=u.id, entitlement_version=1,
              access_status="ACTIVE", valid_until=None, freshness_lease_until=None, updated_at=created)
        s.add("reportingdb", "reporting_entitlement_projection", user_id=u.id, entitlement_version=1, access_status="ACTIVE",
              updated_at=created)
        for key, vtype, enabled, limit, unit, reset in FREE_PLAN_ENTITLEMENTS:
            quota = vtype == "QUOTA"
            s.add("learningdb", "learning_user_feature_entitlement", user_id=u.id, feature_key=key, value_type=vtype,
                  enabled=enabled, quota_limit=limit, quota_unlimited=False if limit is not None else None, quota_unit=unit,
                  reset_policy=reset, quota_period_start=period_start if quota else None,
                  quota_period_end=period_end if quota else None, effective_until=None, updated_at=created)
            s.add("notificationdb", "notification_entitlement_feature_projection", user_id=u.id, feature_key=key,
                  enabled=bool(enabled) or quota, quota_limit=limit, entitlement_version=1)
            s.add("reportingdb", "reporting_entitlement_feature_projection", user_id=u.id, feature_key=key,
                  enabled=bool(enabled) or quota, quota_limit=limit, entitlement_version=1)
