-- Quotas of CozX's background suggestions and of automatic subtitles, one per feature, on each plan's current version.
-- Plans without a creator line get the Free creator values: instructors sit on Learner Free today.
INSERT IGNORE INTO commerce_feature_registry
  (feature_key, owner_service, value_type, unit, reset_policies, saleable, active)
VALUES
  ('assistant.course-checks', 'assistant', 'QUOTA', 'REQUEST', 'CALENDAR_MONTH', 1, 1),
  ('assistant.qna-drafts', 'assistant', 'QUOTA', 'REQUEST', 'CALENDAR_MONTH', 1, 1),
  ('assistant.grading-suggestions', 'assistant', 'QUOTA', 'REQUEST', 'CALENDAR_MONTH', 1, 1),
  ('learning.instructor.subtitle.max-video-minutes', 'learning', 'LIMIT', NULL, NULL, 1, 1);

-- Subtitle minutes are sold from now on.
UPDATE commerce_feature_registry
   SET saleable = 1
 WHERE feature_key = 'learning.instructor.subtitle.minutes';

CREATE TEMPORARY TABLE ai_quota_grant (
  plan_code VARCHAR(80) NOT NULL,
  feature_key VARCHAR(160) NOT NULL,
  grant_type VARCHAR(20) NOT NULL,
  quota_limit BIGINT NOT NULL,
  quota_unit VARCHAR(40),
  reset_policy VARCHAR(40),
  plan_version_id VARCHAR(36),
  PRIMARY KEY (plan_code, feature_key)
);

-- Free: 2 checks, 10 drafts, no grading, 50 minutes, videos up to 15 minutes.
INSERT INTO ai_quota_grant (plan_code, feature_key, grant_type, quota_limit, quota_unit, reset_policy)
SELECT p.plan_code, g.feature_key, g.grant_type, g.quota_limit, g.quota_unit, g.reset_policy
  FROM (SELECT 'LEARNER_FREE' AS plan_code UNION ALL SELECT 'LEARNER_PLUS' UNION ALL SELECT 'LEARNER_MAX'
        UNION ALL SELECT 'INSTRUCTOR_FREE') p
 CROSS JOIN (
   SELECT 'assistant.course-checks' AS feature_key, 'QUOTA' AS grant_type, 2 AS quota_limit,
          'REQUEST' AS quota_unit, 'CALENDAR_MONTH' AS reset_policy
   UNION ALL SELECT 'assistant.qna-drafts', 'QUOTA', 10, 'REQUEST', 'CALENDAR_MONTH'
   UNION ALL SELECT 'assistant.grading-suggestions', 'QUOTA', 0, 'REQUEST', 'CALENDAR_MONTH'
   UNION ALL SELECT 'learning.instructor.subtitle.minutes', 'QUOTA', 50, 'MINUTE', 'CALENDAR_MONTH'
   UNION ALL SELECT 'learning.instructor.subtitle.max-video-minutes', 'LIMIT', 15, NULL, NULL
 ) g;

INSERT INTO ai_quota_grant (plan_code, feature_key, grant_type, quota_limit, quota_unit, reset_policy)
VALUES
  ('INSTRUCTOR_PRO', 'assistant.course-checks', 'QUOTA', 10, 'REQUEST', 'CALENDAR_MONTH'),
  ('INSTRUCTOR_PRO', 'assistant.qna-drafts', 'QUOTA', 80, 'REQUEST', 'CALENDAR_MONTH'),
  ('INSTRUCTOR_PRO', 'assistant.grading-suggestions', 'QUOTA', 50, 'REQUEST', 'CALENDAR_MONTH'),
  ('INSTRUCTOR_PRO', 'learning.instructor.subtitle.minutes', 'QUOTA', 500, 'MINUTE', 'CALENDAR_MONTH'),
  ('INSTRUCTOR_PRO', 'learning.instructor.subtitle.max-video-minutes', 'LIMIT', 60, NULL, NULL),
  ('INSTRUCTOR_STUDIO', 'assistant.course-checks', 'QUOTA', 30, 'REQUEST', 'CALENDAR_MONTH'),
  ('INSTRUCTOR_STUDIO', 'assistant.qna-drafts', 'QUOTA', 250, 'REQUEST', 'CALENDAR_MONTH'),
  ('INSTRUCTOR_STUDIO', 'assistant.grading-suggestions', 'QUOTA', 150, 'REQUEST', 'CALENDAR_MONTH'),
  ('INSTRUCTOR_STUDIO', 'learning.instructor.subtitle.minutes', 'QUOTA', 1500, 'MINUTE', 'CALENDAR_MONTH'),
  ('INSTRUCTOR_STUDIO', 'learning.instructor.subtitle.max-video-minutes', 'LIMIT', 180, NULL, NULL);

UPDATE ai_quota_grant g
  JOIN subscription_plan p ON p.code = g.plan_code
   SET g.plan_version_id = (SELECT v.id
                              FROM subscription_plan_version v
                             WHERE v.plan_id = p.id AND v.publication_status = 'PUBLISHED'
                             ORDER BY v.version_number DESC
                             LIMIT 1);

-- Learner Free already grants 0 subtitle minutes (R__subscription_bootstrap); every other row is new.
UPDATE plan_entitlement e
  JOIN ai_quota_grant g ON g.plan_version_id = e.plan_version_id AND g.feature_key = e.feature_key
   SET e.quota_limit = g.quota_limit, e.quota_unlimited = 0;

INSERT IGNORE INTO plan_entitlement
  (id, plan_version_id, feature_key, grant_type, boolean_value, quota_limit,
   quota_unlimited, quota_unit, reset_policy)
SELECT UUID(), g.plan_version_id, g.feature_key, g.grant_type, NULL, g.quota_limit, 0, g.quota_unit, g.reset_policy
  FROM ai_quota_grant g
 WHERE g.plan_version_id IS NOT NULL;

DROP TEMPORARY TABLE ai_quota_grant;
