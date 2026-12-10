-- The instructor's learner list as a read model: one row per (course, learner), so the list filters, sorts and pages in SQL.
CREATE TABLE course_learner_row (
  id VARCHAR(511) NOT NULL,
  course_id VARCHAR(255) NOT NULL,
  user_id VARCHAR(255) NOT NULL,
  joined_at DATETIME(6) NULL,
  progress_percent INT NOT NULL DEFAULT 0,
  completed_items INT NOT NULL DEFAULT 0,
  total_items INT NOT NULL DEFAULT 0,
  avg_score DOUBLE NULL,
  last_activity_at DATETIME(6) NULL,
  active_seconds BIGINT NOT NULL DEFAULT 0,
  certificate_state VARCHAR(20) NOT NULL DEFAULT 'NONE',
  certificate_request_id VARCHAR(255) NULL,
  name VARCHAR(255) NULL,
  name_folded VARCHAR(255) NULL,
  avatar_url VARCHAR(1000) NULL,
  name_checked_at DATETIME(6) NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_course_learner_row (course_id, user_id),
  KEY idx_course_learner_row_joined (course_id, joined_at)
) ENGINE=InnoDB;

-- Names and avatars belong to the user service: they stay NULL here and are filled the first time the list is read.
INSERT INTO course_learner_row (id, course_id, user_id, joined_at, progress_percent, completed_items, total_items,
                                avg_score, last_activity_at, active_seconds, certificate_state, certificate_request_id)
SELECT CONCAT(e.course_id, ':', e.user_id), e.course_id, e.user_id, e.granted_at,
       CASE WHEN COALESCE(p.total_items, 0) = 0 THEN 0
            ELSE ROUND(COALESCE(p.completed_items, 0) * 100 / p.total_items) END,
       COALESCE(p.completed_items, 0), COALESCE(p.total_items, 0), p.avg_score,
       a.last_activity_at, COALESCE(a.active_seconds, 0),
       CASE WHEN c.id IS NULL THEN 'NONE'
            WHEN c.status = 'PENDING' THEN 'PENDING'
            WHEN c.status = 'APPROVED' THEN 'ISSUED'
            ELSE 'REJECTED' END,
       c.id
FROM course_entitlement e
LEFT JOIN course_progress p ON p.user_id = e.user_id AND p.course_id = e.course_id
LEFT JOIN (
  SELECT user_id, course_id, MAX(last_activity_at) AS last_activity_at, SUM(active_seconds) AS active_seconds
  FROM learning_activity_daily
  GROUP BY user_id, course_id
) a ON a.user_id = e.user_id AND a.course_id = e.course_id
LEFT JOIN certificate_request c ON c.id = (
  SELECT c2.id FROM certificate_request c2
  WHERE c2.user_id = e.user_id AND c2.course_id = e.course_id
  ORDER BY c2.requested_at DESC, c2.id DESC
  LIMIT 1
);
