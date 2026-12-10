-- AI lesson authoring (flow ai-lesson-authoring), phases 1-3: one export of an AI lesson draft as a reading PDF, slides or a narrated video.
CREATE TABLE ai_lesson_build (
  id VARCHAR(36) NOT NULL,
  version BIGINT NOT NULL,
  course_id VARCHAR(255) NOT NULL,
  -- the lesson's stable id, never the row id
  lesson_id VARCHAR(255) NOT NULL,
  -- READING_PDF, VIDEO or SLIDES
  kind VARCHAR(20) NOT NULL,
  -- QUEUED, RUNNING, READY, FAILED, CANCELLED or ATTACHED
  status VARCHAR(20) NOT NULL,
  percent INT NOT NULL DEFAULT 0,
  draft_id VARCHAR(255) NOT NULL,
  draft_version INT NOT NULL,
  voice VARCHAR(100),
  language VARCHAR(10) NOT NULL,
  estimated_seconds INT NOT NULL DEFAULT 0,
  duration_seconds INT,
  held_minutes BIGINT NOT NULL DEFAULT 0,
  charged_minutes BIGINT,
  pdf_key VARCHAR(512),
  pdf_bytes BIGINT,
  video_key VARCHAR(512),
  video_bytes BIGINT,
  subtitles_key VARCHAR(512),
  subtitles_bytes BIGINT,
  pptx_key VARCHAR(512),
  pptx_bytes BIGINT,
  renderer_version VARCHAR(100),
  error VARCHAR(500),
  created_by VARCHAR(100),
  updated_by VARCHAR(100),
  created_at DATETIME(6),
  updated_at DATETIME(6),
  finished_at DATETIME(6),
  attached_at DATETIME(6),
  attached_lesson_id VARCHAR(255),
  -- set only while the build is QUEUED or RUNNING, so the unique key allows one running build per lesson
  active_lesson_id VARCHAR(255) AS (IF(status IN ('QUEUED', 'RUNNING'), lesson_id, NULL)) VIRTUAL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_ai_lesson_build_active_lesson (active_lesson_id),
  KEY idx_ai_lesson_build_lesson_created (lesson_id, created_at),
  KEY idx_ai_lesson_build_status_finished (status, finished_at)
) ENGINE=InnoDB;

-- AI video minutes an instructor's plan grants, counted per calendar month: held when a build starts, charged on the length rendered.
CREATE TABLE learning_ai_video_minute_usage (
  user_id VARCHAR(255) NOT NULL,
  period_key VARCHAR(20) NOT NULL,
  used_minutes BIGINT NOT NULL DEFAULT 0,
  reserved_minutes BIGINT NOT NULL DEFAULT 0,
  updated_at DATETIME(6) NOT NULL,
  PRIMARY KEY (user_id, period_key)
) ENGINE=InnoDB;

CREATE TABLE learning_ai_video_minute_hold (
  build_id VARCHAR(36) NOT NULL,
  user_id VARCHAR(255) NOT NULL,
  period_key VARCHAR(20) NOT NULL,
  minutes BIGINT NOT NULL,
  -- RESERVED, SETTLED or RELEASED
  status VARCHAR(20) NOT NULL,
  charged_minutes BIGINT,
  created_at DATETIME(6) NOT NULL,
  settled_at DATETIME(6),
  PRIMARY KEY (build_id)
) ENGINE=InnoDB;

-- The AI label of a lesson's media: set when an AI build is attached, cleared when the instructor uploads their own file.
ALTER TABLE video_lesson ADD COLUMN ai_assisted BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE article_lesson ADD COLUMN ai_assisted BOOLEAN NOT NULL DEFAULT FALSE;
