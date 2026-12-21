-- The admin shell reads its own profile and notification inbox using self-scoped APIs.
INSERT IGNORE INTO role_permission (role_code, permission)
VALUES ('PLATFORM_ADMIN', 'user.profile.read.self');

INSERT IGNORE INTO role_permission (role_code, permission)
VALUES ('PLATFORM_ADMIN', 'user.profile.update.self');

INSERT IGNORE INTO role_permission (role_code, permission)
VALUES ('PLATFORM_ADMIN', 'notification.read.self');

INSERT IGNORE INTO role_permission (role_code, permission)
VALUES ('PLATFORM_ADMIN', 'notification.update.self');
