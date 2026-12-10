-- Accounts own sign-in now. identity_account (ban, changed_at) stays until IdentityService moves onto account.
CREATE TABLE account (
  id VARCHAR(36) NOT NULL,
  email VARCHAR(254) NOT NULL,
  email_normalized VARCHAR(254) NOT NULL,
  display_name VARCHAR(80) NOT NULL,
  password_hash VARCHAR(255) NULL,
  status VARCHAR(30) NOT NULL,
  failed_login_count INT NOT NULL DEFAULT 0,
  locked_until DATETIME(6) NULL,
  created_at DATETIME(6) NOT NULL,
  verified_at DATETIME(6) NULL,
  updated_at DATETIME(6) NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_account_email_normalized (email_normalized),
  KEY idx_account_status_created (status, created_at)
) ENGINE=InnoDB;

CREATE TABLE account_role (
  account_id VARCHAR(36) NOT NULL,
  role_code VARCHAR(80) NOT NULL,
  granted_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (account_id, role_code),
  CONSTRAINT fk_account_role_account FOREIGN KEY (account_id) REFERENCES account(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE external_identity (
  id VARCHAR(36) NOT NULL,
  provider VARCHAR(30) NOT NULL,
  subject VARCHAR(255) NOT NULL,
  account_id VARCHAR(36) NOT NULL,
  email VARCHAR(254) NULL,
  created_at DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_external_identity_subject (provider, subject),
  KEY idx_external_identity_account (account_id),
  CONSTRAINT fk_external_identity_account FOREIGN KEY (account_id) REFERENCES account(id) ON DELETE CASCADE
) ENGINE=InnoDB;
