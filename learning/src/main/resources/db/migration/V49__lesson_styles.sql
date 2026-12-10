-- AI lesson styles (flow ai-lesson-styles): an instructor's brand kit, the lesson style of each course, and the style a build was made with.
CREATE TABLE instructor_brand_kit (
  user_id VARCHAR(255) NOT NULL,
  version BIGINT NOT NULL,
  display_name VARCHAR(60),
  -- PNG or JPEG objects under instructors/{user_id}/brand/logos/
  logo_light_key VARCHAR(300),
  logo_dark_key VARCHAR(300),
  brand_color CHAR(7),
  accent_color CHAR(7),
  created_at DATETIME(6) NOT NULL,
  updated_at DATETIME(6) NOT NULL,
  PRIMARY KEY (user_id)
) ENGINE=InnoDB;

-- At most three per user, kept by the service.
CREATE TABLE instructor_brand_template (
  id VARCHAR(36) NOT NULL,
  user_id VARCHAR(255) NOT NULL,
  name VARCHAR(100) NOT NULL,
  source_key VARCHAR(300) NOT NULL,
  -- READING, NEEDS_REVIEW, READY or FAILED
  status VARCHAR(20) NOT NULL,
  failure_code VARCHAR(30),
  aspect DOUBLE,
  layouts_json JSON,
  mapping_json JSON,
  theme_json JSON,
  replaced_fonts_json JSON,
  warnings_json JSON,
  created_at DATETIME(6) NOT NULL,
  updated_at DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_instructor_brand_template_user (user_id, created_at)
) ENGINE=InnoDB;

-- The stored style of a course; a course with no row uses the default derived from its owner's brand kit (version 0).
CREATE TABLE course_lesson_style (
  course_id VARCHAR(255) NOT NULL,
  -- the style version, raised by one on every save
  version INT NOT NULL,
  -- COZX, TEMPLATE or DEFAULT
  source VARCHAR(20) NOT NULL,
  spec_json JSON NOT NULL,
  template_id VARCHAR(36),
  updated_by VARCHAR(255) NOT NULL,
  created_at DATETIME(6) NOT NULL,
  updated_at DATETIME(6) NOT NULL,
  PRIMARY KEY (course_id)
) ENGINE=InnoDB;

-- The style a build was made with (null for builds made before: the Cinx default) and the style version it came from.
ALTER TABLE ai_lesson_build ADD COLUMN style_snapshot JSON NULL;
ALTER TABLE ai_lesson_build ADD COLUMN style_version INT NULL;
