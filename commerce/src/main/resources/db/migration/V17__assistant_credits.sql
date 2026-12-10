-- One CozX credit pool per account: assistant.credits replaces the learner (recommendation.agent.requests) and
-- instructor (assistant.instructor.credits) pools. No usage is stored yet, so grants are re-keyed in place.
INSERT IGNORE INTO commerce_feature_registry
  (feature_key, owner_service, value_type, unit, reset_policies, saleable, active)
VALUES
  ('assistant.credits', 'assistant', 'QUOTA', 'CREDIT', 'CALENDAR_MONTH,SUBSCRIPTION_PERIOD', 1, 1);

UPDATE plan_entitlement
   SET feature_key = 'assistant.credits'
 WHERE feature_key = 'recommendation.agent.requests';

DELETE FROM plan_entitlement
 WHERE feature_key = 'assistant.instructor.credits';

-- Kept for the foreign key of any historical row, but no longer grantable.
UPDATE commerce_feature_registry
   SET active = 0
 WHERE feature_key IN ('recommendation.agent.requests', 'assistant.instructor.credits');

-- Monthly credits per plan on its current published version; an instructor plan includes its learner plan's credits.
-- A plan code missing from this database (only LEARNER_FREE is seeded) simply matches nothing.
CREATE TEMPORARY TABLE assistant_credit_grant (
  plan_code VARCHAR(80) NOT NULL PRIMARY KEY,
  quota_limit BIGINT NOT NULL,
  plan_version_id VARCHAR(36)
);

INSERT INTO assistant_credit_grant (plan_code, quota_limit)
VALUES ('LEARNER_FREE', 300), ('LEARNER_PLUS', 2000), ('LEARNER_MAX', 6000),
       ('INSTRUCTOR_FREE', 300), ('INSTRUCTOR_PRO', 4000), ('INSTRUCTOR_STUDIO', 12000);

UPDATE assistant_credit_grant g
  JOIN subscription_plan p ON p.code = g.plan_code
   SET g.plan_version_id = (SELECT v.id
                              FROM subscription_plan_version v
                             WHERE v.plan_id = p.id AND v.publication_status = 'PUBLISHED'
                             ORDER BY v.version_number DESC
                             LIMIT 1);

UPDATE plan_entitlement e
  JOIN assistant_credit_grant g ON g.plan_version_id = e.plan_version_id
   SET e.quota_limit = g.quota_limit, e.quota_unlimited = 0
 WHERE e.feature_key = 'assistant.credits';

-- A plan that had only the instructor pool has no row left to update.
INSERT IGNORE INTO plan_entitlement
  (id, plan_version_id, feature_key, grant_type, boolean_value, quota_limit,
   quota_unlimited, quota_unit, reset_policy)
SELECT UUID(), g.plan_version_id, 'assistant.credits', 'QUOTA', NULL, g.quota_limit, 0, 'CREDIT', 'CALENDAR_MONTH'
  FROM assistant_credit_grant g
 WHERE g.plan_version_id IS NOT NULL;

DROP TEMPORARY TABLE assistant_credit_grant;
