-- Orders that wait or were cancelled, the lines of paid orders and course titles, for the admin dashboard figures.
ALTER TABLE order_projection
  ADD COLUMN placed_at DATETIME(6) NULL,
  ADD COLUMN paid_at DATETIME(6) NULL,
  ADD COLUMN platform_fee DECIMAL(19,2) NULL;

UPDATE order_projection SET placed_at = order_date, paid_at = order_date WHERE status = 'PAID';

CREATE INDEX idx_reporting_order_placed ON order_projection (placed_at);
CREATE INDEX idx_reporting_order_paid ON order_projection (paid_at);

CREATE TABLE order_line_projection (
  id VARCHAR(511) NOT NULL,
  order_id VARCHAR(255) NOT NULL,
  course_id VARCHAR(255) NOT NULL,
  title VARCHAR(500),
  allocated_amount DECIMAL(19,2) NOT NULL,
  platform_fee_percent DECIMAL(5,2) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_reporting_line_order (order_id),
  KEY idx_reporting_line_course (course_id)
) ENGINE=InnoDB;

CREATE TABLE course_title_projection (
  course_id VARCHAR(255) NOT NULL,
  title VARCHAR(500) NOT NULL,
  updated_at DATETIME(6),
  PRIMARY KEY (course_id)
) ENGINE=InnoDB;

CREATE INDEX idx_reporting_enrollment_granted ON enrollment_projection (granted_at);
