-- LAB lessons of kind CODE graded by test cases (coding labs, phase A): the draft an instructor edits, its releases,
-- the learners' attempts and saved code, the monthly run quota, and a lab score in the certificate conditions.

-- The draft of a LAB lesson, keyed by the lesson's stable id. FUNCTION mode keeps a signature (JSON); PROGRAM reads stdin.
CREATE TABLE lab_lesson (
  lesson_id VARCHAR(255) NOT NULL,
  -- the course the lesson belongs to: learner routes carry only the lesson id
  course_id VARCHAR(255) NOT NULL,
  version BIGINT NOT NULL,
  created_at DATETIME(6),
  updated_at DATETIME(6),
  -- CODE
  kind VARCHAR(20) NOT NULL DEFAULT 'CODE',
  -- IO
  grading_mode VARCHAR(20) NOT NULL DEFAULT 'IO',
  -- FUNCTION or PROGRAM
  mode VARCHAR(20) NOT NULL DEFAULT 'FUNCTION',
  signature JSON,
  reference_runtime_id VARCHAR(40),
  statement MEDIUMTEXT NOT NULL,
  estimated_minutes INT NOT NULL DEFAULT 20,
  pass_score DECIMAL(4,2) NOT NULL DEFAULT 5.00,
  max_submissions INT,
  solution_after_fails INT,
  time_limit_ms INT NOT NULL DEFAULT 2000,
  memory_limit_mb INT NOT NULL DEFAULT 256,
  -- VALUE, EXACT, TOKENS or FLOAT
  comparator VARCHAR(20) NOT NULL DEFAULT 'VALUE',
  float_tolerance DOUBLE NOT NULL DEFAULT 0.000001,
  sql_setup MEDIUMTEXT,
  current_release_id VARCHAR(255),
  draft_hash VARCHAR(64),
  PRIMARY KEY (lesson_id),
  KEY idx_lab_lesson_course (course_id)
) ENGINE=InnoDB;

