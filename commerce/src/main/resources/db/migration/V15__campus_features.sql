-- The campus features (owner: the campus realtime service) and their grants on the current published version of
-- each learner plan. LIMIT is a cap that is not metered: it keeps quota_limit/quota_unlimited and has no unit or reset.
INSERT IGNORE INTO commerce_feature_registry
  (feature_key, owner_service, value_type, unit, reset_policies, saleable, active)
VALUES
  ('campus.zone.host', 'campus', 'BOOLEAN', NULL, NULL, 1, 1),
  ('campus.zone.capacity', 'campus', 'LIMIT', NULL, NULL, 1, 1),
  ('campus.quiz.sessions', 'campus', 'QUOTA', 'REQUEST', 'CALENDAR_MONTH', 1, 1),
  ('campus.events.scheduled', 'campus', 'QUOTA', 'REQUEST', 'CALENDAR_MONTH', 1, 1),
  ('campus.lecture-hall', 'campus', 'BOOLEAN', NULL, NULL, 1, 1),
  ('campus.leaderboard', 'campus', 'BOOLEAN', NULL, NULL, 1, 1);

-- One row per plan and feature; a plan code missing from this database (Plus and Max are created through the admin
-- API) simply matches nothing. The (plan_version_id, feature_key) unique key makes a re-run a no-op.
INSERT IGNORE INTO plan_entitlement
  (id, plan_version_id, feature_key, grant_type, boolean_value, quota_limit,
   quota_unlimited, quota_unit, reset_policy)
SELECT UUID(), v.id, g.feature_key, g.grant_type, g.boolean_value, g.quota_limit,
       g.quota_unlimited, g.quota_unit, g.reset_policy
  FROM (
    SELECT 'LEARNER_FREE' AS plan_code, 'campus.zone.host' AS feature_key, 'BOOLEAN' AS grant_type,
           1 AS boolean_value, NULL AS quota_limit, NULL AS quota_unlimited, NULL AS quota_unit, NULL AS reset_policy
    UNION ALL SELECT 'LEARNER_FREE', 'campus.zone.capacity', 'LIMIT', NULL, 15, 0, NULL, NULL
    UNION ALL SELECT 'LEARNER_FREE', 'campus.quiz.sessions', 'QUOTA', NULL, 2, 0, 'REQUEST', 'CALENDAR_MONTH'
    UNION ALL SELECT 'LEARNER_FREE', 'campus.events.scheduled', 'QUOTA', NULL, 0, 0, 'REQUEST', 'CALENDAR_MONTH'
    UNION ALL SELECT 'LEARNER_FREE', 'campus.lecture-hall', 'BOOLEAN', 0, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_FREE', 'campus.leaderboard', 'BOOLEAN', 0, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.zone.host', 'BOOLEAN', 1, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.zone.capacity', 'LIMIT', NULL, 40, 0, NULL, NULL
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.quiz.sessions', 'QUOTA', NULL, 20, 0, 'REQUEST', 'CALENDAR_MONTH'
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.events.scheduled', 'QUOTA', NULL, 4, 0, 'REQUEST', 'CALENDAR_MONTH'
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.lecture-hall', 'BOOLEAN', 1, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_PLUS', 'campus.leaderboard', 'BOOLEAN', 1, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_MAX', 'campus.zone.host', 'BOOLEAN', 1, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_MAX', 'campus.zone.capacity', 'LIMIT', NULL, 100, 0, NULL, NULL
    UNION ALL SELECT 'LEARNER_MAX', 'campus.quiz.sessions', 'QUOTA', NULL, NULL, 1, 'REQUEST', 'CALENDAR_MONTH'
    UNION ALL SELECT 'LEARNER_MAX', 'campus.events.scheduled', 'QUOTA', NULL, NULL, 1, 'REQUEST', 'CALENDAR_MONTH'
    UNION ALL SELECT 'LEARNER_MAX', 'campus.lecture-hall', 'BOOLEAN', 1, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'LEARNER_MAX', 'campus.leaderboard', 'BOOLEAN', 1, NULL, NULL, NULL, NULL
  ) g
  JOIN subscription_plan p ON p.code = g.plan_code
  JOIN subscription_plan_version v ON v.plan_id = p.id
 WHERE v.publication_status = 'PUBLISHED'
   AND v.version_number = (SELECT MAX(v2.version_number)
                             FROM subscription_plan_version v2
                            WHERE v2.plan_id = p.id AND v2.publication_status = 'PUBLISHED');
