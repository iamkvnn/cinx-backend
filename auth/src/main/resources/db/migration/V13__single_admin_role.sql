-- One admin role: PLATFORM_ADMIN carries every staff permission, and the 13 narrower staff roles are retired.
-- Holders of a retired role become PLATFORM_ADMIN so nobody loses access to the admin console.
INSERT IGNORE INTO account_role (account_id, role_code)
SELECT DISTINCT account_id, 'PLATFORM_ADMIN' FROM account_role WHERE role_code IN ('INSTRUCTOR_OPERATIONS', 'CONTENT_REVIEWER', 'CATALOG_MANAGER', 'COMMUNITY_MODERATOR', 'POLICY_MANAGER', 'PROMOTION_MANAGER', 'SUPPORT_AGENT', 'IDENTITY_ADMIN', 'FINANCE_OPERATOR', 'REPORT_ANALYST', 'NOTIFICATION_OPERATOR', 'AI_OPERATOR', 'BREAK_GLASS_ADMIN');

DELETE FROM account_role WHERE role_code IN ('INSTRUCTOR_OPERATIONS', 'CONTENT_REVIEWER', 'CATALOG_MANAGER', 'COMMUNITY_MODERATOR', 'POLICY_MANAGER', 'PROMOTION_MANAGER', 'SUPPORT_AGENT', 'IDENTITY_ADMIN', 'FINANCE_OPERATOR', 'REPORT_ANALYST', 'NOTIFICATION_OPERATOR', 'AI_OPERATOR', 'BREAK_GLASS_ADMIN');

DELETE FROM role_composite;

DELETE FROM role_permission WHERE role_code IN ('INSTRUCTOR_OPERATIONS', 'CONTENT_REVIEWER', 'CATALOG_MANAGER', 'COMMUNITY_MODERATOR', 'POLICY_MANAGER', 'PROMOTION_MANAGER', 'SUPPORT_AGENT', 'IDENTITY_ADMIN', 'FINANCE_OPERATOR', 'REPORT_ANALYST', 'NOTIFICATION_OPERATOR', 'AI_OPERATOR', 'BREAK_GLASS_ADMIN', 'PLATFORM_ADMIN');

INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'user.instructor.review.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'learning.course.review.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'learning.course.publish.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'assistant.agent.use.admin');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'commerce.plan.manage.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'learning.course.subscription-policy.manage.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'learning.featured.manage.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'learning.community.moderate.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'user.policy.manage.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'user.policy.publish.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'commerce.voucher.manage.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'auth.account.read.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'user.profile.read.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'commerce.order.read.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'recommendation.user.read.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'auth.account.suspend.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'auth.account.reactivate.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'commerce.subscription.adjust.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'commerce.payment.reconcile.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'commerce.refund.manage.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'reporting.finance.read');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'learning.analytics.read.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'reporting.dashboard.read');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'notification.broadcast.send.any');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'recommendation.agent.debug');
INSERT INTO role_permission (role_code, permission) VALUES ('PLATFORM_ADMIN', 'assistant.capability.manage.any');
