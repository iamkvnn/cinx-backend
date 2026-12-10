-- identity_account (ban, changed_at) folds into account: one row per person.
ALTER TABLE account
  ADD COLUMN changed_at DATETIME(6) NULL AFTER status,
  ADD COLUMN ban_reason VARCHAR(100) NULL AFTER changed_at,
  ADD COLUMN ban_details VARCHAR(2000) NULL AFTER ban_reason,
  ADD COLUMN ban_expires_at DATETIME(6) NULL AFTER ban_details,
  ADD KEY idx_account_status_ban_expires (status, ban_expires_at);

-- ids that match an account carry over; rows for old Keycloak subjects have no account and go with the table
UPDATE account a JOIN identity_account i ON i.user_id = a.id
SET a.status = i.status, a.changed_at = i.changed_at, a.ban_reason = i.ban_reason,
    a.ban_details = i.ban_details, a.ban_expires_at = i.ban_expires_at
WHERE i.status = 'BANNED';

DROP TABLE identity_account;
