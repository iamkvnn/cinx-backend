-- LAB lessons of kind ENVIRONMENT (coding labs, phase D): the machine's image and scripts, its tasks, the learners' machine
-- sessions with the system-wide queue gate, the session id on an attempt, and the monthly machine minutes.

-- environment_id is an id of contracts/labs/cinx-lab-environments.yaml; all five are null for the other kinds
ALTER TABLE lab_lesson ADD COLUMN environment_id VARCHAR(40) NULL;
ALTER TABLE lab_lesson ADD COLUMN setup_script MEDIUMTEXT NULL;
ALTER TABLE lab_lesson ADD COLUMN session_minutes INT NULL;
ALTER TABLE lab_lesson ADD COLUMN preview_port INT NULL;
ALTER TABLE lab_lesson ADD COLUMN work_dir VARCHAR(200) NULL;

-- One task of an ENVIRONMENT draft. check_script exits 0 when the task is done; solve_script brings a fresh machine there.
CREATE TABLE lab_step (
  id VARCHAR(36) NOT NULL,
  lesson_id VARCHAR(255) NOT NULL,
  position INT NOT NULL,
  title VARCHAR(200) NOT NULL,
  body MEDIUMTEXT NOT NULL,
  check_script MEDIUMTEXT NOT NULL,
  solve_script MEDIUMTEXT NOT NULL,
  hints JSON,
  PRIMARY KEY (id),
  KEY idx_lab_step_lesson (lesson_id, position),
  CONSTRAINT fk_lab_step_lesson FOREIGN KEY (lesson_id) REFERENCES lab_lesson (lesson_id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- A learner's machine (or an instructor's test machine). QUEUED sessions wait for a free slot under the system-wide cap.
CREATE TABLE lab_session (
  id VARCHAR(255) NOT NULL,
  version BIGINT NOT NULL,
  lesson_id VARCHAR(255) NOT NULL,
  release_id VARCHAR(255) NOT NULL,
  user_id VARCHAR(255) NOT NULL,
  -- LEARN or AUTHOR
  purpose VARCHAR(10) NOT NULL,
  -- QUEUED, STARTING, READY, ENDED or FAILED
  status VARCHAR(10) NOT NULL,
  -- PULLING, BOOTING or SETUP while STARTING
  stage VARCHAR(10),
  -- STOPPED, EXPIRED, IDLE, FAILED or REPLACED
  end_reason VARCHAR(10),
  -- the runner's short reason for a FAILED session; never shown to a learner
  detail VARCHAR(2048),
  -- the session's length (held from the plan for a learner, not for a test machine) and the minutes charged at the end
  minutes_held INT NOT NULL DEFAULT 0,
  minutes_used INT,
  idle_minutes INT NOT NULL,
  created_at DATETIME(6) NOT NULL,
  queued_at DATETIME(6) NOT NULL,
  -- when the learner's page last asked: a QUEUED session not asked for in a while leaves the queue
  last_seen_at DATETIME(6) NOT NULL,
  starting_at DATETIME(6),
  started_at DATETIME(6),
  expires_at DATETIME(6),
  ended_at DATETIME(6),
  PRIMARY KEY (id),
  KEY idx_lab_session_status_queued (status, queued_at),
  KEY idx_lab_session_user_status (user_id, status),
  KEY idx_lab_session_lesson (lesson_id)
) ENGINE=InnoDB;

-- One row, locked FOR UPDATE by everything that admits, queues or ends a session: the cap is never over-admitted.
CREATE TABLE lab_session_gate (
  id TINYINT NOT NULL,
  PRIMARY KEY (id)
) ENGINE=InnoDB;
INSERT INTO lab_session_gate (id) VALUES (1);

-- null for every attempt but an ENVIRONMENT submit
ALTER TABLE lab_attempt ADD COLUMN session_id VARCHAR(255) NULL;
ALTER TABLE lab_attempt ADD KEY idx_lab_attempt_session (session_id);

-- Machine minutes a learner's plan grants, counted per calendar month: held when a session starts, charged on the minutes used.
CREATE TABLE learning_lab_minute_usage (
  user_id VARCHAR(255) NOT NULL,
  period_key VARCHAR(20) NOT NULL,
  used_minutes BIGINT NOT NULL DEFAULT 0,
  reserved_minutes BIGINT NOT NULL DEFAULT 0,
  updated_at DATETIME(6) NOT NULL,
  PRIMARY KEY (user_id, period_key)
) ENGINE=InnoDB;

CREATE TABLE learning_lab_minute_hold (
  session_id VARCHAR(255) NOT NULL,
  user_id VARCHAR(255) NOT NULL,
  period_key VARCHAR(20) NOT NULL,
  minutes BIGINT NOT NULL,
  -- RESERVED, SETTLED or RELEASED
  status VARCHAR(20) NOT NULL,
  charged_minutes BIGINT,
  created_at DATETIME(6) NOT NULL,
  settled_at DATETIME(6),
  PRIMARY KEY (session_id)
) ENGINE=InnoDB;
