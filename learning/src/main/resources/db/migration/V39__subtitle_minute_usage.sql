-- Subtitle minutes an instructor's plan grants, counted per calendar month: held when a job starts, charged on the length subtitle-ai measured.
CREATE TABLE learning_subtitle_minute_usage (
  user_id VARCHAR(255) NOT NULL,
  period_key VARCHAR(20) NOT NULL,
  used_minutes BIGINT NOT NULL DEFAULT 0,
  reserved_minutes BIGINT NOT NULL DEFAULT 0,
  updated_at DATETIME(6) NOT NULL,
  PRIMARY KEY (user_id, period_key)
) ENGINE=InnoDB;

CREATE TABLE learning_subtitle_minute_hold (
  job_id VARCHAR(36) NOT NULL,
  user_id VARCHAR(255) NOT NULL,
  period_key VARCHAR(20) NOT NULL,
  minutes BIGINT NOT NULL,
  -- RESERVED, SETTLED or RELEASED
  status VARCHAR(20) NOT NULL,
  charged_minutes BIGINT,
  created_at DATETIME(6) NOT NULL,
  settled_at DATETIME(6),
  PRIMARY KEY (job_id)
) ENGINE=InnoDB;
