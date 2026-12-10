-- The campus club features (owner: the campus realtime service) and their grants on the current published version of
-- each learner plan. campus.club.quiz is metered per UTC day (CALENDAR_DAY) by the campus service.
INSERT IGNORE INTO commerce_feature_registry
  (feature_key, owner_service, value_type, unit, reset_policies, saleable, active)
VALUES
  ('campus.club.create', 'campus', 'LIMIT', NULL, NULL, 1, 1),
  ('campus.club.capacity', 'campus', 'LIMIT', NULL, NULL, 1, 1),
  ('campus.club.quiz', 'campus', 'QUOTA', 'REQUEST', 'CALENDAR_DAY', 1, 1),
  ('campus.club.lecture', 'campus', 'BOOLEAN', NULL, NULL, 1, 1),
  ('campus.club.private', 'campus', 'BOOLEAN', NULL, NULL, 1, 1);

-- One row per plan and feature; a plan code missing from this database matches nothing, and the
-- (plan_version_id, feature_key) unique key makes a re-run a no-op.
INSERT IGNORE INTO plan_entitlement
  (id, plan_version_id, feature_key, grant_type, boolean_value, quota_limit,
   quota_unlimited, quota_unit, reset_policy)
SELECT UUID(), v.id, g.feature_key, g.grant_type, g.boolean_value, g.quota_limit,
       g.quota_unlimited, g.quota_unit, g.reset_policy
  FROM (
    SELECT 'LEARNER_FREE' AS plan_code, 'campus.club.create' AS feature_key, 'LIMIT' AS grant_type,
           NULL AS boolean_value, 1 AS quota_limit, 0 AS quota_unlimited, NULL AS quota_unit, NULL AS reset_policy
    UNION ALL SELECT 'LEARNER_FREE', 'campus.club.capacity', 'LIMIT', NULL, 10, 0, NULL, NULL
    UNION ALL SELECT 'LEARNER_FREE', 'campus.club.quiz', 'QUOTA', NULL, 5, 0, 'REQUEST', 'CALENDAR_DAY'
    UNION ALL SELECT 'LEARNER_FREE', 'campus.club.lecture', 'BOOLEAN', 0, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_FREE', 'campus.club.private', 'BOOLEAN', 0, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.club.create', 'LIMIT', NULL, 3, 0, NULL, NULL
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.club.capacity', 'LIMIT', NULL, 30, 0, NULL, NULL
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.club.quiz', 'QUOTA', NULL, 100, 0, 'REQUEST', 'CALENDAR_DAY'
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.club.lecture', 'BOOLEAN', 1, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.club.private', 'BOOLEAN', 0, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_MAX', 'campus.club.create', 'LIMIT', NULL, 10, 0, NULL, NULL
    UNION ALL SELECT 'LEARNER_MAX', 'campus.club.capacity', 'LIMIT', NULL, 80, 0, NULL, NULL
    UNION ALL SELECT 'LEARNER_MAX', 'campus.club.quiz', 'QUOTA', NULL, NULL, 1, 'REQUEST', 'CALENDAR_DAY'
    UNION ALL SELECT 'LEARNER_MAX', 'campus.club.lecture', 'BOOLEAN', 1, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_MAX', 'campus.club.private', 'BOOLEAN', 1, NULL, NULL, NULL, NULL
  ) g
  JOIN subscription_plan p ON p.code = g.plan_code
  JOIN subscription_plan_version v ON v.plan_id = p.id
 WHERE v.publication_status = 'PUBLISHED'
   AND v.version_number = (SELECT MAX(v2.version_number)
                             FROM subscription_plan_version v2
                            WHERE v2.plan_id = p.id AND v2.publication_status = 'PUBLISHED');
