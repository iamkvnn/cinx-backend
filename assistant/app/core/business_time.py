"""The product's calendar: a day or a month a person is counted in is a Vietnam day or month.

Vietnam has no daylight saving, so a fixed +07:00 offset is exact and needs no tz database in the image.
Stored times stay UTC; only the boundary of a day or a month comes from here.
"""

from datetime import date, datetime, timedelta, timezone

BUSINESS_ZONE = timezone(timedelta(hours=7), "Asia/Ho_Chi_Minh")


def business_now(now: datetime | None = None) -> datetime:
    now = now or datetime.now(timezone.utc)
    return (now if now.tzinfo else now.replace(tzinfo=timezone.utc)).astimezone(BUSINESS_ZONE)


def business_today(now: datetime | None = None) -> date:
    return business_now(now).date()
