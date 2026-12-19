# Time zones and business days

How a time is stored, and which day a person is counted in. One rule for every service.

- **Stored times are UTC.** An instant on the wire is ISO-8601 with `Z`; a `DATETIME` column holds the UTC wall time.
  Each Java service with a database pins the JVM in `main` (`TimeZone.setDefault(UTC)`), the images set `TZ=UTC`, and the
  unit tests run in UTC (`test.timezone` in the root `pom.xml`), so no result depends on the machine's zone.
- **A day or a month a person is counted in is a Vietnam day or month** (`Asia/Ho_Chi_Minh`): the daily goal, the streak,
  the daily quiz, statistics ranges, a daily or monthly quota. Do not call `LocalDate.now()` for it.
  - Java: `BusinessTime` in `common` (`today()`, `today(clock)`, `dayOf(instant)`, `startOf(day)`, and `ZONE_ID` for an annotation).
  - assistant: `app/core/business_time.py`. campus: `periodOf` in `src/quota.ts`. Both use a fixed +07:00 offset, which is exact
    because Vietnam has no daylight saving, so the images need no tz database.
- A quota that resets by the day or the month therefore resets at 00:00 in Vietnam, not at 07:00.
- Do not use `ZoneId.systemDefault()` or a naive `datetime.now()`. A stored `LocalDateTime` becomes an instant with `ZoneOffset.UTC`.
- Try a test in another zone: `mvn test -Dtest.timezone=Pacific/Kiritimati`.
- What a client shows for an instant (a deadline, an event time) follows the device; a date such as `2026-12-19` from the server
  is a plain calendar value and is never shifted.
