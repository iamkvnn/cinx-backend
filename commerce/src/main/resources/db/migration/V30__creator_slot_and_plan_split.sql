-- Two plans per person: the creator line gets its own slot, each plan keeps only the features its line owns, and the
-- creator plans' CozX credits are halved because the learner plan's credits now add to them (Plus 2000, Max 6000
-- stay; Basic 300, Pro 3000, Studio 6000). The published plan versions are changed in place, as V17 and V21 did; the
-- catalog republisher sends each subscriber the new grants when the service starts.
UPDATE plan_product_line SET subscription_slot_code = 'CREATOR' WHERE code = 'CREATOR';

DELETE pe FROM plan_entitlement pe
  JOIN subscription_plan_version v ON v.id = pe.plan_version_id
  JOIN subscription_plan p ON p.id = v.plan_id
  JOIN plan_product_line l ON l.id = p.product_line_id
 WHERE l.code = 'LEARNING'
   AND pe.feature_key IN ('assistant.course-checks', 'assistant.qna-drafts', 'assistant.grading-suggestions',
       'learning.instructor.subtitle.minutes', 'learning.instructor.subtitle.max-video-minutes',
       'learning.instructor.ai-slides', 'learning.instructor.ai-video.minutes', 'learning.instructor.ai-video.max-minutes',
       'campus.zone.host', 'campus.zone.capacity', 'campus.lecture-hall', 'campus.events.scheduled',
       'campus.quiz.sessions', 'studio.lab.test-machine-minutes', 'studio.lab.environment.root');

DELETE pe FROM plan_entitlement pe
  JOIN subscription_plan_version v ON v.id = pe.plan_version_id
  JOIN subscription_plan p ON p.id = v.plan_id
  JOIN plan_product_line l ON l.id = p.product_line_id
 WHERE l.code = 'CREATOR'
   AND pe.feature_key IN ('learning.subscription-catalog.access', 'recommendation.agent.advanced', 'learning.lab.runs',
       'learning.lab.environment-minutes', 'campus.club.create', 'campus.club.capacity', 'campus.club.quiz',
       'campus.club.lecture', 'campus.club.private', 'campus.leaderboard');

UPDATE plan_entitlement pe
  JOIN subscription_plan_version v ON v.id = pe.plan_version_id
  JOIN subscription_plan p ON p.id = v.plan_id
   SET pe.quota_limit = CASE p.code WHEN 'INSTRUCTOR_PRO' THEN 3000 WHEN 'INSTRUCTOR_STUDIO' THEN 6000 END
 WHERE pe.feature_key = 'assistant.credits' AND p.code IN ('INSTRUCTOR_PRO', 'INSTRUCTOR_STUDIO');

-- A paid creator plan that sat in the learner slot moves to the creator slot, with its Stripe subscription and period
-- untouched. The learner slot of that account is filled by CreatorSubscriptionCatchUp when the service starts.
UPDATE current_subject_subscription c
  JOIN commerce_subscription s ON s.id = c.subscription_id
  JOIN subscription_plan_version v ON v.id = s.plan_version_id
  JOIN subscription_plan p ON p.id = v.plan_id
  JOIN plan_product_line l ON l.id = p.product_line_id
   SET c.subscription_slot_code = 'CREATOR'
 WHERE c.subscription_slot_code = 'BASE' AND l.code = 'CREATOR';

UPDATE subscription_command m
  JOIN current_subject_subscription c ON c.subject_id = m.subject_id AND c.subscription_slot_code = 'CREATOR'
   SET m.subscription_slot_code = 'CREATOR'
 WHERE m.subscription_slot_code = 'BASE' AND m.status IN ('PENDING', 'PROVIDER_PENDING');
