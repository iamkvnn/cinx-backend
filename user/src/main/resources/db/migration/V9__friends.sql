-- Friend requests and mutual friendships (campus Phase J2): a pair has at most one pending request and one friendship row.
CREATE TABLE IF NOT EXISTS friend_request (
  id VARCHAR(255) NOT NULL,
  version BIGINT NOT NULL,
  from_user_id VARCHAR(255) NOT NULL,
  to_user_id VARCHAR(255) NOT NULL,
  status VARCHAR(20) NOT NULL,
  created_at DATETIME(6) NOT NULL,
  responded_at DATETIME(6) NULL,
  pending_pair VARCHAR(511) GENERATED ALWAYS AS (
    CASE WHEN status = 'PENDING'
      THEN CONCAT(LEAST(from_user_id, to_user_id), '|', GREATEST(from_user_id, to_user_id)) END
  ) STORED,
  PRIMARY KEY (id),
  UNIQUE KEY uk_friend_request_pending_pair (pending_pair),
  KEY idx_friend_request_to_status (to_user_id, status, created_at),
  KEY idx_friend_request_from_status (from_user_id, status, created_at),
  KEY idx_friend_request_from_created (from_user_id, created_at)
) ENGINE=InnoDB;

-- user_low is the smaller id (Java String order), so a pair is stored once whoever asked.
CREATE TABLE IF NOT EXISTS friendship (
  user_low VARCHAR(255) NOT NULL,
  user_high VARCHAR(255) NOT NULL,
  created_at DATETIME(6) NOT NULL,
  PRIMARY KEY (user_low, user_high),
  KEY idx_friendship_high (user_high, user_low)
) ENGINE=InnoDB;
