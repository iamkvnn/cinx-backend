CREATE TABLE auth_session (
  id VARCHAR(36) NOT NULL,
  account_id VARCHAR(36) NOT NULL,
  client VARCHAR(20) NOT NULL,
  device_name VARCHAR(120) NULL,
  acr VARCHAR(40) NOT NULL,
  amr VARCHAR(80) NOT NULL,
  auth_time DATETIME(6) NOT NULL,
  created_at DATETIME(6) NOT NULL,
  last_used_at DATETIME(6) NOT NULL,
  idle_expires_at DATETIME(6) NOT NULL,
  revoked_at DATETIME(6) NULL,
  PRIMARY KEY (id),
  KEY idx_auth_session_account (account_id, revoked_at),
  CONSTRAINT fk_auth_session_account FOREIGN KEY (account_id) REFERENCES account(id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- hash is SHA-256 (hex) of the opaque token; the token itself is never stored.
CREATE TABLE refresh_token (
  hash VARCHAR(64) NOT NULL,
  session_id VARCHAR(36) NOT NULL,
  issued_at DATETIME(6) NOT NULL,
  used_at DATETIME(6) NULL,
  replaced_by VARCHAR(64) NULL,
  PRIMARY KEY (hash),
  KEY idx_refresh_token_session (session_id),
  CONSTRAINT fk_refresh_token_session FOREIGN KEY (session_id) REFERENCES auth_session(id) ON DELETE CASCADE
) ENGINE=InnoDB;
