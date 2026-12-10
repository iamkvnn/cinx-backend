-- Monthly minutes of ENVIRONMENT lab machines (learning.lab.environment-minutes, coding labs phase D): a session's length
-- is held when it starts and the minutes used are charged when it ends. Learner and creator plans of the same tier grant
-- the same number; an instructor's test machine is not metered.
INSERT IGNORE INTO commerce_feature_registry
  (feature_key, owner_service, value_type, unit, reset_policies, saleable, active)
VALUES
  ('learning.lab.environment-minutes', 'learning', 'QUOTA', 'MINUTE', 'CALENDAR_MONTH', 1, 1);

CREATE TEMPORARY TABLE lab_env_grant (
  plan_code VARCHAR(80) NOT NULL,
  quota_limit BIGINT NOT NULL,
  plan_version_id VARCHAR(36),
  PRIMARY KEY (plan_code)
);

INSERT INTO lab_env_grant (plan_code, quota_limit)
VALUES
  ('LEARNER_FREE', 120),
  ('INSTRUCTOR_FREE', 120),
  ('LEARNER_PLUS', 1200),
  ('INSTRUCTOR_PRO', 1200),
  ('LEARNER_MAX', 3000),
  ('INSTRUCTOR_STUDIO', 3000);

UPDATE lab_env_grant g
  JOIN subscription_plan p ON p.code = g.plan_code
   SET g.plan_version_id = (SELECT v.id
                              FROM subscription_plan_version v
                             WHERE v.plan_id = p.id AND v.publication_status = 'PUBLISHED'
                             ORDER BY v.version_number DESC
                             LIMIT 1);

-- Learner Free may already hold the row from R__subscription_bootstrap; the number here wins.
UPDATE plan_entitlement e
  JOIN lab_env_grant g ON g.plan_version_id = e.plan_version_id AND e.feature_key = 'learning.lab.environment-minutes'
   SET e.quota_limit = g.quota_limit, e.quota_unlimited = 0;

INSERT IGNORE INTO plan_entitlement
  (id, plan_version_id, feature_key, grant_type, boolean_value, quota_limit,
   quota_unlimited, quota_unit, reset_policy)
SELECT UUID(), g.plan_version_id, 'learning.lab.environment-minutes', 'QUOTA', NULL, g.quota_limit, 0, 'MINUTE', 'CALENDAR_MONTH'
  FROM lab_env_grant g
 WHERE g.plan_version_id IS NOT NULL;

DROP TEMPORARY TABLE lab_env_grant;