CREATE TABLE lab_language (
  lesson_id VARCHAR(255) NOT NULL,
  runtime_id VARCHAR(40) NOT NULL,
  starter_code MEDIUMTEXT NOT NULL,
  starter_edited BOOLEAN NOT NULL DEFAULT FALSE,
  solution_code MEDIUMTEXT,
  position INT NOT NULL,
  PRIMARY KEY (lesson_id, runtime_id),
  CONSTRAINT fk_lab_language_lesson FOREIGN KEY (lesson_id) REFERENCES lab_lesson (lesson_id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- FUNCTION: input is one literal per parameter per line and expected one literal; expected is filled by the reference solution unless locked.
CREATE TABLE lab_test_case (
  id VARCHAR(36) NOT NULL,
  lesson_id VARCHAR(255) NOT NULL,
  position INT NOT NULL,
  name VARCHAR(120),
  input MEDIUMTEXT NOT NULL,
  expected MEDIUMTEXT,
  expected_locked BOOLEAN NOT NULL DEFAULT FALSE,
  visible BOOLEAN NOT NULL DEFAULT FALSE,
  weight INT NOT NULL DEFAULT 1,
  PRIMARY KEY (id),
  KEY idx_lab_test_case_lesson (lesson_id, position),
  CONSTRAINT fk_lab_test_case_lesson FOREIGN KEY (lesson_id) REFERENCES lab_lesson (lesson_id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE lab_hint (
  id VARCHAR(36) NOT NULL,
  lesson_id VARCHAR(255) NOT NULL,
  position INT NOT NULL,
  body TEXT NOT NULL,
  PRIMARY KEY (id),
  KEY idx_lab_hint_lesson (lesson_id, position),
  CONSTRAINT fk_lab_hint_lesson FOREIGN KEY (lesson_id) REFERENCES lab_lesson (lesson_id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- A snapshot of the draft (bundle, hidden cases included) that attempts run against; one PUBLISHED release a lesson.
CREATE TABLE lab_release (
  id VARCHAR(255) NOT NULL,
  version BIGINT NOT NULL,
  lesson_id VARCHAR(255) NOT NULL,
  number INT NOT NULL,
  content_hash VARCHAR(64) NOT NULL,
  bundle JSON NOT NULL,
  -- CANDIDATE, VALIDATED, REJECTED, PUBLISHED or RETIRED
  status VARCHAR(20) NOT NULL,
  validation JSON,
  created_by VARCHAR(255) NOT NULL,
  created_at DATETIME(6) NOT NULL,
  published_at DATETIME(6),
  PRIMARY KEY (id),
  UNIQUE KEY uk_lab_release_lesson_number (lesson_id, number),
  KEY idx_lab_release_lesson_hash (lesson_id, content_hash),
  KEY idx_lab_release_lesson_status (lesson_id, status)
) ENGINE=InnoDB;

-- One run of code against a release: a learner's RUN or SUBMIT, or an instructor's check (EXPECTED, VALIDATE_*).
CREATE TABLE lab_attempt (
  id VARCHAR(255) NOT NULL,
  version BIGINT NOT NULL,
  lesson_id VARCHAR(255) NOT NULL,
  release_id VARCHAR(255) NOT NULL,
  user_id VARCHAR(255) NOT NULL,
  runtime_id VARCHAR(40) NOT NULL,
  -- RUN, SUBMIT, EXPECTED, VALIDATE_STARTER or VALIDATE_SOLUTION
  purpose VARCHAR(20) NOT NULL,
  source MEDIUMTEXT NOT NULL,
  custom_input MEDIUMTEXT,
  -- QUEUED, RUNNING, DONE or ERROR
  status VARCHAR(20) NOT NULL,
  score DECIMAL(4,2),
  passed BOOLEAN,
  result JSON,
  idempotency_key VARCHAR(255),
  created_at DATETIME(6) NOT NULL,
  finished_at DATETIME(6),
  PRIMARY KEY (id),
  UNIQUE KEY uk_lab_attempt_user_idempotency (user_id, idempotency_key),
  KEY idx_lab_attempt_user_lesson (user_id, lesson_id, created_at),
  KEY idx_lab_attempt_status (status, created_at),
  KEY idx_lab_attempt_release (release_id, purpose)
) ENGINE=InnoDB;

-- A learner's saved code, one row a lesson and runtime.
CREATE TABLE lab_workspace (
  user_id VARCHAR(255) NOT NULL,
  lesson_id VARCHAR(255) NOT NULL,
  runtime_id VARCHAR(40) NOT NULL,
  source MEDIUMTEXT NOT NULL,
  updated_at DATETIME(6) NOT NULL,
  PRIMARY KEY (user_id, lesson_id, runtime_id)
) ENGINE=InnoDB;

-- Lab runs a learner's plan grants, counted per calendar month: held when an attempt is queued, settled when it ends.
CREATE TABLE learning_lab_run_usage (
  user_id VARCHAR(255) NOT NULL,
  period_key VARCHAR(20) NOT NULL,
  used_runs BIGINT NOT NULL DEFAULT 0,
  reserved_runs BIGINT NOT NULL DEFAULT 0,
  updated_at DATETIME(6) NOT NULL,
  PRIMARY KEY (user_id, period_key)
) ENGINE=InnoDB;

CREATE TABLE learning_lab_run_hold (
  attempt_id VARCHAR(255) NOT NULL,
  user_id VARCHAR(255) NOT NULL,
  period_key VARCHAR(20) NOT NULL,
  runs BIGINT NOT NULL,
  -- RESERVED, SETTLED or RELEASED
  status VARCHAR(20) NOT NULL,
  created_at DATETIME(6) NOT NULL,
  settled_at DATETIME(6),
  PRIMARY KEY (attempt_id)
) ENGINE=InnoDB;

ALTER TABLE course_certificate_conditions ADD COLUMN min_lab_score DOUBLE NOT NULL DEFAULT 5;
