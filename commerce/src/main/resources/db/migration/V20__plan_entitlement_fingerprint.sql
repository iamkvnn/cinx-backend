-- What each plan version granted when its subscribers' entitlement snapshots were last published. On start, commerce
-- republishes the snapshots of a plan version whose grants changed since (a migration adding a feature, as V19 did).
CREATE TABLE commerce_plan_entitlement_fingerprint (
  plan_version_id VARCHAR(36) NOT NULL,
  fingerprint VARCHAR(64) NOT NULL,
  republished_at DATETIME(6) NOT NULL,
  PRIMARY KEY (plan_version_id)
) ENGINE=InnoDB;
