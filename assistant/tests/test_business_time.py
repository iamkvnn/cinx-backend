"""A day or a month a person is counted in is a Vietnam one, so a quota resets at 00:00 in Vietnam, not at 07:00."""

import unittest
from datetime import datetime, timezone
from types import SimpleNamespace

from app.billing.credits import period_end, period_key
from app.core.business_time import business_now, business_today

MONTHLY = SimpleNamespace(reset_policy="CALENDAR_MONTH", period_start=None, period_end=None)


def utc(*parts):
    return datetime(*parts, tzinfo=timezone.utc)


class BusinessTimeTest(unittest.TestCase):
    def test_a_day_starts_at_midnight_in_vietnam_not_in_utc(self):
        self.assertEqual(str(business_today(utc(2026, 12, 19, 20, 30))), "2026-12-20")
        self.assertEqual(str(business_today(utc(2026, 12, 19, 16, 59, 59))), "2026-12-19")

    def test_a_time_without_a_zone_is_taken_as_utc(self):
        self.assertEqual(business_now(datetime(2026, 12, 19, 20, 30)).hour, 3)

    def test_the_monthly_credit_period_turns_over_at_midnight_in_vietnam(self):
        self.assertEqual(period_key(MONTHLY, utc(2026, 11, 30, 16, 59)), "CM:2026-11")
        self.assertEqual(period_key(MONTHLY, utc(2026, 11, 30, 17, 0)), "CM:2026-12")

    def test_credits_come_back_at_midnight_in_vietnam_on_the_first(self):
        self.assertEqual(period_end(MONTHLY, utc(2026, 11, 15, 8)), utc(2026, 11, 30, 17))
        self.assertEqual(period_end(MONTHLY, utc(2026, 12, 31, 20)), utc(2027, 1, 31, 17))


if __name__ == "__main__":
    unittest.main()
