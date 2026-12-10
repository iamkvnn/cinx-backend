-- AI lesson authoring (flow ai-lesson-authoring): slides and narrated video exports are Studio-only, video is metered in
-- AI video minutes per calendar month (held at export, charged on the rendered length) and capped per video.
INSERT IGNORE INTO commerce_feature_registry
  (feature_key, owner_service, value_type, unit, reset_policies, saleable, active)
VALUES
  ('learning.instructor.ai-video.minutes', 'learning', 'QUOTA', 'MINUTE', 'CALENDAR_MONTH', 1, 1),
  ('learning.instructor.ai-video.max-minutes', 'learning', 'LIMIT', NULL, NULL, 1, 1),
  ('learning.instructor.ai-slides', 'learning', 'BOOLEAN', NULL, NULL, 1, 1);

-- One row per creator plan and feature on its newest published version; the unique key makes a re-run a no-op.
INSERT IGNORE INTO plan_entitlement
  (id, plan_version_id, feature_key, grant_type, boolean_value, quota_limit,
   quota_unlimited, quota_unit, reset_policy)
SELECT UUID(), v.id, g.feature_key, g.grant_type, g.boolean_value, g.quota_limit,
       g.quota_unlimited, g.quota_unit, g.reset_policy
  FROM (
    SELECT 'INSTRUCTOR_FREE' AS plan_code, 'learning.instructor.ai-video.minutes' AS feature_key, 'QUOTA' AS grant_type,
           NULL AS boolean_value, 0 AS quota_limit, 0 AS quota_unlimited, 'MINUTE' AS quota_unit,
           'CALENDAR_MONTH' AS reset_policy
    UNION ALL SELECT 'INSTRUCTOR_FREE', 'learning.instructor.ai-video.max-minutes', 'LIMIT', NULL, 0, 0, NULL, NULL
    UNION ALL SELECT 'INSTRUCTOR_FREE', 'learning.instructor.ai-slides', 'BOOLEAN', 0, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'INSTRUCTOR_PRO', 'learning.instructor.ai-video.minutes', 'QUOTA', NULL, 0, 0, 'MINUTE', 'CALENDAR_MONTH'
    UNION ALL SELECT 'INSTRUCTOR_PRO', 'learning.instructor.ai-video.max-minutes', 'LIMIT', NULL, 0, 0, NULL, NULL
    UNION ALL SELECT 'INSTRUCTOR_PRO', 'learning.instructor.ai-slides', 'BOOLEAN', 0, NULL, NULL, NULL, NULL
    UNION ALL SELECT 'INSTRUCTOR_STUDIO', 'learning.instructor.ai-video.minutes', 'QUOTA', NULL, 120, 0, 'MINUTE', 'CALENDAR_MONTH'
    UNION ALL SELECT 'INSTRUCTOR_STUDIO', 'learning.instructor.ai-video.max-minutes', 'LIMIT', NULL, 20, 0, NULL, NULL
    UNION ALL SELECT 'INSTRUCTOR_STUDIO', 'learning.instructor.ai-slides', 'BOOLEAN', 1, NULL, NULL, NULL, NULL
  ) g
  JOIN subscription_plan p ON p.code = g.plan_code
  JOIN subscription_plan_version v ON v.plan_id = p.id
 WHERE v.publication_status = 'PUBLISHED'
   AND v.version_number = (SELECT MAX(v2.version_number)
                             FROM subscription_plan_version v2
                            WHERE v2.plan_id = p.id AND v2.publication_status = 'PUBLISHED');
