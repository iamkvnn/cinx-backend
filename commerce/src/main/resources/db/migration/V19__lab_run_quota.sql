-- Monthly lab runs (learning.lab.runs, coding labs phase A): a learner's RUN or SUBMIT of a LAB lesson uses one.
-- Learner and creator plans of the same tier grant the same number; an instructor's checks of their own lab are not metered.
INSERT IGNORE INTO commerce_feature_registry
  (feature_key, owner_service, value_type, unit, reset_policies, saleable, active)
VALUES
  ('learning.lab.runs', 'learning', 'QUOTA', 'REQUEST', 'CALENDAR_MONTH', 1, 1);

CREATE TEMPORARY TABLE lab_run_grant (
  plan_code VARCHAR(80) NOT NULL,
  quota_limit BIGINT NOT NULL,
  plan_version_id VARCHAR(36),
  PRIMARY KEY (plan_code)
);

INSERT INTO lab_run_grant (plan_code, quota_limit)
VALUES
  ('LEARNER_FREE', 300),
  ('INSTRUCTOR_FREE', 300),
  ('LEARNER_PLUS', 3000),
  ('INSTRUCTOR_PRO', 3000),
  ('LEARNER_MAX', 10000),
  ('INSTRUCTOR_STUDIO', 10000);

UPDATE lab_run_grant g
  JOIN subscription_plan p ON p.code = g.plan_code
   SET g.plan_version_id = (SELECT v.id
                              FROM subscription_plan_version v
                             WHERE v.plan_id = p.id AND v.publication_status = 'PUBLISHED'
                             ORDER BY v.version_number DESC
                             LIMIT 1);

-- Learner Free may already hold the row from R__subscription_bootstrap; the number here wins.
UPDATE plan_entitlement e
  JOIN lab_run_grant g ON g.plan_version_id = e.plan_version_id AND e.feature_key = 'learning.lab.runs'
   SET e.quota_limit = g.quota_limit, e.quota_unlimited = 0;

INSERT IGNORE INTO plan_entitlement
  (id, plan_version_id, feature_key, grant_type, boolean_value, quota_limit,
   quota_unlimited, quota_unit, reset_policy)
SELECT UUID(), g.plan_version_id, 'learning.lab.runs', 'QUOTA', NULL, g.quota_limit, 0, 'REQUEST', 'CALENDAR_MONTH'
  FROM lab_run_grant g
 WHERE g.plan_version_id IS NOT NULL;

DROP TEMPORARY TABLE lab_run_grant;
