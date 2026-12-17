-- A plan change that waits for the period end keeps its target offer and the moment it applies, so the account can show and undo it.
ALTER TABLE subscription_command
  ADD COLUMN target_offer_id VARCHAR(36) NULL,
  ADD COLUMN effective_at DATETIME(6) NULL;
