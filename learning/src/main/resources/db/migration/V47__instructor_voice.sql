-- AI lesson authoring (flow ai-lesson-authoring), phase 4: an instructor's own recorded voice. One row per user (BR-AIC-24).
CREATE TABLE instructor_voice (
  user_id VARCHAR(255) NOT NULL,
  -- the recorded WAV, under a private per-user prefix
  sample_key VARCHAR(512) NOT NULL,
  -- the sentence the instructor agreed to when saving
  consent_text VARCHAR(500) NOT NULL,
  -- PROCESSING, READY or FAILED
  status VARCHAR(20) NOT NULL,
  -- the VOICE_SAMPLE build that makes the preview; it has no ai_lesson_build row
  sample_build_id VARCHAR(36) NOT NULL,
  preview_key VARCHAR(512),
  error VARCHAR(500),
  created_at DATETIME(6) NOT NULL,
  updated_at DATETIME(6) NOT NULL,
  PRIMARY KEY (user_id),
  KEY idx_instructor_voice_sample_build (sample_build_id)
) ENGINE=InnoDB;
