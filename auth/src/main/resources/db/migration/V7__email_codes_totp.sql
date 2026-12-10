-- One row per (account, purpose): a new code overwrites the old one. code_hash is an HMAC, never the code.
CREATE TABLE email_code (
  id VARCHAR(36) NOT NULL,
  account_id VARCHAR(36) NOT NULL,
  purpose VARCHAR(30) NOT NULL,
  code_hash VARCHAR(64) NOT NULL,
  expires_at DATETIME(6) NOT NULL,
  attempts INT NOT NULL DEFAULT 0,
  consumed_at DATETIME(6) NULL,
  last_sent_at DATETIME(6) NOT NULL,
  created_at DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_email_code_account_purpose (account_id, purpose),
  CONSTRAINT fk_email_code_account FOREIGN KEY (account_id) REFERENCES account(id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- A second-factor or TOTP-setup step in the middle of a sign-in; the opaque token is stored as SHA-256 (hex).
CREATE TABLE mfa_challenge (
  hash VARCHAR(64) NOT NULL,
  account_id VARCHAR(36) NOT NULL,
  kind VARCHAR(30) NOT NULL,
  client VARCHAR(20) NOT NULL,
  device_name VARCHAR(120) NULL,
  attempts INT NOT NULL DEFAULT 0,
  expires_at DATETIME(6) NOT NULL,
  consumed_at DATETIME(6) NULL,
  created_at DATETIME(6) NOT NULL,
  PRIMARY KEY (hash),
  KEY idx_mfa_challenge_account (account_id),
  CONSTRAINT fk_mfa_challenge_account FOREIGN KEY (account_id) REFERENCES account(id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- Filled by the TOTP feature; login only asks whether a confirmed credential exists.
CREATE TABLE totp_credential (
  account_id VARCHAR(36) NOT NULL,
  secret VARCHAR(255) NOT NULL,
  confirmed_at DATETIME(6) NULL,
  last_used_step BIGINT NULL,
  created_at DATETIME(6) NOT NULL,
  PRIMARY KEY (account_id),
  CONSTRAINT fk_totp_credential_account FOREIGN KEY (account_id) REFERENCES account(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE recovery_code (
  id VARCHAR(36) NOT NULL,
  account_id VARCHAR(36) NOT NULL,
  code_hash VARCHAR(64) NOT NULL,
  used_at DATETIME(6) NULL,
  created_at DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_recovery_code_account (account_id),
  CONSTRAINT fk_recovery_code_account FOREIGN KEY (account_id) REFERENCES account(id) ON DELETE CASCADE
) ENGINE=InnoDB;
