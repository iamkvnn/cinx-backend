-- Least-privilege ENVIRONMENT labs (coding labs phase D.2): studio.lab.environment.root lets an instructor give a lab the ROOT
-- machine profile (Studio only); studio.lab.test-machine-minutes meters an instructor's test machines per calendar month.
-- Learner plans grant neither; a plan code missing from this database matches nothing.
INSERT IGNORE INTO commerce_feature_registry
  (feature_key, owner_service, value_type, unit, reset_policies, saleable, active)
VALUES
  ('studio.lab.environment.root', 'learning', 'BOOLEAN', NULL, NULL, 1, 1),
  ('studio.lab.test-machine-minutes', 'learning', 'QUOTA', 'MINUTE', 'CALENDAR_MONTH', 1, 1);

CREATE TEMPORARY TABLE lab_profile_grant (
  plan_code VARCHAR(80) NOT NULL,
  feature_key VARCHAR(160) NOT NULL,
  grant_type VARCHAR(20) NOT NULL,
  boolean_value TINYINT(1),
  quota_limit BIGINT,
  quota_unit VARCHAR(40),
  reset_policy VARCHAR(40),
  plan_version_id VARCHAR(36),
  PRIMARY KEY (plan_code, feature_key)
);

INSERT INTO lab_profile_grant (plan_code, feature_key, grant_type, boolean_value, quota_limit, quota_unit, reset_policy)
VALUES
  ('INSTRUCTOR_FREE', 'studio.lab.environment.root', 'BOOLEAN', 0, NULL, NULL, NULL),
  ('INSTRUCTOR_PRO', 'studio.lab.environment.root', 'BOOLEAN', 0, NULL, NULL, NULL),
  ('INSTRUCTOR_STUDIO', 'studio.lab.environment.root', 'BOOLEAN', 1, NULL, NULL, NULL),
  ('INSTRUCTOR_FREE', 'studio.lab.test-machine-minutes', 'QUOTA', NULL, 120, 'MINUTE', 'CALENDAR_MONTH'),
  ('INSTRUCTOR_PRO', 'studio.lab.test-machine-minutes', 'QUOTA', NULL, 1200, 'MINUTE', 'CALENDAR_MONTH'),
  ('INSTRUCTOR_STUDIO', 'studio.lab.test-machine-minutes', 'QUOTA', NULL, 3000, 'MINUTE', 'CALENDAR_MONTH');

UPDATE lab_profile_grant g
  JOIN subscription_plan p ON p.code = g.plan_code
   SET g.plan_version_id = (SELECT v.id
                              FROM subscription_plan_version v
                             WHERE v.plan_id = p.id AND v.publication_status = 'PUBLISHED'
                             ORDER BY v.version_number DESC
                             LIMIT 1);

-- The (plan_version_id, feature_key) unique key makes a re-run a no-op.
INSERT IGNORE INTO plan_entitlement
  (id, plan_version_id, feature_key, grant_type, boolean_value, quota_limit,
   quota_unlimited, quota_unit, reset_policy)
SELECT UUID(), g.plan_version_id, g.feature_key, g.grant_type, g.boolean_value, g.quota_limit,
       CASE WHEN g.grant_type = 'QUOTA' THEN 0 ELSE NULL END, g.quota_unit, g.reset_policy
  FROM lab_profile_grant g
 WHERE g.plan_version_id IS NOT NULL;

DROP TEMPORARY TABLE lab_profile_grant;
